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

package org.keycloak.it.junit5.extension;

import java.time.Duration;
import java.util.logging.Logger;

import org.keycloak.it.utils.RawKeycloakDistribution;

import org.jboss.logmanager.Level;
import org.jboss.logmanager.LogManager;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.tidb.TiDBContainer;
import org.testcontainers.utility.DockerImageName;

public class DatabaseContainer {

    static final String DEFAULT_PASSWORD = "Password1!";

    // PostgreSQL behind PgBouncer in transaction mode, without support for prepared statements
    static final String POSTGRES_PGBOUNCER_NO_PREPARED_STATEMENTS_ALIAS = "postgresql-pgbouncer-transaction-no-prepared-statements";
    private static final String PGBOUNCER_UPSTREAM_HOST = "postgres";
    private static final int PGBOUNCER_PORT = 5432;

    private final String alias;
    private GenericContainer<?> container;
    // only set when the tests connect through a proxy, then 'container' is the proxy
    private GenericContainer<?> databaseBehindProxy;
    private Network network;

    DatabaseContainer(String alias) {
        this.alias = alias;
    }

    void start() {
        container = createContainer();
        if (databaseBehindProxy != null) {
            databaseBehindProxy.withStartupTimeout(Duration.ofMinutes(5)).start();
        }
        container.withStartupTimeout(Duration.ofMinutes(5)).start();
    }

    boolean isRunning() {
        return container.isRunning();
    }

    void configureDistribution(RawKeycloakDistribution dist) {
        dist.setProperty("db-username", getUsername());
        dist.setProperty("db-password", getPassword());
        if (databaseBehindProxy != null) {
            // not using db-url, as it would cause db-url-properties to be ignored
            dist.setProperty("db-url-host", container.getHost());
            dist.setProperty("db-url-port", String.valueOf(container.getMappedPort(PGBOUNCER_PORT)));
            dist.setProperty("db-url-database", "keycloak");
        } else {
            dist.setProperty("db-url", getJdbcUrl());
        }
    }

    private String getJdbcUrl() {
        String url = ((JdbcDatabaseContainer<?>) container).getJdbcUrl();
        if (container instanceof MSSQLServerContainer) {
            url += ";databaseName=keycloak";
        }
        return url;
    }

    String getUsername() {
        if (container instanceof MSSQLServerContainer) {
            return ((JdbcDatabaseContainer<?>) container).getUsername();
        }
        return "keycloak";
    }

    String getPassword() {
        if (container instanceof MSSQLServerContainer) {
            return ((JdbcDatabaseContainer<?>) container).getPassword();
        }
        return DEFAULT_PASSWORD;
    }

    void stop() {
        container.stop();
        container = null;
        if (databaseBehindProxy != null) {
            databaseBehindProxy.stop();
            databaseBehindProxy = null;
            network.close();
            network = null;
        }
    }

    private JdbcDatabaseContainer<?> configureJdbcContainer(JdbcDatabaseContainer<?> jdbcDatabaseContainer) {
        if (jdbcDatabaseContainer instanceof MSSQLServerContainer) {
            return jdbcDatabaseContainer;
        }

        return jdbcDatabaseContainer
                .withDatabaseName("keycloak")
                .withUsername(getUsername())
                .withPassword(getPassword())
                .withInitScript(resolveInitScript());
    }

