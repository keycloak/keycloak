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

import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogXmlParser;

/**
 * Loads the {@link MigrationManifest} by parsing the XML changelog files.
 */
public class MigrationManifestLoader {

    public static final String MASTER_CHANGELOG = "META-INF/jpa-changelog-master.xml";

    private static volatile MigrationManifest cached;

    /**
     * Returns the manifest, loading it from the classpath on the first call and caching it thereafter.
     *
     * @throws IllegalStateException when the manifest resource is not found or cannot be parsed
     */
    public static MigrationManifest load() {
        if (cached == null) {
            synchronized (MigrationManifestLoader.class) {
                if (cached == null) {
                    cached = loadFromClasspath();
                }
            }
        }
        return cached;
    }

    /** Loads a fresh copy (used in tests to avoid cross-test caching). */
    public static MigrationManifest loadFresh() {
        return loadFromClasspath();
    }

    private static MigrationManifest loadFromClasspath() {
        return ChangelogXmlParser.parse(MASTER_CHANGELOG, MigrationManifestLoader.class.getClassLoader());
    }

    private MigrationManifestLoader() {
    }
}
