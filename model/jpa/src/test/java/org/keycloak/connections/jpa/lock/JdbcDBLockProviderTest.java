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
package org.keycloak.connections.jpa.lock;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;

import org.junit.Assert;
import org.junit.Test;

/**
 * Tests of the DDL of the lock table, which is also part of the script exported for manual migration.
 */
public class JdbcDBLockProviderTest {

    @Test
    public void lockTableNameIsTheOneLiquibaseUsed() {
        // an existing installation keeps its lock table, so the name must not change
        Assert.assertEquals("DATABASECHANGELOGLOCK", JdbcDBLockProvider.LOCK_TABLE_NAME);
    }

    @Test
    public void createTableSqlPerDialect() {
        Assert.assertEquals("CREATE TABLE T (ID INT NOT NULL, LOCKED BOOLEAN NOT NULL, LOCKGRANTED TIMESTAMP WITHOUT TIME ZONE,"
                        + " LOCKEDBY VARCHAR(255), CONSTRAINT PK_DATABASECHANGELOGLOCK PRIMARY KEY (ID))",
                JdbcDBLockProvider.createTableSql(SqlDialect.POSTGRESQL, "T"));
        Assert.assertEquals("CREATE TABLE T (ID INT NOT NULL, LOCKED BIT(1) NOT NULL, LOCKGRANTED DATETIME,"
                        + " LOCKEDBY VARCHAR(255), CONSTRAINT PK_DATABASECHANGELOGLOCK PRIMARY KEY (ID))",
                JdbcDBLockProvider.createTableSql(SqlDialect.MYSQL, "T"));
        Assert.assertEquals(JdbcDBLockProvider.createTableSql(SqlDialect.MYSQL, "T"),
                JdbcDBLockProvider.createTableSql(SqlDialect.MARIADB, "T"));
        Assert.assertEquals("CREATE TABLE T (ID INT NOT NULL, LOCKED NUMBER(1) NOT NULL, LOCKGRANTED TIMESTAMP,"
                        + " LOCKEDBY VARCHAR2(255), CONSTRAINT PK_DATABASECHANGELOGLOCK PRIMARY KEY (ID))",
                JdbcDBLockProvider.createTableSql(SqlDialect.ORACLE, "T"));
        Assert.assertEquals("CREATE TABLE T (ID INT NOT NULL, LOCKED BIT NOT NULL, LOCKGRANTED DATETIME,"
                        + " LOCKEDBY VARCHAR(255), CONSTRAINT PK_DATABASECHANGELOGLOCK PRIMARY KEY (ID))",
                JdbcDBLockProvider.createTableSql(SqlDialect.MSSQL, "T"));
        Assert.assertEquals("CREATE TABLE T (ID INT NOT NULL, LOCKED BOOLEAN NOT NULL, LOCKGRANTED TIMESTAMP,"
                        + " LOCKEDBY VARCHAR(255), CONSTRAINT PK_DATABASECHANGELOGLOCK PRIMARY KEY (ID))",
                JdbcDBLockProvider.createTableSql(SqlDialect.H2, "T"));
    }

    @Test
    public void createTableSqlUsesTheQualifiedTableName() {
        Assert.assertTrue(JdbcDBLockProvider.createTableSql(SqlDialect.MSSQL, "kc.DATABASECHANGELOGLOCK")
                .startsWith("CREATE TABLE kc.DATABASECHANGELOGLOCK ("));
    }

    @Test
    public void createTableSqlIsValidOnH2() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
             Statement st = connection.createStatement()) {
            st.execute(JdbcDBLockProvider.createTableSql(SqlDialect.H2, JdbcDBLockProvider.LOCK_TABLE_NAME));
            st.execute("INSERT INTO DATABASECHANGELOGLOCK (ID, LOCKED) VALUES (1, FALSE)");
            try (ResultSet rs = st.executeQuery("SELECT LOCKED, LOCKGRANTED, LOCKEDBY FROM DATABASECHANGELOGLOCK WHERE ID = 1")) {
                Assert.assertTrue(rs.next());
                Assert.assertFalse(rs.getBoolean(1));
                Assert.assertNull(rs.getTimestamp(2));
                Assert.assertNull(rs.getString(3));
            }
            try {
                st.execute("INSERT INTO DATABASECHANGELOGLOCK (ID, LOCKED) VALUES (1, TRUE)");
                Assert.fail("The primary key must prevent a second lock record");
            } catch (java.sql.SQLException expected) {
                // the primary key is what protects against concurrent initialization of the lock record
            }
        }
    }
}
