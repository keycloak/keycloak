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

package org.keycloak.operator.testsuite.integration;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.inject.spi.CDI;
import jakarta.inject.Inject;

import org.keycloak.operator.Config;
import org.keycloak.operator.Constants;
import org.keycloak.operator.controllers.KeycloakClientBaseController;
import org.keycloak.operator.controllers.KeycloakOIDCClientController;
import org.keycloak.operator.controllers.KeycloakSAMLClientController;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientStatus;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakClientStatusCondition;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientBuilder;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakOIDCClientRepresentation.AuthWithSecretRef;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakSAMLClient;
import org.keycloak.operator.crds.v2alpha1.client.KeycloakSAMLClientBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.ValueOrSecret;
import org.keycloak.operator.crds.v2beta1.deployment.spec.AdminSpec;
import org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec;
import org.keycloak.operator.crds.v2beta1.deployment.spec.FeatureSpecBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.spec.TruststoreBuilder;
import org.keycloak.operator.testsuite.apiserver.DisabledIfApiServerTest;
import org.keycloak.operator.testsuite.utils.K8sUtils;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.SecretKeySelector;
import io.fabric8.kubernetes.client.LocalPortForward;
import io.quarkus.test.junit.QuarkusTest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.keycloak.operator.testsuite.utils.K8sUtils.deployKeycloak;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertNull;

@Tag(BaseOperatorTest.SLOW)
@QuarkusTest
public class KeycloakClientTest extends BaseOperatorTest {

    private static final String CLIENT_SECRET = "client-secret";
    private static final String CLIENT_TRUSTSTORE_SECRET = "example-mtls-truststore-secret";
    private static final String CLIENT_TLS_SECRET = "example-mtls-secret";

    @Inject
    Config config;

    protected Keycloak getTestDeployment(boolean disableProbes) {
        return BaseOperatorTest.getTestKeycloakDeployment(disableProbes);
    }

    static String initCustomBootstrapAdminServiceAccount(Keycloak kc) {
        String secretName = kc.getMetadata().getName() + "-admin";
        // fluents don't seem to work here because of the inner classes
        kc.getSpec().setBootstrapAdminSpec(new BootstrapAdminSpec());
        kc.getSpec().getBootstrapAdminSpec().setService(new BootstrapAdminSpec.Service());
        kc.getSpec().getBootstrapAdminSpec().getService().setSecret(secretName);
        k8sclient.resource(new SecretBuilder().withNewMetadata().withName(secretName).endMetadata()
                .addToStringData(Constants.CLIENT_ID_KEY, "admin-service")
                .addToStringData(Constants.CLIENT_SECRET_KEY, "secret").build()).serverSideApply();
        return secretName;
    }

    @AfterEach
    public void afterEach() {
        if (operatorDeployment == OperatorDeployment.local) {
            CDI.current().select(KeycloakOIDCClientController.class).get().setAddressOverride(null);
            CDI.current().select(KeycloakSAMLClientController.class).get().setAddressOverride(null);
        }
        k8sclient.secrets().withName(CLIENT_SECRET).delete();
        k8sclient.secrets().withName(CLIENT_TRUSTSTORE_SECRET).delete();
        k8sclient.secrets().withName(CLIENT_TLS_SECRET).delete();
    }

    @DisabledIfApiServerTest
    @Test
    public void testBasicSamlClientCreationAndDeletionHttp() throws Exception {
        var kc = getTestDeployment(false);
        deployKeycloakWithAdminApiV2(false, kc);
        try (var pf = createPortForward(false, kc)) {
            String addressOverride = "127.0.0.1:" + pf.getLocalPort();
            var deploymentName = kc.getMetadata().getName();

            String clientName = "saml-client";
            KeycloakSAMLClient client = new KeycloakSAMLClientBuilder().withNewMetadata().withName(clientName)
                    .endMetadata().withNewSpec().withRealm("master").withKeycloakCRName(deploymentName).withNewClient()
                    .withEnabled(true).endClient().endSpec().build();

            K8sUtils.set(k8sclient, client);

            Awaitility.await().ignoreExceptions()
                    .until(() -> k8sclient.resource(client).get().getStatus().getConditions().stream()
                            .noneMatch(c -> Boolean.TRUE.equals(c.getStatus())
                                    && KeycloakClientStatusCondition.HAS_ERRORS.equals(c.getType())));

            try (var adminClient = KeycloakClientBaseController.getAdminClient(k8sclient, kc, addressOverride)) {
                Awaitility.await().until(() -> adminClient.realm("master").clients().findAll().stream().anyMatch(cr -> cr.getClientId().equals(clientName)));

                KeycloakClientStatus status = k8sclient.resource(client).get().getStatus();
                String clientUuid = adminClient.realm("master").clients().findByClientId(clientName).get(0).getId();
                assertThat(status.getUuid(), is(clientUuid));

                k8sclient.resource(client).withTimeout(10, TimeUnit.SECONDS).delete();

                Awaitility.await().until(() -> adminClient.realm("master").clients().findAll().stream().noneMatch(cr -> cr.getClientId().equals(clientName)));
            }

            assertNull(k8sclient.resource(client).get());
        }
    }

