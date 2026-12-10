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

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public class ChangelogSqlGenerator {

    public record ModifySqlRule(String dbms, List<ModifyOp> ops) {}

    public interface ModifyOp {
        String apply(String sql);
    }

    public record ReplaceOp(String replace, String with) implements ModifyOp {
        @Override
        public String apply(String sql) {
            return sql.replace(replace, with);
        }
    }

    public record RegExpReplaceOp(Pattern pattern, String with) implements ModifyOp {
        @Override
        public String apply(String sql) {
            return pattern.matcher(sql).replaceAll(with);
        }
    }

    public record AppendOp(String value) implements ModifyOp {
        @Override
        public String apply(String sql) {
            return sql + value;
        }
    }

    public record PrependOp(String value) implements ModifyOp {
        @Override
        public String apply(String sql) {
            return value + sql;
        }
    }

    public static List<String> generateSql(Element changeElement, SqlDialect dialect, List<ModifySqlRule> modifyRules) {
        return generateSql(changeElement, dialect, null, modifyRules);
    }

    /**
     * @param schema the configured schema, which the statements name for the tables where the dialect needs it (see
     *               {@link SqlDialect#tableRef(String, String)}); {@code null} for none
     */
    public static List<String> generateSql(Element changeElement, SqlDialect dialect, String schema,
            List<ModifySqlRule> modifyRules) {
        String tagName = changeElement.getTagName();
        List<String> rawSqls = switch (tagName) {
            case "createTable" -> generateCreateTable(changeElement, dialect, schema);
            case "dropTable" -> generateDropTable(changeElement, dialect, schema);
            case "addColumn" -> generateAddColumn(changeElement, dialect, schema);
            case "dropColumn" -> generateDropColumn(changeElement, dialect, schema);
            case "createIndex" -> generateCreateIndex(changeElement, dialect, schema);
            case "dropIndex" -> generateDropIndex(changeElement, dialect, schema);
            case "addPrimaryKey" -> generateAddPrimaryKey(changeElement, dialect, schema);
            case "dropPrimaryKey" -> generateDropPrimaryKey(changeElement, dialect, schema);
            case "addForeignKeyConstraint" -> generateAddForeignKeyConstraint(changeElement, dialect, schema);
            case "dropForeignKeyConstraint" -> generateDropForeignKeyConstraint(changeElement, dialect, schema);
            case "addNotNullConstraint" -> generateAddNotNullConstraint(changeElement, dialect, schema);
            case "dropNotNullConstraint" -> generateDropNotNullConstraint(changeElement, dialect, schema);
            case "addUniqueConstraint" -> generateAddUniqueConstraint(changeElement, dialect, schema);
            case "dropUniqueConstraint" -> generateDropUniqueConstraint(changeElement, dialect, schema);
            case "renameColumn" -> generateRenameColumn(changeElement, dialect, schema);
            case "renameTable" -> generateRenameTable(changeElement, dialect, schema);
            case "modifyDataType" -> generateModifyDataType(changeElement, dialect, schema);
            case "dropDefaultValue" -> generateDropDefaultValue(changeElement, dialect, schema);
            case "update" -> generateUpdate(changeElement, dialect, schema);
            case "delete" -> generateDelete(changeElement, dialect, schema);
            case "sql" -> generateRawSql(changeElement, dialect);
            default -> throw new IllegalArgumentException("Unsupported changelog element: " + tagName);
        };

        if (rawSqls.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> result = new ArrayList<>(rawSqls.size());
        for (String sql : rawSqls) {
            String modified = applyModifySql(sql, modifyRules, dialect);
            result.add(modified);
        }
        return result;
    }

    public static String applyModifySql(String sql, List<ModifySqlRule> rules, SqlDialect dialect) {
        if (rules == null || rules.isEmpty()) {
            return sql;
        }
        String current = sql;
        for (ModifySqlRule rule : rules) {
            if (rule.dbms() == null || dialect.matchesDbmsFilter(rule.dbms())) {
                for (ModifyOp op : rule.ops()) {
                    current = op.apply(current);
                }
            }
        }
        return current;
    }

    // -------------------------------------------------------------------------
    // DDL / DML generators
    // -------------------------------------------------------------------------

    /** The table named by the attribute, in the form to embed in SQL (see {@link SqlDialect#tableRef(String, String)}). */
    private static String requireTable(Element el, String attrName, SqlDialect dialect, String schema) {
        return dialect.tableRef(requireAttribute(el, attrName), schema);
    }

    private static String requireAttribute(Element el, String attrName) {
        if (!el.hasAttribute(attrName) || el.getAttribute(attrName).isBlank()) {
            throw new IllegalArgumentException(el.getTagName() + " missing required attribute '" + attrName + "'");
        }
        return el.getAttribute(attrName);
    }

    private static List<String> generateCreateTable(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(tableName).append(" (");

        List<Element> columns = getChildren(el, "column");
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("createTable must contain at least one column: " + tableName);
        }
        List<String> primaryKeyCols = new ArrayList<>();
        String primaryKeyName = null;
        List<String> colDefs = new ArrayList<>();

        for (Element col : columns) {
            String name = requireAttribute(col, "name");
            String type = dialect.mapDataType(requireAttribute(col, "type"));
            StringBuilder colSb = new StringBuilder(dialect.quotedColumn(name)).append(" ").append(type);

            String defaultValue = getColumnDefaultValue(col, dialect);
            if (defaultValue != null) {
                colSb.append(" DEFAULT ").append(defaultValue);
            }

            Element constraints = getFirstChild(col, "constraints");
            if (constraints != null) {
                if ("false".equalsIgnoreCase(constraints.getAttribute("nullable"))) {
                    colSb.append(" NOT NULL");
                }
                if ("true".equalsIgnoreCase(constraints.getAttribute("primaryKey"))) {
                    primaryKeyCols.add(dialect.quotedColumn(name));
                    if (constraints.hasAttribute("primaryKeyName") && primaryKeyName == null) {
                        primaryKeyName = constraints.getAttribute("primaryKeyName");
                    }
                }
            }
            colDefs.add(colSb.toString());
        }

        sb.append(String.join(", ", colDefs));

        if (!primaryKeyCols.isEmpty()) {
            sb.append(", ");
            if (primaryKeyName != null && !primaryKeyName.isBlank()) {
                sb.append("CONSTRAINT ").append(dialect.quoteIdentifier(primaryKeyName)).append(" ");
            }
            sb.append("PRIMARY KEY (").append(String.join(", ", primaryKeyCols)).append(")");
        }

        sb.append(")");
        return List.of(sb.toString());
    }

    private static List<String> generateDropTable(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        boolean cascade = "true".equalsIgnoreCase(el.getAttribute("cascadeConstraints"));
        return List.of(dialect.dropTableSql(tableName, cascade));
    }

    private static List<String> generateAddColumn(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        List<Element> columns = getChildren(el, "column");
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("addColumn must contain at least one column for table: " + tableName);
        }
        List<String> statements = new ArrayList<>();

        for (Element col : columns) {
            String name = requireAttribute(col, "name");
            String type = dialect.mapDataType(requireAttribute(col, "type"));
            StringBuilder sb = new StringBuilder(dialect.quotedColumn(name)).append(" ").append(type);

            String defaultValue = getColumnDefaultValue(col, dialect);
            boolean notNull = false;
            Element constraints = getFirstChild(col, "constraints");
            if (constraints != null) {
                notNull = "false".equalsIgnoreCase(constraints.getAttribute("nullable"));
            }

            // SQL Server requires the column definition order: type NOT NULL DEFAULT val WITH VALUES.
            // Other dialects accept the standard order: type DEFAULT val NOT NULL.
            if (dialect == SqlDialect.MSSQL) {
                if (notNull) {
                    sb.append(" NOT NULL");
                }
                if (defaultValue != null) {
                    sb.append(" DEFAULT ").append(defaultValue);
                }
            } else {
                if (defaultValue != null) {
                    sb.append(" DEFAULT ").append(defaultValue);
                }
                if (notNull) {
                    sb.append(" NOT NULL");
                }
            }
            statements.add(dialect.addColumnSql(tableName, sb.toString(), columns.size() > 1));
        }
        return statements;
    }

    private static List<String> generateDropColumn(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnName = requireAttribute(el, "columnName");
        String dropColumn = "ALTER TABLE " + tableName + " DROP COLUMN " + dialect.quotedColumn(columnName);
        if (dialect == SqlDialect.MSSQL) {
            // SQL Server refuses to drop a column that a default constraint depends on
            return List.of(dialect.dropDefaultValueSql(tableName, columnName), dropColumn);
        }
        return List.of(dropColumn);
    }

    public static List<String> generateCreateIndex(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String indexName = requireAttribute(el, "indexName");
        boolean unique = "true".equalsIgnoreCase(el.getAttribute("unique"));

        List<Element> columns = getChildren(el, "column");
        List<String> colNames = new ArrayList<>();
        for (Element col : columns) {
            if (col.hasAttribute("valueComputed")) {
                colNames.add(col.getAttribute("valueComputed"));
            } else if (col.hasAttribute("name") && !col.getAttribute("name").isBlank()) {
                colNames.add(col.getAttribute("name"));
            } else {
                throw new IllegalArgumentException("column in createIndex must specify 'name' or 'valueComputed'");
            }
        }
        if (colNames.isEmpty()) {
            throw new IllegalArgumentException("createIndex element must contain at least one column: " + indexName);
        }

        StringBuilder sb = new StringBuilder("CREATE ");
        if (unique) {
            sb.append("UNIQUE ");
        }
        sb.append("INDEX ").append(dialect.quoteIdentifier(indexName)).append(" ON ").append(tableName).append(" (");
        sb.append(String.join(", ", colNames)).append(")");
        return List.of(sb.toString());
    }

    private static List<String> generateDropIndex(Element el, SqlDialect dialect, String schema) {
        String indexName = requireAttribute(el, "indexName");
        String tableName = dialect.tableRef(el.getAttribute("tableName"), schema);
        return List.of(dialect.dropIndexSql(indexName, tableName));
    }

    private static List<String> generateAddPrimaryKey(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnNames = requireAttribute(el, "columnNames");
        String constraintName = el.getAttribute("constraintName");
        StringBuilder sb = new StringBuilder("ALTER TABLE ").append(tableName).append(" ADD ");
        if (constraintName != null && !constraintName.isBlank()) {
            sb.append("CONSTRAINT ").append(dialect.quoteIdentifier(constraintName)).append(" ");
        }
        sb.append("PRIMARY KEY (").append(columnNames).append(")");
        return List.of(sb.toString());
    }

    private static List<String> generateDropPrimaryKey(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String constraintName = el.getAttribute("constraintName");
        return List.of(dialect.dropPrimaryKeySql(tableName, constraintName));
    }

    private static List<String> generateAddForeignKeyConstraint(Element el, SqlDialect dialect, String schema) {
        String baseTableName = requireTable(el, "baseTableName", dialect, schema);
        String baseColumnNames = requireAttribute(el, "baseColumnNames");
        String referencedTableName = requireTable(el, "referencedTableName", dialect, schema);
        String referencedColumnNames = requireAttribute(el, "referencedColumnNames");
        String constraintName = requireAttribute(el, "constraintName");
        String onDelete = el.getAttribute("onDelete");

        StringBuilder sb = new StringBuilder("ALTER TABLE ").append(baseTableName).append(" ADD CONSTRAINT ")
                .append(dialect.quoteIdentifier(constraintName)).append(" FOREIGN KEY (").append(baseColumnNames)
                .append(") REFERENCES ").append(referencedTableName).append(" (").append(referencedColumnNames).append(")");
        if (onDelete != null && !onDelete.isBlank()) {
            sb.append(" ON DELETE ").append(onDelete);
        }
        return List.of(sb.toString());
    }

    private static List<String> generateDropForeignKeyConstraint(Element el, SqlDialect dialect, String schema) {
        String baseTableName = requireTable(el, "baseTableName", dialect, schema);
        String constraintName = requireAttribute(el, "constraintName");
        return List.of(dialect.dropForeignKeySql(baseTableName, constraintName));
    }

    private static List<String> generateAddNotNullConstraint(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnName = requireAttribute(el, "columnName");
        String declaredType = el.getAttribute("columnDataType");
        String columnDataType = dialect.mapDataType(declaredType);

        List<String> statements = new ArrayList<>();
        if (el.hasAttribute("defaultNullValue")) {
            String value = el.getAttribute("defaultNullValue");
            String upperType = declaredType.toUpperCase(Locale.ROOT);
            boolean textType = upperType.contains("CHAR") || upperType.contains("TEXT") || upperType.contains("CLOB");
            String literal = !textType && value.matches("-?\\d+(\\.\\d+)?") ? value : dialect.literal(value);
            statements.add("UPDATE " + tableName + " SET " + columnName + " = " + literal + " WHERE " + columnName + " IS NULL");
        }
        statements.add(dialect.setNotNullSql(tableName, columnName, columnDataType));
        return statements;
    }

    private static List<String> generateDropNotNullConstraint(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnName = requireAttribute(el, "columnName");
        String columnDataType = dialect.mapDataType(el.getAttribute("columnDataType"));

        return List.of(dialect.dropNotNullSql(tableName, columnName, columnDataType));
    }

    private static List<String> generateAddUniqueConstraint(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnNames = requireAttribute(el, "columnNames");
        String constraintName = requireAttribute(el, "constraintName");
        return List.of("ALTER TABLE " + tableName + " ADD CONSTRAINT " + dialect.quoteIdentifier(constraintName) + " UNIQUE (" + columnNames + ")");
    }

    private static List<String> generateDropUniqueConstraint(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String constraintName = requireAttribute(el, "constraintName");
        return List.of(dialect.dropUniqueConstraintSql(tableName, constraintName));
    }

    private static List<String> generateRenameColumn(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String oldColumnName = requireAttribute(el, "oldColumnName");
        String newColumnName = requireAttribute(el, "newColumnName");
        String columnDataType = dialect.mapDataType(el.getAttribute("columnDataType"));

        return List.of(dialect.renameColumnSql(tableName, oldColumnName, newColumnName, columnDataType));
    }

    private static List<String> generateRenameTable(Element el, SqlDialect dialect, String schema) {
        String oldTableName = requireTable(el, "oldTableName", dialect, schema);
        String newTableName = dialect.quoteIdentifier(requireAttribute(el, "newTableName"));
        return List.of(dialect.renameTableSql(oldTableName, newTableName));
    }

    private static List<String> generateModifyDataType(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnName = requireAttribute(el, "columnName");
        String newDataType = dialect.mapDataType(requireAttribute(el, "newDataType"));

        return List.of(dialect.modifyDataTypeSql(tableName, columnName, newDataType));
    }

    private static List<String> generateDropDefaultValue(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        String columnName = requireAttribute(el, "columnName");
        return List.of(dialect.dropDefaultValueSql(tableName, dialect.quotedColumn(columnName)));
    }

    private static List<String> generateUpdate(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        List<Element> columns = getChildren(el, "column");
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("update element must contain at least one column for table: " + tableName);
        }
        List<String> sets = new ArrayList<>();
        for (Element col : columns) {
            String name = requireAttribute(col, "name");
            String val = getColumnValue(col, dialect);
            sets.add(dialect.quotedColumn(name) + " = " + val);
        }

        StringBuilder sb = new StringBuilder("UPDATE ").append(tableName).append(" SET ").append(String.join(", ", sets));

        Element whereEl = getFirstChild(el, "where");
        if (whereEl != null) {
            StringBuilder where = new StringBuilder(dialect.quoteReservedColumns(whereEl.getTextContent().trim()));
            // marks characters that were inserted from param values, which must never be re-interpreted as placeholders
            BitSet inserted = new BitSet();
            Element whereParams = getFirstChild(el, "whereParams");
            if (whereParams != null) {
                List<Element> params = getChildren(whereParams, "param");
                for (Element param : params) {
                    String paramVal = getParamValue(param, dialect);
                    replaceParamPlaceholder(where, inserted, param, paramVal);
                }
            }
            if (findPlaceholder(where, inserted, "?") >= 0 || findPlaceholder(where, inserted, ":value") >= 0) {
                throw new IllegalArgumentException("Unreplaced placeholder in where clause: " + where);
            }
            sb.append(" WHERE ").append(where);
        }
        return List.of(sb.toString());
    }

    private static void replaceParamPlaceholder(StringBuilder sql, BitSet inserted, Element param, String val) {
        List<String> candidates = new ArrayList<>();
        if (param.hasAttribute("name") && !param.getAttribute("name").isBlank()) {
            candidates.add(":" + param.getAttribute("name"));
        }
        candidates.add("?");
        candidates.add(":value");
        for (String token : candidates) {
            int idx = findPlaceholder(sql, inserted, token);
            if (idx >= 0) {
                sql.replace(idx, idx + token.length(), val);
                // shift the bits after the replaced token, then mark the inserted value
                int shift = val.length() - token.length();
                if (shift != 0) {
                    BitSet shifted = new BitSet();
                    for (int i = inserted.nextSetBit(0); i >= 0; i = inserted.nextSetBit(i + 1)) {
                        shifted.set(i >= idx + token.length() ? i + shift : i);
                    }
                    inserted.clear();
                    inserted.or(shifted);
                }
                inserted.set(idx, idx + val.length());
                return;
            }
        }
        throw new IllegalArgumentException("No placeholder ('?', ':value', or named param) found in SQL where clause for param value: " + val);
    }

    /**
     * Finds the first occurrence of {@code token} that is outside of quoted literals and was not inserted from a
     * param value.
     */
    private static int findPlaceholder(CharSequence sql, BitSet inserted, String token) {
        char quote = 0;
        for (int i = 0; i < sql.length(); i++) {
            if (inserted.get(i)) {
                continue;
            }
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == token.charAt(0) && i + token.length() <= sql.length()
                    && sql.subSequence(i, i + token.length()).toString().equals(token)) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> generateDelete(Element el, SqlDialect dialect, String schema) {
        String tableName = requireTable(el, "tableName", dialect, schema);
        StringBuilder sb = new StringBuilder("DELETE FROM ").append(tableName);
        Element whereEl = getFirstChild(el, "where");
        if (whereEl != null) {
            sb.append(" WHERE ").append(dialect.quoteReservedColumns(whereEl.getTextContent().trim()));
        }
        return List.of(sb.toString());
    }

    private static List<String> generateRawSql(Element el, SqlDialect dialect) {
        if (el.hasAttribute("dbms")) {
            String dbms = el.getAttribute("dbms");
            if (!dialect.matchesDbmsFilter(dbms)) {
                return Collections.emptyList();
            }
        }
        boolean split = booleanAttribute(el, "splitStatements", true);
        boolean stripComments = booleanAttribute(el, "stripComments", true);
        Pattern delimiter = Pattern.compile(el.hasAttribute("endDelimiter") ? el.getAttribute("endDelimiter") : Pattern.quote(";"));
        return splitSql(el.getTextContent(), split, delimiter, stripComments, dialect.isMySqlFamily());
    }

    private static boolean booleanAttribute(Element el, String name, boolean defaultValue) {
        return el.hasAttribute(name) ? Boolean.parseBoolean(el.getAttribute(name)) : defaultValue;
    }

    /**
     * Splits the text of a {@code sql} change like Liquibase does by default: statements end at the delimiter,
     * which is not recognized inside quotes or comments, the delimiter itself is removed and comments are stripped.
     * Oracle hints ({@code /*+ ... *}{@code /}) are kept. Dollar-quoted strings are not recognized, so use
     * {@code splitStatements="false"} for a body that contains the delimiter.
     *
     * @param backslashEscapes whether a backslash escapes the next character inside quotes, as on MySQL and MariaDB
     */
    static List<String> splitSql(String text, boolean split, Pattern delimiter, boolean stripComments,
            boolean backslashEscapes) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int length = text.length();
        int i = 0;
        while (i < length) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                int end = i + 1;
                while (end < length) {
                    if (backslashEscapes && text.charAt(end) == '\\') {
                        end++; // skip the escaped character
                    } else if (text.charAt(end) == c) {
                        if (end + 1 < length && text.charAt(end + 1) == c) {
                            end++; // doubled quote is an escaped quote
                        } else {
                            break;
                        }
                    }
                    end++;
                }
                end = Math.min(end + 1, length);
                current.append(text, i, end);
                i = end;
            } else if (text.startsWith("--", i)) {
                int end = text.indexOf('\n', i);
                end = end < 0 ? length : end;
                if (!stripComments) {
                    current.append(text, i, end);
                }
                i = end;
            } else if (text.startsWith("/*", i) && !text.startsWith("/*+", i)) {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                if (!stripComments) {
                    current.append(text, i, end);
                } else {
                    // A comment separates tokens, so SELECT/*x*/1 must not become SELECT1
                    current.append(' ');
                }
                i = end;
            } else {
                Matcher matcher = split ? delimiter.matcher(text).region(i, length) : null;
                if (matcher != null && matcher.lookingAt() && matcher.end() > i) {
                    addStatement(statements, current);
                    i = matcher.end();
                } else {
                    current.append(c);
                    i++;
                }
            }
        }
        addStatement(statements, current);
        return statements;
    }

    private static void addStatement(List<String> statements, StringBuilder current) {
        String statement = current.toString().trim();
        if (!statement.isEmpty()) {
            statements.add(statement);
        }
        current.setLength(0);
    }

    // -------------------------------------------------------------------------
    // Data type mapping & value formatting helpers
    // -------------------------------------------------------------------------

    private static String getColumnDefaultValue(Element col, SqlDialect dialect) {
        if (col.hasAttribute("defaultValueBoolean")) {
            boolean b = Boolean.parseBoolean(col.getAttribute("defaultValueBoolean"));
            return b ? dialect.trueLiteral() : dialect.falseLiteral();
        }
        if (col.hasAttribute("defaultValueNumeric")) {
            return col.getAttribute("defaultValueNumeric");
        }
        if (col.hasAttribute("defaultValueComputed")) {
            return col.getAttribute("defaultValueComputed");
        }
        if (col.hasAttribute("defaultValue")) {
            return dialect.literal(col.getAttribute("defaultValue"));
        }
        return null;
    }

    private static String getColumnValue(Element col, SqlDialect dialect) {
        if (col.hasAttribute("valueBoolean")) {
            boolean b = Boolean.parseBoolean(col.getAttribute("valueBoolean"));
            return b ? dialect.trueLiteral() : dialect.falseLiteral();
        }
        if (col.hasAttribute("valueNumeric")) {
            return col.getAttribute("valueNumeric");
        }
        if (col.hasAttribute("valueComputed")) {
            return dialect.quoteReservedColumns(col.getAttribute("valueComputed"));
        }
        if (col.hasAttribute("value")) {
            return dialect.literal(col.getAttribute("value"));
        }
        return "NULL";
    }

    private static String getParamValue(Element param, SqlDialect dialect) {
        if (param.hasAttribute("valueNumeric")) {
            return param.getAttribute("valueNumeric");
        }
        if (param.hasAttribute("valueBoolean")) {
            boolean b = Boolean.parseBoolean(param.getAttribute("valueBoolean"));
            return b ? dialect.trueLiteral() : dialect.falseLiteral();
        }
        if (param.hasAttribute("value")) {
            return dialect.literal(param.getAttribute("value"));
        }
        return "NULL";
    }

    // -------------------------------------------------------------------------
    // DOM helpers
    // -------------------------------------------------------------------------

    public static List<Element> getChildren(Element parent, String tagName) {
        List<Element> list = new ArrayList<>();
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && (tagName == null || tagName.equals(n.getNodeName()))) {
                list.add((Element) n);
            }
        }
        return list;
    }

    public static Element getFirstChild(Element parent, String tagName) {
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && (tagName == null || tagName.equals(n.getNodeName()))) {
                return (Element) n;
            }
        }
        return null;
    }
}
