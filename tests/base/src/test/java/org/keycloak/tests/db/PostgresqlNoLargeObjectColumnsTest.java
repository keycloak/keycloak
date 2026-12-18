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

package org.keycloak.tests.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.JpaConnectionProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;

/**
 * On PostgreSQL, a Liquibase BLOB is created as an oid that references a large object.
 * The large object is not removed when the row is deleted, and it is not supported by all PostgreSQL-compatible databases.
 * Use bytea for binary columns instead.
 */
@KeycloakIntegrationTest
@DatabaseTest
public class PostgresqlNoLargeObjectColumnsTest {

    @TestOnServer
    public void testNoOidColumns(KeycloakSession session) throws SQLException {
        var factory = (JpaConnectionProviderFactory) session.getKeycloakSessionFactory()
                .getProviderFactory(JpaConnectionProvider.class);

        try (Connection connection = factory.getConnection()) {
            Assumptions.assumeTrue(connection.getMetaData().getDatabaseProductName().toLowerCase().contains("postgresql"),
                    "Only PostgreSQL and compatible databases create large objects for oid columns");

            String schema = factory.getSchema();
            String sql = "SELECT table_name, column_name FROM information_schema.columns WHERE data_type = 'oid' AND table_schema = "
                    + (schema == null ? "current_schema()" : "?");

            List<String> columns = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (schema != null) {
                    statement.setString(1, schema);
                }
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        columns.add(rs.getString(1) + "." + rs.getString(2));
                    }
                }
            }

            Assertions.assertTrue(columns.isEmpty(), "Columns of type oid found, use bytea instead: " + columns);
        }
    }
}
