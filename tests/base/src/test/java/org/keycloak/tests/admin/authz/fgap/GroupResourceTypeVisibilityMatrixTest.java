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
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.ForbiddenException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.EXTEND_CHILDREN;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Each scenario specifies which groups permit listing members and which users the delegated admin can see.
 * An authorized listing must return exactly the visible direct members. Each other listing must return HTTP 403.
 * User assertions cover direct lookup, exact username search, and exact count.
 */
@KeycloakIntegrationTest
public class GroupResourceTypeVisibilityMatrixTest {

    private static final String ENG = "/Eng";
    private static final String BACKEND = ENG + "/Backend";
    private static final String DATABASE = BACKEND + "/Database";
    private static final String APIS = BACKEND + "/APIs";
    private static final String FRONTEND = ENG + "/Frontend";
    private static final String ADMIN_UI = FRONTEND + "/adminUI";
    private static final String ACCOUNT_UI = FRONTEND + "/accountUI";
    private static final String SALES = "/Sales";
    private static final String EMEA = SALES + "/EMEA";
    private static final String EU = EMEA + "/EU";

    private static final Map<String, List<String>> MEMBERSHIPS = Map.ofEntries(
            Map.entry("erin", List.of(ENG)),
            Map.entry("ben", List.of(BACKEND)),
            Map.entry("alice", List.of(DATABASE)),
            Map.entry("ravi", List.of(APIS)),
            Map.entry("fran", List.of(FRONTEND)),
            Map.entry("uma", List.of(ADMIN_UI)),
            Map.entry("cara", List.of(ACCOUNT_UI)),
            Map.entry("sal", List.of(SALES)),
            Map.entry("emre", List.of(EMEA)),
            Map.entry("eva", List.of(EU)),
            Map.entry("alex", List.of(DATABASE, EU)),
            Map.entry("jules", List.of(APIS, ADMIN_UI)),
            Map.entry("noor", List.of(ADMIN_UI, ACCOUNT_UI)),
            Map.entry("morgan", List.of(BACKEND, DATABASE)),
            Map.entry("kai", List.of(ENG, EU)),
            Map.entry("robin", List.of(DATABASE, APIS, EU)),
            Map.entry("tess", List.of()));

    private static final List<String> BACKEND_SUBTREE = List.of(BACKEND, DATABASE, APIS);
    private static final List<String> ENG_SUBTREE = List.of(ENG, BACKEND, DATABASE, APIS, FRONTEND, ADMIN_UI, ACCOUNT_UI);
    private static final List<String> GROUP_PATHS = List.of(ENG, BACKEND, DATABASE, APIS, FRONTEND, ADMIN_UI, ACCOUNT_UI, SALES, EMEA, EU);

