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

package org.keycloak.tests.oauth.par;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.util.Time;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.protocol.oidc.par.endpoints.ParEndpoint;
import org.keycloak.protocol.oidc.par.endpoints.request.AuthzEndpointParParser;
import org.keycloak.representations.idm.ClientPoliciesRepresentation;
import org.keycloak.representations.idm.ClientPolicyConditionRepresentation;
import org.keycloak.representations.idm.ClientPolicyExecutorRepresentation;
import org.keycloak.representations.idm.ClientPolicyRepresentation;
import org.keycloak.representations.idm.ClientProfileRepresentation;
import org.keycloak.representations.idm.ClientProfilesRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.SecureParContentsExecutorFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.RealmConfigBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testsuite.util.oauth.ParResponse;
import org.keycloak.testsuite.util.oauth.PkceGenerator;
import org.keycloak.util.JsonSerialization;

import org.apache.http.NameValuePair;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.Test;

import static org.keycloak.protocol.oidc.par.endpoints.ParEndpoint.PAR_CREATED_TIME;
import static org.keycloak.protocol.oidc.par.endpoints.ParEndpoint.PAR_DPOP_PROOF_JKT;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Integration tests of the request stored by the PAR endpoint and consumed by the authorization endpoint: the
 * additional parameter handling on both sides, and the parsing of an entry of the real single use object store by
 * {@link AuthzEndpointParParser}, run inside the server with the real session, realm and clients. The server is
 * configured with {@code add-req-params-fail-fast=true} and {@code add-req-params-max-number=}{@value #MAX_ADDITIONAL_PARAMS}.
 */
@KeycloakIntegrationTest(config = ParStoredRequestTest.FailFastServerConfig.class)
public class ParStoredRequestTest {

    private static final String CLIENT_ID = "par-additional-params-client";
    private static final String REDIRECT_URI = "https://localhost:8543/par-additional-params/cb";

    private static final String STORED_KEY = "stored-request-key";
    private static final String STORED_REQUEST_URI = ParEndpoint.REQUEST_URI_PREFIX + STORED_KEY;

    static final int MAX_ADDITIONAL_PARAMS = 4;

    @InjectRealm(config = ParAdditionalParamsRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    /**
     * The metadata stored with the PAR (creation time) must not count as additional parameters:
     * a PAR that was accepted with the maximum number of extension parameters must also be accepted by the
     * authorization endpoint.
     */
    @Test
    public void parWithMaximumAdditionalParamsIsAcceptedByAuthorizationEndpoint() throws IOException {
        oauth.realm(realm.getName());
        CloseableHttpClient httpClient = oauth.httpClient().get();

        List<NameValuePair> params = baseParams(CLIENT_ID, PkceGenerator.s256());
        for (int i = 0; i < MAX_ADDITIONAL_PARAMS; i++) {
            params.add(new BasicNameValuePair("ext" + i, "v" + i));
        }

        String requestUri = push(httpClient, params);

        authorize(httpClient, CLIENT_ID, requestUri,
                "The authorization endpoint must accept a PAR with the maximum number of additional parameters");
    }

    /**
     * The names used for the PAR metadata are not request parameters: a client cannot push them as additional
     * parameters. They are dropped, so they neither break the request (for example by replacing the creation time) nor take effect (for example {@code par.dpop.proof.jkt}, the DPoP key binding).
     */
    @Test
    public void parDropsInternalMetadataNamesSentAsParameters() throws IOException {
        oauth.realm(realm.getName());
        CloseableHttpClient httpClient = oauth.httpClient().get();

        List<NameValuePair> params = baseParams(CLIENT_ID, PkceGenerator.s256());
        for (String internalKey : List.of("par.created.time", "par.dpop.proof.jkt")) {
            params.add(new BasicNameValuePair(internalKey, "injected"));
        }

        String requestUri = push(httpClient, params);

        authorize(httpClient, CLIENT_ID, requestUri,
                "The authorization endpoint must accept the PAR, using its own metadata and not the injected values");
    }

    /**
     * Same as {@link #parDropsInternalMetadataNamesSentAsParameters()}, but the names are claims of the {@code request}
     * object, which reach the stored parameters through a different parser than the form parameters.
     */
    @Test
    public void parDropsInternalMetadataNamesSentInRequestObject() throws IOException {
        oauth.realm(realm.getName());
        CloseableHttpClient httpClient = oauth.httpClient().get();

        PkceGenerator pkce = PkceGenerator.s256();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put(OAuth2Constants.CLIENT_ID, CLIENT_ID);
        claims.put(OAuth2Constants.RESPONSE_TYPE, OAuth2Constants.CODE);
        claims.put(OAuth2Constants.REDIRECT_URI, REDIRECT_URI);
        claims.put(OAuth2Constants.SCOPE, OAuth2Constants.SCOPE_OPENID);
        claims.put(OAuth2Constants.CODE_CHALLENGE, pkce.getCodeChallenge());
        claims.put(OAuth2Constants.CODE_CHALLENGE_METHOD, pkce.getCodeChallengeMethod());
        for (String internalKey : List.of("par.created.time", "par.dpop.proof.jkt")) {
            claims.put(internalKey, "injected");
        }
        String requestObject = new JWSBuilder().jsonContent(claims).none();

        List<NameValuePair> params = new ArrayList<>();
        params.add(new BasicNameValuePair(OAuth2Constants.CLIENT_ID, CLIENT_ID));
        params.add(new BasicNameValuePair(OIDCLoginProtocol.REQUEST_PARAM, requestObject));

        String requestUri = push(httpClient, params);

        authorize(httpClient, CLIENT_ID, requestUri,
                "The authorization endpoint must accept the PAR, using its own metadata and not the injected values");
    }

    /**
     * With the {@code secure-par-contents} executor the stored request object is parsed again before the authorization
     * endpoint accepts the PAR. The registered JWT claims are not counted as additional parameters when the PAR is
     * pushed, so they must not be counted by this second parse either: a PAR accepted with the maximum number of
     * extension parameters has to remain usable.
     */
    @Test
    public void secureParContentsAcceptsRequestObjectWithMetadataAndMaximumAdditionalParams() throws Exception {
        ClientPolicyExecutorRepresentation executor = new ClientPolicyExecutorRepresentation();
        executor.setExecutorProviderId(SecureParContentsExecutorFactory.PROVIDER_ID);
        executor.setConfiguration(JsonSerialization.mapper.createObjectNode());
        ClientProfileRepresentation profile = new ClientProfileRepresentation();
        profile.setName("secure-par");
        profile.setDescription("");
        profile.setExecutors(List.of(executor));
        ClientProfilesRepresentation profiles = new ClientProfilesRepresentation();
        profiles.setProfiles(List.of(profile));
        realm.admin().clientPoliciesProfilesResource().updateProfiles(profiles);

        ClientPolicyConditionRepresentation condition = new ClientPolicyConditionRepresentation();
        condition.setConditionProviderId(AnyClientConditionFactory.PROVIDER_ID);
        condition.setConfiguration(JsonSerialization.mapper.createObjectNode());
        ClientPolicyRepresentation policy = new ClientPolicyRepresentation();
        policy.setName("secure-par-policy");
        policy.setDescription("");
        policy.setEnabled(Boolean.TRUE);
        policy.setConditions(List.of(condition));
        policy.setProfiles(List.of("secure-par"));
        ClientPoliciesRepresentation policies = new ClientPoliciesRepresentation();
        policies.setPolicies(List.of(policy));
        realm.admin().clientPoliciesPoliciesResource().updatePolicies(policies);

        oauth.realm(realm.getName());
        CloseableHttpClient httpClient = oauth.httpClient().get();

        PkceGenerator pkce = PkceGenerator.s256();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put(OAuth2Constants.CLIENT_ID, CLIENT_ID);
        claims.put(OAuth2Constants.RESPONSE_TYPE, OAuth2Constants.CODE);
        claims.put(OAuth2Constants.REDIRECT_URI, REDIRECT_URI);
        claims.put(OAuth2Constants.SCOPE, OAuth2Constants.SCOPE_OPENID);
        claims.put(OAuth2Constants.CODE_CHALLENGE, pkce.getCodeChallenge());
        claims.put(OAuth2Constants.CODE_CHALLENGE_METHOD, pkce.getCodeChallengeMethod());
        // registered JWT claims: request object metadata, not extension parameters
        claims.put("iss", CLIENT_ID);
        claims.put("jti", "par-metadata-jti");
        for (int i = 0; i < MAX_ADDITIONAL_PARAMS; i++) {
            claims.put("ext" + i, "v" + i);
        }
        String requestObject = new JWSBuilder().jsonContent(claims).none();

        List<NameValuePair> params = new ArrayList<>();
        params.add(new BasicNameValuePair(OAuth2Constants.CLIENT_ID, CLIENT_ID));
        params.add(new BasicNameValuePair(OIDCLoginProtocol.REQUEST_PARAM, requestObject));

        String requestUri = push(httpClient, params);

        authorize(httpClient, CLIENT_ID, requestUri,
                "The authorization endpoint must accept a PAR that the PAR endpoint accepted");
    }

    /** A request object that cannot be processed is still reported as {@code invalid_request_object}. */
    @Test
    public void invalidRequestObjectIsInvalidRequestObject() {
        oauth.realm(realm.getName());

        ParResponse response = oauth.pushedAuthorizationRequest()
                .request("not-a-jwt")
                .send();

        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_REQUEST_OBJECT, response.getError());
    }

    /**
     * The internal metadata is not turned into additional request parameters, and the DPoP key binding is made
     * available to the authorization endpoint through the session.
     */
    @Test
    public void storedInternalMetadataIsNotExposedAsRequestParameters() {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel realmModel = useRealm(session, realmName);
            storeEntry(session, realmModel, entryWithMetadata());

            AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
            new AuthzEndpointParParser(session, client(realmModel, CLIENT_ID), STORED_REQUEST_URI).parseRequest(request);

            assertEquals("state123", request.getState());
            assertEquals(Map.of("ext", "extValue"), request.getAdditionalReqParams());
            assertEquals("thumbprint", session.getAttribute(PAR_DPOP_PROOF_JKT));
        });
    }

    @Test
    public void noDpopThumbprintLeavesSessionUntouched() {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel realmModel = useRealm(session, realmName);
            Map<String, String> entry = entryWithMetadata();
            entry.remove(PAR_DPOP_PROOF_JKT);
            storeEntry(session, realmModel, entry);

            new AuthzEndpointParParser(session, client(realmModel, CLIENT_ID), STORED_REQUEST_URI);

            assertNull(session.getAttribute(PAR_DPOP_PROOF_JKT));
        });
    }

    /** Constructing the parser consumes the single use entry. */
    @Test
    public void storedEntryIsConsumed() {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel realmModel = useRealm(session, realmName);
            storeEntry(session, realmModel, entryWithMetadata());

            new AuthzEndpointParParser(session, client(realmModel, CLIENT_ID), STORED_REQUEST_URI);

            assertNull(session.singleUseObjects().get(ParEndpoint.CACHE_KEY_PREFIX + STORED_KEY));
        });
    }

    @Test
    public void expiredEntryIsRejected() {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel realmModel = useRealm(session, realmName);
            Map<String, String> entry = entryWithMetadata();
            entry.put(PAR_CREATED_TIME, String.valueOf(Time.currentTimeMillis() - 1_000_000L));
            storeEntry(session, realmModel, entry);

            RuntimeException e = assertThrows(RuntimeException.class,
                    () -> new AuthzEndpointParParser(session, client(realmModel, CLIENT_ID), STORED_REQUEST_URI));
            assertEquals("PAR expired.", e.getMessage());
        });
    }

    @Test
    public void unknownEntryIsRejected() {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel realmModel = useRealm(session, realmName);

            assertThrows(RuntimeException.class, () -> new AuthzEndpointParParser(session, client(realmModel, CLIENT_ID),
                    ParEndpoint.REQUEST_URI_PREFIX + "never-stored"));
        });
    }

    private static RealmModel useRealm(KeycloakSession session, String realmName) {
        RealmModel realmModel = session.realms().getRealmByName(realmName);
        session.getContext().setRealm(realmModel);
        return realmModel;
    }

    private static ClientModel client(RealmModel realmModel, String clientId) {
        return realmModel.getClientByClientId(clientId);
    }

    /**
     * Stores the entry in its own committed transaction: the single use store defers writes until commit, while the
     * parser consumes the entry directly from the backing cache.
     */
    private static void storeEntry(KeycloakSession session, RealmModel realmModel, Map<String, String> entry) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s ->
                s.singleUseObjects().put(ParEndpoint.CACHE_KEY_PREFIX + STORED_KEY, 60, new HashMap<>(entry)));
    }

    private static Map<String, String> entryWithMetadata() {
        Map<String, String> entry = new HashMap<>();
        entry.put(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, "code");
        entry.put(OIDCLoginProtocol.STATE_PARAM, "state123");
        entry.put("ext", "extValue");
        entry.put(PAR_CREATED_TIME, String.valueOf(Time.currentTimeMillis()));
        entry.put(PAR_DPOP_PROOF_JKT, "thumbprint");
        return entry;
    }

    private String push(CloseableHttpClient httpClient, List<NameValuePair> params) throws IOException {
        HttpPost post = new HttpPost(oauth.getEndpoints().getPushedAuthorizationRequest());
        post.setHeader("Content-Type", "application/x-www-form-urlencoded");
        post.setEntity(new UrlEncodedFormEntity(params, StandardCharsets.UTF_8));
        try (CloseableHttpResponse response = httpClient.execute(post)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(201, response.getStatusLine().getStatusCode(), "PAR request should be accepted: " + body);
            return org.keycloak.util.JsonSerialization.readValue(body, ParResponseBody.class).request_uri;
        }
    }

    private void authorize(CloseableHttpClient httpClient, String clientId, String requestUri, String message) throws IOException {
        try {
            HttpGet get = new HttpGet(new URIBuilder(oauth.getEndpoints().getAuthorization())
                    .addParameter(OAuth2Constants.CLIENT_ID, clientId)
                    .addParameter("request_uri", requestUri)
                    .build());
            get.setConfig(RequestConfig.custom().setRedirectsEnabled(false).build());
            try (CloseableHttpResponse response = httpClient.execute(get)) {
                EntityUtils.consume(response.getEntity());
                assertEquals(302, response.getStatusLine().getStatusCode(), message);
                String location = response.getFirstHeader("Location").getValue();
                assertFalse(location.contains("error="), message + ": unexpected OAuth error redirect: " + location);
            }
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<NameValuePair> baseParams(String clientId, PkceGenerator pkce) {
        List<NameValuePair> params = new ArrayList<>();
        params.add(new BasicNameValuePair(OAuth2Constants.CLIENT_ID, clientId));
        params.add(new BasicNameValuePair(OAuth2Constants.RESPONSE_TYPE, OAuth2Constants.CODE));
        params.add(new BasicNameValuePair(OAuth2Constants.REDIRECT_URI, REDIRECT_URI));
        params.add(new BasicNameValuePair(OAuth2Constants.SCOPE, OAuth2Constants.SCOPE_OPENID));
        params.add(new BasicNameValuePair(OAuth2Constants.CODE_CHALLENGE, pkce.getCodeChallenge()));
        params.add(new BasicNameValuePair(OAuth2Constants.CODE_CHALLENGE_METHOD, pkce.getCodeChallengeMethod()));
        return params;
    }

    /** Minimal view of the PAR response. */
    public static class ParResponseBody {
        public String request_uri;
        public int expires_in;
    }

    public static class FailFastServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.option("spi-login-protocol--openid-connect--add-req-params-max-number",
                            String.valueOf(MAX_ADDITIONAL_PARAMS))
                    .option("spi-login-protocol--openid-connect--add-req-params-fail-fast", "true");
        }
    }

    public static class ParAdditionalParamsRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addClient(CLIENT_ID)
                    .publicClient(true)
                    .attribute("pkce.code.challenge.method", "S256")
                    .redirectUris(REDIRECT_URI);
            return realm;
        }
    }
}
