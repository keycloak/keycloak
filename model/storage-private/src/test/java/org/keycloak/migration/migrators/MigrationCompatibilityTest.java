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
package org.keycloak.migration.migrators;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.keycloak.storage.datastore.DefaultMigrationManager;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;

/**
 * Verifies that all {@link Migration} implementations registered in {@link DefaultMigrationManager} are tracked for rolling-upgrades compatibility
 * when release branch tracking is active (i.e. when {@code rolling-upgrades-supported-changes.json} or
 * {@code rolling-upgrades-unsupported-changes.json} exists).
 */
public class MigrationCompatibilityTest {

    private static final String SNAPSHOT_PROPERTY = "kc.snapshotRollingUpgrades";

    private static final String SUPPORTED_RESOURCE = "META-INF/rolling-upgrades-supported-changes.json";
    private static final String UNSUPPORTED_RESOURCE = "META-INF/rolling-upgrades-unsupported-changes.json";
    private static final Path SUPPORTED_SOURCE = Paths.get("src/main/resources", SUPPORTED_RESOURCE);
    private static final Path UNSUPPORTED_SOURCE = Paths.get("src/main/resources", UNSUPPORTED_RESOURCE);

    private static final ObjectMapper MAPPER = JsonSerialization.plainMapper;

    @Test
    public void testRollingUpgradesMigrationsTracked() throws Exception {
        Set<MigrationEntry> current = discoverCurrentMigrations();
        Assert.assertFalse("Expected to discover registered Migrations", current.isEmpty());

        if (Boolean.getBoolean(SNAPSHOT_PROPERTY)) {
            JsonParent supported = new JsonParent(List.of(), current);
            JsonParent unsupported = new JsonParent(List.of(), List.of());
            Files.createDirectories(SUPPORTED_SOURCE.getParent());
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(SUPPORTED_SOURCE.toFile(), supported);
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(UNSUPPORTED_SOURCE.toFile(), unsupported);
            return;
        }

        boolean supportedExists = Files.exists(SUPPORTED_SOURCE) || getClass().getClassLoader().getResource(SUPPORTED_RESOURCE) != null;
        boolean unsupportedExists = Files.exists(UNSUPPORTED_SOURCE) || getClass().getClassLoader().getResource(UNSUPPORTED_RESOURCE) != null;
        if (!supportedExists && !unsupportedExists) {
            return;
        }

        JsonParent supported = readJsonResource(SUPPORTED_SOURCE, SUPPORTED_RESOURCE);
        JsonParent unsupported = readJsonResource(UNSUPPORTED_SOURCE, UNSUPPORTED_RESOURCE);

        verifyRollingUpgradesMigrations(supported, unsupported, current);
    }

    static void verifyRollingUpgradesMigrations(JsonParent supported, JsonParent unsupported, Set<MigrationEntry> current) {
        Set<MigrationEntry> sSet = supported.migrations() == null ? Set.of() : new HashSet<>(supported.migrations());
        Set<MigrationEntry> uSet = unsupported.migrations() == null ? Set.of() : new HashSet<>(unsupported.migrations());

        Set<MigrationEntry> intersection = new HashSet<>(sSet);
        intersection.retainAll(uSet);
        Assert.assertTrue("The following Migrations are defined in both supported and unsupported files: " + intersection, intersection.isEmpty());

        Set<MigrationEntry> recorded = new HashSet<>(sSet);
        recorded.addAll(uSet);

        Set<MigrationEntry> unrecorded = new HashSet<>(current);
        unrecorded.removeAll(recorded);

        Assert.assertTrue("Migrations were added without being categorized as supported or unsupported for rolling upgrades. "
                + "Add them to " + SUPPORTED_SOURCE + " if compatible or " + UNSUPPORTED_SOURCE + " if incompatible:\n"
                + unrecorded, unrecorded.isEmpty());
    }

