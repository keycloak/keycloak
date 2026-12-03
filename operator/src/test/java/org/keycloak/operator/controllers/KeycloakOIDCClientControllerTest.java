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
import org.keycloak.operator.controllers.KeycloakClientBaseController.PreparedClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientBuilder;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.KubernetesResourceList;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class KeycloakOIDCClientControllerTest {

    private static final String NAMESPACE = "ns";
    private static final String SECRET_NAME = "client-secret";
    private static final String SECRET_KEY = "secret";

    private final KeycloakOIDCClientController controller = new KeycloakOIDCClientController();

    @Test
    public void testHashIsNotDerivedFromSecretData() {
        PreparedClient first = prepare(newSecret("1", "first-secret-value"), new OIDCClientRepresentation());
        PreparedClient second = prepare(newSecret("1", "other-secret-value"), new OIDCClientRepresentation());

        // the hash is published in the status, so it must be the same for different data at the same resourceVersion
        assertEquals(first.hash(), second.hash());
    }

    @Test
    public void testHashChangesWithResourceVersion() {
        PreparedClient first = prepare(newSecret("1", "secret-value"), new OIDCClientRepresentation());
        PreparedClient second = prepare(newSecret("2", "secret-value"), new OIDCClientRepresentation());

        assertNotEquals(first.hash(), second.hash());
    }

    @Test
    public void testDecodedSecretIsInlinedAndPolled() {
        OIDCClientRepresentation target = new OIDCClientRepresentation();
        PreparedClient prepared = prepare(newSecret("1", "decoded-secret-value"), target);

        assertEquals("decoded-secret-value", target.getAuth().getSecret());
        assertEquals(true, prepared.poll());
        assertNull(target.getAuth().getAdditionalFields().get("secretRef"));
    }

    @SuppressWarnings("unchecked")
    private PreparedClient prepare(Secret secret, OIDCClientRepresentation target) {
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setAdditionalField("secretRef", Map.of("name", SECRET_NAME, "key", SECRET_KEY));

        var cr = new KeycloakOIDCClientRepresentation();
        cr.setAuth(auth);

        var targetAuth = new OIDCClientRepresentation.Auth();
        targetAuth.setMethod("client-secret");
        targetAuth.setAdditionalField("secretRef", Map.of("name", SECRET_NAME, "key", SECRET_KEY));
        target.setAuth(targetAuth);

        KubernetesClient client = Mockito.mock(KubernetesClient.class);
        Mockito.when(client.getKubernetesSerialization()).thenReturn(new KubernetesSerialization());
        MixedOperation<Secret, KubernetesResourceList<Secret>, Resource<Secret>> secrets = Mockito.mock(MixedOperation.class);
        NonNamespaceOperation<Secret, KubernetesResourceList<Secret>, Resource<Secret>> namespaced = Mockito.mock(NonNamespaceOperation.class);
        Resource<Secret> secretResource = Mockito.mock(Resource.class);
        Mockito.when(client.resources(Secret.class)).thenReturn(secrets);
        Mockito.when(secrets.inNamespace(NAMESPACE)).thenReturn(namespaced);
        Mockito.when(namespaced.withName(SECRET_NAME)).thenReturn(secretResource);
        Mockito.when(secretResource.get()).thenReturn(secret);

        Context<KeycloakOIDCClient> context = Mockito.mock(Context.class);
        Mockito.when(context.getClient()).thenReturn(client);
        Mockito.when(context.getPrimaryResource()).thenReturn(
                new KeycloakOIDCClientBuilder().withNewMetadata().withNamespace(NAMESPACE).withName("client").endMetadata().build());

        return controller.prepareRepresentation(cr, target, context);
    }

    private Secret newSecret(String resourceVersion, String value) {
        return new SecretBuilder().withNewMetadata().withNamespace(NAMESPACE).withName(SECRET_NAME)
                .withResourceVersion(resourceVersion)
                .addToLabels(Constants.KEYCLOAK_KIND_ANNOTATION, HasMetadata.getKind(KeycloakOIDCClient.class))
                .endMetadata()
                .addToData(SECRET_KEY, Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)))
                .build();
    }

}
