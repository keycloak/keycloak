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

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.keycloak.connections.jpa.entityprovider.JpaEntityProvider;
import org.keycloak.connections.jpa.lock.JdbcDBLockProvider;
import org.keycloak.connections.jpa.updater.JpaUpdaterProvider;
import org.keycloak.connections.jpa.updater.jdbc.ChangeLogHistory.ChangeSetKey;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogXmlParser;
import org.keycloak.connections.jpa.util.JpaUtils;
import org.keycloak.models.KeycloakSession;

import org.jboss.logging.Logger;

/**
 * JDBC implementation of {@link JpaUpdaterProvider}.
 *
 * <h3>Architecture</h3>
 * Parses the XML changelog ({@code META-INF/jpa-changelog-master.xml}) into a migration manifest,
 * evaluates preconditions using {@link PreconditionEvaluator}, and executes or exports change-sets
 * through a {@link SqlSink} ({@link JdbcSqlSink} for live execution, {@link ScriptSqlSink} for export).
 * The shared {@link ChangeSetRunner} drives both modes from a single code path.
 *
 * <h3>Compatibility</h3>
 * Reads and writes the {@code DATABASECHANGELOG} / {@code DATABASECHANGELOGLOCK} tables in the format
 * that was historically created by Liquibase, so databases created by earlier versions are upgraded in place.
 *
 * <h3>Custom {@link JpaEntityProvider} changelogs</h3>
 * Providers that need schema changes implement {@link JpaEntityProvider#getChangelogLocation()}.
 * The XML changelog is parsed into a {@link MigrationManifest} and the same native engine runs it against
 * a dedicated history table ({@code DATABASECHANGELOG_<factoryId>}).
 */
public class JdbcJpaUpdaterProvider implements JpaUpdaterProvider {

    private static final Logger logger = Logger.getLogger(JdbcJpaUpdaterProvider.class);

    /**
     * Session attribute name set by {@code QuarkusJpaConnectionProviderFactory}
     * to indicate whether the master changelog should be verified and run on this boot.
     * When {@code false} (same-version restart) we skip the master changelog check entirely.
     */
    public static final String VERIFY_AND_RUN_MASTER_CHANGELOG = "VERIFY_AND_RUN_MASTER_CHANGELOG";

    private final KeycloakSession session;
    /**
     * Whether the master {@code DATABASECHANGELOG} table already existed when this server started.
     * Used by {@code export()} to decide whether to emit the {@code CREATE TABLE} DDL.
     * {@code null} means not yet checked.
     */
    private Boolean masterChangelogTablePreExisted;
    /**
     * Whether the {@code DATABASECHANGELOGLOCK} table already existed when this server started. Recorded during
     * validation, which runs before the database lock is taken and creates the table.
     * {@code null} means not yet checked.
     */
    private Boolean lockTablePreExisted;

    private final long indexCreationThreshold;

    public JdbcJpaUpdaterProvider(KeycloakSession session, long indexCreationThreshold) {
        this.session = session;
        this.indexCreationThreshold = indexCreationThreshold;
    }

    // -------------------------------------------------------------------------
    // validate()
    // -------------------------------------------------------------------------

