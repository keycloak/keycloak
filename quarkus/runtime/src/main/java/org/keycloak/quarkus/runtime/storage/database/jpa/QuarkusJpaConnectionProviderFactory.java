/*
 * Copyright 2021 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.quarkus.runtime.storage.database.jpa;

import java.io.File;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import jakarta.enterprise.inject.Instance;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.keycloak.ServerStartupError;
import org.keycloak.common.Version;
import org.keycloak.common.util.Environment;
import org.keycloak.config.DatabaseOptions;
import org.keycloak.config.TransactionOptions;
import org.keycloak.config.database.Database;
import org.keycloak.connections.jpa.AsyncCommitIntegrator;
import org.keycloak.connections.jpa.updater.JpaUpdaterProvider;
import org.keycloak.connections.jpa.util.JpaUtils;
import org.keycloak.migration.MigrationModelManager;
import org.keycloak.migration.ModelVersion;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.dblock.DBLockManager;
import org.keycloak.models.dblock.DBLockProvider;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.provider.ServerInfoAwareProviderFactory;
import org.keycloak.quarkus.runtime.configuration.Configuration;

import io.quarkus.arc.Arc;
import io.quarkus.runtime.configuration.DurationConverter;
import org.jboss.logging.Logger;
import org.postgresql.PGConnection;
import org.postgresql.PGStatement;

import static org.keycloak.config.TransactionOptions.MIGRATION_TRANSACTION_TIMEOUT;
import static org.keycloak.connections.jpa.util.JpaUtils.configureNamedQuery;
import static org.keycloak.models.utils.KeycloakModelUtils.runJobInTransaction;
import static org.keycloak.quarkus.runtime.storage.database.liquibase.QuarkusJpaUpdaterProvider.VERIFY_AND_RUN_MASTER_CHANGELOG;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
public class QuarkusJpaConnectionProviderFactory extends AbstractJpaConnectionProviderFactory implements ServerInfoAwareProviderFactory {

    public static final String QUERY_PROPERTY_PREFIX = "kc.query.";
    private static final Logger logger = Logger.getLogger(QuarkusJpaConnectionProviderFactory.class);
    private static final String SQL_GET_LATEST_VERSION = "SELECT ID, VERSION FROM %sMIGRATION_MODEL ORDER BY UPDATE_TIME DESC";
    private static final String PSQL_INVALID_SQL_STATEMENT_NAME = "26000";
    private static final String PSQL_DUPLICATE_PREPARED_STATEMENT = "42P05";
    private static final String MIGRATION_TRANSACTION_TIMEOUT_KEY = "migrationTransactionTimeout";

    enum MigrationStrategy {
        UPDATE, VALIDATE, MANUAL
    }

    private Map<String, String> operationalInfo;

    @Override
    public String getId() {
        return "quarkus";
    }

    private void addSpecificNamedQueries(KeycloakSession session) {
        EntityManager em = createEntityManager(entityManagerFactory, session, false);

        try {
            Map<String, Object> unitProperties = entityManagerFactory.getProperties();

            for (Map.Entry<String, Object> entry : unitProperties.entrySet()) {
                if (entry.getKey().startsWith(QUERY_PROPERTY_PREFIX)) {
                    configureNamedQuery(entry.getKey().substring(QUERY_PROPERTY_PREFIX.length()), entry.getValue().toString(), em);
                }
            }
        } finally {
            JpaUtils.closeEntityManager(em);
        }
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        super.postInit(factory);
        if (config.getBoolean("asyncCommit", true)) {
            boolean xaEnabled = Configuration.isKcPropertyTrue(TransactionOptions.TRANSACTION_XA_ENABLED.getKey());
            AsyncCommitIntegrator.registerListeners(entityManagerFactory, xaEnabled);
        }

        checkMySQLWaitTimeout();
        checkGaleraSyncWait();
        checkIsolationLevel();
        checkMySQLBinlogFormat();
        checkMSSQLIsolationLevel();
        checkUtf8Encoding();
        checkPostgreSQLPreparedStatements();

        String id = null;
        String version = null;
        String schema = getSchema();
        boolean schemaChanged;

        try {
            KeycloakModelUtils.setTransactionLimit(factory, getMigrationTransactionTimeout());
        } catch (Exception e) {
            logErrorSettingMigrationTransactionTimeout(e);
        }
        try (Connection connection = getConnection(); KeycloakSession session = factory.create()) {
            try {
                try (Statement statement = connection.createStatement()) {
                    try (ResultSet rs = statement.executeQuery(String.format(SQL_GET_LATEST_VERSION, getSchema(schema)))) {
                        if (rs.next()) {
                            id = rs.getString(1);
                            version = rs.getString(2);
                        }
                    }
                }
            } catch (SQLException ignore) {
                // migration model probably does not exist so we assume the database is empty
            }
            createOperationalInfo(connection);
            addSpecificNamedQueries(session);
            schemaChanged = createOrUpdateSchema(schema, version, connection, session);
        } catch (SQLException cause) {
            throw new RuntimeException("Failed to update database.", cause);
        }

        if (schemaChanged || Environment.isNonServerMode()) {
            runJobInTransaction(factory, this::initSchema);
        } else {
            Version.RESOURCES_VERSION = id;
        }
        // don't need to put this in a finally block as any exception thrown here will stop the server.
        try {
            // 0 means to revert to the default timeout.
            KeycloakModelUtils.setTransactionLimit(factory, 0);
        } catch (Exception e) {
            logErrorSettingMigrationTransactionTimeout(e);
        }

        checkMissingIndexes(factory);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name("initializeEmpty")
                .type("boolean")
                .helpText("Initialize database if empty. Defaults to true, unless migrationStrategy is set to manual or validate. Only affects the manual and validate strategies: with the update strategy an empty database is always initialized. If set to false the database has to be manually initialized. If you want to manually initialize the database set migrationStrategy to manual which will create a file with SQL commands to initialize the database.")
                .add()
                .property()
                .name("migrationStrategy")
                .type("string")
                .helpText("Strategy to use to migrate database. Valid values are update, manual and validate. Update will automatically migrate the database schema. Manual will export the required changes to a file with SQL commands that you can manually execute on the database. Validate will simply check if the database is up-to-date.")
                .options("update", "manual", "validate")
                .defaultValue("update")
                .add()
                .property()
                .name("migrationExport")
                .type("string")
                .helpText("Path for where to write manual database initialization/migration file.")
                .add()
                .property()
                .name("asyncCommit")
                .type("boolean")
                .helpText("If enabled, transactions that only modify ephemeral entities (such as authentication sessions or events) use asynchronous commit on PostgreSQL, skipping the WAL fsync wait. This improves throughput but means the last few milliseconds of such transactions may be lost on a crash. Automatically disabled on Aurora PostgreSQL when logical replication is active.")
                .defaultValue(true)
                .add()
                .property()
                .name("autoCreateMissingIndexes")
                .type("boolean")
                .helpText("If enabled, missing database indexes are automatically created using online/concurrent DDL after startup on databases that support it (PostgreSQL, Oracle, MySQL/MariaDB, and MSSQL Enterprise/Developer/Azure SQL). If disabled, missing indexes are only logged for manual creation.")
                .defaultValue(true)
                .add()
                .build();
    }

    @Override
    protected EntityManagerFactory getEntityManagerFactory() {
        Instance<EntityManagerFactory> instance = Arc.container().select(EntityManagerFactory.class);

        if (!instance.isResolvable()) {
            throw new IllegalStateException("Failed to resolve the default entity manager factory");
        }

        return instance.get();
    }

    @Override
    public Map<String, String> getOperationalInfo() {
        return operationalInfo;
    }

    @Override
    public int order() {
        return 100;
    }

    private MigrationStrategy getMigrationStrategy() {
        String migrationStrategy = config.get("migrationStrategy");
        if (migrationStrategy == null) {
            // Support 'databaseSchema' for backwards compatibility
            migrationStrategy = config.get("databaseSchema");
        }

        if (migrationStrategy != null) {
            return MigrationStrategy.valueOf(migrationStrategy.toUpperCase());
        } else {
            return MigrationStrategy.UPDATE;
        }
    }

    private void initSchema(KeycloakSession session) {
        logger.debug("Calling migrateModel");
        migrateModel(session);
    }

    private void migrateModel(KeycloakSession session) {
        // Using a lock to prevent concurrent migration in concurrently starting nodes
        DBLockManager dbLockManager = new DBLockManager(session);
        DBLockProvider dbLock = dbLockManager.getDBLock();
        dbLock.waitForLock(DBLockProvider.Namespace.DATABASE);
        try {
            MigrationModelManager.migrate(session);
        } finally {
            dbLock.releaseLock();
        }
    }

    private String getSchema(String schema) {
        return schema == null ? "" : schema + ".";
    }

    private File getDatabaseUpdateFile() {
        String databaseUpdateFile = config.get("migrationExport", "keycloak-database-update.sql");
        return new File(databaseUpdateFile);
    }

    private void createOperationalInfo(Connection connection) {
        try {
            operationalInfo = new LinkedHashMap<>();
            DatabaseMetaData md = connection.getMetaData();
            operationalInfo.put("databaseProduct", md.getDatabaseProductName() + " " + md.getDatabaseProductVersion());
            operationalInfo.put("databaseDriver", md.getDriverName() + " " + md.getDriverVersion());
            operationalInfo.put("migrationTimeout", getMigrationTransactionTimeout() + " seconds");
            logger.debugf("Database info: %s", operationalInfo.toString());
        } catch (SQLException e) {
            logger.warn("Unable to prepare operational info due database exception: " + e.getMessage());
        }
    }

    private boolean createOrUpdateSchema(String schema, String version, Connection connection, KeycloakSession session) {
        MigrationStrategy strategy = getMigrationStrategy();
        // An explicit migration strategy wins over the implicit initialization of an empty database, so the
        // default of initializeEmpty depends on the strategy. An explicitly configured value always wins.
        boolean initializeEmpty = config.getBoolean("initializeEmpty", strategy == MigrationStrategy.UPDATE);
        File databaseUpdateFile = getDatabaseUpdateFile();

        JpaUpdaterProvider updater = session.getProvider(JpaUpdaterProvider.class);

        boolean requiresMigration = version == null || !version.equals(new ModelVersion(Version.VERSION).toString());
        session.setAttribute(VERIFY_AND_RUN_MASTER_CHANGELOG, requiresMigration);

        JpaUpdaterProvider.Status status = updater.validate(connection, schema);

        if (status == JpaUpdaterProvider.Status.VALID) {
            logger.debug("Database is up-to-date");
        } else if (status == JpaUpdaterProvider.Status.EMPTY) {
            if (initializeEmpty) {
                update(connection, schema, session, updater);
            } else {
                switch (strategy) {
                    case UPDATE:
                        update(connection, schema, session, updater);
                        break;
                    case MANUAL:
                        export(connection, schema, databaseUpdateFile, session, updater);
                        throw new ServerStartupError("Database not initialized, please initialize database with " + databaseUpdateFile.getAbsolutePath(), false);
                    case VALIDATE:
                        throw new ServerStartupError("Database not initialized, please enable database initialization", false);
                }
            }
        } else {
            switch (strategy) {
                case UPDATE:
                    update(connection, schema, session, updater);
                    break;
                case MANUAL:
                    export(connection, schema, databaseUpdateFile, session, updater);
                    throw new ServerStartupError("Database not up-to-date, please migrate database with " + databaseUpdateFile.getAbsolutePath(), false);
                case VALIDATE:
                    throw new ServerStartupError("Database not up-to-date, please enable database migration", false);
            }
        }

        return requiresMigration;
    }

    private void update(Connection connection, String schema, KeycloakSession session, JpaUpdaterProvider updater) {
        DBLockManager dbLockManager = new DBLockManager(session);
        DBLockProvider dbLock2 = dbLockManager.getDBLock();
        dbLock2.waitForLock(DBLockProvider.Namespace.DATABASE);
        try {
            updater.update(connection, schema);
        } finally {
            dbLock2.releaseLock();
        }
    }

    private void export(Connection connection, String schema, File databaseUpdateFile, KeycloakSession session,
            JpaUpdaterProvider updater) {
        DBLockManager dbLockManager = new DBLockManager(session);
        DBLockProvider dbLock2 = dbLockManager.getDBLock();
        dbLock2.waitForLock(DBLockProvider.Namespace.DATABASE);
        try {
            updater.export(connection, schema, databaseUpdateFile);
        } finally {
            dbLock2.releaseLock();
        }
    }

    /**
     * Verifies that server-side prepared statements survive a change of the server connection behind a database proxy.
     * Proxies like PgBouncer in transaction mode without prepared statement support (PgBouncer before 1.21 or
     * {@code max_prepared_statements=0}) hand out a different server connection per transaction. Then the statements
     * named by the JDBC driver are missing, which fails randomly at runtime and, for example, aborts a database migration halfway.
     * <p>
     * The check needs two concurrent connections to the database: one is held busy in an open transaction while the other
     * runs the probe. This is no additional requirement, as the database migration holds the lock in an open transaction on
     * one connection while it uses a second one. If the proxy offers only a single server connection, the probe waits until
     * its query timeout expires and the result is treated as inconclusive.
     */
    private void checkPostgreSQLPreparedStatements() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        if (Database.Vendor.POSTGRES != Database.getVendor(db).orElseThrow()) {
            return;
        }

        try (Connection probe = getConnection(); Connection blocker = getConnection()) {
            if (!probe.isWrapperFor(PGConnection.class)) {
                return;
            }
            int prepareThreshold = probe.unwrap(PGConnection.class).getPrepareThreshold();
            if (prepareThreshold <= 0) {
                // the driver doesn't use named statements, nothing to verify
                return;
            }

            try (PreparedStatement statement = probe.prepareStatement("SELECT 1")) {
                statement.unwrap(PGStatement.class).setPrepareThreshold(prepareThreshold);
                // The driver switches to a named server-side statement after the threshold is reached.
                for (int i = 0; i <= prepareThreshold; i++) {
                    statement.executeQuery().close();
                }

                // Keep the server connection that was just used busy in an open transaction. A proxy in transaction
                // mode needs to serve the probe from a different server connection, where the named statement doesn't exist.
                blocker.setAutoCommit(false);
                try (Statement blockerStatement = blocker.createStatement()) {
                    blockerStatement.execute("SELECT 1");
                }
                statement.setQueryTimeout(10);
                statement.executeQuery().close();
            } finally {
                blocker.rollback();
            }
        } catch (SQLException e) {
            if (PSQL_INVALID_SQL_STATEMENT_NAME.equals(e.getSQLState()) || PSQL_DUPLICATE_PREPARED_STATEMENT.equals(e.getSQLState())) {
                throw new ServerStartupError("The database connection doesn't support server-side prepared statements, which is typical for a database proxy like PgBouncer in transaction mode. "
                        + "Keycloak's connection pool doesn't need a database proxy, so connect directly to the database. "
                        + "If you can't avoid the proxy, use PgBouncer 1.21 or later with 'max_prepared_statements' set to a value greater than 0, "
                        + "use the session pool mode, or disable server-side prepared statements by adding 'prepareThreshold=0' to the JDBC URL. "
                        + "See the 'Configuring the database' guide for details. "
                        + "Failure: " + e.getMessage(), false);
            }
            logger.debugf(e, "Unable to verify prepared statement support due to database exception");
        }
    }

    private void checkMySQLWaitTimeout() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();
        if (!(Database.Vendor.MYSQL == vendor || Database.Vendor.MARIADB == vendor)) {
            return;
        }

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW VARIABLES LIKE 'wait_timeout'")) {
            if (rs.next()) {
                var waitTimeout = rs.getInt(2);
                var poolMaxLifetime = DurationConverter.parseDuration(Configuration.getConfigValue(DatabaseOptions.DB_POOL_MAX_LIFETIME).getValue());
                if (poolMaxLifetime.getSeconds() >= waitTimeout) {
                    logger.warnf("%1$s 'wait_timeout=%2$d' is less than or equal to the configured '%3$s=%4$s' duration. " +
                                "This can cause 'No operations allowed after connection closed' exceptions, which can impact Keycloak operations. " +
                                "To avoid such issues, set '%3$s' to a duration smaller than '%2$d' seconds.",
                          vendor, waitTimeout, DatabaseOptions.DB_POOL_MAX_LIFETIME.getKey(), poolMaxLifetime);
                }
            }
        } catch (SQLException e) {
            logger.warnf(e, "Unable to validate %s 'wait_timeout' due to database exception", vendor);
        }
    }

    private void checkMySQLBinlogFormat() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();
        if (!(Database.Vendor.MYSQL == vendor || Database.Vendor.MARIADB == vendor)) {
            return;
        }

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW VARIABLES LIKE 'binlog_format'")) {
            if (rs.next() && "STATEMENT".equalsIgnoreCase(rs.getString(2))) {
                logger.errorf("%s 'binlog_format' is set to 'STATEMENT', which is incompatible with the READ COMMITTED transaction isolation level. "
                        + "Change it to 'ROW' or 'MIXED' by running: SET GLOBAL binlog_format = 'ROW'", vendor);
            }
        } catch (SQLException e) {
            logger.warnf(e, "Unable to validate %s 'binlog_format' due to database exception", vendor);
        }
    }

    private void checkGaleraSyncWait() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();
        if (!(Database.Vendor.MYSQL == vendor || Database.Vendor.MARIADB == vendor)) {
            return;
        }

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("SHOW VARIABLES LIKE 'wsrep_on'")) {
                if (!rs.next() || !"ON".equalsIgnoreCase(rs.getString(2))) {
                    // not a Galera node, no further checks needed
                    return;
                }
            }
            try (ResultSet rs = statement.executeQuery("SHOW VARIABLES LIKE 'wsrep_sync_wait'")) {
                if (rs.next() && "0".equals(rs.getString(2))) {
                    logger.errorf("Galera Cluster detected with 'wsrep_sync_wait = 0'. "
                            + "This will cause stale reads when requests are routed to different nodes. "
                            + "Set 'wsrep_sync_wait = 1' on all Galera nodes to enable causal reads.");
                }
            }
        } catch (SQLException e) {
            logger.warnf(e, "Unable to validate Galera 'wsrep_sync_wait' due to database exception");
        }
    }

    private void checkIsolationLevel() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();

        try (Connection connection = getConnection()) {
            int isolation = connection.getTransactionIsolation();
            if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
                throw new ServerStartupError(String.format(
                        "%s transaction isolation level is %d, but Keycloak requires READ COMMITTED (%d). "
                                + "Check the database configuration and the 'transaction-isolation-level' JDBC setting.",
                        vendor, isolation, Connection.TRANSACTION_READ_COMMITTED), false);
            }
        } catch (SQLException e) {
            logger.warnf(e, "Unable to validate %s transaction isolation level due to database exception", vendor);
            throw new ServerStartupError(String.format("Unable to validate %s transaction isolation level", vendor), false);
        }
    }

    private void checkMSSQLIsolationLevel() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();
        if (Database.Vendor.MSSQL != vendor) {
            return;
        }

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement();
             Statement statement2 = connection.createStatement();
             ResultSet rs = statement.executeQuery("DBCC USEROPTIONS");
             ResultSet dbnameRs = statement2.executeQuery("SELECT DB_NAME() as db")) {
            dbnameRs.next();
            String dbName = dbnameRs.getString(1);
            while (rs.next()) {
                String option = rs.getString(1);
                String value = rs.getString(2);
                if ("isolation level".equalsIgnoreCase(option) && (!"read committed snapshot".equalsIgnoreCase(value))) {
                    throw new ServerStartupError(String.format("%s 'isolation level' for database '%s' is set to '%s'. Keycloak requires 'read committed snapshot' isolation level to avoid deadlocks under high load. Please adjust the isolation level by executing 'ALTER DATABASE %s SET READ_COMMITTED_SNAPSHOT ON'.", vendor, dbName, rs.getString(2), dbName), false);
                }
            }
        } catch (SQLException e) {
            throw new ServerStartupError(String.format("Unable to validate %s 'isolation level' due to database exception: %s", vendor, e.getMessage()));
        }
    }

    public int getMigrationTransactionTimeout() {
        var value = config.get(MIGRATION_TRANSACTION_TIMEOUT_KEY, MIGRATION_TRANSACTION_TIMEOUT);
        var duration =  DurationConverter.parseDuration(value);
        // already validated by TransactionPropertyMappers
        assert duration != null;
        assert !duration.isZero();
        assert !duration.isNegative();
        return Math.toIntExact(duration.toSeconds());
    }

    private static void logErrorSettingMigrationTransactionTimeout(Exception e) {
        logger.debug("Unable to set the transaction timeout for migration task. Using the default timeout.", e);
    }

    private void checkUtf8Encoding() {
        String db = Configuration.getConfigValue(DatabaseOptions.DB).getValue();
        Database.Vendor vendor = Database.getVendor(db).orElseThrow();
        switch (vendor) {
            case TIDB, MARIADB, MYSQL -> checkMySQLUtf8(vendor);
            case POSTGRES -> checkPostgresEncoding();
            case MSSQL -> checkMSSQLEncoding();
            case ORACLE -> checkOracleEncoding();
            //H2 do we care?
        }
    }

    private void checkOracleEncoding() {
        checkEncoding(Database.Vendor.ORACLE, "AL32UTF8"::equals, "'AL32UTF8' encoding", "SELECT value FROM nls_database_parameters WHERE parameter = 'NLS_CHARACTERSET'");
    }

    private void checkMSSQLEncoding() {
        checkEncoding(Database.Vendor.MSSQL, s -> s.endsWith("_UTF8"), "any UTF-8 collation (ending with `_UTF8`)", "SELECT DATABASEPROPERTYEX(DB_NAME(), 'Collation') AS DatabaseCollation");
    }

    private void checkPostgresEncoding() {
        checkEncoding(Database.Vendor.POSTGRES, "UTF8"::equals, "'UFT8' encoding", "SELECT pg_encoding_to_char(encoding) FROM pg_database WHERE datname = current_database()");
    }

    private void checkMySQLUtf8(Database.Vendor vendor) {
        checkEncoding(vendor, "utf8mb4"::equals, "'utf8mb4' encoding", "SELECT default_character_set_name FROM information_schema.SCHEMATA WHERE schema_name = DATABASE()");
    }

    /**
     * Check if the database is running against a database with a valid UTF-8 character encoding.
     * <p>
     * Non-UTF-8-character encodings have been deprecated in 26.6.
     */
    private void checkEncoding(Database.Vendor vendor, Predicate<String> isValid, String recommendation, String query) {
        try (var connection = getConnection();
             var statement = connection.createStatement();
             var rs = statement.executeQuery(query)) {
            rs.next();
            var encoding = rs.getString(1);
            if (isValid.test(encoding)) {
                return;
            }
            logInvalidEncoding(vendor, encoding, recommendation);
        } catch (SQLException e) {
            logger.warnf(e, "Unable to validate %s encoding due to database exception", vendor);
        }
    }

    private static void logInvalidEncoding(Database.Vendor vendor, String encoding, String recommendedEncoding) {
        logger.warnf("Invalid %s charset encoding '%s'. It is recommended to use %s", vendor, encoding, recommendedEncoding);
    }

    private void checkMissingIndexes(KeycloakSessionFactory factory) {
        boolean autoCreate = getMigrationStrategy() == MigrationStrategy.UPDATE && config.getBoolean("autoCreateMissingIndexes", true);
        var thread = new Thread(new DatabaseIndexChecker(this::getConnection, factory, getSchema(), autoCreate, getMigrationTransactionTimeout()), "db-index-checker");
        thread.setDaemon(true);
        thread.start();
    }
}
