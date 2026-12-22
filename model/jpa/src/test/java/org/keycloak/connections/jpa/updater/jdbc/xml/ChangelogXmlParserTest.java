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

package org.keycloak.connections.jpa.updater.jdbc.xml;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.keycloak.connections.jpa.updater.jdbc.MigrationManifestLoader;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetStep;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ExpectedIndexDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;
import org.keycloak.connections.jpa.updater.jdbc.manifest.PreconditionDescriptor;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

public class ChangelogXmlParserTest {

    @Test
    public void testParseMasterChangelog() {
        MigrationManifest manifest = MigrationManifestLoader.loadFresh();
        Assert.assertNotNull(manifest);
        Assert.assertFalse("Change sets should not be empty", manifest.getChangeSets().isEmpty());
        Assert.assertTrue("Should have more than 240 change sets", manifest.getChangeSets().size() >= 240);

        Map<String, List<ExpectedIndexDescriptor>> expectedIndexes = manifest.getExpectedIndexes();
        Assert.assertNotNull(expectedIndexes);
        for (SqlDialect dialect : SqlDialect.values()) {
            if (dialect == SqlDialect.OTHER) {
                continue;
            }
            List<ExpectedIndexDescriptor> indexes = expectedIndexes.get(dialect.manifestKey());
            Assert.assertNotNull("Expected indexes for " + dialect, indexes);
            Assert.assertTrue("Should have expected indexes for " + dialect, indexes.size() >= 70);
        }

        // Verify some known change sets exist
        boolean found27AccountThemes = false;
        boolean found27LoginThemes = false;
        boolean found27Bytea = false;
        boolean found27Workflow = false;
        boolean found27OidcIssuer = false;

        for (ChangeSetDescriptor cs : manifest.getChangeSets()) {
            Assert.assertNotNull("ID should not be null", cs.getId());
            Assert.assertNotNull("Author should not be null", cs.getAuthor());
            Assert.assertNotNull("ChangeLogFile should not be null", cs.getChangeLogFile());

            for (ChangeSetStep step : cs.getSteps()) {
                if ("customTask".equals(step.getType())) {
                    if (step.getClassName() != null && step.getClassName().contains("JpaUpdate27_0_0_AccountThemes")) {
                        found27AccountThemes = true;
                    }
                    if (step.getClassName() != null && step.getClassName().contains("JpaUpdate27_0_0_LoginThemes")) {
                        found27LoginThemes = true;
                    }
                    if (step.getClassName() != null && step.getClassName().contains("JpaUpdate27_0_0_ClusterEventDataToBytea")) {
                        found27Bytea = true;
                    }
                    if (step.getClassName() != null && step.getClassName().contains("JpaUpdate27_0_0_WorkflowStateResourceTypeBackfill")) {
                        found27Workflow = true;
                    }
                    if (step.getClassName() != null && step.getClassName().contains("JpaUpdate27_0_0_OidcIssuerMigration")) {
                        found27OidcIssuer = true;
                    }
                }
            }
        }

        Assert.assertTrue("Should find 27.0.0 AccountThemes custom task", found27AccountThemes);
        Assert.assertTrue("Should find 27.0.0 LoginThemes custom task", found27LoginThemes);
        Assert.assertTrue("Should find 27.0.0 Bytea custom task", found27Bytea);
        Assert.assertTrue("Should find 27.0.0 Workflow custom task", found27Workflow);
        Assert.assertTrue("Should find 27.0.0 OidcIssuer custom task", found27OidcIssuer);
    }

    @Test
    public void testStatementsGeneratedForAllDialects() {
        MigrationManifest manifest = MigrationManifestLoader.loadFresh();
        for (ChangeSetDescriptor cs : manifest.getChangeSets()) {
            for (ChangeSetStep step : cs.getSteps()) {
                if ("sql".equals(step.getType()) || "createIndex".equals(step.getType())) {
                    Map<String, List<String>> stmts = step.getStatements();
                    Assert.assertNotNull("Statements map should not be null for change-set " + cs.getId(), stmts);
                    Assert.assertFalse("Statements should not be empty for change-set " + cs.getId(), stmts.isEmpty());
                    for (Map.Entry<String, List<String>> entry : stmts.entrySet()) {
                        for (String sql : entry.getValue()) {
                            Assert.assertNotNull(sql);
                            Assert.assertFalse("SQL statement should not be blank in " + cs.getId(), sql.isBlank());
                        }
                    }
                }
            }
        }
    }

