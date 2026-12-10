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
package org.keycloak.connections.jpa.updater.jdbc;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;

import org.junit.Assert;
import org.junit.Test;

/**
 * Tests for the table reference helpers of {@link SqlDialect} and for {@link SqlDialect#currentSchema(Connection)}.
 */
public class SqlDialectTest {

    // -------------------------------------------------------------------------
    // qualify
    // -------------------------------------------------------------------------

    @Test
    public void qualifyNamesAPlainSchemaForEveryDialect() {
        Assert.assertEquals("kc.T", SqlDialect.POSTGRESQL.qualify("T", "kc"));
        Assert.assertEquals("kc.T", SqlDialect.ORACLE.qualify("T", "kc"));
        Assert.assertEquals("kc.T", SqlDialect.MYSQL.qualify("T", "kc"));
        Assert.assertEquals("kc.T", SqlDialect.MSSQL.qualify("T", "kc"));
    }

    @Test
    public void qualifyWithoutSchemaUsesTheTableAlone() {
        for (SqlDialect dialect : SqlDialect.values()) {
            Assert.assertEquals(dialect.name(), "T", dialect.qualify("T", null));
            Assert.assertEquals(dialect.name(), "T", dialect.qualify("T", ""));
            Assert.assertEquals(dialect.name(), "T", dialect.qualify("T", "  "));
        }
    }

    @Test
    public void qualifyOmitsASchemaThatNeedsQuotingExceptOnSqlServer() {
        // the schema is applied with Connection.setSchema, except on SQL Server which has no session level switch
        Assert.assertEquals("T", SqlDialect.POSTGRESQL.qualify("T", "my-schema"));
        Assert.assertEquals("T", SqlDialect.ORACLE.qualify("T", "my-schema"));
        Assert.assertEquals("[my-schema].T", SqlDialect.MSSQL.qualify("T", "my-schema"));
    }

    @Test
    public void qualifyQuotesATableThatIsNotAPlainIdentifier() {
        Assert.assertEquals("\"my-table\"", SqlDialect.POSTGRESQL.qualify("my-table", null));
        Assert.assertEquals("kc.\"my-table\"", SqlDialect.POSTGRESQL.qualify("my-table", "kc"));
        Assert.assertEquals("`my-table`", SqlDialect.MYSQL.qualify("my-table", null));
        Assert.assertEquals("kc.[my-table]", SqlDialect.MSSQL.qualify("my-table", "kc"));
        Assert.assertEquals("[my-schema].[my-table]", SqlDialect.MSSQL.qualify("my-table", "my-schema"));
    }

    @Test
    public void qualifyDoesNotQuoteAPlainTable() {
        Assert.assertEquals("DATABASECHANGELOG_MY_EXT", SqlDialect.POSTGRESQL.qualify("DATABASECHANGELOG_MY_EXT", null));
    }

    // -------------------------------------------------------------------------
    // tableRef
    // -------------------------------------------------------------------------

    @Test
    public void tableRefQuotesATableThatIsNotAPlainIdentifier() {
        Assert.assertEquals("\"my-table\"", SqlDialect.POSTGRESQL.tableRef("my-table", "kc"));
        Assert.assertEquals("`my-table`", SqlDialect.MARIADB.tableRef("my-table", null));
        Assert.assertEquals("[my-table]", SqlDialect.MSSQL.tableRef("my-table", null));
        Assert.assertEquals("kc.[my-table]", SqlDialect.MSSQL.tableRef("my-table", "kc"));
        Assert.assertEquals("[my-schema].[my-table]", SqlDialect.MSSQL.tableRef("my-table", "my-schema"));
    }

    @Test
    public void tableRefLeavesAnEmptyTableUntouched() {
        Assert.assertNull(SqlDialect.MSSQL.tableRef(null, "kc"));
        Assert.assertEquals("", SqlDialect.POSTGRESQL.tableRef("", "kc"));
        Assert.assertEquals(" ", SqlDialect.MSSQL.tableRef(" ", "kc"));
    }

    // -------------------------------------------------------------------------
    // currentSchema
    // -------------------------------------------------------------------------

    @Test
    public void currentSchemaOfH2IsTheConnectionSchema() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:dialect_test;DB_CLOSE_DELAY=-1", "sa", "")) {
            Assert.assertEquals(SqlDialect.H2, SqlDialect.of(connection));
            Assert.assertEquals("PUBLIC", SqlDialect.H2.currentSchema(connection));
        }
    }

    @Test
    public void currentSchemaOfPostgreSqlIsTheConnectionSchema() throws Exception {
        Assert.assertEquals("public", SqlDialect.POSTGRESQL.currentSchema(connection("getSchema", "public")));
    }

    @Test
    public void currentSchemaOfMySqlAndMariaDbIsTheCatalog() throws Exception {
        Assert.assertEquals("keycloak", SqlDialect.MYSQL.currentSchema(connection("getCatalog", "keycloak")));
        Assert.assertEquals("keycloak", SqlDialect.MARIADB.currentSchema(connection("getCatalog", "keycloak")));
    }

    @Test
    public void currentSchemaOfOracleIsTheConnectedUser() throws Exception {
        Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                    if ("getMetaData".equals(method.getName())) {
                        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { DatabaseMetaData.class },
                                (p, m, a) -> "getUserName".equals(m.getName()) ? "KEYCLOAK" : null);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        Assert.assertEquals("KEYCLOAK", SqlDialect.ORACLE.currentSchema(connection));
    }

    @Test
    public void currentSchemaOfOtherDialectsIsUnknown() throws Exception {
        Assert.assertNull(SqlDialect.OTHER.currentSchema(connection("getSchema", "ignored")));
    }

    private Connection connection(String method, String value) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
                (proxy, m, args) -> {
                    if (method.equals(m.getName())) {
                        return value;
                    }
                    throw new UnsupportedOperationException(m.getName());
                });
    }
}
