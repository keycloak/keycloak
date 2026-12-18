/*
 * Copyright 2021 Red Hat, Inc. and/or its affiliates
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
import java.util.List;

import org.keycloak.operator.Constants;
import org.keycloak.operator.Utils;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation.Auth;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretKeySelector;
import io.fabric8.kubernetes.client.ResourceNotFoundException;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.quarkiverse.operatorsdk.annotations.RBACRule;

@RBACRule(apiGroups = "", resources = "secrets", verbs = {"get", "create", "update", "delete"})
@ControllerConfiguration
public class KeycloakOIDCClientController extends KeycloakClientBaseController<KeycloakOIDCClient, OIDCClientRepresentation, KeycloakOIDCClientRepresentation> {

    @Override
    Class<OIDCClientRepresentation> getTargetRepresentation() {
        return OIDCClientRepresentation.class;
    }

    @Override
    PreparedClient prepareRepresentation(
            KeycloakOIDCClientRepresentation crRepresentation, OIDCClientRepresentation targetRepresentation,
            Context<?> context) {
        boolean poll = false;
        String secretValue = null;
        // create the payload via inlining of the secret
        Auth auth = crRepresentation.getAuth();
        if (auth != null) {
            SecretKeySelector secretSelector = context.getClient().getKubernetesSerialization().convertValue(auth.getAdditionalFields().get("secretRef"), SecretKeySelector.class);
            targetRepresentation.getAuth().getAdditionalFields().remove("secretRef");
            if (secretSelector != null) {
                poll = true;

                boolean optional = Boolean.TRUE.equals(secretSelector.getOptional());

                String namespace = context.getPrimaryResource().getMetadata().getNamespace();
                Secret secret = context.getClient().resources(Secret.class)
                        .inNamespace(namespace).withName(secretSelector.getName()).get();

                String kind = HasMetadata.getKind(KeycloakOIDCClient.class);
                
                if (secret == null || !kind.equals(secret.getMetadata().getLabels().get(Constants.KEYCLOAK_KIND_ANNOTATION))) {
                    if (!optional) {
                        throw new ResourceNotFoundException(String.format("Secret %s/%s not found with %s=%s label", namespace, secretSelector.getName(), Constants.KEYCLOAK_KIND_ANNOTATION, kind));
                    }
                } else {
                    String value = secret.getData().get(secretSelector.getKey());

                    if (value == null) {
                        if (!optional) {
                            throw new ResourceNotFoundException(String.format("Secret key %s in %s/%s not found", secretSelector.getKey(), namespace, secretSelector.getName()));
                        }
                    } else {
                        secretValue = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        // the hash is published in the status, so it is computed before the secret value is inlined,
        // and only includes a nonce that tracks changes to the secret value
        String hash;
        HasMetadata primary = context.getPrimaryResource();
        if (secretValue == null) {
            SecretTracker.delete(context.getClient(), primary,
                    SecretTracker.oidcClientTrackingSecretName(primary));
            hash = Utils.hash(List.of(targetRepresentation));
        } else {
            String nonce = SecretTracker.track(context.getClient(), primary,
                    SecretTracker.oidcClientTrackingSecretName(primary), Utils.hash(secretValue));
            hash = Utils.hash(List.of(targetRepresentation, nonce));
            targetRepresentation.getAuth().setSecret(secretValue);
        }
        return new PreparedClient(poll, hash);
    }

}
