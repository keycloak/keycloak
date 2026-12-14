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

package org.keycloak.operator.controllers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;

import jakarta.enterprise.context.ApplicationScoped;

import org.keycloak.operator.Utils;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.apps.StatefulSet;
import io.javaoperatorsdk.operator.api.reconciler.Context;

@ApplicationScoped
public class WatchedResources {

    public static class Watched {
        public static Watched of(String... values) {
            Watched result = new Watched();
            Stream.of(values).forEach(v -> result.add(v, null));
            return result;
        }

        Map<String, Boolean> map = new LinkedHashMap<String, Boolean>();

        // values that are stored along with the hash of the watched secrets, so that they can be referenced from the
        // pods with a secretKeyRef instead of being added to the deployment. Not part of equals, as they are not watched.
        Map<String, String> secretData = new TreeMap<>();

        public void add(String name, Boolean optional) {
            map.merge(name, optional != null && optional, (b1, b2) -> b1 && b2);
        }

        public void addSecretData(String key, String value) {
            secretData.put(key, value);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (obj == null) {
                return false;
            }
            if (getClass() != obj.getClass()) {
                return false;
            }
            Watched other = (Watched) obj;
            return Objects.equals(map, other.map);
        }

    }

    public static final String KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX = "operator.keycloak.org/watched-";
    public static final String KEYCLOAK_WATCHING_ANNOTATION_PREFIX = "operator.keycloak.org/watching-";
    public static final String KEYCLOAK_MISSING_ANNOTATION_PREFIX = "operator.keycloak.org/missing-";

    /**
     * @param deployment mutable resource being reconciled, it will be updated with
     *                   annotations
     */
    public <T extends HasMetadata> void annotateDeployment(Watched watched, Class<T> type, StatefulSet deployment, Context<Keycloak> context) {
        // an existing tracking secret must also be updated when there is nothing left to track,
        // so that values that are no longer in use are not retained
        if (watched.map.isEmpty() && !(Secret.class.equals(type) && (!watched.secretData.isEmpty() || SecretTracker.exists(
                context.getClient(), context.getPrimaryResource(), SecretTracker.keycloakTrackingSecretName(context.getPrimaryResource()))))) {
            return;
        }

        List<T> current = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        watched.map.entrySet().stream().forEach(e -> {
            var resource = context.getClient().resources(type)
            .inNamespace(deployment.getMetadata().getNamespace()).withName(e.getKey()).get();
            if (resource == null) {
                if (!e.getValue()) {
                    missing.add(e.getKey());
                }
            } else {
                current.add(resource);
            }
        });

        String plural = HasMetadata.getPlural(type);
        if (!missing.isEmpty()) {
            deployment.getMetadata().getAnnotations().put(WatchedResources.KEYCLOAK_MISSING_ANNOTATION_PREFIX + plural, String.join(", ", missing));
        }
        if (!watched.map.isEmpty() || (Secret.class.equals(type) && !watched.secretData.isEmpty())) {
            // the tracking secret is not watched, so polling also repairs it if it was modified or removed
            deployment.getMetadata().getAnnotations().put(WatchedResources.KEYCLOAK_WATCHING_ANNOTATION_PREFIX + plural, Boolean.TRUE.toString());
        }
        String value = Utils.hash(current);
        if (Secret.class.equals(type)) {
            // the hash of the secret data must not be published, so it is stored in a secret owned by the Keycloak CR
            // and only an unrelated nonce, which changes along with the hash, is added to the pod template
            Keycloak keycloak = context.getPrimaryResource();
            value = SecretTracker.track(context.getClient(), keycloak,
                    SecretTracker.keycloakTrackingSecretName(keycloak), value, watched.secretData);
        }
        deployment.getSpec().getTemplate().getMetadata().getAnnotations()
                .put(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + HasMetadata.getKind(type).toLowerCase() + "-hash", value);
    }

    public Optional<String> getMissing(StatefulSet deployment, Class<?> type) {
        String plural = HasMetadata.getPlural(type);
        return Optional.ofNullable(deployment.getMetadata().getAnnotations().get(WatchedResources.KEYCLOAK_MISSING_ANNOTATION_PREFIX + plural));
    }

    public boolean isWatching(StatefulSet deployment) {
        return deployment.getMetadata().getAnnotations().entrySet().stream()
                .anyMatch(e -> e.getKey().startsWith(WatchedResources.KEYCLOAK_WATCHING_ANNOTATION_PREFIX)
                        && e.getValue() != null && !e.getValue().isEmpty());
    }

}
