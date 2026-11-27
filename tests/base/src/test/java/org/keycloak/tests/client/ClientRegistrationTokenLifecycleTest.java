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
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientConfigBuilder;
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

    private static final String CREATED_CLIENT_ID = "lifecycle-created-client";

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @ParameterizedTest(name = "{0}, lightweight={1}")
    @MethodSource("tokenInvalidations")
    public void rejectInvalidatedBearerToken(TokenInvalidation invalidation, boolean lightweight) throws Exception {
        ClientRepresentation originalClient = managedRealm.admin().clients().findByClientId(Constants.ADMIN_CLI_CLIENT_ID).get(0);
        var adminCli = managedRealm.admin().clients().get(originalClient.getId());
        managedRealm.cleanup().add(realm -> adminCli.update(originalClient));
        adminCli.update(ClientConfigBuilder.update(adminCli.toRepresentation())
                .attribute(Constants.USE_LIGHTWEIGHT_ACCESS_TOKEN_ENABLED, Boolean.toString(lightweight)).build());
        managedRealm.cleanup().add(realm -> Stream.of(CLIENT_ID, CREATED_CLIENT_ID).forEach(clientId ->
                realm.clients().findByClientId(clientId).forEach(client -> realm.clients().get(client.getId()).remove())));

        String token = getToken("manage-clients", "password");
        assertNotNull(token);
        AccessToken accessToken = oauth.verifyToken(token, AccessToken.class);
        assertEquals(lightweight, accessToken.getResourceAccess().isEmpty());

        reg.auth(Auth.token(token));
        ClientRepresentation target = reg.create(buildClient());
        assertEquals(CLIENT_SECRET, reg.get(CLIENT_ID).getSecret());
        assertEquals(CLIENT_SECRET, reg.oidc().get(CLIENT_ID).getClientSecret());

        invalidateToken(invalidation, accessToken);
        assertTrue(accessToken.isActive(), "The bearer token must remain active after its backing state is invalidated");

        String registrationUrl = managedRealm.getBaseUrl() + "/clients-registrations/";
        ClientRepresentation newClient = new ClientRepresentation();
        newClient.setClientId(CREATED_CLIENT_ID);
        target.setName("Updated with invalid token");

        assertAll(
                () -> assertUnauthorized(simpleHttp.doGet(registrationUrl + "default/" + CLIENT_ID), token),
                () -> assertUnauthorized(simpleHttp.doGet(registrationUrl + "openid-connect/" + CLIENT_ID), token),
                () -> assertUnauthorized(simpleHttp.doPost(registrationUrl + "default").json(newClient), token),
                () -> assertUnauthorized(simpleHttp.doPut(registrationUrl + "default/" + CLIENT_ID).json(target), token),
                () -> assertUnauthorized(simpleHttp.doDelete(registrationUrl + "default/" + CLIENT_ID), token),
                () -> assertUnauthorized(simpleHttp.doGet(keycloakUrls.getAdmin() + "/realms/" + managedRealm.getName() + "/clients"), token));
    }

    private void invalidateToken(TokenInvalidation invalidation, AccessToken accessToken) {
        int notBefore = Math.toIntExact(accessToken.getIat()) + 1;
        switch (invalidation) {
            case REALM_NOT_BEFORE -> managedRealm.updateWithCleanup(realm -> realm.update(rep -> rep.setNotBefore(notBefore)));
            case CLIENT_NOT_BEFORE, CLIENT_DISABLED -> {
                ClientRepresentation client = managedRealm.admin().clients().findByClientId(Constants.ADMIN_CLI_CLIENT_ID).get(0);
                if (invalidation == TokenInvalidation.CLIENT_NOT_BEFORE) {
                    client.setNotBefore(notBefore);
                } else {
                    client.setEnabled(false);
                }
                managedRealm.admin().clients().get(client.getId()).update(client);
            }
            case USER_DISABLED -> {
                UserRepresentation original = managedRealm.admin().users().searchByUsername("manage-clients", true).get(0);
                var user = managedRealm.admin().users().get(original.getId());
                managedRealm.cleanup().add(realm -> user.update(original));
                UserRepresentation updated = user.toRepresentation();
                updated.setEnabled(false);
                user.update(updated);
            }
            case USER_NOT_BEFORE -> {
                int originalNotBefore = setUserNotBefore(notBefore);
                managedRealm.cleanup().add(realm -> setUserNotBefore(originalNotBefore));
            }
            case SESSION_REMOVED -> managedRealm.admin().deleteSession(accessToken.getSessionId(), false);
            case SESSION_EXPIRED -> {
                managedRealm.updateWithCleanup(realm -> realm.update(rep -> rep.setSsoSessionMaxLifespan(1)));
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
