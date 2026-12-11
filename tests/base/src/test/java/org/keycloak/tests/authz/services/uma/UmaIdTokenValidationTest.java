/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package org.keycloak.tests.authz.services.uma;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

import org.keycloak.authorization.client.AuthzClient;
import org.keycloak.authorization.client.Configuration;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.SessionTimeoutHelper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.authorization.PermissionRequest;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.UserSessionManager;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ClientConfigBuilder;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.authz.services.Permission;
import org.keycloak.tests.authz.services.config.DefaultAuthzServicesServerConfig;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;
import org.keycloak.tests.common.BasicUserConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UmaIdTokenValidationTest {

    private static final String RESOURCE_NAME = "stale-id-token-resource";

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-foo")
    ManagedClient resourceServer;

    @InjectClient(config = PublicClientConfig.class, ref = "public-requesting-client")
    ManagedClient publicClient;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @BeforeEach
    public void createPermission() {
        Permission.create(resourceServer)
                .resource(RESOURCE_NAME)
                .grant();
    }

    @Test
    public void staleIdTokenRejectedAfterRealmNotBefore() {
        assertNotBeforeEnforced(notBefore -> realm.updateWithCleanup(builder -> builder.update(rep -> rep.setNotBefore(notBefore))));
    }

    @Test
    public void staleIdTokenRejectedAfterClientNotBefore() {
        assertNotBeforeEnforced(notBefore -> resourceServer.updateWithCleanup(builder -> builder.update(rep -> rep.setNotBefore(notBefore))));
    }

    @Test
    public void staleIdTokenRejectedAfterUserNotBefore() {
        String userId = user.getId();
        assertNotBeforeEnforced(notBefore -> runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            session.users().setNotBeforeForUser(realm, session.users().getUserById(realm, userId), notBefore);
        }));
    }

    @ParameterizedTest(name = "realm offset={0}, client offset={1}, user offset={2}, accepted={3}")
    @CsvSource({
            "1, -1, -2, false",
            "-1, 1, -2, false",
            "-1, -2, 1, false",
            "0, -1, -2, true",
            "-1, 0, -2, true",
            "-1, -2, 0, true"
    })
    public void idTokenRespectsAllNotBeforePolicies(int realmOffset, int clientOffset, int userOffset, boolean accepted) {
        String idTokenString = obtainIdToken();
        int issuedAt = oauth.parseToken(idTokenString, IDToken.class).getIat().intValue();
        assertRptIssued(idTokenString);

        String clientId = resourceServer.getId();
        String userId = user.getId();
        // Set cutoffs directly to keep the user session active.
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            realm.setNotBefore(issuedAt + realmOffset);
            realm.getClientById(clientId).setNotBefore(issuedAt + clientOffset);
            session.users().setNotBeforeForUser(realm, session.users().getUserById(realm, userId), issuedAt + userOffset);
        });
        timeOffSet.set(Duration.ofSeconds(2));

        if (accepted) {
            assertRptIssued(idTokenString);
        } else {
            assertRptRejected(idTokenString);
        }
    }

    @ParameterizedTest(name = "public client={0}")
    @ValueSource(booleans = {false, true})
    public void idTokenAcceptedWithActiveSession(boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        assertRptIssued(requestPermissions(claim));
    }

    @ParameterizedTest(name = "state={0}, public client={1}, accepted={2}")
    @CsvSource({
            ", false, true",
            ", true, true",
            "LOGGED_IN, false, true",
            "LOGGED_IN, true, true",
            "LOGGING_OUT, false, false",
            "LOGGING_OUT, true, false",
            "LOGGED_OUT, false, false",
            "LOGGED_OUT, true, false",
            "LOGGED_OUT_UNCONFIRMED, false, false",
            "LOGGED_OUT_UNCONFIRMED, true, false"
    })
    public void idTokenRespectsUserSessionState(UserSessionModel.State state, boolean publicRequest, boolean accepted) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        String sessionId = sessionId(claim);
        runOnServer.run(session -> session.sessions().getUserSession(session.getContext().getRealm(), sessionId).setState(state));
        runOnServer.run(session -> assertEquals(state,
                session.sessions().getUserSession(session.getContext().getRealm(), sessionId).getState()));

        assertOnlineSessionState(claim, true, true);
        assertIdTokenActive(claim);
        if (accepted) {
            assertRptIssued(requestPermissions(claim));
        } else {
            assertRptRejected(requestPermissions(claim));
        }
    }

    @ParameterizedTest(name = "public client={0}")
    @ValueSource(booleans = {false, true})
    public void idTokenRejectedAfterUserDisabled(boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        String userId = user.getId();
        runOnServer.run(session -> session.users().getUserById(session.getContext().getRealm(), userId).setEnabled(false));

        assertOnlineSessionState(claim, true, true);
        assertIdTokenActive(claim);
        assertRptRejected(requestPermissions(claim));
    }

    @ParameterizedTest(name = "{0}, public client={1}, offline session={2}")
    @CsvSource({
            "USER_IDLE, false, false",
            "USER_IDLE, true, false",
            "USER_MAX, false, false",
            "USER_MAX, true, false",
            "CLIENT_IDLE, false, false",
            "CLIENT_IDLE, true, false",
            "CLIENT_MAX, false, false",
            "CLIENT_MAX, true, false",
            "USER_IDLE, false, true",
            "USER_IDLE, true, true",
            "USER_MAX, false, true",
            "USER_MAX, true, true",
            "CLIENT_IDLE, false, true",
            "CLIENT_IDLE, true, true",
            "CLIENT_MAX, false, true",
            "CLIENT_MAX, true, true"
    })
    public void idTokenRejectedAfterSessionTimeout(SessionTimeout timeout, boolean publicRequest, boolean offline) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, offline);
        if (offline) {
            removeOnlineSession(claim);
            assertSessionState(claim, true, true, true);
        }

        // Shorten the session policy after issuance so the ID token itself remains unexpired.
        if (offline) {
            switch (timeout) {
                case USER_IDLE -> realm.updateWithCleanup(r -> r.update(rep -> rep.setOfflineSessionIdleTimeout(1)));
                case USER_MAX -> realm.updateWithCleanup(r -> r.update(rep -> {
                    rep.setOfflineSessionMaxLifespanEnabled(true);
                    rep.setOfflineSessionMaxLifespan(1);
                }));
                case CLIENT_IDLE -> realm.updateWithCleanup(r -> r.update(rep -> rep.setClientOfflineSessionIdleTimeout(1)));
                case CLIENT_MAX -> realm.updateWithCleanup(r -> r.update(rep -> {
                    rep.setOfflineSessionMaxLifespanEnabled(true);
                    rep.setOfflineSessionMaxLifespan(600);
                    rep.setClientOfflineSessionMaxLifespan(1);
                }));
            }
        } else {
            switch (timeout) {
                case USER_IDLE -> realm.updateWithCleanup(r -> r.ssoSessionIdleTimeout(1));
                case USER_MAX -> realm.updateWithCleanup(r -> r.ssoSessionMaxLifespan(1));
                case CLIENT_IDLE -> realm.updateWithCleanup(r -> r.clientSessionIdleTimeout(1));
                case CLIENT_MAX -> realm.updateWithCleanup(r -> r.clientSessionMaxLifespan(1));
            }
        }
        timeOffSet.set(Duration.ofSeconds(SessionTimeoutHelper.IDLE_TIMEOUT_WINDOW_SECONDS + 2));

        boolean userSessionValid = timeout == SessionTimeout.CLIENT_IDLE || timeout == SessionTimeout.CLIENT_MAX;
        assertSessionState(claim, offline, userSessionValid, false);
        assertIdTokenActive(claim);
        assertRptRejected(requestPermissions(claim));
    }

    @ParameterizedTest(name = "{0}, public client={1}")
    @CsvSource({
            "CLIENT_IDLE, false",
            "CLIENT_IDLE, true",
            "CLIENT_MAX, false",
            "CLIENT_MAX, true"
    })
    public void idTokenRejectedAfterClientSessionRestarted(SessionTimeout timeout, boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        int sessionTimeout = 30;
        if (timeout == SessionTimeout.CLIENT_IDLE) {
            realm.updateWithCleanup(r -> r.clientSessionIdleTimeout(sessionTimeout));
        } else {
            realm.updateWithCleanup(r -> r.clientSessionMaxLifespan(sessionTimeout));
        }
        timeOffSet.set(Duration.ofSeconds(SessionTimeoutHelper.IDLE_TIMEOUT_WINDOW_SECONDS + sessionTimeout + 1));
        assertOnlineSessionState(claim, true, false);

        String sessionId = sessionId(claim);
        String clientId = requestingClient(publicRequest).getId();
        runOnServer.run(session -> session.sessions().getUserSession(session.getContext().getRealm(), sessionId)
                .getAuthenticatedClientSessionByClient(clientId).restartClientSession());

        assertOnlineSessionState(claim, true, true);
        int clientSessionStarted = runOnServer.fetch(session -> session.sessions().getUserSession(session.getContext().getRealm(), sessionId)
                .getAuthenticatedClientSessionByClient(clientId).getStarted(), Integer.class);
        assertTrue(oauth.parseToken(claim.token(), IDToken.class).isIssuedBeforeSessionStart(clientSessionStarted),
                "The original ID token must predate the restarted client session");
        assertIdTokenActive(claim);
        assertRptRejected(requestPermissions(claim));
    }

    @ParameterizedTest(name = "public client={0}")
    @ValueSource(booleans = {false, true})
    public void idTokenAcceptedWhenOnlyOfflineSessionRemains(boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, true);
        removeOnlineSession(claim);
        assertSessionState(claim, true, true, true);

        String sessionId = sessionId(claim);
        IDToken idToken = oauth.parseToken(claim.token(), IDToken.class);
        int offlineStarted = runOnServer.fetch(session -> session.sessions()
                .getOfflineUserSession(session.getContext().getRealm(), sessionId).getStarted(), Integer.class);
        assertFalse(idToken.isIssuedBeforeSessionStart(offlineStarted));
        assertIdTokenActive(claim);
        assertRptIssued(requestPermissions(claim));
    }

    @ParameterizedTest(name = "public client={0}")
    @ValueSource(booleans = {false, true})
    public void idTokenRejectedAfterUserSessionRemoved(boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        String sessionId = sessionId(claim);
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            session.sessions().removeUserSession(realm, session.sessions().getUserSession(realm, sessionId));
        });
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            assertNull(session.sessions().getUserSession(realm, sessionId));
            assertNull(session.sessions().getOfflineUserSession(realm, sessionId));
        });

        assertIdTokenActive(claim);
        assertRptRejected(requestPermissions(claim));
    }

    @ParameterizedTest(name = "public client={0}")
    @ValueSource(booleans = {false, true})
    public void idTokenRejectedAfterClientSessionRemoved(boolean publicRequest) {
        IdTokenClaim claim = obtainValidatedIdToken(publicRequest, false);
        String sessionId = sessionId(claim);
        String clientId = requestingClient(publicRequest).getId();
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            session.sessions().getUserSession(realm, sessionId).removeAuthenticatedClientSessions(List.of(clientId));
        });
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            UserSessionModel userSession = session.sessions().getUserSession(realm, sessionId);
            assertNotNull(userSession);
            assertTrue(AuthenticationManager.isSessionValid(realm, userSession));
            assertNull(userSession.getAuthenticatedClientSessionByClient(clientId));
        });

        assertIdTokenActive(claim);
        assertRptRejected(requestPermissions(claim));
    }

    private void assertNotBeforeEnforced(IntConsumer updateNotBefore) {
        String idTokenString = obtainIdToken();
        IDToken idToken = oauth.parseToken(idTokenString, IDToken.class);
        assertRptIssued(idTokenString);

        // Tokens issued exactly at the cutoff remain valid.
        updateNotBefore.accept(idToken.getIat().intValue());
        assertRptIssued(idTokenString);

        int notBefore = idToken.getIat().intValue() + 1;

        updateNotBefore.accept(notBefore);
        timeOffSet.set(Duration.ofSeconds(2));

        assertTrue(idToken.getIat() < notBefore);

        assertRptRejected(idTokenString);

        String freshIdTokenString = obtainIdToken();
        assertTrue(oauth.parseToken(freshIdTokenString, IDToken.class).getIat() > notBefore,
                "Fresh ID token should be issued after the cutoff");
        assertRptIssued(freshIdTokenString);
    }

    private String obtainIdToken() {
        return obtainTokens(resourceServer).getIdToken();
    }

    private AccessTokenResponse obtainTokens(ManagedClient client) {
        AccessTokenResponse tokenResponse = oauth
                .client(client.getClientId(), client == publicClient ? null : client.getSecret())
                .scope("openid")
                .doPasswordGrantRequest(user.getUsername(), user.getPassword());
        assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getIdToken());
        return tokenResponse;
    }

    private IdTokenClaim obtainValidatedIdToken(boolean publicRequest, boolean createOfflineSession) {
        realm.updateWithCleanup(r -> r.update(rep -> rep.setAccessTokenLifespan(600)));
        AccessTokenResponse tokenResponse = obtainTokens(requestingClient(publicRequest));
        if (createOfflineSession) {
            String sessionId = oauth.parseToken(tokenResponse.getIdToken(), IDToken.class).getSessionState();
            String clientId = requestingClient(publicRequest).getId();
            runOnServer.run(session -> {
                RealmModel realm = session.getContext().getRealm();
                UserSessionModel online = session.sessions().getUserSession(realm, sessionId);
                assertNotNull(online);
                new UserSessionManager(session).createOrUpdateOfflineSession(online.getAuthenticatedClientSessionByClient(clientId), online);
            });

            // Use an online ID token issued after the offline session was created.
            tokenResponse = oauth.doRefreshTokenRequest(tokenResponse.getRefreshToken());
            assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
            assertNotNull(tokenResponse.getIdToken());
        }
        String token = tokenResponse.getIdToken();
        assertRptIssued(requestPermissions(new IdTokenClaim(token, publicRequest, publicRequest ? createPermissionTicket() : null)));

        // Prepare a separate ticket before changing the user or session state.
        IdTokenClaim claim = new IdTokenClaim(token, publicRequest, publicRequest ? createPermissionTicket() : null);
        assertOnlineSessionState(claim, true, true);
        return claim;
    }

    private ManagedClient requestingClient(boolean publicRequest) {
        return publicRequest ? publicClient : resourceServer;
    }

    private String createPermissionTicket() {
        ResourceRepresentation resource = resourceServer.admin().authorization().resources().findByName(RESOURCE_NAME).get(0);
        AuthzClient client = AuthzClient.create(new Configuration(keycloakUrls.getBase(), realm.getName(), resourceServer.getClientId(),
                Map.of("secret", resourceServer.getSecret()), httpClient));
        return client.protection().permission().create(new PermissionRequest(resource.getId())).getTicket();
    }

    private String sessionId(IdTokenClaim claim) {
        return oauth.parseToken(claim.token(), IDToken.class).getSessionState();
    }

    private void assertIdTokenActive(IdTokenClaim claim) {
        assertTrue(oauth.parseToken(claim.token(), IDToken.class).isActive(), "The ID token must remain active independently of its session");
    }

    private void removeOnlineSession(IdTokenClaim claim) {
        String sessionId = sessionId(claim);
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            UserSessionModel online = session.sessions().getUserSession(realm, sessionId);
            assertNotNull(online);
            assertNotNull(session.sessions().getOfflineUserSession(realm, sessionId));
            session.sessions().removeUserSession(realm, online);
        });
    }

    private void assertOnlineSessionState(IdTokenClaim claim, boolean userSessionValid, boolean clientSessionValid) {
        assertSessionState(claim, false, userSessionValid, clientSessionValid);
    }

    private void assertSessionState(IdTokenClaim claim, boolean offline, boolean userSessionValid, boolean clientSessionValid) {
        String sessionId = sessionId(claim);
        String clientId = requestingClient(claim.publicRequest()).getId();
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            if (offline) {
                assertNull(session.sessions().getUserSession(realm, sessionId), "The online session must be absent to exercise the fallback");
            }
            UserSessionModel userSession = offline ? session.sessions().getOfflineUserSession(realm, sessionId)
                    : session.sessions().getUserSession(realm, sessionId);
            assertNotNull(userSession, "The stored session must be present to test lifecycle validation");
            assertEquals(offline, userSession.isOffline());
            AuthenticatedClientSessionModel clientSession = userSession.getAuthenticatedClientSessionByClient(clientId);
            assertNotNull(clientSession);
            assertEquals(userSessionValid, AuthenticationManager.isSessionValid(realm, userSession));
            assertEquals(clientSessionValid, AuthenticationManager.isClientSessionValid(realm, realm.getClientById(clientId), userSession, clientSession));
            assertEquals(0, realm.getNotBefore());
            assertEquals(0, realm.getClientById(clientId).getNotBefore());
            assertEquals(0, session.users().getNotBeforeOfUser(realm, userSession.getUser()));
        });
    }

    private AccessTokenResponse requestPermissions(IdTokenClaim claim) {
        ManagedClient client = requestingClient(claim.publicRequest());
        return oauth
                .client(client.getClientId(), claim.publicRequest() ? null : client.getSecret())
                .permissionGrantRequest()
                .param("audience", resourceServer.getClientId())
                .param("ticket", claim.ticket())
                .claimToken(claim.token())
                .send();
    }

    private AccessTokenResponse requestPermissions(String idTokenString) {
        return oauth
                .client(resourceServer.getClientId(), resourceServer.getSecret())
                .permissionGrantRequest()
                .claimToken(idTokenString)
                .send();
    }

    private void assertRptRejected(String idTokenString) {
        assertRptRejected(requestPermissions(idTokenString));
    }

    private void assertRptRejected(AccessTokenResponse tokenResponse) {
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals("unauthorized_client", tokenResponse.getError());
        assertEquals("Invalid identity", tokenResponse.getErrorDescription());
        assertNull(tokenResponse.getAccessToken());
    }

    private void assertRptIssued(String idTokenString) {
        assertRptIssued(requestPermissions(idTokenString));
    }

    private void assertRptIssued(AccessTokenResponse tokenResponse) {
        assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getAccessToken());

        AccessToken rpt = oauth.parseToken(tokenResponse.getAccessToken(), AccessToken.class);
        assertNotNull(rpt.getAuthorization());
        assertNotNull(rpt.getAuthorization().getPermissions());
        assertTrue(rpt.getAuthorization().getPermissions().stream()
                .anyMatch(permission -> RESOURCE_NAME.equals(permission.getResourceName())),
                "RPT should contain permission for " + RESOURCE_NAME);
    }

    private record IdTokenClaim(String token, boolean publicRequest, String ticket) {
    }

    enum SessionTimeout {
        USER_IDLE,
        USER_MAX,
        CLIENT_IDLE,
        CLIENT_MAX
    }

    public static class PublicClientConfig implements ClientConfig {

        @Override
        public ClientConfigBuilder configure(ClientConfigBuilder client) {
            return client.clientId("public-requesting-client").publicClient(true).directAccessGrantsEnabled(true);
        }
    }
}
