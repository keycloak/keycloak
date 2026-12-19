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

import java.io.StringReader;
import java.util.Collections;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;

import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

/**
 * Tests of the statements {@link ChangelogSqlGenerator} produces per dialect for the change types that
 * {@link ChangelogXmlParserTest} does not exercise.
 */
public class ChangelogSqlGeneratorTest {

    // -------------------------------------------------------------------------
    // addColumn: column definition order
    // -------------------------------------------------------------------------

    private static final String ADD_COLUMN_NOT_NULL_DEFAULT = "<addColumn tableName=\"T\">"
            + "<column name=\"C\" type=\"INT\" defaultValueNumeric=\"0\"><constraints nullable=\"false\"/></column>"
            + "</addColumn>";

    @Test
    public void addColumnOnSqlServerPutsNotNullBeforeDefault() {
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT NOT NULL DEFAULT 0"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.MSSQL));
    }

    @Test
    public void addColumnOnOtherDialectsPutsDefaultBeforeNotNull() {
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT DEFAULT 0 NOT NULL"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C NUMBER(10, 0) DEFAULT 0 NOT NULL"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT DEFAULT 0 NOT NULL"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT DEFAULT 0 NOT NULL"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.MARIADB));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT DEFAULT 0 NOT NULL"),
                generate(ADD_COLUMN_NOT_NULL_DEFAULT, SqlDialect.H2));
    }

    @Test
    public void addColumnWithOnlyADefaultOrOnlyNotNull() {
        String defaultOnly = "<addColumn tableName=\"T\"><column name=\"C\" type=\"BOOLEAN\" defaultValueBoolean=\"true\"/></addColumn>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD C BIT DEFAULT 1"), generate(defaultOnly, SqlDialect.MSSQL));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C BOOLEAN DEFAULT TRUE"), generate(defaultOnly, SqlDialect.POSTGRESQL));

        String notNullOnly = "<addColumn tableName=\"T\"><column name=\"C\" type=\"VARCHAR(10)\"><constraints nullable=\"false\"/></column></addColumn>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD C VARCHAR(10) NOT NULL"), generate(notNullOnly, SqlDialect.MSSQL));
        Assert.assertEquals(List.of("ALTER TABLE T ADD C VARCHAR(10) NOT NULL"), generate(notNullOnly, SqlDialect.POSTGRESQL));

        String neither = "<addColumn tableName=\"T\"><column name=\"C\" type=\"VARCHAR(10)\"/></addColumn>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD C VARCHAR(10)"), generate(neither, SqlDialect.MSSQL));
    }

    @Test
    public void addColumnNullableTrueDoesNotAddNotNull() {
        String xml = "<addColumn tableName=\"T\"><column name=\"C\" type=\"INT\" defaultValueNumeric=\"1\">"
                + "<constraints nullable=\"true\"/></column></addColumn>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD C INT DEFAULT 1"), generate(xml, SqlDialect.MSSQL));
    }

    @Test
    public void addSeveralColumnsOnOracleUsesOneParenthesisedStatementPerColumn() {
        String xml = "<addColumn tableName=\"T\"><column name=\"A\" type=\"INT\"/><column name=\"B\" type=\"INT\"/></addColumn>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD (A NUMBER(10, 0))", "ALTER TABLE T ADD (B NUMBER(10, 0))"),
                generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T ADD A INT", "ALTER TABLE T ADD B INT"), generate(xml, SqlDialect.MYSQL));
    }

    // -------------------------------------------------------------------------
    // createTable
    // -------------------------------------------------------------------------

    @Test
    public void createTableKeepsDefaultBeforeNotNullAndAddsThePrimaryKey() {
        String xml = "<createTable tableName=\"T\">"
                + "<column name=\"ID\" type=\"VARCHAR(36)\"><constraints primaryKey=\"true\" primaryKeyName=\"PK_T\" nullable=\"false\"/></column>"
                + "<column name=\"N\" type=\"INT\" defaultValueNumeric=\"5\"><constraints nullable=\"false\"/></column>"
                + "</createTable>";
        Assert.assertEquals(List.of("CREATE TABLE T (ID VARCHAR(36) NOT NULL, N INT DEFAULT 5 NOT NULL, CONSTRAINT PK_T PRIMARY KEY (ID))"),
                generate(xml, SqlDialect.POSTGRESQL));
    }

    // -------------------------------------------------------------------------
    // renameTable / renameColumn
    // -------------------------------------------------------------------------

    @Test
    public void renameTablePerDialect() {
        String xml = "<renameTable oldTableName=\"OLD_T\" newTableName=\"NEW_T\"/>";
        Assert.assertEquals(List.of("ALTER TABLE OLD_T RENAME TO NEW_T"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE OLD_T RENAME TO NEW_T"), generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE OLD_T RENAME TO NEW_T"), generate(xml, SqlDialect.H2));
        Assert.assertEquals(List.of("RENAME TABLE OLD_T TO NEW_T"), generate(xml, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("RENAME TABLE OLD_T TO NEW_T"), generate(xml, SqlDialect.MARIADB));
        Assert.assertEquals(List.of("EXEC sp_rename 'OLD_T', 'NEW_T'"), generate(xml, SqlDialect.MSSQL));
    }

    @Test
    public void renameTableQuotesANewNameThatIsNotAPlainIdentifier() {
        String xml = "<renameTable oldTableName=\"OLD_T\" newTableName=\"new-t\"/>";
        Assert.assertEquals(List.of("ALTER TABLE OLD_T RENAME TO \"new-t\""), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("RENAME TABLE OLD_T TO `new-t`"), generate(xml, SqlDialect.MYSQL));
    }

    @Test
    public void renameTableNamesTheSchemaOnSqlServerOnly() {
        String xml = "<renameTable oldTableName=\"OLD_T\" newTableName=\"NEW_T\"/>";
        Assert.assertEquals(List.of("EXEC sp_rename 'kc.OLD_T', 'NEW_T'"), generate(xml, SqlDialect.MSSQL, "kc"));
        Assert.assertEquals(List.of("ALTER TABLE OLD_T RENAME TO NEW_T"), generate(xml, SqlDialect.POSTGRESQL, "kc"));
    }

    @Test
    public void renameColumnPerDialect() {
        String xml = "<renameColumn tableName=\"T\" oldColumnName=\"A\" newColumnName=\"B\" columnDataType=\"VARCHAR(10)\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T RENAME COLUMN A TO B"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T RENAME COLUMN A TO B"), generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T CHANGE A B VARCHAR(10)"), generate(xml, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("EXEC sp_rename 'T.A', 'B', 'COLUMN'"), generate(xml, SqlDialect.MSSQL));
    }

    // -------------------------------------------------------------------------
    // modifyDataType
    // -------------------------------------------------------------------------

    @Test
    public void modifyDataTypePerDialect() {
        String xml = "<modifyDataType tableName=\"T\" columnName=\"C\" newDataType=\"VARCHAR(100)\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C TYPE VARCHAR(100) USING C::VARCHAR(100)"),
                generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C SET DATA TYPE VARCHAR(100)"), generate(xml, SqlDialect.H2));
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C VARCHAR(100)"), generate(xml, SqlDialect.MSSQL));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C VARCHAR2(100 CHAR)"), generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C VARCHAR(100)"), generate(xml, SqlDialect.MYSQL));
    }

    // -------------------------------------------------------------------------
    // keys and constraints
    // -------------------------------------------------------------------------

    @Test
    public void addPrimaryKey() {
        Assert.assertEquals(List.of("ALTER TABLE T ADD CONSTRAINT PK_T PRIMARY KEY (A, B)"),
                generate("<addPrimaryKey tableName=\"T\" columnNames=\"A, B\" constraintName=\"PK_T\"/>", SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T ADD PRIMARY KEY (A)"),
                generate("<addPrimaryKey tableName=\"T\" columnNames=\"A\"/>", SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE kc.T ADD CONSTRAINT [pk-t] PRIMARY KEY (A)"),
                generate("<addPrimaryKey tableName=\"T\" columnNames=\"A\" constraintName=\"pk-t\"/>", SqlDialect.MSSQL, "kc"));
    }

    @Test
    public void dropPrimaryKeyPerDialect() {
        String named = "<dropPrimaryKey tableName=\"T\" constraintName=\"PK_T\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T DROP CONSTRAINT PK_T"), generate(named, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T DROP PRIMARY KEY"), generate(named, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE T DROP PRIMARY KEY"),
                generate("<dropPrimaryKey tableName=\"T\"/>", SqlDialect.POSTGRESQL));
    }

    @Test
    public void addAndDropUniqueConstraint() {
        String add = "<addUniqueConstraint tableName=\"T\" columnNames=\"A, B\" constraintName=\"UK_T\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T ADD CONSTRAINT UK_T UNIQUE (A, B)"), generate(add, SqlDialect.POSTGRESQL));

        String drop = "<dropUniqueConstraint tableName=\"T\" constraintName=\"UK_T\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T DROP CONSTRAINT UK_T"), generate(drop, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T DROP CONSTRAINT UK_T"), generate(drop, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T DROP INDEX UK_T"), generate(drop, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE T DROP INDEX UK_T"), generate(drop, SqlDialect.MARIADB));
    }

    @Test
    public void dropForeignKeyConstraintPerDialect() {
        String xml = "<dropForeignKeyConstraint baseTableName=\"T\" constraintName=\"FK_T\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T DROP CONSTRAINT FK_T"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T DROP FOREIGN KEY FK_T"), generate(xml, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE kc.T DROP CONSTRAINT FK_T"), generate(xml, SqlDialect.MSSQL, "kc"));
    }

    @Test
    public void addForeignKeyConstraintWithOnDelete() {
        String xml = "<addForeignKeyConstraint baseTableName=\"A\" baseColumnNames=\"X\" constraintName=\"FK\""
                + " referencedTableName=\"B\" referencedColumnNames=\"ID\" onDelete=\"CASCADE\"/>";
        Assert.assertEquals(List.of("ALTER TABLE A ADD CONSTRAINT FK FOREIGN KEY (X) REFERENCES B (ID) ON DELETE CASCADE"),
                generate(xml, SqlDialect.POSTGRESQL));
    }

    // -------------------------------------------------------------------------
    // not null and defaults
    // -------------------------------------------------------------------------

    @Test
    public void addNotNullConstraintPerDialect() {
        String xml = "<addNotNullConstraint tableName=\"T\" columnName=\"C\" columnDataType=\"VARCHAR(10)\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C SET NOT NULL"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C NOT NULL"), generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C VARCHAR(10) NOT NULL"), generate(xml, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C VARCHAR(10) NOT NULL"), generate(xml, SqlDialect.MSSQL));
    }

    @Test
    public void dropNotNullConstraintPerDialect() {
        String xml = "<dropNotNullConstraint tableName=\"T\" columnName=\"C\" columnDataType=\"VARCHAR(10)\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C DROP NOT NULL"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C NULL"), generate(xml, SqlDialect.ORACLE));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C VARCHAR(10) NULL"), generate(xml, SqlDialect.MYSQL));
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C VARCHAR(10) NULL"), generate(xml, SqlDialect.MSSQL));
    }

    @Test
    public void dropDefaultValuePerDialect() {
        String xml = "<dropDefaultValue tableName=\"T\" columnName=\"C\"/>";
        Assert.assertEquals(List.of("ALTER TABLE T ALTER COLUMN C DROP DEFAULT"), generate(xml, SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("ALTER TABLE T MODIFY C DEFAULT NULL"), generate(xml, SqlDialect.ORACLE));
        List<String> mssql = generate(xml, SqlDialect.MSSQL);
        Assert.assertEquals(1, mssql.size());
        Assert.assertTrue(mssql.get(0), mssql.get(0).contains("sys.default_constraints"));
    }

    // -------------------------------------------------------------------------
    // indexes
    // -------------------------------------------------------------------------

    @Test
    public void createAndDropIndex() {
        Assert.assertEquals(List.of("CREATE UNIQUE INDEX IDX ON T (A, B)"),
                generate("<createIndex tableName=\"T\" indexName=\"IDX\" unique=\"true\"><column name=\"A\"/><column name=\"B\"/></createIndex>",
                        SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("DROP INDEX IDX"), generate("<dropIndex tableName=\"T\" indexName=\"IDX\"/>", SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("DROP INDEX IDX ON T"), generate("<dropIndex tableName=\"T\" indexName=\"IDX\"/>", SqlDialect.MYSQL));
        Assert.assertEquals(List.of("DROP INDEX IDX ON kc.T"), generate("<dropIndex tableName=\"T\" indexName=\"IDX\"/>", SqlDialect.MSSQL, "kc"));
    }

    @Test
    public void indexNamesAreQuoted() {
        Assert.assertEquals(List.of("CREATE INDEX \"idx-company\" ON T (A)"),
                generate("<createIndex tableName=\"T\" indexName=\"idx-company\"><column name=\"A\"/></createIndex>", SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("DROP INDEX \"idx-company\""),
                generate("<dropIndex tableName=\"T\" indexName=\"idx-company\"/>", SqlDialect.POSTGRESQL));
        Assert.assertEquals(List.of("DROP INDEX `idx-company` ON T"),
                generate("<dropIndex tableName=\"T\" indexName=\"idx-company\"/>", SqlDialect.MYSQL));
    }

    @Test
    public void updateWhereParamContainingPlaceholderCharacters() {
        List<String> sql = generate("<update tableName=\"T\"><column name=\"A\" valueNumeric=\"1\"/><where>URL = ? AND B = :value</where>"
                + "<whereParams><param value=\"https://example.test/?x=1\"/><param value=\"v:value\"/></whereParams></update>", SqlDialect.POSTGRESQL);
        Assert.assertEquals(1, sql.size());
        Assert.assertTrue(sql.get(0), sql.get(0).endsWith("WHERE URL = 'https://example.test/?x=1' AND B = 'v:value'"));
    }

    // -------------------------------------------------------------------------
    // every supported change type is generated for every dialect
    // -------------------------------------------------------------------------

    @Test
    public void everyChangeTypeProducesStatementsForEveryDialect() {
        List<String> changes = List.of(
                "<createTable tableName=\"T\"><column name=\"A\" type=\"INT\"/></createTable>",
                "<dropTable tableName=\"T\"/>",
                "<addColumn tableName=\"T\"><column name=\"A\" type=\"INT\"/></addColumn>",
                "<dropColumn tableName=\"T\" columnName=\"A\"/>",
                "<createIndex tableName=\"T\" indexName=\"I\"><column name=\"A\"/></createIndex>",
                "<dropIndex tableName=\"T\" indexName=\"I\"/>",
                "<addPrimaryKey tableName=\"T\" columnNames=\"A\"/>",
                "<dropPrimaryKey tableName=\"T\"/>",
                "<addForeignKeyConstraint baseTableName=\"A\" baseColumnNames=\"X\" constraintName=\"FK\" referencedTableName=\"B\" referencedColumnNames=\"ID\"/>",
                "<dropForeignKeyConstraint baseTableName=\"T\" constraintName=\"FK\"/>",
                "<addNotNullConstraint tableName=\"T\" columnName=\"A\" columnDataType=\"INT\"/>",
                "<dropNotNullConstraint tableName=\"T\" columnName=\"A\" columnDataType=\"INT\"/>",
                "<addUniqueConstraint tableName=\"T\" columnNames=\"A\" constraintName=\"UK\"/>",
                "<dropUniqueConstraint tableName=\"T\" constraintName=\"UK\"/>",
                "<renameColumn tableName=\"T\" oldColumnName=\"A\" newColumnName=\"B\" columnDataType=\"INT\"/>",
                "<renameTable oldTableName=\"T\" newTableName=\"U\"/>",
                "<modifyDataType tableName=\"T\" columnName=\"A\" newDataType=\"BIGINT\"/>",
                "<dropDefaultValue tableName=\"T\" columnName=\"A\"/>",
                "<update tableName=\"T\"><column name=\"A\" valueNumeric=\"1\"/></update>",
                "<delete tableName=\"T\"/>");
        for (SqlDialect dialect : SqlDialect.values()) {
            for (String change : changes) {
                List<String> sql = generate(change, dialect);
                Assert.assertFalse(dialect + ": " + change, sql.isEmpty());
                sql.forEach(s -> Assert.assertFalse(dialect + ": " + change, s.isBlank()));
            }
        }
    }

    private static List<String> generate(String xml, SqlDialect dialect) {
        return generate(xml, dialect, null);
    }

    private static List<String> generate(String xml, SqlDialect dialect, String schema) {
        return ChangelogSqlGenerator.generateSql(parse(xml), dialect, schema, Collections.emptyList());
    }

    private static Element parse(String xml) {
        try {
            return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
