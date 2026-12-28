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

import java.util.Map;

import org.keycloak.operator.Utils;
import org.keycloak.operator.controllers.SecretTracker.Result;
import org.keycloak.operator.controllers.SecretTracker.State;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakBuilder;

import io.fabric8.kubernetes.api.model.SecretBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SecretTrackerTest {

    private static final String NAMESPACE = "ns";

    @Test
    public void testResolveKeepsNonceForEqualHash() {
        State stored = new State("nonce", "1");
        Result result = SecretTracker.resolve(stored, "1", () -> "new");

        assertFalse(result.changed());
        assertEquals("nonce", result.state().nonce());
    }

    @Test
    public void testResolveRotatesNonceOnChange() {
        State stored = new State("nonce", "1");

        Result result = SecretTracker.resolve(stored, "2", () -> "new");
        assertTrue(result.changed());
        assertEquals("new", result.state().nonce());
        assertEquals("2", result.state().hash());

        assertTrue(SecretTracker.resolve(null, "1", () -> "new").changed());
        assertTrue(SecretTracker.resolve(new State(null, "1"), "1", () -> "new").changed());
    }

    @Test
    public void testNonceIsNotDerivedFromHash() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        String nonce = SecretTracker.track(fake.client, owner, "kc-tracking", "secret-hash");

        assertFalse(nonce.contains("secret-hash"));
    }

    @Test
    public void testTrackCreatesUpdatesAndKeepsNonce() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        String first = SecretTracker.track(fake.client, owner, "kc-tracking", "1");
        assertEquals(1, fake.writes);
        var stored = fake.secrets.get("kc-tracking");
        assertEquals("uid", stored.getMetadata().getOwnerReferences().get(0).getUid());
        assertEquals(Boolean.TRUE, stored.getMetadata().getOwnerReferences().get(0).getController());
        assertEquals("keycloak-operator", stored.getMetadata().getLabels().get("app.kubernetes.io/managed-by"));
        assertFalse(stored.getMetadata().getLabels().containsKey("app"));

        // unchanged - nothing is written, and the same nonce is published
        assertEquals(first, SecretTracker.track(fake.client, owner, "kc-tracking", "1"));
        assertEquals(1, fake.writes);

        String second = SecretTracker.track(fake.client, owner, "kc-tracking", "2");
        assertEquals(2, fake.writes);
        assertNotEquals(first, second);
    }

    @Test
    public void testTrackRejectsForeignSecret() {
        var fake = new FakeSecretClient(NAMESPACE);
        fake.secrets.put("kc-tracking", new SecretBuilder().withNewMetadata().withName("kc-tracking")
                .addNewOwnerReference().withUid("other").endOwnerReference().endMetadata().build());
        Keycloak owner = keycloak("kc", "uid");

        var ex = assertThrows(IllegalStateException.class,
                () -> SecretTracker.track(fake.client, owner, "kc-tracking", "1"));

        assertFalse(ex.getMessage().contains("1"));
        assertEquals(0, fake.writes);
    }

    @Test
    public void testResolveRotatesNonceOnExtraDataChange() {
        State stored = new State("nonce", "1", Map.of("a", "b"));

        assertFalse(SecretTracker.resolve(stored, "1", Map.of("a", "b"), () -> "new").changed());
        assertTrue(SecretTracker.resolve(stored, "1", Map.of("a", "c"), () -> "new").changed());
        assertTrue(SecretTracker.resolve(stored, "1", Map.of(), () -> "new").changed());
        assertTrue(SecretTracker.resolve(stored, "1", Map.of("a", "b", "c", "d"), () -> "new").changed());
    }

    @Test
    public void testTrackStoresAndUpdatesExtraData() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        String first = SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("HTTP_PROXY", "http://u:p@proxy", "NO_PROXY", "x"));
        assertEquals(1, fake.writes);
        var data = fake.secrets.get("kc-tracking").getData();
        assertEquals(Utils.asBase64("http://u:p@proxy"), data.get("HTTP_PROXY"));
        assertEquals(Utils.asBase64("x"), data.get("NO_PROXY"));
        assertEquals(Utils.asBase64(first), data.get("nonce"));
        assertFalse(first.contains("proxy"));

        // unchanged
        assertEquals(first, SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("NO_PROXY", "x", "HTTP_PROXY", "http://u:p@proxy")));
        assertEquals(1, fake.writes);

        // changed value
        String second = SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("HTTP_PROXY", "http://u:q@proxy", "NO_PROXY", "x"));
        assertEquals(2, fake.writes);
        assertNotEquals(first, second);

        // removed entry is dropped
        String third = SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("NO_PROXY", "x"));
        assertEquals(3, fake.writes);
        assertNotEquals(second, third);
        data = fake.secrets.get("kc-tracking").getData();
        assertFalse(data.containsKey("HTTP_PROXY"));
        assertTrue(data.containsKey("NO_PROXY"));

        // the secret hash changes with the extra data kept
        assertNotEquals(third, SecretTracker.track(fake.client, owner, "kc-tracking", "2", Map.of("NO_PROXY", "x")));
        assertEquals(Utils.asBase64("x"), fake.secrets.get("kc-tracking").getData().get("NO_PROXY"));
    }

    @Test
    public void testTrackRepairsDriftInExtraData() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");
        Map<String, String> extra = Map.of("HTTP_PROXY", "http://proxy");

        String first = SecretTracker.track(fake.client, owner, "kc-tracking", "1", extra);

        // edited by hand, or an entry removed
        var edited = fake.secrets.get("kc-tracking");
        var data = new java.util.HashMap<>(edited.getData());
        data.put("HTTP_PROXY", Utils.asBase64("http://other"));
        edited.setData(data);

        String second = SecretTracker.track(fake.client, owner, "kc-tracking", "1", extra);
        assertNotEquals(first, second);
        assertEquals(Utils.asBase64("http://proxy"), fake.secrets.get("kc-tracking").getData().get("HTTP_PROXY"));

        // a key added by hand is removed
        fake.secrets.get("kc-tracking").getData().put("EXTRA", Utils.asBase64("x"));
        assertNotEquals(second, SecretTracker.track(fake.client, owner, "kc-tracking", "1", extra));
        assertFalse(fake.secrets.get("kc-tracking").getData().containsKey("EXTRA"));
    }

    @Test
    public void testTrackRejectsReservedExtraKeys() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        assertThrows(IllegalArgumentException.class,
                () -> SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("nonce", "x")));
        assertThrows(IllegalArgumentException.class,
                () -> SecretTracker.track(fake.client, owner, "kc-tracking", "1", Map.of("hash", "x")));
        assertEquals(0, fake.writes);
    }

    @Test
    public void testDeleteRemovesOwnedSecret() {
        var fake = new FakeSecretClient(NAMESPACE);
        Keycloak owner = keycloak("kc", "uid");

        SecretTracker.track(fake.client, owner, "kc-tracking", "1");
        assertTrue(fake.secrets.containsKey("kc-tracking"));

        // delete when owned
        SecretTracker.delete(fake.client, owner, "kc-tracking");
        assertFalse(fake.secrets.containsKey("kc-tracking"));

        // foreign secret is not deleted
        fake.secrets.put("kc-tracking", new SecretBuilder().withNewMetadata().withName("kc-tracking")
                .addNewOwnerReference().withUid("other").endOwnerReference().endMetadata().build());
        SecretTracker.delete(fake.client, owner, "kc-tracking");
        assertTrue(fake.secrets.containsKey("kc-tracking"));
    }

    @Test
    public void testNames() {
        assertEquals("kc-tracking", SecretTracker.keycloakTrackingSecretName(keycloak("kc", "uid")));
        assertEquals("kc-oidc-hash", SecretTracker.oidcClientTrackingSecretName(keycloak("kc", "uid")));
        // a Keycloak and a client of the same name must not share a tracking secret
        assertNotEquals(SecretTracker.keycloakTrackingSecretName(keycloak("kc", "uid")),
                SecretTracker.oidcClientTrackingSecretName(keycloak("kc", "uid")));
    }

    private Keycloak keycloak(String name, String uid) {
        return new KeycloakBuilder().withNewMetadata().withNamespace(NAMESPACE).withName(name).withUid(uid)
                .endMetadata().build();
    }

}
