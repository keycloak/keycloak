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
 * Migration task registered for the historic manifest class name {@code JpaUpdate26_8_0_IdpMapperOrganizationId}.
 * Records the target organization on every organization group IdP mapper. Until 26.8 the organization was implied by
 * the IdP, which carried exactly one organization; now an IdP can be linked to several, so the mapper has to name the
 * one it applies to.
 * <p>
 * Runs before {@code IDENTITY_PROVIDER.ORGANIZATION_ID} is dropped. The links are read with
 * {@link OrganizationMigrationSupport#getIdpOrganizationLinks}, which falls back to the legacy {@code kc.org} entry
 * when the column does not exist yet on the database a script is generated from.
 */
public class JpaUpdate26_8_0_IdpMapperOrganizationIdTask implements JpaMigrationTask {

    private static final String GROUP_TYPE = "groupType";
    private static final String ORGANIZATION_ID = "orgId";
    private static final String ORGANIZATION_GROUP_TYPE = "ORGANIZATION";

    @Override
    public String getTaskId() {
        return "Record the target organization on organization group IdP mappers";
    }

    @Override
    public boolean isApplicable(Connection connection, String defaultSchema, SqlDialect dialect) throws SQLException {
        // A database that predates organizations has no organization group mappers to migrate
        return JpaMigrationTask.super.isApplicable(connection, defaultSchema, dialect)
                && OrganizationMigrationSupport.hasTable(connection, defaultSchema, "ORG");
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect)
            throws SQLException {
        String mapperConfigTable = dialect.qualify("IDP_MAPPER_CONFIG", defaultSchema);
        String mapperTable = dialect.qualify("IDENTITY_PROVIDER_MAPPER", defaultSchema);
        List<String> stmts = new ArrayList<>();

        // realm id + IdP alias -> organization id
        Map<String, String> organizationByIdp = new HashMap<>();
        for (IdpOrganizationLink link : OrganizationMigrationSupport.getIdpOrganizationLinks(connection, defaultSchema)) {
            organizationByIdp.put(link.realmId() + '\0' + link.idpAlias(), link.organizationId());
        }

        Set<String> alreadyMigrated = getMappersWithOrganizationId(connection, mapperConfigTable);

        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT c.IDP_MAPPER_ID, c.VALUE, m.REALM_ID, m.IDP_ALIAS FROM " + mapperConfigTable + " c"
                        + " JOIN " + mapperTable + " m ON m.ID = c.IDP_MAPPER_ID"
                        + " WHERE c.NAME = ?")) {
            ps.setString(1, GROUP_TYPE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String mapperId = rs.getString(1);
                    // VALUE is a CLOB and Oracle rejects a plain equality against one, so the group type is
                    // compared here instead of in the WHERE clause
                    String groupType = rs.getString(2);
                    String organizationId = organizationByIdp.get(rs.getString(3) + '\0' + rs.getString(4));

                    if (organizationId == null || !ORGANIZATION_GROUP_TYPE.equals(groupType)
                            || alreadyMigrated.contains(mapperId)) {
                        continue;
                    }
                    stmts.add("INSERT INTO " + mapperConfigTable
                            + " (IDP_MAPPER_ID, NAME, VALUE) VALUES ("
                            + dialect.literal(mapperId) + ", "
                            + dialect.literal(ORGANIZATION_ID) + ", "
                            + dialect.literal(organizationId) + ")");
                    // a mapper cannot hold two groupType rows, but guard the (IDP_MAPPER_ID, NAME) primary key anyway
                    alreadyMigrated.add(mapperId);
                }
            }
        }
        return stmts;
    }

    private Set<String> getMappersWithOrganizationId(Connection conn, String mapperConfigTable)
            throws SQLException {
        Set<String> result = new HashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.IDP_MAPPER_ID FROM " + mapperConfigTable + " c WHERE c.NAME = ?")) {
            ps.setString(1, ORGANIZATION_ID);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
        }
        return result;
    }
}