    @Test
    @DisabledIfApiServerTest
    public void testBasicOIDCClientCreationAndDeletionHttp() throws Exception {
        helpTestBasicOIDCClientCreationAndDeletion(false, true);
    }

    @Test
    @DisabledIfApiServerTest
    public void testBasicOIDCClientCreationAndDeletionHttps() throws Exception {
        helpTestBasicOIDCClientCreationAndDeletion(true, false);
    }

    public void helpTestBasicOIDCClientCreationAndDeletion(boolean https, boolean missingSecret) throws Exception {
        var kc = getTestDeployment(false);
        deployKeycloakWithAdminApiV2(https, kc);
        try (var pf = createPortForward(https, kc)) {
            String addressOverride = "127.0.0.1:" + pf.getLocalPort();
            var deploymentName = kc.getMetadata().getName();

            AuthWithSecretRef auth = new AuthWithSecretRef();
            auth.setMethod("client-jwt");
            auth.setSecretRef(new SecretKeySelector("secret", CLIENT_SECRET, null));
            String clientName = "test-client";
            KeycloakOIDCClient client = new KeycloakOIDCClientBuilder().withNewMetadata().withName(clientName)
                    .endMetadata().withNewSpec().withRealm("master").withKeycloakCRName(deploymentName).withNewClient()
                    .withAuth(auth)
                    .withEnabled(true).endClient().endSpec().build();

            if (!missingSecret) { // try with missing annotation instead
                K8sUtils.set(k8sclient, new SecretBuilder().withNewMetadata().withName(CLIENT_SECRET).endMetadata()
                        .addToStringData("secret", "1234567890").build());
            }

            K8sUtils.set(k8sclient, client);

            Awaitility.await().ignoreExceptions()
                    .until(() -> Optional.ofNullable(k8sclient.resource(client).get().getStatus()).filter(s -> s.getConditions().stream()
                            .anyMatch(c -> Boolean.TRUE.equals(c.getStatus())
                                    && KeycloakClientStatusCondition.HAS_ERRORS.equals(c.getType())
                                    && c.getMessage().contains(CLIENT_SECRET))).isPresent());

            K8sUtils.set(k8sclient, new SecretBuilder().withNewMetadata().withName(CLIENT_SECRET).addToLabels(Constants.KEYCLOAK_KIND_ANNOTATION, HasMetadata.getKind(KeycloakOIDCClient.class)).endMetadata()
                    .addToStringData("secret", "1234567890").build());

            Awaitility.await()
                    .until(() -> k8sclient.resource(client).get().getStatus().getConditions().stream()
                            .noneMatch(c -> Boolean.TRUE.equals(c.getStatus())
                                    && KeycloakClientStatusCondition.HAS_ERRORS.equals(c.getType())));

            try (var adminClient = KeycloakClientBaseController.getAdminClient(k8sclient, kc, addressOverride)) {
                Awaitility.await().until(() -> adminClient.realm("master").clients().findAll().stream().anyMatch(cr -> cr.getClientId().equals(clientName)));

                KeycloakClientStatus status = k8sclient.resource(client).get().getStatus();
                String clientUuid = adminClient.realm("master").clients().findByClientId(clientName).get(0).getId();
                assertThat(status.getUuid(), is(clientUuid));

                // the digest of the secret value is kept in a Secret owned by the client
                String trackingSecretName = clientName + "-oidc-hash";
                Secret tracking = k8sclient.secrets().withName(trackingSecretName).get();
                assertThat(tracking.getMetadata().getOwnerReferences().get(0).getUid(),
                        is(k8sclient.resource(client).get().getMetadata().getUid()));
                assertThat(tracking.getData().containsKey("nonce"), is(true));
                assertThat(tracking.getData().containsKey("hash"), is(true));

                // removing the reference to the Secret removes the tracking Secret, which requires the delete permission
                K8sUtils.set(k8sclient, new KeycloakOIDCClientBuilder(client).editSpec().editClient().withAuth(null).endClient().endSpec().build());
                Awaitility.await().until(() -> k8sclient.secrets().withName(trackingSecretName).get() == null);

                // it is created again, and removed along with the client
                K8sUtils.set(k8sclient, client);
                Awaitility.await().ignoreExceptions().until(() -> k8sclient.secrets().withName(trackingSecretName).get() != null);

                K8sUtils.set(k8sclient, new SecretBuilder().withNewMetadata().withName(CLIENT_SECRET).endMetadata()
                        .addToStringData("secret", "1234567890").build());

                k8sclient.resource(client).withTimeout(10, TimeUnit.SECONDS).delete();

                Awaitility.await().until(() -> adminClient.realm("master").clients().findAll().stream().noneMatch(cr -> cr.getClientId().equals(clientName)));
                Awaitility.await().until(() -> k8sclient.secrets().withName(trackingSecretName).get() == null);
            }

            assertNull(k8sclient.resource(client).get());
        }
    }

