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

package org.keycloak.tests.scim.tck;

import java.util.List;
import java.util.Optional;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.scim.client.ResourceFilter;
import org.keycloak.scim.client.ScimClient;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.protocol.request.PatchRequest;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.group.Group;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.scim.client.annotations.InjectScimClient;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;

import static org.keycloak.scim.resource.Scim.getCoreSchema;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.ADMIN_CHILD_GROUP;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.ADMIN_GROUP;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.ADMIN_PARENT_GROUP;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.ADMIN_USER;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.ADMIN_VIA_COMPOSITE_GROUP;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.REGULAR_GROUP;
import static org.keycloak.tests.scim.tck.AdminGroupProtectionRealmConfig.REGULAR_USER;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class AdminGroupProtectionTest {

    @InjectRealm(config = AdminGroupProtectionRealmConfig.class)
    ManagedRealm realm;

    @InjectScimClient
    ScimClient client;

    @Test
    public void testAdminGroupGetByIdReturnsMinimalRepresentation() {
        String groupId = getGroupId(ADMIN_GROUP);
        Group result = client.groups().get(groupId);

        assertNotNull(result);
        assertEquals(ADMIN_GROUP, result.getDisplayName());
        assertTrue(result.hasSchema(getCoreSchema(result.getClass())));
        assertNull(result.getMeta().getCreated());
        assertNull(result.getMembers());
    }

    @Test
    public void testAdminGroupInFilteredSearchWithMinimalRepresentation() {
        String filter = ResourceFilter.filter().eq("displayName", ADMIN_GROUP).build();
        ListResponse<Group> response = client.groups().getAll(filter);
        assertEquals(1, response.getTotalResults());

        Group group = response.getResources().get(0);
        assertEquals(ADMIN_GROUP, group.getDisplayName());
    }

    @Test
    public void testAdminGroupCannotBeUpdated() {
        String groupId = getGroupId(ADMIN_GROUP);

        Group group = new Group();
        group.setId(groupId);
        group.setDisplayName("updated-name");

        try {
            client.groups().update(group);
            fail("Should not be able to update admin group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testAdminGroupCannotBeDeleted() {
        String groupId = getGroupId(ADMIN_GROUP);

        try {
            client.groups().delete(groupId);
            fail("Should not be able to delete admin group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testAdminGroupCannotBePatched() {
        String groupId = getGroupId(ADMIN_GROUP);

        try {
            client.groups().patch(groupId, PatchRequest.create()
                    .replace("displayName", "patched-name")
                    .build());
            fail("Should not be able to patch admin group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testChildGroupUnderAdminParentReturnsMinimalRepresentation() {
        String childGroupId = getGroupId(ADMIN_CHILD_GROUP);
        Group result = client.groups().get(childGroupId);

        assertNotNull(result);
        assertEquals(ADMIN_CHILD_GROUP, result.getDisplayName());
        assertNull(result.getMeta().getCreated());
        assertNull(result.getMembers());
    }

    @Test
    public void testChildGroupUnderAdminParentCannotBeDeleted() {
        String childGroupId = getGroupId(ADMIN_CHILD_GROUP);

        try {
            client.groups().delete(childGroupId);
            fail("Should not be able to delete child group under admin parent");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testAdminParentGroupReturnsMinimalRepresentation() {
        String parentGroupId = getGroupId(ADMIN_PARENT_GROUP);
        Group result = client.groups().get(parentGroupId);

        assertNotNull(result);
        assertEquals(ADMIN_PARENT_GROUP, result.getDisplayName());
        assertNull(result.getMeta().getCreated());
        assertNull(result.getMembers());
    }

    @Test
    public void testAdminParentGroupCannotBeDeleted() {
        String parentGroupId = getGroupId(ADMIN_PARENT_GROUP);

        try {
            client.groups().delete(parentGroupId);
            fail("Should not be able to delete admin parent group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testAdminViaCompositeRoleReturnsMinimalRepresentation() {
        String groupId = getGroupId(ADMIN_VIA_COMPOSITE_GROUP);
        Group result = client.groups().get(groupId);

        assertNotNull(result);
        assertEquals(ADMIN_VIA_COMPOSITE_GROUP, result.getDisplayName());
        assertNull(result.getMeta().getCreated());
        assertNull(result.getMembers());
    }

    @Test
    public void testAdminViaCompositeRoleCannotBeDeleted() {
        String groupId = getGroupId(ADMIN_VIA_COMPOSITE_GROUP);

        try {
            client.groups().delete(groupId);
            fail("Should not be able to delete group with composite admin role");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testRegularGroupHasFullRepresentation() {
        String regularGroupId = getGroupId(REGULAR_GROUP);
        Group result = client.groups().get(regularGroupId);

        assertNotNull(result);
        assertEquals(REGULAR_GROUP, result.getDisplayName());
        assertNotNull(result.getMeta().getCreated());
    }

    @Test
    public void testCannotAddUserToAdminGroupViaUserPatch() {
        String userId = getUserId(REGULAR_USER);
        String adminGroupId = getGroupId(ADMIN_GROUP);

        try {
            client.users().patch(userId, PatchRequest.create()
                    .add("groups", adminGroupId)
                    .build());
            fail("Should not be able to add user to admin group via user PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCannotReplaceUserGroupsWithAdminGroup() {
        String userId = getUserId(REGULAR_USER);
        String adminGroupId = getGroupId(ADMIN_GROUP);
        String regularGroupId = getGroupId(REGULAR_GROUP);
        realm.admin().users().get(userId).joinGroup(regularGroupId);

        try {
            client.users().patch(userId, PatchRequest.create()
                    .replace("groups", "[{\"value\":\"" + adminGroupId + "\"}]")
                    .build());
            fail("Should not be able to replace user groups with an admin group via user PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
            List<String> groups = Optional.ofNullable(realm.admin().users().get(userId).groups()).orElse(List.of()).stream()
                    .map(GroupRepresentation::getId)
                    .toList();
            assertTrue(groups.contains(regularGroupId), "Regular group membership must stay when replace is denied");
            assertFalse(groups.contains(adminGroupId), "Admin group must not be joined when replace is denied");
        } finally {
            realm.admin().users().get(userId).leaveGroup(regularGroupId);
        }
    }

    @Test
    public void testCannotRemoveUserFromAdminGroupViaUserPatch() {
        String userId = getUserId(REGULAR_USER);
        String adminGroupId = getGroupId(ADMIN_GROUP);

        realm.admin().users().get(userId).joinGroup(adminGroupId);

        try {
            client.users().patch(userId, PatchRequest.create()
                    .remove("groups[value eq \"" + adminGroupId + "\"]")
                    .build());
            fail("Should not be able to remove user from admin group via user PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        } finally {
            realm.admin().users().get(userId).leaveGroup(adminGroupId);
        }
    }

    @Test
    public void testCannotAddMemberToAdminGroupViaGroupPatch() {
        String userId = getUserId(REGULAR_USER);
        String adminGroupId = getGroupId(ADMIN_GROUP);

        try {
            client.groups().patch(adminGroupId, PatchRequest.create()
                    .add("members", userId)
                    .build());
            fail("Should not be able to add member to admin group via group PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCannotReplaceMembersOnAdminGroup() {
        String userId = getUserId(REGULAR_USER);
        String adminGroupId = getGroupId(ADMIN_GROUP);

        try {
            client.groups().patch(adminGroupId, PatchRequest.create()
                    .replace("members", "[{\"value\":\"" + userId + "\"}]")
                    .build());
            fail("Should not be able to replace members on an admin group via group PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }

        List<String> groups = Optional.ofNullable(realm.admin().users().get(userId).groups()).orElse(List.of()).stream()
                .map(GroupRepresentation::getId)
                .toList();
        assertFalse(groups.contains(adminGroupId), "User must not become a member of the admin group");
    }

    @Test
    public void testCannotAddAdminUserToRegularGroupViaGroupPatch() {
        String adminUserId = getUserId(ADMIN_USER);
        String regularGroupId = getGroupId(REGULAR_GROUP);

        try {
            client.groups().patch(regularGroupId, PatchRequest.create()
                    .add("members", adminUserId)
                    .build());
            fail("Should not be able to add admin user to regular group via group PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCannotReplaceMembersKeepingAdminUser() {
        String adminUserId = getUserId(ADMIN_USER);
        String regularGroupId = getGroupId(REGULAR_GROUP);
        realm.admin().users().get(adminUserId).joinGroup(regularGroupId);

        try {
            client.groups().patch(regularGroupId, PatchRequest.create()
                    .replace("members", "[{\"value\":\"" + adminUserId + "\"}]")
                    .build());
            fail("A retained admin user in the replace payload should be rejected, as add is");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
            List<String> groups = Optional.ofNullable(realm.admin().users().get(adminUserId).groups()).orElse(List.of()).stream()
                    .map(GroupRepresentation::getId)
                    .toList();
            assertTrue(groups.contains(regularGroupId), "Admin user must stay in the group when replace is rejected");
        } finally {
            realm.admin().users().get(adminUserId).leaveGroup(regularGroupId);
        }
    }

    @Test
    public void testCannotRemoveAdminUserFromRegularGroupViaGroupPatch() {
        String adminUserId = getUserId(ADMIN_USER);
        String regularGroupId = getGroupId(REGULAR_GROUP);

        realm.admin().users().get(adminUserId).joinGroup(regularGroupId);

        try {
            client.groups().patch(regularGroupId, PatchRequest.create()
                    .remove("members[value eq \"" + adminUserId + "\"]")
                    .build());
            fail("Should not be able to remove admin user from regular group via group PATCH");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        } finally {
            realm.admin().users().get(adminUserId).leaveGroup(regularGroupId);
        }
    }

    @Test
    public void testDeletingRegularParentGroupIsRejectedWhenSubgroupIsAdminGroup() {
        // Create a regular parent group
        GroupRepresentation regularParent = new GroupRepresentation();
        regularParent.setName("regular-parent");
        try (Response response = realm.admin().groups().add(regularParent)) {
            regularParent.setId(ApiUtil.getCreatedId(response));
        }

        // Create a child group under the regular parent
        GroupRepresentation adminChild = new GroupRepresentation();
        adminChild.setName("admin-child");
        try (Response response = realm.admin().groups().group(regularParent.getId()).subGroup(adminChild)) {
            adminChild.setId(ApiUtil.getCreatedId(response));
        }

        // Assign an admin role to the child group, making it an admin-protected group
        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation manageUsersRole = realm.admin().clients().get(realmMgmt.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
        realm.admin().groups().group(adminChild.getId()).roles().clientLevel(realmMgmt.getId()).add(List.of(manageUsersRole));

        // Deleting the regular parent group via SCIM must be rejected because it would cascade
        // and delete the admin-protected child group, bypassing admin-resource protection
        try {
            client.groups().delete(regularParent.getId());
            fail("Should not be able to delete regular parent group when a subgroup is an admin group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        } finally {
            realm.admin().groups().group(regularParent.getId()).remove();
        }
    }

    @Test
    public void testDeletingRegularParentGroupIsRejectedWhenDeepDescendantIsAdminGroup() {
        GroupRepresentation regularParent = new GroupRepresentation();
        regularParent.setName("regular-parent-deep");
        try (Response response = realm.admin().groups().add(regularParent)) {
            regularParent.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation regularMiddle = new GroupRepresentation();
        regularMiddle.setName("regular-middle");
        try (Response response = realm.admin().groups().group(regularParent.getId()).subGroup(regularMiddle)) {
            regularMiddle.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation adminLeaf = new GroupRepresentation();
        adminLeaf.setName("admin-leaf");
        try (Response response = realm.admin().groups().group(regularMiddle.getId()).subGroup(adminLeaf)) {
            adminLeaf.setId(ApiUtil.getCreatedId(response));
        }

        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation manageUsersRole = realm.admin().clients().get(realmMgmt.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
        realm.admin().groups().group(adminLeaf.getId()).roles().clientLevel(realmMgmt.getId()).add(List.of(manageUsersRole));

        try {
            client.groups().delete(regularParent.getId());
            fail("Should not be able to delete regular parent when a deep descendant is an admin group");
        } catch (ScimClientException sce) {
            assertEquals(403, sce.getError().getStatusInt());
        } finally {
            realm.admin().groups().group(regularParent.getId()).remove();
        }
    }

    @Test
    public void testServiceAccountNotExposedInGroupMembers() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        String regularGroupId = getGroupId(REGULAR_GROUP);
        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
        realm.admin().users().get(serviceAccountUserId).joinGroup(regularGroupId);

        Group group = client.groups().get(regularGroupId, List.of("members"));
        List<org.keycloak.scim.resource.group.Member> members = group.getMembers();
        if (members != null) {
            boolean exposed = members.stream().anyMatch(m -> serviceAccountUserId.equals(m.getValue()));
            assertFalse(exposed, "Service account must not appear in SCIM group members");
        }
    }

    @Test
    public void testCannotAddServiceAccountToGroupViaGroupPatch() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-patch-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        String regularGroupId = getGroupId(REGULAR_GROUP);
        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();

        try {
            client.groups().patch(regularGroupId, PatchRequest.create()
                    .add("members", serviceAccountUserId)
                    .build());
            fail("Should not be able to add a service account to a group via SCIM PATCH");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCannotRemoveServiceAccountFromGroupViaGroupPatch() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-remove-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        String regularGroupId = getGroupId(REGULAR_GROUP);
        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();

        // Add service account to group via Admin API (bypassing SCIM protection)
        realm.admin().users().get(serviceAccountUserId).joinGroup(regularGroupId);

        try {
            client.groups().patch(regularGroupId, PatchRequest.create()
                    .remove("members[value eq \"" + serviceAccountUserId + "\"]")
                    .build());
            fail("Should not be able to remove a service account from a group via SCIM PATCH");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        // Verify service account is still in the group (operation was rejected)
        UserResource userResource = realm.admin().users().get(serviceAccountUserId);
        List<String> groups = Optional.ofNullable(userResource.groups()).orElse(List.of()).stream().map(GroupRepresentation::getId).toList();
        assertTrue(groups.contains(regularGroupId), "Service account should still be in group after failed PATCH");
    }

    @Test
    public void testRemoveMemberByValueKeepsServiceAccount() {
        String serviceAccountUserId = createServiceAccountUser("sa-remove-by-value-client");
        String regularUserId = getUserId(REGULAR_USER);
        String groupId = createScimGroup();
        realm.admin().users().get(serviceAccountUserId).joinGroup(groupId);
        realm.admin().users().get(regularUserId).joinGroup(groupId);

        client.groups().patch(groupId, PatchRequest.create()
                .remove("members", "[{\"value\":\"" + regularUserId + "\"}]")
                .build());

        assertEquals(List.of(serviceAccountUserId), getAllMemberIds(groupId));
    }

    @Test
    public void testCannotRemoveServiceAccountByValue() {
        String serviceAccountUserId = createServiceAccountUser("sa-remove-sa-by-value-client");
        String groupId = createScimGroup();
        realm.admin().users().get(serviceAccountUserId).joinGroup(groupId);

        try {
            client.groups().patch(groupId, PatchRequest.create()
                    .remove("members", "[{\"value\":\"" + serviceAccountUserId + "\"}]")
                    .build());
            fail("Should not be able to remove a service account from a group via SCIM PATCH");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        assertEquals(List.of(serviceAccountUserId), getAllMemberIds(groupId));
    }

    @Test
    public void testServiceAccountNotDiscoverableViaGroupMembersFilter() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-filter-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        // Use a dedicated group so the presence (pr) and negation (ne) assertions are not affected by
        // members other tests may have left on the shared regular group.
        Group group = new Group();
        group.setDisplayName("sa-filter-group-" + KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        realm.cleanup().add(r -> r.groups().group(groupId).remove());

        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
        // Add only the service account to the group via Admin API (bypassing SCIM protection)
        realm.admin().users().get(serviceAccountUserId).joinGroup(groupId);

        // A service account must not be discoverable by its id (eq)
        assertGroupNotMatched(groupId, ResourceFilter.filter().eq("members.value", serviceAccountUserId).build(),
                "Service account must not be discoverable via members.value eq");
        // A group whose only member is a service account must appear empty (pr)
        assertGroupNotMatched(groupId, ResourceFilter.filter().pr("members").build(),
                "Group with only a service account member must not be matched by members pr");
        // Excluded service account rows must not satisfy an existential ne filter either
        assertGroupNotMatched(groupId, ResourceFilter.filter().ne("members.value", "non-existent-id").build(),
                "Group with only a service account member must not be matched by members.value ne");

        // Control: once a regular member is added, the group is discoverable again
        String regularUserId = getUserId(REGULAR_USER);
        realm.admin().users().get(regularUserId).joinGroup(groupId);
        assertGroupMatched(groupId, ResourceFilter.filter().eq("members.value", regularUserId).build(),
                "Regular user must be discoverable via members.value eq");
        assertGroupMatched(groupId, ResourceFilter.filter().pr("members").build(),
                "Group with a regular member must be matched by members pr");
    }

    private void assertGroupNotMatched(String groupId, String filter, String message) {
        ListResponse<Group> response = client.groups().getAll(filter);
        assertTrue(response.getResources().stream().noneMatch(g -> groupId.equals(g.getId())), message);
    }

    private void assertGroupMatched(String groupId, String filter, String message) {
        ListResponse<Group> response = client.groups().getAll(filter);
        assertTrue(response.getResources().stream().anyMatch(g -> groupId.equals(g.getId())), message);
    }

    /**
     * Creates a confidential client with a service account, removed after the test, and returns the service
     * account's user id.
     */
    private String createServiceAccountUser(String clientId) {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());
        return realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
    }

    /**
     * Creates an empty group through SCIM, removed after the test, and returns its id.
     */
    private String createScimGroup() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        String groupId = client.groups().create(group).getId();
        realm.cleanup().add(r -> r.groups().group(groupId).remove());
        return groupId;
    }

    /**
     * The ids of every direct member of the group, service accounts included, read through the admin API, sorted.
     */
    private List<String> getAllMemberIds(String groupId) {
        return realm.admin().groups().group(groupId).members(0, Integer.MAX_VALUE).stream()
                .map(UserRepresentation::getId)
                .sorted()
                .toList();
    }

    private String getUserId(String username) {
        List<UserRepresentation> users = realm.admin().users().searchByUsername(username, true);
        assertEquals(1, users.size());
        return users.get(0).getId();
    }

    private String getGroupId(String name) {
        List<GroupRepresentation> groups = realm.admin().groups().groups(name, true, -1, -1, true);
        assertEquals(1, groups.size(), "Expected exactly one group with name: " + name);
        GroupRepresentation group = groups.get(0);
        if (group.getName().equals(name)) {
            return group.getId();
        }
        // search returns parent when matching a child — look through subgroups
        return group.getSubGroups().stream()
                .filter(sub -> name.equals(sub.getName()))
                .findFirst()
                .map(GroupRepresentation::getId)
                .orElseThrow(() -> new AssertionError("Group not found: " + name));
    }
}
