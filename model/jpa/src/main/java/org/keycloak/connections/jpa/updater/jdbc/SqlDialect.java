/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Database dialect detected at runtime from {@link java.sql.DatabaseMetaData}.
 * The {@link #manifestKey()} value matches the dialect keys used in the migration manifest and
 * in the {@code dbms} precondition descriptor, so that statement lookup and precondition evaluation
 * can use the same enum without string comparisons scattered across the codebase.
 */
public enum SqlDialect {

    POSTGRESQL("postgresql"),
    MYSQL("mysql"),
    MARIADB("mariadb"),
    ORACLE("oracle"),
    MSSQL("mssql"),
    H2("h2"),
    OTHER("other");

    private static final Pattern SIMPLE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern PERIOD_COLUMN = Pattern.compile("\\bPERIOD\\b");
    /** Oracle stored PL/SQL units, whose body contains semicolons and so also needs a {@code /} to execute. */
    private static final Pattern PLSQL_UNIT = Pattern.compile(
            "CREATE\\s+(OR\\s+REPLACE\\s+)?((NON)?EDITIONABLE\\s+)?(TRIGGER|PROCEDURE|FUNCTION|PACKAGE|TYPE)\\b");

    /** The open-quote character for this dialect's delimited identifiers. */
    public char openQuote() {
        return this == MYSQL || this == MARIADB ? '`' : this == MSSQL ? '[' : '"';
    }

    /** The close-quote character for this dialect's delimited identifiers. */
    public char closeQuote() {
        return this == MYSQL || this == MARIADB ? '`' : this == MSSQL ? ']' : '"';
    }

    /**
     * Returns {@code name} quoted for safe embedding in SQL, or unquoted when it is already a simple identifier
     * (letters, digits and underscores, not starting with a digit). Matches Liquibase's
     * {@code mustQuoteObjectName} logic: any name that is not a plain SQL identifier is quoted.
     */
    public String quoteIdentifier(String name) {
        if (isSimpleIdentifier(name)) {
            return name;
        }
        // Double any embedded close-quote characters to escape them
        char close = closeQuote();
        String escaped = name.replace(String.valueOf(close), String.valueOf(close) + close);
        return openQuote() + escaped + close;
    }

    private final String manifestKey;

    SqlDialect(String manifestKey) {
        this.manifestKey = manifestKey;
    }

    /**
     * Whether {@code identifier} is a plain SQL identifier (letters, digits and underscores, not starting with a
     * digit) that can be embedded in SQL without quoting. Returns {@code false} for {@code null}.
     */
    public static boolean isSimpleIdentifier(String identifier) {
        return identifier != null && SIMPLE_IDENTIFIER.matcher(identifier).matches();
    }

    /**
     * Returns {@code schema.table} when a schema with a plain identifier name is configured, otherwise just
     * {@code table}.
     *
     * <p>A schema that needs quoting (for example {@code my-schema}) is not embedded in SQL: the updater applies it with
     * {@link Connection#setSchema(String)}, which quotes it as the driver requires, so unqualified table names resolve
     * to it.
     */
    public static String qualified(String table, String schema) {
        if (!isSimpleIdentifier(schema)) {
            return table;
        }
        return schema + "." + table;
    }

    /**
     * Like {@link #qualified(String, String)}, but SQL Server always names a configured schema, quoted when needed:
     * it has no session level schema switch ({@link Connection#setSchema(String)} only adds a warning there), so an
     * unqualified table would resolve against the user's default schema instead.
     * The table name itself is also quoted when it is not a plain identifier.
     */
    public String qualify(String table, String schema) {
        String quotedTable = quoteIdentifier(table);
        if (this == MSSQL && schema != null && !schema.isBlank()) {
            return quoteIdentifier(schema) + "." + quotedTable;
        }
        if (!isSimpleIdentifier(schema)) {
            return quotedTable;
        }
        return schema + "." + quotedTable;
    }

    /**
     * The reference to {@code table} to use in the SQL generated for the migration manifest. SQL Server has no session
     * level schema switch ({@link Connection#setSchema(String)} only adds a warning there), so its statements name the
     * configured schema. The other dialects use the plain name, as the updater selects the schema on the connection.
     * The table name itself is also quoted when it is not a plain identifier.
     */
    public String tableRef(String table, String schema) {
        if (table == null || table.isBlank()) {
            return table;
        }
        String quotedTable = quoteIdentifier(table);
        if (this != MSSQL || schema == null || schema.isBlank()) {
            return quotedTable;
        }
        return quoteIdentifier(schema) + "." + quotedTable;
    }

    /**
     * Whether a {@code dbms} filter such as {@code mssql,postgresql} or {@code !oracle} applies to this dialect. An
     * excluded dialect never matches; otherwise the filter applies when it has no positive entry at all (an exclusion
     * only filter) or one of its positive entries is this dialect.
     */
    public boolean matchesDbmsFilter(Collection<String> entries) {
        boolean hasPositive = false;
        boolean positiveMatch = false;
        for (String entry : entries) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("!")) {
                if (matchesDbmsType(trimmed.substring(1).trim())) {
                    return false;
                }
            } else {
                hasPositive = true;
                positiveMatch |= matchesDbmsType(trimmed);
            }
        }
        return !hasPositive || positiveMatch;
    }

    /**
     * Same as {@link #matchesDbmsFilter(Collection)} for the comma or whitespace separated form used in XML attributes.
     */
    public boolean matchesDbmsFilter(String dbms) {
        return matchesDbmsFilter(Arrays.asList(dbms.split("[,\\s]+")));
    }

    /**
     * The key used in the migration manifest's {@code statements} map and in {@code dbms} precondition
     * {@code dbmsType} values.
     */
    public String manifestKey() {
        return manifestKey;
    }

    /**
     * Detects the dialect from the live connection's database product name.
     * MariaDB is detected separately from MySQL (it reports itself as "MySQL" on older drivers but
     * also contains "MariaDB" in the version string; newer MariaDB Connector/J reports "MariaDB").
     */
    public static SqlDialect of(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        // MariaDB connector/j reports "MariaDB"; older MySQL-compatible path: check version string
        if (product.contains("mariadb")) {
            return MARIADB;
        }
        if (product.contains("mysql")) {
            // Some MariaDB servers still expose "MySQL" as product name; check version string
            String version = connection.getMetaData().getDatabaseProductVersion().toLowerCase(Locale.ROOT);
            if (version.contains("mariadb")) {
                return MARIADB;
            }
            return MYSQL;
        }
        if (product.contains("postgres") || product.contains("enterprisedb")) {
            return POSTGRESQL;
        }
        if (product.contains("oracle")) {
            return ORACLE;
        }
        if (product.contains("sql server")) {
            return MSSQL;
        }
        if (product.startsWith("h2")) {
            return H2;
        }
        return OTHER;
    }

    /**
     * Serializes a Java value to a dialect-aware SQL literal safe for embedding in a statement string.
     * <ul>
     *   <li>{@code null} → {@code NULL}</li>
     *   <li>{@code Boolean} → {@link #trueLiteral()} / {@link #falseLiteral()}</li>
     *   <li>{@code Number} → decimal representation</li>
     *   <li>Everything else → {@code 'toString()'} with single quotes doubled; MySQL and MariaDB treat
     *       backslash as an escape character by default, so backslashes are additionally doubled there
     *       (matching Liquibase's {@code escapeStringForDatabase}). SQL Server literals get the {@code N} prefix, as
     *       otherwise characters outside the code page of the database are replaced by {@code ?}</li>
     * </ul>
     *
     * <p><strong>Note:</strong> this is intended for generating migration SQL that is either executed
     * directly or written to an export file.  Do not use it for user-supplied values in production
     * query paths — use parameterized statements there.
     */
    public String literal(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Boolean) {
            return (Boolean) value ? trueLiteral() : falseLiteral();
        }
        if (value instanceof Number) {
            return value.toString();
        }
        String escaped = value.toString().replace("'", "''");
        if (isMySqlFamily()) {
            escaped = escaped.replace("\\", "\\\\");
        }
        return (this == MSSQL ? "N'" : "'") + escaped + "'";
    }

    /**
     * Returns the SQL literal for {@code true}. Oracle and MSSQL use {@code 1}; all others use {@code TRUE}.
     */
    public String trueLiteral() {
        return (this == ORACLE || this == MSSQL) ? "1" : "TRUE";
    }

    /**
     * Returns the SQL literal for {@code false}. Oracle and MSSQL use {@code 0}; all others use {@code FALSE}.
     */
    public String falseLiteral() {
        return (this == ORACLE || this == MSSQL) ? "0" : "FALSE";
    }

    /**
     * Returns a SQL statement that selects one row from {@code qualifiedTable}, using this dialect's
     * row-limiting syntax.
     */
    public String firstRowSql(String qualifiedTable) {
        if (this == MSSQL) {
            return "SELECT TOP 1 1 FROM " + qualifiedTable;
        }
        if (isMySqlFamily()) {
            return "SELECT 1 FROM " + qualifiedTable + " LIMIT 1";
        }
        // ANSI SQL:2008 — works on PostgreSQL, Oracle 12c+, H2
        return "SELECT 1 FROM " + qualifiedTable + " FETCH FIRST 1 ROWS ONLY";
    }

    /**
     * Returns true when this dialect matches the {@code dbmsType} string from a {@code dbms} precondition.
     * Handles aliases: {@code mariadb} matches MARIADB; {@code mysql} matches MYSQL only (not MARIADB,
     * mirroring Liquibase's behaviour).
     */
    public boolean matchesDbmsType(String dbmsType) {
        if (dbmsType == null) {
            return false;
        }
        String lower = dbmsType.toLowerCase(Locale.ROOT);
        return manifestKey.equals(lower);
    }

    /**
     * Whether {@link #selectForUpdateSql(String, String, String)} produces a row-locking statement.
     */
    public boolean supportsSelectForUpdate() {
        return this != OTHER;
    }

    /**
     * A SELECT of {@code column} from {@code table} that locks the matching rows where this dialect supports it;
     * on unsupported dialects it is a plain SELECT.
     */
    public String selectForUpdateSql(String column, String table, String where) {
        String base = "SELECT " + column + " FROM " + table;
        switch (this) {
            case MSSQL:
                return base + " WITH (UPDLOCK, ROWLOCK) WHERE " + where;
            case OTHER:
                return base + " WHERE " + where;
            default:
                return base + " WHERE " + where + " FOR UPDATE";
        }
    }

    /**
     * Whether this dialect is MySQL or MariaDB, which share most of their DDL syntax and quoting rules.
     */
    public boolean isMySqlFamily() {
        return this == MYSQL || this == MARIADB;
    }

    /**
     * The quoted form of the {@code DESCRIPTION} column name; it is a reserved word on MySQL and MariaDB.
     */
    public String quotedDescriptionColumn() {
        return isMySqlFamily() ? "`DESCRIPTION`" : "DESCRIPTION";
    }

    /**
     * The quoted form of {@code column} when it is a reserved word on this dialect that a changelog uses as a column
     * name ({@code PERIOD} on MariaDB, and MySQL accepts the same quoting), otherwise {@code column} unchanged.
     */
    public String quotedColumn(String column) {
        if (isMySqlFamily() && "PERIOD".equalsIgnoreCase(column)) {
            return openQuote() + column + closeQuote();
        }
        return column;
    }

    /**
     * Quotes the reserved column name (see {@link #quotedColumn(String)}) where it is referenced in a SQL expression
     * or condition. Only the upper case word is matched, so identifiers that merely contain it (such as
     * {@code OTP_POLICY_PERIOD}) and the lower case JSON key {@code "period"} are left alone.
     */
    public String quoteReservedColumns(String sql) {
        return isMySqlFamily() ? PERIOD_COLUMN.matcher(sql).replaceAll(quotedColumn("PERIOD")) : sql;
    }

    /**
     * The expression that evaluates to the current timestamp in this database.
     */
    public String currentTimestampSql() {
        switch (this) {
            case ORACLE:
                return "SYSTIMESTAMP";
            case MSSQL:
                return "GETDATE()";
            case OTHER:
                return "CURRENT_TIMESTAMP";
            default:
                return "NOW()";
        }
    }

    // -------------------------------------------------------------------------
    // Export script support
    // -------------------------------------------------------------------------

    /**
     * Statement that must be emitted at the top of an exported script, or {@code null} if none is needed.
     * Oracle SQL*Plus treats '&' in quoted strings as substitution variables, so that behavior is disabled
     * to keep stored values containing '&' (e.g. URIs with query parameters) intact.
     */
    public String exportScriptPreamble() {
        return this == ORACLE ? "SET DEFINE OFF" : null;
    }

    /**
     * The text that terminates {@code sql} in an exported script. MSSQL uses {@code GO} on a new line as a batch
     * separator. Oracle SQL*Plus needs a {@code /} on its own line to execute a PL/SQL block, which would otherwise
     * swallow the statements following it. {@code ;} is sufficient for every other statement and dialect.
     */
    public String scriptTerminator(String sql) {
        if (this == MSSQL) {
            return System.lineSeparator() + "GO";
        }
        if (this == ORACLE && isPlSqlBlock(sql)) {
            return (sql.endsWith(";") ? "" : ";") + System.lineSeparator() + "/";
        }
        return sql.endsWith(";") ? "" : ";";
    }

    private static boolean isPlSqlBlock(String sql) {
        String start = sql.stripLeading().toUpperCase(Locale.ROOT);
        return start.startsWith("BEGIN") || start.startsWith("DECLARE") || PLSQL_UNIT.matcher(start).lookingAt();
    }

    /**
     * The connection's current schema for use in an exported script when no explicit schema is configured.
     *
     * <p>MySQL and MariaDB don't have a separate schema concept: the JDBC catalog (the database name in the JDBC URL)
     * serves as the schema qualifier. PostgreSQL and H2 use the connection schema. Oracle returns the current user as
     * the default schema; SQL Server returns the current default schema from the database metadata. H2 is only used in
     * dev mode so its schema is also resolved.
     */
    public String currentSchema(Connection connection) throws SQLException {
        switch (this) {
            case MYSQL:
            case MARIADB:
                return connection.getCatalog();
            case POSTGRESQL:
            case H2:
                return connection.getSchema();
            case ORACLE:
                // Oracle's default schema is the connected user; DatabaseMetaData.getUserName() returns it in upper case
                return connection.getMetaData().getUserName();
            case MSSQL:
                // SQL Server: query the session's effective default schema
                try (java.sql.Statement st = connection.createStatement();
                     java.sql.ResultSet rs = st.executeQuery("SELECT SCHEMA_NAME()")) {
                    return rs.next() ? rs.getString(1) : null;
                }
            default:
                return null;
        }
    }

    /**
     * A statement that selects {@code schema} (already quoted if it is not a plain identifier) as the default schema
     * for subsequent statements, or {@code null} when this dialect has no single-statement equivalent. MSSQL has no
     * session-level schema switch.
     */
    public String setSchemaSql(String schema) {
        switch (this) {
            case POSTGRESQL:
                return "SET search_path TO " + schema;
            case MYSQL:
            case MARIADB:
                return "USE " + schema;
            case ORACLE:
                return "ALTER SESSION SET CURRENT_SCHEMA = " + schema;
            case H2:
                return "SET SCHEMA " + schema;
            default:
                return null;
        }
    }

    // -------------------------------------------------------------------------
    // DDL generation
    // -------------------------------------------------------------------------

    public String dropTableSql(String table, boolean cascade) {
        if (cascade) {
            if (this == POSTGRESQL) {
                return "DROP TABLE " + table + " CASCADE";
            }
            if (this == ORACLE) {
                return "DROP TABLE " + table + " CASCADE CONSTRAINTS";
            }
        }
        return "DROP TABLE " + table;
    }

    /**
     * @param multiColumn whether the change adds more than one column; Oracle wraps the column in parentheses then
     */
    public String addColumnSql(String table, String columnDefinition, boolean multiColumn) {
        if (this == ORACLE && multiColumn) {
            return "ALTER TABLE " + table + " ADD (" + columnDefinition + ")";
        }
        return "ALTER TABLE " + table + " ADD " + columnDefinition;
    }

    public String dropIndexSql(String indexName, String tableName) {
        if ((isMySqlFamily() || this == MSSQL) && tableName != null && !tableName.isBlank()) {
            return "DROP INDEX " + quoteIdentifier(indexName) + " ON " + tableName;
        }
        return "DROP INDEX " + quoteIdentifier(indexName);
    }

    public String dropPrimaryKeySql(String table, String constraintName) {
        if (!isMySqlFamily() && constraintName != null && !constraintName.isBlank()) {
            return "ALTER TABLE " + table + " DROP CONSTRAINT " + quoteIdentifier(constraintName);
        }
        return "ALTER TABLE " + table + " DROP PRIMARY KEY";
    }

    public String dropForeignKeySql(String table, String constraintName) {
        if (isMySqlFamily()) {
            return "ALTER TABLE " + table + " DROP FOREIGN KEY " + quoteIdentifier(constraintName);
        }
        return "ALTER TABLE " + table + " DROP CONSTRAINT " + quoteIdentifier(constraintName);
    }

    public String dropUniqueConstraintSql(String table, String constraintName) {
        if (isMySqlFamily()) {
            return "ALTER TABLE " + table + " DROP INDEX " + quoteIdentifier(constraintName);
        }
        return "ALTER TABLE " + table + " DROP CONSTRAINT " + quoteIdentifier(constraintName);
    }

    /**
     * @param dataType the dialect-specific column type (see {@link #mapDataType(String)}), needed where the
     *                 syntax restates the column definition
     */
    public String setNotNullSql(String table, String column, String dataType) {
        switch (this) {
            case ORACLE:
                return "ALTER TABLE " + table + " MODIFY " + column + " NOT NULL";
            case MSSQL:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " " + dataType + " NOT NULL";
            case MYSQL:
            case MARIADB:
                return "ALTER TABLE " + table + " MODIFY " + column + " " + dataType + " NOT NULL";
            default:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " SET NOT NULL";
        }
    }

    /**
     * @param dataType the dialect-specific column type (see {@link #mapDataType(String)}), needed where the
     *                 syntax restates the column definition
     */
    public String dropNotNullSql(String table, String column, String dataType) {
        switch (this) {
            case ORACLE:
                return "ALTER TABLE " + table + " MODIFY " + column + " NULL";
            case MSSQL:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " " + dataType + " NULL";
            case MYSQL:
            case MARIADB:
                return "ALTER TABLE " + table + " MODIFY " + column + " " + dataType + " NULL";
            default:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " DROP NOT NULL";
        }
    }

    public String renameColumnSql(String table, String oldName, String newName, String dataType) {
        switch (this) {
            case MYSQL:
            case MARIADB:
                return "ALTER TABLE " + table + " CHANGE " + oldName + " " + newName + " " + dataType;
            case MSSQL:
                return "EXEC sp_rename '" + table + "." + oldName + "', '" + newName + "', 'COLUMN'";
            default:
                return "ALTER TABLE " + table + " RENAME COLUMN " + oldName + " TO " + newName;
        }
    }

    public String renameTableSql(String oldName, String newName) {
        switch (this) {
            case MYSQL:
            case MARIADB:
                return "RENAME TABLE " + oldName + " TO " + newName;
            case MSSQL:
                return "EXEC sp_rename '" + oldName + "', '" + newName + "'";
            default:
                return "ALTER TABLE " + oldName + " RENAME TO " + newName;
        }
    }

    /**
     * @param newDataType the dialect-specific column type (see {@link #mapDataType(String)})
     */
    public String modifyDataTypeSql(String table, String column, String newDataType) {
        switch (this) {
            case POSTGRESQL:
                // PostgreSQL cannot implicitly cast between incompatible types (e.g. varchar → smallint),
                // so always emit a USING clause. The cast is a no-op when the column already has the
                // target type, making the statement safe to run on already-migrated databases too.
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " TYPE " + newDataType
                        + " USING " + column + "::" + newDataType;
            case H2:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " SET DATA TYPE " + newDataType;
            case MSSQL:
                return "ALTER TABLE " + table + " ALTER COLUMN " + column + " " + newDataType;
            default:
                return "ALTER TABLE " + table + " MODIFY " + column + " " + newDataType;
        }
    }

    public String dropDefaultValueSql(String table, String column) {
        if (this == ORACLE) {
            return "ALTER TABLE " + table + " MODIFY " + column + " DEFAULT NULL";
        }
        if (this == MSSQL) {
            // MSSQL defaults are named constraints (usually system-generated names), so look the name up and drop it
            return "DECLARE @sql NVARCHAR(MAX) "
                    + "SELECT @sql = N'ALTER TABLE " + table + " DROP CONSTRAINT ' + QUOTENAME(df.name) "
                    + "FROM sys.columns c INNER JOIN sys.default_constraints df ON df.object_id = c.default_object_id "
                    + "WHERE c.object_id = OBJECT_ID(N'" + table + "') AND c.name = N'" + column + "' "
                    + "IF @sql IS NOT NULL EXEC sp_executesql @sql";
        }
        return "ALTER TABLE " + table + " ALTER COLUMN " + column + " DROP DEFAULT";
    }

    /**
     * Maps a portable (Liquibase-style) column type to this dialect's native type.
     */
    public String mapDataType(String type) {
        if (type == null || type.isBlank()) {
            return type;
        }
        String upper = type.toUpperCase(Locale.ROOT).trim();

        if (upper.startsWith("VARCHAR(")) {
            int len = Integer.parseInt(upper.substring(8, upper.indexOf(')')));
            switch (this) {
                case ORACLE:
                    return "VARCHAR2(" + len + " CHAR)";
                case MSSQL:
                    // Not NVARCHAR: Liquibase created VARCHAR columns as varchar, and a foreign key requires the same
                    // type as the referenced column, so a column added now must match those of existing databases.
                    return len > 8000 ? "VARCHAR(MAX)" : "VARCHAR(" + len + ")";
                case MYSQL:
                case MARIADB:
                    return len > 255 ? "TEXT" : "VARCHAR(" + len + ")";
                default:
                    return "VARCHAR(" + len + ")";
            }
        }

        if (upper.startsWith("NVARCHAR(")) {
            int len = Integer.parseInt(upper.substring(9, upper.indexOf(')')));
            switch (this) {
                case ORACLE:
                    return "NVARCHAR2(" + len + ")";
                case MSSQL:
                    return "NVARCHAR(" + len + ")";
                default:
                    return "VARCHAR(" + len + ")";
            }
        }

        switch (upper) {
            case "BOOLEAN":
                switch (this) {
                    case MYSQL:
                    case MARIADB:
                        return "BIT(1)";
                    case ORACLE:
                        return "NUMBER(1, 0)";
                    case MSSQL:
                        return "BIT";
                    default:
                        return "BOOLEAN";
                }
            case "BIGINT":
                return this == ORACLE ? "NUMBER(19, 0)" : "BIGINT";
            case "INT":
            case "INTEGER":
                return this == ORACLE ? "NUMBER(10, 0)" : "INT";
            case "SMALLINT":
                return this == ORACLE ? "NUMBER(5, 0)" : "SMALLINT";
            case "TINYINT":
                switch (this) {
                    case POSTGRESQL:
                        return "SMALLINT";
                    case ORACLE:
                        return "NUMBER(3, 0)";
                    default:
                        return "TINYINT";
                }
            case "TIMESTAMP":
                switch (this) {
                    case MYSQL:
                    case MARIADB:
                        return "DATETIME(6)";
                    case MSSQL:
                        return "DATETIME2";
                    default:
                        return "TIMESTAMP";
                }
            case "BLOB":
            case "LONGBLOB":
                switch (this) {
                    case POSTGRESQL:
                        return "BYTEA";
                    case MYSQL:
                    case MARIADB:
                        return "LONGBLOB";
                    case ORACLE:
                        return "BLOB";
                    case MSSQL:
                        return "VARBINARY(MAX)";
                    default:
                        return "VARBINARY";
                }
            case "BINARY(64)":
                switch (this) {
                    case POSTGRESQL:
                        return "BYTEA";
                    case ORACLE:
                        return "RAW(64)";
                    default:
                        return "VARBINARY(64)";
                }
            case "TINYBLOB(16)":
                switch (this) {
                    case POSTGRESQL:
                        return "BYTEA";
                    case MYSQL:
                    case MARIADB:
                        return "TINYBLOB";
                    case ORACLE:
                        return "RAW(16)";
                    default:
                        return "VARBINARY(16)";
                }
            case "CLOB":
            case "NCLOB":
                switch (this) {
                    case POSTGRESQL:
                        return "TEXT";
                    case MYSQL:
                    case MARIADB:
                        return "LONGTEXT";
                    case ORACLE:
                        return "NCLOB";
                    case MSSQL:
                        return "NVARCHAR(MAX)";
                    default:
                        return "CLOB";
                }
            case "TEXT":
            case "TEXT(25500)":
                switch (this) {
                    case ORACLE:
                        return "CLOB";
                    case MSSQL:
                        return "VARCHAR(MAX)";
                    default:
                        return "TEXT";
                }
            default:
                return type;
        }
    }
}
