package org.keycloak.testframework.database;

import java.time.Duration;
import java.util.Map;

import org.keycloak.testframework.logging.JBossContainerLogConsumer;
import org.keycloak.testframework.util.ContainerImages;

import org.jboss.logging.Logger;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

class GaleraTestDatabase implements TestDatabase {

    private static final Logger LOGGER = Logger.getLogger(GaleraTestDatabase.class);

    public static final String NAME = "galera";
    private static final int MARIADB_PORT = 3306;
    private static final String DATABASE = "keycloak";
    private static final String USERNAME = "keycloak";
    private static final String PASSWORD = "keycloak";

    private Network network;
    private GenericContainer<?> node1;
    private GenericContainer<?> node2;
    private String database;

    @Override
    public void start(DatabaseConfiguration config) {
        database = config.getDatabase() == null ? DATABASE : config.getDatabase();
        DockerImageName imageName = DockerImageName.parse(ContainerImages.getContainerImageName("mariadb"));

        network = Network.newNetwork();

        node1 = createNode(imageName, "galera-1", true);
        node1.start();
        LOGGER.info("Galera node 1 started");

        node2 = createNode(imageName, "galera-2", false);
        node2.start();
        LOGGER.info("Galera node 2 started, cluster ready");
    }

    private GenericContainer<?> createNode(DockerImageName imageName, String alias, boolean bootstrap) {
        GenericContainer<?> container = new GenericContainer<>(imageName)
                .withNetwork(network)
                .withNetworkAliases(alias)
                .withExposedPorts(MARIADB_PORT)
                .withEnv("MARIADB_ROOT_PASSWORD", PASSWORD)
                .withEnv("MARIADB_DATABASE", database)
                .withEnv("MARIADB_USER", USERNAME)
                .withEnv("MARIADB_PASSWORD", PASSWORD)
                .withStartupTimeout(Duration.ofMinutes(5))
                .waitingFor(Wait.forLogMessage(".*ready for connections.*\\n", 2))
                .withLogConsumer(new JBossContainerLogConsumer(Logger.getLogger("managed.db." + alias)));

        if (bootstrap) {
            container.withCommand(galeraArgs(alias, "--wsrep-new-cluster"));
        } else {
            container.withCommand(galeraArgs(alias));
        }

        return container;
    }

    private String[] galeraArgs(String alias, String... extraArgs) {
        String[] base = {
                "--wsrep-on=ON",
                "--wsrep-provider=/usr/lib/galera/libgalera_smm.so",
                "--wsrep-cluster-name=keycloak-galera-tc",
                "--wsrep-cluster-address=gcomm://galera-1,galera-2",
                "--binlog-format=ROW",
                "--default-storage-engine=InnoDB",
                "--innodb-autoinc-lock-mode=2",
                "--wsrep-sync-wait=1",
                "--wsrep-node-name=" + alias,
                "--wsrep-node-address=" + alias
        };
        String[] result = new String[base.length + extraArgs.length];
        System.arraycopy(base, 0, result, 0, base.length);
        System.arraycopy(extraArgs, 0, result, base.length, extraArgs.length);
        return result;
    }

    @Override
    public void stop() {
        if (node2 != null) {
            node2.stop();
        }
        if (node1 != null) {
            node1.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    @Override
    public Map<String, String> serverConfig() {
        String jdbcUrl = String.format("jdbc:mariadb:sequential://%s:%d,%s:%d/%s",
                node1.getHost(), node1.getMappedPort(MARIADB_PORT),
                node2.getHost(), node2.getMappedPort(MARIADB_PORT),
                database);
        return Map.of(
                "db", "mariadb",
                "db-url", jdbcUrl,
                "db-username", USERNAME,
                "db-password", PASSWORD
        );
    }
}
