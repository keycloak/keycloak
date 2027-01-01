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
package org.keycloak.tests.client;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import jakarta.ws.rs.core.Response;

import org.keycloak.client.registration.Auth;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpRequest;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.oidc.OIDCClientRepresentation;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies that client registration enforces bearer token revocation and account state. */
@KeycloakIntegrationTest
public class ClientRegistrationTokenLifecycleTest extends AbstractClientRegistrationTest {

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @ParameterizedTest(name = "{0}, lightweight={1}")
    @MethodSource("tokenInvalidations")
    public void rejectInvalidatedBearerToken(TokenInvalidation invalidation, boolean lightweight) throws Exception {
        managedRealm.updateClientWithCleanup(Constants.ADMIN_CLI_CLIENT_ID,
                client -> client.attribute(Constants.USE_LIGHTWEIGHT_ACCESS_TOKEN_ENABLED, Boolean.toString(lightweight)));

        String token = getToken("manage-clients", "password");
        assertNotNull(token);
        AccessToken accessToken = oauth.verifyToken(token, AccessToken.class);
        assertEquals(lightweight, accessToken.getResourceAccess().isEmpty());

        reg.auth(Auth.token(token));
        OIDCClientRepresentation client = new OIDCClientRepresentation();
        client.setClientName(CLIENT_ID);
        client.setRedirectUris(List.of("http://localhost:8080/app"));
        OIDCClientRepresentation target = reg.oidc().create(client);
        String clientId = target.getClientId();
        managedRealm.cleanup().add(realm -> realm.clients().findByClientId(clientId)
                .forEach(created -> realm.clients().get(created.getId()).remove()));
        assertNotNull(target.getClientSecret());
        assertEquals(target.getClientSecret(), reg.oidc().get(clientId).getClientSecret());

        invalidateToken(invalidation, accessToken);
        assertTrue(accessToken.isActive(), "The bearer token must remain active after its backing state is invalidated");

        String registrationUrl = managedRealm.getBaseUrl() + "/clients-registrations/openid-connect";
        OIDCClientRepresentation newClient = new OIDCClientRepresentation();
        newClient.setClientName("lifecycle-created-client");
        newClient.setRedirectUris(List.of("http://localhost:8080/app"));
        target.setClientName("Updated with invalid token");

        assertAll(
                () -> assertUnauthorized(simpleHttp.doGet(registrationUrl + "/" + clientId), token),
                () -> assertUnauthorized(simpleHttp.doPost(registrationUrl).json(newClient), token),
                () -> assertUnauthorized(simpleHttp.doPut(registrationUrl + "/" + clientId).json(target), token),
                () -> assertUnauthorized(simpleHttp.doDelete(registrationUrl + "/" + clientId), token),
                () -> assertUnauthorized(simpleHttp.doGet(keycloakUrls.getAdmin() + "/realms/" + managedRealm.getName() + "/clients"), token));
    }

    private void invalidateToken(TokenInvalidation invalidation, AccessToken accessToken) {
        int notBefore = Math.toIntExact(accessToken.getIat()) + 1;
        switch (invalidation) {
            case REALM_NOT_BEFORE -> managedRealm.updateWithCleanup(realm -> realm.notBefore(notBefore));
            case CLIENT_NOT_BEFORE, CLIENT_DISABLED -> {
                ClientRepresentation client = managedRealm.admin().clients().findByClientId(Constants.ADMIN_CLI_CLIENT_ID).get(0);
                if (invalidation == TokenInvalidation.CLIENT_NOT_BEFORE) {
                    client.setNotBefore(notBefore);
                } else {
                    client.setEnabled(false);
                }
                managedRealm.admin().clients().get(client.getId()).update(client);
            }
            case USER_DISABLED -> managedRealm.updateUserWithCleanup("manage-clients", user -> user.enabled(false));
            case USER_NOT_BEFORE -> {
                int originalNotBefore = setUserNotBefore(notBefore);
                managedRealm.cleanup().add(realm -> setUserNotBefore(originalNotBefore));
            }
            case SESSION_REMOVED -> managedRealm.admin().deleteSession(accessToken.getSessionId(), false);
            case SESSION_EXPIRED -> {
                managedRealm.updateWithCleanup(realm -> realm.ssoSessionMaxLifespan(1));
                timeOffSet.set(2);
            }
        }
    }

    private int setUserNotBefore(int notBefore) {
        String realmName = managedRealm.getName();
        return runOnServer.fetch(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            UserModel user = session.users().getUserByUsername(realm, "manage-clients");
            int originalNotBefore = session.users().getNotBeforeOfUser(realm, user);
            session.users().setNotBeforeForUser(realm, user, notBefore);
            return originalNotBefore;
        }, Integer.class);
    }

    private void assertUnauthorized(SimpleHttpRequest request, String token) throws IOException {
        try (SimpleHttpResponse response = request.auth(token).asResponse()) {
            assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        }
    }

    private static Stream<Arguments> tokenInvalidations() {
        return Arrays.stream(TokenInvalidation.values())
                .flatMap(invalidation -> Stream.of(false, true).map(lightweight -> Arguments.of(invalidation, lightweight)));
    }

    private enum TokenInvalidation {
        REALM_NOT_BEFORE,
        CLIENT_NOT_BEFORE,
        CLIENT_DISABLED,
        USER_DISABLED,
        USER_NOT_BEFORE,
        SESSION_REMOVED,
        SESSION_EXPIRED
    }
}
