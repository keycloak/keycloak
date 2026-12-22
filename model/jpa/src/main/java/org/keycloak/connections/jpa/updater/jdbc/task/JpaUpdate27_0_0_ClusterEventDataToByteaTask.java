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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

import org.keycloak.connections.jpa.updater.jdbc.ChangeLogHistory;
import org.keycloak.connections.jpa.updater.jdbc.JpaMigrationTask;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.models.KeycloakSession;

public class JpaUpdate27_0_0_ClusterEventDataToByteaTask implements JpaMigrationTask {

    @Override
    public boolean isApplicable(Connection connection, String defaultSchema, SqlDialect dialect) {
        return dialect == SqlDialect.POSTGRESQL;
    }

    @Override
    public String getTaskId() {
        return "Convert CLUSTER_EVENT.EVENT_DATA to bytea";
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect) throws SQLException {
        // The column is BYTEA when the CLUSTER_EVENT table was created by the native engine (which maps
        // BLOB → BYTEA on PostgreSQL), including in a script exported for an empty or older database where the
        // column does not exist yet. Only emit the lo_get conversion when the existing column is OID, i.e. the
        // table was originally created by Liquibase.
        if (!isOid(connection, defaultSchema)) {
            return Collections.emptyList();
        }
        String table = dialect.qualify("CLUSTER_EVENT", defaultSchema);
        return List.of(
                "ALTER TABLE " + table + " ALTER COLUMN EVENT_DATA TYPE BYTEA USING lo_get(EVENT_DATA)"
        );
    }

    private static boolean isOid(Connection connection, String defaultSchema) throws SQLException {
        // Resolve the schema as the rest of the updater does: without one the lookup would span all schemas
        String catalog = ChangeLogHistory.metadataCatalog(connection, defaultSchema);
        String schema = ChangeLogHistory.escapePattern(connection, ChangeLogHistory.effectiveSchema(connection, defaultSchema));
        // PostgreSQL stores unquoted identifiers in lower case, so the metadata lookup must try both cases
        for (String[] names : new String[][] {
                { "cluster_event", "event_data" }, { "CLUSTER_EVENT", "EVENT_DATA" } }) {
            try (ResultSet rs = connection.getMetaData().getColumns(
                    catalog, schema, ChangeLogHistory.escapePattern(connection, names[0]),
                    ChangeLogHistory.escapePattern(connection, names[1]))) {
                if (rs.next()) {
                    return "oid".equalsIgnoreCase(rs.getString("TYPE_NAME"));
                }
            }
        }
        return false;
    }
}
