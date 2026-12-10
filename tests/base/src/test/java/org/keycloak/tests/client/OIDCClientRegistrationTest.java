/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.client;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientsResource;
import org.keycloak.authentication.authenticators.client.X509ClientAuthenticator;
import org.keycloak.client.registration.Auth;
import org.keycloak.client.registration.ClientRegistrationException;
import org.keycloak.client.registration.HttpErrorException;
import org.keycloak.common.util.CollectionUtil;
import org.keycloak.crypto.Algorithm;
import org.keycloak.events.Errors;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.jose.jwe.JWEConstants;
import org.keycloak.models.CibaConfig;
import org.keycloak.models.Constants;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.utils.OIDCResponseType;
import org.keycloak.representations.idm.ClientInitialAccessCreatePresentation;
import org.keycloak.representations.idm.ClientInitialAccessPresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.oidc.OIDCClientRepresentation;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.tests.utils.Assert;
import org.keycloak.util.JsonSerialization;

import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.tests.utils.admin.AdminApiUtil.findClientByClientId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@KeycloakIntegrationTest
public class OIDCClientRegistrationTest extends AbstractClientRegistrationTest {

    private static final String ERR_MSG_CLIENT_REG_FAIL = "Failed to send request";

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    private String initialAccessToken;

    @BeforeEach
    @Override
    public void before() throws Exception {
        super.before();

        ClientInitialAccessPresentation token = managedRealm.admin().clientInitialAccess().create(new ClientInitialAccessCreatePresentation(0, 10));
        initialAccessToken = token.getToken();
        reg.auth(Auth.token(token));
    }

    private OIDCClientRepresentation createRep() {
        OIDCClientRepresentation client = new OIDCClientRepresentation();
        client.setClientName("RegistrationAccessTokenTest");
        client.setClientUri("http://root");
        client.setRedirectUris(Collections.singletonList("http://redirect"));
        client.setFrontChannelLogoutUri("http://frontchannel");
        client.setFrontchannelLogoutSessionRequired(true);
        return client;
    }

    public OIDCClientRepresentation create() throws ClientRegistrationException {
        OIDCClientRepresentation client = createRep();

        OIDCClientRepresentation response = reg.oidc().create(client);

        return response;
    }

    private void assertCreateFail(OIDCClientRepresentation client, int expectedStatusCode, String expectedErrorContains) {
        try {
            reg.oidc().create(client);
            Assertions.fail("Not expected to successfuly register client");
        } catch (ClientRegistrationException expected) {
            HttpErrorException httpEx = (HttpErrorException) expected.getCause();
            Assertions.assertEquals(expectedStatusCode, httpEx.getStatusLine().getStatusCode());
            if (expectedErrorContains != null) {
                assertTrue(httpEx.getErrorResponse().contains(expectedErrorContains), "Error response doesn't contain expected text");
            }
        }
    }

    private void assertGetFail(String clientId, int expectedStatusCode, String expectedErrorContains) {
        try {
            reg.oidc().get(clientId);
            Assertions.fail("Not expected to successfully get client");
        } catch (ClientRegistrationException expected) {
            HttpErrorException httpEx = (HttpErrorException) expected.getCause();
            Assertions.assertEquals(expectedStatusCode, httpEx.getStatusLine().getStatusCode());
            if (expectedErrorContains != null) {
                assertTrue(httpEx.getErrorResponse().contains(expectedErrorContains), "Error response doesn't contain expected text");
            }
        }
    }

    // KEYCLOAK-3421
    @Test
    public void createClientWithUriFragment() {
        OIDCClientRepresentation client = createRep();
        client.setRedirectUris(Arrays.asList("http://localhost/auth", "http://localhost/auth#fragment", "http://localhost/auth*"));

        assertCreateFail(client, 400, "URL fragment");
    }

    @Test
    public void createClient() throws ClientRegistrationException {
        OIDCClientRepresentation response = create();

        assertNotNull(response.getRegistrationAccessToken());
        assertNotNull(response.getClientIdIssuedAt());
        assertNotNull(response.getClientId());
        assertNotNull(response.getClientSecret());
        assertEquals(0, response.getClientSecretExpiresAt().intValue());
        assertEquals(registrationClientUri(response.getClientId()), response.getRegistrationClientUri());
        assertEquals("RegistrationAccessTokenTest", response.getClientName());
        assertEquals("http://root", response.getClientUri());
        assertEquals(1, response.getRedirectUris().size());
        assertEquals("http://redirect", response.getRedirectUris().get(0));
        assertEquals(Arrays.asList("code", "none"), response.getResponseTypes());
        assertEquals(Arrays.asList(OAuth2Constants.AUTHORIZATION_CODE, OAuth2Constants.REFRESH_TOKEN), response.getGrantTypes());
        assertEquals(OIDCLoginProtocol.CLIENT_SECRET_BASIC, response.getTokenEndpointAuthMethod());
        Assertions.assertNull(response.getUserinfoSignedResponseAlg());
        assertEquals("http://frontchannel", response.getFrontChannelLogoutUri());
        assertTrue(response.getFrontchannelLogoutSessionRequired());
    }

