/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package org.keycloak.tests.authz.services.uma;

import java.time.Duration;
import java.util.function.IntConsumer;

import org.keycloak.models.RealmModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.tests.authz.services.Permission;
import org.keycloak.tests.authz.services.config.DefaultAuthzServicesServerConfig;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;
import org.keycloak.tests.common.BasicUserConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UmaStaleIdTokenRevocationTest {

    private static final String RESOURCE_NAME = "stale-id-token-resource";

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-foo")
    ManagedClient resourceServer;

    @InjectOAuthClient
    OAuthClient oauth;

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
        assertNotBeforeEnforced(notBefore -> realm.updateWithCleanup(representation -> representation.notBefore(notBefore)));
    }

    @Test
    public void staleIdTokenRejectedAfterClientNotBefore() {
        assertNotBeforeEnforced(notBefore -> resourceServer.updateWithCleanup(representation -> representation.notBefore(notBefore)));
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
        AccessTokenResponse tokenResponse = oauth
                .client(resourceServer.getClientId(), resourceServer.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword());
        assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getIdToken());
        return tokenResponse.getIdToken();
    }

    private AccessTokenResponse requestPermissions(String idTokenString) {
        return oauth
                .client(resourceServer.getClientId(), resourceServer.getSecret())
                .permissionGrantRequest()
                .claimToken(idTokenString)
                .send();
    }

    private void assertRptRejected(String idTokenString) {
        AccessTokenResponse tokenResponse = requestPermissions(idTokenString);
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals("unauthorized_client", tokenResponse.getError());
        assertEquals("Invalid identity", tokenResponse.getErrorDescription());
        assertNull(tokenResponse.getAccessToken());
    }

    private void assertRptIssued(String idTokenString) {
        AccessTokenResponse tokenResponse = requestPermissions(idTokenString);
        assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getAccessToken());

        AccessToken rpt = oauth.parseToken(tokenResponse.getAccessToken(), AccessToken.class);
        assertNotNull(rpt.getAuthorization());
        assertNotNull(rpt.getAuthorization().getPermissions());
        assertTrue(rpt.getAuthorization().getPermissions().stream()
                .anyMatch(permission -> RESOURCE_NAME.equals(permission.getResourceName())),
                "RPT should contain permission for " + RESOURCE_NAME);
    }
}
