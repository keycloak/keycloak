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
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

import org.keycloak.operator.Constants;
import org.keycloak.operator.Utils;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;

/**
 * Detects changes to the content of watched Secrets without publishing anything derived from that content.
 * <p>
 * The content hash is stored in a Secret owned by the primary resource, which is only readable by those
 * that can already read the watched Secrets. What is returned for publication in resources that may be readable
 * without access to Secrets is a random nonce, which changes exactly when the stored hash changes.
 * <p>
 * The hash passed to {@link #track} must never be published.
 * <p>
 * Values that are not derived from the watched Secrets, but must be made available to the pods without being
 * readable from the StatefulSet, can be stored as extra data in the same Secret.
 * They are then referenced with a secretKeyRef, and a change to them rotates the nonce as well.
 */
public final class SecretTracker {

    static final String NONCE_KEY = "nonce";
    static final String HASH_KEY = "hash";

    /**
     * The stored state of a tracking Secret
     *
     * @param extra the entries other than the nonce and hash
     */
    record State(String nonce, String hash, Map<String, String> extra) {
        State(String nonce, String hash) {
            this(nonce, hash, Map.of());
        }
    }

    /**
     * @param state   the state to be published
     * @param changed true if the state differs from what was stored, and must be written
     */
    record Result(State state, boolean changed) {
    }

    private SecretTracker() {
    }

    /**
     * Pure comparison of the stored state with the current hash.
     */
    static Result resolve(State stored, String hash, Supplier<String> nonceSupplier) {
        return resolve(stored, hash, Map.of(), nonceSupplier);
    }

    /**
     * Pure comparison of the stored state with the current hash and extra data.
     */
    static Result resolve(State stored, String hash, Map<String, String> extra, Supplier<String> nonceSupplier) {
        if (stored != null && stored.nonce() != null && hash.equals(stored.hash()) && extra.equals(stored.extra())) {
            return new Result(stored, false);
        }
        return new Result(new State(nonceSupplier.get(), hash, extra), true);
    }

    public static String keycloakTrackingSecretName(HasMetadata keycloak) {
        return trackingSecretName(keycloak, "-tracking");
    }

    public static String oidcClientTrackingSecretName(HasMetadata client) {
        return trackingSecretName(client, "-oidc-hash");
    }

    private static String trackingSecretName(HasMetadata owner, String suffix) {
        return owner.getMetadata().getName() + suffix;
    }

    /**
     * Compares the current hash with the one stored in the tracking Secret owned by the owner,
     * updating it with a new nonce when they differ.
     *
     * @param hash the hash of the content of all of the watched secrets. It must be deterministic for the same
     *             content, so any collection hashed must have a stable order. It is only stored in the tracking Secret.
     * @return the nonce that is safe to publish
     */
    public static String track(KubernetesClient client, HasMetadata owner, String secretName, String hash) {
        return track(client, owner, secretName, hash, Map.of());
    }

