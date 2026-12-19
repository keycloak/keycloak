package org.keycloak.tests.db;

import java.util.Map;

import jakarta.enterprise.inject.spi.CDI;
import jakarta.ws.rs.core.Response;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.suites.DatabaseTest;

import io.quarkus.hibernate.orm.PersistenceUnit.PersistenceUnitLiteral;
import org.eclipse.microprofile.config.ConfigProvider;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = PersistenceUnitPropertiesMappingTest.SqlDebugAndSlowQueryServerConfig.class)
@DatabaseTest
public class PersistenceUnitPropertiesMappingTest {

    @InjectRealm
    ManagedRealm managedRealm;

    @Test
    public void serverUsableWithNamedPersistenceUnits() {
        // the default persistence unit keeps working through the admin API while named units are configured
        ClientRepresentation client = new ClientRepresentation();
        client.setClientId("pu-smoke-client");
        client.setPublicClient(true);
        try (Response response = managedRealm.admin().clients().create(client)) {
            assertEquals(201, response.getStatus());
        }
        assertEquals(1, managedRealm.admin().clients().findByClientId("pu-smoke-client").size());

        UserRepresentation user = new UserRepresentation();
        user.setUsername("pu-smoke-user");
        user.setEnabled(true);
        try (Response response = managedRealm.admin().users().create(user)) {
            assertEquals(201, response.getStatus());
        }
        assertEquals(1, managedRealm.admin().users().search("pu-smoke-user", true).size());
    }

    @TestOnServer
    public void configDerivedHibernatePropertiesReachSessionFactory(KeycloakSession session) {
        var sf = session.getProvider(JpaConnectionProvider.class)
                .getEntityManager().getEntityManagerFactory()
                .unwrap(SessionFactory.class);
        Map<String, Object> props = sf.getProperties();

        assertEquals("true", String.valueOf(props.get("hibernate.use_sql_comments")));
        assertEquals("5000", String.valueOf(props.get("hibernate.log_slow_query")));

        var config = ConfigProvider.getConfig();

        // Hibernate properties for named PU must be ignored when packages are not configured
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".unsupported-properties.\"hibernate.use_sql_comments\"", String.class).isPresent());
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".log.queries-slower-than-ms", String.class).isPresent());
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".database.default-schema", String.class).isPresent());
        // and so are the Keycloak defaults of a named PU
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".second-level-caching-enabled", String.class).isPresent());
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".mapping-files", String.class).isPresent());
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.\"my-store\".mapping.id.optimizer.default", String.class).isPresent());
        assertFalse(CDI.current().select(SessionFactory.class, new PersistenceUnitLiteral("my-store")).isResolvable());
    }

    @TestOnServer
    public void configDerivedHibernatePropertiesReachSessionFactoryWithPackages(KeycloakSession session) {
        var sf = CDI.current().select(SessionFactory.class, new PersistenceUnitLiteral("my-store-pkg")).get();
        Map<String, Object> props = sf.getProperties();

        assertEquals("true", String.valueOf(props.get("hibernate.use_sql_comments")));
        assertEquals("3000", String.valueOf(props.get("hibernate.log_slow_query")));
        assertEquals("PUBLIC", String.valueOf(props.get("hibernate.default_schema")));
        assertEquals("org.keycloak.connections.jpa.dialect.KeycloakH2Dialect", String.valueOf(props.get("hibernate.dialect")));

        // the unit is available as a named JPA connection provider
        var provider = session.getProvider(JpaConnectionProvider.class, "my-store-pkg");
        assertNotNull(provider);
        Map<String, Object> providerProps = provider.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getProperties();
        assertEquals("true", String.valueOf(providerProps.get("hibernate.use_sql_comments")));
        assertEquals("3000", String.valueOf(providerProps.get("hibernate.log_slow_query")));

        var config = ConfigProvider.getConfig();

        // Named PU with packages assertions
        assertEquals("true", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".unsupported-properties.\"hibernate.use_sql_comments\"", String.class));
        assertEquals("3000", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".log.queries-slower-than-ms", String.class));
        assertEquals("PUBLIC", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".database.default-schema", String.class));
        assertEquals("org.example.entities", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".packages", String.class));
        assertEquals("my-store-pkg", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".datasource", String.class));

        // with the Keycloak defaults, a named PU has no second-level cache and no implicit META-INF/orm.xml, and it uses the
        // identifier optimizer of Hibernate ORM instead of the one of Quarkus
        assertEquals("false", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".second-level-caching-enabled", String.class));
        assertEquals("no-file", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".mapping-files", String.class));
        assertEquals("pooled", config.getValue("quarkus.hibernate-orm.\"my-store-pkg\".mapping.id.optimizer.default", String.class));
        assertEquals("false", String.valueOf(props.get("hibernate.cache.use_second_level_cache")));
        assertEquals("pooled", String.valueOf(props.get("hibernate.id.optimizer.pooled.preferred")));

        // with a named PU, Keycloak declares the packages of its entities for the default PU, which keeps its defaults
        assertTrue(config.getValue("quarkus.hibernate-orm.packages", String.class).contains("org.keycloak.models.jpa.entities"));
        assertFalse(config.getOptionalValue("quarkus.hibernate-orm.mapping.id.optimizer.default", String.class).isPresent());
    }

    public static class SqlDebugAndSlowQueryServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config
                    .option("db-debug-jpql", "true")
                    .option("db-log-slow-queries-threshold", "5000")

                    // Named Datasource (doesn't create a PU, but maps config)
                    .option("db-kind-my-store", "dev-mem")
                    .option("db-url-full-my-store", "jdbc:h2:mem:my-store")
                    .option("db-username-my-store", "sa")
                    .option("db-password-my-store", "sa")
                    .option("db-schema-my-store", "public")
                    .option("db-debug-jpql-my-store", "true")
                    .option("db-log-slow-queries-threshold-my-store", "7000")

                    // Named Datasource with packages (creates a PU)
                    .option("db-kind-my-store-pkg", "dev-mem")
                    .option("db-url-full-my-store-pkg", "jdbc:h2:mem:my-store-pkg")
                    .option("db-debug-jpql-my-store-pkg", "true")
                    .option("db-log-slow-queries-threshold-my-store-pkg", "3000")
                    .option("db-schema-my-store-pkg", "PUBLIC")
                    .option("db-jpa-packages-my-store-pkg", "org.example.entities");
        }
    }
}
