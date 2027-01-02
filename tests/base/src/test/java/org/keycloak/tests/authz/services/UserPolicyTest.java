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

package org.keycloak.tests.authz.services;

import java.util.Set;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ResourcePermissionRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.tests.authz.services.config.DefaultAuthzServicesServerConfig;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UserPolicyTest {

    private static final String PASSWORD = "password";
    // the id of the first user is part of the id of the second user
    private static final String USER_1 = "user-1";
    private static final String USER_10 = "user-10";
    private static final String USER_2 = "user-2";

    @InjectRealm(config = UserPolicyRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectClient(config = DefaultResourceServerConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedClient resourceServer;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @Test
    public void testSingleUser() {
        configureUserPolicy(Logic.POSITIVE, USER_10);

        assertDecision(USER_10, true);
        assertDecision(USER_1, false);
        assertDecision(USER_2, false);
    }

    @Test
    public void testMultipleUsers() {
        configureUserPolicy(Logic.POSITIVE, USER_10, USER_2);

        assertDecision(USER_10, true);
        assertDecision(USER_2, true);
        assertDecision(USER_1, false);
    }

    @Test
    public void testNegativeLogic() {
        configureUserPolicy(Logic.NEGATIVE, USER_10);

        assertDecision(USER_10, false);
        assertDecision(USER_1, true);
        assertDecision(USER_2, true);
    }

    @Test
    public void testClientIsNotMatchedAsUser() {
        configureUserPolicy(Logic.POSITIVE, USER_10);

        assertDecision(USER_10, true);
        // part of the id of the selected user
        assertClientDecision(USER_1, false);
        assertClientDecision(USER_10, false);
        assertClientDecision("client-1", false);
    }

    @Test
    public void testNegativeLogicWithClient() {
        configureUserPolicy(Logic.NEGATIVE, USER_10);

        assertDecision(USER_10, false);
        assertClientDecision(USER_10, true);
        assertClientDecision("client-1", true);
    }

    private void configureUserPolicy(Logic logic, String... userIds) {
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("user-policy");
        policy.setLogic(logic);
        policy.setUsers(Set.of(userIds));

        try (Response response = resourceServer.admin().authorization().policies().user().create(policy)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        policy = resourceServer.admin().authorization().policies().user().findByName("user-policy");
        assertEquals(Set.of(userIds), policy.getUsers());

        Authz.create(resourceServer, ResourceRepresentation.create()
                .name("protected-resource")
                .build());
        Authz.create(resourceServer, ResourcePermissionRepresentation.create()
                .name(KeycloakModelUtils.generateId())
                .resources(Set.of("protected-resource"))
                .policies(Set.of(policy.getId()))
                .build());
    }

    private void assertDecision(String username, boolean granted) {
        assertEquals(username, realm.admin().users().get(username).toRepresentation().getId());

        AccessTokenResponse tokenResponse = oauth.client(resourceServer.getClientId(), resourceServer.getSecret())
                .doPasswordGrantRequest(username, PASSWORD);

        assertDecision(resourceServer.getClientId(), resourceServer.getSecret(), tokenResponse, granted);
    }

    /**
     * Creates a client that is a resource server itself, as such clients are identified by the id of the client.
     */
    private void assertClientDecision(String id, boolean granted) {
        String clientId = "requesting-" + id;
        ClientRepresentation client = new ClientRepresentation();
        client.setId(id);
        client.setClientId(clientId);
        client.setSecret("secret");
        client.setServiceAccountsEnabled(true);
        client.setAuthorizationServicesEnabled(true);

        try (Response response = realm.admin().clients().create(client)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        assertEquals(clientId, realm.admin().clients().get(id).toRepresentation().getClientId());

        assertDecision(clientId, "secret", oauth.client(clientId, "secret").doClientCredentialsGrantAccessTokenRequest(), granted);
    }

    private void assertDecision(String clientId, String secret, AccessTokenResponse tokenResponse, boolean granted) {
        assertNotNull(tokenResponse.getAccessToken());

        AccessTokenResponse authorizationResponse = oauth.client(clientId, secret)
                .permissionGrantRequest()
                .param("audience", resourceServer.getClientId())
                .bearerToken(tokenResponse.getAccessToken())
                .send();

        assertEquals(granted ? null : "access_denied", authorizationResponse.getError());
        assertEquals(granted, authorizationResponse.getAccessToken() != null);
    }

    public static class UserPolicyRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            for (String id : Set.of(USER_1, USER_10, USER_2)) {
                realm.users(UserBuilder.create(id)
                        .id(id)
                        .name("Test", "User")
                        .email(id + "@localhost")
                        .password(PASSWORD));
            }
            return realm;
        }
    }
}
