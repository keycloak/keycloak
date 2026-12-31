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
package org.keycloak.tests.oauth;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.infinispan.util.InfinispanUtils;
import org.keycloak.models.CibaConfig;
import org.keycloak.models.OAuth2DeviceCodeModel;
import org.keycloak.models.OAuth2DeviceUserCodeModel;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.grants.ciba.channel.AuthenticationChannelResponse;
import org.keycloak.protocol.oidc.grants.ciba.channel.CIBAAuthenticationRequest;
import org.keycloak.protocol.oidc.grants.ciba.endpoints.ClientNotificationEndpointRequest;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.CibaProvider;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectCibaProvider;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.ciba.AuthenticationRequestAcknowledgement;

import org.infinispan.container.entries.CacheEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CIBA ping requests store two {@code actionTokens} keys. Approve and deny replace only the
 * device-code key, and that write keeps the time still left. The realm keeps the default CIBA
 * policy. {@link Time#setOffset(int)} moves the server clock instead of sleeping.
 */
@KeycloakIntegrationTest(config = CibaAuthenticationRequestCacheTest.CibaServerConfig.class)
public class CibaAuthenticationRequestCacheTest {

    /** Cache lifespan is {@code expiresIn + interval + 10}, matching {@code storeAuthenticationRequest}. */
    private static final int EXPIRES_IN_SECONDS = CibaConfig.DEFAULT_CIBA_POLICY_EXPIRES_IN;
    private static final int INTERVAL_SECONDS = CibaConfig.DEFAULT_CIBA_POLICY_INTERVAL;
    private static final int CACHE_LIFESPAN_SECONDS = EXPIRES_IN_SECONDS + INTERVAL_SECONDS + 10;

    private static final int LATE_OFFSET_SECONDS = 40;
    private static final int PAST_EXPIRATION_OFFSET_SECONDS = EXPIRES_IN_SECONDS + 1;
    private static final int PAST_CACHE_OFFSET_SECONDS = CACHE_LIFESPAN_SECONDS + 1;

    private static final String CLIENT_ID = "ciba-ping-client";
    private static final String CLIENT_SECRET = "password";
    private static final String USERNAME = "test-user@localhost";

    @InjectRealm(config = CibaRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient(config = PingClientConfig.class)
    OAuthClient oauth;

    @InjectCibaProvider
    CibaProvider ciba;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests.oauth")
    RunOnServerClient runOnServer;

    @BeforeEach
    public void assumeEmbeddedActionTokens() {
        Assumptions.assumeTrue(embeddedActionTokens(), "actionTokens lifespan is read from the embedded cache");
        Assertions.assertFalse(realm.admin().users().search(USERNAME).isEmpty());
    }

    @AfterEach
    public void resetTime() {
        setOffset(0);
    }

    @Test
    public void deniedRequestExpiresOnOriginalDeadline() throws Exception {
        try {
            String authReqId = start("denied-ping", "denied-token");
            Map<String, Object> before = readState(authReqId);
            assertOriginalPut(before);

            setOffset(LATE_OFFSET_SECONDS);
            String bearerToken = bearerToken("denied-ping");
            Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                    callback(bearerToken, AuthenticationChannelResponse.Status.UNAUTHORIZED));
            ClientNotificationEndpointRequest notification = ciba.getPushedCibaClientNotification("denied-token");
            Assertions.assertEquals(authReqId, notification.getAuthReqId());

            Map<String, Object> denied = readState(authReqId);
            Assertions.assertEquals(Boolean.TRUE, denied.get("devicePresent"));
            Assertions.assertEquals(Boolean.TRUE, denied.get("deviceDenied"));
            Assertions.assertEquals("", denied.get("userSessionId"));
            assertKeepsRemainingLifespan(before, denied);

            AccessTokenResponse tokenResponse = oauth.ciba().doBackchannelAuthenticationTokenRequest(authReqId);
            Assertions.assertFalse(tokenResponse.isSuccess());
            Assertions.assertEquals(OAuthErrorException.ACCESS_DENIED, tokenResponse.getError());

            Map<String, Object> afterToken = readState(authReqId);
            Assertions.assertEquals(Boolean.TRUE, afterToken.get("devicePresent"));
            Assertions.assertEquals(Boolean.TRUE, afterToken.get("deviceDenied"));
            Assertions.assertTrue(lifespan(afterToken, "deviceLifespan") > 0);
            Assertions.assertTrue(lifespan(afterToken, "deviceLifespan") <= lifespan(denied, "deviceLifespan"),
                    "access_denied must not extend the lifespan");
            assertFinitePollingKey(afterToken);

            setOffset(PAST_CACHE_OFFSET_SECONDS);
            assertGone(readState(authReqId));
        } finally {
            setOffset(0);
        }
    }

    @Test
    public void approvedRequestExpiresWhenNeverPolled() throws Exception {
        try {
            String authReqId = start("approved-ping", "approved-token");
            Map<String, Object> before = readState(authReqId);
            assertOriginalPut(before);

            setOffset(LATE_OFFSET_SECONDS);
            Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                    callback(bearerToken("approved-ping"), AuthenticationChannelResponse.Status.SUCCEED));

            Map<String, Object> approved = readState(authReqId);
            Assertions.assertEquals(Boolean.TRUE, approved.get("devicePresent"));
            Assertions.assertNotEquals(Boolean.TRUE, approved.get("deviceDenied"));
            Assertions.assertFalse(((String) approved.get("userSessionId")).isEmpty());
            assertKeepsRemainingLifespan(before, approved);

            setOffset(PAST_CACHE_OFFSET_SECONDS);
            assertGone(readState(authReqId));
        } finally {
            setOffset(0);
        }
    }

    @Test
    public void issuedTokenRemovesDeviceCodeAndUserCodeExpires() throws Exception {
        try {
            String authReqId = start("issued-ping", "issued-token");
            Map<String, Object> before = readState(authReqId);
            assertOriginalPut(before);

            Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                    callback(bearerToken("issued-ping"), AuthenticationChannelResponse.Status.SUCCEED));
            AccessTokenResponse tokenResponse = oauth.ciba().doBackchannelAuthenticationTokenRequest(authReqId);
            Assertions.assertTrue(tokenResponse.isSuccess(), tokenResponse.getError());

            Map<String, Object> issued = readState(authReqId);
            Assertions.assertEquals(Boolean.FALSE, issued.get("devicePresent"));
            Assertions.assertEquals(Boolean.TRUE, issued.get("userPresent"));
            Assertions.assertEquals(lifespan(before, "userLifespan"), lifespan(issued, "userLifespan"));
            Assertions.assertTrue(lifespan(issued, "userLifespan") > 0);

            setOffset(PAST_CACHE_OFFSET_SECONDS);
            assertGone(readState(authReqId));
        } finally {
            setOffset(0);
        }
    }

    @Test
    public void unansweredRequestExpiresOnOriginalPut() throws Exception {
        try {
            String authReqId = start("unanswered-ping", "unanswered-token");
            assertOriginalPut(readState(authReqId));

            setOffset(PAST_CACHE_OFFSET_SECONDS);
            assertGone(readState(authReqId));
        } finally {
            setOffset(0);
        }
    }

    @Test
    public void expiredPollLeavesEntryUntilCacheLifespan() throws Exception {
        try {
            String authReqId = start("expired-ping", "expired-token");
            assertOriginalPut(readState(authReqId));

            AccessTokenResponse pending = oauth.ciba().doBackchannelAuthenticationTokenRequest(authReqId);
            Assertions.assertFalse(pending.isSuccess());
            Assertions.assertEquals(OAuthErrorException.AUTHORIZATION_PENDING, pending.getError());
            Map<String, Object> whilePending = readState(authReqId);
            Assertions.assertEquals(Boolean.TRUE, whilePending.get("devicePresent"));
            assertFinitePollingKey(whilePending);

            setOffset(PAST_EXPIRATION_OFFSET_SECONDS);
            AccessTokenResponse expired = oauth.ciba().doBackchannelAuthenticationTokenRequest(authReqId);
            Assertions.assertFalse(expired.isSuccess());
            Assertions.assertEquals(OAuthErrorException.EXPIRED_TOKEN, expired.getError());
            Map<String, Object> duringGrace = readState(authReqId);
            Assertions.assertEquals(Boolean.TRUE, duringGrace.get("devicePresent"));
            Assertions.assertEquals(Boolean.TRUE, duringGrace.get("userPresent"));
            Assertions.assertTrue(lifespan(duringGrace, "deviceLifespan") > 0, "expired_token leaves the finite lifespan in place");

            setOffset(PAST_CACHE_OFFSET_SECONDS);
            assertGone(readState(authReqId));
        } finally {
            setOffset(0);
        }
    }

    @Test
    public void secondCallbackAfterApprovalRemovesBothKeys() throws Exception {
        String authReqId = start("second-callback", "second-callback-token");
        String bearer = bearerToken("second-callback");
        Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                callback(bearer, AuthenticationChannelResponse.Status.SUCCEED));
        Assertions.assertEquals(Response.Status.FORBIDDEN.getStatusCode(),
                callback(bearer, AuthenticationChannelResponse.Status.SUCCEED));
        assertGone(readState(authReqId));
    }

    private String start(String bindingMessage, String notificationToken) {
        oauth.scope("openid");
        AuthenticationRequestAcknowledgement response = oauth.ciba().backchannelAuthenticationRequest(USERNAME)
                .bindingMessage(bindingMessage)
                .clientNotificationToken(notificationToken)
                .send();
        Assertions.assertTrue(response.isSuccess(), response.getError());
        Assertions.assertNotNull(response.getAuthReqId());
        return response.getAuthReqId();
    }

    private String bearerToken(String bindingMessage) {
        CibaProvider.CibaAuthenticationChannelRequest channelRequest = ciba.getAuthChannel(bindingMessage);
        Assertions.assertNotNull(channelRequest);
        return channelRequest.getBearerToken();
    }

    private int callback(String bearerToken, AuthenticationChannelResponse.Status status) throws Exception {
        return oauth.ciba().doAuthenticationChannelCallback(bearerToken, status);
    }

    private void setOffset(int seconds) {
        runOnServer.run(session -> Time.setOffset(seconds));
    }

    private boolean embeddedActionTokens() {
        return Boolean.TRUE.equals(runOnServer.fetch(session -> InfinispanUtils.isEmbeddedInfinispan(), Boolean.class));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readState(String authReqId) {
        return runOnServer.fetch(session -> {
            CIBAAuthenticationRequest request = CIBAAuthenticationRequest.deserialize(session, authReqId);
            String deviceKey = OAuth2DeviceCodeModel.createKey(request.getId());
            String userKey = OAuth2DeviceUserCodeModel.createKey(session.getContext().getRealm(), request.getAuthResultId());
            var cache = session.getProvider(InfinispanConnectionProvider.class)
                    .<String, SingleUseObjectValueEntity>getCache(InfinispanConnectionProvider.ACTION_TOKEN_CACHE);
            Map<String, String> notes = session.singleUseObjects().get(deviceKey);
            CacheEntry<String, SingleUseObjectValueEntity> deviceEntry = cache.getAdvancedCache().getCacheEntry(deviceKey);
            CacheEntry<String, SingleUseObjectValueEntity> userEntry = cache.getAdvancedCache().getCacheEntry(userKey);
            CacheEntry<String, SingleUseObjectValueEntity> pollingEntry = cache.getAdvancedCache().getCacheEntry(deviceKey + ".polling");
            Map<String, Object> state = new HashMap<>();
            state.put("devicePresent", deviceEntry != null);
            state.put("deviceLifespan", deviceEntry == null ? 0L : deviceEntry.getLifespan());
            state.put("deviceDenied", notes != null && Boolean.parseBoolean(notes.get("denied")));
            state.put("userSessionId", notes == null || notes.get("uid") == null ? "" : notes.get("uid"));
            state.put("userPresent", userEntry != null);
            state.put("userLifespan", userEntry == null ? 0L : userEntry.getLifespan());
            state.put("pollingPresent", pollingEntry != null);
            state.put("pollingLifespan", pollingEntry == null ? 0L : pollingEntry.getLifespan());
            return state;
        }, Map.class);
    }

    private static void assertOriginalPut(Map<String, Object> state) {
        Assertions.assertEquals(Boolean.TRUE, state.get("devicePresent"));
        Assertions.assertEquals(Boolean.TRUE, state.get("userPresent"));
        Assertions.assertNotEquals(Boolean.TRUE, state.get("deviceDenied"));
        long deviceLifespan = lifespan(state, "deviceLifespan");
        Assertions.assertTrue(deviceLifespan > 0 && deviceLifespan <= TimeUnit.SECONDS.toMillis(CACHE_LIFESPAN_SECONDS),
                "the initial put uses the short CIBA lifespan");
        Assertions.assertEquals(deviceLifespan, lifespan(state, "userLifespan"));
    }

    private static void assertKeepsRemainingLifespan(Map<String, Object> before, Map<String, Object> after) {
        long updated = lifespan(after, "deviceLifespan");
        Assertions.assertTrue(updated > 0, "replace keeps a finite lifespan");
        long minimumDrop = TimeUnit.SECONDS.toMillis(LATE_OFFSET_SECONDS) / 2;
        Assertions.assertTrue(updated < lifespan(before, "deviceLifespan") - minimumDrop,
                "replace keeps the time still left instead of restarting the full lifespan");
        Assertions.assertEquals(Boolean.TRUE, after.get("userPresent"));
        Assertions.assertEquals(lifespan(before, "userLifespan"), lifespan(after, "userLifespan"),
                "the user-code key is not replaced");
    }

    private static void assertFinitePollingKey(Map<String, Object> state) {
        Assertions.assertEquals(Boolean.TRUE, state.get("pollingPresent"));
        long pollingLifespan = lifespan(state, "pollingLifespan");
        Assertions.assertTrue(pollingLifespan > 0 && pollingLifespan <= TimeUnit.SECONDS.toMillis(INTERVAL_SECONDS),
                "the polling key uses the CIBA interval");
    }

    private static void assertGone(Map<String, Object> state) {
        Assertions.assertEquals(Boolean.FALSE, state.get("devicePresent"));
        Assertions.assertEquals(Boolean.FALSE, state.get("userPresent"));
        Assertions.assertEquals(Boolean.FALSE, state.get("pollingPresent"));
    }

    private static long lifespan(Map<String, Object> state, String key) {
        return ((Number) state.get(key)).longValue();
    }

    public static class CibaServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.option("spi-ciba-auth-channel-ciba-http-auth-channel-http-authentication-channel-uri",
                            "http://localhost:8500/ciba/request-authentication-channel")
                    .spiOption("connections-infinispan", "default", "use-keycloak-time-service", "true");
        }
    }

    public static class CibaRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.users(UserBuilder.create(USERNAME)
                    .email(USERNAME)
                    .name("Test", "User")
                    .emailVerified(true)
                    .enabled(true));
        }
    }

    public static class PingClientConfig implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId(CLIENT_ID)
                    .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL)
                    .publicClient(Boolean.FALSE)
                    .secret(CLIENT_SECRET)
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_TOKEN_DELIVERY_MODE_PER_CLIENT, CibaConfig.CIBA_PING_MODE)
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, "http://localhost:8500/ciba/push-ciba-client-notification")
                    .attribute(CibaConfig.OIDC_CIBA_GRANT_ENABLED, Boolean.TRUE.toString());
        }
    }
}
