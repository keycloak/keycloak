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
package org.keycloak.tests.oauth;


import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.RealmsResource;
import org.keycloak.common.enums.SslRequired;
import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.cookie.CookieType;
import org.keycloak.crypto.Algorithm;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.jose.jws.JWSInputException;
import org.keycloak.jose.jws.crypto.HashUtils;
import org.keycloak.models.AccountRoles;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.Constants;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.UserSessionProvider;
import org.keycloak.models.sessions.infinispan.InfinispanUserSessionProviderFactory;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.RefreshToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.RealmEventsConfigRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.sessions.CommonClientSessionModel;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.common.TestRealmUserConfig;
import org.keycloak.tests.utils.Assert;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.oauth.AbstractHttpPostRequest;
import org.keycloak.testsuite.util.oauth.AbstractOAuthClient;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.UserInfoResponse;
import org.keycloak.util.DPoPGenerator;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openqa.selenium.Cookie;

import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.CLIENT_SESSION_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.USER_SESSION_CACHE_NAME;
import static org.keycloak.events.Errors.INVALID_REQUEST;
import static org.keycloak.tests.oauth.RefreshTokenTimeoutsTest.isPersistentSessionsFeatureEnabled;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@KeycloakIntegrationTest
public class RefreshTokenTest {

    public static final int ALLOWED_CLOCK_SKEW = 3;

    private static final Logger log = Logger.getLogger(RefreshTokenTest.class);

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectAdminClient(mode = InjectAdminClient.Mode.BOOTSTRAP)
    Keycloak adminClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectEvents
    Events events;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectPage
    LoginPage loginPage;

    @InjectRealm(config = RefreshTokenTestRealmConfig.class)
    protected ManagedRealm realm;

    @InjectUser(config = TestRealmUserConfig.class)
    protected ManagedUser user;

