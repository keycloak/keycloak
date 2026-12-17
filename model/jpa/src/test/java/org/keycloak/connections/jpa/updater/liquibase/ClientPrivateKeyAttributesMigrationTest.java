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

package org.keycloak.connections.jpa.updater.liquibase;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.keycloak.connections.jpa.updater.liquibase.custom.JpaUpdate27_0_0_RemoveLegacyClientAttributes;

import liquibase.Scope;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.executor.ExecutorService;
import liquibase.statement.SqlStatement;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ClientPrivateKeyAttributesMigrationTest {

    @Test
    public void removesOnlyExactPrivateKeySuffixWithCaseInsensitiveCollation() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";NON_KEYWORDS=VALUE;IGNORECASE=TRUE";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("CREATE TABLE REALM (ID VARCHAR(36) PRIMARY KEY)");
            statement.execute("INSERT INTO REALM VALUES ('realm')");
            statement.execute("CREATE TABLE CLIENT_ATTRIBUTES (CLIENT_ID VARCHAR(36) NOT NULL, NAME VARCHAR(255) NOT NULL, "
                    + "VALUE VARCHAR(2048), PRIMARY KEY (CLIENT_ID, NAME))");
            statement.execute("INSERT INTO CLIENT_ATTRIBUTES VALUES "
                    + "('client', 'saml.signing.private.key', 'signing'), "
                    + "('client', 'saml.encryption.private.key', 'encryption'), "
                    + "('client', 'jwt.credential.private.key', 'jwt'), "
                    + "('client', 'custom.prefix.private.key', 'custom'), "
                    + "('client', 'custom\\prefix.private.key', 'backslash in attribute name'), "
                    + "('client', 'custom.PRIVATE.KEY', 'case-sensitive keep'), "
                    + "('client', 'custom.notprivate.key', 'not suffix'), "
                    + "('client', 'saml.signing.certificate', 'certificate')");

            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            JpaUpdate27_0_0_RemoveLegacyClientAttributes migration = new JpaUpdate27_0_0_RemoveLegacyClientAttributes();
            SqlStatement[] sqlStatements = migration.generateStatements(database);
            assertEquals(1, sqlStatements.length);
            for (SqlStatement sqlStatement : sqlStatements) {
                Scope.getCurrentScope().getSingleton(ExecutorService.class)
                        .getExecutor(LiquibaseConstants.JDBC_EXECUTOR, database).execute(sqlStatement);
            }

            assertEquals(3, countRows(statement));
            List<String> remainingAttributes = new ArrayList<>();
            try (ResultSet resultSet = statement.executeQuery("SELECT NAME FROM CLIENT_ATTRIBUTES")) {
                while (resultSet.next()) {
                    remainingAttributes.add(resultSet.getString(1));
                }
            }
            remainingAttributes.sort(String::compareTo);
            assertEquals(List.of("custom.PRIVATE.KEY", "custom.notprivate.key", "saml.signing.certificate"), remainingAttributes);
        }
    }

    private static int countRows(Statement statement) throws Exception {
        try (ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM CLIENT_ATTRIBUTES")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

}
