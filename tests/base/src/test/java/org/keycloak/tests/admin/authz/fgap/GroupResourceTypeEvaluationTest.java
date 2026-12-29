/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.GroupResource;
import org.keycloak.admin.client.resource.GroupsResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.GroupModel;
import org.keycloak.models.GroupProvider;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.providers.runonserver.FetchOnServer;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.utils.GroupUtils;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.IMPERSONATE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.IMPERSONATE_MEMBERS;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERS;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERSHIP;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class GroupResourceTypeEvaluationTest extends AbstractPermissionTest {

    @InjectUser(ref = "alice")
    ManagedUser userAlice;

    @InjectUser(ref = "jdoe")
    ManagedUser userJdoe;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak realmAdminClient;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    private final String groupName = "top_group";
    private final GroupRepresentation topGroup = new GroupRepresentation();

    @BeforeEach // cannot use @BeforeAll, realm is not initializaed yet
    public void onBefore() {
        topGroup.setName(groupName);
        try (Response response = realm.admin().groups().add(topGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            topGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(topGroup.getId()).remove());
        }
        realm.admin().users().get(userAlice.getId()).joinGroup(topGroup.getId());
    }

    @Test
    public void testMoveGroupRequiresManagePermissionOnChild() {
        // create two groups: parentGroup and childGroup
        GroupRepresentation parentGroup = new GroupRepresentation();
        parentGroup.setName("parent_group");
        try (Response response = realm.admin().groups().add(parentGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            parentGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(parentGroup.getId()).remove());
        }

        GroupRepresentation childGroup = new GroupRepresentation();
        childGroup.setName("child_group");
        try (Response response = realm.admin().groups().add(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            childGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(childGroup.getId()).remove());
        }

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());

        // grant manage on parentGroup only
        createGroupPermission(parentGroup, Set.of(VIEW, MANAGE), policy);

        // moving childGroup into parentGroup should be forbidden — myadmin has no manage permission on childGroup
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).subGroup(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        }

        // now grant manage on childGroup as well
        createGroupPermission(childGroup, Set.of(VIEW, MANAGE), policy);

        // moving childGroup into parentGroup should succeed
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).subGroup(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.NO_CONTENT.getStatusCode()));
        }
    }

    @Test
    public void testMoveGroupRequiresPermissionToGrantAdminRoles() {
        GroupRepresentation source = createGroup("source");
        GroupRepresentation destination = createGroup("destination");
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(Set.of(source, destination), Set.of(VIEW, MANAGE), policy);

        // Resource permissions allow the move while the destination grants no administrative roles.
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(destination.getId()).subGroup(source)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        try (Response response = realm.admin().groups().add(source)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().groups().group(destination.getId()).roles().clientLevel(realmManagementId).add(List.of(realmAdminRole));

        // The same resource permissions do not authorize granting the destination's administrative roles.
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(destination.getId()).subGroup(source)) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }
        assertNull(realm.admin().groups().group(source.getId()).toRepresentation().getParentId());
    }

    @Test
    public void testRenameGroupRequiresPermissionToGrantAdminRoles() {
        GroupRepresentation adminGroup = createGroup("admin-group");
        GroupRepresentation safeGroup = createGroup("safe-group");
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(Set.of(adminGroup, safeGroup), Set.of(VIEW, MANAGE), policy);

        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().groups().group(adminGroup.getId()).roles().clientLevel(realmManagementId).add(List.of(realmAdminRole));

        // Map an ordinary role the delegated admin is not allowed to grant to the non-admin group
        realm.admin().roles().create(new RoleRepresentation("ordinary-role", null, false));
        RoleRepresentation ordinaryRole = realm.admin().roles().get("ordinary-role").toRepresentation();
        realm.cleanup().add(r -> r.roles().deleteRole("ordinary-role"));
        realm.admin().groups().group(safeGroup.getId()).roles().realmLevel().add(List.of(ordinaryRole));
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).groups().group(safeGroup.getId())
                .roles().realmLevel().add(List.of(ordinaryRole)));

        // Renaming non-admin group succeeds, as only admin roles require permission to be granted
        safeGroup.setName("renamed-safe-group");
        realmAdminClient.realm(realm.getName()).groups().group(safeGroup.getId()).update(safeGroup);
        assertEquals("renamed-safe-group", realm.admin().groups().group(safeGroup.getId()).toRepresentation().getName());

        // Renaming admin group fails with 403
        adminGroup.setName("renamed-admin-group");
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).groups().group(adminGroup.getId()).update(adminGroup));
    }

    @Test
    public void testRenameGroupConflictsWithHiddenSibling() {
        GroupRepresentation source = createGroup("source");
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(source, Set.of(VIEW, MANAGE), policy);

        GroupsResource groups = realmAdminClient.realm(realm.getName()).groups();
        assertThrows(ForbiddenException.class, () -> groups.group(topGroup.getId()).toRepresentation());

        source.setName(topGroup.getName());
        ClientErrorException error = assertThrows(ClientErrorException.class, () -> groups.group(source.getId()).update(source));
        try (Response response = error.getResponse()) {
            assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
            assertEquals("Sibling group named '" + topGroup.getName() + "' already exists.",
                    response.readEntity(ErrorRepresentation.class).getErrorMessage());
        }
    }

    @Test
    public void testRenameGroupHoldingDescendantAdminRoleIsNotEnoughToGrantIt() {
        GroupRepresentation parent = createGroup("parent");
        GroupRepresentation child = new GroupRepresentation();
        child.setName("admin-child");
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(child)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            child.setId(ApiUtil.getCreatedId(response));
        }

        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation viewRealmRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.VIEW_REALM).toRepresentation();
        realm.admin().groups().group(child.getId()).roles().clientLevel(realmManagementId).add(List.of(viewRealmRole));

        // The delegated manager holds the very same admin role the descendant maps, but is neither a realm admin nor allowed to grant it
        String adminId = realm.admin().users().search("myadmin").get(0).getId();
        realm.admin().users().get(adminId).roles().clientLevel(realmManagementId).add(List.of(viewRealmRole));

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", adminId);
        createGroupPermission(parent, Set.of(VIEW, MANAGE), policy);

        parent.setName("renamed-parent");
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).groups().group(parent.getId()).update(parent));
        assertEquals("parent", realm.admin().groups().group(parent.getId()).toRepresentation().getName());
    }

    @Test
    public void testUpdateDescriptionWithoutPermissionToGrantAdminRoles() {
        GroupRepresentation adminGroup = createGroup("admin-group");
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(adminGroup, Set.of(VIEW, MANAGE), policy);

        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().groups().group(adminGroup.getId()).roles().clientLevel(realmManagementId).add(List.of(realmAdminRole));

        GroupResource group = realmAdminClient.realm(realm.getName()).groups().group(adminGroup.getId());
        GroupRepresentation update = group.toRepresentation();
        update.setDescription("Updated description");
        group.update(update);

        update.setName("renamed-admin-group");
        assertThrows(ForbiddenException.class, () -> group.update(update));

        GroupRepresentation saved = group.toRepresentation();
        assertEquals(adminGroup.getName(), saved.getName());
        assertEquals("Updated description", saved.getDescription());
    }

    @Test
    public void testDeleteGroupRequiresPermissionToGrantAdminRoles() {
        GroupRepresentation adminGroup = createGroup("admin-group");
        GroupRepresentation safeGroup = createGroup("safe-group");
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(Set.of(adminGroup, safeGroup), Set.of(VIEW, MANAGE), policy);

        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().groups().group(adminGroup.getId()).roles().clientLevel(realmManagementId).add(List.of(realmAdminRole));

        // Deleting non-admin group succeeds
        realmAdminClient.realm(realm.getName()).groups().group(safeGroup.getId()).remove();
        assertThrows(NotFoundException.class, () -> realm.admin().groups().group(safeGroup.getId()).toRepresentation());

        // Deleting admin group fails with 403
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).groups().group(adminGroup.getId()).remove());
        assertNotNull(realm.admin().groups().group(adminGroup.getId()).toRepresentation());
    }

    @Test
    @DatabaseTest
    public void testSubtreeCheckSeesHiddenAdminChildWhenSubgroupsAreNotCached() {
        GroupRepresentation parent = createGroup("parent");
        GroupRepresentation child = new GroupRepresentation();
        child.setName("hidden-admin-child");
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(child)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            child.setId(ApiUtil.getCreatedId(response));
        }
        String realmManagementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagementId).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().groups().group(child.getId()).roles().clientLevel(realmManagementId).add(List.of(realmAdminRole));

        // permissions only on the parent, the admin child is hidden from myadmin
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy",
                realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(parent, Set.of(VIEW, MANAGE), policy);

        // groups read straight from the database, as when the realm cache is disabled: the subgroups query is filtered
        String result = runOnServer.fetch(SubtreeCheck.uncached(realm.getName(), realm.admin().users().search("myadmin").get(0).getId(), parent.getId()), String.class);

        assertThat(result, equalTo("visibleChildren=0,check=forbidden"));
    }

    @ParameterizedTest(name = "Uncached parent: {0}")
    @ValueSource(booleans = {false, true})
    @DatabaseTest
    public void testAllowedDeleteRemovesEntireSubtreeIncludingHiddenChildren(boolean uncachedParent) {
        GroupRepresentation parent = createGroup("parent-to-delete");
        GroupRepresentation child = new GroupRepresentation();
        child.setName("hidden-child");
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(child)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            child.setId(ApiUtil.getCreatedId(response));
        }

        // Parent is manageable by myadmin, but child is hidden from myadmin (not in any policy/permission)
        String adminId = realm.admin().users().search("myadmin").get(0).getId();
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", adminId);
        createGroupPermission(parent, Set.of(VIEW, MANAGE), policy);

        if (uncachedParent) {
            runOnServer.run(SubtreeCheck.removeUncachedParent(realm.getName(), adminId, parent.getId()));
        } else {
            realmAdminClient.realm(realm.getName()).groups().group(parent.getId()).remove();
        }

        // Verify parent is removed
        assertThrows(NotFoundException.class, () -> realm.admin().groups().group(parent.getId()).toRepresentation());
        // Verify hidden child is also removed from database, not orphaned!
        assertThrows(NotFoundException.class, () -> realm.admin().groups().group(child.getId()).toRepresentation());
    }

    @Test
    public void testMoveGroupToTopLevelRequiresManagePermissionOnChild() {
        // create parentGroup and childGroup, with childGroup nested under parentGroup
        GroupRepresentation parentGroup = new GroupRepresentation();
        parentGroup.setName("parent_group");
        try (Response response = realm.admin().groups().add(parentGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            parentGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(parentGroup.getId()).remove());
        }

        GroupRepresentation childGroup = new GroupRepresentation();
        childGroup.setName("child_group");
        try (Response response = realm.admin().groups().group(parentGroup.getId()).subGroup(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            childGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(childGroup.getId()).remove());
        }

        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Allow My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        UserPolicyRepresentation denyPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());

        // positive: allow manage on all groups
        createAllPermission(adminPermissionsClient, GROUPS_RESOURCE_TYPE, allowPolicy, Set.of(VIEW, MANAGE));

        // negative: deny manage on childGroup specifically
        ScopePermissionRepresentation denyPermission = createGroupPermission(childGroup, Set.of(VIEW, MANAGE), denyPolicy);

        // moving childGroup to top-level should be forbidden — myadmin is denied manage on childGroup
        try (Response response = realmAdminClient.realm(realm.getName()).groups().add(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        }

        // remove the deny permission
        getScopePermissionsResource(adminPermissionsClient).findById(denyPermission.getId()).remove();

        // moving childGroup to top-level should now succeed
        try (Response response = realmAdminClient.realm(realm.getName()).groups().add(childGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.NO_CONTENT.getStatusCode()));
        }
    }

    @Test
    public void testCanViewUserByViewGroupMembers() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // my admin should NOT be able to see Alice
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertTrue(search.isEmpty());

        // allow my admin to view members of the group where Alice is member of
        createGroupPermission(topGroup, Set.of(VIEW_MEMBERS), allowMyAdminPermission);

        // my admin should be able to see Alice due to her membership and VIEW_MEMBERS permission
        search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());
    }

    @Test
    public void testCanViewUserByManageGroupMembers() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // my admin should NOT be able to see Alice
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertTrue(search.isEmpty());

        // my admin should not be able to manage yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).update(UserBuilder.create().email("email@test.com").build());
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // allow my admin to manage members of the group where Alice is member of
        createGroupPermission(topGroup, Set.of(VIEW_MEMBERS, MANAGE_MEMBERS), allowMyAdminPermission);

        // my admin should be able to see Alice due to her membership and MANAGE_MEMBERS permission
        search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());

        // my admin should be able to update Alice due to her membership and MANAGE_MEMBERS permission
        realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).update(UserBuilder.create().email("email@test.com").build());
        assertEquals("email@test.com", realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).toRepresentation().getEmail());
    }

    @Test
    public void testManageAllGroups() {
        // myadmin shouldn't be able to create groups just yet
        try (Response response = realmAdminClient.realm(realm.getName()).groups().add(new GroupRepresentation())) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        // myadmin shouldn't be able to add child for a group
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).subGroup(new GroupRepresentation())) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        // myadmin shouldn't be able to map roles for group
        try {
            realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).roles().realmLevel().add(List.of());
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        //create all-groups permission for "myadmin" (so that myadmin can manage all groups in the realm)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createAllGroupsPermission(policy, Set.of(VIEW, MANAGE));

        // creating group requires manage scope
        GroupRepresentation group = new GroupRepresentation();
        group.setName("testGroup");
        String testGroupId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).groups().add(group));
        group.setId(testGroupId);

        // it should be possible to update the group due to fallback to all-groups permission
        group.setName("newGroup");
        realmAdminClient.realm(realm.getName()).groups().group(testGroupId).update(group);
        assertEquals("newGroup", realmAdminClient.realm(realm.getName()).groups().group(testGroupId).toRepresentation().getName());

        // it should be possible to add the child to the group now
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).subGroup(group)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        // it should be possible to map roles now
        // trying with non existent role as we need to test manage permission for groups (not `auth.roles().requireMapRole(roleModel);`)
        // expecting NotFoundException
        try {
            realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).roles().realmLevel().add(List.of(new RoleRepresentation("non_existent", null, false)));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(NotFoundException.class));
        }
    }

    @Test
    public void testManageGroup() {
        // create group
        GroupRepresentation myGroup = new GroupRepresentation();
        myGroup.setName("my_group");

        try (Response response = realm.admin().groups().add(myGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            myGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(myGroup.getId()).remove());
        }

        //create group permission for "myadmin" to manage the myGroup
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(myGroup, Set.of(VIEW, MANAGE), policy);

        // myadmin shouldn't be able to update the topGroup
        try {
            realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).update(myGroup);
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // it should be possible to update the myGroup
        myGroup.setName("newGroup");
        realmAdminClient.realm(realm.getName()).groups().group(myGroup.getId()).update(myGroup);
        assertEquals("newGroup", realmAdminClient.realm(realm.getName()).groups().group(myGroup.getId()).toRepresentation().getName());

        // it should not be possible to add child to the topGroup
        GroupRepresentation subGroup = new GroupRepresentation();
        subGroup.setName("subGroup");
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).subGroup(subGroup)) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        // it should be possible to add child to the myGroup
        try (Response response = realmAdminClient.realm(realm.getName()).groups().group(myGroup.getId()).subGroup(subGroup)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }

        // it should not be possible to map roles to topGroup
        try {
            realmAdminClient.realm(realm.getName()).groups().group(topGroup.getId()).roles().realmLevel().add(List.of(new RoleRepresentation("non_existent", null, false)));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // it should be possible to map roles to myGroup
        // trying with non existent role as we need to test manage permission for groups (not `auth.roles().requireMapRole(roleModel);`)
        // expecting NotFoundException
        try {
            realmAdminClient.realm(realm.getName()).groups().group(myGroup.getId()).roles().realmLevel().add(List.of(new RoleRepresentation("non_existent", null, false)));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(NotFoundException.class));
        }
    }

    @Test
    public void testViewGroups() {
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());

        // should not see the groups
        List<GroupRepresentation> search = realmAdminClient.realm(realm.getName()).groups().groups();
        assertThat(search, hasSize(0));

        // create group
        GroupRepresentation myGroup = new GroupRepresentation();
        myGroup.setName("my_group");

        try (Response response = realm.admin().groups().add(myGroup)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            myGroup.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.groups().group(myGroup.getId()).remove());
        }

        //create permission to view myGroup
        createGroupPermission(myGroup, Set.of(VIEW), policy);

        // myadmin should be able to view only myGroup
        search = realmAdminClient.realm(realm.getName()).groups().groups();
        assertThat(search, hasSize(1));
        assertThat(search.get(0).getName(), equalTo(myGroup.getName()));

        // create view all groups permission for myadmin
        createAllGroupsPermission(policy, Set.of(VIEW));

        // now two groups should be returned (myGroup, topGroup)
        search = realmAdminClient.realm(realm.getName()).groups().groups();
        assertThat(search, hasSize(2));
    }

    @Test
    public void testManageGroupMembership() {
        // myadmin shouldn't be able to manage group membership of the user just yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).joinGroup("no-such");
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        //create all-users permission for "myadmin" (so that myadmin can add users into a group)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createAllUserPermission(policy, Set.of(MANAGE_GROUP_MEMBERSHIP));

        //create group permission to allow manage membership for the group
        createGroupPermission(topGroup, Set.of(MANAGE_MEMBERSHIP), policy);

        
        //create new user
        String bobId = ApiUtil.getCreatedId(realm.admin().users().create(UserBuilder.create().username("bob").build()));
        realm.cleanup().add(r -> r.users().delete(bobId));

        //check myadmin can manage membership
        realmAdminClient.realm(realm.getName()).users().get(bobId).joinGroup(topGroup.getId());
    }

    @Test
    public void testCreateGroupMembers() {
        //create group permission for "topGroup" to allow "myadmin" view, manage-members and manage-membership
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createGroupPermission(topGroup, Set.of(VIEW, MANAGE_MEMBERSHIP, MANAGE_MEMBERS), policy);
        
        //create new user as realm user should fail
        try (Response response = realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username("bob").build())) {
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        }
        //create new user as member of different group should fail
        try (Response response = realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username("bob").groups("different_group").build())) {
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        }

        String bobId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username("bob").groups("/" + groupName).build()));
        realm.cleanup().add(r -> r.users().delete(bobId));
    }

    @Test
    public void testEvaluateAllResourcePermissionsForSpecificResourcePermission() {
        UserRepresentation adminUser = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin", adminUser.getId());
        ScopePermissionRepresentation allResourcesPermission = createAllPermission(adminPermissionsClient, GROUPS_RESOURCE_TYPE, allowPolicy, Set.of(MANAGE, MANAGE_MEMBERSHIP));
        // all resource permissions grants manage scope
        GroupsResource groups = realmAdminClient.realm(realm.getName()).groups();
        groups.group(topGroup.getId()).update(topGroup);

        ScopePermissionRepresentation resourcePermission = createPermission(adminPermissionsClient, topGroup.getId(), GROUPS_RESOURCE_TYPE, Set.of(MANAGE), allowPolicy);
        // both all and specific resource permission grants manage scope
        groups.group(topGroup.getId()).update(topGroup);

        allResourcesPermission = getScopePermissionsResource(adminPermissionsClient).findByName(allResourcesPermission.getName());
        allResourcesPermission.setScopes(Set.of(MANAGE_MEMBERSHIP));
        getScopePermissionsResource(adminPermissionsClient).findById(allResourcesPermission.getId()).update(allResourcesPermission);
        // all resource permission does not have the manage scope but the scope is granted by the resource permission
        groups.group(topGroup.getId()).update(topGroup);

        resourcePermission = getScopePermissionsResource(adminPermissionsClient).findByName(resourcePermission.getName());
        resourcePermission.setScopes(Set.of(MANAGE_MEMBERSHIP));
        getScopePermissionsResource(adminPermissionsClient).findById(resourcePermission.getId()).update(resourcePermission);
        try {
            // neither the all and specific resource permission grants access to the manage scope
            groups.group(topGroup.getId()).update(topGroup);
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}

        allResourcesPermission.setScopes(Set.of(MANAGE));
        getScopePermissionsResource(adminPermissionsClient).findById(allResourcesPermission.getId()).update(allResourcesPermission);
        // all resource permission grants access again to manage
        groups.group(topGroup.getId()).update(topGroup);

        UserPolicyRepresentation notAllowPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin", adminUser.getId());
        createPermission(adminPermissionsClient, topGroup.getId(), GROUPS_RESOURCE_TYPE, Set.of(MANAGE), notAllowPolicy);
        try {
            // a specific resource permission that explicitly negates access to the manage scope denies access to the scope
            groups.group(topGroup.getId()).update(topGroup);
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}

        resourcePermission = getScopePermissionsResource(adminPermissionsClient).findByName(resourcePermission.getName());
        resourcePermission.setScopes(Set.of(MANAGE));
        getScopePermissionsResource(adminPermissionsClient).findById(resourcePermission.getId()).update(resourcePermission);
        try {
            // the specific resource permission that explicitly negates access to the manage scope denies access to the scope
            // even though there is another resource permission that grants access to the scope - conflict resolution denies by default
            groups.group(topGroup.getId()).update(topGroup);
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}
    }

    @Test
    public void testImpersonateMembers() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // my admin should not be able to manage yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // allow my admin to impersonate members of the group where Alice is member of
        createGroupPermission(topGroup, Set.of(IMPERSONATE_MEMBERS), allowMyAdminPermission);

        realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
        realmAdminClient.tokenManager().logout();
    }

    @Test
    public void testImpersonateMembersFromChildGroups() {
        // my admin should not be able to manage yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userJdoe.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        GroupRepresentation subGroup = new GroupRepresentation();
        subGroup.setName("testSubGroup");
        String testGroupId = ApiUtil.getCreatedId(realm.admin().groups().add(subGroup));
        subGroup.setId(testGroupId);
        realm.admin().groups().group(topGroup.getId()).subGroup(subGroup).close();
        realm.admin().users().get(userJdoe.getId()).joinGroup(subGroup.getId());
        assertTrue(userJdoe.admin().groups().stream().map(GroupRepresentation::getName).allMatch(subGroup.getName()::equals));

        // allow my admin to impersonate members of the group and its children
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createGroupPermission(topGroup, Set.of(IMPERSONATE_MEMBERS), allowMyAdminPermission);

        realmAdminClient.realm(realm.getName()).users().get(userJdoe.getId()).impersonate();
        realmAdminClient.tokenManager().logout();

        UserPolicyRepresentation denyPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), USERS_RESOURCE_TYPE, Set.of(IMPERSONATE), denyPolicy);
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        } finally {
            realmAdminClient.tokenManager().logout();
        }

        realmAdminClient.realm(realm.getName()).users().get(userJdoe.getId()).impersonate();
        realmAdminClient.tokenManager().logout();
    }

    @Test
    public void testChildrenEndpointRequiresQueryRole() {
        GroupRepresentation parentGroup = createGroup("parent-group");

        GroupRepresentation hiddenChildGroup = new GroupRepresentation();
        hiddenChildGroup.setName("hidden-child-group");
        try (Response response = realm.admin().groups().group(parentGroup.getId()).subGroup(hiddenChildGroup)) {
            hiddenChildGroup.setId(ApiUtil.getCreatedId(response));
        }
        hiddenChildGroup.setAttributes(Map.of("hidden", List.of("child-secret-attr")));
        realm.admin().groups().group(hiddenChildGroup.getId()).update(hiddenChildGroup);

        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);

        // remove all query roles from myadmin
        String realmMgmtId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        List<RoleRepresentation> queryRoles = List.of(AdminRoles.QUERY_USERS, AdminRoles.QUERY_GROUPS, AdminRoles.QUERY_CLIENTS).stream()
                .map(roleName -> realm.admin().clients().get(realmMgmtId).roles().get(roleName).toRepresentation())
                .toList();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmMgmtId).remove(queryRoles);

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createGroupPermission(parentGroup, Set.of(VIEW), policy);

        // limited admin can still view parent group directly (requireView passes via FGAP)
        realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).toRepresentation();

        // children endpoint requires query role — should be forbidden without it
        try {
            realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).getSubGroups(-1, -1, false);
            fail("Should not be able to list children without query role");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        try {
            realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).getSubGroups("hidden-child-group", true, -1, -1, false);
            fail("Should not be able to search children without query role");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
    }

    @Test
    public void testChildrenEndpointFilteredByGroupPermissions() {
        GroupRepresentation parentGroup = createGroup("parent-group");

        GroupRepresentation hiddenChildGroup = new GroupRepresentation();
        hiddenChildGroup.setName("hidden-child-group");
        try (Response response = realm.admin().groups().group(parentGroup.getId()).subGroup(hiddenChildGroup)) {
            hiddenChildGroup.setId(ApiUtil.getCreatedId(response));
        }
        hiddenChildGroup.setAttributes(Map.of("hidden", List.of("child-secret-attr")));
        realm.admin().groups().group(hiddenChildGroup.getId()).update(hiddenChildGroup);

        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createGroupPermission(parentGroup, Set.of(VIEW), policy);

        // limited admin can view parent group
        realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).toRepresentation();

        // limited admin cannot view hidden child group directly
        try {
            realmAdminClient.realm(realm.getName()).groups().group(hiddenChildGroup.getId()).toRepresentation();
            fail("Should not be able to access hidden child group directly");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // searching for hidden child group by name returns empty
        List<GroupRepresentation> search = realmAdminClient.realm(realm.getName()).groups().groups("hidden-child-group", -1, -1, false);
        assertTrue(search.isEmpty());

        // children endpoint must not return hidden child group (partial evaluator filters it)
        List<GroupRepresentation> children = realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).getSubGroups(-1, -1, false);
        assertTrue(children.isEmpty());

        // exact name search via children endpoint must not return hidden child group
        children = realmAdminClient.realm(realm.getName()).groups().group(parentGroup.getId()).getSubGroups("hidden-child-group", true, -1, -1, false);
        assertTrue(children.isEmpty());

        // full admin still sees the child
        List<GroupRepresentation> adminChildren = realm.admin().groups().group(parentGroup.getId()).getSubGroups(-1, -1, false);
        assertThat(adminChildren, hasSize(1));
        assertEquals("hidden-child-group", adminChildren.get(0).getName());
    }

    private ScopePermissionRepresentation createAllGroupsPermission(UserPolicyRepresentation policy, Set<String> scopes) {
        return createAllPermission(adminPermissionsClient, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, policy, scopes);
    }

    private ScopePermissionRepresentation createAllUserPermission(UserPolicyRepresentation policy, Set<String> scopes) {
        return createAllPermission(adminPermissionsClient, AdminPermissionsSchema.USERS_RESOURCE_TYPE, policy, scopes);
    }

    static final class SubtreeCheck {

        static RunOnServer removeUncachedParent(String realmName, String adminId, String groupId) {
            return session -> {
                RealmModel realmModel = session.realms().getRealmByName(realmName);
                session.getContext().setRealm(realmModel);
                UserModel admin = session.users().getUserById(realmModel, adminId);
                AdminPermissionsSchema.setAdminUser(session, admin);
                AdminPermissionEvaluator auth = AdminPermissions.evaluator(session, realmModel, realmModel, admin);

                GroupModel group = ((GroupProvider) session.getProvider(RealmProvider.class)).getGroupById(realmModel, groupId);
                auth.groups().requireManage(group);
                GroupUtils.checkAdminGroupRolesInSubtree(session, group, auth);

                assertEquals(0, group.getSubGroupsStream().count());
                assertTrue(session.groups().removeGroup(realmModel, group));
            };
        }

        static FetchOnServer uncached(String realmName, String adminId, String groupId) {
            return session -> {
                RealmModel realmModel = session.realms().getRealmByName(realmName);
                session.getContext().setRealm(realmModel);
                UserModel admin = session.users().getUserById(realmModel, adminId);
                AdminPermissionsSchema.setAdminUser(session, admin);
                AdminPermissionEvaluator auth = AdminPermissions.evaluator(session, realmModel, realmModel, admin);

                // the JPA provider reads straight from the database, bypassing the realm cache
                GroupModel group = ((GroupProvider) session.getProvider(RealmProvider.class)).getGroupById(realmModel, groupId);
                long visibleChildren = group.getSubGroupsStream().count();
                String check;
                try {
                    GroupUtils.checkAdminGroupRolesInSubtree(session, group, auth);
                    check = "allowed";
                } catch (ForbiddenException e) {
                    check = "forbidden";
                }
                return "visibleChildren=" + visibleChildren + ",check=" + check;
            };
        }
    }
}