    /**
     * Same as {@link #track(KubernetesClient, HasMetadata, String, String)}, but also stores the extra data in the
     * tracking Secret, so that it can be referenced with a secretKeyRef instead of being added to a resource that
     * is readable without access to Secrets.
     * <p>
     * The extra data is part of what determines a change. Entries that are no longer given are removed.
     *
     * @param extraData the plain, not encoded, values by key. The keys {@value #NONCE_KEY} and {@value #HASH_KEY}
     *                  are reserved.
     * @return the nonce that is safe to publish
     */
    public static String track(KubernetesClient client, HasMetadata owner, String secretName, String hash,
            Map<String, String> extraData) {
        if (extraData.containsKey(NONCE_KEY) || extraData.containsKey(HASH_KEY)) {
            throw new IllegalArgumentException("The keys %s and %s are reserved in the tracking Secret."
                    .formatted(NONCE_KEY, HASH_KEY));
        }
        String namespace = owner.getMetadata().getNamespace();
        Secret existing = client.resources(Secret.class).inNamespace(namespace).withName(secretName).get();

        State stored = null;
        if (existing != null) {
            if (!isOwned(existing, owner)) {
                // may be transient, if the owner was recreated and the old secret is awaiting garbage collection
                throw new IllegalStateException(
                        "Secret %s/%s exists, but is not owned by %s %s. It is needed to track changes to the secrets in use."
                                .formatted(namespace, secretName, owner.getKind(), owner.getMetadata().getName()));
            }
            Map<String, String> storedExtra = new TreeMap<>();
            if (existing.getData() != null) {
                existing.getData().keySet().stream().filter(k -> !NONCE_KEY.equals(k) && !HASH_KEY.equals(k))
                        .forEach(k -> storedExtra.put(k, decode(existing, k)));
            }
            stored = new State(decode(existing, NONCE_KEY), decode(existing, HASH_KEY), storedExtra);
        }

        Result result = resolve(stored, hash, new TreeMap<>(extraData), () -> UUID.randomUUID().toString());
        if (result.changed()) {
            var builder = new SecretBuilder(existing == null ? new Secret() : existing)
                    .editOrNewMetadata()
                    .withName(secretName)
                    .withNamespace(namespace)
                    .addToLabels(Constants.DEFAULT_LABELS)
                    // The app label is what the informers of the dependent resources select on. Removing it keeps
                    // this Secret out of their caches, so that writing it does not trigger an additional reconciliation.
                    // The Secret is read directly instead, and removed via its owner reference.
                    // The instance label is not added, as label values are limited to 63 characters, which
                    // would restrict the names of the owners more than the name of this Secret does.
                    .removeFromLabels(Constants.APP_LABEL);
            if (existing == null) {
                builder.withOwnerReferences(new OwnerReferenceBuilder().withApiVersion(owner.getApiVersion())
                        .withKind(owner.getKind()).withName(owner.getMetadata().getName())
                        .withUid(owner.getMetadata().getUid()).withController(true).build());
            }
            // replacing the data drops the extra entries that are no longer given
            Map<String, String> data = new TreeMap<>();
            data.put(NONCE_KEY, Utils.asBase64(result.state().nonce()));
            data.put(HASH_KEY, Utils.asBase64(result.state().hash()));
            result.state().extra().forEach((k, v) -> data.put(k, Utils.asBase64(v)));
            Secret secret = builder.endMetadata().withData(data).build();
            // the resourceVersion of the existing secret, if any, makes the update conditional
            if (existing == null) {
                client.resource(secret).create();
            } else {
                client.resource(secret).update();
            }
        }
        return result.state().nonce();
    }

    /**
     * Deletes the tracking Secret if it exists and is owned by the owner.
     */
    public static void delete(KubernetesClient client, HasMetadata owner, String secretName) {
        Secret existing = client.resources(Secret.class).inNamespace(owner.getMetadata().getNamespace())
                .withName(secretName).get();
        if (existing != null && isOwned(existing, owner)) {
            client.resource(existing).delete();
        }
    }

    /**
     * @return true if the tracking Secret exists and is owned by the owner. Used to clear the data that is stored
     *         along with the hash when there is nothing left to track.
     */
    public static boolean exists(KubernetesClient client, HasMetadata owner, String secretName) {
        Secret existing = client.resources(Secret.class).inNamespace(owner.getMetadata().getNamespace())
                .withName(secretName).get();
        return existing != null && isOwned(existing, owner);
    }

    private static boolean isOwned(Secret secret, HasMetadata owner) {
        return secret.getMetadata().getOwnerReferences().stream()
                .anyMatch(r -> Objects.equals(owner.getMetadata().getUid(), r.getUid()));
    }

    private static String decode(Secret secret, String key) {
        String value = secret.getData() == null ? null : secret.getData().get(key);
        return value == null ? null : new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

}
