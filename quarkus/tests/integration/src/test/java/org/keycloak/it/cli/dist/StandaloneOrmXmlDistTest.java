package org.keycloak.it.cli.dist;

import java.util.Map;
import java.util.Set;

import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.TestProvider;
import org.keycloak.it.junit5.extension.WithEnvVars;

import com.acme.provider.standalone.StandaloneOrmXmlTestProvider;
import com.acme.provider.standalone.relative.RelativeStandaloneOrmXmlTestProvider;
import io.quarkus.test.junit.main.Launch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code META-INF/orm.xml} files of two provider JARs, whose entities belong to the default persistence unit.
 */
@DistributionTest
@RawDistOnly(reason = "Containers are immutable")
@Tag(DistributionTest.SMOKE)
@TestProvider(StandaloneOrmXmlTestProvider.class)
public class StandaloneOrmXmlDistTest {

    private static final String DEFAULT_UNIT = "<default>";
    private static final Set<String> ENTITIES = Set.of("com.acme.provider.standalone.StandaloneEntity",
            // named relative to the package that the META-INF/orm.xml file declares
            "com.acme.provider.standalone.relative.RelativeStandaloneEntity");

    @Test
    @TestProvider(RelativeStandaloneOrmXmlTestProvider.class)
    @Launch({"start-dev", "--db=dev-file", "--log-level=org.hibernate.orm.jpa:debug,org.keycloak.quarkus.deployment.KeycloakProcessor:debug"})
    void testStandaloneOrmXmlAddedToDefaultPU(CLIResult cliResult) {
        cliResult.assertMessageWasShownExactlyNumberOfTimes("Contributing to default persistence unit.", 2);

        Map<String, PersistenceUnitInfo> units = PersistenceUnitInfo.parse(cliResult.getOutput());
        assertEquals(Set.of(DEFAULT_UNIT), units.keySet());
        assertTrue(units.get(DEFAULT_UNIT).managedClasses().containsAll(ENTITIES), "the entities must be in the default persistence unit");

        cliResult.assertNoMessage("Could not find a suitable persistence unit for model classes/packages");
        cliResult.assertStartedDevMode();
        // assertStartedDevMode checks only the banner of the development mode, which precedes the startup
        cliResult.assertMessage("Listening on:");
    }

    @Test
    @TestProvider(RelativeStandaloneOrmXmlTestProvider.class)
    // the persistence unit needs no entities, because its packages alone make Keycloak declare the packages of the default
    // persistence unit, so that Keycloak assigns the entities of the META-INF/orm.xml files to the default unit itself
    @Launch({ "start-dev", "--db=dev-file", "--log-level=org.hibernate.orm.jpa:debug,org.keycloak.quarkus.deployment.KeycloakProcessor:debug",
            "--db-kind-standalone-store=dev-mem", "--db-jpa-packages-standalone-store=com.acme.provider.standalone.unit" })
    void testStandaloneOrmXmlAddedToDefaultPUWithPersistenceUnitOfDatasource(CLIResult cliResult) {
        cliResult.assertMessageWasShownExactlyNumberOfTimes("Contributing to default persistence unit.", 2);
        // a persistence unit of a datasource has no mapping file by default, otherwise the META-INF/orm.xml files of the
        // two provider JARs would be ambiguous for it and fail the build
        cliResult.assertNoError("multiple resources with this path exist in the classpath");

        Map<String, PersistenceUnitInfo> units = PersistenceUnitInfo.parse(cliResult.getOutput());
        assertEquals(Set.of(DEFAULT_UNIT, "standalone-store"), units.keySet());
        assertTrue(units.get(DEFAULT_UNIT).managedClasses().containsAll(ENTITIES), "the entities must be in the default persistence unit");
        for (String entity : ENTITIES) {
            assertFalse(units.get("standalone-store").managedClasses().contains(entity), entity + " must not be in the persistence unit of standalone-store");
        }

        cliResult.assertNoMessage("Could not find a suitable persistence unit for model classes/packages");
        cliResult.assertStartedDevMode();
        cliResult.assertMessage("Listening on:");
    }

    @Test
    @TestProvider(RelativeStandaloneOrmXmlTestProvider.class)
    @Launch({ "build", "--db=dev-file", "--db-kind-standalone-store=dev-mem", "--db-jpa-packages-standalone-store=com.acme.provider.standalone.relative" })
    void testStandaloneOrmXmlMustNotMapEntitiesOfPersistenceUnitOfDatasource(CLIResult cliResult) {
        cliResult.assertError("/providers/standalone-relative-orm-provider.jar!/META-INF/orm.xml maps the class "
                + "'com.acme.provider.standalone.relative.RelativeStandaloneEntity' of the persistence unit 'standalone-store'. "
                + "A META-INF/orm.xml file maps entities of the default persistence unit. "
                + "Give the mapping file of the persistence unit another name, and set it with the 'kc.db-orm-mapping-files-standalone-store' option.");
    }

    @Test
    // the Hibernate ORM options cannot be set on the command line
    @WithEnvVars({ "KC_DB_ORM_MAPPING_FILES_STANDALONE_STORE", "META-INF/orm.xml" })
    @Launch({ "build", "--db=dev-file", "--db-kind-standalone-store=dev-mem", "--db-jpa-packages-standalone-store=com.acme.provider.standalone.unit" })
    void testPersistenceUnitOfDatasourceMustNotUseStandaloneOrmXml(CLIResult cliResult) {
        cliResult.assertError("The persistence unit 'standalone-store' cannot use the mapping file META-INF/orm.xml, which maps entities of the default persistence unit. "
                + "Give the mapping file of the persistence unit another name, and set it with the 'kc.db-orm-mapping-files-standalone-store' option.");
    }
}
