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

package org.keycloak.connections.jpa.updater.liquibase.custom;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.statement.SqlStatement;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The backfill of {@code IDENTITY_PROVIDER.DISPLAY_NAME_KEY} runs against the pre-upgrade database: in a manual migration
 * script the column is only added by an earlier statement of the same script, so the task must not read it.
 */
public class JpaUpdate27_0_0_IdentityProviderDisplayNameKeyTest {

    @Test
    public void keysAreComputedBeforeTheColumnExistsAndApplyAfterwards() throws Exception {
        try (Connection connection = open()) {
            execute(connection,
                    "CREATE TABLE REALM (ID VARCHAR(36) PRIMARY KEY)",
                    "INSERT INTO REALM VALUES ('master')",
                    "CREATE TABLE IDENTITY_PROVIDER (INTERNAL_ID VARCHAR(36) PRIMARY KEY, REALM_ID VARCHAR(36), PROVIDER_ALIAS VARCHAR(255), PROVIDER_DISPLAY_NAME VARCHAR(255))",
                    "INSERT INTO IDENTITY_PROVIDER VALUES ('corp', 'master', 'corp', 'Corporate SSO')",
                    // an existing duplicate: it is kept and gets the same key
                    "INSERT INTO IDENTITY_PROVIDER VALUES ('corp-dup', 'master', 'corp-dup', CHAR(9) || 'corporate sso' || CHAR(10))",
                    "INSERT INTO IDENTITY_PROVIDER VALUES ('turkish', 'master', 'turkish', ' ' || CHAR(304) || 'dP ')",
                    "INSERT INTO IDENTITY_PROVIDER VALUES ('blank', 'master', 'blank', '   ')",
                    "INSERT INTO IDENTITY_PROVIDER VALUES ('no-name', 'master', 'no-name', NULL)");

            Database database = database(connection);
            SqlStatement[] statements = new JpaUpdate27_0_0_IdentityProviderDisplayNameKey().generateStatements(database);
            // blank and missing display names are not checked, so they get no key
            assertEquals(3, statements.length);

            execute(connection, "ALTER TABLE IDENTITY_PROVIDER ADD DISPLAY_NAME_KEY VARCHAR(255)");
            database.execute(statements, List.of());
            connection.commit();

            Map<String, String> keys = keys(connection);
            assertEquals("corporate sso", keys.get("corp"));
            assertEquals("corporate sso", keys.get("corp-dup"));
            assertEquals("idp", keys.get("turkish"));
            assertNull(keys.get("blank"));
            assertNull(keys.get("no-name"));
            assertEquals(5, keys.size());
        }
    }

    @Test
    public void emptyRealmNeedsNoStatements() throws Exception {
        try (Connection connection = open()) {
            execute(connection,
                    "CREATE TABLE REALM (ID VARCHAR(36) PRIMARY KEY)",
                    "INSERT INTO REALM VALUES ('master')",
                    "CREATE TABLE IDENTITY_PROVIDER (INTERNAL_ID VARCHAR(36) PRIMARY KEY, REALM_ID VARCHAR(36), PROVIDER_ALIAS VARCHAR(255), PROVIDER_DISPLAY_NAME VARCHAR(255))");

            assertEquals(0, new JpaUpdate27_0_0_IdentityProviderDisplayNameKey().generateStatements(database(connection)).length);
        }
    }

    private static Map<String, String> keys(Connection connection) throws Exception {
        Map<String, String> keys = new HashMap<>();
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT INTERNAL_ID, DISPLAY_NAME_KEY FROM IDENTITY_PROVIDER")) {
            while (rs.next()) {
                keys.put(rs.getString(1), rs.getString(2));
            }
        }
        return keys;
    }

    private static Connection open() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";NON_KEYWORDS=VALUE";
        Connection connection = DriverManager.getConnection(url, "sa", "");
        connection.setAutoCommit(false);
        return connection;
    }

    private static Database database(Connection connection) throws Exception {
        return DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
    }

    private static void execute(Connection connection, String... sql) throws Exception {
        try (Statement st = connection.createStatement()) {
            for (String s : sql) {
                st.execute(s);
            }
        }
        connection.commit();
    }
}
