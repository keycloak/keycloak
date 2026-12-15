/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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
import java.util.List;
import java.util.Locale;

import org.keycloak.connections.jpa.updater.jdbc.ChangeLogHistory;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.models.OrganizationModel;

/**
 * Shared helpers of the migration tasks that read organization data from the database they run against. During manual
 * migration script generation that is the pre-upgrade database, which lacks every table and column added by earlier
 * change-sets of the script.
 */
final class OrganizationMigrationSupport {

    private OrganizationMigrationSupport() {
    }

    /**
     * Link of an identity provider to its organization, as stored before 26.8 when an IdP carried exactly one organization.
     */
    record IdpOrganizationLink(String idpInternalId, String realmId, String idpAlias, String organizationId) {
    }

    static boolean hasTable(Connection connection, String schema, String table) throws SQLException {
        return ChangeLogHistory.namedTableExists(connection, schema, table);
    }

    static boolean hasColumn(Connection connection, String schema, String table, String column) throws SQLException {
        String catalog = ChangeLogHistory.metadataCatalog(connection, schema);
        String effectiveSchema = ChangeLogHistory.escapePattern(connection,
                ChangeLogHistory.effectiveSchema(connection, schema));
        // Metadata lookups are case sensitive, so try the name as given and both cases
        for (String[] names : new String[][] { { table, column },
                { table.toLowerCase(Locale.ROOT), column.toLowerCase(Locale.ROOT) },
                { table.toUpperCase(Locale.ROOT), column.toUpperCase(Locale.ROOT) } }) {
            try (ResultSet rs = connection.getMetaData().getColumns(catalog, effectiveSchema,
                    ChangeLogHistory.escapePattern(connection, names[0]),
                    ChangeLogHistory.escapePattern(connection, names[1]))) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Reads the identity provider to organization links of the database the task reads from. Since 26.0.0 they are in
     * {@code IDENTITY_PROVIDER.ORGANIZATION_ID}. Before that they are in the {@code kc.org} entry of
     * {@code IDENTITY_PROVIDER_CONFIG}, which is what the pre-upgrade database still holds when a manual migration script
     * is generated from a 25.x starting version: the statements of the 26.0.0 migration are only part of the script.
     */
    static List<IdpOrganizationLink> getIdpOrganizationLinks(Connection connection, String schema)
            throws SQLException {
        SqlDialect dialect = SqlDialect.of(connection);
        String idpTable = dialect.qualify("IDENTITY_PROVIDER", schema);
        String sql;
        if (hasColumn(connection, schema, "IDENTITY_PROVIDER", "ORGANIZATION_ID")) {
            sql = "SELECT ip.INTERNAL_ID, ip.REALM_ID, ip.PROVIDER_ALIAS, ip.ORGANIZATION_ID FROM " + idpTable
                    + " ip WHERE ip.ORGANIZATION_ID IS NOT NULL";
        } else {
            String configTable = dialect.qualify("IDENTITY_PROVIDER_CONFIG", schema);
            sql = "SELECT ip.INTERNAL_ID, ip.REALM_ID, ip.PROVIDER_ALIAS, c.VALUE FROM " + idpTable + " ip"
                    + " JOIN " + configTable + " c ON c.IDENTITY_PROVIDER_ID = ip.INTERNAL_ID"
                    + " WHERE c.NAME = '" + OrganizationModel.ORGANIZATION_ATTRIBUTE + "'";
        }

        List<IdpOrganizationLink> links = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String organizationId = rs.getString(4);
                if (organizationId != null && !organizationId.isEmpty()) {
                    links.add(new IdpOrganizationLink(rs.getString(1), rs.getString(2), rs.getString(3),
                            organizationId));
                }
            }
        }
        return links;
    }
}
