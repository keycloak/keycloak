/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.operator.testsuite.unit;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.inject.Inject;

import org.keycloak.operator.Utils;
import org.keycloak.operator.controllers.WatchedResources;

import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@QuarkusTest
public class WatchedResourcesTest {

    public static final String KEYCLOAK_WATCHING_ANNOTATION = "operator.keycloak.org/watching-secrets";
    public static final String KEYCLOAK_WATCHING_CONFIGMAPS_ANNOTATION = "operator.keycloak.org/watching-configmaps";
    public static final String KEYCLOAK_MISSING_SECRETS_ANNOTATION = "operator.keycloak.org/missing-secrets";
    public static final String KEYCLOAK_MISSING_CONFIGMAPS_ANNOTATION = "operator.keycloak.org/missing-configmaps";


    @Inject
    WatchedResources watchedResources;

    @Test
    public void testHashing() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Utils.hash(List.of()));
        assertEquals("d526224334e65c71095be909b2d14c52f1589abb84a3c76fbe79dd75d7132fbb",
                Utils.hash(List.of(new ConfigMapBuilder().withNewMetadata().withName("x")
                        .withAnnotations(Map.of(UUID.randomUUID().toString(), UUID.randomUUID().toString()))
                        .endMetadata().withData(Map.of("a", "b")).build())));
    }

    @Test
    public void testSecretHashIsNotDerivedFromData() {
        // the digest is published in resources that may be readable without access to the secret,
        // so it must be the same for different data and only depend on the identity and resourceVersion
        assertEquals(Utils.hash(List.of(newSecret("s", "1", Map.of("a", "b")))),
                Utils.hash(List.of(newSecret("s", "1", Map.of("a", "c")))));
    }

    @Test
    public void testSecretHashChangesWithResourceVersion() {
        Secret secret = newSecret("s", "1", Map.of("a", "b"));
        assertNotEquals(Utils.hash(List.of(secret)), Utils.hash(List.of(newSecret("s", "2", Map.of("a", "b")))));
        assertNotEquals(Utils.hash(List.of(secret)), Utils.hash(List.of(newSecret("t", "1", Map.of("a", "b")))));
    }

    private Secret newSecret(String name, String resourceVersion, Map<String, String> data) {
        return new SecretBuilder().withNewMetadata().withName(name).withResourceVersion(resourceVersion)
                .endMetadata().withData(data).build();
    }

}
