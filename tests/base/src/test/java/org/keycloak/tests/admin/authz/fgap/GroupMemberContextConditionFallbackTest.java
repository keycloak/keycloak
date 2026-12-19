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

package org.keycloak.tests.admin.authz.fgap;

import java.util.List;
import java.util.Set;

import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.TimePolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Documents the option-1+caveat behaviour: a context condition (time, client, script, regex) on a member scope is not
 * evaluated during partial evaluation. A positive condition degrades to a miss, so the member stays reachable by direct
 * lookup but disappears from search and count. A negative condition fails closed, so it hides the member from search
 * across every membership, even one that is independently granted.
 */
@KeycloakIntegrationTest
public class GroupMemberContextConditionFallbackTest extends AbstractPermissionTest {

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak delegatedAdmin;

    private String adminId;

    @BeforeEach
    public void setUpAdmin() {
        adminId = realm.admin().users().searchByUsername("myadmin", true).get(0).getId();
    }

    @Test
    public void positiveTimeConditionIsReachableByIdButHiddenFromSearch() {
        GroupRepresentation group = createGroup("work-hours");
        UserRepresentation member = createUser("day-member");
        realm.admin().users().get(member.getId()).joinGroup(group.getId());
        createGroupPermission(group, Set.of(VIEW_MEMBERS),
                createUserPolicy(realm, adminPermissionsClient, "Delegated admin", adminId),
                timePolicy(Logic.POSITIVE, true));

        // Direct evaluation evaluates the time condition and grants, while partial evaluation treats the positive
        // condition as a miss, so the member is not returned by search or count.
        assertVisibility(delegatedAdmin.realm(realm.getName()).users(), member, true, false);
    }

    @Test
    public void negativeTimeConditionFailsClosedAcrossAnIndependentGrant() {
        GroupRepresentation granted = createGroup("granted");
        GroupRepresentation restricted = createGroup("restricted");
        UserRepresentation onlyGranted = createUser("only-granted");
        UserRepresentation shared = createUser("shared");
        realm.admin().users().get(onlyGranted.getId()).joinGroup(granted.getId());
        realm.admin().users().get(shared.getId()).joinGroup(granted.getId());
        realm.admin().users().get(shared.getId()).joinGroup(restricted.getId());

        var delegated = createUserPolicy(realm, adminPermissionsClient, "Delegated admin", adminId);
        createGroupPermission(granted, Set.of(VIEW_MEMBERS), delegated);
        // The negative condition currently permits (so direct evaluation still grants), but partial evaluation cannot
        // evaluate it and fails closed, hiding the shared member from search even though the granted group grants them.
        createGroupPermission(restricted, Set.of(VIEW_MEMBERS), delegated, timePolicy(Logic.NEGATIVE, false));

        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        assertVisibility(users, onlyGranted, true, true);
        assertVisibility(users, shared, true, false);
    }

    private TimePolicyRepresentation timePolicy(Logic logic, boolean matches) {
        TimePolicyRepresentation policy = new TimePolicyRepresentation();
        policy.setName("Time window " + logic + " " + matches);
        policy.setLogic(logic);
        if (matches) {
            policy.setNotBefore("2000-01-01");
        } else {
            policy.setNotOnOrAfter("2000-01-01");
        }
        try (Response response = getPolicies().time().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private void assertVisibility(UsersResource users, UserRepresentation user, boolean visibleById, boolean visibleBySearch) {
        String id = user.getId();
        String username = user.getUsername();
        assertAll(username,
                () -> {
                    if (visibleById) {
                        assertEquals(id, users.get(id).toRepresentation().getId(), "lookup by ID");
                    } else {
                        assertThrows(ForbiddenException.class, () -> users.get(id).toRepresentation(), "lookup by ID");
                    }
                },
                () -> assertEquals(visibleBySearch ? List.of(id) : List.of(),
                        users.searchByUsername(username, true).stream().map(UserRepresentation::getId).toList(), "exact search"),
                () -> assertEquals(visibleBySearch ? 1 : 0,
                        users.count(null, null, null, null, null, username, null, null, null, true, null), "exact count"));
    }
}
