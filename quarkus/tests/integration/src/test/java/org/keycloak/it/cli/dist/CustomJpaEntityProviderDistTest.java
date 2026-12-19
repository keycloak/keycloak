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

package org.keycloak.it.cli.dist;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.keycloak.it.junit5.extension.BeforeStartDistribution;
import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.KeycloakRunner;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.TestProvider;
import org.keycloak.it.junit5.extension.WithEnvVars;
import org.keycloak.it.utils.RawDistRootPath;
import org.keycloak.it.utils.RawKeycloakDistribution;

import com.acme.provider.legacy.jpa.entity.CustomJpaEntityProvider;
import com.acme.provider.standalone.StandaloneOrmXmlTestProvider;
import io.quarkus.test.junit.main.Launch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persistence units of an extension defined with {@code db-jpa-packages-<datasource>}, each with a package of its own in
 * {@link CustomJpaEntityProvider}.
 */
@DistributionTest
@RawDistOnly(reason = "Containers are immutable")
@Tag(DistributionTest.SMOKE)
@TestProvider(CustomJpaEntityProvider.class)
// the Hibernate ORM options cannot be set on the command line
@WithEnvVars({ "KC_DB_ORM_MAPPING_FILES_EXPLICIT_CUSTOM_STORE", "META-INF/custom.xml" })
public class CustomJpaEntityProviderDistTest {

    private static final String DEFAULT_UNIT = "<default>";
    private static final String ENTITY_PACKAGE = "com.acme.provider.legacy.jpa.entity";
    private static final String NEW_USER_STORE_PACKAGES = "--db-jpa-packages-new-user-store=" + ENTITY_PACKAGE + ".user,org.keycloak.acme.test";
    private static final String EXPLICIT_CUSTOM_STORE_PACKAGES = "--db-jpa-packages-explicit-custom-store=" + ENTITY_PACKAGE + ".custom";
    private static final String CLIENT_STORE_PACKAGES = "--db-jpa-packages-client-store=" + ENTITY_PACKAGE + ".client";
    private static final String MULTIPLE_DATASOURCES_MSG = "Multiple datasources are specified: explicit-custom-store, <default>, client-store, new-user-store";

    @Test
    @BeforeStartDistribution(SetClientStoreDbKindWithQuarkusProperty.class)
    void dbKindSpecifiedInBuildTime(KeycloakRunner runner) {
        // the packages of client-store hold no entity, because Quarkus fails the start for a unit with entities whose
        // datasource has no URL, and the Client entity falls back to the default unit
        var result = runner.run("build", "--db=dev-file", "--db-kind-new-user-store=dev-mem", "--db-kind-explicit-custom-store=dev-mem",
                NEW_USER_STORE_PACKAGES, EXPLICIT_CUSTOM_STORE_PACKAGES, "--db-jpa-packages-client-store=" + ENTITY_PACKAGE + ".none");
        result.assertMessage(MULTIPLE_DATASOURCES_MSG);
        result.assertMessage("You have set DB kind for 'client-store' datasource via a Quarkus property. This approach is deprecated and you should use the Keycloak 'db-kind-client-store' property.");
        result.assertBuild();

        result = runner.run("start", "--optimized", "--http-enabled=true", "--hostname-strict=false");
        result.assertNoError("Detected additional named datasources without a DB kind set");

        // the Quarkus property sets no URL, so Quarkus deactivates the datasource and the unit without entities
        result.assertMessage("Datasource 'client-store' is not active, so the 'client-store' persistence unit is skipped");
        result.assertNoMessage("Datasource 'new-user-store' is not active, so the 'new-user-store' persistence unit is skipped");
        result.assertNoMessage("Datasource 'explicit-custom-store' is not active, so the 'explicit-custom-store' persistence unit is skipped");
        result.assertNoMessage("Persistence-unit [<default>] sets unsupported properties");
        result.assertNoMessage("Could not find a suitable persistence unit for model classes/packages");
        result.assertStarted();
    }

    @Test
    @Launch({ "start-dev", "--db=dev-file", "--db-kind-new-user-store=dev-mem", "--db-kind-client-store=dev-file", "--db-kind-explicit-custom-store=dev-mem",
            NEW_USER_STORE_PACKAGES, EXPLICIT_CUSTOM_STORE_PACKAGES, CLIENT_STORE_PACKAGES, "--db-enabled-client-store=false" })
    void disabledDatasourceSkippedWithoutWarning(CLIResult cliResult) {
        cliResult.assertNoMessage("Datasource 'client-store' is not active");
        cliResult.assertStartedDevMode();
        // assertStartedDevMode checks only the banner of the development mode, which precedes the startup
        cliResult.assertMessage("Listening on:");
    }

    @Test
    @Launch({ "start-dev", "--db=dev-file", NEW_USER_STORE_PACKAGES, EXPLICIT_CUSTOM_STORE_PACKAGES, CLIENT_STORE_PACKAGES })
    void notSpecifiedDbKind(CLIResult cliResult) {
        // it is printed at build time and the check done at runtime
        cliResult.assertNoMessage(MULTIPLE_DATASOURCES_MSG);
        cliResult.assertError("Detected additional named datasources without a DB kind set, please specify: kc.db-kind-client-store,kc.db-kind-explicit-custom-store,kc.db-kind-new-user-store");
    }

