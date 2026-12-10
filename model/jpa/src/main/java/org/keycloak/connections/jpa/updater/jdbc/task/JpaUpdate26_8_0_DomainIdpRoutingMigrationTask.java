/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.connections.jpa.updater.jdbc.task;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.keycloak.connections.jpa.updater.jdbc.JpaMigrationTask;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.connections.jpa.updater.jdbc.task.OrganizationMigrationSupport.IdpOrganizationLink;
import org.keycloak.models.KeycloakSession;

/**
 * Migration task registered for the historic manifest class name {@code JpaUpdate26_8_0_DomainIdpRoutingMigration}.
 * Migrates IdP-org links and domain-IdP routing to normalized tables.
 */
public class JpaUpdate26_8_0_DomainIdpRoutingMigrationTask implements JpaMigrationTask {

    @Override
    public String getTaskId() {
        return "Migrate IdP-org links and domain-IdP routing to normalized tables";
    }

    @Override
    public boolean isApplicable(Connection connection, String defaultSchema, SqlDialect dialect) throws SQLException {
        // A database that predates the organization tables has no organizations to migrate
        return JpaMigrationTask.super.isApplicable(connection, defaultSchema, dialect)
                && OrganizationMigrationSupport.hasTable(connection, defaultSchema, "ORG")
                && OrganizationMigrationSupport.hasTable(connection, defaultSchema, "ORG_DOMAIN");
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect)
            throws SQLException {
        // IdP internal id -> the organization it is linked to. The links are not in IDENTITY_PROVIDER.ORGANIZATION_ID
        // yet when the script is generated from a 25.x database.
        Map<String, IdpOrganizationLink> links = new HashMap<>();
        for (IdpOrganizationLink link : OrganizationMigrationSupport.getIdpOrganizationLinks(connection, defaultSchema)) {
            links.put(link.idpInternalId(), link);
        }

        List<String> stmts = new ArrayList<>();
        populateOrgIdentityProvider(dialect, defaultSchema, links, stmts);
        populateDomainIdpRouting(connection, dialect, defaultSchema, links, stmts);
        cleanupIdpConfig(dialect, defaultSchema, stmts);
        return stmts;
    }

    private void populateOrgIdentityProvider(SqlDialect dialect, String schema, Map<String, IdpOrganizationLink> links,
            List<String> stmts) {
        String orgIdpTable = dialect.qualify("ORG_IDENTITY_PROVIDER", schema);

        for (IdpOrganizationLink link : links.values()) {
            stmts.add("INSERT INTO " + orgIdpTable
                    + " (ORGANIZATION_ID, IDENTITY_PROVIDER_ID, AUTO_MEMBERSHIP, MEMBERSHIP_TYPE) VALUES ("
                    + dialect.literal(link.organizationId()) + ", "
                    + dialect.literal(link.idpInternalId()) + ", "
                    + dialect.trueLiteral() + ", 'MANAGED')");
        }
    }

