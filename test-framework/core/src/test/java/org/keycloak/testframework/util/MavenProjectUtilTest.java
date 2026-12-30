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

package org.keycloak.testframework.util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.not;

public class MavenProjectUtilTest {

    @Test
    public void buildJarUsesForwardSlashSeparatorsForResourcesAndClasses(@TempDir Path tempDir) throws Exception {
        Path classesDir = Files.createDirectory(tempDir.resolve("classes"));

        Path spiFile = classesDir.resolve("META-INF/services/org.keycloak.storage.UserStorageProviderFactory");
        Files.createDirectories(spiFile.getParent());
        Files.writeString(spiFile, "org.example.MyUserStorageProviderFactory\n");

        Path nestedResource = classesDir.resolve("theme/custom/login/theme.properties");
        Files.createDirectories(nestedResource.getParent());
        Files.writeString(nestedResource, "parent=keycloak\n");

        Path classFile = classesDir.resolve("org/keycloak/testframework/util/MavenProjectUtil.class");
        Files.createDirectories(classFile.getParent());
        Files.write(classFile, new byte[0]);

        Path targetJar = tempDir.resolve("provider.jar");
        MavenProjectUtil.buildJar("provider.jar", classesDir, targetJar);

        try (JarFile jarFile = new JarFile(targetJar.toFile())) {
            List<String> fileEntries = jarFile.stream()
                    .filter(entry -> !entry.isDirectory())
                    .map(JarEntry::getName)
                    .toList();

            assertThat(fileEntries, everyItem(not(containsString("\\"))));
            assertThat(fileEntries, containsInAnyOrder(
                    "META-INF/services/org.keycloak.storage.UserStorageProviderFactory",
                    "theme/custom/login/theme.properties",
                    "org/keycloak/testframework/util/MavenProjectUtil.class"));
        }
    }
}