    @Test
    // a second META-INF/orm.xml file, so that the build fails if db-orm-mapping-files-explicit-custom-store lets Quarkus
    // add these files to the persistence unit
    @TestProvider(StandaloneOrmXmlTestProvider.class)
    // the default of new-user-store, overridden for explicit-custom-store
    @WithEnvVars({ "KC_DB_ORM_MAPPING_ID_OPTIMIZER_DEFAULT_EXPLICIT_CUSTOM_STORE", "pooled-lo" })
    @Launch({ "start-dev", "--db=dev-file", "--log-level=org.hibernate.orm.jpa:debug",
            "--db-kind-new-user-store=dev-mem", "--db-kind-client-store=dev-file", "--db-kind-explicit-custom-store=dev-mem",
            NEW_USER_STORE_PACKAGES, EXPLICIT_CUSTOM_STORE_PACKAGES, CLIENT_STORE_PACKAGES,
            "--db-dialect-new-user-store=" + ENTITY_PACKAGE + ".KeycloakItH2Dialect" })
    void persistenceUnitsDefinedThroughOptions(CLIResult cliResult, RawDistRootPath distPath) {
        cliResult.assertMessage(MULTIPLE_DATASOURCES_MSG);

        // tests for https://github.com/keycloak/keycloak/issues/41641, so the dev-file database of a named datasource has
        // a directory of its own
        cliResult.assertNoMessage("Error while creating file");
        Path clientStoreDatabase = distPath.getDistRootPath().resolve("data").resolve("h2-client-store").resolve("keycloakdb-client-store.mv.db");
        assertTrue(Files.exists(clientStoreDatabase), clientStoreDatabase + " must exist");

        for (String unit : Set.of(DEFAULT_UNIT, "new-user-store", "explicit-custom-store", "client-store")) {
            cliResult.assertMessageWasShownExactlyNumberOfTimes("name: " + unit, 1);
        }
        Map<String, PersistenceUnitInfo> units = PersistenceUnitInfo.parse(cliResult.getOutput());
        assertEquals(Set.of(DEFAULT_UNIT, "new-user-store", "explicit-custom-store", "client-store"), units.keySet());

        // the entities of a unit are in the packages of its db-jpa-packages-<datasource> option
        assertManagedBy(units, ENTITY_PACKAGE + ".user.Realm", "new-user-store");
        // a package below org.keycloak, which does not overlap with the packages of the default unit
        assertManagedBy(units, "org.keycloak.acme.test.OverlapEntity", "new-user-store");
        assertManagedBy(units, ENTITY_PACKAGE + ".client.Client", "client-store");
        // mapped only by the META-INF/custom.xml file that db-orm-mapping-files-explicit-custom-store names
        assertManagedBy(units, ENTITY_PACKAGE + ".custom.UnlistedEntity", "explicit-custom-store");
        // mapped only by the META-INF/orm.xml file of the provider, which maps entities of the default unit
        assertManagedBy(units, ENTITY_PACKAGE + ".OrmMappedEntity", DEFAULT_UNIT);
        // an entity outside the packages of every unit falls back to the default unit, together with its class hierarchy,
        // the classes it references, and the interface it implements from a JAR that is not indexed
        for (String fallbackClass : Set.of("FallbackEntity", "FallbackBase", "FallbackEmbeddable", "FallbackConverter")) {
            assertManagedBy(units, ENTITY_PACKAGE + "." + fallbackClass, DEFAULT_UNIT);
        }
        assertManagedBy(units, "org.keycloak.provider.Provider", DEFAULT_UNIT);
        cliResult.assertNoMessage("Could not find a suitable persistence unit for model classes/packages");

        // the dialect of db-dialect-new-user-store, and the dialect derived from the DB kind for the other units
        assertEquals(ENTITY_PACKAGE + ".KeycloakItH2Dialect", units.get("new-user-store").properties().get("hibernate.dialect"));
        for (String unit : Set.of(DEFAULT_UNIT, "explicit-custom-store", "client-store")) {
            assertEquals("org.keycloak.connections.jpa.dialect.KeycloakH2Dialect", units.get(unit).properties().get("hibernate.dialect"), unit);
        }

        // the units of datasources use the identifier optimizer of Hibernate ORM by default, the default unit the one of Quarkus
        assertEquals("pooled", units.get("new-user-store").properties().get("hibernate.id.optimizer.pooled.preferred"));
        assertEquals("pooled", units.get("client-store").properties().get("hibernate.id.optimizer.pooled.preferred"));
        assertEquals("pooled-lo", units.get("explicit-custom-store").properties().get("hibernate.id.optimizer.pooled.preferred"));
        assertEquals("pooled-lo", units.get(DEFAULT_UNIT).properties().get("hibernate.id.optimizer.pooled.preferred"));

        cliResult.assertStartedDevMode();
        cliResult.assertMessage("Listening on:");
    }

    private static void assertManagedBy(Map<String, PersistenceUnitInfo> units, String className, String unit) {
        Set<String> managingUnits = new TreeSet<>();
        units.forEach((name, info) -> {
            if (info.managedClasses().contains(className)) {
                managingUnits.add(name);
            }
        });
        assertEquals(Set.of(unit), managingUnits, "the persistence units of " + className);
    }

    /**
     * Sets the DB kind of client-store the deprecated way, with a Quarkus property, which leaves the datasource without a URL.
     * Only this test sets it. Next to the property, which names the datasource without quotes, Quarkus ignores the URL that
     * {@code db-kind-client-store} derives.
     */
    public static class SetClientStoreDbKindWithQuarkusProperty implements Consumer<RawKeycloakDistribution> {

        @Override
        public void accept(RawKeycloakDistribution distribution) {
            distribution.setQuarkusProperty("quarkus.datasource.client-store.db-kind", "h2");
        }
    }
}
