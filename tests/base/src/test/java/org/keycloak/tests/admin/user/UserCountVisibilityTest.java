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
package org.keycloak.tests.admin.user;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;

/**
 * Verifies that {@code GET /users/count} applies the same per-user view filtering as {@code GET /users}
 * for realms without fine-grained admin permissions (the default).
 *
 * @see <a href="https://github.com/keycloak/keycloak/issues/55787">KEYCLOAK-55787</a>
 */
@KeycloakIntegrationTest
public class UserCountVisibilityTest {

    @InjectRealm(config = UserCountVisibilityRealmConfig.class)
    ManagedRealm realm;

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @Test
    public void queryUsersOnlyAdminGetsZeroCountMatchingEmptyList() {
        createVisibleUsers();

        try (Keycloak queryUsersClient = adminClientFor("query-users-admin")) {
            RealmResource queryUsers = queryUsersClient.realm(realm.getName());

            assertThat(queryUsers.users().list(), empty());
            assertThat(queryUsers.users().count(), is(0));

            assertThat(queryUsers.users().search("count-user", null, null), empty());
            assertThat(queryUsers.users().count("count-user"), is(0));
            assertThat(queryUsers.users().count("count-user1@example.com"), is(0));
            assertThat(queryUsers.users().count("CountFirst"), is(0));
            assertThat(queryUsers.users().count("CountLast"), is(0));

            assertThat(queryUsers.users().count(null, null, null, "count-user1"), is(0));
            assertThat(queryUsers.users().count(null, "CountFirst", null, null), is(0));
            assertThat(queryUsers.users().count("CountLast", null, null, null), is(0));
            assertThat(queryUsers.users().count(null, null, "count-user1@example.com", null), is(0));
            assertThat(queryUsers.users().count(null, null, null, null, null, "count-user1", null, null, null, true, null),
                    is(0));
        }
    }

    @Test
    public void viewUsersAdminGetsAccurateCountsMatchingList() {
        createVisibleUsers();

        try (Keycloak viewUsersClient = adminClientFor("view-users-admin")) {
            RealmResource viewUsers = viewUsersClient.realm(realm.getName());

            Integer total = viewUsers.users().count();
            assertThat(total, greaterThan(0));
            assertThat(viewUsers.users().list(0, 100), hasSize(total));

            assertThat(viewUsers.users().count("count-user"), is(2));
            assertThat(viewUsers.users().search("count-user", null, null), hasSize(2));

            assertThat(viewUsers.users().count(null, null, null, "count-user1"), is(1));
            assertThat(viewUsers.users().count(null, "CountFirst1", null, null), is(1));
            assertThat(viewUsers.users().count("CountLast1", null, null, null), is(1));
            assertThat(viewUsers.users().count(null, null, "count-user1@example.com", null), is(1));
            assertThat(viewUsers.users().count(null, null, null, null, null, "count-user1", null, null, null, true, null),
                    is(1));
        }
    }

    private void createVisibleUsers() {
        UserRepresentation user1 = UserBuilder.create()
                .username("count-user1")
                .email("count-user1@example.com")
                .name("CountFirst1", "CountLast1")
                .password("password")
                .enabled(true)
                .build();
        String user1Id = ApiUtil.getCreatedId(realm.admin().users().create(user1));
        realm.cleanup().add(r -> r.users().get(user1Id).remove());

        UserRepresentation user2 = UserBuilder.create()
                .username("count-user2")
                .email("count-user2@example.com")
                .name("CountFirst2", "CountLast2")
                .password("password")
                .enabled(true)
                .build();
        String user2Id = ApiUtil.getCreatedId(realm.admin().users().create(user2));
        realm.cleanup().add(r -> r.users().get(user2Id).remove());
    }

    private Keycloak adminClientFor(String username) {
        ApiUtil.addAdminApiClientScope(realm.admin(), Constants.ADMIN_CLI_CLIENT_ID);
        return adminClientFactory.create()
                .realm(realm.getName())
                .username(username)
                .password("password")
                .clientId(Constants.ADMIN_CLI_CLIENT_ID)
                .build();
    }

    public static class UserCountVisibilityRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.users(UserBuilder.create("query-users-admin")
                    .password("password")
                    .name("Query", "Users")
                    .email("query-users-admin@localhost")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.QUERY_USERS));

            realm.users(UserBuilder.create("view-users-admin")
                    .password("password")
                    .name("View", "Users")
                    .email("view-users-admin@localhost")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.VIEW_USERS));

            return realm;
        }
    }
}