    @InjectRealm(config = MatrixRealm.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak delegatedAdmin;

    private ClientResource permissionsClient;
    private Map<String, String> userIds;
    private UserPolicyRepresentation grant;
    private UserPolicyRepresentation implicitDenial;
    private UserPolicyRepresentation explicitDenial;

    @BeforeEach
    public void setUpPolicies() {
        permissionsClient = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        userIds = realm.admin().users().list().stream().collect(Collectors.toMap(UserRepresentation::getUsername, UserRepresentation::getId));
        String adminId = userIds.get("myadmin");
        grant = PermissionTestUtils.createUserPolicy(realm, permissionsClient, "Allow delegated admin", adminId);
        implicitDenial = PermissionTestUtils.createUserPolicy(realm, permissionsClient, "Allow Sam only", userIds.get("sam"));
        explicitDenial = PermissionTestUtils.createUserPolicy(Logic.NEGATIVE, realm, permissionsClient, "Deny delegated admin", adminId);
    }

    @Test
    public void testP01NoPermissions() {
        assertVisibility(List.of());
    }

    @Test
    public void testP02RootGrantOff() {
        groupPermission(ENG, grant, false);

        assertVisibility(List.of(ENG), "erin", "kai");
    }

    @Test
    public void testP03RootGrantOn() {
        groupPermission(ENG, grant, true);

        assertVisibility(ENG_SUBTREE, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP04MiddleGrantOff() {
        groupPermission(BACKEND, grant, false);

        assertVisibility(List.of(BACKEND), "ben", "morgan");
    }

    @Test
    public void testP05MiddleGrantOn() {
        groupPermission(BACKEND, grant, true);

        assertVisibility(BACKEND_SUBTREE, "ben", "alice", "ravi", "alex", "jules", "morgan", "robin");
    }

    @Test
    public void testP06LeafGrantOff() {
        groupPermission(DATABASE, grant, false);

        assertVisibility(List.of(DATABASE), "alice", "alex", "morgan", "robin");
    }

    @Test
    public void testP07LeafGrantOn() {
        groupPermission(DATABASE, grant, true);

        assertVisibility(List.of(DATABASE), "alice", "alex", "morgan", "robin");
    }

    @Test
    public void testP08SiblingBranches() {
        groupPermission(BACKEND, grant, true);
        groupPermission(FRONTEND, implicitDenial, true);

        assertVisibility(BACKEND_SUBTREE, "ben", "alice", "ravi", "alex", "jules", "morgan", "robin");
    }

    @Test
    public void testP09TwoDelegatedRoots() {
        groupPermission(ENG, grant, true);
        groupPermission(SALES, implicitDenial, true);

        assertVisibility(ENG_SUBTREE, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP10OneRootScopedLocally() {
        groupPermission(ENG, grant, true);
        groupPermission(SALES, implicitDenial, false);

        assertVisibility(ENG_SUBTREE, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP11TwoGrants() {
        groupPermission(ENG, grant, true);
        groupPermission(SALES, grant, true);

        assertVisibility(GROUP_PATHS, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "sal", "emre", "eva", "alex", "jules", "noor", "morgan",
                "kai", "robin");
    }

    @Test
    public void testP12GrantAndProtectedRoot() {
        groupPermission(ENG, grant, true);
        groupPermission(SALES, explicitDenial, true);

        assertVisibility(ENG_SUBTREE, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "jules", "noor", "morgan");
    }

    @Test
    public void testP13DirectOnlyRootDenial() {
        groupPermission(ENG, grant, true);
        groupPermission(SALES, explicitDenial, false);

        assertVisibility(ENG_SUBTREE, "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP14LeafGrantAndImplicitDenial() {
        groupPermission(DATABASE, grant, false);
        groupPermission(EU, implicitDenial, false);

        assertVisibility(List.of(DATABASE), "alice", "alex", "morgan", "robin");
    }

    @Test
    public void testP15LeafGrantAndExplicitDenial() {
        groupPermission(DATABASE, grant, false);
        groupPermission(EU, explicitDenial, false);

        assertVisibility(List.of(DATABASE), "alice", "morgan");
    }

    @Test
    public void testP16AncestorGrantAndMiddleMissOff() {
        groupPermission(ENG, grant, true);
        groupPermission(BACKEND, implicitDenial, false);

        assertVisibility(List.of(ENG, DATABASE, APIS, FRONTEND, ADMIN_UI, ACCOUNT_UI),
                "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP17AncestorGrantAndMiddleMissOn() {
        groupPermission(ENG, grant, true);
        groupPermission(BACKEND, implicitDenial, true);

        // Backend's own permission decides group listings throughout its subtree. Its members can still inherit Eng's grant.
        assertVisibility(List.of(ENG, FRONTEND, ADMIN_UI, ACCOUNT_UI),
                "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "morgan", "kai", "robin");
    }

    @Test
    public void testP18AncestorGrantAndMiddleDenyOff() {
        groupPermission(ENG, grant, true);
        groupPermission(BACKEND, explicitDenial, false);

        assertVisibility(List.of(ENG, DATABASE, APIS, FRONTEND, ADMIN_UI, ACCOUNT_UI),
                "erin", "alice", "ravi", "fran", "uma", "cara", "alex", "jules", "noor", "kai", "robin");
    }

    @Test
    public void testP19AncestorGrantAndMiddleDenyOn() {
        groupPermission(ENG, grant, true);
        groupPermission(BACKEND, explicitDenial, true);

        assertVisibility(List.of(ENG, FRONTEND, ADMIN_UI, ACCOUNT_UI), "erin", "fran", "uma", "cara", "noor", "kai");
    }

    @Test
    public void testP20DirectException() {
        groupPermission(ENG, explicitDenial, true);
        groupPermission(BACKEND, grant, false);

        assertVisibility(List.of(BACKEND), "ben");
    }

    @Test
    public void testP21InheritedConflict() {
        groupPermission(ENG, explicitDenial, true);
        groupPermission(BACKEND, grant, true);

        assertVisibility(BACKEND_SUBTREE, "ben", "alice", "ravi", "alex", "morgan", "robin");
    }

    @Test
    public void testP22ExplicitLeafException() {
        groupPermission(ENG, explicitDenial, true);
        groupPermission(BACKEND, grant, true);
        groupPermission(DATABASE, grant, false);

        assertVisibility(BACKEND_SUBTREE, "ben", "alice", "ravi", "alex", "morgan", "robin");
    }

    @Test
    public void testP23ChildMissUnderProtection() {
        groupPermission(ENG, explicitDenial, true);
        groupPermission(DATABASE, implicitDenial, false);
        groupPermission(EU, grant, false);

        assertVisibility(List.of(EU), "eva");
    }

    @Test
    public void testP24OnlyTheSalesBranchGrants() {
        groupPermission(EU, grant, false);

        assertVisibility(List.of(EU), "eva", "alex", "kai", "robin");
    }

    @Test
    public void testP25SameGroupGrantAndMiss() {
        groupPermission(DATABASE, grant, false);
        groupPermission(DATABASE, implicitDenial, false);

        // The group listing requires both permissions on Database. One grant suffices for the user-level check.
        assertVisibility(List.of(), "alice", "alex", "morgan", "robin");
    }

    @Test
    public void testP26SameGroupGrantAndDenial() {
        groupPermission(DATABASE, grant, false);
        groupPermission(DATABASE, explicitDenial, false);
        groupPermission(EU, grant, false);

        assertVisibility(List.of(EU), "eva", "kai");
    }

    @Test
    public void testP27MixedFlagsOnOneGroup() {
        groupPermission(BACKEND, grant, true);
        groupPermission(BACKEND, explicitDenial, false);

        assertVisibility(List.of(DATABASE, APIS), "alice", "ravi", "alex", "jules", "robin");
    }

    @Test
    public void testP28ThreeMemberships() {
        groupPermission(DATABASE, grant, false);
        groupPermission(APIS, implicitDenial, false);
        groupPermission(EU, explicitDenial, false);

        assertVisibility(List.of(DATABASE), "alice", "morgan");
    }

    @Test
    public void testP29IndependentDirectUserGrant() {
        groupPermission(DATABASE, implicitDenial, false);
        PermissionTestUtils.createPermission(permissionsClient, userIds.get("alice"), USERS_RESOURCE_TYPE, Set.of(VIEW), grant);

        assertVisibility(List.of(), "alice");
    }

    @Test
    public void testP30UserGrantAgainstExplicitDenial() {
        groupPermission(BACKEND, explicitDenial, true);
        PermissionTestUtils.createPermission(permissionsClient, userIds.get("alice"), USERS_RESOURCE_TYPE, Set.of(VIEW), grant);

        assertVisibility(List.of());
    }

    @Test
    public void testP31UserGrantBeyondLocalDenial() {
        groupPermission(BACKEND, explicitDenial, false);
        PermissionTestUtils.createPermission(permissionsClient, userIds.get("alice"), USERS_RESOURCE_TYPE, Set.of(VIEW), grant);

        assertVisibility(List.of(), "alice");
    }

    @Test
    public void testP32AllUsersControl() {
        PermissionTestUtils.createAllPermission(permissionsClient, USERS_RESOURCE_TYPE, grant, Set.of(VIEW));

        assertVisibility(List.of(), "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "sal", "emre", "eva", "alex", "jules", "noor", "morgan",
                "kai", "robin", "tess");
    }

    @Test
    public void testP33AllUsersWithRootDenialOff() {
        groupPermission(ENG, explicitDenial, false);
        PermissionTestUtils.createAllPermission(permissionsClient, USERS_RESOURCE_TYPE, grant, Set.of(VIEW));

        assertVisibility(List.of(), "ben", "alice", "ravi", "fran", "uma", "cara", "sal", "emre", "eva", "alex", "jules", "noor", "morgan",
                "robin", "tess");
    }

    @Test
    public void testP34AllUsersWithRootDenialOn() {
        groupPermission(ENG, explicitDenial, true);
        PermissionTestUtils.createAllPermission(permissionsClient, USERS_RESOURCE_TYPE, grant, Set.of(VIEW));

        assertVisibility(List.of(), "sal", "emre", "eva", "tess");
    }

    @Test
    public void testP35AllUsersWithOtherDelegation() {
        groupPermission(BACKEND, implicitDenial, true);
        PermissionTestUtils.createAllPermission(permissionsClient, USERS_RESOURCE_TYPE, grant, Set.of(VIEW));

        assertVisibility(List.of(), "erin", "ben", "alice", "ravi", "fran", "uma", "cara", "sal", "emre", "eva", "alex", "jules", "noor", "morgan",
                "kai", "robin", "tess");
    }

    @Test
    public void testP36ThreeLevelDeployment() {
        groupPermission(ENG, grant, true);
        groupPermission(BACKEND, explicitDenial, false);
        groupPermission(DATABASE, grant, false);
        groupPermission(FRONTEND, implicitDenial, false);
        groupPermission(ADMIN_UI, grant, false);
        groupPermission(ACCOUNT_UI, explicitDenial, false);
        groupPermission(SALES, implicitDenial, true);
        groupPermission(EMEA, grant, false);

        assertVisibility(List.of(ENG, DATABASE, APIS, ADMIN_UI, EMEA),
                "erin", "alice", "ravi", "fran", "uma", "emre", "alex", "jules", "kai", "robin");
    }

    @Test
    public void testDirectUserGrantOverridesOnlyAllGroupsFallback() {
        PermissionTestUtils.createAllPermission(permissionsClient, GROUPS_RESOURCE_TYPE, explicitDenial, Set.of(VIEW_MEMBERS));
        groupPermission(BACKEND, explicitDenial, false);
        groupPermission(APIS, implicitDenial, false);
        groupPermission(EU, explicitDenial, false);

        // Alice only has a non-extending ancestor, Ravi has an unmatched permission. Alex and Morgan
        // also belong directly to a group with an explicit denial.
        for (String user : List.of("alice", "ravi", "alex", "morgan")) {
            PermissionTestUtils.createPermission(permissionsClient, userIds.get(user), USERS_RESOURCE_TYPE, Set.of(VIEW), grant);
        }
        assertVisibility(List.of(), "alice", "ravi");
    }

    private void groupPermission(String path, UserPolicyRepresentation policy, boolean extendChildren) {
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName(KeycloakModelUtils.generateId());
        permission.setResourceType(GROUPS_RESOURCE_TYPE);
        permission.setResources(Set.of(realm.admin().getGroupByPath(path).getId()));
        permission.setScopes(Set.of(VIEW_MEMBERS));
        permission.setConfig(Map.of(EXTEND_CHILDREN, Boolean.toString(extendChildren)));
        permission.addPolicy(policy.getName());
        PermissionTestUtils.createPermission(permissionsClient, permission);
    }

    private void assertVisibility(List<String> listableGroups, String... expectedVisibleUsers) {
        Set<String> visible = Set.of(expectedVisibleUsers);
        UsersResource users = delegatedAdmin.realm(realm.getName()).users();

        assertAll(
                () -> assertAll(MEMBERSHIPS.keySet().stream().sorted().map(username -> () -> {
                    String id = userIds.get(username);
                    assertNotNull(id, username);
                    boolean expected = visible.contains(username);
                    assertAll(username,
                            () -> {
                                if (expected) {
                                    assertEquals(id, users.get(id).toRepresentation().getId(), "lookup by ID");
                                } else {
                                    assertThrows(ForbiddenException.class, () -> users.get(id).toRepresentation(), "lookup by ID");
                                }
                            },
                            () -> assertEquals(expected ? List.of(id) : List.of(),
                                    users.searchByUsername(username, true).stream().map(UserRepresentation::getId).toList(), "exact search"),
                            () -> assertEquals(expected ? 1 : 0,
                                    users.count(null, null, null, null, null, username, null, null, null, true, null), "exact count"));
                })),
                () -> assertGroupMembers(listableGroups, visible));
    }

    private void assertGroupMembers(List<String> listableGroups, Set<String> visible) {
        var groups = delegatedAdmin.realm(realm.getName()).groups();

        assertAll(GROUP_PATHS.stream().map(path -> () -> {
            String groupId = realm.admin().getGroupByPath(path).getId();
            var group = groups.group(groupId);
            if (!listableGroups.contains(path)) {
                assertThrows(ForbiddenException.class, group::members, "members of " + path);
                return;
            }

            List<String> expectedMemberIds = MEMBERSHIPS.entrySet().stream()
                    .filter(entry -> entry.getValue().contains(path) && visible.contains(entry.getKey()))
                    .map(Map.Entry::getKey)
                    .sorted()
                    .map(userIds::get)
                    .toList();
            List<String> actual = group.members().stream().map(UserRepresentation::getId).toList();
            assertEquals(expectedMemberIds, actual, "members of " + path);
        }));
    }

    public static class MatrixRealm extends RealmAdminPermissionsConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            super.configure(realm);
            realm.groups(
                    GroupBuilder.create("Eng").subGroups(
                            GroupBuilder.create("Backend").subGroups("Database", "APIs"),
                            GroupBuilder.create("Frontend").subGroups("adminUI", "accountUI")),
                    GroupBuilder.create("Sales").subGroups(GroupBuilder.create("EMEA").subGroups("EU")));
            realm.users(UserBuilder.create("sam"));
            MEMBERSHIPS.forEach((username, paths) -> realm.users(UserBuilder.create(username).groups(paths.toArray(String[]::new))));
            return realm;
        }
    }
}
