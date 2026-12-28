package org.keycloak.operator.controllers;

import java.net.HttpURLConnection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

import org.keycloak.operator.Utils;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;

import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.utils.KubernetesResourceUtil;

/**
 * Holds the operator's HTTP_PROXY / HTTPS_PROXY values, which may contain credentials,
 * so that the StatefulSet can reference them instead of embedding them as literal values.
 * <p>
 * This is deliberately not a workflow dependent: an unmet reconcile precondition would delete the resource,
 * and the Secret must exist before the update decision, as the update Job pod template references it.
 */
public final class KeycloakProxySecret {

    public static final List<String> SECRET_ENV = List.of("HTTP_PROXY", "HTTPS_PROXY");

    // test-only: public so tests in another package can override the process environment
    public static UnaryOperator<String> envLookup = System::getenv;

    private KeycloakProxySecret() {
    }

    /**
     * Creates or updates the Secret when a proxy is configured, deletes it otherwise.
     * A Secret with the same name that is not owned by the Keycloak CR is never modified or deleted.
     */
    public static void reconcile(Keycloak primary, KubernetesClient client) {
        var secrets = client.secrets().inNamespace(primary.getMetadata().getNamespace());
        var existing = secrets.withName(getName(primary)).get();
        boolean owned = existing != null && existing.getMetadata().getOwnerReferences().stream()
                .anyMatch(o -> Objects.equals(o.getUid(), primary.getMetadata().getUid()));
        if (getProxyValues().isEmpty()) {
            if (owned) {
                try {
                    // bound to the checked version, so a Secret replaced since the GET is not deleted
                    client.resource(existing).lockResourceVersion().delete();
                } catch (KubernetesClientException e) {
                    if (e.getCode() != HttpURLConnection.HTTP_NOT_FOUND && e.getCode() != HttpURLConnection.HTTP_CONFLICT) {
                        throw e;
                    }
                }
            }
        } else if (existing != null && !owned) {
            throw new IllegalStateException("Secret " + getName(primary) + " already exists and is not owned by this Keycloak CR, cannot store the proxy settings in it");
        } else if (existing == null) {
            // fails with a 409 if a Secret appeared since the GET; the next reconcile re-checks ownership
            client.resource(desired(primary)).create();
        } else {
            // skip the PUT when nothing would change; otherwise a full replacement (PUT) drops keys no longer set,
            // which an apply would not for the create()-owned fields, and the resourceVersion makes it fail
            // with a 409 if the Secret changed since the ownership check
            var desired = desired(primary);
            var existingLabels = existing.getMetadata().getLabels();
            boolean unchanged = Objects.equals(Objects.requireNonNullElse(existing.getData(), Map.of()), Objects.requireNonNullElse(desired.getData(), Map.of()))
                    && existingLabels != null && existingLabels.entrySet().containsAll(desired.getMetadata().getLabels().entrySet());
            if (unchanged) {
                return;
            }
            desired.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
            client.resource(desired).update();
        }
    }

    public static Secret desired(Keycloak primary) {
        var builder = new SecretBuilder()
                .withNewMetadata()
                .withName(getName(primary))
                .addToLabels(Utils.allInstanceLabels(primary))
                .withNamespace(primary.getMetadata().getNamespace())
                .withOwnerReferences(new OwnerReferenceBuilder()
                        .withApiVersion(primary.getApiVersion())
                        .withKind(primary.getKind())
                        .withName(primary.getMetadata().getName())
                        .withUid(primary.getMetadata().getUid())
                        .withController(true)
                        .withBlockOwnerDeletion(true)
                        .build())
                .endMetadata();
        getProxyValues().forEach((k, v) -> builder.addToData(k, Utils.asBase64(v)));
        return builder.build();
    }

    public static Map<String, String> getProxyValues() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String env : SECRET_ENV) {
            String value = envLookup.apply(env);
            if (value != null) {
                values.put(env, value);
            }
        }
        return values;
    }

    public static String getName(Keycloak keycloak) {
        return KubernetesResourceUtil.sanitizeName(keycloak.getMetadata().getName() + "-proxy");
    }
}