    @Test
    public void testVerifyRollingUpgradesMigrationsLogic() {
        MigrationEntry m1 = new MigrationEntry("org.keycloak.migration.migrators.MigrateTo1_0_0");
        MigrationEntry m2 = new MigrationEntry("org.keycloak.migration.migrators.MigrateTo2_0_0");
        MigrationEntry m3 = new MigrationEntry("org.keycloak.migration.migrators.MigrateTo3_0_0");

        // Passes when all are categorized and no intersection
        verifyRollingUpgradesMigrations(
                new JsonParent(List.of(), List.of(m1, m2)),
                new JsonParent(List.of(), List.of(m3)),
                Set.of(m1, m2, m3)
        );

        // Fails when migration is in both supported and unsupported
        try {
            verifyRollingUpgradesMigrations(
                    new JsonParent(List.of(), List.of(m1, m2)),
                    new JsonParent(List.of(), List.of(m2)),
                    Set.of(m1, m2)
            );
            Assert.fail("Expected failure on intersection");
        } catch (AssertionError e) {
            Assert.assertTrue(e.getMessage().contains("both supported and unsupported"));
        }

        // Fails when migration is unrecorded
        try {
            verifyRollingUpgradesMigrations(
                    new JsonParent(List.of(), List.of(m1)),
                    new JsonParent(List.of(), List.of(m2)),
                    Set.of(m1, m2, m3)
            );
            Assert.fail("Expected failure on unrecorded migration");
        } catch (AssertionError e) {
            Assert.assertTrue(e.getMessage().contains("without being categorized"));
        }
    }

    @Test
    public void testDiscoverCurrentMigrations() {
        Set<MigrationEntry> migrations = discoverCurrentMigrations();
        Assert.assertTrue(migrations.size() >= 50);
        Assert.assertTrue(migrations.contains(new MigrationEntry("org.keycloak.migration.migrators.MigrateTo1_2_0")));
        Assert.assertTrue(migrations.contains(new MigrationEntry("org.keycloak.migration.migrators.MigrateTo27_0_0")));
    }

    @Test
    public void testJsonSerializationRoundTrip() throws Exception {
        ChangeSetEntry cs = new ChangeSetEntry("1.0.0.Final", "bburke@redhat.com", "META-INF/jpa-changelog-1.0.0.Final.xml");
        MigrationEntry m = new MigrationEntry("org.keycloak.migration.migrators.MigrateTo1_2_0");
        JsonParent parent = new JsonParent(List.of(cs), List.of(m));

        String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(parent);
        JsonParent deserialized = MAPPER.readValue(json, JsonParent.class);

        Assert.assertEquals(1, deserialized.changeSets().size());
        Assert.assertEquals(cs, deserialized.changeSets().iterator().next());
        Assert.assertEquals(1, deserialized.migrations().size());
        Assert.assertEquals(m, deserialized.migrations().iterator().next());
    }

    static Set<MigrationEntry> discoverCurrentMigrations() {
        Set<MigrationEntry> migrations = new TreeSet<>(Comparator.comparing(MigrationEntry::clazz));
        for (Migration migration : DefaultMigrationManager.getMigrations()) {
            migrations.add(new MigrationEntry(migration.getClass().getName()));
        }
        return migrations;
    }

    private static JsonParent readJsonResource(Path source, String resource) throws IOException {
        if (Files.exists(source)) {
            return MAPPER.readValue(source.toFile(), JsonParent.class);
        }
        try (InputStream is = MigrationCompatibilityTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (is != null) {
                return MAPPER.readValue(is, JsonParent.class);
            }
        }
        return new JsonParent(List.of(), List.of());
    }

    public record JsonParent(
            @JsonProperty("changeSets") Collection<ChangeSetEntry> changeSets,
            @JsonProperty("migrations") Collection<MigrationEntry> migrations
    ) {
        public JsonParent {
            changeSets = changeSets == null ? List.of() : changeSets;
            migrations = migrations == null ? List.of() : migrations;
        }
    }

    public record ChangeSetEntry(
            String id,
            String author,
            String filename
    ) {}

    public record MigrationEntry(
            @JsonProperty("class") String clazz
    ) {}
}
