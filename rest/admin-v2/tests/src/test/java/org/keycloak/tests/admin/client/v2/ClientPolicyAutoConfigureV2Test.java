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
 *
 */

package org.keycloak.tests.admin.client.v2;

import java.io.ByteArrayInputStream;
import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.authentication.authenticators.client.ClientIdAndSecretAuthenticator;
import org.keycloak.authentication.authenticators.client.JWTClientAuthenticator;
import org.keycloak.client.clienttype.ClientTypeManager;
import org.keycloak.common.Profile;
import org.keycloak.crypto.Algorithm;
import org.keycloak.json.RawJsonValue;
import org.keycloak.models.CibaConfig;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.grants.ciba.clientpolicy.executor.SecureCibaAuthenticationRequestSigningAlgorithmExecutor;
import org.keycloak.protocol.oidc.grants.ciba.clientpolicy.executor.SecureCibaAuthenticationRequestSigningAlgorithmExecutorFactory;
import org.keycloak.provider.ProviderEvent;
import org.keycloak.provider.ProviderEventListener;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;
import org.keycloak.representations.admin.v2.SAMLClientRepresentation;
import org.keycloak.representations.idm.ClientPoliciesRepresentation;
import org.keycloak.representations.idm.ClientPolicyConditionConfigurationRepresentation;
import org.keycloak.representations.idm.ClientPolicyConditionRepresentation;
import org.keycloak.representations.idm.ClientPolicyExecutorRepresentation;
import org.keycloak.representations.idm.ClientPolicyRepresentation;
import org.keycloak.representations.idm.ClientProfileRepresentation;
import org.keycloak.representations.idm.ClientProfilesRepresentation;
import org.keycloak.representations.idm.ClientTypeRepresentation;
import org.keycloak.representations.idm.ClientTypesRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.ConsentRequiredExecutor;
import org.keycloak.services.clientpolicy.executor.ConsentRequiredExecutorFactory;
import org.keycloak.services.clientpolicy.executor.DPoPBindEnforcerExecutor;
import org.keycloak.services.clientpolicy.executor.DPoPBindEnforcerExecutorFactory;
import org.keycloak.services.clientpolicy.executor.FullScopeDisabledExecutor;
import org.keycloak.services.clientpolicy.executor.FullScopeDisabledExecutorFactory;
import org.keycloak.services.clientpolicy.executor.HolderOfKeyEnforcerExecutor;
import org.keycloak.services.clientpolicy.executor.HolderOfKeyEnforcerExecutorFactory;
import org.keycloak.services.clientpolicy.executor.PKCEEnforcerExecutor;
import org.keycloak.services.clientpolicy.executor.PKCEEnforcerExecutorFactory;
import org.keycloak.services.clientpolicy.executor.RejectImplicitGrantExecutor;
import org.keycloak.services.clientpolicy.executor.RejectImplicitGrantExecutorFactory;
import org.keycloak.services.clientpolicy.executor.RejectResourceOwnerPasswordCredentialsGrantExecutor;
import org.keycloak.services.clientpolicy.executor.RejectResourceOwnerPasswordCredentialsGrantExecutorFactory;
import org.keycloak.services.clientpolicy.executor.SecureClientAuthenticatorExecutor;
import org.keycloak.services.clientpolicy.executor.SecureClientAuthenticatorExecutorFactory;
import org.keycloak.services.clientpolicy.executor.SecureResponseTypeExecutor;
import org.keycloak.services.clientpolicy.executor.SecureResponseTypeExecutorFactory;
import org.keycloak.services.clientpolicy.executor.SecureSigningAlgorithmExecutor;
import org.keycloak.services.clientpolicy.executor.SecureSigningAlgorithmExecutorFactory;
import org.keycloak.services.clienttype.impl.DefaultClientTypeProviderFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.providers.client.policies.CustomClientRepresentationMutatingExecutor;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that changes made by auto-configuring client policy executors are persisted for clients
 * created and updated through the Admin API v2. The assertions go through the classic Admin REST
 * API as it is the reference for what is stored.
 */
@KeycloakIntegrationTest(config = ClientPolicyAutoConfigureV2Test.AdminV2Config.class)
public class ClientPolicyAutoConfigureV2Test extends AbstractClientApiV2Test {

    private static final String PROFILE_NAME = "AutoConfigureProfile";
    private static final String POLICY_NAME = "AutoConfigurePolicy";
    private static final String CLIENT_ID = "test-auto-config-client";
    private static final String TYPED_CLIENT_TYPE = "policy-test-type";