    private LocalPortForward createPortForward(boolean https, Keycloak kc) {
        LocalPortForward pf = k8sclient.pods()
                .inNamespace(kc.getMetadata().getNamespace())
                .withName(kc.getMetadata().getName() + "-0")
                .portForward(https ? Constants.KEYCLOAK_HTTPS_PORT : Constants.KEYCLOAK_HTTP_PORT);

        String addressOverride = "127.0.0.1:" + pf.getLocalPort();
        if (operatorDeployment == OperatorDeployment.local) {
            CDI.current().select(KeycloakOIDCClientController.class).get().setAddressOverride(addressOverride);
            CDI.current().select(KeycloakSAMLClientController.class).get().setAddressOverride(addressOverride);
        }
        return pf;
    }

    private void deployKeycloakWithAdminApiV2(boolean https, Keycloak kc) {
        kc.getSpec().setStartOptimized(false);
        // TODO will need validation that this is enabled
        kc.getSpec().setFeatureSpec(new FeatureSpecBuilder().withEnabledFeatures("client-admin-api:v2").build());
        if (!https) {
            kc.getSpec().getHttpSpec().setTlsSecret(null);
            kc.getSpec().getHttpSpec().setHttpEnabled(true);
        } else {
            AdminSpec adminSpec = new AdminSpec();
            K8sUtils.set(k8sclient, K8sUtils.getResourceFromFile("/example-mtls-secret.yaml", Secret.class));
            adminSpec.setTlsSecret(CLIENT_TLS_SECRET);
            kc.getSpec().setAdminSpec(adminSpec);
            K8sUtils.set(k8sclient, getClass().getResourceAsStream("/example-mtls-truststore-secret.yaml"));
            kc.getSpec().getTruststores().put("example", new TruststoreBuilder().withNewSecret().withName(CLIENT_TRUSTSTORE_SECRET).endSecret().build());
            kc.getSpec().getAdditionalOptions().add(new ValueOrSecret("https-client-auth", "required"));
            kc.getSpec().getAdditionalOptions().add(new ValueOrSecret("https-management-client-auth", "none"));
        }

        // TODO: for the sake of testing, this uses the built-in bootstrap admin
        // we don't expect users to do this
        initCustomBootstrapAdminServiceAccount(kc);
        deployKeycloak(k8sclient, kc, true);
    }
    
    @Test
    public void testFeatureRequired() {
        var kc = getTestDeployment(true);
        K8sUtils.deployKeycloak(k8sclient, kc, false);

        KeycloakSAMLClient client = new KeycloakSAMLClientBuilder().withNewMetadata().withName("new-client")
                .endMetadata().withNewSpec().withRealm("master").withKeycloakCRName(kc.getMetadata().getName())
                .withNewClient().withEnabled(true).endClient().endSpec().build();

        K8sUtils.set(k8sclient, client);

        Awaitility.await().ignoreExceptions()
                .until(() -> Optional.ofNullable(k8sclient.resource(client).get().getStatus())
                        .filter(s -> s.getConditions().stream()
                                .anyMatch(c -> Boolean.TRUE.equals(c.getStatus())
                                        && KeycloakClientStatusCondition.HAS_ERRORS.equals(c.getType())
                                        && c.getMessage().contains(KeycloakClientBaseController.CLIENT_ADMIN_API_V2)))
                        .isPresent());
    }

}