    @Override
    public Status validate(Connection connection, String defaultSchema) {
        logger.debug("Validating if database is updated");
        try {
            recordMasterTablePreExistence(connection, defaultSchema);
            // also needed when the master changelog check is skipped, as the provider history tables are read unqualified
            // when the schema needs quoting
            applySchema(connection, defaultSchema);

            if (needsVerifyMasterChangelog()) {
                Status masterStatus = validateMasterChangelog(connection, defaultSchema);
                if (masterStatus != Status.VALID) {
                    return masterStatus;
                }
            }

            // Custom JpaEntityProvider manifests — native path.
            SqlDialect sqlDialect = SqlDialect.of(connection);
            Set<JpaEntityProvider> jpaProviders = session.getAllProviders(JpaEntityProvider.class);
            for (JpaEntityProvider jpaProvider : jpaProviders) {
                MigrationManifest providerManifest = parseProviderManifest(jpaProvider, defaultSchema);
                if (providerManifest != null) {
                    String changelogTableName = JpaUtils.getCustomChangelogTableName(jpaProvider.getFactoryId());
                    Set<ChangeSetKey> executed = ChangeLogHistory.loadExecuted(connection, defaultSchema, changelogTableName);
                    List<ChangeSetDescriptor> pending = ChangeLogHistory.computePending(providerManifest, executed, sqlDialect);
                    if (!pending.isEmpty()) {
                        return Status.OUTDATED;
                    }
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to validate database", e);
        }

        return Status.VALID;
    }

    private Status validateMasterChangelog(Connection connection, String defaultSchema) throws SQLException {
        SqlDialect sqlDialect = SqlDialect.of(connection);
        MigrationManifest manifest = MigrationManifestLoader.load(defaultSchema);

        Set<ChangeSetKey> executed = ChangeLogHistory.loadExecuted(connection, defaultSchema,
                ChangeLogHistory.CHANGELOG_TABLE);
        List<ChangeSetDescriptor> pending = ChangeLogHistory.computePending(manifest, executed, sqlDialect);

        if (pending.isEmpty()) {
            logger.debugf("Validation passed. Database is up-to-date for master changelog (%d change-sets)",
                    manifest.getChangeSets().size());
            return Status.VALID;
        }

        // change-sets restricted to other DBMS never become pending, so compare against the applicable ones
        int applicable = ChangeLogHistory.computePending(manifest, Set.of(), sqlDialect).size();
        if (pending.size() == applicable) {
            logger.debugf("Validation: no executed change-sets found — database is EMPTY");
            return Status.EMPTY;
        }

        logger.debugf("Validation failed. %d pending change-set(s) out of %d applicable", pending.size(),
                applicable);
        return Status.OUTDATED;
    }

    // -------------------------------------------------------------------------
    // update()
    // -------------------------------------------------------------------------

    @Override
    public void update(Connection connection, String defaultSchema) {
        logger.debug("Starting database update");
        try {
            if (needsVerifyMasterChangelog()) {
                runMasterChangelog(connection, null, defaultSchema);
            }
            runCustomProviderChangelogs(connection, null, defaultSchema);
        } catch (IOException | SQLException e) {
            throw new RuntimeException("Failed to update database", e);
        }
    }

    // -------------------------------------------------------------------------
    // export()
    // -------------------------------------------------------------------------

    @Override
    public void export(Connection connection, String defaultSchema, File file) {
        logger.debug("Starting database export (manual migration mode)");
        try (FileWriter writer = new FileWriter(file)) {
            SqlDialect dialect = SqlDialect.of(connection);

            String preamble = dialect.exportScriptPreamble();
            if (preamble != null) {
                writer.write(preamble);
                writer.write(System.lineSeparator());
                writer.write(System.lineSeparator());
            }

            // When no explicit --db-schema is configured, fall back to the connection's current
            // schema/catalog so the exported script is self-contained (schema-selected and
            // table-qualified) regardless of where the DBA runs it.
            String effectiveSchema = defaultSchema;
            if (effectiveSchema == null || effectiveSchema.isBlank()) {
                effectiveSchema = connectionSchema(connection, dialect);
            }

            // Emit a dialect-specific schema-selection statement so that unqualified DDL in the
            // manifest resolves to the correct schema when the script is applied outside Keycloak.
            String schemaSetSql = schemaSetStatement(dialect, effectiveSchema);
            if (schemaSetSql != null) {
                writer.write(schemaSetSql);
                writer.write(dialect.scriptTerminator(schemaSetSql));
                writer.write(System.lineSeparator());
                writer.write(System.lineSeparator());
            }

            runMasterChangelog(connection, writer, effectiveSchema);
            runCustomProviderChangelogs(connection, writer, effectiveSchema);
        } catch (IOException | SQLException e) {
            throw new RuntimeException("Failed to export database migration script", e);
        }
    }

    /**
     * Returns the connection's current schema name for use in an exported script when no explicit
     * {@code --db-schema} is configured, or {@code null} if it cannot be determined.
     */
    static String connectionSchema(Connection connection, SqlDialect dialect) {
        try {
            return dialect.currentSchema(connection);
        } catch (SQLException e) {
            logger.warnf("Could not determine connection schema for export: %s", e.getMessage());
            return null;
        }
    }

    /**
     * Returns a dialect-specific SQL statement that selects {@code schema} as the default schema
     * for subsequent statements in an exported script, or {@code null} when no such statement is
     * needed (schema is blank, or the dialect has no single-statement equivalent).
     *
     * <p>This ensures that unqualified table names in the manifest DDL resolve to the correct schema
     * when the exported script is applied outside Keycloak. A schema that is not a plain identifier
     * (for example {@code keycloak-test}) is quoted, as {@link SqlDialect#qualified} leaves it out of
     * the table references.
     */
    static String schemaSetStatement(SqlDialect dialect, String schema) {
        if (schema == null || schema.isBlank()) {
            return null;
        }
        return dialect.setSchemaSql(dialect.quoteIdentifier(schema));
    }

    // -------------------------------------------------------------------------
    // Shared execution entry-point
    // -------------------------------------------------------------------------

    /**
     * Runs the master changelog using the native engine.
     *
     * @param writer when non-null: export mode (write to file); when null: update mode (execute on connection)
     */
    private void runMasterChangelog(Connection connection, Writer writer, String defaultSchema)
            throws SQLException, IOException {
        runChangelog(connection, writer, defaultSchema, MigrationManifestLoader.load(defaultSchema),
                ChangeLogHistory.CHANGELOG_TABLE, true);
    }

    private static MigrationManifest parseProviderManifest(JpaEntityProvider jpaProvider, String schema) {
        String changelog = jpaProvider.getChangelogLocation();
        if (changelog == null) {
            return null;
        }
        return ChangelogXmlParser.parse(changelog, jpaProvider.getClass().getClassLoader(), schema);
    }

    /**
     * Runs custom {@link JpaEntityProvider} manifests using the native engine.
     * Each provider gets its own history table ({@code DATABASECHANGELOG_<factoryId>}).
     */
    private void runCustomProviderChangelogs(Connection connection, Writer writer, String defaultSchema)
            throws IOException, SQLException {
        Set<JpaEntityProvider> jpaProviders = session.getAllProviders(JpaEntityProvider.class);
        for (JpaEntityProvider jpaProvider : jpaProviders) {
            MigrationManifest providerManifest = parseProviderManifest(jpaProvider, defaultSchema);
            if (providerManifest != null) {
                String changelogTableName = JpaUtils.getCustomChangelogTableName(jpaProvider.getFactoryId());
                runChangelog(connection, writer, defaultSchema, providerManifest, changelogTableName, false);
            }
        }
    }

    /**
     * Runs one manifest against its history table; shared by the master changelog and the provider changelogs.
     *
     * @param writer   when non-null: export mode (write to file); when null: update mode (execute on connection)
     * @param isMaster whether this is the master changelog, which has the export header
     */
    private void runChangelog(Connection connection, Writer writer, String defaultSchema,
            MigrationManifest manifest, String historyTable, boolean isMaster) throws SQLException, IOException {
        SqlDialect sqlDialect = SqlDialect.of(connection);
        applySchema(connection, defaultSchema);

        boolean wasAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            boolean tableExisted = ChangeLogHistory.namedTableExists(connection, defaultSchema, historyTable);
            boolean missingDeploymentId = tableExisted
                    && ChangeLogHistory.missingDeploymentIdColumn(connection, defaultSchema, historyTable);
            String deploymentId = generateDeploymentId();

            SqlSink sink;
            if (writer != null) {
                ScriptSqlSink script = new ScriptSqlSink(writer, sqlDialect);
                sink = script;

                if (isMaster) {
                    // Emit header when DB is empty
                    if (Boolean.FALSE.equals(masterChangelogTablePreExisted)) {
                        script.comment("*********************************************************************");
                        script.comment("* Keycloak database creation script - apply this script to empty DB *");
                        script.comment("*********************************************************************");
                        script.comment("Change Log: META-INF/jpa-changelog-master.xml");
                        script.comment("");
                        script.comment("Create Database Change Log Table");
                        script.execute(HistoryTableManager.createTableSql(sqlDialect, defaultSchema, historyTable),
                                "create-changelog-table");
                        if (sqlDialect.isMySqlFamily()) {
                            script.comment("Add primary key to DATABASECHANGELOG table for MySQL");
                            script.execute(HistoryTableManager.mysqlAddPrimaryKeySql(defaultSchema, historyTable),
                                    "create-changelog-pk");
                        }
                    }
                    // The lock table is created by the server when it takes the database lock, which fails for a
                    // database user without DDL privileges, so a database set up only by the script needs it too.
                    // It is shared by all changelogs, so it is emitted once, here, and only when it did not exist.
                    if (Boolean.FALSE.equals(lockTablePreExisted)) {
                        script.comment("Create Database Lock Table");
                        script.execute(JdbcDBLockProvider.createTableSql(sqlDialect,
                                sqlDialect.qualify(JdbcDBLockProvider.LOCK_TABLE_NAME, defaultSchema)),
                                "create-lock-table");
                    }
                } else if (!tableExisted) {
                    script.comment("Create changelog table for custom provider");
                    script.execute(HistoryTableManager.createTableSql(sqlDialect, defaultSchema, historyTable),
                            "create-provider-changelog-table");
                    if (sqlDialect.isMySqlFamily()) {
                        script.execute(HistoryTableManager.mysqlAddPrimaryKeySql(defaultSchema, historyTable),
                                "create-provider-changelog-pk");
                    }
                }

                // Emit DEPLOYMENT_ID backfill DDL when column is missing
                if (missingDeploymentId) {
                    script.comment("Add missing DEPLOYMENT_ID column");
                    script.execute(HistoryTableManager.addDeploymentIdColumnSql(sqlDialect, defaultSchema, historyTable),
                            "add-deployment-id");
                    script.execute(
                            HistoryTableManager.backfillDeploymentIdSql(sqlDialect, defaultSchema, historyTable)
                                    .replace("?", "'" + deploymentId + "'"),
                            "backfill-deployment-id");
                    script.execute(HistoryTableManager.setDeploymentIdNotNullSql(sqlDialect, defaultSchema, historyTable),
                            "set-deployment-id-not-null");
                }
            } else {
                sink = new JdbcSqlSink(connection);

                // Create history table if needed
                if (!tableExisted) {
                    try (Statement st = connection.createStatement()) {
                        st.execute(HistoryTableManager.createTableSql(sqlDialect, defaultSchema, historyTable));
                        connection.commit();
                    }
                    if (sqlDialect.isMySqlFamily()
                            && !hasPrimaryKey(connection, defaultSchema, historyTable)) {
                        try (Statement st = connection.createStatement()) {
                            st.execute(HistoryTableManager.mysqlAddPrimaryKeySql(defaultSchema, historyTable));
                            connection.commit();
                        }
                    }
                }

                // Backfill DEPLOYMENT_ID if missing
                if (missingDeploymentId) {
                    HistoryTableManager.backfillDeploymentId(connection, sqlDialect, defaultSchema,
                            historyTable, deploymentId);
                }
            }

            Set<ChangeSetKey> executed = ChangeLogHistory.loadExecuted(connection, defaultSchema, historyTable);
            int startOrder = ChangeLogHistory.maxOrderExecuted(connection, defaultSchema, historyTable);
            ChangeSetRunner runner = new ChangeSetRunner(connection, defaultSchema, historyTable,
                    sqlDialect, manifest, indexCreationThreshold, session);
            runner.run(sink, executed, deploymentId, startOrder);
        } catch (Exception | Error e) {
            if (writer == null) {
                try {
                    connection.rollback();
                } catch (SQLException ex) {
                    logger.warn("Failed to rollback transaction after changelog failure", ex);
                }
            }
            throw e;
        } finally {
            connection.setAutoCommit(wasAutoCommit);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private boolean needsVerifyMasterChangelog() {
        return session.getAttributeOrDefault(VERIFY_AND_RUN_MASTER_CHANGELOG, Boolean.TRUE);
    }

    private void recordMasterTablePreExistence(Connection connection, String schema) throws SQLException {
        if (masterChangelogTablePreExisted == null) {
            masterChangelogTablePreExisted = ChangeLogHistory.tableExists(connection, schema);
        }
        if (lockTablePreExisted == null) {
            lockTablePreExisted = ChangeLogHistory.namedTableExists(connection, schema,
                    JdbcDBLockProvider.LOCK_TABLE_NAME);
        }
    }

    private static void applySchema(Connection connection, String schema) {
        if (schema == null || schema.isBlank()) {
            return;
        }
        try {
            String effectiveSchema = ChangeLogHistory.effectiveSchema(connection, schema);
            // MySQL and MariaDB drivers in catalog mode (the default) take the database as the catalog, and
            // setSchema() does not switch it, so unqualified statements would otherwise hit the URL's database
            if (SqlDialect.of(connection).isMySqlFamily() && connection.getCatalog() != null) {
                connection.setCatalog(effectiveSchema);
            }
            connection.setSchema(effectiveSchema);
        } catch (SQLException e) {
            logger.warnf("Could not set connection schema to '%s': %s", schema, e.getMessage());
        }
    }

    private static String generateDeploymentId() {
        // 10 digit random number matching Liquibase's format
        long val = (long) (new Random().nextDouble() * 9_000_000_000L) + 1_000_000_000L;
        return String.valueOf(val);
    }

    private static boolean hasPrimaryKey(Connection connection, String schema, String tableName) throws SQLException {
        String catalog = ChangeLogHistory.metadataCatalog(connection, schema);
        String effectiveSchema = ChangeLogHistory.effectiveSchema(connection, schema);
        try (ResultSet rs = connection.getMetaData().getPrimaryKeys(catalog, effectiveSchema, tableName)) {
            return rs.next();
        }
    }

    @Override
    public void close() {
    }
}
