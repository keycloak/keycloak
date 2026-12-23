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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import org.keycloak.operator.Constants;
import org.keycloak.operator.Utils;
import org.keycloak.operator.controllers.KeycloakClientBaseController.PreparedClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientBuilder;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class KeycloakOIDCClientControllerTest {

    private static final String NAMESPACE = "ns";
    private static final String SECRET_NAME = "client-secret";
    private static final String SECRET_KEY = "secret";

    private final KeycloakOIDCClientController controller = new KeycloakOIDCClientController();
    private final FakeSecretClient fake = new FakeSecretClient(NAMESPACE);

    @Test
    public void testHashIsNotDerivedFromSecretData() {
        PreparedClient first = prepare("first-secret-value", new OIDCClientRepresentation());
        // the stored hashes differ, so the nonce is rotated
        PreparedClient second = prepare("other-secret-value", new OIDCClientRepresentation());
        assertNotEquals(first.hash(), second.hash());

        // unchanged data gives the same hash, which is independent of the value itself
        PreparedClient third = prepare("other-secret-value", new OIDCClientRepresentation());
        assertEquals(second.hash(), third.hash());

        // and only the nonce is stored with the representation - no value is derivable from the hash
        assertFalse(second.hash().contains("other-secret-value"));
    }

    @Test
    public void testStatusHashIsIndependentOfSecretValueAtSameNonce() {
        PreparedClient first = prepare("first-secret-value", new OIDCClientRepresentation());
        // simulate a different secret value producing the same stored state: the private digest of the
        // tracking secret matches the new value, and the nonce is preserved. The published hash must not change.
        var tracking = fake.secrets.get("client-oidc-hash");
        var updated = new SecretBuilder(tracking)
                .addToData(SecretTracker.HASH_KEY, Utils.asBase64(Utils.hash("other-secret-value")))
                .build();
        var fake2 = new FakeSecretClient(NAMESPACE);
        fake2.secrets.put(updated.getMetadata().getName(), updated);
        PreparedClient second = prepare(fake2, "other-secret-value", new OIDCClientRepresentation());
        // the secret values differ, so the hashes can only match because they are derived from the same tracking nonce
        // (and the same representation) - if either hash included the secret value they would not be equal
        assertEquals(first.hash(), second.hash());
        assertEquals(0, fake2.writes);
    }

    @Test
    public void testDecodedSecretIsInlinedAndPolled() {
        OIDCClientRepresentation target = new OIDCClientRepresentation();
        PreparedClient prepared = prepare("decoded-secret-value", target);

        assertEquals("decoded-secret-value", target.getAuth().getSecret());
        assertTrue(prepared.poll());
        assertNull(target.getAuth().getAdditionalFields().get("secretRef"));
        assertTrue(fake.secrets.containsKey("client-oidc-hash"));
    }

    @Test
    public void testTrackingSecretIsDeletedWhenNoSecretRef() {
        // prepare with a secret creates the tracking secret
        prepare("first-value", new OIDCClientRepresentation());
        assertTrue(fake.secrets.containsKey("client-oidc-hash"));

        // prepare without a secretRef deletes the tracking secret
        var cr = new KeycloakOIDCClientRepresentation();
        var target = new OIDCClientRepresentation();
        Context<KeycloakOIDCClient> context = Mockito.mock(Context.class);
        Mockito.when(context.getClient()).thenReturn(fake.client);
        Mockito.when(context.getPrimaryResource()).thenReturn(new KeycloakOIDCClientBuilder().withNewMetadata()
                .withNamespace(NAMESPACE).withName("client").withUid("uid").endMetadata().build());

        PreparedClient prepared = controller.prepareRepresentation(cr, target, context);
        assertFalse(prepared.poll());
        assertFalse(fake.secrets.containsKey("client-oidc-hash"));
    }

    private PreparedClient prepare(String value, OIDCClientRepresentation target) {
        return prepare(fake, value, target);
    }

    @SuppressWarnings("unchecked")
    private PreparedClient prepare(FakeSecretClient fakeClient, String value, OIDCClientRepresentation target) {
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setAdditionalField("secretRef", Map.of("name", SECRET_NAME, "key", SECRET_KEY));

        var cr = new KeycloakOIDCClientRepresentation();
        cr.setAuth(auth);

        var targetAuth = new OIDCClientRepresentation.Auth();
        targetAuth.setMethod("client-secret");
        targetAuth.setAdditionalField("secretRef", Map.of("name", SECRET_NAME, "key", SECRET_KEY));
        target.setAuth(targetAuth);

        fakeClient.secrets.put(SECRET_NAME, newSecret(value));

        Context<KeycloakOIDCClient> context = Mockito.mock(Context.class);
        Mockito.when(context.getClient()).thenReturn(fakeClient.client);
        Mockito.when(context.getPrimaryResource()).thenReturn(new KeycloakOIDCClientBuilder().withNewMetadata()
                .withNamespace(NAMESPACE).withName("client").withUid("uid").endMetadata().build());

        return controller.prepareRepresentation(cr, target, context);
    }

    private Secret newSecret(String value) {
        return new SecretBuilder().withNewMetadata().withNamespace(NAMESPACE).withName(SECRET_NAME)
                .addToLabels(Constants.KEYCLOAK_KIND_ANNOTATION, HasMetadata.getKind(KeycloakOIDCClient.class))
                .endMetadata()
                .addToData(SECRET_KEY, Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)))
                .build();
    }

}
