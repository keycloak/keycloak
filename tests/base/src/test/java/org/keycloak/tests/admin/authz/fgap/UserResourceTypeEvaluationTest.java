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
import java.util.Set;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.TokenVerifier;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.common.VerificationException;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.mappers.GroupMembershipMapper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.GroupPolicyRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.IMPERSONATE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERS;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERSHIP;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERSHIP_OF_MEMBERS;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLES;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.RESET_PASSWORD;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class UserResourceTypeEvaluationTest extends AbstractPermissionTest {

    @InjectUser(ref = "alice")
    ManagedUser userAlice;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak realmAdminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    private final String usersType = AdminPermissionsSchema.USERS.getType();

    private final String newUserUsername = "new_user";

    @Test
    public void testSingleUserPermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        // allow my admin to see alice only
        createPermission(adminPermissionsClient, userAlice.admin().toRepresentation().getId(), usersType, Set.of(VIEW), allowMyAdminPermission);
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());
    }

    @Test
    public void testImpersonatePermission() {
        // myadmin shouldn't be able to impersonate user just yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        //create all-users permission for "myadmin" (so that myadmin can impersonate all users in the realm)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createAllPermission(adminPermissionsClient, usersType, policy, Set.of(IMPERSONATE));

        // create user permission forbidding the impersonation for userAlice
        UserPolicyRepresentation negativePolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient,"Not My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        String cannotImpersonateAlice = createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(IMPERSONATE), negativePolicy).getName();

        // even though "myadmin" has permission to impersonate all users in realm it should be denied to impersonate userAlice
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // remove the negative permission
        String cannotImpersonateAliceId = getScopePermissionsResource(adminPermissionsClient).findByName(cannotImpersonateAlice).getId();
        getScopePermissionsResource(adminPermissionsClient).findById(cannotImpersonateAliceId).remove();

        // need to create a separate client for the impersonation call, otherwise next usage of the 'realmAdminClient' would throw 401
        try (Keycloak adminClient = KeycloakBuilder.builder()
                .serverUrl("http://localhost:8080")
                .realm(realm.getName())
                .clientId("myclient")
                .clientSecret("mysecret")
                .username("myadmin")
                .password("password")
                .build()) {
            // now it should be possible to impersonate the user due to fallback to all-users permission
            adminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
        }
    }

    @Test
    public void testManageAllPermission() {
        // myadmin shouldn't be able to create user just yet
        try (Response response = realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username(newUserUsername).build())) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        //create all-users permission for "myadmin" (so that myadmin can manage all users in the realm)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createAllPermission(adminPermissionsClient, usersType, policy, Set.of(VIEW, MANAGE));

        // creating user requires manage scope
        String newUserId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username(newUserUsername).build()));

        // it should be possible to update the user due to fallback to all-users permission
        realmAdminClient.realm(realm.getName()).users().get(newUserId).update(UserBuilder.create().email("new@test.com").build());
        assertEquals("new@test.com", realmAdminClient.realm(realm.getName()).users().get(newUserId).toRepresentation().getEmail());
    }

    @Test
    public void testManageUserPermission() {
        String myadminId = realm.admin().users().search("myadmin").get(0).getId();
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", myadminId);
        ScopePermissionRepresentation allUsersPermission = createAllPermission(adminPermissionsClient, usersType, policy, Set.of(VIEW, MANAGE));

        // creating user requires manage scope
        String newUserId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).users().create(UserBuilder.create().username(newUserUsername).build()));

        // remove all-users permissions to test user-permission
        allUsersPermission = getScopePermissionsResource(adminPermissionsClient).findByName(allUsersPermission.getName());
        getScopePermissionsResource(adminPermissionsClient).findById(allUsersPermission.getId()).remove();

        // create user-permissions
        createPermission(adminPermissionsClient, UserBuilder.create().id(newUserId).build().getId(), usersType, Set.of(VIEW, MANAGE), policy);

        // it should be possible to update the user due to single user-permission
        realmAdminClient.realm(realm.getName()).users().get(newUserId).update(UserBuilder.create().email("email@test.com").build());
        assertEquals("email@test.com", realmAdminClient.realm(realm.getName()).users().get(newUserId).toRepresentation().getEmail());

        // remove the user permission
        getScopePermissionsResource(adminPermissionsClient).findAll(null, null, null, null, null).forEach(permission ->
            getScopePermissionsResource(adminPermissionsClient).findById(permission.getId()).remove()
        );

        // updating the user should be denied
        try {
            realmAdminClient.realm(realm.getName()).users().get(newUserId).update(UserBuilder.create().email("email@test.com").build());
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
    }

    @Test
    public void testViewAllPermission() {
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        ScopePermissionRepresentation permission = createAllPermission(adminPermissionsClient, usersType, policy, Set.of(VIEW));
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertFalse(search.isEmpty());

        permission = adminPermissionsClient.authorization().permissions().scope().findByName(permission.getName(), "*");
        permission.setPolicies(Set.of());
        adminPermissionsClient.authorization().permissions().scope().findById(permission.getId()).update(permission);
        search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertTrue(search.isEmpty());
    }

    @Test
    public void testViewUserPermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, usersType, allowMyAdminPermission, Set.of(VIEW));

        UserPolicyRepresentation denyMyAdminAccessingHisAccountPermission = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient,"Not My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, myadmin.getId(), usersType, Set.of(VIEW), denyMyAdminAccessingHisAccountPermission);
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());
    }

    @Test
    public void testViewUserPermissionUserMemberOfGroup() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW), allowMyAdminPermission);

        GroupRepresentation group = new GroupRepresentation();
        group.setName("foo");
        try (Response response = realm.admin().groups().add(group)) {
            group.setId(ApiUtil.getCreatedId(response));
            // See org.keycloak.services.resources.admin.permissions.UserPermissionsV2.canView()
            realm.admin().users().get(myadmin.getId()).joinGroup(group.getId());
            List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
            assertEquals(1, search.size());
            assertEquals(userAlice.getUsername(), search.get(0).getUsername());
        } finally {
            realm.admin().users().get(myadmin.getId()).leaveGroup(group.getId());
        }
    }

    @Test
    public void testViewUserPermissionDenyByDefault() {
        String myadminId = realm.admin().users().search("myadmin").get(0).getId();
        UserPolicyRepresentation disallowMyAdmin = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient,"Not My Admin User Policy", myadminId);
        createAllPermission(adminPermissionsClient, usersType, disallowMyAdmin, Set.of(VIEW));

        UserPolicyRepresentation allowAliceOnlyForMyAdmin = createUserPolicy(realm, adminPermissionsClient,"My Admin User Policy", myadminId);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW), allowAliceOnlyForMyAdmin);

        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());
    }

    @Test
    public void testMapRoles() {
        RoleRepresentation testRole = new RoleRepresentation();
        testRole.setName("testRole");
        realm.admin().roles().create(testRole);
        realm.cleanup().add(r -> r.roles().get("testRole").remove());

        // myadmin shouldn't be able to map roles to the user just yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(testRole));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        //create all-users permission for "myadmin" (so that myadmin can map roles to users in the realm)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        ScopePermissionRepresentation allUsersPermission = createAllPermission(adminPermissionsClient, usersType, policy, Set.of(MAP_ROLES));

        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(testRole));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            // succsessfully checked the requireMapRoles https://github.com/keycloak/keycloak/blob/792b673f49d5faeed8b3bb2c61fb4a3b404df695/services/src/main/java/org/keycloak/services/resources/admin/RoleMapperResource.java#L235
            // expecting here NotFoundException: https://github.com/keycloak/keycloak/blob/792b673f49d5faeed8b3bb2c61fb4a3b404df695/services/src/main/java/org/keycloak/services/resources/admin/RoleMapperResource.java#L243
            assertThat(ex, instanceOf(NotFoundException.class));
            // successful role mapping would require permission to map individual role https://github.com/keycloak/keycloak/blob/792b673f49d5faeed8b3bb2c61fb4a3b404df695/services/src/main/java/org/keycloak/services/resources/admin/RoleMapperResource.java#L245
            // and it's not implemented yet for V2
        }

        // remove all-users permissions to test user-permission
        allUsersPermission = getScopePermissionsResource(adminPermissionsClient).findByName(allUsersPermission.getName());
        getScopePermissionsResource(adminPermissionsClient).findById(allUsersPermission.getId()).remove();

        // now myadmin cannot map roles
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(testRole));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // create userPermission
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(MAP_ROLES), policy);

        //check myadmin can map roles
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(testRole));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            // expecting here NotFoundException: https://github.com/keycloak/keycloak/blob/792b673f49d5faeed8b3bb2c61fb4a3b404df695/services/src/main/java/org/keycloak/services/resources/admin/RoleMapperResource.java#L243
            assertThat(ex, instanceOf(NotFoundException.class));
        }
    }

    @Test
    public void testMapRolesNotDeniedByPermissionForAnotherScope() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserRepresentation userBob = createUser("bob");
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation allowBob = createUserPolicy(realm, adminPermissionsClient, "Only Bob User Policy", userBob.getId());

        RoleRepresentation testRole = new RoleRepresentation();
        testRole.setName("testRole");
        realm.admin().roles().create(testRole);
        realm.cleanup().add(r -> r.roles().get("testRole").remove());
        RoleRepresentation role = realm.admin().roles().get("testRole").toRepresentation();

        // myadmin can map any role, to any user
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.ROLES_RESOURCE_TYPE, allowMyAdmin, Set.of(MAP_ROLE));
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(MAP_ROLES));

        // an all-users permission for a different scope, whose policy does not match myadmin
        createAllPermission(adminPermissionsClient, usersType, allowBob, Set.of(MANAGE_GROUP_MEMBERSHIP));

        // must not affect map-roles
        realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(role));
        assertTrue(realm.admin().users().get(userAlice.getId()).roles().realmLevel().listAll().stream()
                .anyMatch(r -> "testRole".equals(r.getName())));
    }

    @Test
    public void testManageGroupMembership() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        GroupRepresentation target = createGroup("target");
        UserRepresentation userBob = createUser("bob");

        // myadmin shouldn't be able to manage group membership of the user just yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(userBob.getId()).joinGroup(target.getId());
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // only the user-side permission is not enough
        createAllPermission(adminPermissionsClient, usersType, allowMyAdminPermission, Set.of(MANAGE_GROUP_MEMBERSHIP));
        try {
            realmAdminClient.realm(realm.getName()).users().get(userBob.getId()).joinGroup(target.getId());
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // target group must allow membership changes
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, allowMyAdminPermission, Set.of(MANAGE_MEMBERSHIP));
        realmAdminClient.realm(realm.getName()).users().get(userBob.getId()).joinGroup(target.getId());
        assertTrue(realm.admin().users().get(userBob.getId()).groups().stream().anyMatch(group -> target.getId().equals(group.getId())));
    }

    @Test
    public void testManageGroupMembershipDeniedForProtectedGroupMembers() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation denyMyAdminPermission = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin User Policy", myadmin.getId());
        GroupRepresentation vault = createGroup("vault");
        GroupRepresentation target = createGroup("target");
        UserRepresentation userBob = createUser("bob");

        realm.admin().users().get(userAlice.getId()).joinGroup(vault.getId());

        createAllPermission(adminPermissionsClient, usersType, allowMyAdminPermission, Set.of(MANAGE_GROUP_MEMBERSHIP));
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, allowMyAdminPermission, Set.of(MANAGE_MEMBERSHIP));
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, allowMyAdminPermission, Set.of(MANAGE_MEMBERSHIP_OF_MEMBERS));
        createPermission(adminPermissionsClient, vault.getId(), AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(MANAGE_MEMBERSHIP_OF_MEMBERS), denyMyAdminPermission);

        realmAdminClient.realm(realm.getName()).users().get(userBob.getId()).joinGroup(target.getId());
        assertTrue(realm.admin().users().get(userBob.getId()).groups().stream().anyMatch(group -> target.getId().equals(group.getId())));

        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).joinGroup(target.getId());
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {
        }

        assertFalse(realm.admin().users().get(userAlice.getId()).groups().stream().anyMatch(group -> target.getId().equals(group.getId())));
    }

    @Test
    public void testNoTransitiveUserPermissions() {
        //create all-users manage permission for "myadmin"
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,"Only My Admin User Policy", realm.admin().users().search("myadmin").get(0).getId());
        createAllPermission(adminPermissionsClient, usersType, policy, Set.of(MANAGE));

        // with manage permission it is NOT possible to view
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertTrue(search.isEmpty());

        // with manage permission it is NOT possible to map roles
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).roles().realmLevel().add(List.of(new RoleRepresentation()));
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // with manage permission it is NOT possible to manage group membership
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).joinGroup("no-such");
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // with manage permission it is NOT possible to impersonate
        try {
            realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).impersonate();
            fail("Expected Exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
    }

    @Test
    public void testEvaluateAllResourcePermissionsForSpecificResourcePermission() {
        UserRepresentation adminUser = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin", adminUser.getId());
        ScopePermissionRepresentation allResourcesPermission = createAllPermission(adminPermissionsClient, usersType, allowPolicy, Set.of(MANAGE, IMPERSONATE));
        // all resource permissions grants manage scope
        UsersResource users = realmAdminClient.realm(realm.getName()).users();
        users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());

        ScopePermissionRepresentation resourcePermission = createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(MANAGE), allowPolicy);
        // both all and specific resource permission grants manage scope
        users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());

        allResourcesPermission = getScopePermissionsResource(adminPermissionsClient).findByName(allResourcesPermission.getName());
        allResourcesPermission.setScopes(Set.of(IMPERSONATE));
        getScopePermissionsResource(adminPermissionsClient).findById(allResourcesPermission.getId()).update(allResourcesPermission);
        // all resource permission does not have the manage scope but the scope is granted by the resource permission
        users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());

        resourcePermission = getScopePermissionsResource(adminPermissionsClient).findByName(resourcePermission.getName());
        resourcePermission.setScopes(Set.of(IMPERSONATE));
        getScopePermissionsResource(adminPermissionsClient).findById(resourcePermission.getId()).update(resourcePermission);
        try {
            // neither the all and specific resource permission grants access to the manage scope
            users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}

        allResourcesPermission.setScopes(Set.of(MANAGE));
        getScopePermissionsResource(adminPermissionsClient).findById(allResourcesPermission.getId()).update(allResourcesPermission);
        // all resource permission grants access again to manage
        users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());

        UserPolicyRepresentation notAllowPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin", adminUser.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(MANAGE), notAllowPolicy);
        try {
            // a specific resource permission that explicitly negates access to the manage scope denies access to the scope
            users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}

        resourcePermission = getScopePermissionsResource(adminPermissionsClient).findByName(resourcePermission.getName());
        resourcePermission.setScopes(Set.of(IMPERSONATE, MANAGE));
        getScopePermissionsResource(adminPermissionsClient).findById(resourcePermission.getId()).update(resourcePermission);
        try {
            // the specific resource permission that explicitly negates access to the manage scope denies access to the scope
            // even though there is another resource permission that grants access to the scope - conflict resolution denies by default
            users.get(userAlice.getId()).update(userAlice.admin().toRepresentation());
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {}
    }

    @Test
    public void testResetPassword() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation notAllowMyAdminPermission = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not Allow My Admin User Policy", myadmin.getId());

        // allow my admin to see alice only
        ScopePermissionRepresentation managePermission = createPermission(adminPermissionsClient, userAlice.admin().toRepresentation().getId(), usersType, Set.of(VIEW, MANAGE), allowMyAdminPermission);
        ScopePermissionRepresentation resetPasswordPermission = createPermission(adminPermissionsClient, userAlice.admin().toRepresentation().getId(), usersType, Set.of(RESET_PASSWORD), notAllowMyAdminPermission);
        List<UserRepresentation> search = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1);
        assertEquals(1, search.size());
        assertEquals(userAlice.getUsername(), search.get(0).getUsername());

        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue("password");

        try {
            UsersResource users = realmAdminClient.realm(realm.getName()).users();
            users.get(search.get(0).getId()).resetPassword(credential);
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {
        }

        String permissionId = getScopePermissionsResource(adminPermissionsClient).findByName(resetPasswordPermission.getName()).getId();
        getScopePermissionsResource(adminPermissionsClient).findById(permissionId).remove();
        createPermission(adminPermissionsClient, userAlice.admin().toRepresentation().getId(), usersType, Set.of(RESET_PASSWORD), allowMyAdminPermission);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();
        users.get(search.get(0).getId()).resetPassword(credential);

        permissionId = getScopePermissionsResource(adminPermissionsClient).findByName(managePermission.getName()).getId();
        getScopePermissionsResource(adminPermissionsClient).findById(permissionId).remove();
        createPermission(adminPermissionsClient, userAlice.admin().toRepresentation().getId(), usersType, Set.of(VIEW), allowMyAdminPermission);

        users.get(search.get(0).getId()).resetPassword(credential);

        // set credential label - admin UI sets the label upon resetting the password
        List<CredentialRepresentation> credentials = users.get(search.get(0).getId()).credentials();
        assertThat(credentials, hasSize(1));
        users.get(search.get(0).getId()).setCredentialUserLabel(credentials.get(0).getId(), "User Label");
    }

    @Test
    public void testGenericUserUpdateRejectsCredentialsWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyReset);

        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue("attacker-selected-password");
        credential.setTemporary(false);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        // dedicated resetPassword is correctly denied
        try {
            users.get(userAlice.getId()).resetPassword(credential);
            fail("Expected ForbiddenException for resetPassword");
        } catch (ForbiddenException expected) {
        }

        // generic update with embedded credentials must also be denied
        UserRepresentation alice = users.get(userAlice.getId()).toRepresentation();
        alice.setCredentials(List.of(credential));
        try {
            users.get(userAlice.getId()).update(alice);
            fail("Expected ForbiddenException for update with credentials");
        } catch (ForbiddenException expected) {
        }

        // verify no credentials were created
        assertThat(users.get(userAlice.getId()).credentials(), hasSize(0));
    }

    @Test
    public void testGenericUserUpdateAllowsCredentialsWhenResetPasswordGranted() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowAll = createUserPolicy(realm, adminPermissionsClient, "Allow All Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE, RESET_PASSWORD), allowAll);

        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue("new-password");
        credential.setTemporary(false);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();
        UserRepresentation alice = users.get(userAlice.getId()).toRepresentation();
        alice.setCredentials(List.of(credential));
        users.get(userAlice.getId()).update(alice);

        assertThat(users.get(userAlice.getId()).credentials(), hasSize(1));
    }

    @Test
    public void testRemoveCredentialRejectsWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyResetPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE, RESET_PASSWORD), allowPolicy);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue("password");
        users.get(userAlice.getId()).resetPassword(credential);

        List<CredentialRepresentation> credentials = users.get(userAlice.getId()).credentials();
        assertThat(credentials, hasSize(1));
        String credentialId = credentials.get(0).getId();

        // deny RESET_PASSWORD
        getScopePermissionsResource(adminPermissionsClient).findAll(null, null, null, null, null).forEach(p ->
                getScopePermissionsResource(adminPermissionsClient).findById(p.getId()).remove());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowPolicy);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyResetPolicy);

        try {
            users.get(userAlice.getId()).removeCredential(credentialId);
            fail("Expected ForbiddenException for removeCredential");
        } catch (ForbiddenException expected) {
        }

        assertThat(users.get(userAlice.getId()).credentials(), hasSize(1));
    }

    @Test
    public void testGenericUserUpdateRejectsNonPasswordTypeWithValue() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowAll = createUserPolicy(realm, adminPermissionsClient, "Allow All Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE, RESET_PASSWORD), allowAll);

        // credential with non-password type but a value — rejected by createCredentials
        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType("otp");
        credential.setValue("attacker-selected-password");

        UsersResource users = realmAdminClient.realm(realm.getName()).users();
        UserRepresentation alice = users.get(userAlice.getId()).toRepresentation();
        alice.setCredentials(List.of(credential));
        try {
            users.get(userAlice.getId()).update(alice);
            fail("Expected BadRequestException for non-password type with value");
        } catch (BadRequestException expected) {
        }

        assertThat(users.get(userAlice.getId()).credentials(), hasSize(0));
    }

    @Test
    public void testDisableCredentialTypeRejectsWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyResetPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowPolicy);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyResetPolicy);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        try {
            users.get(userAlice.getId()).disableCredentialType(List.of(CredentialRepresentation.PASSWORD));
            fail("Expected ForbiddenException for disableCredentialType");
        } catch (ForbiddenException expected) {
        }
    }

    @Test
    public void testMoveCredentialRejectsWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE, RESET_PASSWORD), allowPolicy);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        CredentialRepresentation password = new CredentialRepresentation();
        password.setType(CredentialRepresentation.PASSWORD);
        password.setValue("password");
        users.get(userAlice.getId()).resetPassword(password);

        List<CredentialRepresentation> credentials = users.get(userAlice.getId()).credentials();
        assertThat(credentials, hasSize(1));
        String credentialId = credentials.get(0).getId();

        // deny RESET_PASSWORD
        UserPolicyRepresentation denyResetPolicy = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        getScopePermissionsResource(adminPermissionsClient).findAll(null, null, null, null, null).forEach(p ->
                getScopePermissionsResource(adminPermissionsClient).findById(p.getId()).remove());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowPolicy);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyResetPolicy);

        try {
            users.get(userAlice.getId()).moveCredentialToFirst(credentialId);
            fail("Expected ForbiddenException for moveCredentialToFirst");
        } catch (ForbiddenException expected) {
        }
    }

    @Test
    public void testCredentialOperationsSucceedWithResetPasswordGranted() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowPolicy = createUserPolicy(realm, adminPermissionsClient, "Allow All Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE, RESET_PASSWORD), allowPolicy);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        CredentialRepresentation password = new CredentialRepresentation();
        password.setType(CredentialRepresentation.PASSWORD);
        password.setValue("password");
        users.get(userAlice.getId()).resetPassword(password);

        List<CredentialRepresentation> credentials = users.get(userAlice.getId()).credentials();
        assertThat(credentials, hasSize(1));
        String credentialId = credentials.get(0).getId();

        // moveCredentialToFirst should succeed
        users.get(userAlice.getId()).moveCredentialToFirst(credentialId);

        // disableCredentialType should succeed
        users.get(userAlice.getId()).disableCredentialType(List.of(CredentialRepresentation.PASSWORD));

        // removeCredential should succeed — re-create credential first
        users.get(userAlice.getId()).resetPassword(password);
        credentials = users.get(userAlice.getId()).credentials();
        assertThat(credentials, hasSize(1));
        users.get(userAlice.getId()).removeCredential(credentials.get(0).getId());
        assertThat(users.get(userAlice.getId()).credentials(), hasSize(0));
    }

    @Test
    public void testGenericUserUpdateWithoutCredentialsStillWorksWithManageOnly() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();
        UserRepresentation alice = users.get(userAlice.getId()).toRepresentation();
        alice.setEmail("updated-email@test.com");
        users.get(userAlice.getId()).update(alice);

        assertEquals("updated-email@test.com", users.get(userAlice.getId()).toRepresentation().getEmail());
    }

    @Test
    public void testCreateUserRejectsCredentialsWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, usersType, allowManage, Set.of(VIEW, MANAGE));
        createAllPermission(adminPermissionsClient, usersType, denyReset, Set.of(RESET_PASSWORD));

        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue("initial-password");

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        // create user with credentials should be rejected
        UserRepresentation newUser = UserBuilder.create().username("user-with-creds").build();
        newUser.setCredentials(List.of(credential));
        try (Response response = users.create(newUser)) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        // create user without credentials should succeed
        UserRepresentation newUserNoCreds = UserBuilder.create().username("user-no-creds").build();
        String userId = ApiUtil.getCreatedId(users.create(newUserNoCreds));
        assertThat(userId, notNullValue());
    }

    @Test
    public void testRemoveNonPasswordCredentialSucceedsWithManageOnly() {
        UserRepresentation userWithOtp = UserBuilder.create()
                .username("otp-remove-manage-only")
                .password("password")
                .totpSecret("DJmQfC73VGFhw7D4QJ8A")
                .build();
        try (Response response = realm.admin().users().create(userWithOtp)) {
            userWithOtp.setId(ApiUtil.getCreatedId(response));
        }

        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userWithOtp.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);
        createPermission(adminPermissionsClient, userWithOtp.getId(), usersType, Set.of(RESET_PASSWORD), denyReset);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        List<CredentialRepresentation> credentials = users.get(userWithOtp.getId()).credentials();
        String otpCredentialId = credentials.stream()
                .filter(c -> OTPCredentialModel.TYPE.equals(c.getType()))
                .findFirst().orElseThrow().getId();

        users.get(userWithOtp.getId()).removeCredential(otpCredentialId);

        assertThat(users.get(userWithOtp.getId()).credentials().stream()
                .filter(c -> OTPCredentialModel.TYPE.equals(c.getType()))
                .toList(), hasSize(0));
    }

    @Test
    public void testDisableNonPasswordCredentialTypeSucceedsWithManageOnly() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyReset);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        users.get(userAlice.getId()).disableCredentialType(List.of(OTPCredentialModel.TYPE));
    }

    @Test
    public void testDisableMixedCredentialTypesRejectsOnlyPasswordWhenResetPasswordDenied() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);
        createPermission(adminPermissionsClient, userAlice.getId(), usersType, Set.of(RESET_PASSWORD), denyReset);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        try {
            users.get(userAlice.getId()).disableCredentialType(List.of(OTPCredentialModel.TYPE, CredentialRepresentation.PASSWORD));
            fail("Expected ForbiddenException for mixed list containing PASSWORD");
        } catch (ForbiddenException expected) {
        }

        users.get(userAlice.getId()).disableCredentialType(List.of(OTPCredentialModel.TYPE));
    }

    @Test
    public void testMoveNonPasswordCredentialSucceedsWithManageOnly() {
        UserRepresentation userWithOtp = UserBuilder.create()
                .username("otp-move-manage-only")
                .password("password")
                .totpSecret("DJmQfC73VGFhw7D4QJ8A")
                .build();
        try (Response response = realm.admin().users().create(userWithOtp)) {
            userWithOtp.setId(ApiUtil.getCreatedId(response));
        }

        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowManage = createUserPolicy(realm, adminPermissionsClient, "Allow Manage Policy", myadmin.getId());
        UserPolicyRepresentation denyReset = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny Reset Policy", myadmin.getId());
        createPermission(adminPermissionsClient, userWithOtp.getId(), usersType, Set.of(VIEW, MANAGE), allowManage);
        createPermission(adminPermissionsClient, userWithOtp.getId(), usersType, Set.of(RESET_PASSWORD), denyReset);

        UsersResource users = realmAdminClient.realm(realm.getName()).users();

        List<CredentialRepresentation> credentials = users.get(userWithOtp.getId()).credentials();
        String otpCredentialId = credentials.stream()
                .filter(c -> OTPCredentialModel.TYPE.equals(c.getType()))
                .findFirst().orElseThrow().getId();

        users.get(userWithOtp.getId()).moveCredentialToFirst(otpCredentialId);
    }

    @Test
    public void testAdminGroupViewPermission() {
        // Create group 'test_admins'
        GroupRepresentation testAdminsGroup = new GroupRepresentation();
        testAdminsGroup.setName("test_admins");
        testAdminsGroup.setId(ApiUtil.getCreatedId(realm.admin().groups().add(testAdminsGroup)));

        // Add user 'myadmin' as a member of 'test_admins'
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        realm.admin().users().get(myadmin.getId()).joinGroup(testAdminsGroup.getId());

        // Create user permission allowing to 'view' all users by members of 'test_admins' group
        GroupPolicyRepresentation allowAdmins = createGroupPolicy(realm, adminPermissionsClient, "Allow 'test_admins'", Logic.POSITIVE, testAdminsGroup.getId());
        createAllPermission(adminPermissionsClient, usersType, allowAdmins, Set.of(VIEW));

        // Create group permission denying to 'manage' specific group: 'test_admins' by members of 'test_admins'
        GroupPolicyRepresentation denyAdmins = createGroupPolicy(realm, adminPermissionsClient, "Deny Policy", Logic.NEGATIVE, testAdminsGroup.getId());
        createGroupPermission(testAdminsGroup, Set.of(MANAGE), denyAdmins);

        UserRepresentation representation = realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).toRepresentation();
        assertThat(representation, notNullValue());
    }

    @Test
    public void testCreateUserWithUnpermittedGroupAssignment() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // grant myadmin Users manage scope — allows creating users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdminPermission, Set.of(MANAGE));
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.GROUPS.getType(), allowMyAdminPermission, Set.of(VIEW));

        // create two groups: one permitted, one not
        GroupRepresentation permittedGroup = createGroup("permitted-group");
        GroupRepresentation unpermittedGroup = createGroup("unpermitted-group");

        // grant manage-membership only on the permitted group
        createGroupPermission(permittedGroup, Set.of(MANAGE_MEMBERSHIP), allowMyAdminPermission);

        // creating a user without groups should succeed (admin has Users manage)
        String noGroupUserId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).users()
                .create(UserBuilder.create().username("user-no-groups").build()));
        realm.cleanup().add(r -> r.users().delete(noGroupUserId));

        // creating a user assigned to the permitted group should succeed
        String permittedUserId = ApiUtil.getCreatedId(realmAdminClient.realm(realm.getName()).users()
                .create(UserBuilder.create().username("user-permitted-group").groups("/" + permittedGroup.getName()).build()));
        realm.cleanup().add(r -> r.users().delete(permittedUserId));
        assertTrue(realm.admin().users().get(permittedUserId).groups().stream()
                .anyMatch(g -> permittedGroup.getId().equals(g.getId())));

        // creating a user assigned to the unpermitted group should be forbidden
        try (Response response = realmAdminClient.realm(realm.getName()).users()
                .create(UserBuilder.create().username("user-unpermitted-group").groups("/" + unpermittedGroup.getName()).build())) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }

        // creating a user assigned to both groups should also be forbidden
        try (Response response = realmAdminClient.realm(realm.getName()).users()
                .create(UserBuilder.create().username("user-both-groups")
                        .groups("/" + permittedGroup.getName(), "/" + unpermittedGroup.getName()).build())) {
            assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
        }
    }

    @Disabled("option-1+caveat variant: partial evaluation has no bound request context, so a group policy's groups claim "
            + "is not resolved during search and count; it falls back to the subject's actual memberships")
    @ParameterizedTest(name = "configured groups claim present = {0}")
    @ValueSource(booleans = {true, false})
    public void testViewMemberByGroupsClaimOrMembership(boolean claimPresent) throws VerificationException {
        GroupRepresentation topLevel = createGroup("reviewers");
        GroupRepresentation parent = createGroup("department");
        GroupRepresentation nested = new GroupRepresentation();
        nested.setName(topLevel.getName());
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(nested)) {
            nested.setId(ApiUtil.getCreatedId(response));
        }
        var admin = AdminApiUtil.findUserByUsername(realm.admin(), "myadmin");
        realm.admin().users().get(admin.getId()).joinGroup(nested.getId());

        GroupRepresentation members = createGroup("delegated-members");
        userAlice.admin().joinGroup(members.getId());
        String claim = "delegated_groups";
        if (claimPresent) {
            var client = AdminApiUtil.findClientByClientId(realm.admin(), "myclient");
            var mapper = GroupMembershipMapper.create(claim, claim, false, null, true, false, false);
            mapper.getConfig().put("full.path", "false");
            try (Response response = client.getProtocolMappers().createMapper(ModelToRepresentation.toRepresentation(mapper))) {
                assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            }
        }

        GroupPolicyRepresentation policy = new GroupPolicyRepresentation();
        policy.setName("Exclude department reviewers");
        policy.setGroupsClaim(claim);
        policy.setLogic(Logic.NEGATIVE);
        policy.addGroup(nested.getId());
        try (Response response = getPolicies().group().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        createGroupPermission(members, Set.of(VIEW_MEMBERS), policy);
        String encodedToken = realmAdminClient.tokenManager().grantToken().getToken();
        var claims = TokenVerifier.create(encodedToken, AccessToken.class).getToken().getOtherClaims();
        assertEquals(claimPresent ? List.of(topLevel.getName()) : null, claims.get(claim));

        var users = realmAdminClient.realm(realm.getName()).users();
        // The bare claim resolves to the top-level group. Without the claim the full membership path selects the nested group.
        if (claimPresent) {
            assertEquals(userAlice.getId(), users.get(userAlice.getId()).toRepresentation().getId());
        } else {
            assertThrows(ForbiddenException.class, () -> users.get(userAlice.getId()).toRepresentation());
        }
        List<String> expected = claimPresent ? List.of(userAlice.getId()) : List.of();
        assertEquals(expected, users.search(userAlice.getUsername(), 0, 10).stream().map(UserRepresentation::getId).toList());
        assertEquals(expected.size(), users.count(null, null, null, userAlice.getUsername()));
    }

    @Test
    public void testViewSharedMemberThroughIndependentDelegation() {
        UserRepresentation admin = realm.admin().users().search("myadmin").get(0);
        var allowAdmin = createUserPolicy(realm, adminPermissionsClient, "Allow myadmin", admin.getId());
        var allowAlice = createUserPolicy(realm, adminPermissionsClient, "Allow Alice", userAlice.getId());
        GroupRepresentation groupA = createGroup("delegated-A");
        GroupRepresentation groupB = createGroup("delegated-B");
        createGroupPermission(groupA, Set.of(VIEW, VIEW_MEMBERS), allowAdmin);
        createGroupPermission(groupB, Set.of(VIEW, VIEW_MEMBERS), allowAlice);

        UserRepresentation shared = createUser("shared-member");
        var target = realm.admin().users().get(shared.getId());
        target.joinGroup(groupB.getId());
        var users = realmAdminClient.realm(realm.getName()).users();
        assertThrows(ForbiddenException.class, () -> users.get(shared.getId()).toRepresentation());

        target.joinGroup(groupA.getId());
        assertEquals(shared.getId(), users.get(shared.getId()).toRepresentation().getId());
        assertEquals(List.of(groupA.getId()), users.get(shared.getId()).groups().stream().map(GroupRepresentation::getId).toList());
        assertEquals(1, users.count(null, null, null, shared.getUsername()));
        assertEquals(List.of(shared.getId()), users.search(shared.getUsername(), 0, 10).stream().map(UserRepresentation::getId).toList());

        var membersA = realmAdminClient.realm(realm.getName()).groups().group(groupA.getId());
        assertEquals(List.of(shared.getId()), membersA.members().stream().map(UserRepresentation::getId).toList());

        var denyAdmin = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Protect members of B", admin.getId());
        createPermission(adminPermissionsClient, groupB.getId(), AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(VIEW_MEMBERS), denyAdmin);
        assertThrows(ForbiddenException.class, () -> users.get(shared.getId()).toRepresentation());
        assertEquals(0, users.count(null, null, null, shared.getUsername()));
        assertTrue(membersA.members().isEmpty());
    }

    @Test
    public void testViewUserMemberOfGroupWithSharedViewDenyIsViewable() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // grant myadmin 'view' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(VIEW));

        GroupRepresentation permittedGroup = createGroup("view-permitted-group");
        GroupRepresentation unpermittedGroup = createGroup("view-unpermitted-group");

        // myadmin can view/view-members only for the permitted group
        createGroupPermission(permittedGroup, Set.of(VIEW, VIEW_MEMBERS), allowMyAdmin);

        // a permission scoped to the unpermitted group grants another user, so it denies myadmin under UNANIMOUS.
        // it only touches the shared 'view' scope (not 'view-members'), so it must not block the user-level view grant.
        UserPolicyRepresentation allowAlice = createUserPolicy(realm, adminPermissionsClient, "Only Alice User Policy", userAlice.getId());
        createGroupPermission(unpermittedGroup, Set.of(VIEW), allowAlice);

        // create a user member of both groups
        UserRepresentation targetUser = createUser("member-of-both-shared-view");
        realm.admin().users().get(targetUser.getId()).joinGroup(permittedGroup.getId());
        realm.admin().users().get(targetUser.getId()).joinGroup(unpermittedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(targetUser.getId()));

        // myadmin must be able to view the user despite membership in the unpermitted group
        UserRepresentation representation = realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).toRepresentation();
        assertThat(representation, notNullValue());

        // the user's group memberships seen by myadmin must be filtered to the permitted group only
        List<GroupRepresentation> visibleGroups = realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).groups();
        assertThat(visibleGroups, hasSize(1));
        assertEquals(permittedGroup.getId(), visibleGroups.get(0).getId());
    }

    @Test
    public void testViewUserMemberOfGroupDeniedByDefault() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // grant myadmin 'view' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(VIEW));

        GroupRepresentation permittedGroup = createGroup("view-permitted-group");
        // no permission is set on this group, so it is denied by default for myadmin
        GroupRepresentation unpermittedGroup = createGroup("view-unpermitted-group");

        // myadmin can view/view-members only for the permitted group
        createGroupPermission(permittedGroup, Set.of(VIEW, VIEW_MEMBERS), allowMyAdmin);

        // create a user member of both groups
        UserRepresentation targetUser = createUser("member-of-both-default-deny");
        realm.admin().users().get(targetUser.getId()).joinGroup(permittedGroup.getId());
        realm.admin().users().get(targetUser.getId()).joinGroup(unpermittedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(targetUser.getId()));

        // myadmin must be able to view the user despite membership in the group denied by default
        UserRepresentation representation = realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).toRepresentation();
        assertThat(representation, notNullValue());

        // the group denied by default must be filtered out from the memberships seen by myadmin
        List<GroupRepresentation> visibleGroups = realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).groups();
        assertThat(visibleGroups, hasSize(1));
        assertEquals(permittedGroup.getId(), visibleGroups.get(0).getId());
    }

    @Test
    public void testViewUserDeniedOnlyForProtectedGroupMembers() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation denyMyAdmin = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin User Policy", myadmin.getId());

        // grant myadmin 'view' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(VIEW));

        GroupRepresentation group1 = createGroup("ordinary-group-1");
        GroupRepresentation group2 = createGroup("ordinary-group-2");
        GroupRepresentation protectedGroup = createGroup("protected-group");

        // members of the protected group must not be viewable by myadmin
        createGroupPermission(protectedGroup, Set.of(VIEW_MEMBERS), denyMyAdmin);

        // a user member of the two ordinary groups only remains viewable
        UserRepresentation allowedUser = createUser("member-of-ordinary-groups");
        realm.admin().users().get(allowedUser.getId()).joinGroup(group1.getId());
        realm.admin().users().get(allowedUser.getId()).joinGroup(group2.getId());
        realm.cleanup().add(r -> r.users().delete(allowedUser.getId()));
        assertThat(realmAdminClient.realm(realm.getName()).users().get(allowedUser.getId()).toRepresentation(), notNullValue());

        // a user member of the two ordinary groups AND the protected group must not be viewable
        UserRepresentation protectedUser = createUser("member-of-protected-group");
        realm.admin().users().get(protectedUser.getId()).joinGroup(group1.getId());
        realm.admin().users().get(protectedUser.getId()).joinGroup(group2.getId());
        realm.admin().users().get(protectedUser.getId()).joinGroup(protectedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(protectedUser.getId()));

        try {
            realmAdminClient.realm(realm.getName()).users().get(protectedUser.getId()).toRepresentation();
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {
        }

        // listing users must still return the non-protected users while excluding the protected one
        List<String> visibleUsernames = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1)
                .stream().map(UserRepresentation::getUsername).toList();
        assertThat(visibleUsernames, hasItem(allowedUser.getUsername()));
        assertThat(visibleUsernames, not(hasItem(protectedUser.getUsername())));
    }

    @Test
    public void testUsersManageGrantSurvivesUnmatchedGroupMemberPermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // grant myadmin 'manage' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(MANAGE));

        GroupRepresentation permittedGroup = createGroup("manage-permitted-group");
        GroupRepresentation unpermittedGroup = createGroup("manage-unpermitted-group");

        UserPolicyRepresentation allowAlice = createUserPolicy(realm, adminPermissionsClient, "Only Alice User Policy", userAlice.getId());
        createGroupPermission(unpermittedGroup, Set.of(MANAGE, MANAGE_MEMBERS), allowAlice);

        // create a user member of both groups
        UserRepresentation targetUser = createUser("manage-member-of-both");
        realm.admin().users().get(targetUser.getId()).joinGroup(permittedGroup.getId());
        realm.admin().users().get(targetUser.getId()).joinGroup(unpermittedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(targetUser.getId()));

        UserRepresentation rep = realm.admin().users().get(targetUser.getId()).toRepresentation();
        rep.setFirstName("updated");
        realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).update(rep);
        assertEquals("updated", realm.admin().users().get(targetUser.getId()).toRepresentation().getFirstName());
    }

    @Test
    public void testManageUserMemberOfGroupWithSharedManageDenyIsUpdatable() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());

        // grant myadmin 'manage' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(MANAGE));

        GroupRepresentation permittedGroup = createGroup("manage-permitted-group");
        GroupRepresentation unpermittedGroup = createGroup("manage-unpermitted-group");

        // myadmin can manage/manage-members only for the permitted group
        createGroupPermission(permittedGroup, Set.of(MANAGE, MANAGE_MEMBERS), allowMyAdmin);

        // a permission scoped to the unpermitted group grants another user, so it denies myadmin under UNANIMOUS.
        // it only touches the shared 'manage' scope (not 'manage-members'), so it must not block the user-level manage grant.
        UserPolicyRepresentation allowAlice = createUserPolicy(realm, adminPermissionsClient, "Only Alice User Policy", userAlice.getId());
        createGroupPermission(unpermittedGroup, Set.of(MANAGE), allowAlice);

        // create a user member of both groups
        UserRepresentation targetUser = createUser("manage-member-of-both-shared-manage");
        realm.admin().users().get(targetUser.getId()).joinGroup(permittedGroup.getId());
        realm.admin().users().get(targetUser.getId()).joinGroup(unpermittedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(targetUser.getId()));

        // myadmin must be able to update the user despite membership in the unpermitted group
        UserRepresentation rep = realm.admin().users().get(targetUser.getId()).toRepresentation();
        rep.setFirstName("updated");
        realmAdminClient.realm(realm.getName()).users().get(targetUser.getId()).update(rep);

        assertEquals("updated", realm.admin().users().get(targetUser.getId()).toRepresentation().getFirstName());
    }

    @Test
    public void testViewUserDeniedForProtectedGroupMembersWithSharedScope() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation denyMyAdmin = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin User Policy", myadmin.getId());

        // grant myadmin 'view' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(VIEW));

        // deny includes the shared 'view' scope in addition to 'view-members'
        GroupRepresentation protectedGroup = createGroup("protected-group-shared-view");
        createGroupPermission(protectedGroup, Set.of(VIEW, VIEW_MEMBERS), denyMyAdmin);

        UserRepresentation protectedUser = createUser("member-of-protected-shared-view");
        realm.admin().users().get(protectedUser.getId()).joinGroup(protectedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(protectedUser.getId()));

        // the member-scope protection must still veto the view despite the extra shared scope
        try {
            realmAdminClient.realm(realm.getName()).users().get(protectedUser.getId()).toRepresentation();
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {
        }

        // listing users must also exclude the protected user
        List<String> visibleUsernames = realmAdminClient.realm(realm.getName()).users().search(null, -1, -1)
                .stream().map(UserRepresentation::getUsername).toList();
        assertThat(visibleUsernames, not(hasItem(protectedUser.getUsername())));
    }

    @Test
    public void testManageUserDeniedForProtectedGroupMembersWithSharedScope() {
        // manage parallel of the bypass guard: a NEGATIVE deny on 'manage'/'manage-members' must still
        // protect the group's members from being managed, despite the unrelated shared 'manage' scope.
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdmin = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        UserPolicyRepresentation denyMyAdmin = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Not My Admin User Policy", myadmin.getId());

        // grant myadmin 'manage' on all users
        createAllPermission(adminPermissionsClient, usersType, allowMyAdmin, Set.of(MANAGE));

        // deny includes the shared 'manage' scope in addition to 'manage-members'
        GroupRepresentation protectedGroup = createGroup("protected-group-shared-manage");
        createGroupPermission(protectedGroup, Set.of(MANAGE, MANAGE_MEMBERS), denyMyAdmin);

        UserRepresentation protectedUser = createUser("member-of-protected-shared-manage");
        realm.admin().users().get(protectedUser.getId()).joinGroup(protectedGroup.getId());
        realm.cleanup().add(r -> r.users().delete(protectedUser.getId()));

        // the member-scope protection must still veto the update despite the extra shared scope
        UserRepresentation rep = realm.admin().users().get(protectedUser.getId()).toRepresentation();
        rep.setFirstName("should-not-update");
        try {
            realmAdminClient.realm(realm.getName()).users().get(protectedUser.getId()).update(rep);
            fail("Expected Exception wasn't thrown.");
        } catch (ForbiddenException expected) {
        }

        // the denied update must not have been persisted
        assertThat(realm.admin().users().get(protectedUser.getId()).toRepresentation().getFirstName(), nullValue());
    }

    @Test
    public void testViewUserWithAdminRoleAfterDisablingFgap() {
        // setup permission to allow view all users by myadmin
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation allowMyAdminPermission = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, usersType, allowMyAdminPermission, Set.of(VIEW));

        // get userAlice user by myadmin
        UserRepresentation representation = realmAdminClient.realm(realm.getName()).users().get(userAlice.getId()).toRepresentation();
        assertThat(representation, notNullValue());

        // disable FGAP for realm
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(Boolean.FALSE);
        realm.admin().update(realmRep);

        //assign view-users role to myadmin
        String realmManagementClientId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation viewUsersRole = realm.admin().clients().get(realmManagementClientId).roles().get(AdminRoles.VIEW_USERS).toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmManagementClientId).add(List.of(viewUsersRole));

        // get userAlice user by myadmin again - it threw NPE before the fix
        // need to use separate Keycloak instance so that new role assignment is picked up
        try (Keycloak keycloak = KeycloakBuilder.builder()
                .serverUrl(keycloakUrls.getBaseUrl().toString())
                .realm(realm.getName())
                .grantType(OAuth2Constants.PASSWORD)
                .clientId(Constants.ADMIN_CLI_CLIENT_ID)
                .username(myadmin.getUsername())
                .password("password")
                .build()) {
            representation = keycloak.realm(realm.getName()).users().get(userAlice.getId()).toRepresentation();
            assertThat(representation, notNullValue());
        }
    }
}
