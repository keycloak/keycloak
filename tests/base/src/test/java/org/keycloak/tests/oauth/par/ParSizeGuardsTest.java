/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.tests.oauth.par;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testsuite.util.oauth.ParResponse;
import org.keycloak.testsuite.util.oauth.PkceGenerator;

import org.apache.http.NameValuePair;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Integration tests for the layered size guards on the PAR endpoint that prevent
 * unbounded memory growth in the Infinispan single-use object cache.
 *
 * <p>Each test targets a specific guard layer:
 * <ul>
 *   <li>individual parameter value length (HTTP 400)</li>
 *   <li>aggregate key+value size (HTTP 400)</li>
 * </ul>
 *
 * <p>The server is configured with a raised {@code add-req-params-max-number} so the aggregate size test can
 * send several additional parameters, and a fixed {@code add-req-params-max-overall-size}.
 * {@code add-req-params-fail-fast} is intentionally left at its default (disabled): PAR always rejects
 * oversized parameters regardless of it.
 */
@KeycloakIntegrationTest(config = ParSizeGuardsTest.PermissiveParamCountServerConfig.class)
public class ParSizeGuardsTest {

    private static final String CLIENT_ID = "par-size-guard-client";
    private static final String REDIRECT_URI = "https://localhost:8543/par-size-guards/cb";

    /** {@code add-req-params-max-number} configured on the server. */
    static final int PERMISSIVE_MAX_PARAMS = 20;

    @InjectRealm(config = ParSizeGuardsRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    // -------------------------------------------------------------------------
    // Individual parameter value length
    // -------------------------------------------------------------------------

    /**
     * Sends a PAR request whose parameter value exceeds the
     * {@value OIDCProviderConfig#DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE}-character default and asserts HTTP 400.
     */
    @Test
    public void paramValueTooLong_returns400() throws IOException {
        oauth.realm(realm.getName());

        String parUrl = oauth.getEndpoints().getPushedAuthorizationRequest();
        CloseableHttpClient httpClient = oauth.httpClient().get();

        PkceGenerator pkce = PkceGenerator.s256();
        List<NameValuePair> params = baseParams(pkce);
        // Value of 2 001 characters — one over the default 2 000-char limit.
        params.add(new BasicNameValuePair("extra_param",
                "v".repeat(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1)));

        HttpPost post = buildPost(parUrl, params);
        try (CloseableHttpResponse response = httpClient.execute(post)) {
            int status = response.getStatusLine().getStatusCode();
            EntityUtils.consume(response.getEntity());
            assertEquals(400, status,
                    "PAR request with an oversized parameter value should return 400");
        }
    }

    /**
     * For a known parameter: {@code state} longer than the parser's standard limit
     * ({@value OIDCProviderConfig#DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE}) is rejected with HTTP 400.
     */
    @Test
    public void knownParamValueTooLong_returns400() throws IOException {
        oauth.realm(realm.getName());

        String parUrl = oauth.getEndpoints().getPushedAuthorizationRequest();
        CloseableHttpClient httpClient = oauth.httpClient().get();

        List<NameValuePair> params = baseParams(PkceGenerator.s256());
        params.add(new BasicNameValuePair(OAuth2Constants.STATE,
                "v".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1)));

        try (CloseableHttpResponse response = httpClient.execute(buildPost(parUrl, params))) {
            int status = response.getStatusLine().getStatusCode();
            EntityUtils.consume(response.getEntity());
            assertEquals(400, status,
                    "PAR request with an oversized known parameter should return 400");
        }
    }

    /**
     * An oversized form parameter is reported as {@code invalid_request} even if a {@code request} object is
     * present: the failure is not about the request object.
     */
    @Test
    public void oversizedFormParameterWithRequestObjectIsInvalidRequest() {
        oauth.realm(realm.getName());

        ParResponse response = oauth.pushedAuthorizationRequest()
                .request("not-evaluated-because-the-form-parameter-is-rejected-first")
                .state("v".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1))
                .send();

        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_REQUEST, response.getError());
    }

    // -------------------------------------------------------------------------
    // Aggregate key+value size
    // -------------------------------------------------------------------------

    /**
     * Sends a PAR request whose stored size exceeds the configured {@code add-req-params-max-overall-size}
     * (8 000 characters) and asserts HTTP 400. The additional parameters alone stay below the limit, so the shared
     * parser accepts them: the request is rejected by the PAR specific check, which also counts the standard
     * parameters that are stored.
     */
    @Test
    public void aggregateSizeTooLarge_returns400() throws IOException {
        oauth.realm(realm.getName());

        String parUrl = oauth.getEndpoints().getPushedAuthorizationRequest();
        CloseableHttpClient httpClient = oauth.httpClient().get();

        PkceGenerator pkce = PkceGenerator.s256();
        // Three extras of 1 900 chars (within the per-value limit) are ~5 700 chars, below the 8 000-character ceiling.
        List<NameValuePair> params = baseParams(pkce);
        String largeValue = "v".repeat(1900);
        for (int i = 1; i <= 3; i++) {
            params.add(new BasicNameValuePair("ext" + i, largeValue));
        }
        // A valid standard parameter (within its own 4 000-character limit) takes the stored total over the ceiling.
        params.add(new BasicNameValuePair(OAuth2Constants.STATE, "s".repeat(3000)));

        HttpPost post = buildPost(parUrl, params);
        try (CloseableHttpResponse response = httpClient.execute(post)) {
            int status = response.getStatusLine().getStatusCode();
            EntityUtils.consume(response.getEntity());
            assertEquals(400, status,
                    "PAR request with excessive aggregate parameter size should return 400");
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Builds the baseline set of valid PAR parameters (client_id, response_type, redirect_uri,
     * scope, code_challenge, code_challenge_method). Returns a mutable list.
     */
    private List<NameValuePair> baseParams(PkceGenerator pkce) {
        return baseParams(CLIENT_ID, pkce);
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

    private HttpPost buildPost(String url, List<NameValuePair> params) {
        HttpPost post = new HttpPost(url);
        post.setHeader("Content-Type", "application/x-www-form-urlencoded");
        post.setEntity(new UrlEncodedFormEntity(params, StandardCharsets.UTF_8));
        return post;
    }

    // -------------------------------------------------------------------------
    // Server / realm configuration
    // -------------------------------------------------------------------------

    /**
     * Server config that sets {@code add-req-params-max-number} to {@value #PERMISSIVE_MAX_PARAMS}
     * so the parser's additional-parameter count limit does not interfere with the aggregate size test.
     */
    public static class PermissiveParamCountServerConfig implements org.keycloak.testframework.server.KeycloakServerConfig {
        @Override
        public org.keycloak.testframework.server.KeycloakServerConfigBuilder configure(
                org.keycloak.testframework.server.KeycloakServerConfigBuilder config) {
            return config.option("spi-login-protocol--openid-connect--add-req-params-max-number",
                    String.valueOf(PERMISSIVE_MAX_PARAMS))
                    .option("spi-login-protocol--openid-connect--add-req-params-max-overall-size", "8000");
        }
    }

    /**
     * Registers a public client with standard flow and S256 PKCE, mirroring the built-in
     * {@code account-console} client present in every realm.
     */
    public static class ParSizeGuardsRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.clients(
                    ClientBuilder.create(CLIENT_ID)
                            .publicClient()
                            .attribute("pkce.code.challenge.method", "S256")
                            .redirectUris(REDIRECT_URI));
        }
    }
}