    private GenericContainer<?> createContainer() {
        String POSTGRES_IMAGE = System.getProperty("kc.db.postgresql.container.image");
        String MARIADB_IMAGE = System.getProperty("kc.db.mariadb.container.image");
        String MYSQL_IMAGE = System.getProperty("kc.db.mysql.container.image");
        String MSSQL_IMAGE = System.getProperty("kc.db.mssql.container.image");
        String TIDB_IMAGE = System.getProperty("kc.db.tidb.container.image");
        String PGBOUNCER_IMAGE = System.getProperty("kc.db.pgbouncer.container.image");

        switch (alias) {
            case "postgres":
                DockerImageName POSTGRES = DockerImageName.parse(POSTGRES_IMAGE).asCompatibleSubstituteFor("postgres");
                return configureJdbcContainer(new PostgreSQLContainer(POSTGRES));
            case POSTGRES_PGBOUNCER_NO_PREPARED_STATEMENTS_ALIAS:
                network = Network.newNetwork();
                DockerImageName POSTGRES_BEHIND_PROXY = DockerImageName.parse(POSTGRES_IMAGE).asCompatibleSubstituteFor("postgres");
                databaseBehindProxy = configureJdbcContainer(new PostgreSQLContainer(POSTGRES_BEHIND_PROXY))
                        .withNetwork(network)
                        .withNetworkAliases(PGBOUNCER_UPSTREAM_HOST);
                return new GenericContainer<>(DockerImageName.parse(PGBOUNCER_IMAGE))
                        .withNetwork(network)
                        .withEnv("DB_HOST", PGBOUNCER_UPSTREAM_HOST)
                        .withEnv("DB_NAME", "keycloak")
                        .withEnv("DB_USER", getUsername())
                        .withEnv("DB_PASSWORD", getPassword())
                        .withEnv("AUTH_TYPE", "scram-sha-256")
                        .withEnv("POOL_MODE", "transaction")
                        .withEnv("DEFAULT_POOL_SIZE", "5")
                        // The default of PgBouncer doesn't track prepared statements, which is the problematic setup to test for
                        .withEnv("MAX_PREPARED_STATEMENTS", "0")
                        .withExposedPorts(PGBOUNCER_PORT)
                        .waitingFor(Wait.forListeningPort());
            case "mariadb":
                DockerImageName MARIADB = DockerImageName.parse(MARIADB_IMAGE).asCompatibleSubstituteFor("mariadb");
                return configureJdbcContainer(new MariaDBContainer(MARIADB));
            case "mysql":
                DockerImageName MYSQL = DockerImageName.parse(MYSQL_IMAGE).asCompatibleSubstituteFor("mysql");
                return configureJdbcContainer(new MySQLContainer(MYSQL));
            case "mssql":
            case "mssql-no-rcsi":
                DockerImageName MSSQL = DockerImageName.parse(MSSQL_IMAGE).asCompatibleSubstituteFor("sqlserver");
                boolean enableRcsi = "mssql".equals(alias);
                return configureJdbcContainer(new MSSQLServerContainer(MSSQL) {
                    @Override
                    public void start() {
                        Logger mssqlLogger = LogManager.getLogManager().getLogger("com.microsoft.sqlserver.jdbc.internals.SQLServerConnection");
                        java.util.logging.Level level = mssqlLogger.getLevel();
                        try {
                            mssqlLogger.setLevel(Level.ERROR);
                            super.start();
                        } finally {
                            mssqlLogger.setLevel(level);
                        }
                        // DELAYED_DURABILITY is required for Keycloak's async commit feature
                        String sql = "CREATE DATABASE keycloak COLLATE Latin1_General_100_CI_AS_SC_UTF8; "
                                + "ALTER DATABASE keycloak SET DELAYED_DURABILITY = ALLOWED;";
                        if (enableRcsi) {
                            sql += " ALTER DATABASE keycloak SET READ_COMMITTED_SNAPSHOT ON;";
                        }
                        execSqlCmd(sql);
                    }

                    private void execSqlCmd(String sql) {
                        try {
                            Container.ExecResult result = execInContainer(
                                    "/opt/mssql-tools18/bin/sqlcmd", "-U", "sa", "-P", getPassword(), "-No", "-Q", sql);
                            if (result.getExitCode() != 0) {
                                throw new RuntimeException("sqlcmd failed (exit " + result.getExitCode() + "): " + result.getStderr());
                            }
                        } catch (RuntimeException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new RuntimeException("Failed to execute: " + sql, e);
                        }
                    }
                });
            case "tidb":
                DockerImageName TIDB = DockerImageName.parse(TIDB_IMAGE).asCompatibleSubstituteFor("pingcap/tidb");
                return configureJdbcContainer(new TiDBContainer(TIDB));
            default:
                throw new RuntimeException("Unsupported database: " + alias);
        }
    }

    private String resolveInitScript() {
        String script = POSTGRES_PGBOUNCER_NO_PREPARED_STATEMENTS_ALIAS.equals(alias) ? "postgres" : alias;
        return String.format("database/scripts/init-%s.sql", script);
    }
}