    private void populateDomainIdpRouting(Connection conn, SqlDialect dialect, String schema,
            Map<String, IdpOrganizationLink> links, List<String> stmts) throws SQLException {
        String ipcTable = dialect.qualify("IDENTITY_PROVIDER_CONFIG", schema);
        String orgDomainTable = dialect.qualify("ORG_DOMAIN", schema);
        String orgTable = dialect.qualify("ORG", schema);

        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.IDENTITY_PROVIDER_ID, c.VALUE FROM " + ipcTable
                        + " c WHERE c.NAME = 'kc.org.domain'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String idpInternalId = rs.getString(1);
                String domainValue = rs.getString(2);

                IdpOrganizationLink link = links.get(idpInternalId);
                if (link == null) {
                    // the IdP is not linked to an organization, so there is no domain to route
                    continue;
                }

                boolean autoRedirect = isEmailMatchEnabled(conn, dialect, schema, idpInternalId);

                if (!"ANY".equals(domainValue)) {
                    // Specific domain name — look up ORG_DOMAIN.ID scoped by the IdP's realm. Join through ORG
                    // instead of ORG_DOMAIN.REALM_ID: when a script is generated, this runs against the pre-upgrade
                    // database where ORG_DOMAIN.REALM_ID does not exist yet.
                    try (PreparedStatement domLookup = conn.prepareStatement(
                            "SELECT dom.ID FROM " + orgDomainTable + " dom"
                                    + " JOIN " + orgTable + " o ON o.ID = dom.ORG_ID"
                                    + " WHERE dom.NAME = ? AND o.ID = ? AND o.REALM_ID = ?")) {
                        domLookup.setString(1, domainValue);
                        domLookup.setString(2, link.organizationId());
                        domLookup.setString(3, link.realmId());
                        try (ResultSet domRs = domLookup.executeQuery()) {
                            if (domRs.next()) {
                                stmts.add(routeDomainSql(dialect, orgDomainTable, idpInternalId, autoRedirect,
                                        domRs.getString(1)));
                            }
                        }
                    }
                } else {
                    // ANY — set IDP_ID for all org domains not in the exclusion list
                    Set<String> excludedDomains = getExcludedDomains(conn, dialect, schema, idpInternalId);
                    setIdpForOrgDomains(conn, dialect, schema, link, excludedDomains, autoRedirect, stmts);
                }
            }
        }
    }

    private static String routeDomainSql(SqlDialect dialect, String orgDomainTable, String idpInternalId,
            boolean autoRedirect, String domainId) {
        return "UPDATE " + orgDomainTable
                + " SET IDP_ID = " + dialect.literal(idpInternalId)
                + ", AUTO_REDIRECT = " + dialect.literal(autoRedirect)
                + " WHERE ID = " + dialect.literal(domainId);
    }

    private Set<String> getExcludedDomains(Connection conn, SqlDialect dialect, String schema, String idpInternalId)
            throws SQLException {
        String ipcTable = dialect.qualify("IDENTITY_PROVIDER_CONFIG", schema);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.VALUE FROM " + ipcTable
                        + " c WHERE c.IDENTITY_PROVIDER_ID = ? AND c.NAME = 'kc.org.excluded.domains'")) {
            ps.setString(1, idpInternalId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String value = rs.getString(1);
                    if (value != null && !value.isEmpty()) {
                        Set<String> result = new HashSet<>();
                        for (String d : value.split(",")) {
                            String trimmed = d.trim();
                            if (!trimmed.isEmpty()) {
                                result.add(trimmed);
                            }
                        }
                        return result;
                    }
                }
            }
        }
        return Collections.emptySet();
    }

    private boolean isEmailMatchEnabled(Connection conn, SqlDialect dialect, String schema, String idpInternalId)
            throws SQLException {
        String ipcTable = dialect.qualify("IDENTITY_PROVIDER_CONFIG", schema);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.VALUE FROM " + ipcTable
                        + " c WHERE c.IDENTITY_PROVIDER_ID = ?"
                        + " AND c.NAME = 'kc.org.broker.redirect.mode.email-matches'")) {
            ps.setString(1, idpInternalId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Boolean.parseBoolean(rs.getString(1));
                }
            }
        }
        return false;
    }

    private void setIdpForOrgDomains(Connection conn, SqlDialect dialect, String schema, IdpOrganizationLink link,
            Set<String> excludedDomains, boolean autoRedirect, List<String> stmts) throws SQLException {
        String orgDomainTable = dialect.qualify("ORG_DOMAIN", schema);

        // Do not filter on ORG_DOMAIN.IDP_ID: that column is added by an earlier change-set of the same release, so it
        // is absent on the pre-upgrade database that a script is generated against. The updates are only queued here,
        // so the column holds no routing yet when this task runs during an automatic migration either.
        // Excluded domains need no row: they are simply not routed to the IdP, and a row owned by one organization
        // would clash with the same exclusion of another organization of the realm (UK_ORG_DOMAIN_REALM_NAME).
        try (PreparedStatement domPs = conn.prepareStatement(
                "SELECT d.ID, d.NAME FROM " + orgDomainTable + " d WHERE d.ORG_ID = ?")) {
            domPs.setString(1, link.organizationId());
            try (ResultSet domRs = domPs.executeQuery()) {
                while (domRs.next()) {
                    String domainId = domRs.getString(1);
                    String domainName = domRs.getString(2);
                    if (!excludedDomains.contains(domainName)) {
                        stmts.add(routeDomainSql(dialect, orgDomainTable, link.idpInternalId(), autoRedirect,
                                domainId));
                    }
                }
            }
        }
    }

    private void cleanupIdpConfig(SqlDialect dialect, String schema, List<String> stmts) {
        String ipcTable = dialect.qualify("IDENTITY_PROVIDER_CONFIG", schema);
        stmts.add("DELETE FROM " + ipcTable + " WHERE NAME = 'kc.org.domain'");
        stmts.add("DELETE FROM " + ipcTable + " WHERE NAME = 'kc.org.excluded.domains'");
        stmts.add("DELETE FROM " + ipcTable + " WHERE NAME = 'kc.org.broker.redirect.mode.email-matches'");
    }
}