    private static Element parseXml(String xml) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(false);
            DocumentBuilder db = dbf.newDocumentBuilder();
            Document doc = db.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            return doc.getDocumentElement();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnsupportedChangelogElement() {
        ChangelogSqlGenerator.generateSql(parseXml("<unsupportedTag tableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCreateTableMissingColumns() {
        ChangelogSqlGenerator.generateSql(parseXml("<createTable tableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCreateTableMissingTableName() {
        ChangelogSqlGenerator.generateSql(parseXml("<createTable><column name=\"ID\" type=\"VARCHAR(36)\"/></createTable>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testDropTableMissingTableName() {
        ChangelogSqlGenerator.generateSql(parseXml("<dropTable/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testAddColumnMissingColumns() {
        ChangelogSqlGenerator.generateSql(parseXml("<addColumn tableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testDropColumnMissingColumnName() {
        ChangelogSqlGenerator.generateSql(parseXml("<dropColumn tableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCreateIndexMissingColumns() {
        ChangelogSqlGenerator.generateSql(parseXml("<createIndex tableName=\"FOO\" indexName=\"IDX_FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCreateIndexColumnMissingNameAndValueComputed() {
        ChangelogSqlGenerator.generateSql(parseXml("<createIndex tableName=\"FOO\" indexName=\"IDX_FOO\"><column/></createIndex>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testDropIndexMissingIndexName() {
        ChangelogSqlGenerator.generateSql(parseXml("<dropIndex tableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testAddForeignKeyMissingAttributes() {
        ChangelogSqlGenerator.generateSql(parseXml("<addForeignKeyConstraint baseTableName=\"FOO\"/>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUpdateMissingColumns() {
        ChangelogSqlGenerator.generateSql(parseXml("<update tableName=\"FOO\"><where>ID = '1'</where></update>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUpdateUnmatchedWhereParams() {
        ChangelogSqlGenerator.generateSql(parseXml("<update tableName=\"FOO\"><column name=\"NAME\" value=\"bar\"/><where>ID = '1'</where><whereParams><param value=\"baz\"/></whereParams></update>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUpdateUnreplacedPlaceholder() {
        ChangelogSqlGenerator.generateSql(parseXml("<update tableName=\"FOO\"><column name=\"NAME\" value=\"bar\"/><where>ID = ? AND NAME = ?</where><whereParams><param value=\"baz\"/></whereParams></update>"), SqlDialect.POSTGRESQL, Collections.emptyList());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnknownPreconditionTag() {
        String xml = "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><preConditions><unknownPrecondition/></preConditions></changeSet></databaseChangeLog>";
        ClassLoader cl = new ClassLoader() {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
            }
        };
        ChangelogXmlParser.parse("test.xml", cl);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnknownModifySqlTag() {
        String xml = "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><modifySql><unknownOp/></modifySql></changeSet></databaseChangeLog>";
        ClassLoader cl = new ClassLoader() {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
            }
        };
        ChangelogXmlParser.parse("test.xml", cl);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomChangeMissingClass() {
        String xml = "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><customChange/></changeSet></databaseChangeLog>";
        ClassLoader cl = new ClassLoader() {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
            }
        };
        ChangelogXmlParser.parse("test.xml", cl);
    }

    private static ClassLoader classLoaderOf(String xml) {
        return new ClassLoader() {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnsupportedTopLevelElement() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><includeAll path=\"foo\"/></databaseChangeLog>"));
    }

    @Test
    public void testCustomPreconditionIsNotSupported() {
        assertRejected("<databaseChangeLog><changeSet id=\"1\" author=\"test\"><preConditions>"
                + "<customPrecondition className=\"com.acme.MyPrecondition\"/></preConditions>"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>", "customPrecondition");
    }

    @Test
    public void testChangeSetPersistedPreconditionAttributesAreParsed() {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(
                "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><preConditions>"
                + "<changeSetPersisted id=\"a\" author=\"b\" changeLogFile=\"c.xml\"/></preConditions>"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
        PreconditionDescriptor cond = manifest.getChangeSets().get(0).getPreConditions().getConditions().get(0);
        Assert.assertEquals("changeSetPersisted", cond.getType());
        Assert.assertEquals("a", cond.getChangeSetId());
        Assert.assertEquals("b", cond.getChangeSetAuthor());
        Assert.assertEquals("c.xml", cond.getChangeSetFile());
    }

    @Test
    public void testChangeSetPersistedPreconditionRequiresAllAttributes() {
        assertRejected("<databaseChangeLog><changeSet id=\"1\" author=\"test\"><preConditions>"
                + "<changeSetPersisted id=\"a\"/></preConditions>"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>", "changeSetPersisted");
    }

    @Test
    public void testLogicalFilePathUsedAsChangeLogFile() {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(
                "<databaseChangeLog logicalFilePath=\"META-INF/logical.xml\"><changeSet id=\"1\" author=\"test\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
        Assert.assertEquals("META-INF/logical.xml", manifest.getChangeSets().get(0).getChangeLogFile());
    }

    @Test
    public void testResourcePathUsedAsChangeLogFileByDefault() {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(
                "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
        Assert.assertEquals("test.xml", manifest.getChangeSets().get(0).getChangeLogFile());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRunAlwaysRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\" runAlways=\"true\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRunOnChangeRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\" runOnChange=\"true\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testIgnoreRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\" ignore=\"true\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testFailOnErrorFalseRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\" failOnError=\"false\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRunWithRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\" runWith=\"shell\">"
                + "<dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testValidCheckSumRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\">"
                + "<validCheckSum>7:abc</validCheckSum><dropTable tableName=\"FOO\"/></changeSet></databaseChangeLog>"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRollbackRejected() {
        ChangelogXmlParser.parse("test.xml", classLoaderOf("<databaseChangeLog><changeSet id=\"1\" author=\"test\">"
                + "<dropTable tableName=\"FOO\"/><rollback><dropTable tableName=\"BAR\"/></rollback></changeSet></databaseChangeLog>"));
    }

    private static void assertRejected(String changelog, String... messageParts) {
        try {
            ChangelogXmlParser.parse("test.xml", classLoaderOf(changelog));
            Assert.fail("Expected the changelog to be rejected");
        } catch (IllegalArgumentException e) {
            for (String part : messageParts) {
                Assert.assertTrue("'" + part + "' not in: " + e.getMessage(), e.getMessage().contains(part));
            }
        }
    }

    private static String changeSet(String attributes, String body) {
        return "<databaseChangeLog><changeSet id=\"1\" author=\"test\" " + attributes + ">" + body
                + "</changeSet></databaseChangeLog>";
    }

    @Test
    public void testUnsupportedChangeSetAttributesRejected() {
        for (String attribute : new String[] { "context=\"prod\"", "labels=\"a\"", "failOnError=\"true\"",
                "runInTransaction=\"false\"", "ignore=\"false\"", "objectQuotingStrategy=\"QUOTE_ALL_OBJECTS\"" }) {
            assertRejected(changeSet(attribute, "<dropTable tableName=\"FOO\"/>"), "Unsupported attribute",
                    attribute.substring(0, attribute.indexOf('=')), "id=\"1\"");
        }
    }

    @Test
    public void testUnsupportedChangeAttributeRejected() {
        assertRejected(changeSet("", "<createTable tableName=\"FOO\" schemaName=\"S\"><column name=\"A\" type=\"INT\"/></createTable>"),
                "schemaName", "createTable");
        assertRejected(changeSet("", "<createTable tableName=\"FOO\"><column name=\"A\" type=\"INT\" remarks=\"x\"/></createTable>"),
                "remarks", "column");
        assertRejected(changeSet("", "<createTable tableName=\"FOO\"><column name=\"A\" type=\"INT\"><constraints unique=\"true\"/></column></createTable>"),
                "unique", "constraints");
        assertRejected(changeSet("", "<addColumn tableName=\"FOO\"><column name=\"A\" type=\"INT\"><constraints primaryKey=\"true\"/></column></addColumn>"),
                "primaryKey");
    }

    @Test
    public void testUnsupportedChildElementRejected() {
        assertRejected(changeSet("", "<comment>text</comment><dropTable tableName=\"FOO\"/>"), "<comment>");
        assertRejected(changeSet("", "<dropTable tableName=\"FOO\"><column name=\"A\"/></dropTable>"), "<column>", "dropTable");
        assertRejected(changeSet("", "<delete tableName=\"FOO\"><where>A = 1</where><whereParams/><extra/></delete>"), "<whereParams>");
    }

    @Test
    public void testUnsupportedRootAndIncludeAttributesRejected() {
        assertRejected("<databaseChangeLog objectQuotingStrategy=\"LEGACY\"/>", "objectQuotingStrategy", "databaseChangeLog");
        assertRejected("<databaseChangeLog><include file=\"x.xml\" context=\"prod\"/></databaseChangeLog>", "context", "include");
        assertRejected("<databaseChangeLog><property name=\"a\" value=\"b\"/></databaseChangeLog>", "<property>");
        assertRejected("<changelog/>", "databaseChangeLog");
    }

    @Test
    public void testUnsupportedPreconditionAttributesRejected() {
        assertRejected(changeSet("", "<preConditions onError=\"HALT\"><tableExists tableName=\"FOO\"/></preConditions>"), "onError");
        assertRejected(changeSet("", "<preConditions><tableExists tableName=\"FOO\" schemaName=\"S\"/></preConditions>"), "schemaName");
        assertRejected(changeSet("", "<preConditions><not><tableExists tableName=\"FOO\" schemaName=\"S\"/></not></preConditions>"), "schemaName");
    }

    @Test
    public void testNestedPreconditionsAccepted() {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(changeSet("",
                "<preConditions onFail=\"MARK_RAN\" onSqlOutput=\"TEST\" onFailMessage=\"m\"><or><not><dbms type=\"oracle\"/></not>"
                + "<and><tableExists tableName=\"FOO\"/><columnExists tableName=\"FOO\" columnName=\"A\"/></and></or></preConditions>"
                + "<dropTable tableName=\"FOO\"/>")));
        Assert.assertEquals(1, manifest.getChangeSets().size());
    }

    private static List<String> rawSql(String attributes, String body) {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(
                "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><sql " + attributes + ">" + body
                + "</sql></changeSet></databaseChangeLog>"));
        return manifest.getChangeSets().get(0).getSteps().get(0).getStatements().get(SqlDialect.POSTGRESQL.manifestKey());
    }

    @Test
    public void testRawSqlIsSplitOnSemicolon() {
        Assert.assertEquals(List.of("UPDATE FOO SET A = 1", "DELETE FROM BAR"),
                rawSql("", "UPDATE FOO SET A = 1;\nDELETE FROM BAR;\n"));
    }

    @Test
    public void testRawSqlSingleStatementUnchanged() {
        Assert.assertEquals(List.of("UPDATE FOO SET A = 1"), rawSql("", "  UPDATE FOO SET A = 1  "));
    }

    @Test
    public void testRawSqlDelimiterInsideQuotesIsKept() {
        Assert.assertEquals(List.of("UPDATE FOO SET A = 'x;y', B = \"p;q\", C = 'it''s;ok'"),
                rawSql("", "UPDATE FOO SET A = 'x;y', B = &quot;p;q&quot;, C = 'it''s;ok';"));
    }

    @Test
    public void testRawSqlCommentsAreStrippedByDefault() {
        Assert.assertEquals(List.of("UPDATE FOO SET A = 1", "DELETE FROM BAR"),
                rawSql("", "-- first; step\nUPDATE FOO SET A = 1; /* second; step */ DELETE FROM BAR;"));
    }

    @Test
    public void testRawSqlBlockCommentSeparatesTokens() {
        Assert.assertEquals(List.of("SELECT 1"), rawSql("", "SELECT/*note*/1"));
    }

    @Test
    public void testRawSqlBackslashEscapedQuoteOnlyOnMySqlFamily() {
        Pattern semicolon = Pattern.compile(Pattern.quote(";"));
        String sql = "INSERT INTO T VALUES ('it\\'s;a');";
        Assert.assertEquals(List.of("INSERT INTO T VALUES ('it\\'s;a')"),
                ChangelogSqlGenerator.splitSql(sql, true, semicolon, true, true));
        Assert.assertEquals(2, ChangelogSqlGenerator.splitSql(sql, true, semicolon, true, false).size());
    }

    @Test
    public void testNationalCharacterTypeMapping() {
        Assert.assertEquals("NVARCHAR2(255)", SqlDialect.ORACLE.mapDataType("NVARCHAR(255)"));
        Assert.assertEquals("NVARCHAR(255)", SqlDialect.MSSQL.mapDataType("NVARCHAR(255)"));
        Assert.assertEquals("VARCHAR(255)", SqlDialect.POSTGRESQL.mapDataType("NVARCHAR(255)"));
    }

    @Test
    public void testRawSqlCommentsKeptWhenStripCommentsFalse() {
        Assert.assertEquals(List.of("-- note\nUPDATE FOO SET A = 1"),
                rawSql("stripComments=\"false\"", "-- note\nUPDATE FOO SET A = 1"));
    }

    @Test
    public void testRawSqlOracleHintIsKept() {
        Assert.assertEquals(List.of("SELECT /*+ INDEX(FOO IDX) */ * FROM FOO"),
                rawSql("", "SELECT /*+ INDEX(FOO IDX) */ * FROM FOO"));
    }

    @Test
    public void testRawSqlSplitStatementsFalse() {
        Assert.assertEquals(List.of("BEGIN\n  DELETE FROM FOO;\n  DELETE FROM BAR;\nEND;"),
                rawSql("splitStatements=\"false\"", "BEGIN\n  DELETE FROM FOO;\n  DELETE FROM BAR;\nEND;"));
    }

    @Test
    public void testRawSqlCustomEndDelimiter() {
        Assert.assertEquals(List.of("BEGIN\n  DELETE FROM FOO;\nEND;", "DELETE FROM BAR"),
                rawSql("endDelimiter=\"\\n/\\n\"", "BEGIN\n  DELETE FROM FOO;\nEND;\n/\nDELETE FROM BAR"));
    }

    @Test
    public void testRawSqlBlankProducesNoStatement() {
        MigrationManifest manifest = ChangelogXmlParser.parse("test.xml", classLoaderOf(
                "<databaseChangeLog><changeSet id=\"1\" author=\"test\"><sql> ; -- nothing\n</sql></changeSet></databaseChangeLog>"));
        Assert.assertTrue(manifest.getChangeSets().get(0).getSteps().isEmpty());
    }

    @Test
    public void testAddNotNullConstraintDefaultNumericReplacesNulls() {
        List<String> sql = ChangelogSqlGenerator.generateSql(parseXml(
                "<addNotNullConstraint tableName=\"REALM\" columnName=\"X\" columnDataType=\"INT\" defaultNullValue=\"0\"/>"),
                SqlDialect.POSTGRESQL, Collections.emptyList());
        Assert.assertEquals(2, sql.size());
        Assert.assertEquals("UPDATE REALM SET X = 0 WHERE X IS NULL", sql.get(0));
        Assert.assertTrue(sql.get(1), sql.get(1).contains("NOT NULL"));
    }

    @Test
    public void testAddNotNullConstraintDefaultStringIsQuoted() {
        List<String> sql = ChangelogSqlGenerator.generateSql(parseXml(
                "<addNotNullConstraint tableName=\"KEYCLOAK_GROUP\" columnName=\"P\" columnDataType=\"VARCHAR(36)\" defaultNullValue=\" \"/>"),
                SqlDialect.POSTGRESQL, Collections.emptyList());
        Assert.assertEquals("UPDATE KEYCLOAK_GROUP SET P = ' ' WHERE P IS NULL", sql.get(0));
    }

    @Test
    public void testAddNotNullConstraintWithoutDefaultHasNoUpdate() {
        List<String> sql = ChangelogSqlGenerator.generateSql(parseXml(
                "<addNotNullConstraint tableName=\"REALM\" columnName=\"X\" columnDataType=\"INT\"/>"),
                SqlDialect.POSTGRESQL, Collections.emptyList());
        Assert.assertEquals(1, sql.size());
    }
}
