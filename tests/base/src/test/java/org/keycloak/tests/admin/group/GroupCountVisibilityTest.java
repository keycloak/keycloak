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
package org.keycloak.tests.admin.group;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.GroupsResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.GroupRepresentation;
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

/**
 * Verifies that {@code GET /groups/count} counts the same groups that {@code GET /groups} lists for realms without
 * fine-grained admin permissions (the default).
 *
 * @see <a href="https://github.com/keycloak/keycloak/issues/55900">KEYCLOAK-55900</a>
 */
@KeycloakIntegrationTest
public class GroupCountVisibilityTest {

    @InjectRealm(config = GroupCountVisibilityRealmConfig.class)
    ManagedRealm realm;

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @Test
    public void queryGroupsOnlyAdminGetsZeroCountMatchingEmptyList() {
        createGroups();

        try (Keycloak queryGroupsClient = adminClientFor("query-groups-admin")) {
            GroupsResource groups = queryGroupsClient.realm(realm.getName()).groups();

            assertThat(groups.groups(), empty());
            assertThat(groups.count().get("count"), is(0L));
            assertThat(groups.count(true).get("count"), is(0L));

            assertThat(groups.groups("count-group", -1, -1), empty());
            assertThat(groups.count("count-group").get("count"), is(0L));
            assertThat(groups.count("count-group-a").get("count"), is(0L));
            assertThat(groups.count("count-sub").get("count"), is(0L));
        }
    }

    @Test
    public void viewUsersAdminGetsAccurateCountsMatchingList() {
        createGroups();

        try (Keycloak viewUsersClient = adminClientFor("view-users-admin")) {
            GroupsResource groups = viewUsersClient.realm(realm.getName()).groups();

            assertThat(groups.count(true).get("count"), is((long) groups.groups().size()));
            assertThat(groups.count(true).get("count"), is(2L));
            assertThat(groups.count().get("count"), is(3L));

            assertThat(groups.count("count-group").get("count"), is((long) groups.groups("count-group", -1, -1).size()));
            assertThat(groups.count("count-group").get("count"), is(2L));
            assertThat(groups.count("count-sub").get("count"), is((long) groups.groups("count-sub", -1, -1).size()));
            assertThat(groups.count("count-sub").get("count"), is(1L));
        }
    }

    private void createGroups() {
        String groupA = createTopLevelGroup("count-group-a");
        createTopLevelGroup("count-group-b");

        GroupRepresentation sub = new GroupRepresentation();
        sub.setName("count-sub");
        realm.admin().groups().group(groupA).subGroup(sub).close();
    }

    private String createTopLevelGroup(String name) {
        GroupRepresentation group = new GroupRepresentation();
        group.setName(name);
        try (Response response = realm.admin().groups().add(group)) {
            String id = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.groups().group(id).remove());
            return id;
        }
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

    public static class GroupCountVisibilityRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.users(UserBuilder.create("query-groups-admin")
                    .password("password")
                    .name("Query", "Groups")
                    .email("query-groups-admin@localhost")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.QUERY_GROUPS));

            realm.users(UserBuilder.create("view-users-admin")
                    .password("password")
                    .name("View", "Users")
                    .email("view-users-admin@localhost")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.VIEW_USERS));

            return realm;
        }
    }
}