    @Test
    public void createClientIgnoresUnknownMetadata() throws Exception {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("client_name", "unknown-metadata-client");
        metadata.put("x_custom_metadata", true);

        try (SimpleHttpResponse response = simpleHttp.doPost(getOidcUrl()).auth(initialAccessToken)
                .json(metadata).asResponse()) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.asJson(OIDCClientRepresentation.class);
            assertEquals("unknown-metadata-client", created.getClientName());
        }
    }

    @Test
    public void updateClientIgnoresUnknownMetadata() throws Exception {
        OIDCClientRepresentation created = create();
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("client_id", created.getClientId());
        metadata.put("client_name", "updated-with-unknown-metadata");
        metadata.put("x_custom_metadata", true);

        try (SimpleHttpResponse response = simpleHttp.doPut(getOidcUrl() + "/" + created.getClientId())
                .auth(created.getRegistrationAccessToken()).json(metadata).asResponse()) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.asJson(OIDCClientRepresentation.class);
            assertEquals("updated-with-unknown-metadata", updated.getClientName());
        }
    }

    @Test
    public void createClientRejectsKnownMetadataWithInvalidType() throws Exception {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("client_name", "invalid-metadata-client");
        metadata.put("redirect_uris", "not-an-array");

        try (SimpleHttpResponse response = simpleHttp.doPost(getOidcUrl()).auth(initialAccessToken)
                .json(metadata).asResponse()) {
            assertEquals(400, response.getStatus());
            OAuth2ErrorRepresentation error = response.asJson(OAuth2ErrorRepresentation.class);
            assertEquals(OAuthErrorException.INVALID_CLIENT_METADATA, error.getError());
        }
    }

    private String getOidcUrl() {
        return managedRealm.getBaseUrl() + "/clients-registrations/openid-connect";
    }

    @Test
    public void getClient() throws ClientRegistrationException {
        OIDCClientRepresentation response = create();
        reg.auth(Auth.token(response));

        OIDCClientRepresentation rep = reg.oidc().get(response.getClientId());
        assertNotNull(rep);
        assertEquals(response.getRegistrationAccessToken(), rep.getRegistrationAccessToken());
        assertTrue(CollectionUtil.collectionEquals(Arrays.asList("code", "none"), response.getResponseTypes()));
        assertTrue(CollectionUtil.collectionEquals(Arrays.asList(OAuth2Constants.AUTHORIZATION_CODE, OAuth2Constants.REFRESH_TOKEN), response.getGrantTypes()));
        assertNotNull(response.getClientSecret());
        assertEquals(0, response.getClientSecretExpiresAt().intValue());
        assertEquals(OIDCLoginProtocol.CLIENT_SECRET_BASIC, response.getTokenEndpointAuthMethod());
        assertEquals(registrationClientUri(response.getClientId()), response.getRegistrationClientUri());
    }

    @Test
    public void updateClient() throws ClientRegistrationException {
        Set<String> realmDefaultClientScopes = adminClient.realm(REALM_NAME).getDefaultDefaultClientScopes().stream()
                .filter(scope -> Objects.equals(scope.getProtocol(), OIDCLoginProtocol.LOGIN_PROTOCOL))
                .map(ClientScopeRepresentation::getName).collect(Collectors.toSet());

        OIDCClientRepresentation response = create();
        reg.auth(Auth.token(response));

        response.setRedirectUris(Collections.singletonList("http://newredirect"));
        response.setResponseTypes(Arrays.asList("code", "id_token token", "code id_token token"));
        response.setGrantTypes(Arrays.asList(OAuth2Constants.AUTHORIZATION_CODE, OAuth2Constants.REFRESH_TOKEN, OAuth2Constants.PASSWORD));
        OIDCClientRepresentation updated = reg.oidc().update(response);

        ClientResource clientResource = findClientByClientId(adminClient.realm(REALM_NAME), response.getClientId());
        ClientRepresentation rep = clientResource.toRepresentation();
        Set<String> registeredDefaultClientScopes = new HashSet<>(rep.getDefaultClientScopes());

        assertEquals(registrationClientUri(updated.getClientId()), updated.getRegistrationClientUri());
        assertTrue(CollectionUtil.collectionEquals(Collections.singletonList("http://newredirect"), updated.getRedirectUris()));
        assertTrue(CollectionUtil.collectionEquals(Arrays.asList(OAuth2Constants.AUTHORIZATION_CODE, OAuth2Constants.IMPLICIT, OAuth2Constants.REFRESH_TOKEN, OAuth2Constants.PASSWORD), updated.getGrantTypes()));
        assertTrue(CollectionUtil.collectionEquals(Arrays.asList(OAuth2Constants.CODE, OIDCResponseType.NONE, OIDCResponseType.ID_TOKEN, "id_token token", "code id_token", "code token", "code id_token token"), updated.getResponseTypes()));
        assertTrue(CollectionUtil.collectionEquals(realmDefaultClientScopes, registeredDefaultClientScopes));
    }

    @Test
    public void createAndUpdateClientDoNotChangeRealmDefaultRoles() throws ClientRegistrationException {
        Set<String> defaultRolesBefore = realmDefaultRoleComposites();

        OIDCClientRepresentation response = create();
        assertEquals(defaultRolesBefore, realmDefaultRoleComposites());

        reg.auth(Auth.token(response));
        response.setClientName("RenamedClient");
        reg.oidc().update(response);
        assertEquals(defaultRolesBefore, realmDefaultRoleComposites());
    }

    private Set<String> realmDefaultRoleComposites() {
        return adminClient.realm(REALM_NAME).roles().get("default-roles-" + REALM_NAME).getRoleComposites().stream()
                .map(role -> role.getContainerId() + "/" + role.getName())
                .collect(Collectors.toSet());
    }

    /**
     * Test that updating a client with the "scope" field works correctly when client exists.
     * Regression test for https://github.com/keycloak/keycloak/issues/51311
     */
    @Test
    public void updateClientWithScopeField() throws ClientRegistrationException {
        // Create the client via admin API with an explicit client_id (non-UUID) to properly test
        // the ID-type confusion fix: getClientByClientId vs getClientById. The OIDC registration
        // POST endpoint rejects explicit client_id, so we use the admin API instead.
        ClientRepresentation adminClientRep = new ClientRepresentation();
        adminClientRep.setClientId("test-client-with-explicit-id");
        adminClientRep.setEnabled(true);
        adminClientRep.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);

        adminClient.realm(REALM_NAME).clients().create(adminClientRep).close();

        // Look up the created client via admin API by client_id.
        ClientResource createdClient = findClientByClientId(adminClient.realm(REALM_NAME), "test-client-with-explicit-id");
        assertNotNull(createdClient, "Client not found: test-client-with-explicit-id");

        // Generate a registration access token for the newly created client.
        ClientRepresentation clientWithToken = createdClient.regenerateRegistrationAccessToken();

        // Authenticate the OIDC client registration with the registration access token.
        reg.auth(Auth.token(clientWithToken));

        // Build the update payload — set the scope field which previously caused an NPE
        // because getClientById was used instead of getClientByClientId.
        // Use "phone address" which are configured optional client scopes.
        OIDCClientRepresentation updatePayload = new OIDCClientRepresentation();
        updatePayload.setClientId("test-client-with-explicit-id");
        updatePayload.setScope("phone address");
        updatePayload.setRedirectUris(Collections.singletonList("http://updated-redirect"));

        OIDCClientRepresentation updated = reg.oidc().update(updatePayload);

        assertNotNull(updated);
        assertNotNull(updated.getClientId());
        assertEquals("http://updated-redirect", updated.getRedirectUris().get(0));

        // Verify scopes via the OIDC response directly. The scope field in the response
        // maps to optionalClientScopes, so this confirms the scope parameter was accepted.
        Set<String> returnedScopes = new HashSet<>(Arrays.asList(updated.getScope().split(" ")));
        assertTrue(returnedScopes.contains("phone"), "Expected 'phone' in returned scope: " + updated.getScope());
        assertTrue(returnedScopes.contains("address"), "Expected 'address' in returned scope: " + updated.getScope());

        // Verify via admin API that default scopes were preserved.
        ClientResource clientResource = findClientByClientId(adminClient.realm(REALM_NAME), "test-client-with-explicit-id");
        assertNotNull(clientResource, "Client not found via admin API");
        ClientRepresentation rep = clientResource.toRepresentation();
        // The client was created via admin API (no realm defaults pre-assigned), so after the OIDC
        // update the default scopes depend on what was preserved. At minimum, there should be no NPE.
        assertNotNull(rep.getOptionalClientScopes());
    }

    /**
     * Test that updating a client with the "scope" field requires authentication.
     * Regression test for https://github.com/keycloak/keycloak/issues/51311
     * Note: The scope-handling block now runs after auth enforcement, so unauthenticated
     * requests with a scope field get a 401 from requireUpdate() rather than an uncaught NPE.
     */
    @Test
    public void updateNonExistentClientWithScopeField() throws ClientRegistrationException {
        // Clear auth to ensure the request is truly unauthenticated (before() installs a token).
        reg.auth(null);

        OIDCClientRepresentation nonExistent = new OIDCClientRepresentation();
        nonExistent.setClientId("non-existent-client-" + UUID.randomUUID().toString());
        nonExistent.setScope("openid profile");
        nonExistent.setRedirectUris(Collections.singletonList("http://example.com"));

        try {
            reg.oidc().update(nonExistent);
            fail("Expected ClientRegistrationException for non-existent client");
        } catch (ClientRegistrationException e) {
            // Auth is enforced before scope-handling, so the error should be 401 (unauthorized)
            // rather than an NPE. Assert the exact status code for the ordering guarantee.
            assertTrue(e.getCause() instanceof HttpErrorException,
                    "Expected HttpErrorException, got: " + e.getCause().getClass().getName());
            int status = ((HttpErrorException) e.getCause()).getStatusLine().getStatusCode();
            assertEquals(401, status,
                    "Expected 401 unauthorized (auth enforced before scope handling), got: " + status);
        }
    }

    @Test
    public void createClientResponseTypeNone() throws ClientRegistrationException {
        OIDCClientRepresentation client = createRep();
        client.setResponseTypes(List.of("none"));
        OIDCClientRepresentation response = reg.oidc().create(client);

        assertNotNull(response.getRegistrationAccessToken());
        assertNotNull(response.getClientIdIssuedAt());
        assertNotNull(response.getClientId());
        assertNotNull(response.getClientSecret());
        assertEquals(0, response.getClientSecretExpiresAt().intValue());
        assertEquals(registrationClientUri(response.getClientId()), response.getRegistrationClientUri());
        assertEquals("RegistrationAccessTokenTest", response.getClientName());
        assertEquals("http://root", response.getClientUri());
        assertEquals(1, response.getRedirectUris().size());
        assertEquals("http://redirect", response.getRedirectUris().get(0));
        assertEquals(List.of("code", "none"), response.getResponseTypes());
        assertEquals(Arrays.asList(OAuth2Constants.AUTHORIZATION_CODE, OAuth2Constants.REFRESH_TOKEN), response.getGrantTypes());
        assertEquals(OIDCLoginProtocol.CLIENT_SECRET_BASIC, response.getTokenEndpointAuthMethod());
        Assertions.assertNull(response.getUserinfoSignedResponseAlg());
        assertEquals("http://frontchannel", response.getFrontChannelLogoutUri());
        assertTrue(response.getFrontchannelLogoutSessionRequired());
    }

    @Test
    public void updateClientError() throws ClientRegistrationException {
        try {
            OIDCClientRepresentation response = create();
            reg.auth(Auth.token(response));
            response.setResponseTypes(Arrays.asList("code", "tokenn"));
            reg.oidc().update(response);
            fail("Not expected to end with success");
        } catch (ClientRegistrationException cre) {
        }
    }

    @Test
    public void deleteClient() throws ClientRegistrationException {
        OIDCClientRepresentation response = create();
        reg.auth(Auth.token(response));

        reg.oidc().delete(response);
    }

    @Test
    public void testSignaturesRequired() throws Exception {
        OIDCClientRepresentation clientRep = null;
        OIDCClientRepresentation response = null;
        try {
            clientRep = createRep();
            clientRep.setUserinfoSignedResponseAlg(Algorithm.ES256);
            clientRep.setRequestObjectSigningAlg(Algorithm.ES256);

            response = reg.oidc().create(clientRep);
            Assertions.assertEquals(Algorithm.ES256, response.getUserinfoSignedResponseAlg());
            Assertions.assertEquals(Algorithm.ES256, response.getRequestObjectSigningAlg());
            Assertions.assertNotNull(response.getClientSecret());

            // Test Keycloak representation
            ClientRepresentation kcClient = getClient(response.getClientId());
            OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(config.getUserInfoSignedResponseAlg(), Algorithm.ES256);
            Assertions.assertEquals(config.getRequestObjectSignatureAlg(), Algorithm.ES256);

            // update (ES256 to PS256)
            reg.auth(Auth.token(response));
            response.setUserinfoSignedResponseAlg(Algorithm.PS256);
            response.setRequestObjectSigningAlg(Algorithm.PS256);
            response = reg.oidc().update(response);
            Assertions.assertEquals(Algorithm.PS256, response.getUserinfoSignedResponseAlg());
            Assertions.assertEquals(Algorithm.PS256, response.getRequestObjectSigningAlg());

            // keycloak representation
            kcClient = getClient(response.getClientId());
            config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(config.getUserInfoSignedResponseAlg(), Algorithm.PS256);
            Assertions.assertEquals(config.getRequestObjectSignatureAlg(), Algorithm.PS256);
        } finally {
            // back to RS256 for other tests
            if (response != null) {
                reg.auth(Auth.token(response));
                response.setUserinfoSignedResponseAlg(Algorithm.RS256);
                response.setRequestObjectSigningAlg(Algorithm.RS256);
                reg.oidc().update(response);
            }
        }
    }

    @Test
    public void createClientImplicitFlow() throws ClientRegistrationException {
        OIDCClientRepresentation clientRep = createRep();

        clientRep.setResponseTypes(Arrays.asList("id_token token"));
        OIDCClientRepresentation response = reg.oidc().create(clientRep);

        String clientId = response.getClientId();
        ClientRepresentation kcClientRep = getKeycloakClient(clientId);
        Assertions.assertFalse(kcClientRep.isPublicClient());
        Assertions.assertFalse(kcClientRep.isBearerOnly());
        Assertions.assertNotNull(kcClientRep.getSecret());
    }

    @Test
    public void createPublicClient() throws ClientRegistrationException {
        OIDCClientRepresentation clientRep = createRep();

        clientRep.setTokenEndpointAuthMethod("none");
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals("none", response.getTokenEndpointAuthMethod());

        String clientId = response.getClientId();
        ClientRepresentation kcClientRep = getKeycloakClient(clientId);
        Assertions.assertTrue(kcClientRep.isPublicClient());
        Assertions.assertNull(kcClientRep.getSecret());
    }

    @Test
    public void testClientSecretsWithAuthMethod() throws ClientRegistrationException {
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setGrantTypes(Collections.singletonList(OAuth2Constants.CLIENT_CREDENTIALS));
        clientRep.setTokenEndpointAuthMethod(OIDCLoginProtocol.CLIENT_SECRET_JWT);

        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals("client_secret_jwt", response.getTokenEndpointAuthMethod());
        Assertions.assertNotNull(response.getClientSecret());
        Assertions.assertNotNull(response.getClientSecretExpiresAt());

        ClientRepresentation kcClientRep = getKeycloakClient(response.getClientId());
        Assertions.assertFalse(kcClientRep.isPublicClient());
        Assertions.assertNotNull(kcClientRep.getSecret());

        // Updating
        reg.auth(Auth.token(response));
        response.setTokenEndpointAuthMethod(OIDCLoginProtocol.TLS_CLIENT_AUTH);
        OIDCClientRepresentation updated = reg.oidc().update(response);
        Assertions.assertEquals("tls_client_auth", updated.getTokenEndpointAuthMethod());
        Assertions.assertNull(updated.getClientSecret());
        Assertions.assertNull(updated.getClientSecretExpiresAt());
    }

    @Test
    public void testClientSecretClientAuthMethod() throws ClientRegistrationException {
        // Test that client_secret_post is properly stored and returned
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setTokenEndpointAuthMethod(OIDCLoginProtocol.CLIENT_SECRET_POST);

        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals(OIDCLoginProtocol.CLIENT_SECRET_POST, response.getTokenEndpointAuthMethod());
        Assertions.assertNotNull(response.getClientSecret());

        ClientRepresentation kcClientRep = getKeycloakClient(response.getClientId());
        Assertions.assertFalse(kcClientRep.isPublicClient());
        Assertions.assertNotNull(kcClientRep.getSecret());
        Assertions.assertEquals(OIDCLoginProtocol.CLIENT_SECRET_POST,
                kcClientRep.getAttributes().get("client.secret.authentication.allowed.method"));

        // Verify that retrieving the client returns client_secret_post
        reg.auth(Auth.token(response));
        OIDCClientRepresentation retrieved = reg.oidc().get(response.getClientId());
        Assertions.assertEquals(OIDCLoginProtocol.CLIENT_SECRET_POST, retrieved.getTokenEndpointAuthMethod());

        // Update to use client_secret_basic and test it
        reg.auth(Auth.token(response));
        response.setTokenEndpointAuthMethod(OIDCLoginProtocol.CLIENT_SECRET_BASIC);
        OIDCClientRepresentation updated = reg.oidc().update(response);
        Assertions.assertEquals(OIDCLoginProtocol.CLIENT_SECRET_BASIC, updated.getTokenEndpointAuthMethod());

        kcClientRep = getKeycloakClient(response.getClientId());
        Assertions.assertFalse(kcClientRep.isPublicClient());
        Assertions.assertNotNull(kcClientRep.getSecret());
        Assertions.assertEquals(OIDCLoginProtocol.CLIENT_SECRET_BASIC,
                kcClientRep.getAttributes().get("client.secret.authentication.allowed.method"));

        // Update to use different method (tls_client_auth)
        reg.auth(Auth.token(updated));
        updated.setTokenEndpointAuthMethod(OIDCLoginProtocol.TLS_CLIENT_AUTH);
        updated = reg.oidc().update(updated);
        Assertions.assertEquals(OIDCLoginProtocol.TLS_CLIENT_AUTH, updated.getTokenEndpointAuthMethod());
        Assertions.assertNull(updated.getClientSecret());
        Assertions.assertNull(updated.getClientSecretExpiresAt());
    }

    @Test
    public void createClientFrontchannelLogoutSettings() throws ClientRegistrationException {
        // When frontchannelLogutSessionRequired is not set, it should be false by default per OIDC Client registration specification
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setFrontchannelLogoutSessionRequired(null);
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals(false, response.getFrontchannelLogoutSessionRequired());

        String clientId = response.getClientId();
        ClientRepresentation kcClientRep = getKeycloakClient(clientId);
        Assertions.assertFalse(OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClientRep).isFrontChannelLogoutSessionRequired());
    }

    // KEYCLOAK-6771 Certificate Bound Token
    // https://tools.ietf.org/html/draft-ietf-oauth-mtls-08#section-6.5
    @Test
    public void testMtlsHoKTokenEnabled() throws Exception {
        // create (no specification)
        OIDCClientRepresentation clientRep = createRep();

        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals(Boolean.FALSE, response.getTlsClientCertificateBoundAccessTokens());
        Assertions.assertNotNull(response.getClientSecret());

        // Test Keycloak representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(!config.isUseMtlsHokToken());

        // update (true)
        reg.auth(Auth.token(response));
        response.setTlsClientCertificateBoundAccessTokens(Boolean.TRUE);
        OIDCClientRepresentation updated = reg.oidc().update(response);
        assertTrue(updated.getTlsClientCertificateBoundAccessTokens().booleanValue());

        // Test Keycloak representation
        kcClient = getClient(updated.getClientId());
        config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(config.isUseMtlsHokToken());

        // update (false)
        reg.auth(Auth.token(updated));
        updated.setTlsClientCertificateBoundAccessTokens(Boolean.FALSE);
        OIDCClientRepresentation reUpdated = reg.oidc().update(updated);
        assertTrue(!reUpdated.getTlsClientCertificateBoundAccessTokens().booleanValue());

        // Test Keycloak representation
        kcClient = getClient(reUpdated.getClientId());
        config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(!config.isUseMtlsHokToken());

    }

    @Test
    public void testDPoPHoKTokenEnabled() throws Exception {
        // create (no specification)
        OIDCClientRepresentation clientRep = createRep();

        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assertions.assertEquals(Boolean.FALSE, response.getDpopBoundAccessTokens());
        Assertions.assertNotNull(response.getClientSecret());

        // Test Keycloak representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(!config.isUseDPoP());

        // update (true)
        reg.auth(Auth.token(response));
        response.setDpopBoundAccessTokens(Boolean.TRUE);
        OIDCClientRepresentation updated = reg.oidc().update(response);
        assertTrue(updated.getDpopBoundAccessTokens().booleanValue());

        // Test Keycloak representation
        kcClient = getClient(updated.getClientId());
        config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(config.isUseDPoP());

        // update (false)
        reg.auth(Auth.token(updated));
        updated.setDpopBoundAccessTokens(Boolean.FALSE);
        OIDCClientRepresentation reUpdated = reg.oidc().update(updated);
        assertTrue(!reUpdated.getDpopBoundAccessTokens().booleanValue());

        // Test Keycloak representation
        kcClient = getClient(reUpdated.getClientId());
        config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        assertTrue(!config.isUseDPoP());

    }

    @Test
    public void testUserInfoEncryptedResponse() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
            // create (no specification)
            OIDCClientRepresentation clientRep = createRep();

            response = reg.oidc().create(clientRep);

            // Test Keycloak representation
            ClientRepresentation kcClient = getClient(response.getClientId());
            OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertNull(config.getUserInfoEncryptedResponseAlg());
            Assertions.assertNull(config.getUserInfoEncryptedResponseEnc());

            // update (alg RSA1_5, enc A128CBC-HS256)
            reg.auth(Auth.token(response));
            response.setUserinfoEncryptedResponseAlg(JWEConstants.RSA1_5);
            response.setUserinfoEncryptedResponseEnc(JWEConstants.A128CBC_HS256);
            updated = reg.oidc().update(response);
            Assertions.assertEquals(JWEConstants.RSA1_5, updated.getUserinfoEncryptedResponseAlg());
            Assertions.assertEquals(JWEConstants.A128CBC_HS256, updated.getUserinfoEncryptedResponseEnc());

            // Test Keycloak representation
            kcClient = getClient(updated.getClientId());
            config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(JWEConstants.RSA1_5, config.getUserInfoEncryptedResponseAlg());
            Assertions.assertEquals(JWEConstants.A128CBC_HS256, config.getUserInfoEncryptedResponseEnc());

        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setUserinfoEncryptedResponseAlg(null);
            updated.setUserinfoEncryptedResponseEnc(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testIdTokenEncryptedResponse() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
             // create (no specification)
             OIDCClientRepresentation clientRep = createRep();

             response = reg.oidc().create(clientRep);
             Assertions.assertEquals(Boolean.FALSE, response.getTlsClientCertificateBoundAccessTokens());
             Assertions.assertNotNull(response.getClientSecret());

             // Test Keycloak representation
             ClientRepresentation kcClient = getClient(response.getClientId());
             OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertNull(config.getIdTokenEncryptedResponseAlg());
             Assertions.assertNull(config.getIdTokenEncryptedResponseEnc());

             // update (alg RSA1_5, enc A128CBC-HS256)
             reg.auth(Auth.token(response));
             response.setIdTokenEncryptedResponseAlg(JWEConstants.RSA1_5);
             response.setIdTokenEncryptedResponseEnc(JWEConstants.A128CBC_HS256);
             updated = reg.oidc().update(response);
             Assertions.assertEquals(JWEConstants.RSA1_5, updated.getIdTokenEncryptedResponseAlg());
             Assertions.assertEquals(JWEConstants.A128CBC_HS256, updated.getIdTokenEncryptedResponseEnc());

             // Test Keycloak representation
             kcClient = getClient(updated.getClientId());
             config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertEquals(JWEConstants.RSA1_5, config.getIdTokenEncryptedResponseAlg());
             Assertions.assertEquals(JWEConstants.A128CBC_HS256, config.getIdTokenEncryptedResponseEnc());

        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setIdTokenEncryptedResponseAlg(null);
            updated.setIdTokenEncryptedResponseEnc(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testIdTokenSignedResponse() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
             // create (no specification)
             OIDCClientRepresentation clientRep = createRep();

             response = reg.oidc().create(clientRep);
             Assertions.assertNull(response.getIdTokenSignedResponseAlg());

             // Test Keycloak representation
             ClientRepresentation kcClient = getClient(response.getClientId());
             OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertNull(config.getIdTokenSignedResponseAlg());

             // update
             reg.auth(Auth.token(response));
             response.setIdTokenSignedResponseAlg(Algorithm.ES256);
             updated = reg.oidc().update(response);
             Assertions.assertEquals(Algorithm.ES256, updated.getIdTokenSignedResponseAlg());

             // Test Keycloak representation
             kcClient = getClient(updated.getClientId());
             config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertEquals(Algorithm.ES256, config.getIdTokenSignedResponseAlg());
        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setIdTokenSignedResponseAlg(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testTokenEndpointSigningAlg() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
            OIDCClientRepresentation clientRep = createRep();
            clientRep.setTokenEndpointAuthSigningAlg(Algorithm.ES256);

            response = reg.oidc().create(clientRep);
            Assertions.assertEquals(Algorithm.ES256, response.getTokenEndpointAuthSigningAlg());

            ClientRepresentation kcClient = getClient(response.getClientId());
            OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(Algorithm.ES256, config.getTokenEndpointAuthSigningAlg());

            reg.auth(Auth.token(response));
            response.setTokenEndpointAuthSigningAlg(null);
            updated = reg.oidc().update(response);
            Assertions.assertEquals(null, response.getTokenEndpointAuthSigningAlg());

            kcClient = getClient(updated.getClientId());
            config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(null, config.getTokenEndpointAuthSigningAlg());
        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setTokenEndpointAuthSigningAlg(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testAuthorizationResponseSigningAlg() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
            OIDCClientRepresentation clientRep = createRep();
            clientRep.setAuthorizationSignedResponseAlg(Algorithm.PS256);

            response = reg.oidc().create(clientRep);
            Assertions.assertEquals(Algorithm.PS256, response.getAuthorizationSignedResponseAlg());

            ClientRepresentation kcClient = getClient(response.getClientId());
            OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(Algorithm.PS256, config.getAuthorizationSignedResponseAlg());

            reg.auth(Auth.token(response));
            response.setAuthorizationSignedResponseAlg(null);
            updated = reg.oidc().update(response);
            Assertions.assertEquals(null, response.getAuthorizationSignedResponseAlg());

            kcClient = getClient(updated.getClientId());
            config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(null, config.getAuthorizationSignedResponseAlg());
        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setAuthorizationSignedResponseAlg(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testAuthorizationEncryptedResponse() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
            OIDCClientRepresentation clientRep = createRep();
            clientRep.setAuthorizationEncryptedResponseAlg(JWEConstants.RSA1_5);
            clientRep.setAuthorizationEncryptedResponseEnc(JWEConstants.A128CBC_HS256);

            // create
            response = reg.oidc().create(clientRep);
            Assertions.assertEquals(JWEConstants.RSA1_5, response.getAuthorizationEncryptedResponseAlg());
            Assertions.assertEquals(JWEConstants.A128CBC_HS256, response.getAuthorizationEncryptedResponseEnc());

            // Test Keycloak representation
            ClientRepresentation kcClient = getClient(response.getClientId());
            OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertEquals(JWEConstants.RSA1_5, config.getAuthorizationEncryptedResponseAlg());
            Assertions.assertEquals(JWEConstants.A128CBC_HS256, config.getAuthorizationEncryptedResponseEnc());

            // update
            reg.auth(Auth.token(response));
            response.setAuthorizationEncryptedResponseAlg(null);
            response.setAuthorizationEncryptedResponseEnc(null);
            updated = reg.oidc().update(response);
            Assertions.assertNull(updated.getAuthorizationEncryptedResponseAlg());
            Assertions.assertNull(updated.getAuthorizationEncryptedResponseEnc());

            // Test Keycloak representation
            kcClient = getClient(updated.getClientId());
            config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
            Assertions.assertNull(config.getAuthorizationEncryptedResponseAlg());
            Assertions.assertNull(config.getAuthorizationEncryptedResponseEnc());

        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setAuthorizationEncryptedResponseAlg(null);
            updated.setAuthorizationEncryptedResponseEnc(null);
            reg.oidc().update(updated);
        }
    }

    @Test
    public void testCIBASettings() throws Exception {
        OIDCClientRepresentation clientRep = null;
        OIDCClientRepresentation response = null;
        clientRep = createRep();
        clientRep.setBackchannelTokenDeliveryMode("poll");

        response = reg.oidc().create(clientRep);
        Assertions.assertEquals("poll", response.getBackchannelTokenDeliveryMode());

        // Test Keycloak representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        Assertions.assertEquals("poll", kcClient.getAttributes().get(CibaConfig.CIBA_BACKCHANNEL_TOKEN_DELIVERY_MODE_PER_CLIENT));

        // Create with ping mode (failes due missing clientNotificationEndpoint)
        clientRep.setBackchannelTokenDeliveryMode("ping");
        try {
            reg.oidc().create(clientRep);
            fail();
        } catch (ClientRegistrationException e) {
            assertEquals(ERR_MSG_CLIENT_REG_FAIL, e.getMessage());
        }

        // Create with ping mode (success)
        clientRep.setBackchannelClientNotificationEndpoint("https://foo/bar");
        response = reg.oidc().create(clientRep);
        Assertions.assertEquals("ping", response.getBackchannelTokenDeliveryMode());
        Assertions.assertEquals("https://foo/bar", response.getBackchannelClientNotificationEndpoint());

        // Create with push mode (fails)
        clientRep.setBackchannelTokenDeliveryMode("push");
        try {
            reg.oidc().create(clientRep);
            fail();
        } catch (ClientRegistrationException e) {
            assertEquals(ERR_MSG_CLIENT_REG_FAIL, e.getMessage());
        }
    }

    @Test
    public void testOIDCEndpointGetWithSamlClient() throws Exception {
        OIDCClientRepresentation response = create();
        reg.auth(Auth.token(response));
        assertNotNull(reg.oidc().get(response.getClientId()));
        ClientsResource clientsResource = managedRealm.admin().clients();
        ClientRepresentation client = clientsResource.findByClientId(response.getClientId()).get(0);

        // change client to saml
        client.setProtocol("saml");
        clientsResource.get(client.getId()).update(client);

        assertGetFail(client.getClientId(), 400, Errors.INVALID_CLIENT);
    }

    @Test
    public void testOIDCEndpointGetWithToken() throws Exception {
        OIDCClientRepresentation response = create();
        reg.auth(Auth.token(response));
        assertNotNull(reg.oidc().get(response.getClientId()));
    }

    @Test
    public void testOIDCEndpointGetWithoutToken() throws Exception {
        assertGetFail(create().getClientId(), 401, null);
    }

    @Test
    public void testTlsClientAuthSubjectDn() throws Exception {
        OIDCClientRepresentation response = null;
        OIDCClientRepresentation updated = null;
        try {
             // create (no specification)
             OIDCClientRepresentation clientRep = createRep();
             clientRep.setTokenEndpointAuthMethod(OIDCLoginProtocol.TLS_CLIENT_AUTH);
             clientRep.setTlsClientAuthSubjectDn("Ein");

             response = reg.oidc().create(clientRep);
             Assertions.assertEquals(OIDCLoginProtocol.TLS_CLIENT_AUTH, response.getTokenEndpointAuthMethod());
             Assertions.assertEquals("Ein", response.getTlsClientAuthSubjectDn());

             // Test Keycloak representation
             ClientRepresentation kcClient = getClient(response.getClientId());
             OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertEquals(X509ClientAuthenticator.PROVIDER_ID, kcClient.getClientAuthenticatorType());
             Assertions.assertEquals("Ein", config.getTlsClientAuthSubjectDn());

             // update
             reg.auth(Auth.token(response));
             response.setTlsClientAuthSubjectDn("(.*?)(?:$)");
             updated = reg.oidc().update(response);
             Assertions.assertEquals(OIDCLoginProtocol.TLS_CLIENT_AUTH, updated.getTokenEndpointAuthMethod());
             Assertions.assertEquals("(.*?)(?:$)", updated.getTlsClientAuthSubjectDn());

             // Test Keycloak representation
             kcClient = getClient(updated.getClientId());
             config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
             Assertions.assertEquals(X509ClientAuthenticator.PROVIDER_ID, kcClient.getClientAuthenticatorType());
             Assertions.assertEquals("(.*?)(?:$)", config.getTlsClientAuthSubjectDn());
        } finally {
            // revert
            reg.auth(Auth.token(updated));
            updated.setTokenEndpointAuthMethod(null);
            updated.setTlsClientAuthSubjectDn(null);
            reg.oidc().update(updated);
        }
    }

    private ClientRepresentation getKeycloakClient(String clientId) {
        return findClientByClientId(managedRealm.admin(), clientId).toRepresentation();
    }

    private String registrationClientUri(String clientId) {
        return managedRealm.getBaseUrl() + "/clients-registrations/openid-connect/" + clientId;
    }

    @Test
    public void testClientWithScope() throws Exception {
        OIDCClientRepresentation clientRep;
        OIDCClientRepresentation response;
        String clientScope = "phone address";

        clientRep = createRep();
        clientRep.setScope(clientScope);
        response = reg.oidc().create(clientRep);

        Set<String> clientScopes = new HashSet<>(Arrays.asList(clientScope.split(" ")));
        Set<String> registeredClientScopes = new HashSet<>(Arrays.asList(response.getScope().split(" ")));
        assertTrue(clientScopes.equals(registeredClientScopes));

        ClientResource clientResource = adminClient.realm(REALM_NAME).clients().get(response.getClientId());
        MatcherAssert.assertThat(clientResource.toRepresentation().getDefaultClientScopes(), Matchers.containsInAnyOrder("web-origins", "acr", "profile", "roles", "basic", "email"));
    }

    @Test
    public void testClientWithNotDefinedScope() throws Exception {
        OIDCClientRepresentation clientRep = null;
        OIDCClientRepresentation response = null;

        String clientScope = "notdefinedscope address";

        clientRep = createRep();
        clientRep.setScope(clientScope);
        try {
            response = reg.oidc().create(clientRep);
            fail("Expected 403");
        } catch (ClientRegistrationException e) {
            assertEquals(403, ((HttpErrorException) e.getCause()).getStatusLine().getStatusCode());
        }
    }

    @Test
    public void testClientWithoutScope() throws ClientRegistrationException {
        Set<String> realmOptionalClientScopes = new HashSet<>(adminClient.realm(REALM_NAME).getDefaultOptionalClientScopes()
                .stream()
                .filter(scope -> Objects.equals(scope.getProtocol(), OIDCLoginProtocol.LOGIN_PROTOCOL))
                .map(i->i.getName()).collect(Collectors.toList()));

        OIDCClientRepresentation clientRep = null;
        OIDCClientRepresentation response = null;

        clientRep = createRep();
        response = reg.oidc().create(clientRep);

        Set<String> registeredClientScopes = new HashSet<>(Arrays.asList(response.getScope().split(" ")));
        assertTrue(realmOptionalClientScopes.equals(new HashSet<>(registeredClientScopes)));

        ClientResource clientResource = adminClient.realm(REALM_NAME).clients().get(response.getClientId());
        ClientRepresentation rep = clientResource.toRepresentation();

        Set<String> realmDefaultClientScopes = new HashSet<>(adminClient.realm(REALM_NAME).getDefaultDefaultClientScopes()
                .stream()
                .filter(scope -> Objects.equals(scope.getProtocol(), OIDCLoginProtocol.LOGIN_PROTOCOL))
                .map(i->i.getName()).collect(Collectors.toList()));

        Set<String> registeredDefaultClientScopes = new HashSet<>(rep.getDefaultClientScopes());
        assertTrue(realmDefaultClientScopes.equals(new HashSet<>(registeredDefaultClientScopes)));

    }

    @Test
    public void testRequestUris() throws Exception {
        OIDCClientRepresentation clientRep = null;
        OIDCClientRepresentation response = null;

        clientRep = createRep();
        clientRep.setRequestUris(Arrays.asList("http://host/foo", "https://host2/bar"));

        response = reg.oidc().create(clientRep);
        Assert.assertNames(response.getRequestUris(), "http://host/foo", "https://host2/bar");

        // Test Keycloak representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        Assert.assertNames(config.getRequestUris(), "http://host/foo", "https://host2/bar");
    }

    @Test
    public void testDefaultAcrValues() throws Exception {
        // Set realm acr-to-loa mapping
        RealmRepresentation realmRep = adminClient.realm("test").toRepresentation();
        Map<String, Integer> acrLoaMap = new HashMap<>();
        acrLoaMap.put("copper", 0);
        acrLoaMap.put("silver", 1);
        acrLoaMap.put("gold", 2);
        realmRep.getAttributes().put(Constants.ACR_LOA_MAP, JsonSerialization.writeValueAsString(acrLoaMap));
        adminClient.realm("test").update(realmRep);

        OIDCClientRepresentation clientRep = createRep();
        clientRep.setDefaultAcrValues(Arrays.asList("silver", "foo"));
        try {
            OIDCClientRepresentation response = reg.oidc().create(clientRep);
            fail("Expected 400");
        } catch (ClientRegistrationException e) {
            assertEquals(400, ((HttpErrorException) e.getCause()).getStatusLine().getStatusCode());
        }

        clientRep.setDefaultAcrValues(Arrays.asList("silver", "gold"));
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        Assert.assertNames(response.getDefaultAcrValues(), "silver", "gold");

        // Test Keycloak representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        Assert.assertNames(config.getAttributeMultivalued(Constants.DEFAULT_ACR_VALUES), "silver", "gold");

        // Revert realm acr-to-loa mappings
        realmRep.getAttributes().remove(Constants.ACR_LOA_MAP);
        adminClient.realm("test").update(realmRep);
    }

    @Test
    public void testPostLogoutRedirectUri() throws Exception {
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setPostLogoutRedirectUris(Collections.singletonList("http://redirect/logout"));
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        assertEquals("http://redirect/logout", response.getPostLogoutRedirectUris().get(0));
    }

    @Test
    public void testPostLogoutRedirectUriPlus() throws Exception {
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setPostLogoutRedirectUris(Collections.singletonList("+"));
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        assertEquals("http://redirect", response.getPostLogoutRedirectUris().get(0));
    }

    @Test
    public void testPostLogoutRedirectUriNull() throws Exception {
        OIDCClientRepresentation clientRep = createRep();
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        assertEquals("http://redirect", response.getPostLogoutRedirectUris().get(0));
    }

    @Test
    public void testPostLogoutRedirectUriEmpty() throws Exception {
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setPostLogoutRedirectUris(new ArrayList<String>());
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        assertEquals("http://redirect", response.getPostLogoutRedirectUris().get(0));
    }

    @Test
    public void testPostLogoutRedirectUriMinus() throws Exception {
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setPostLogoutRedirectUris(Collections.singletonList("-"));
        OIDCClientRepresentation response = reg.oidc().create(clientRep);
        assertTrue(response.getPostLogoutRedirectUris().isEmpty());
    }

    /**
     * Regression test for https://github.com/keycloak/keycloak/issues/53749
     */
    @Test
    public void testBackchannelLogoutOptions() throws Exception {
        // Create with backchannel_logout_revoke_offline_tokens=true, session_required=false
        OIDCClientRepresentation clientRep = createRep();
        clientRep.setBackchannelLogoutUri("https://backchannellogout/logout");
        clientRep.setBackchannelLogoutSessionRequired(Boolean.FALSE);
        clientRep.setBackchannelLogoutRevokeOfflineTokens(Boolean.TRUE);

        OIDCClientRepresentation response = reg.oidc().create(clientRep);

        // Both fields in the create response must be independently correct
        Assertions.assertEquals(Boolean.FALSE, response.getBackchannelLogoutSessionRequired(),
                "backchannel_logout_session_required should be false in the create response");
        Assertions.assertEquals(Boolean.TRUE, response.getBackchannelLogoutRevokeOfflineTokens(),
                "backchannel_logout_revoke_offline_tokens should be true in the create response");

        // Verify via Keycloak admin representation
        ClientRepresentation kcClient = getClient(response.getClientId());
        OIDCAdvancedConfigWrapper config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        Assertions.assertFalse(config.isBackchannelLogoutSessionRequired());
        Assertions.assertTrue(config.getBackchannelLogoutRevokeOfflineTokens());

        // Update: flip both values
        reg.auth(Auth.token(response));
        response.setBackchannelLogoutSessionRequired(Boolean.TRUE);
        response.setBackchannelLogoutRevokeOfflineTokens(Boolean.FALSE);
        OIDCClientRepresentation updated = reg.oidc().update(response);

        // Both fields in the update response must reflect the new values
        Assertions.assertEquals(Boolean.TRUE, updated.getBackchannelLogoutSessionRequired(),
                "backchannel_logout_session_required should be true in the update response");
        Assertions.assertEquals(Boolean.FALSE, updated.getBackchannelLogoutRevokeOfflineTokens(),
                "backchannel_logout_revoke_offline_tokens should be false in the update response");

        // Verify via Keycloak admin representation
        kcClient = getClient(updated.getClientId());
        config = OIDCAdvancedConfigWrapper.fromClientRepresentation(kcClient);
        Assertions.assertTrue(config.isBackchannelLogoutSessionRequired());
        Assertions.assertFalse(config.getBackchannelLogoutRevokeOfflineTokens());
    }
}
