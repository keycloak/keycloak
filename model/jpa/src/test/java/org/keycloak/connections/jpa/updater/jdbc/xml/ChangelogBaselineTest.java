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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.connections.jpa.updater.jdbc.MigrationManifestLoader;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetDescriptor;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Assert;
import org.junit.Test;

/**
 * Guards the change-sets of the master changelog against modification after they have been released.
 * <p>
 * The updater treats a change-set as applied when its id, author and file are in the history table and never
 * verifies checksums, so an edit to a released change-set is silently ignored on existing databases while fresh
 * databases get the new behavior. Instead of editing, add a new change-set.
 * <p>
 * The change-sets of the changelog file that the master changelog includes last are those of the version under
 * development and are not checked. Every other change-set is released, and the baseline must contain a hash of its
 * parsed content (including the generated SQL, but not the preconditions, as in a Liquibase checksum). When a new
 * changelog file is added, the previous one becomes released and the test fails until the baseline is regenerated
 * with {@code -D}{@value #REGENERATE_PROPERTY}{@code =true}. Review the resulting diff: it must only add lines, unless
 * a change is intended, for example a fix to the SQL generator that is safe for databases that already ran the
 * change-set.
 */
public class ChangelogBaselineTest {

    private static final String REGENERATE_PROPERTY = "kc.regenerateChangelogBaseline";
    private static final String BASELINE_RESOURCE = "changelog-baseline.txt";
    private static final Path BASELINE_SOURCE = Paths.get("src/test/resources", BASELINE_RESOURCE);

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    @Test
    public void testReleasedChangeSetsAreUnmodified() throws Exception {
        Map<String, String> current = currentHashes();

        if (Boolean.getBoolean(REGENERATE_PROPERTY)) {
            List<String> lines = new ArrayList<>();
            current.forEach((key, hash) -> lines.add(hash + " " + key));
            Files.write(BASELINE_SOURCE, lines);
            return;
        }

        Map<String, String> baseline = readBaseline();
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, String> released : baseline.entrySet()) {
            String hash = current.get(released.getKey());
            if (hash == null) {
                violations.add("Released change-set was removed: " + released.getKey());
            } else if (!hash.equals(released.getValue())) {
                violations.add("Released change-set was modified: " + released.getKey());
            }
        }
        for (String key : current.keySet()) {
            if (!baseline.containsKey(key)) {
                violations.add("Released change-set is not in the baseline: " + key);
            }
        }
        Assert.assertTrue("Released change-sets must not be changed; add a new change-set instead. If a new changelog file"
                + " was added, or the change is safe for databases that already ran the change-set, regenerate "
                + BASELINE_SOURCE + " with -D" + REGENERATE_PROPERTY + "=true and review the diff:\n"
                + String.join("\n", violations), violations.isEmpty());
    }

    /** Hashes the change-sets of all changelog files except the one that is included last, which is unreleased. */
    private static Map<String, String> currentHashes() throws Exception {
        List<ChangeSetDescriptor> changeSets = MigrationManifestLoader.loadFresh().getChangeSets();
        String unreleasedChangelog = changeSets.get(changeSets.size() - 1).getChangeLogFile();
        Map<String, String> hashes = new LinkedHashMap<>();
        for (ChangeSetDescriptor cs : changeSets) {
            if (cs.getChangeLogFile().equals(unreleasedChangelog)) {
                continue;
            }
            ObjectNode node = MAPPER.valueToTree(cs);
            // The position changes when change-sets are appended and the checksum is a placeholder.
            // Preconditions are not part of a Liquibase checksum either, and they have been corrected after a
            // release to fix script generation, which does not change what an already applied change-set did.
            node.remove("order");
            node.remove("checkSum");
            node.remove("preConditions");
            String json = MAPPER.writeValueAsString(node);
            String hash = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8)));
            hashes.put(cs.getChangeLogFile() + "::" + cs.getAuthor() + "::" + cs.getId(), hash);
        }
        return hashes;
    }

    private static Map<String, String> readBaseline() throws IOException {
        Map<String, String> baseline = new LinkedHashMap<>();
        try (InputStream is = ChangelogBaselineTest.class.getClassLoader().getResourceAsStream(BASELINE_RESOURCE)) {
            Assert.assertNotNull("Missing " + BASELINE_RESOURCE + "; generate it with -D" + REGENERATE_PROPERTY + "=true", is);
            // The file is checked out with CRLF line endings on Windows
            for (String line : new String(is.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (!line.isBlank()) {
                    int space = line.indexOf(' ');
                    baseline.put(line.substring(space + 1), line.substring(0, space));
                }
            }
        }
        return baseline;
    }
}
