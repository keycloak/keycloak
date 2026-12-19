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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogXmlParser;

/**
 * Loads the {@link MigrationManifest} by parsing the XML changelog files.
 */
public class MigrationManifestLoader {

    public static final String MASTER_CHANGELOG = "META-INF/jpa-changelog-master.xml";

    private static final Map<String, MigrationManifest> CACHE = new ConcurrentHashMap<>();

    /**
     * Returns the manifest, loading it from the classpath on the first call and caching it thereafter.
     *
     * @param schema the configured schema, which the SQL of the manifest names for the tables where the dialect needs
     *               it; {@code null} for none. A manifest is cached per schema.
     * @throws IllegalStateException when the manifest resource is not found or cannot be parsed
     */
    public static MigrationManifest load(String schema) {
        return CACHE.computeIfAbsent(schema == null ? "" : schema, key -> loadFromClasspath(schema));
    }

    /** Loads a fresh copy without a schema (used in tests to avoid cross-test caching). */
    public static MigrationManifest loadFresh() {
        return loadFromClasspath(null);
    }

    private static MigrationManifest loadFromClasspath(String schema) {
        return ChangelogXmlParser.parse(MASTER_CHANGELOG, MigrationManifestLoader.class.getClassLoader(), schema);
    }

    private MigrationManifestLoader() {
    }
}
