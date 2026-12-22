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

import java.io.StringReader;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;

import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.AppendOp;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.ModifySqlRule;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

public class SqlDialectFilterTest {

    @Test
    public void exclusionOnlyFilterAppliesUnlessExcluded() {
        Assert.assertFalse(SqlDialect.ORACLE.matchesDbmsFilter("!oracle"));
        Assert.assertTrue(SqlDialect.POSTGRESQL.matchesDbmsFilter("!oracle"));
        Assert.assertTrue(SqlDialect.MSSQL.matchesDbmsFilter("!oracle,!mysql"));
        Assert.assertFalse(SqlDialect.MYSQL.matchesDbmsFilter("!oracle,!mysql"));
    }

    @Test
    public void positiveFilterAppliesOnlyToListedDialects() {
        Assert.assertTrue(SqlDialect.MSSQL.matchesDbmsFilter("mssql"));
        Assert.assertTrue(SqlDialect.MYSQL.matchesDbmsFilter("mysql, mariadb"));
        Assert.assertFalse(SqlDialect.POSTGRESQL.matchesDbmsFilter("mysql, mariadb"));
        Assert.assertFalse(SqlDialect.MYSQL.matchesDbmsFilter("mysql, !mysql"));
        Assert.assertTrue(SqlDialect.ORACLE.matchesDbmsFilter(List.of("oracle", "!mysql")));
    }

    @Test
    public void modifySqlWithExclusionOnlyFilter() {
        List<ModifySqlRule> rules = List.of(new ModifySqlRule("!oracle", List.of(new AppendOp(" X"))));
        Assert.assertEquals("SELECT 1 X", ChangelogSqlGenerator.applyModifySql("SELECT 1", rules, SqlDialect.POSTGRESQL));
        Assert.assertEquals("SELECT 1", ChangelogSqlGenerator.applyModifySql("SELECT 1", rules, SqlDialect.ORACLE));
    }

    @Test
    public void sqlServerLiteralsAreUnicode() {
        Assert.assertEquals("N'caf\u00e9''s'", SqlDialect.MSSQL.literal("caf\u00e9's"));
        Assert.assertEquals("'caf\u00e9'", SqlDialect.POSTGRESQL.literal("caf\u00e9"));
        Assert.assertEquals("'a\\\\b'", SqlDialect.MYSQL.literal("a\\b"));
    }

    @Test
    public void onlySqlServerQualifiesTables() {
        Assert.assertEquals("kc.T", SqlDialect.MSSQL.tableRef("T", "kc"));
        Assert.assertEquals("[my-schema].T", SqlDialect.MSSQL.tableRef("T", "my-schema"));
        Assert.assertEquals("T", SqlDialect.MSSQL.tableRef("T", null));
        Assert.assertEquals("T", SqlDialect.MSSQL.tableRef("T", " "));
        Assert.assertEquals("T", SqlDialect.POSTGRESQL.tableRef("T", "kc"));
        Assert.assertEquals("T", SqlDialect.ORACLE.tableRef("T", "kc"));
    }

    @Test
    public void generatedSqlServerStatementsNameTheSchema() throws Exception {
        Element drop = parse("<dropColumn tableName=\"T\" columnName=\"C\"/>");
        List<String> sql = ChangelogSqlGenerator.generateSql(drop, SqlDialect.MSSQL, "kc", List.of());
        Assert.assertEquals(2, sql.size());
        Assert.assertTrue(sql.get(0), sql.get(0).contains("OBJECT_ID(N'kc.T')"));
        Assert.assertEquals("ALTER TABLE kc.T DROP COLUMN C", sql.get(1));
        Assert.assertEquals(List.of("ALTER TABLE T DROP COLUMN C"),
                ChangelogSqlGenerator.generateSql(drop, SqlDialect.POSTGRESQL, "kc", List.of()));

        Element fk = parse("<addForeignKeyConstraint baseTableName=\"A\" baseColumnNames=\"X\" constraintName=\"FK\""
                + " referencedTableName=\"B\" referencedColumnNames=\"ID\"/>");
        Assert.assertEquals(List.of("ALTER TABLE kc.A ADD CONSTRAINT FK FOREIGN KEY (X) REFERENCES kc.B (ID)"),
                ChangelogSqlGenerator.generateSql(fk, SqlDialect.MSSQL, "kc", List.of()));
        Assert.assertEquals(List.of("ALTER TABLE A ADD CONSTRAINT FK FOREIGN KEY (X) REFERENCES B (ID)"),
                ChangelogSqlGenerator.generateSql(fk, SqlDialect.MSSQL, null, List.of()));
    }

    private static Element parse(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(xml))).getDocumentElement();
    }
}
