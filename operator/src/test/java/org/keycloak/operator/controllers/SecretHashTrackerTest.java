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
package org.keycloak.operator.controllers;

import org.keycloak.operator.controllers.SecretHashTracker.Result;
import org.keycloak.operator.controllers.SecretHashTracker.State;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakBuilder;

import io.fabric8.kubernetes.api.model.SecretBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SecretHashTrackerTest {

    private static final String NAMESPACE = "ns";

    @Test
    public void testResolveKeepsNonceForEqualHash() {
        State stored = new State("nonce", "1");
        Result result = SecretHashTracker.resolve(stored, "1", () -> "new");

        assertFalse(result.changed());
        assertEquals("nonce", result.state().nonce());
    }

    @Test
    public void testResolveRotatesNonceOnChange() {
        State stored = new State("nonce", "1");

        Result result = SecretHashTracker.resolve(stored, "2", () -> "new");
        assertTrue(result.changed());
        assertEquals("new", result.state().nonce());
        assertEquals("2", result.state().hash());

        assertTrue(SecretHashTracker.resolve(null, "1", () -> "new").changed());
        assertTrue(SecretHashTracker.resolve(new State(null, "1"), "1", () -> "new").changed());
    }

    @Test
    public void testNonceIsNotDerivedFromHash() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        String nonce = SecretHashTracker.track(fake.client, owner, "kc-kc-hash", "secret-hash");

        assertFalse(nonce.contains("secret-hash"));
    }

    @Test
    public void testTrackCreatesUpdatesAndKeepsNonce() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        String first = SecretHashTracker.track(fake.client, owner, "kc-kc-hash", "1");
        assertEquals(1, fake.writes);
        var stored = fake.secrets.get("kc-kc-hash");
        assertEquals("uid", stored.getMetadata().getOwnerReferences().get(0).getUid());
        assertEquals(Boolean.TRUE, stored.getMetadata().getOwnerReferences().get(0).getController());
        assertEquals("keycloak-operator", stored.getMetadata().getLabels().get("app.kubernetes.io/managed-by"));
        assertFalse(stored.getMetadata().getLabels().containsKey("app"));

        // unchanged - nothing is written, and the same nonce is published
        assertEquals(first, SecretHashTracker.track(fake.client, owner, "kc-kc-hash", "1"));
        assertEquals(1, fake.writes);

        String second = SecretHashTracker.track(fake.client, owner, "kc-kc-hash", "2");
        assertEquals(2, fake.writes);
        assertNotEquals(first, second);
    }

    @Test
    public void testTrackRejectsForeignSecret() {
        var fake = new FakeSecretClient(NAMESPACE);
        fake.secrets.put("kc-kc-hash", new SecretBuilder().withNewMetadata().withName("kc-kc-hash")
                .addNewOwnerReference().withUid("other").endOwnerReference().endMetadata().build());
        Keycloak owner = keycloak("kc", "uid");

        var ex = assertThrows(IllegalStateException.class,
                () -> SecretHashTracker.track(fake.client, owner, "kc-kc-hash", "1"));

        assertFalse(ex.getMessage().contains("1"));
        assertEquals(0, fake.writes);
    }

    @Test
    public void testNames() {
        assertEquals("kc-kc-hash", SecretHashTracker.keycloakTrackingSecretName(keycloak("kc", "uid")));
        assertEquals("kc-oidc-hash", SecretHashTracker.oidcClientTrackingSecretName(keycloak("kc", "uid")));
    }

    private Keycloak keycloak(String name, String uid) {
        return new KeycloakBuilder().withNewMetadata().withNamespace(NAMESPACE).withName(name).withUid(uid)
                .endMetadata().build();
    }

}