    public static class RefreshTokenTestRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.clients(ClientBuilder.create("service-account-app")
                    .serviceAccountsEnabled(true)
                    .attribute(OIDCConfigAttributes.USE_REFRESH_TOKEN_FOR_CLIENT_CREDENTIALS_GRANT, "true")
                    .secret("secret"));
            realm.realmRoles("user");
            return realm;
        }
    }

    @BeforeEach
    public void before() {
        enableRefreshTokenEvents(realm);
        AccountHelper.logout(realm.admin(), user.getUsername());
    }

    public static void enableRefreshTokenEvents(ManagedRealm realm) {
        RealmEventsConfigRepresentation realmEventsConfig = realm.admin().getRealmEventsConfig();
        List<String> enabledEventTypes = realmEventsConfig.getEnabledEventTypes();
        if (!enabledEventTypes.contains(EventType.REFRESH_TOKEN.name())) {
            enabledEventTypes.addAll(List.of(EventType.REFRESH_TOKEN.name(), EventType.REFRESH_TOKEN_ERROR.name()));
            realm.admin().updateRealmEventsConfig(realmEventsConfig);
        }
    }

    @ParameterizedTest
    @EnumSource(value = UserSessionModel.State.class, names = "LOGGED_IN", mode = EnumSource.Mode.EXCLUDE)
    public void rejectRefreshAfterUserLogoutBegins(UserSessionModel.State state) {
        assertRefreshRejected(state, null, "Session not active");
    }

    @ParameterizedTest
    @EnumSource(value = CommonClientSessionModel.Action.class, names = {"LOGGING_OUT", "LOGGED_OUT"})
    public void rejectRefreshAfterClientLogoutBegins(CommonClientSessionModel.Action action) {
        assertRefreshRejected(UserSessionModel.State.LOGGED_IN, action.name(), "Client session not active");
    }

    private void assertRefreshRejected(UserSessionModel.State state, String action, String errorDescription) {
        AccessTokenResponse tokens = loginForRefreshToken();
        String sessionId = oauth.parseRefreshToken(tokens.getRefreshToken()).getSessionId();
        int[] timestamps = runOnServer.fetch(session -> {
            UserSessionModel userSession = session.sessions().getUserSession(session.getContext().getRealm(), sessionId);
            userSession.setState(state);
            AuthenticatedClientSessionModel clientSession = userSession.getAuthenticatedClientSessions().values().iterator().next();
            clientSession.setAction(action);
            return new int[] { userSession.getLastSessionRefresh(), clientSession.getTimestamp() };
        }, int[].class);

        timeOffSet.set(10);
        AccessTokenResponse response = oauth.doRefreshTokenRequest(tokens.getRefreshToken());
        assertThat(response.getStatusCode(), is(400));
        assertThat(response.getError(), is(OAuthErrorException.INVALID_GRANT));
        assertThat(response.getErrorDescription(), is(errorDescription));
        assertThat(response.getAccessToken(), nullValue());
        assertThat(response.getRefreshToken(), nullValue());

        // A rejected refresh must neither extend idle validity nor remove state needed to complete SLO.
        runOnServer.run(session -> {
            UserSessionModel userSession = session.sessions().getUserSession(session.getContext().getRealm(), sessionId);
            assertThat(userSession, notNullValue());
            assertThat(userSession.getState(), is(state));
            assertThat(userSession.getLastSessionRefresh(), is(timestamps[0]));
            AuthenticatedClientSessionModel clientSession = userSession.getAuthenticatedClientSessions().values().iterator().next();
            assertThat(clientSession.getAction(), is(action));
            assertThat(clientSession.getTimestamp(), is(timestamps[1]));
        });
    }

    @Test
    public void offlineRefreshAfterLogout() {
        try {
            oauth.scope(OAuth2Constants.OFFLINE_ACCESS);
            AccessTokenResponse tokens = loginForRefreshToken();

            user.admin().logout();

            AccessTokenResponse response = oauth.doRefreshTokenRequest(tokens.getRefreshToken());
            assertThat(response.getStatusCode(), is(400));
            assertThat(response.getAccessToken(), nullValue());
            assertThat(response.getRefreshToken(), nullValue());
            assertThat(response.getError(), is("invalid_grant"));
            assertThat(response.getErrorDescription(), is("Offline user session not found"));
        } finally {
            oauth.scope(null);
        }
    }

    private AccessTokenResponse loginForRefreshToken() {
        AccessTokenResponse response = oauth.doPasswordGrantRequest(user.getUsername(), user.getPassword());
        assertThat(response.getStatusCode(), is(200));
        return response;
    }

    /**
     * KEYCLOAK-547
     *
     */
    @Test
    public void nullRefreshToken() {
        class RefreshRequestWithoutRefreshTokenParameter extends AbstractHttpPostRequest<RefreshRequestWithoutRefreshTokenParameter, AccessTokenResponse> {

            RefreshRequestWithoutRefreshTokenParameter(AbstractOAuthClient<?> client) {
                super(client);
            }

            @Override
            protected String getEndpoint() {
                return client.getEndpoints().getToken();
            }

            protected void initRequest() {
                parameter(OAuth2Constants.GRANT_TYPE, OAuth2Constants.REFRESH_TOKEN);
                scope(false);
            }

            @Override
            protected AccessTokenResponse toResponse(CloseableHttpResponse response) throws IOException {
                return new AccessTokenResponse(response);
            }

        }
        AccessTokenResponse response = new RefreshRequestWithoutRefreshTokenParameter(oauth).send();
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_request", response.getError());
        events.clear();
    }

    @Test
    public void invalidRefreshToken() {
        AccessTokenResponse response = oauth.doRefreshTokenRequest("invalid");
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());
        events.clear();
    }

    @Test
    public void refreshTokenStructure() {
        oauth.loginForm().nonce("123456").doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .type(EventType.LOGIN);

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        AccessToken token = oauth.verifyToken(tokenResponse.getAccessToken());
        assertNull(token.getNonce());

        IDToken idToken = oauth.verifyToken(tokenResponse.getIdToken());
        assertEquals("123456", idToken.getNonce());

        String refreshTokenString = tokenResponse.getRefreshToken();
        RefreshToken refreshToken = oauth.parseRefreshToken(refreshTokenString);

        EventAssertion.assertSuccess(events.poll())
                .type(EventType.CODE_TO_TOKEN);

        assertNotNull(refreshTokenString);

        assertNull(refreshToken.getNonce());
        assertNull(refreshToken.getRealmAccess(), "RealmAccess should be null for RefreshTokens");
        assertTrue(refreshToken.getResourceAccess().isEmpty(), "ResourceAccess should be null for RefreshTokens");
    }

    @Test
    public void refreshTokenRequest() {
        RoleRepresentation userRole = this.realm.admin().roles().get("user").toRepresentation();
        this.user.admin().roles().realmLevel().add(List.of(userRole));

        oauth.loginForm().nonce("123456").doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .userId(user.getId())
                .clientId("test-app")
                .hasSessionId()
                .type(EventType.LOGIN);

        String sessionId = loginEvent.getSessionId();

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        AccessToken token = oauth.verifyToken(tokenResponse.getAccessToken());
        assertNull(token.getNonce());

        IDToken idToken = oauth.verifyToken(tokenResponse.getIdToken(), IDToken.class);
        assertEquals("123456", idToken.getNonce());

        assertNotNull(tokenResponse.getRefreshToken());
        RefreshToken refreshToken = oauth.parseRefreshToken(tokenResponse.getRefreshToken());

        EventRepresentation tokenEvent = events.poll();
        EventAssertion.assertSuccess(tokenEvent)
                .userId(user.getId())
                .sessionId(sessionId)
                .hasCodeId()
                .clientId("test-app")
                .type(EventType.CODE_TO_TOKEN);

        assertEquals("Bearer", tokenResponse.getTokenType());

        assertThat(token.getExp() - Time.currentTime(), allOf(greaterThanOrEqualTo(200L), lessThanOrEqualTo(350L)));
        long actual = refreshToken.getExp() - Time.currentTime();
        assertThat(actual, allOf(greaterThanOrEqualTo(1799L - ALLOWED_CLOCK_SKEW), lessThanOrEqualTo(1800L + ALLOWED_CLOCK_SKEW)));

        assertEquals(sessionId, refreshToken.getSessionId());
        assertNull(refreshToken.getNonce());

        AccessTokenResponse response = oauth.doRefreshTokenRequest(tokenResponse.getRefreshToken());
        AccessToken refreshedToken = oauth.verifyToken(response.getAccessToken());
        RefreshToken refreshedRefreshToken = oauth.parseRefreshToken(response.getRefreshToken());

        assertEquals(200, response.getStatusCode());

        assertEquals(sessionId, refreshedToken.getSessionId());
        assertEquals(sessionId, refreshedRefreshToken.getSessionId());

        assertThat(response.getExpiresIn(), allOf(greaterThanOrEqualTo(250), lessThanOrEqualTo(300)));
        assertThat(refreshedToken.getExp() - Time.currentTime(), allOf(greaterThanOrEqualTo(250L - ALLOWED_CLOCK_SKEW), lessThanOrEqualTo(300L + ALLOWED_CLOCK_SKEW)));

        assertThat(refreshedToken.getExp() - token.getExp(), allOf(greaterThanOrEqualTo(0L), lessThanOrEqualTo(10L)));
        assertThat(refreshedRefreshToken.getExp() - refreshToken.getExp(), allOf(greaterThanOrEqualTo(0L), lessThanOrEqualTo(10L)));

        // "test-app" should not be an audience in the refresh token
        assertEquals("test-app", refreshedRefreshToken.getIssuedFor());
        assertFalse(refreshedRefreshToken.hasAudience("test-app"));

        assertNotEquals(token.getId(), refreshedToken.getId());
        assertNotEquals(refreshToken.getId(), refreshedRefreshToken.getId());

        assertEquals("Bearer", response.getTokenType());

        Assert.assertEquals(user.getId(), refreshedToken.getSubject());
        assertNotEquals("test-user@localhost", refreshedToken.getSubject());

        assertTrue(refreshedToken.getRealmAccess().isUserInRole("user"));

        assertTrue(refreshedToken.getResourceAccess(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).isUserInRole(AccountRoles.MANAGE_ACCOUNT));

        EventRepresentation refreshEvent = events.poll();
        EventAssertion.assertSuccess(refreshEvent)
                .userId(user.getId())
                .sessionId(sessionId)
                .details(Details.REFRESH_TOKEN_ID, refreshToken.getId())
                .clientId("test-app")
                .type(EventType.REFRESH_TOKEN);
        assertNotEquals(tokenEvent.getDetails().get(Details.TOKEN_ID), refreshEvent.getDetails().get(Details.TOKEN_ID));
        assertNotEquals(tokenEvent.getDetails().get(Details.REFRESH_TOKEN_ID), refreshEvent.getDetails().get(Details.UPDATED_REFRESH_TOKEN_ID));

        assertNull(refreshedToken.getNonce());

        idToken =  oauth.verifyToken(response.getIdToken(), IDToken.class);
        assertNull(idToken.getNonce()); // null after refresh as recommended by spec

        assertNotNull(response.getRefreshToken());
        refreshToken = oauth.parseRefreshToken(response.getRefreshToken());
        assertEquals(sessionId, refreshToken.getSessionId());
        assertNull(refreshToken.getNonce());
    }

    @Test
    public void refreshTokenWithDifferentIssuer() {
        oauth.doLogin("test-user@localhost", "password");

        EventAssertion.assertSuccess(events.poll())
                .type(EventType.LOGIN);

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String refreshTokenString = response.getRefreshToken();

        EventAssertion.assertSuccess(events.poll())
                .type(EventType.CODE_TO_TOKEN);

        String invalidIssuerRefreshToken = encodeRefreshToken(refreshTokenString);
        response = oauth.doRefreshTokenRequest(invalidIssuerRefreshToken);

        Assert.assertEquals(400, response.getStatusCode());
        Assert.assertEquals("invalid_grant", response.getError());
        assertThat(response.getErrorDescription(), Matchers.startsWith("Invalid token issuer."));
        EventAssertion.assertError(events.poll())
                .type(EventType.REFRESH_TOKEN_ERROR)
                .error(Errors.INVALID_TOKEN);
    }

    private String encodeRefreshToken(String encodedRefreshToken) {
        return runOnServer.fetchString(session -> {
            try {
                JWSInput input = new JWSInput(encodedRefreshToken);
                RefreshToken refreshToken = input.readJsonContent(RefreshToken.class);

                refreshToken.issuer("https://fake-issuer");
                return session.tokens().encode(refreshToken);
            } catch (JWSInputException ioe) {
                throw new RuntimeException("Failed to encode token: " + encodedRefreshToken);
            }
        });
    }

    @Test
    public void refreshTokenWithUnsupportedConfirmationRejected() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        EventAssertion.assertSuccess(events.poll()).type(EventType.LOGIN);

        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String refreshTokenString = response.getRefreshToken();

        EventAssertion.assertSuccess(events.poll()).type(EventType.CODE_TO_TOKEN);

        String tamperedRefreshToken = encodeRefreshTokenWithEmptyConfirmation(refreshTokenString);
        response = oauth.doRefreshTokenRequest(tamperedRefreshToken);

        Assert.assertEquals(400, response.getStatusCode());
        Assert.assertEquals(OAuthErrorException.INVALID_GRANT, response.getError());
        assertThat(response.getErrorDescription(), Matchers.startsWith("Invalid refresh token confirmation"));

        EventAssertion.assertError(events.poll()).type(EventType.REFRESH_TOKEN_ERROR).error(Errors.INVALID_TOKEN);
    }

    private String encodeRefreshTokenWithEmptyConfirmation(String encodedRefreshToken) {
        return runOnServer.fetchString(session -> {
            try {
                JWSInput input = new JWSInput(encodedRefreshToken);
                RefreshToken refreshToken = input.readJsonContent(RefreshToken.class);

                refreshToken.setConfirmation(new AccessToken.Confirmation());
                return session.tokens().encode(refreshToken);
            } catch (JWSInputException ioe) {
                throw new RuntimeException("Failed to encode token: " + encodedRefreshToken);
            }
        });
    }

    @Test
    public void refreshTokenRejectedAfterEnablingCNFCheck() throws Exception {
        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        clientRep.setPublicClient(true);
        oauth.clientResource().update(clientRep);

        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        EventAssertion.assertSuccess(events.poll()).type(EventType.LOGIN);

        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String refreshTokenString = response.getRefreshToken();

        EventAssertion.assertSuccess(events.poll()).type(EventType.CODE_TO_TOKEN);

        // Refresh works before enabling DPoP
        response = oauth.doRefreshTokenRequest(refreshTokenString);
        assertEquals(200, response.getStatusCode());
        refreshTokenString = response.getRefreshToken();

        events.skip(1);

        // Enable DPoP on the public client
        clientRep.getAttributes().put(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS, "true");
        oauth.clientResource().update(clientRep);

        // Generate a valid DPoP proof (handleDPoPHeader rejects requests without one when DPoP is required)
        KeyPair rsaKeyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String dpopProof = DPoPGenerator.generateRsaSignedDPoPProof(rsaKeyPair, "POST", oauth.getEndpoints().getToken(), null);

        // Refresh with DPoP proof + old unbound token is rejected
        response = oauth.refreshRequest(refreshTokenString).dpopProof(dpopProof).send();
        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, response.getError());
        assertThat(response.getErrorDescription(), Matchers.startsWith("DPoP proof key binding is required"));
        EventAssertion.assertError(events.poll()).type(EventType.REFRESH_TOKEN_ERROR).error(Errors.INVALID_TOKEN);

        //enable mtls
        clientRep.getAttributes().put(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS, "false");
        clientRep.getAttributes().put(OIDCConfigAttributes.USE_MTLS_HOK_TOKEN, "true");
        clientRep.setPublicClient(false);
        oauth.clientResource().update(clientRep);

        // Refresh with old token is rejected - token has no x5t#S256 cnf
        response = oauth.doRefreshTokenRequest(refreshTokenString);
        assertEquals(401, response.getStatusCode());
        assertEquals(OAuthErrorException.UNAUTHORIZED_CLIENT, response.getError());
        EventAssertion.assertError(events.poll()).type(EventType.REFRESH_TOKEN_ERROR).error(Errors.NOT_ALLOWED);

        clientRep.getAttributes().put(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS, "false");
        clientRep.getAttributes().put(OIDCConfigAttributes.USE_MTLS_HOK_TOKEN, "false");
        oauth.clientResource().update(clientRep);

        // Refresh works again
        response = oauth.doRefreshTokenRequest(refreshTokenString);
        assertEquals(200, response.getStatusCode());
    }

    @Test
    public void refreshingTokenLoadsSessionIntoCache() {
        Assumptions.assumeTrue(isPersistentSessionsFeatureEnabled(adminClient), "Skip as persistent_user_sessions feature is disabled");
        Assumptions.assumeTrue(runOnServer.fetch(session -> {
            var factory = (InfinispanUserSessionProviderFactory) session.getKeycloakSessionFactory().getProviderFactory(UserSessionProvider.class);
            return factory.useCaches();
        }, Boolean.class), "Skip as session caching is disabled");

        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String refreshTokenString = response.getRefreshToken();

        // Test when neither client nor user session is in the cache
        runOnServer.run(session -> {
            session.getProvider(InfinispanConnectionProvider.class).getCache(USER_SESSION_CACHE_NAME).clear();
            session.getProvider(InfinispanConnectionProvider.class).getCache(CLIENT_SESSION_CACHE_NAME).clear();
        });

        response = oauth.doRefreshTokenRequest(refreshTokenString);
        Assert.assertEquals(200, response.getStatusCode());

        runOnServer.run(session -> {
            MatcherAssert.assertThat(session.getProvider(InfinispanConnectionProvider.class).getCache(USER_SESSION_CACHE_NAME).size(),
                    greaterThan(0));
            MatcherAssert.assertThat(session.getProvider(InfinispanConnectionProvider.class).getCache(CLIENT_SESSION_CACHE_NAME).size(),
                    greaterThan(0));
        });

        // Test is only the client session is missing
        runOnServer.run(session -> session.getProvider(InfinispanConnectionProvider.class).getCache(CLIENT_SESSION_CACHE_NAME).clear());

        response = oauth.doRefreshTokenRequest(refreshTokenString);
        Assert.assertEquals(200, response.getStatusCode());

        runOnServer.run(session -> {
            MatcherAssert.assertThat(session.getProvider(InfinispanConnectionProvider.class).getCache(USER_SESSION_CACHE_NAME).size(),
                    greaterThan(0));
            MatcherAssert.assertThat(session.getProvider(InfinispanConnectionProvider.class).getCache(CLIENT_SESSION_CACHE_NAME).size(),
                    greaterThan(0));
        });

    }

    @Test
    public void refreshTokenWithAccessToken() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        String accessTokenString = tokenResponse.getAccessToken();

        AccessTokenResponse response = oauth.doRefreshTokenRequest(accessTokenString);
        Assert.assertNotEquals(200, response.getStatusCode());
    }

    @Test
    public void testDoNotResolveOfflineUserSessionIfAuthenticationSessionIsInvalidated() {
        oauth.scope("offline_access");
        try {
            testDoNotResolveUserSessionIfAuthenticationSessionIsInvalidated();
        } finally {
            oauth.scope(null);
        }
    }

    @Test
    public void testDoNotResolveUserSessionIfAuthenticationSessionIsInvalidated() {
        String realmName = KeycloakModelUtils.generateId();
        RealmsResource realmsResource = adminClient.realms();
        RealmRepresentation realm = new RealmRepresentation();
        realm.setRealm(realmName);
        realm.setEnabled(true);
        realmsResource.create(realm);
        RealmResource realmResource = realmsResource.realm(realmName);
        realm = realmResource.toRepresentation();

        String origRealm = oauth.getRealm();
        String origClientId = oauth.getClientId();
        String origClientSecret = oauth.config().getClientSecret();

        try {
            realm.setSsoSessionMaxLifespan((int) TimeUnit.MINUTES.toSeconds(2));
            realm.setSsoSessionIdleTimeout((int) TimeUnit.MINUTES.toSeconds(2));
            realm.setAccessTokenLifespan((int) TimeUnit.MINUTES.toSeconds(1));
            realmResource.update(realm);

            realmResource.clients().create(ClientBuilder.create()
                    .clientId("public-client")
                    .redirectUris("*")
                    .publicClient(true)
                    .build()).close();

            realmResource.users()
                    .create(UserBuilder.create().username("alice")
                            .firstName("alice")
                            .lastName("alice")
                            .email("alice@keycloak.org")
                            .password("alice").realmRoles("offline_access").build()).close();
            realmResource.users()
                    .create(UserBuilder.create().username("bob")
                            .firstName("bob")
                            .lastName("bob")
                            .email("bob@keycloak.org")
                            .password("bob").realmRoles("offline_access").build()).close();

            oauth.realm(realmName);
            oauth.client("public-client");

            oauth.doLogin("alice", "alice");
            String aliceCode = oauth.parseLoginResponse().getCode();
            AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(aliceCode);
            AccessToken aliceAt = oauth.verifyToken(tokenResponse.getAccessToken());

            timeOffSet.set((int) TimeUnit.MINUTES.toSeconds(2));

            oauth.doLogin("bob", "bob");
            String bobCode = oauth.parseLoginResponse().getCode();

            assertNotEquals(aliceCode, bobCode);

            tokenResponse = oauth.doAccessTokenRequest(bobCode);
            String refreshToken = tokenResponse.getRefreshToken();
            tokenResponse = oauth.doRefreshTokenRequest(refreshToken);
            AccessToken bobAt = oauth.verifyToken(tokenResponse.getAccessToken());

            assertNotEquals(aliceAt.getSessionId(), bobAt.getSessionId());
            assertEquals("bob", bobAt.getPreferredUsername());
        } finally {
            realmResource.remove();
            oauth.realm(origRealm);
            oauth.client(origClientId, origClientSecret);
        }
    }

    @Test
    public void testTimeoutWhenReUsingPreviousAuthenticationSession() {
        String realmName = KeycloakModelUtils.generateId();
        RealmsResource realmsResource = adminClient.realms();
        realmsResource.create(RealmBuilder.create().name(realmName).build());
        RealmResource realmResource = realmsResource.realm(realmName);
        RealmRepresentation realm = realmResource.toRepresentation();

        String origRealm = oauth.getRealm();
        String origClientId = oauth.getClientId();
        String origClientSecret = oauth.config().getClientSecret();

        try {
            realm.setSsoSessionMaxLifespan((int) TimeUnit.MINUTES.toSeconds(2));
            realm.setSsoSessionIdleTimeout((int) TimeUnit.MINUTES.toSeconds(2));
            realm.setAccessTokenLifespan((int) TimeUnit.MINUTES.toSeconds(1));
            realmResource.update(realm);

            realmResource.clients().create(ClientBuilder.create()
                    .clientId("public-client")
                    .redirectUris("*")
                    .publicClient(true)
                    .build()).close();

            realmResource.users()
                    .create(UserBuilder.create().username("alice")
                            .firstName("alice")
                            .lastName("alice")
                            .email("alice@keycloak.org")
                            .password("alice").realmRoles("offline_access").build()).close();
            realmResource.users()
                    .create(UserBuilder.create().username("bob")
                            .firstName("bob")
                            .lastName("bob")
                            .email("bob@keycloak.org")
                            .password("bob").realmRoles("offline_access").build()).close();

            oauth.realm(realmName);
            oauth.client("public-client");

            oauth.openLoginForm();

            Cookie authSessionCookie = driver.cookies().get(CookieType.AUTH_SESSION_ID.getName());

            oauth.fillLoginForm("alice", "alice");

            oauth.parseLoginResponse().getCode();
            driver.cookies().deleteAll();

            // Enforce login page to be able to delete cookies here (as appPage is on different domain)
            oauth.loginForm().prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN).open();
            driver.cookies().deleteAll();

            oauth.openLoginForm();
            driver.cookies().add(authSessionCookie);
            oauth.fillLoginForm("bob", "bob");
            Assert.assertEquals("Your login attempt timed out. Login will start from the beginning.", loginPage.getErrorMessage().orElse(null));
        } finally {
            realmResource.remove();
            oauth.realm(origRealm);
            oauth.client(origClientId, origClientSecret);
        }
    }

    /**
     * KEYCLOAK-15437
     */
    @Test
    public void tokenRefreshWithAccessTokenShouldReturnIdTokenWithAccessTokenHash() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        String refreshToken = tokenResponse.getRefreshToken();

        AccessTokenResponse response = oauth.doRefreshTokenRequest(refreshToken);
        Assert.assertEquals(200, response.getStatusCode());
        IDToken idToken = oauth.verifyToken(response.getIdToken());
        Assert.assertNotNull(idToken.getAccessTokenHash(), "AccessTokenHash should not be null after token refresh");
    }

    public static void assertScopes(String expectedScope, String receivedScope) {
        Collection<String> expectedScopes = Arrays.stream(expectedScope.split(" ")).sorted().toList();
        Collection<String> receivedScopes = Arrays.stream(receivedScope.split(" ")).sorted().toList();
        assertTrue(expectedScopes.containsAll(receivedScopes) && receivedScopes.containsAll(expectedScopes),
                "Not matched. Expected scopes: " + expectedScopes + ", Received scopes: " + receivedScopes);
    }

    @Test
    public void refreshTokenReuseTokenWithoutRefreshTokensRevokedWithLessScopes() {
        //add phone,address as optional scope and request them
        ClientScopeRepresentation phoneScope = findClientScopeByName("phone");
        ClientScopeRepresentation addressScope = findClientScopeByName("address");

        oauth.clientResource().addOptionalClientScope(phoneScope.getId());
        oauth.clientResource().addOptionalClientScope(addressScope.getId());

        try {
            oauth.doLogin("test-user@localhost", "password");

            oauth.parseLoginResponse().getCode();

            String optionalScope = "phone address";
            oauth.scope(optionalScope);
            AccessTokenResponse response1 = oauth.doPasswordGrantRequest("test-user@localhost", "password");
            RefreshToken refreshToken1 = oauth.parseRefreshToken(response1.getRefreshToken());
            assertScopes("openid basic email roles service_account web-origins acr profile address phone",  refreshToken1.getScope());

            timeOffSet.set(2);

            String scope = "email phone";
            oauth.scope(scope);
            AccessTokenResponse response2 = oauth.doRefreshTokenRequest(response1.getRefreshToken());
            assertEquals(200, response2.getStatusCode());
            assertScopes("openid email phone profile",  response2.getScope());
            RefreshToken refreshToken2 = oauth.parseRefreshToken(response2.getRefreshToken());
            assertNotNull(refreshToken2);
            assertScopes("openid acr roles phone address email profile basic service_account web-origins",  refreshToken2.getScope());

        } finally {
            oauth.scope(null);
            oauth.clientResource().removeOptionalClientScope(phoneScope.getId());
            oauth.clientResource().removeOptionalClientScope(addressScope.getId());
        }
    }

    @Test
    public void refreshTokenRetainsOpenidScopeWhenOmittedInRefreshRequest() {
        try {
            oauth.scope("openid profile");
            oauth.doLogin("test-user@localhost", "password");

            String code = oauth.parseLoginResponse().getCode();

            AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
            assertEquals(200, tokenResponse.getStatusCode());
            assertScopes("openid email profile", tokenResponse.getScope());

            RefreshToken initialRefreshToken = oauth.parseRefreshToken(tokenResponse.getRefreshToken());
            assertNotNull(initialRefreshToken);
            assertScopes("openid basic email roles service_account web-origins acr profile", initialRefreshToken.getScope());

            timeOffSet.set(2);

            oauth.scope("profile");
            AccessTokenResponse refreshResponse = oauth.doRefreshTokenRequest(tokenResponse.getRefreshToken());
            assertEquals(200, refreshResponse.getStatusCode());

            assertScopes("openid email profile", refreshResponse.getScope());

            UserInfoResponse userInfoResponse = oauth.doUserInfoRequest(refreshResponse.getAccessToken());
            assertEquals(200, userInfoResponse.getStatusCode());

            RefreshToken refreshedRefreshToken = oauth.parseRefreshToken(refreshResponse.getRefreshToken());
            assertNotNull(refreshedRefreshToken);
            assertScopes("openid basic email roles service_account web-origins acr profile", refreshedRefreshToken.getScope());
        } finally {
            oauth.scope(null);
        }
    }

    @Test
    public void refreshTokenRetainsOpenidScopeAfterClientSessionScopeNoteOverwritten() {
        try {
            AuthorizationEndpointResponse initialAuthResponse = oauth.loginForm()
                    .scope("openid profile")
                    .doLogin("test-user@localhost", "password");
            assertNotNull(initialAuthResponse.getCode());

            AccessTokenResponse initialTokenResponse = oauth.doAccessTokenRequest(initialAuthResponse.getCode());
            assertEquals(200, initialTokenResponse.getStatusCode());
            assertScopes("openid email profile", initialTokenResponse.getScope());

            RefreshToken initialRefreshToken = oauth.parseRefreshToken(initialTokenResponse.getRefreshToken());
            assertNotNull(initialRefreshToken);
            assertScopes("openid basic email roles service_account web-origins acr profile", initialRefreshToken.getScope());

            AuthorizationEndpointResponse laterAuthResponse = oauth.loginForm()
                    .scope("profile")
                    .doLoginWithCookie();
            assertNotNull(laterAuthResponse.getCode());

            AccessTokenResponse laterTokenResponse = oauth.doAccessTokenRequest(laterAuthResponse.getCode());
            assertEquals(200, laterTokenResponse.getStatusCode());
            assertScopes("email profile", laterTokenResponse.getScope());

            timeOffSet.set(2);

            oauth.scope("profile");
            AccessTokenResponse refreshResponse = oauth.doRefreshTokenRequest(initialTokenResponse.getRefreshToken());
            assertEquals(200, refreshResponse.getStatusCode());
            assertScopes("openid email profile", refreshResponse.getScope());

            assertNotNull(refreshResponse.getIdToken());
            IDToken refreshedIdToken = oauth.verifyToken(refreshResponse.getIdToken(), IDToken.class);
            assertEquals(user.getId(), refreshedIdToken.getSubject());
            assertNull(refreshedIdToken.getNonce());
            assertNotNull(refreshedIdToken.getAccessTokenHash());
            assertEquals(HashUtils.accessTokenHash(Algorithm.RS256, refreshResponse.getAccessToken()), refreshedIdToken.getAccessTokenHash());
            assertNotEquals(HashUtils.accessTokenHash(Algorithm.RS256, initialTokenResponse.getAccessToken()), refreshedIdToken.getAccessTokenHash());

            UserInfoResponse userInfoResponse = oauth.doUserInfoRequest(refreshResponse.getAccessToken());
            assertEquals(200, userInfoResponse.getStatusCode());

            RefreshToken refreshedRefreshToken = oauth.parseRefreshToken(refreshResponse.getRefreshToken());
            assertNotNull(refreshedRefreshToken);
            assertScopes("openid basic email roles service_account web-origins acr profile", refreshedRefreshToken.getScope());
        } finally {
            oauth.scope(null);
        }
    }

    @Test
    public void refreshTokenReuseTokenScopeParameterNotInRefreshToken() {
        try {
            //scope parameter consists scope that is not part of scope refresh token => error thrown
            oauth.doLogin("test-user@localhost", "password");

            String code = oauth.parseLoginResponse().getCode();

            AccessTokenResponse response1 = oauth.doAccessTokenRequest(code);
            RefreshToken refreshToken1 = oauth.parseRefreshToken(response1.getRefreshToken());
            assertScopes("openid basic email roles service_account web-origins acr profile",  refreshToken1.getScope());

            timeOffSet.set(2);

            String scope = "openid email ssh_public_key";
            oauth.scope(scope);
            AccessTokenResponse response2 = oauth.doRefreshTokenRequest(response1.getRefreshToken());
            assertEquals(400, response2.getStatusCode());
            assertEquals(OAuthErrorException.INVALID_SCOPE, response2.getError());

        } finally {
            oauth.scope(null);
        }
    }

    private ClientScopeRepresentation findClientScopeByName(String name) {
        return realm.admin().clientScopes().findAll().stream()
                .filter((ClientScopeRepresentation clientScope) -> name.equals(clientScope.getName()))
                .findFirst().get();
    }

    @Test
    public void refreshWithOptionalClientScopeWithIncludeInTokenScopeDisabled() {
        //set roles client scope as optional
        ClientScopeRepresentation rolesScope = findClientScopeByName(OIDCLoginProtocolFactory.ROLES_SCOPE);
        oauth.clientResource().removeDefaultClientScope(rolesScope.getId());
        oauth.clientResource().addOptionalClientScope(rolesScope.getId());

        try {
            oauth.scope("roles");
            oauth.doLogin("test-user@localhost", "password");

            String code = oauth.parseLoginResponse().getCode();

            AccessTokenResponse response = oauth.doAccessTokenRequest(code);
            AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
            RefreshToken refreshToken = oauth.parseRefreshToken(response.getRefreshToken());

            assertScopes("openid email profile",  accessToken.getScope());
            assertScopes("openid basic email roles service_account web-origins acr profile",  refreshToken.getScope());

            Assert.assertNotNull(accessToken.getRealmAccess());
            Assert.assertNotNull(accessToken.getResourceAccess());

            oauth.scope(null);

            response = oauth.doRefreshTokenRequest(response.getRefreshToken());

            accessToken = oauth.verifyToken(response.getAccessToken());
            refreshToken = oauth.parseRefreshToken(response.getRefreshToken());

            assertScopes("openid email profile",  accessToken.getScope());
            assertScopes("openid basic email roles service_account web-origins acr profile",  refreshToken.getScope());

            Assert.assertNotNull(accessToken.getRealmAccess());
            Assert.assertNotNull(accessToken.getResourceAccess());

        } finally {
            oauth.clientResource().removeOptionalClientScope(rolesScope.getId());
            oauth.clientResource().addDefaultClientScope(rolesScope.getId());
        }
    }

    private void processExpectedValidRefresh(String sessionId, RefreshToken requestToken, String refreshToken) {
        AccessTokenResponse response2 = oauth.doRefreshTokenRequest(refreshToken);
        assertEquals(200, response2.getStatusCode());
        EventAssertion.assertSuccess(events.poll())
                .sessionId(sessionId)
                .details(Details.REFRESH_TOKEN_ID, requestToken.getId())
                .type(EventType.REFRESH_TOKEN);
    }


    @Test
    public void refreshTokenClientDisabled() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String refreshTokenString = response.getRefreshToken();
        events.clear();

        realm.updateClientWithCleanup(oauth.clientResource().toRepresentation().getClientId(), c -> c.enabled(false));

        response = oauth.doRefreshTokenRequest(refreshTokenString);

        assertEquals(401, response.getStatusCode());
        assertEquals("invalid_client", response.getError());

        EventAssertion.assertError(events.poll())
                .type(EventType.REFRESH_TOKEN_ERROR)
                .error(Errors.CLIENT_DISABLED);
    }

    @Test
    public void refreshTokenUserSessionRemoved() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        String sessionId = tokenResponse.getSessionState();

        events.clear();

        realm.admin().deleteSession(sessionId, false);

        tokenResponse = oauth.doRefreshTokenRequest(tokenResponse.getRefreshToken());

        assertEquals(400, tokenResponse.getStatusCode());
        assertNull(tokenResponse.getAccessToken());
        assertNull(tokenResponse.getRefreshToken());

        EventAssertion.assertError(events.poll())
                .type(EventType.REFRESH_TOKEN_ERROR)
                .error(Errors.INVALID_TOKEN);

        events.clear();
    }

    @Test
    public void refreshTokenAfterUserLogoutAndLoginAgain() {
        String refreshToken1 = loginAndForceNewLoginPage();

        oauth.doLogout(refreshToken1);
        events.clear();


        // Continue with login
        timeOffSet.set(2);
        driver.navigate().refresh();
        oauth.fillLoginForm("test-user@localhost", "password");

        AccessTokenResponse tokenResponse2;
        String code = oauth.parseLoginResponse().getCode();
        tokenResponse2 = oauth.doAccessTokenRequest(code);

        // Now try refresh with the original refreshToken1 created in logged-out userSession. It should fail
        AccessTokenResponse responseReuseExceeded = oauth.doRefreshTokenRequest(refreshToken1);
        assertEquals(400, responseReuseExceeded.getStatusCode());

        // Finally try with valid refresh token
        responseReuseExceeded = oauth.doRefreshTokenRequest(tokenResponse2.getRefreshToken());
        assertEquals(200, responseReuseExceeded.getStatusCode());
    }

    @Test
    public void refreshTokenAfterAdminLogoutAllAndLoginAgain() {
        String refreshToken1 = loginAndForceNewLoginPage();

        realm.admin().logoutAll();
        events.clear();

        // Continue with login
        timeOffSet.set(2);
        driver.navigate().refresh();
        oauth.fillLoginForm("test-user@localhost", "password");

        AccessTokenResponse tokenResponse2;
        String code = oauth.parseLoginResponse().getCode();
        tokenResponse2 = oauth.doAccessTokenRequest(code);

        // Now try refresh with the original refreshToken1 created in logged-out userSession. It should fail
        AccessTokenResponse responseReuseExceeded = oauth.doRefreshTokenRequest(refreshToken1);
        assertEquals(400, responseReuseExceeded.getStatusCode());

        // Finally try with valid refresh token
        responseReuseExceeded = oauth.doRefreshTokenRequest(tokenResponse2.getRefreshToken());
        assertEquals(200, responseReuseExceeded.getStatusCode());
    }

    @Test
    public void refreshTokenAfterUserAdminLogoutEndpointAndLoginAgain() {
        String refreshToken1 = loginAndForceNewLoginPage();
        user.admin().logout();

        try {
            // Continue with login
            timeOffSet.set(2);
            driver.navigate().refresh();
            oauth.fillLoginForm("test-user@localhost", "password");

            AccessTokenResponse tokenResponse2;
            String code = oauth.parseLoginResponse().getCode();
            tokenResponse2 = oauth.doAccessTokenRequest(code);

            // Now try refresh with the original refreshToken1 created in logged-out userSession. It should fail
            AccessTokenResponse responseReuseExceeded = oauth.doRefreshTokenRequest(refreshToken1);
            assertEquals(400, responseReuseExceeded.getStatusCode());

            // Finally try with valid refresh token
            responseReuseExceeded = oauth.doRefreshTokenRequest(tokenResponse2.getRefreshToken());
            assertEquals(200, responseReuseExceeded.getStatusCode());
        } finally {
            // Need to reset not-before of user, which was updated during user.logout()
            UserRepresentation userRep = user.admin().toRepresentation();
            userRep.setNotBefore(0);
            user.admin().update(userRep);
        }
    }


    @Test
    public void testCheckSsl() {
        try {
            AccessTokenResponse tokenResponse = oauth.doPasswordGrantRequest("test-user@localhost", "password");
            String refreshToken = tokenResponse.getRefreshToken();
            assertNotNull(refreshToken);

            if (!oauth.getEndpoints().getIssuer().startsWith("https://")) {   // test checkSsl
                RealmRepresentation realmRep = realm.admin().toRepresentation();
                String origSslRequired = realmRep.getSslRequired();
                realmRep.setSslRequired(SslRequired.ALL.toString());
                realm.admin().update(realmRep);

                try {
                    AccessTokenResponse response = oauth.doRefreshTokenRequest(refreshToken);
                    assertEquals(403, response.getStatusCode());
                    assertEquals(INVALID_REQUEST, response.getError());
                    assertEquals("HTTPS required", response.getErrorDescription());
                } finally {
                    realmRep.setSslRequired(origSslRequired);
                    realm.admin().update(realmRep);
                }
            }

            AccessTokenResponse response = oauth.doRefreshTokenRequest(refreshToken);
            assertEquals(200, response.getStatusCode());
            assertNotNull(response.getRefreshToken());
        } finally {
            events.clear();
        }

    }

    @Test
    public void refreshTokenUserDisabled() {
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String sessionId = response.getSessionState();

        String refreshTokenString = response.getRefreshToken();
        assertNotNull(refreshTokenString);
        events.clear();

        UserRepresentation userRep = user.admin().toRepresentation();

        try {
            userRep.setEnabled(false);
            user.admin().update(userRep);

            response = oauth.doRefreshTokenRequest(refreshTokenString);
            assertEquals(400, response.getStatusCode());
            assertEquals("invalid_grant", response.getError());

            EventAssertion.assertError(events.poll())
                    .type(EventType.REFRESH_TOKEN_ERROR)
                    .sessionId(sessionId)
                    .error(Errors.INVALID_TOKEN);
        } finally {
            userRep.setEnabled(true);
            user.admin().update(userRep);
        }
    }

    @Test
    public void refreshTokenUserDeleted() {
        UserBuilder newUser = UserBuilder.create()
                .username("temp-user@localhost")
                .password("password")
                .name("First", "Last")
                .email("temp-user@localhost")
                .enabled(true);
        UserRepresentation rep = newUser.build();
        String userId = ApiUtil.getCreatedId(realm.admin().users().create(rep));

        oauth.doLogin("temp-user@localhost", "password");
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        String sessionId = response.getSessionState();

        String refreshTokenString = response.getRefreshToken();
        assertNotNull(refreshTokenString);
        events.clear();

        realm.admin().users().delete(userId).close();

        response = oauth.doRefreshTokenRequest(refreshTokenString);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        EventAssertion.assertError(events.poll())
                .type(EventType.REFRESH_TOKEN_ERROR)
                .userId(null)
                .sessionId(sessionId)
                .error(Errors.INVALID_TOKEN);
    }

    @Test
    public void refreshTokenServiceAccount() {
        String origClientId = oauth.config().getClientId();
        String origClientSecret = oauth.config().getClientSecret();
        try {
            AccessTokenResponse response = oauth.client("service-account-app", "secret").doClientCredentialsGrantAccessTokenRequest();
            assertNotNull(response.getRefreshToken());
            response = oauth.doRefreshTokenRequest(response.getRefreshToken());
            assertNotNull(response.getRefreshToken());
        } finally {
            oauth.client(origClientId, origClientSecret);
        }
    }

    @Test
    public void refreshTokenRequestNoRefreshToken() {
        ClientRepresentation client = oauth.clientResource().toRepresentation();
        oauth.doLogin("test-user@localhost", "password");

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);

        String refreshTokenString = tokenResponse.getRefreshToken();

        client.getAttributes().put(OIDCConfigAttributes.USE_REFRESH_TOKEN, "false");
        oauth.clientResource().update(client);

        try {

            AccessTokenResponse response = oauth.doRefreshTokenRequest(refreshTokenString);

            assertNotNull(response.getAccessToken());
            assertNull(response.getRefreshToken());
        } finally {
            client.getAttributes().put(OIDCConfigAttributes.USE_REFRESH_TOKEN, "true");
            oauth.clientResource().update(client);
        }
    }

    @Test
    public void tokenRefreshRequest_ClientRS384_RealmRS384() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.RS384, Algorithm.RS384);
    }

    @Test
    public void tokenRefreshRequest_ClientRS512_RealmRS256() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.RS512, Algorithm.RS256);
    }

    @Test
    public void tokenRefreshRequest_ClientES256_RealmRS256() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.ES256, Algorithm.RS256);
    }

    @Test
    public void tokenRefreshRequest_ClientES384_RealmES384() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.ES384, Algorithm.ES384);
    }

    @Test
    public void tokenRefreshRequest_ClientES512_RealmRS256() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.ES512, Algorithm.RS256);
    }

    @Test
    public void tokenRefreshRequest_ClientPS256_RealmRS256() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.PS256, Algorithm.RS256);
    }

    @Test
    public void tokenRefreshRequest_ClientPS384_RealmES384() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.PS384, Algorithm.ES384);
    }

    @Test
    public void tokenRefreshRequest_ClientPS512_RealmPS256() throws Exception {
        conductTokenRefreshRequest(Constants.INTERNAL_SIGNATURE_ALGORITHM, Algorithm.PS512, Algorithm.PS256);
    }

    @Test
    public void refreshTokenWithRealmNotBeforeAndClientNotBefore() {
        //Test that refresh token respects realm notBefore even when client notBefore is set
        oauth.doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .userId(user.getId())
                .clientId("test-app")
                .hasSessionId()
                .type(EventType.LOGIN);

        String sessionId = loginEvent.getSessionId();

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        String refreshToken = tokenResponse.getRefreshToken();

        EventAssertion.assertSuccess(events.poll())
                .userId(user.getId())
                .sessionId(sessionId)
                .clientId("test-app")
                .type(EventType.CODE_TO_TOKEN);

        int currentTime = (int) (System.currentTimeMillis() / 1000);

        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        int originalClientNotBefore = clientRep.getNotBefore() != null ? clientRep.getNotBefore() : 0;

        try {
            //Test realm notBefore with client notBefore both set
            // Set client notBefore to past
            clientRep.setNotBefore(currentTime - 100);
            oauth.clientResource().update(clientRep);

            tokenResponse = oauth.doRefreshTokenRequest(refreshToken);
            assertEquals(200, tokenResponse.getStatusCode());

            // Set realm notBefore to future
            RealmRepresentation realmRep = realm.admin().toRepresentation();
            int originalRealmNotBefore = realmRep.getNotBefore() != null ? realmRep.getNotBefore() : 0;
            try {
                realmRep.setNotBefore(currentTime + 100);
                realm.admin().update(realmRep);

                tokenResponse = oauth.doRefreshTokenRequest(refreshToken);
                assertEquals(400, tokenResponse.getStatusCode());
                assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());
            } finally {
                realmRep.setNotBefore(originalRealmNotBefore);
                realm.admin().update(realmRep);
            }

        } finally {
            clientRep.setNotBefore(originalClientNotBefore);
            oauth.clientResource().update(clientRep);
        }
    }

    @Test
    public void refreshTokenClientNotBeforeNotBypassedByOlderRealmNotBefore() {
        // Obtain a refresh token
        oauth.doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .userId(user.getId())
                .clientId("test-app")
                .hasSessionId()
                .type(EventType.LOGIN);

        String sessionId = loginEvent.getSessionId();
        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        String refreshToken = tokenResponse.getRefreshToken();

        EventAssertion.assertSuccess(events.poll())
                .userId(user.getId())
                .sessionId(sessionId)
                .clientId("test-app")
                .type(EventType.CODE_TO_TOKEN);

        int currentTime = (int) (System.currentTimeMillis() / 1000);

        RealmRepresentation realmRep = realm.admin().toRepresentation();
        int originalRealmNotBefore = realmRep.getNotBefore() != null ? realmRep.getNotBefore() : 0;

        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        int originalClientNotBefore = clientRep.getNotBefore() != null ? clientRep.getNotBefore() : 0;

        try {
            // Set realm notBefore to the past
            realmRep.setNotBefore(currentTime - 200);
            realm.admin().update(realmRep);

            tokenResponse = oauth.doRefreshTokenRequest(refreshToken);
            assertEquals(200, tokenResponse.getStatusCode(), "Token should be valid when only an older realm notBefore is set");

            //set the client nbf
            clientRep.setNotBefore(currentTime + 100);
            oauth.clientResource().update(clientRep);

            // The token was issued before clientNotBefore, must be rejected
            tokenResponse = oauth.doRefreshTokenRequest(refreshToken);
            assertEquals(400, tokenResponse.getStatusCode());
            assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());

        } finally {
            realmRep.setNotBefore(originalRealmNotBefore);
            realm.admin().update(realmRep);

            clientRep.setNotBefore(originalClientNotBefore);
            oauth.clientResource().update(clientRep);
        }
    }

    private void conductTokenRefreshRequest(String expectedRefreshAlg, String expectedAccessAlg, String expectedIdTokenAlg) throws Exception {
        try {
            // Realm setting is used for ID Token signature algorithm
            changeRealmTokenSignatureProvider(expectedIdTokenAlg);
            changeClientAccessTokenSignatureProvider(expectedAccessAlg);
            refreshToken(expectedRefreshAlg, expectedAccessAlg, expectedIdTokenAlg);
        } finally {
            changeRealmTokenSignatureProvider(Constants.DEFAULT_SIGNATURE_ALGORITHM);
            changeClientAccessTokenSignatureProvider(Constants.DEFAULT_SIGNATURE_ALGORITHM);
        }
    }

    private void changeRealmTokenSignatureProvider(String toSigAlgName) {
        RealmRepresentation rep = realm.admin().toRepresentation();
        log.tracef("change realm test signature algorithm from %s to %s", rep.getDefaultSignatureAlgorithm(), toSigAlgName);
        rep.setDefaultSignatureAlgorithm(toSigAlgName);
        realm.admin().update(rep);
    }

    private void changeClientAccessTokenSignatureProvider(String toSigAlgName) {
        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        log.tracef("change client %s access token signature algorithm from %s to %s", clientRep.getClientId(), clientRep.getAttributes().get(OIDCConfigAttributes.ACCESS_TOKEN_SIGNED_RESPONSE_ALG), toSigAlgName);
        clientRep.getAttributes().put(OIDCConfigAttributes.ACCESS_TOKEN_SIGNED_RESPONSE_ALG, toSigAlgName);
        oauth.clientResource().update(clientRep);
    }

    private void refreshToken(String expectedRefreshAlg, String expectedAccessAlg, String expectedIdTokenAlg) throws Exception {
        oauth.doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .userId(user.getId())
                .clientId("test-app")
                .hasSessionId()
                .type(EventType.LOGIN);

        String sessionId = loginEvent.getSessionId();

        String code = oauth.parseLoginResponse().getCode();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);

        JWSHeader header = new JWSInput(tokenResponse.getAccessToken()).getHeader();
        assertEquals(expectedAccessAlg, header.getAlgorithm().name());
        assertEquals("JWT", header.getType());
        assertNull(header.getContentType());

        header = new JWSInput(tokenResponse.getIdToken()).getHeader();
        assertEquals(expectedIdTokenAlg, header.getAlgorithm().name());
        assertEquals("JWT", header.getType());
        assertNull(header.getContentType());

        header = new JWSInput(tokenResponse.getRefreshToken()).getHeader();
        assertEquals(expectedRefreshAlg, header.getAlgorithm().name());
        assertEquals("JWT", header.getType());
        assertNull(header.getContentType());

        AccessToken token = oauth.verifyToken(tokenResponse.getAccessToken());
        String refreshTokenString = tokenResponse.getRefreshToken();
        RefreshToken refreshToken = oauth.parseRefreshToken(refreshTokenString);

        EventRepresentation tokenEvent = events.poll();
        EventAssertion.assertSuccess(tokenEvent)
                .userId(user.getId())
                .sessionId(sessionId)
                .hasCodeId()
                .clientId("test-app")
                .type(EventType.CODE_TO_TOKEN);

        assertNotNull(refreshTokenString);

        assertEquals("Bearer", tokenResponse.getTokenType());

        assertEquals(sessionId, refreshToken.getSessionId());

        AccessTokenResponse response = oauth.doRefreshTokenRequest(refreshTokenString);
        if (response.getError() != null || response.getErrorDescription() != null) {
            log.debugf("Refresh token error: %s, error description: %s", response.getError(), response.getErrorDescription());
        }

        AccessToken refreshedToken = oauth.verifyToken(response.getAccessToken());
        RefreshToken refreshedRefreshToken = oauth.parseRefreshToken(response.getRefreshToken());

        assertEquals(200, response.getStatusCode());

        assertEquals(sessionId, refreshedToken.getSessionId());
        assertEquals(sessionId, refreshedRefreshToken.getSessionId());

        Assert.assertNotEquals(token.getId(), refreshedToken.getId());
        Assert.assertNotEquals(refreshToken.getId(), refreshedRefreshToken.getId());

        assertEquals("Bearer", response.getTokenType());

        Assert.assertEquals(user.getId(), refreshedToken.getSubject());

        EventRepresentation refreshEvent = events.poll();
        EventAssertion.assertSuccess(refreshEvent)
                .userId(user.getId())
                .sessionId(sessionId)
                .details(Details.REFRESH_TOKEN_ID, refreshToken.getId())
                .details(Details.UPDATED_REFRESH_TOKEN_ID, refreshedRefreshToken.getId())
                .clientId("test-app")
                .type(EventType.REFRESH_TOKEN);
    }

    private String loginAndForceNewLoginPage() {
        oauth.doLogin("test-user@localhost", "password");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .userId(user.getId())
                .clientId("test-app")
                .hasSessionId()
                .type(EventType.LOGIN);

        String sessionId = loginEvent.getSessionId();

        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);

        EventAssertion.assertSuccess(events.poll())
                .type(EventType.CODE_TO_TOKEN);

        // Assert refresh successful
        String refreshToken = tokenResponse.getRefreshToken();
        RefreshToken refreshTokenParsed1 = oauth.parseRefreshToken(tokenResponse.getRefreshToken());
        processExpectedValidRefresh(sessionId, refreshTokenParsed1, refreshToken);

        // Open the tab with prompt=login. AuthenticationSession will be created with same ID like userSession
        oauth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                .open();

        loginPage.assertCurrent();
        Assert.assertEquals("test-user@localhost", loginPage.getAttemptedUsername());

        return refreshToken;
    }
}