    @InjectRealm(ref = "testRealm")
    ManagedRealm testRealm;

    @InjectRunOnServer(realmRef = "testRealm")
    RunOnServerClient runOnServer;

    @Override
    public String getRealmName() {
        return testRealm.getName();
    }

    @AfterEach
    public void cleanup() {
        resetRealmState();
    }

    private void resetRealmState() {
        cleanupClient(CLIENT_ID);
        revertRealmClientTypes();

        revertToBuiltinProfiles();
        revertToBuiltinPolicies();
    }

    /**
     * One named persistence case per shipped auto-configuring executor and operation: the write
     * the executor makes when auto-configuring is stored for a client created through the Admin
     * API v2, and for a classic-seeded client updated through a v2 PUT or PATCH, where the
     * executor wins over flow settings the stored client already has.
     */
    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("autoConfigureWriteCases")
    public void appliesAutoConfiguredWrite(AutoConfigureCase autoConfigureCase, Operation operation) throws Exception {
        // seed before the policy applies, so that only the v2 update can store the executor's write
        if (operation != Operation.CREATE) {
            seedClientViaClassicApi(null, autoConfigureCase.seedCustomizer());
        }
        setupPolicy(autoConfigureCase.executorRep());
        switch (operation) {
            case CREATE -> {
                try (var response = getClientsApi().createClient(autoConfigureCase.repFactory().get())) {
                    assertStatus(response, 201);
                }
            }
            case PUT -> {
                OIDCClientRepresentation rep = autoConfigureCase.repFactory().get();
                rep.setDescription("Updated via PUT");
                try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
                    assertStatus(response, 200);
                }
            }
            case PATCH -> {
                OIDCClientRepresentation patch = new OIDCClientRepresentation();
                patch.setDescription("Updated via PATCH");
                getClientsApi().client(CLIENT_ID).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));
            }
        }

        autoConfigureCase.assertStored().accept(getClientViaClassicApi());
    }

    /**
     * The operations a policy write is persisted through.
     */
    private enum Operation {
        CREATE, PUT, PATCH;

        @Override
        public String toString() {
            return name().toLowerCase();
        }
    }

    /**
     * A shipped auto-configuring executor, with the v2 client to create or update under the
     * policy, the customization of the classic-seeded client for the updates, and the stored
     * value the executor must write.
     */
    private record AutoConfigureCase(
            String executor,
            ClientPolicyExecutorRepresentation executorRep,
            Supplier<OIDCClientRepresentation> repFactory,
            Consumer<org.keycloak.representations.idm.ClientRepresentation> seedCustomizer,
            Consumer<org.keycloak.representations.idm.ClientRepresentation> assertStored) {
    }

    private static Stream<Arguments> autoConfigureWriteCases() {
        return autoConfigureCases().stream()
                .flatMap(c -> Stream.of(Operation.values())
                        .map(operation -> Arguments.of(Named.of(c.executor(), c), operation)));
    }

    private static List<AutoConfigureCase> autoConfigureCases() {
        List<AutoConfigureCase> cases = new ArrayList<>();
        cases.add(new AutoConfigureCase("full-scope-disabled", fullScopeDisabledExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertFalse(client.isFullScopeAllowed())));
        cases.add(new AutoConfigureCase("pkce-enforcer", pkceEnforcerExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(OAuth2Constants.PKCE_METHOD_S256, client.getAttributes().get(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD))));
        cases.add(new AutoConfigureCase("consent-required", consentRequiredExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertTrue(client.isConsentRequired())));
        // the payload enables the flow the executor disables, so that the write is a change
        cases.add(new AutoConfigureCase("reject-implicit-grant", rejectImplicitGrantExecutor(), () -> createClientRep(OIDCClientRepresentation.Flow.IMPLICIT),
                seed -> seed.setImplicitFlowEnabled(true),
                client -> assertFalse(client.isImplicitFlowEnabled())));
        cases.add(new AutoConfigureCase("reject-ropc-grant", rejectRopcGrantExecutor(), () -> createClientRep(OIDCClientRepresentation.Flow.DIRECT_GRANT),
                seed -> seed.setDirectAccessGrantsEnabled(true),
                client -> assertFalse(client.isDirectAccessGrantsEnabled())));
        cases.add(new AutoConfigureCase("secure-client-authenticator", secureClientAuthenticatorExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(JWTClientAuthenticator.PROVIDER_ID, client.getClientAuthenticatorType())));
        cases.add(new AutoConfigureCase("holder-of-key-enforcer", holderOfKeyEnforcerExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(Boolean.TRUE.toString(), client.getAttributes().get(OIDCConfigAttributes.USE_MTLS_HOK_TOKEN))));
        cases.add(new AutoConfigureCase("dpop-bind-enforcer", dpopBindEnforcerExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(Boolean.TRUE.toString(), client.getAttributes().get(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS))));
        cases.add(new AutoConfigureCase("secure-response-type", secureResponseTypeExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(Boolean.TRUE.toString(), client.getAttributes().get(OIDCConfigAttributes.ID_TOKEN_AS_DETACHED_SIGNATURE))));
        cases.add(new AutoConfigureCase("secure-signature-algorithm", secureSigningAlgorithmExecutor(), () -> createClientRep(),
                seed -> {},
                client -> {
                    // the executor writes its default for every signature target it covers
                    assertEquals(Algorithm.PS256, client.getAttributes().get(OIDCConfigAttributes.USER_INFO_RESPONSE_SIGNATURE_ALG));
                    assertEquals(Algorithm.PS256, client.getAttributes().get(OIDCConfigAttributes.REQUEST_OBJECT_SIGNATURE_ALG));
                    assertEquals(Algorithm.PS256, client.getAttributes().get(OIDCConfigAttributes.ID_TOKEN_SIGNED_RESPONSE_ALG));
                    assertEquals(Algorithm.PS256, client.getAttributes().get(OIDCConfigAttributes.TOKEN_ENDPOINT_AUTH_SIGNING_ALG));
                    assertEquals(Algorithm.PS256, client.getAttributes().get(OIDCConfigAttributes.ACCESS_TOKEN_SIGNED_RESPONSE_ALG));
                }));
        cases.add(new AutoConfigureCase("secure-ciba-req-sig-algorithm", secureCibaReqSigAlgorithmExecutor(), () -> createClientRep(),
                seed -> {},
                client -> assertEquals(Algorithm.PS256, client.getAttributes().get(CibaConfig.CIBA_BACKCHANNEL_AUTH_REQUEST_SIGNING_ALG))));
        return cases;
    }

    /**
     * A client created through the Admin API v2 without the policy keeps today's v2 defaults, so
     * that carrying the executor changes into the stored client changes nothing else.
     */
    @Test
    public void createClientWithoutPolicyKeepsDefaults() throws Exception {
        createClientViaV2("No policy");

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertFalse(client.isFullScopeAllowed());
        assertThat(client.getAttributes() == null ? null : client.getAttributes().get(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD), is(nullValue()));
    }

    /**
     * A client with intentionally empty web origins keeps them empty under a policy-changing
     * update: the classic client update would derive origins from the redirect uris.
     */
    @Test
    public void keepsEmptyWebOriginsUnderPolicy() throws Exception {
        seedClientViaClassicApi(null, seed -> {});
        org.keycloak.representations.idm.ClientRepresentation clearWebOrigins = new org.keycloak.representations.idm.ClientRepresentation();
        clearWebOrigins.setWebOrigins(new ArrayList<>());
        updateClientViaClassicApi(clearWebOrigins);

        setupPolicy(fullScopeDisabledExecutor(), pkceEnforcerExecutor());

        OIDCClientRepresentation rep = createClientRep();
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals("Updated via PUT", client.getDescription());
        assertFalse(client.isFullScopeAllowed());
        assertEquals(OAuth2Constants.PKCE_METHOD_S256, client.getAttributes().get(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD));
        assertTrue(client.getWebOrigins() == null || client.getWebOrigins().isEmpty());
    }

    /**
     * A confidential client with a non-secret authentication method stays secretless under a
     * policy-changing update: the classic client update would generate a secret for a
     * confidential client without one.
     */
    @Test
    public void confidentialClientStaysSecretlessUnderPolicy() throws Exception {
        try (var response = getClientsApi().createClient(createConfidentialClientRep())) {
            assertStatus(response, 201);
        }

        setupPolicy(fullScopeDisabledExecutor(), pkceEnforcerExecutor());

        OIDCClientRepresentation rep = createConfidentialClientRep();
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertFalse(client.isFullScopeAllowed());
        assertEquals(OAuth2Constants.PKCE_METHOD_S256, client.getAttributes().get(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD));
        String realmName = getRealmName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            ClientModel clientModel = realm.getClientByClientId(CLIENT_ID);
            assertNull(clientModel.getSecret());
        });
    }

    /**
     * A typed client keeps its type under a policy-changing update: the classic client update
     * would reject the update because the executor changes do not carry the client type.
     */
    @Test
    public void typedClientKeepsTypeUnderPolicy() throws Exception {
        org.keycloak.representations.idm.ClientRepresentation seed = new org.keycloak.representations.idm.ClientRepresentation();
        seed.setClientId(CLIENT_ID);
        seed.setType(ClientTypeManager.SERVICE_ACCOUNT);
        try (Response response = adminClient.realm(getRealmName()).clients().create(seed)) {
            assertEquals(201, response.getStatus());
        }

        setupPolicy(pkceEnforcerExecutor());

        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        // the typed client is confidential, and the v2 API requires auth for confidential clients;
        // client-secret matches the type's default client authenticator
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(ClientIdAndSecretAuthenticator.PROVIDER_ID);
        auth.setSecret("secret");
        rep.setAuth(auth);
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals("Updated via PUT", client.getDescription());
        assertEquals(ClientTypeManager.SERVICE_ACCOUNT, client.getType());
        assertEquals(OAuth2Constants.PKCE_METHOD_S256, client.getAttributes().get(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD));
    }

    /**
     * A policy write that conflicts with a client type constraint is rejected with a bad request,
     * like the classic Admin REST API does, instead of failing with a server error: the built-in
     * service-account type fixes consentRequired to false.
     */
    @Test
    public void policyWriteConflictingWithClientTypeIsRejected() throws Exception {
        org.keycloak.representations.idm.ClientRepresentation seed = new org.keycloak.representations.idm.ClientRepresentation();
        seed.setClientId(CLIENT_ID);
        seed.setType(ClientTypeManager.SERVICE_ACCOUNT);
        try (Response response = adminClient.realm(getRealmName()).clients().create(seed)) {
            assertEquals(201, response.getStatus());
        }

        setupPolicy(consentRequiredExecutor());

        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(ClientIdAndSecretAuthenticator.PROVIDER_ID);
        auth.setSecret("secret");
        rep.setAuth(auth);
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 400);
        }
    }

    /**
     * A policy write that satisfies a client type constraint wins over a conflicting payload value: the payload
     * requests the implicit flow that the client type fixes to disabled, and the auto-configuring executor disables
     * it. The payload value must not be written to the typed client first, as that would be rejected.
     */
    @Test
    public void policyWriteSatisfyingClientTypeWinsOverConflictingPayload() throws Exception {
        createClientType("oidc", "implicitFlowEnabled", false);
        seedTypedClient(seed -> seed.setPublicClient(true));
        setupPolicy(rejectImplicitGrantExecutor());

        OIDCClientRepresentation rep = createClientRep(OIDCClientRepresentation.Flow.IMPLICIT);
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals("Updated via PUT", client.getDescription());
        assertEquals(TYPED_CLIENT_TYPE, client.getType());
        assertFalse(client.isImplicitFlowEnabled());
    }

    /**
     * The same as for the implicit flow applies to the other login flows, which are populated by the same setter.
     */
    @Test
    public void policyWriteSatisfyingClientTypeWinsOverConflictingDirectGrantPayload() throws Exception {
        createClientType("oidc", "directAccessGrantsEnabled", false);
        seedTypedClient(seed -> seed.setPublicClient(true));
        setupPolicy(rejectRopcGrantExecutor());

        OIDCClientRepresentation rep = createClientRep(OIDCClientRepresentation.Flow.DIRECT_GRANT);
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals("Updated via PUT", client.getDescription());
        assertFalse(client.isDirectAccessGrantsEnabled());
    }

    /**
     * The same as for the fields applies to the attributes the client type fixes: the SAML force post binding
     * attribute requested by the payload, and disabled by the executor.
     */
    @Test
    public void policyWrittenAttributeSatisfyingClientTypeWinsOverConflictingPayload() throws Exception {
        createClientType("saml", "saml.force.post.binding", "false");
        seedTypedClient(seed -> {});
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_DISABLE_FORCE_POST_BINDING));

        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        rep.setForcePostBinding(true);
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals("Updated via PUT", client.getDescription());
        assertEquals(Boolean.FALSE.toString(),
                client.getAttributes().get(CustomClientRepresentationMutatingExecutor.FORCE_POST_BINDING_ATTRIBUTE));
    }

    private void seedTypedClient(Consumer<org.keycloak.representations.idm.ClientRepresentation> customizer) {
        org.keycloak.representations.idm.ClientRepresentation seed = new org.keycloak.representations.idm.ClientRepresentation();
        seed.setClientId(CLIENT_ID);
        seed.setType(TYPED_CLIENT_TYPE);
        seed.setRedirectUris(List.of("http://localhost/callback"));
        customizer.accept(seed);
        try (Response response = adminClient.realm(getRealmName()).clients().create(seed)) {
            assertEquals(201, response.getStatus());
        }
    }

    /**
     * Creates a realm client type that fixes the value of a property.
     */
    private void createClientType(String parent, String property, Object value) {
        ClientTypeRepresentation.PropertyConfig config = new ClientTypeRepresentation.PropertyConfig();
        config.setApplicable(true);
        config.setValue(value);

        ClientTypeRepresentation clientType = new ClientTypeRepresentation();
        clientType.setName(TYPED_CLIENT_TYPE);
        clientType.setProvider(DefaultClientTypeProviderFactory.PROVIDER_ID);
        clientType.setParent(parent);
        clientType.setConfig(Map.of(property, config));

        ClientTypesRepresentation clientTypes = adminClient.realm(getRealmName()).clientTypes().getClientTypes();
        clientTypes.setRealmClientTypes(new ArrayList<>(List.of(clientType)));
        adminClient.realm(getRealmName()).clientTypes().updateClientTypes(clientTypes);
    }

    private void revertRealmClientTypes() {
        try {
            ClientTypesRepresentation clientTypes = adminClient.realm(getRealmName()).clientTypes().getClientTypes();
            if (!clientTypes.getRealmClientTypes().isEmpty()) {
                clientTypes.setRealmClientTypes(new ArrayList<>());
                adminClient.realm(getRealmName()).clientTypes().updateClientTypes(clientTypes);
            }
        } catch (Exception e) {
            // Ignore cleanup errors
        }
    }

    /**
     * A policy-changing update fires exactly one client updated event: applying the executor
     * changes must not fire another one.
     */
    @Test
    public void policyChangingPutFiresOneClientUpdatedEvent() throws Exception {
        // the collector runs on the server, where the events fire, so the counting happens there
        runOnServer.run(session -> session.getKeycloakSessionFactory().register(ClientUpdatedEventCollector.getInstance()));
        try {
            seedClientViaClassicApi(null, seed -> {});
            setupPolicy(fullScopeDisabledExecutor(), pkceEnforcerExecutor());
            runOnServer.run(session -> ClientUpdatedEventCollector.getInstance().clear());

            OIDCClientRepresentation rep = createClientRep();
            rep.setDescription("Updated via PUT");
            try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
                assertStatus(response, 200);
            }

            runOnServer.run(session -> assertEquals(1, ClientUpdatedEventCollector.getInstance().getEvents().size()));
        } finally {
            runOnServer.run(session -> {
                session.getKeycloakSessionFactory().unregister(ClientUpdatedEventCollector.getInstance());
                ClientUpdatedEventCollector.getInstance().clear();
            });
        }
    }

    /**
     * A singleton event collector that survives serialization, following the pattern of the
     * workflow provider events test.
     */
    private static class ClientUpdatedEventCollector implements ProviderEventListener, Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private static final ClientUpdatedEventCollector INSTANCE = new ClientUpdatedEventCollector();

        private final List<ProviderEvent> events = new CopyOnWriteArrayList<>();

        private ClientUpdatedEventCollector() {}

        static ClientUpdatedEventCollector getInstance() {
            return INSTANCE;
        }

        @Override
        public void onEvent(ProviderEvent event) {
            if (event instanceof ClientModel.ClientUpdatedEvent) {
                events.add(event);
            }
        }

        List<ClientModel.ClientUpdatedEvent> getEvents() {
            return events.stream()
                    .map(event -> (ClientModel.ClientUpdatedEvent) event)
                    .toList();
        }

        void clear() {
            events.clear();
        }
    }

    /**
     * An executor that writes an attribute through the attributes map must not store the computed
     * realm_client attribute, and attributes it does not touch must survive updates through the
     * Admin API v2. The executor's attribute is removed before the PATCH, so that the PATCH has
     * to store it again.
     */
    @Test
    public void attributeWritingExecutorKeepsUnrelatedAttributes() throws Exception {
        seedClientViaClassicApi(Map.of("test-attribute", "test-value"), seed -> {});
        setupPolicy(secureResponseTypeExecutor());

        OIDCClientRepresentation rep = createClientRep();
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 200);
        }

        assertSecureResponseTypeChangesStored("Updated via PUT");

        removeStoredAttribute(OIDCConfigAttributes.ID_TOKEN_AS_DETACHED_SIGNATURE);
        assertNull(getClientViaClassicApi().getAttributes().get(OIDCConfigAttributes.ID_TOKEN_AS_DETACHED_SIGNATURE));

        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("Updated via PATCH");
        getClientsApi().client(CLIENT_ID).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        assertSecureResponseTypeChangesStored("Updated via PATCH");
    }

    /**
     * A change to a field that cannot be applied to the stored client is rejected, rather than
     * silently stored without it.
     */
    @Test
    public void policyChangingUnsupportedFieldIsRejected() throws Exception {
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_SET_DEFAULT_SCOPES));

        try (var response = getClientsApi().createClient(createClientRep())) {
            assertStatus(response, 400);
        }
        assertTrue(adminClient.realm(getRealmName()).clients().findByClientId(CLIENT_ID).isEmpty());
    }

    /**
     * A field written by a policy that is not one of the auto-configured flags is stored too.
     */
    @Test
    public void policyWrittenNameIsStored() throws Exception {
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_SET_NAME));

        try (var response = getClientsApi().createClient(createClientRep())) {
            assertStatus(response, 201);
        }
        assertEquals("Policy Name", getClientViaClassicApi().getName());
    }

    /**
     * The rejection also applies to an update, whether it is a PUT or a PATCH, and keeps the stored client.
     */
    @Test
    public void policyChangingUnsupportedFieldIsRejectedOnUpdate() throws Exception {
        seedClientViaClassicApi(null, seed -> {});
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_SET_DEFAULT_SCOPES));

        OIDCClientRepresentation rep = createClientRep();
        rep.setDescription("Updated via PUT");
        try (var response = getClientsApi().client(CLIENT_ID).createOrUpdateClient(rep)) {
            assertStatus(response, 400);
        }

        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("Updated via PATCH");
        assertThrows(BadRequestException.class,
                () -> getClientsApi().client(CLIENT_ID).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));

        assertNull(getClientViaClassicApi().getDescription());
    }

    /**
     * The web origins written by a policy are stored without the blank entries, as in the classic client update.
     */
    @Test
    public void policyWrittenWebOriginsAreStoredWithoutBlankEntries() throws Exception {
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_SET_WEB_ORIGINS));

        try (var response = getClientsApi().createClient(createClientRep())) {
            assertStatus(response, 201);
        }
        assertEquals(Set.of("https://origin.example.org"), Set.copyOf(getClientViaClassicApi().getWebOrigins()));
    }

    /**
     * A policy clearing the redirect URIs of a client whose redirect flow stays enabled is rejected,
     * as the payload validation rejects the combination when requested directly.
     */
    @Test
    public void policyClearingRedirectUrisOfRedirectFlowClientIsRejected() throws Exception {
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_CLEAR_REDIRECT_URIS));

        try (var response = getClientsApi().createClient(createClientRep(OIDCClientRepresentation.Flow.STANDARD))) {
            assertStatus(response, 400);
        }
        assertTrue(adminClient.realm(getRealmName()).clients().findByClientId(CLIENT_ID).isEmpty());
    }

    /**
     * A private key attribute written by a policy is not stored, as in the classic client update,
     * while the other attributes it writes are.
     */
    @Test
    public void policyWrittenPrivateKeyAttributeIsNotStored() throws Exception {
        setupPolicy(customMutatingExecutor(CustomClientRepresentationMutatingExecutor.MODE_SET_PRIVATE_KEY_ATTRIBUTE));

        try (var response = getClientsApi().createClient(createClientRep())) {
            assertStatus(response, 201);
        }
        assertEquals("policy-value",
                getClientViaClassicApi().getAttributes().get(CustomClientRepresentationMutatingExecutor.POLICY_ATTRIBUTE));
        assertStoredAttributeNull(CustomClientRepresentationMutatingExecutor.PRIVATE_KEY_ATTRIBUTE);
    }

    private void assertSecureResponseTypeChangesStored(String expectedDescription) {
        org.keycloak.representations.idm.ClientRepresentation client = getClientViaClassicApi();
        assertEquals(expectedDescription, client.getDescription());
        assertEquals(Boolean.TRUE.toString(), client.getAttributes().get(OIDCConfigAttributes.ID_TOKEN_AS_DETACHED_SIGNATURE));
        assertEquals("test-value", client.getAttributes().get("test-attribute"));
        // the classic read computes realm_client, so assert that nothing was stored on the model
        assertStoredAttributeNull(Constants.REALM_CLIENT);
    }

    private void assertStoredAttributeNull(String attributeName) {
        String realmName = getRealmName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            ClientModel clientModel = realm.getClientByClientId(CLIENT_ID);
            assertNull(clientModel.getAttribute(attributeName));
        });
    }

    /**
     * Removes the attribute directly on the model, bypassing the policies, so that a later update
     * has to store it again.
     */
    private void removeStoredAttribute(String attributeName) {
        String realmName = getRealmName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            ClientModel clientModel = realm.getClientByClientId(CLIENT_ID);
            clientModel.removeAttribute(attributeName);
            clientModel.updateClient();
        });
    }

    /**
     * Sets up a policy applied to any client with the given executors.
     */
    private void setupPolicy(ClientPolicyExecutorRepresentation... executors) {
        ClientPolicyConditionRepresentation conditionRep = new ClientPolicyConditionRepresentation();
        conditionRep.setConditionProviderId(AnyClientConditionFactory.PROVIDER_ID);
        ClientPolicyConditionConfigurationRepresentation conditionConfig = new ClientPolicyConditionConfigurationRepresentation();
        conditionRep.setConfiguration(RawJsonValue.of(JsonSerialization.mapper.convertValue(conditionConfig, Object.class)));

        ClientProfileRepresentation profileRep = new ClientProfileRepresentation();
        profileRep.setName(PROFILE_NAME);
        profileRep.setDescription("Profile with auto-configuring executors");
        profileRep.setExecutors(new ArrayList<>(List.of(executors)));

        ClientProfilesRepresentation profilesRep = new ClientProfilesRepresentation();
        profilesRep.setProfiles(List.of(profileRep));
        adminClient.realm(getRealmName()).clientPoliciesProfilesResource().updateProfiles(profilesRep);

        ClientPolicyRepresentation policyRep = new ClientPolicyRepresentation();
        policyRep.setName(POLICY_NAME);
        policyRep.setDescription("Policy with auto-configuring executors");
        policyRep.setEnabled(true);
        policyRep.setProfiles(List.of(PROFILE_NAME));
        policyRep.setConditions(new ArrayList<>(List.of(conditionRep)));

        ClientPoliciesRepresentation policiesRep = new ClientPoliciesRepresentation();
        policiesRep.setPolicies(List.of(policyRep));
        adminClient.realm(getRealmName()).clientPoliciesPoliciesResource().updatePolicies(policiesRep);
    }

    private static ClientPolicyExecutorRepresentation fullScopeDisabledExecutor() {
        FullScopeDisabledExecutor.Configuration config = new FullScopeDisabledExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(FullScopeDisabledExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation pkceEnforcerExecutor() {
        PKCEEnforcerExecutor.Configuration config = new PKCEEnforcerExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(PKCEEnforcerExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation consentRequiredExecutor() {
        ConsentRequiredExecutor.Configuration config = new ConsentRequiredExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(ConsentRequiredExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation rejectImplicitGrantExecutor() {
        RejectImplicitGrantExecutor.Configuration config = new RejectImplicitGrantExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(RejectImplicitGrantExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation rejectRopcGrantExecutor() {
        RejectResourceOwnerPasswordCredentialsGrantExecutor.Configuration config = new RejectResourceOwnerPasswordCredentialsGrantExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(RejectResourceOwnerPasswordCredentialsGrantExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation secureClientAuthenticatorExecutor() {
        SecureClientAuthenticatorExecutor.Configuration config = new SecureClientAuthenticatorExecutor.Configuration();
        config.setAllowedClientAuthenticators(List.of(JWTClientAuthenticator.PROVIDER_ID));
        config.setDefaultClientAuthenticator(JWTClientAuthenticator.PROVIDER_ID);
        return executor(SecureClientAuthenticatorExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation holderOfKeyEnforcerExecutor() {
        HolderOfKeyEnforcerExecutor.Configuration config = new HolderOfKeyEnforcerExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(HolderOfKeyEnforcerExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation dpopBindEnforcerExecutor() {
        DPoPBindEnforcerExecutor.Configuration config = new DPoPBindEnforcerExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(DPoPBindEnforcerExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation secureResponseTypeExecutor() {
        SecureResponseTypeExecutor.Configuration config = new SecureResponseTypeExecutor.Configuration();
        config.setAutoConfigure(true);
        return executor(SecureResponseTypeExecutorFactory.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation secureSigningAlgorithmExecutor() {
        // the executor falls back to its default algorithm when the configuration omits one
        return executor(SecureSigningAlgorithmExecutorFactory.PROVIDER_ID, new SecureSigningAlgorithmExecutor.Configuration());
    }

    private static ClientPolicyExecutorRepresentation secureCibaReqSigAlgorithmExecutor() {
        // the executor falls back to its default algorithm when the configuration omits one
        return executor(SecureCibaAuthenticationRequestSigningAlgorithmExecutorFactory.PROVIDER_ID, new SecureCibaAuthenticationRequestSigningAlgorithmExecutor.Configuration());
    }

    private static ClientPolicyExecutorRepresentation customMutatingExecutor(String mode) {
        CustomClientRepresentationMutatingExecutor.Configuration config = new CustomClientRepresentationMutatingExecutor.Configuration();
        config.setMode(mode);
        return executor(CustomClientRepresentationMutatingExecutor.PROVIDER_ID, config);
    }

    private static ClientPolicyExecutorRepresentation executor(String executorProviderId, Object configuration) {
        ClientPolicyExecutorRepresentation executor = new ClientPolicyExecutorRepresentation();
        executor.setExecutorProviderId(executorProviderId);
        executor.setConfiguration(RawJsonValue.of(JsonSerialization.mapper.convertValue(configuration, Object.class)));
        return executor;
    }

    private static OIDCClientRepresentation createClientRep() {
        return createClientRep(OIDCClientRepresentation.Flow.STANDARD);
    }

    private static OIDCClientRepresentation createClientRep(OIDCClientRepresentation.Flow... loginFlows) {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        rep.setLoginFlows(Set.of(loginFlows));
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        return rep;
    }

    private static OIDCClientRepresentation createConfidentialClientRep() {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(JWTClientAuthenticator.PROVIDER_ID);
        rep.setAuth(auth);
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.STANDARD));
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        return rep;
    }

    private void updateClientViaClassicApi(org.keycloak.representations.idm.ClientRepresentation rep) {
        adminClient.realm(getRealmName()).clients().get(getClientViaClassicApi().getId()).update(rep);
    }

    private void createClientViaV2(String description) throws Exception {
        OIDCClientRepresentation rep = createClientRep();
        rep.setDescription(description);
        try (var response = getClientsApi().createClient(rep)) {
            assertStatus(response, 201);
        }
    }

    /**
     * Seeds the client through the classic Admin REST API with full scope allowed, so that the
     * update tests prove that the policy's auto-configuration reaches a stored value that the v2
     * payload alone cannot express. The attributes are stored on the client as given.
     */
    private void seedClientViaClassicApi(Map<String, String> attributes, Consumer<org.keycloak.representations.idm.ClientRepresentation> customizer) {
        org.keycloak.representations.idm.ClientRepresentation rep = new org.keycloak.representations.idm.ClientRepresentation();
        rep.setClientId(CLIENT_ID);
        rep.setEnabled(true);
        rep.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        rep.setPublicClient(true);
        rep.setRedirectUris(List.of("http://localhost/callback"));
        rep.setFullScopeAllowed(true);
        rep.setAttributes(attributes);
        customizer.accept(rep);
        try (Response response = adminClient.realm(getRealmName()).clients().create(rep)) {
            assertEquals(201, response.getStatus());
        }
    }

    private org.keycloak.representations.idm.ClientRepresentation getClientViaClassicApi() {
        return adminClient.realm(getRealmName()).clients().findByClientId(CLIENT_ID).get(0);
    }

    private void assertStatus(Response response, int expected) {
        int statusCode = response.getStatus();
        String body = response.readEntity(String.class);
        assertEquals(expected, statusCode, "Expected " + expected + " but got " + statusCode + ": " + body);
    }

    private void revertToBuiltinProfiles() {
        try {
            ClientProfilesRepresentation emptyProfiles = new ClientProfilesRepresentation();
            emptyProfiles.setProfiles(List.of());
            adminClient.realm(getRealmName()).clientPoliciesProfilesResource().updateProfiles(emptyProfiles);
        } catch (Exception e) {
            // Ignore cleanup errors
        }
    }

    private void revertToBuiltinPolicies() {
        try {
            ClientPoliciesRepresentation emptyPolicies = new ClientPoliciesRepresentation();
            emptyPolicies.setPolicies(List.of());
            adminClient.realm(getRealmName()).clientPoliciesPoliciesResource().updatePolicies(emptyPolicies);
        } catch (Exception e) {
            // Ignore cleanup errors
        }
    }

    private void cleanupClient(String clientId) {
        try {
            try (var response = getClientsApi().client(clientId).deleteClient()) {
                // Nothing needed here.
            }
        } catch (Exception e) {
            // Ignore cleanup errors
        }
    }

    public static class AdminV2Config implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.CLIENT_ADMIN_API_V2, Profile.Feature.CLIENT_TYPES)
                    .dependency("org.keycloak.tests", "keycloak-tests-custom-providers");
        }
    }
}
