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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.inject.Inject;

import org.keycloak.operator.Utils;
import org.keycloak.operator.controllers.FakeSecretClient;
import org.keycloak.operator.controllers.WatchedResources;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakBuilder;

import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.apps.StatefulSet;
import io.fabric8.kubernetes.api.model.apps.StatefulSetBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals("b5655bfe4d4e130f5023a76a5de0906cf84eb5895bda5d44642673f9eb4024bf", Utils.hash(List.of(newSecret(Map.of("a", "b")), newSecret(Map.of("c", "d")))));
        assertEquals("d526224334e65c71095be909b2d14c52f1589abb84a3c76fbe79dd75d7132fbb",
                Utils.hash(List.of(new ConfigMapBuilder().withNewMetadata().withName("x")
                        .withAnnotations(Map.of(UUID.randomUUID().toString(), UUID.randomUUID().toString()))
                        .endMetadata().withData(Map.of("a", "b")).build())));
    }

    @Test
    public void testSecretAnnotationIsNotDerivedFromSecretData() {
        var fake = new FakeSecretClient("ns");
        fake.secrets.put("s", new SecretBuilder().withNewMetadata().withNamespace("ns").withName("s").endMetadata()
                .withData(Map.of("a", "b")).build());
        Keycloak keycloak = new KeycloakBuilder().withNewMetadata().withNamespace("ns").withName("kc").withUid("uid")
                .endMetadata().build();

        String first = annotate(fake, keycloak);
        // the same data keeps the annotation
        assertEquals(first, annotate(fake, keycloak));
        assertFalse(first.equals(Utils.hash(List.of(fake.secrets.get("s")))));

        // changed data rotates it
        fake.secrets.put("s", new SecretBuilder().withNewMetadata().withNamespace("ns").withName("s").endMetadata()
                .withData(Map.of("a", "c")).build());
        assertNotEquals(first, annotate(fake, keycloak));
    }

    @Test
    public void testSecretDataWithoutWatchedSecrets() {
        var fake = new FakeSecretClient("ns");
        Keycloak keycloak = new KeycloakBuilder().withNewMetadata().withNamespace("ns").withName("kc").withUid("uid")
                .endMetadata().build();

        // nothing watched and nothing to store - no secret
        var deployment = newDeployment();
        watchedResources.annotateDeployment(new WatchedResources.Watched(), Secret.class, deployment, context(fake, keycloak));
        assertEquals(0, fake.writes);
        assertTrue(deployment.getSpec().getTemplate().getMetadata().getAnnotations().isEmpty());

        var watched = new WatchedResources.Watched();
        watched.addSecretData("HTTP_PROXY", "http://user:pass@proxy");
        watchedResources.annotateDeployment(watched, Secret.class, deployment, context(fake, keycloak));

        assertEquals(1, fake.writes);
        assertEquals(Utils.asBase64("http://user:pass@proxy"), fake.secrets.get("kc-tracking").getData().get("HTTP_PROXY"));
        // the nonce is published, and the tracking secret is polled as it is not watched
        var nonce = deployment.getSpec().getTemplate().getMetadata().getAnnotations()
                .get(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + "secret-hash");
        assertEquals(Utils.asBase64(nonce), fake.secrets.get("kc-tracking").getData().get("nonce"));
        assertTrue(watchedResources.isWatching(deployment));
        assertFalse(deployment.toString().contains("user:pass"));
    }

    @Test
    public void testWatchedSecretChangeKeepsSecretData() {
        var fake = new FakeSecretClient("ns");
        fake.secrets.put("s", new SecretBuilder().withNewMetadata().withNamespace("ns").withName("s").endMetadata()
                .withData(Map.of("a", "b")).build());
        Keycloak keycloak = new KeycloakBuilder().withNewMetadata().withNamespace("ns").withName("kc").withUid("uid")
                .endMetadata().build();

        String first = annotate(fake, keycloak, "HTTP_PROXY", "http://proxy");
        assertEquals(first, annotate(fake, keycloak, "HTTP_PROXY", "http://proxy"));
        assertEquals(1, fake.writes);

        fake.secrets.put("s", new SecretBuilder().withNewMetadata().withNamespace("ns").withName("s").endMetadata()
                .withData(Map.of("a", "c")).build());
        assertNotEquals(first, annotate(fake, keycloak, "HTTP_PROXY", "http://proxy"));
        assertEquals(Utils.asBase64("http://proxy"), fake.secrets.get("kc-tracking").getData().get("HTTP_PROXY"));
    }

    @Test
    public void testTrackingSecretIsDeletedWhenNothingIsLeftToTrack() {
        var fake = new FakeSecretClient("ns");
        Keycloak keycloak = new KeycloakBuilder().withNewMetadata().withNamespace("ns").withName("kc").withUid("uid")
                .endMetadata().build();

        var watched = new WatchedResources.Watched();
        watched.addSecretData("HTTP_PROXY", "http://user:pass@proxy");
        watchedResources.annotateDeployment(watched, Secret.class, newDeployment(), context(fake, keycloak));
        assertTrue(fake.secrets.get("kc-tracking").getData().containsKey("HTTP_PROXY"));

        // the variable is removed, and no secrets are watched
        var deployment = newDeployment();
        watchedResources.annotateDeployment(new WatchedResources.Watched(), Secret.class, deployment, context(fake, keycloak));

        assertEquals(2, fake.writes);
        assertFalse(fake.secrets.containsKey("kc-tracking"));
        assertFalse(watchedResources.isWatching(deployment));
        assertFalse(deployment.getMetadata().getAnnotations().containsKey(KEYCLOAK_WATCHING_ANNOTATION));
        assertTrue(deployment.getSpec().getTemplate().getMetadata().getAnnotations().isEmpty());

        // and the state is stable afterwards
        watchedResources.annotateDeployment(new WatchedResources.Watched(), Secret.class, newDeployment(), context(fake, keycloak));
        assertEquals(2, fake.writes);
    }

    private StatefulSet newDeployment() {
        return new StatefulSetBuilder().withNewMetadata().withNamespace("ns").withName("kc")
                .withAnnotations(new HashMap<>()).endMetadata().withNewSpec().withNewTemplate().withNewMetadata()
                .withAnnotations(new HashMap<>()).endMetadata().endTemplate().endSpec().build();
    }

    @SuppressWarnings("unchecked")
    private Context<Keycloak> context(FakeSecretClient fake, Keycloak keycloak) {
        Context<Keycloak> context = Mockito.mock(Context.class);
        Mockito.when(context.getClient()).thenReturn(fake.client);
        Mockito.when(context.getPrimaryResource()).thenReturn(keycloak);
        return context;
    }

    private String annotate(FakeSecretClient fake, Keycloak keycloak, String dataKey, String dataValue) {
        var watched = WatchedResources.Watched.of("s");
        watched.addSecretData(dataKey, dataValue);
        var deployment = newDeployment();
        watchedResources.annotateDeployment(watched, Secret.class, deployment, context(fake, keycloak));
        return deployment.getSpec().getTemplate().getMetadata().getAnnotations()
                .get(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + "secret-hash");
    }

    @SuppressWarnings("unchecked")
    private String annotate(FakeSecretClient fake, Keycloak keycloak) {
        Context<Keycloak> context = Mockito.mock(Context.class);
        Mockito.when(context.getClient()).thenReturn(fake.client);
        Mockito.when(context.getPrimaryResource()).thenReturn(keycloak);
        StatefulSet deployment = new StatefulSetBuilder().withNewMetadata().withNamespace("ns").withName("kc")
                .withAnnotations(new HashMap<>()).endMetadata().withNewSpec().withNewTemplate().withNewMetadata()
                .withAnnotations(new HashMap<>()).endMetadata().endTemplate().endSpec().build();
        watchedResources.annotateDeployment(WatchedResources.Watched.of("s"), Secret.class, deployment, context);
        return deployment.getSpec().getTemplate().getMetadata().getAnnotations()
                .get(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + "secret-hash");
    }

    private Secret newSecret(Map<String, String> data) {
        return new SecretBuilder().withNewMetadata().withName(UUID.randomUUID().toString())
                .withLabels(Map.of(UUID.randomUUID().toString(), UUID.randomUUID().toString())).endMetadata()
                .withData(data).build();
    }

}
