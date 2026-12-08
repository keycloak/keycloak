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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import jakarta.inject.Inject;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.WebTarget;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.api.AdminApi;
import org.keycloak.admin.api.client.ClientApi;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.admin.client.spi.ResteasyClientClassicProvider;
import org.keycloak.operator.Config;
import org.keycloak.operator.Constants;
import org.keycloak.operator.Utils;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientSpec;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientStatus;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientStatusBuilder;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientStatusCondition;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakStatusAggregator;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakStatusCondition;
import org.keycloak.operator.crds.v2beta1.deployment.spec.FeatureSpec;
import org.keycloak.operator.crds.v2beta1.deployment.spec.HttpSpec;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;

import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.apps.StatefulSet;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.internal.CertUtils;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import io.quarkus.logging.Log;
import org.apache.http.conn.ssl.DefaultHostnameVerifier;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.util.PublicSuffixMatcherLoader;

import static org.keycloak.operator.crds.v2beta1.CRDUtils.isTlsConfigured;

/**
 * Base class for Client controllers.
 *
 * @param <R> custom resource type
 * @param <T> base server type for the Client
 * @param <S> spec refined type for the Client
 */
public abstract class KeycloakClientBaseController<R extends CustomResource<? extends KeycloakClientSpec<S>, KeycloakClientStatus>, T extends BaseClientRepresentation, S extends BaseClientRepresentation>
        implements Reconciler<R>, Cleaner<R> {

    public static final String CLIENT_ADMIN_API_V2 = "client-admin-api:v2";
    private static final String HTTPS = "https";

    /**
     * @param poll if the resource should be polled for changes
     * @param hash the hash of the client, or null to use the hash of the target representation. It is published
     *             in the status, so it must not be derived from any secret data that was inlined in the representation.
     *             Use for example a nonce from {@link SecretHashTracker} instead.
     */
    record PreparedClient(boolean poll, String hash) {
    }

    static class KeycloakClientStatusAggregator {
        Long generation;
        KeycloakClientStatus existingStatus;
        Map<String, KeycloakClientStatusCondition> existingConditions;
        Map<String, KeycloakClientStatusCondition> newConditions = new LinkedHashMap<String, KeycloakClientStatusCondition>();
        String uuid;

        KeycloakClientStatusAggregator(CustomResource<?, KeycloakClientStatus> resource) {
            this.generation = resource.getMetadata().getGeneration();
            this.existingStatus = Optional.ofNullable(resource.getStatus()).orElse(new KeycloakClientStatus());
            existingConditions = KeycloakStatusAggregator.getConditionMap(existingStatus.getConditions());
        }

        void setCondition(String type, Boolean status, String message) {
            KeycloakClientStatusCondition condition = new KeycloakClientStatusCondition();
            condition.setType(type);
            condition.setStatus(status);
            condition.setMessage(message);
            condition.setObservedGeneration(generation);
            newConditions.put(type, condition); // No aggregation yet
        }

        void setUuid(String uuid) {
            this.uuid = uuid;
        }

        KeycloakClientStatus build() {
            KeycloakClientStatusBuilder statusBuilder = new KeycloakClientStatusBuilder();
            String now = Utils.iso8601Now();
            statusBuilder.withObservedGeneration(generation);
            newConditions.values().forEach(c -> KeycloakStatusAggregator.updateConditionFromExisting(c, existingConditions, now));
            existingConditions.putAll(newConditions);
            existingConditions.computeIfAbsent(KeycloakStatusCondition.HAS_ERRORS,
                    k -> new KeycloakClientStatusCondition(KeycloakStatusCondition.HAS_ERRORS, false, null, now,
                            generation));
            statusBuilder.withConditions(new ArrayList<>(existingConditions.values().stream().sorted(Comparator.comparing(KeycloakClientStatusCondition::getType)).toList()));
            statusBuilder.withUuid(uuid);
            return statusBuilder.build();
        }

        public KeycloakClientStatus getExistingStatus() {
            return existingStatus;
        }

    }

    @Inject
    Config config;

    @Override
    public UpdateControl<R> reconcile(R resource, Context<R> context) throws Exception {
        String kcName = resource.getSpec().getKeycloakCRName();

        // TODO: this should be obtained from an informer instead
        // they can't be shared directly across controllers, so we'd have to inject the
        // KeycloakController and access via a reference to a saved context
        Keycloak keycloak = context.getClient().resources(Keycloak.class)
                .inNamespace(resource.getMetadata().getNamespace()).withName(kcName).require();

        KeycloakClientStatusAggregator statusAggregator = new KeycloakClientStatusAggregator(resource);

        if (!hasFeatureEnabled(keycloak)) {
            statusAggregator.setCondition(KeycloakClientStatusCondition.HAS_ERRORS, Boolean.TRUE, "Cannot create/update because the server does not have %s enabled".formatted(CLIENT_ADMIN_API_V2));
            resource.setStatus(statusAggregator.build());
            return UpdateControl.patchStatus(resource);
        }

        S client = resource.getSpec().getClient();
        // first convert to the target representation - the spec representation is specialized
        var map = context.getClient().getKubernetesSerialization().convertValue(client, Map.class);
        map.put(BaseClientRepresentation.DISCRIMINATOR_FIELD, client.getProtocol());
        T rep = context.getClient().getKubernetesSerialization().convertValue(map, getTargetRepresentation());
        rep.setClientId(resource.getMetadata().getName());
        // then let the controller subclass apply specific handling
        PreparedClient prepared = prepareRepresentation(client, rep, context);
        boolean poll = prepared.poll();
        String hash = prepared.hash() != null ? prepared.hash() : Utils.hash(List.of(rep));

        if (!hash.equals(statusAggregator.getExistingStatus().getHash())) {
            var response = invoke(resource, context, keycloak, clientApi -> {
                return clientApi.createOrUpdateClient(rep);
            });

            if (response.getStatus() == HttpURLConnection.HTTP_OK || response.getStatus() == HttpURLConnection.HTTP_CREATED) {
                BaseClientRepresentation resultingRep = response.readEntity(BaseClientRepresentation.class);
                statusAggregator.setUuid(resultingRep.getUuid());
            } else {
                // if not ok response, throw exception to allow the retry loop
                // TODO however not all errors (something not validating) should get retried every 10 seconds
                // that should instead get captured in the status
                String message = response.hasEntity() ? response.readEntity(String.class) : "";
                throw new RuntimeException("Client update operation not sucessful with status code " + response.getStatus() + " : " + message);
            }
        }

        statusAggregator.setCondition(KeycloakClientStatusCondition.HAS_ERRORS, false, null);
        KeycloakClientStatus status = statusAggregator.build();
        status.setHash(hash);
        UpdateControl<R> updateControl;

        if (status.equals(resource.getStatus())) {
            updateControl = UpdateControl.noUpdate();
        } else {
            resource.setStatus(status);
            updateControl = UpdateControl.patchStatus(resource);
        }

        if (poll) {
            updateControl.rescheduleAfter(config.keycloak().pollIntervalSeconds(), TimeUnit.SECONDS);
        }

        return updateControl;
    }

    private boolean isServerReady(Context<R> context, R resource) {
        StatefulSet existingDeployment = context.getClient().resources(StatefulSet.class)
                .inNamespace(resource.getMetadata().getNamespace()).withName(resource.getSpec().getKeycloakCRName())
                .get();

        return existingDeployment != null && KeycloakRealmImportController.getReadyReplicas(existingDeployment) > 0;
    }

    // TODO: this doesn't mesh well with the current feature concept
    // we specifically need v2 enabled, so we can't simply check for client-admin-api
    // - the behavior is also version dependent later verions of keycloak presumably will have client-admin-api:v2
    //   enabled by default, so we'd need to check specifically for that feature being disabled, or remove this check altogether
    protected static boolean hasFeatureEnabled(Keycloak keycloak) {
        return Optional.ofNullable(keycloak.getSpec().getFeatureSpec()).map(FeatureSpec::getEnabledFeatures)
                .filter(ef -> ef.contains(CLIENT_ADMIN_API_V2) || (ef.size() == 1 && ef.contains("preview"))).isPresent();
    }

    abstract PreparedClient prepareRepresentation(S crRepresentation, T targetRepresentation, Context<?> context);

    abstract Class<T> getTargetRepresentation();

    /**
     * Uses a finalizer to ensure clients are not orphaned unless a user goes out of
     * their way to do so
     */
    @Override
    public DeleteControl cleanup(R resource, Context<R> context) throws Exception {
        String kcName = resource.getSpec().getKeycloakCRName();

        Keycloak keycloak = context.getClient().resources(Keycloak.class)
                .inNamespace(resource.getMetadata().getNamespace()).withName(kcName).get();

        if (keycloak == null) {
            return DeleteControl.defaultDelete();
        }

        if (!hasFeatureEnabled(keycloak)) {
            // TODO: this behavior is not very straight-forward. For now just log an error
            // in the server and move on
            Log.error("Cannot delete Client $s/%s because the server does not have %s enabled.".formatted(
                    resource.getMetadata().getNamespace(), resource.getMetadata().getName(), CLIENT_ADMIN_API_V2));
            return DeleteControl.defaultDelete();
        }

        invoke(resource, context, keycloak, client -> {
            try {
                client.deleteClient();
            } catch (WebApplicationException e) {
                if (e.getResponse().getStatus() != 404) {
                    throw e;
                }
            }
            return null;
        });

        return DeleteControl.defaultDelete();
    }

    @Override
    public ErrorStatusUpdateControl<R> updateErrorStatus(R resource, Context<R> context, Exception e) {
        Log.error("--- Error reconciling", e);

        KeycloakClientStatusAggregator status = new KeycloakClientStatusAggregator(resource);
        status.setCondition(KeycloakClientStatusCondition.HAS_ERRORS, true, "Error performing operations:\n" + e.getMessage());
        resource.setStatus(status.build());

        return ErrorStatusUpdateControl.patchStatus(resource).rescheduleAfter(Constants.RETRY_DURATION);
    }

    @Path("admin/api")
    public interface AdminRootV2 {

        @Path("{realmName}")
        AdminApi adminApi(@PathParam("realmName") String realmName);

    }

    //TODO: for local testing only - consider removing
    private String addressOverride;

    public void setAddressOverride(String addressOverride) {
        this.addressOverride = addressOverride;
    }

    private <V> V invoke(R resource, Context<R> context, Keycloak keycloak,
            Function<ClientApi, V> action) {
        if (!isServerReady(context, resource)) {
            throw new RuntimeException("A replica of the server is not yet ready. The operation will be retried");
        }
        try (var kcAdmin = getAdminClient(context.getClient(), keycloak, addressOverride)) {
            var target = getWebTarget(kcAdmin);
            AdminRootV2 root = org.keycloak.admin.client.Keycloak.getClientProvider().targetProxy(target,
                    AdminRootV2.class);
            return action.apply(root.adminApi(resource.getSpec().getRealm()).clientsV2()
                    .client(resource.getMetadata().getName()));
        }
    }

    private WebTarget getWebTarget(org.keycloak.admin.client.Keycloak kcAdmin) {
        // TODO: change the api
        try {
            Field field = kcAdmin.getClass().getDeclaredField("target");
            field.setAccessible(true);
            return (WebTarget)field.get(kcAdmin);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static org.keycloak.admin.client.Keycloak getAdminClient(KubernetesClient client, Keycloak keycloak, String addressOverride) {
        Secret adminSecret = client.resources(Secret.class)
                .inNamespace(keycloak.getMetadata().getNamespace())
                .withName(keycloak.getMetadata().getName() + "-admin").require();

        String adminUrl = getAdminUrl(keycloak, client, addressOverride);

        Client restEasyClient = null;

        // create a custom client if using https/mtls
        if (adminUrl.startsWith(HTTPS)) {
            String serviceHostname = URI.create(adminUrl).getHost();
            restEasyClient = createRestEasyClient(client, keycloak, serviceHostname, restEasyClient);
        }

        return KeycloakBuilder.builder()
                .serverUrl(adminUrl)
                .realm("master") // TODO: could be configured differently
                // TODO: validate these fields
                .clientId(new String(Base64.getDecoder().decode(adminSecret.getData().get(Constants.CLIENT_ID_KEY)),
                        StandardCharsets.UTF_8))
                .clientSecret(new String(Base64.getDecoder().decode(adminSecret.getData().get(Constants.CLIENT_SECRET_KEY)),
                                StandardCharsets.UTF_8))
                .grantType(OAuth2Constants.CLIENT_CREDENTIALS)
                .resteasyClient(restEasyClient)
                .build();
    }

    private static Client createRestEasyClient(KubernetesClient client, Keycloak keycloak, String serviceHostname, Client restEasyClient) {
        // add server cert trust
        String tlsSecretName = keycloak.getSpec().getHttpSpec().getTlsSecret();
        Secret tlsSecret = client.resources(Secret.class)
                .inNamespace(keycloak.getMetadata().getNamespace()).withName(tlsSecretName).require();
        byte[] certBytes = Base64.getDecoder().decode(tlsSecret.getData().get("tls.crt"));

        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            X509Certificate cert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certBytes));
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null);
            ks.setCertificateEntry("cert", cert);
            tmf.init(ks);
            SSLContext sslContext = SSLContext.getInstance("TLS");
            KeyManager[] keyManagers = createKeyManagers(client, keycloak);

            sslContext.init(keyManagers, tmf.getTrustManagers(), null);

            ClientBuilder clientBuilder = ResteasyClientClassicProvider.createClientBuilder().sslContext(sslContext);

            // Only disable hostname verification when the cert does not cover the service hostname
            // (TLS passthrough case where the cert carries an external name) and it's a leaf cert
            if (disableHostnameVerification(serviceHostname, tlsSecretName, cert)) {
                clientBuilder.hostnameVerifier(NoopHostnameVerifier.INSTANCE);
            }

            restEasyClient = clientBuilder.build();
        } catch (CertificateException | NoSuchAlgorithmException | KeyStoreException | IOException
                | KeyManagementException | UnrecoverableKeyException | InvalidKeySpecException e) {
            throw new RuntimeException(e);
        }
        return restEasyClient;
    }

    static boolean disableHostnameVerification(String serviceHostname, String tlsSecretName, X509Certificate cert) {
        if (!certCoversHostname(cert, serviceHostname)) {
            if (cert.getBasicConstraints() < 0) {
                Log.debugf("Server certificate in secret '%s' does not cover service hostname '%s'; disabling hostname verification", tlsSecretName, serviceHostname);
                return true;
            }
            throw new RuntimeException("Cannot safely connect to the admin TLS via the service hostname. The server TLS certificate in secret '" + tlsSecretName
                    + "' does not match the service hostname yet it is a CA certificate, not a leaf (end-entity) certificate.");
        }
        return false;
    }

    private static KeyManager[] createKeyManagers(KubernetesClient client, Keycloak keycloak)
            throws UnrecoverableKeyException, KeyStoreException, NoSuchAlgorithmException, CertificateException,
            InvalidKeySpecException, IOException {
        if (keycloak.getSpec().getAdminSpec() == null) {
            return null;
        }
        String clientTlsSecretName = keycloak.getSpec().getAdminSpec().getTlsSecret();
        if (clientTlsSecretName == null) {
            return null;
        }
        Secret clientTlsSecret = client.resources(Secret.class)
                .inNamespace(keycloak.getMetadata().getNamespace()).withName(clientTlsSecretName).require();

        byte[] certBytes = Base64.getDecoder().decode(clientTlsSecret.getData().get("tls.crt"));
        byte[] keyBytes = Base64.getDecoder().decode(clientTlsSecret.getData().get("tls.key"));

        KeyStore store = null;
        // TODO: key type algorithm type could be specifiable in the CR, inferred in a better way (not sure where the quarkus logic is for this), or
        // in some cases specified in the files - BEGIN RSA PRIVATE KEY
        try {
            store = CertUtils.createKeyStore(new ByteArrayInputStream(certBytes), new ByteArrayInputStream(keyBytes), "RSA", null, null, null);
        } catch (Exception e) {
            store = CertUtils.createKeyStore(new ByteArrayInputStream(certBytes), new ByteArrayInputStream(keyBytes), "EC", null, null, null);
        }

        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, null);
        return kmf.getKeyManagers();
    }

    static boolean certCoversHostname(X509Certificate cert, String hostname) {
        try {
            new DefaultHostnameVerifier(PublicSuffixMatcherLoader.getDefault()).verify(hostname, cert);
            return true;
        } catch (javax.net.ssl.SSLException e) {
            return false;
        }
    }

    private static String getAdminUrl(Keycloak keycloak, KubernetesClient client, String addressOverride) {
        boolean https = isTlsConfigured(keycloak);
        String protocol = https?HTTPS:"http";
        String address = addressOverride;

        int port = https?HttpSpec.serviceHttpsPort(keycloak):HttpSpec.serviceHttpPort(keycloak);

        if (address == null) {
            // uses the service host - TODO: assumes the operator and the keycloak instance are in the same cluster
            // this may not eventually hold if we are flexible about where the kube client can target
            address = String.format("%s.%s.svc:%s", KeycloakServiceDependentResource.getServiceName(keycloak),
                    keycloak.getMetadata().getNamespace(), port);
        }

        var relativePath = KeycloakDeploymentDependentResource.readConfigurationValue(Constants.KEYCLOAK_HTTP_RELATIVE_PATH_KEY, keycloak, client)
                .map(path -> !path.isEmpty() && !path.startsWith("/") ? "/" + path : path)
                .orElse("");

        return String.format("%s://%s%s", protocol, address, relativePath);
    }

}
