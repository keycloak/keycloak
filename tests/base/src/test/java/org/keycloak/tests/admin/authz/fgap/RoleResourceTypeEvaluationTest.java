/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.BearerAuthFilter;
import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.admin.ui.rest.model.RoleDeleteRequest;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.ClientMappingsRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.MappingsRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE_MEMBERSHIP;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLES;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLE_CLIENT_SCOPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MAP_ROLE_COMPOSITE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class RoleResourceTypeEvaluationTest extends AbstractPermissionTest {

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak realmAdminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    private final String rolesType = AdminPermissionsSchema.ROLES.getType();

    @Test
    public void testMapRoleClientScopeAllRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        // we need to be able to list and manage client scopes
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.CLIENTS.getType(), onlyMyAdminUserPolicy, Set.of(VIEW, MANAGE));

        // create a realm role to use in scope mapping tests
        RoleRepresentation testRole = new RoleRepresentation();
        testRole.setName("testScopeRole");
        realm.admin().roles().create(testRole);
        testRole = realm.admin().roles().get("testScopeRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("testScopeRole").remove());

        // create a client-scope
        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName("my-client-scope");
        clientScope.setProtocol("openid-connect");
        try (Response response = realm.admin().clientScopes().create(clientScope)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            clientScope.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.clientScopes().get(clientScope.getId()).remove());
        }

        // we don't have permissions to map roles to a client scope so the list of available roles should be empty
        ClientScopeResource clientScopeResource = realmAdminClient.realm(realm.getName()).clientScopes().get(clientScope.getId());
        List<RoleRepresentation> availableRoles = clientScopeResource.getScopeMappings().realmLevel().listAvailable();
        assertThat(availableRoles, empty());

        // adding a realm-level scope mapping should also fail without MAP_ROLE_CLIENT_SCOPE permission
        try {
            clientScopeResource.getScopeMappings().realmLevel().add(List.of(testRole));
            fail("Expected ForbiddenException when adding realm scope mapping without MAP_ROLE_CLIENT_SCOPE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // grant the permission to map all roles to client scopes
        createAllPermission(adminPermissionsClient, rolesType, onlyMyAdminUserPolicy, Set.of(MAP_ROLE_CLIENT_SCOPE));

        availableRoles = clientScopeResource.getScopeMappings().realmLevel().listAvailable();
        assertThat(availableRoles, not(empty()));

        // adding the scope mapping should now succeed
        clientScopeResource.getScopeMappings().realmLevel().add(List.of(testRole));

        // verify the role was added
        List<RoleRepresentation> mappedRoles = clientScopeResource.getScopeMappings().realmLevel().listAll();
        assertThat(mappedRoles, not(empty()));

        // removing the scope mapping should also succeed
        clientScopeResource.getScopeMappings().realmLevel().remove(List.of(testRole));
    }

    @Test
    public void testMapRoleClientScopeWriteDeniedWithoutPermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.CLIENTS.getType(), onlyMyAdminUserPolicy, Set.of(VIEW, MANAGE));

        // create two realm roles
        RoleRepresentation allowedRole = new RoleRepresentation();
        allowedRole.setName("allowedRole");
        realm.admin().roles().create(allowedRole);
        allowedRole = realm.admin().roles().get("allowedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("allowedRole").remove());

        RoleRepresentation deniedRole = new RoleRepresentation();
        deniedRole.setName("deniedRole");
        realm.admin().roles().create(deniedRole);
        deniedRole = realm.admin().roles().get("deniedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("deniedRole").remove());

        // create a client-scope
        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName("test-client-scope");
        clientScope.setProtocol("openid-connect");
        try (Response response = realm.admin().clientScopes().create(clientScope)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            clientScope.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.clientScopes().get(clientScope.getId()).remove());
        }

        // grant MAP_ROLE_CLIENT_SCOPE only for a specific role
        createPermission(adminPermissionsClient, allowedRole.getId(), rolesType, Set.of(MAP_ROLE_CLIENT_SCOPE), onlyMyAdminUserPolicy);

        ClientScopeResource clientScopeResource = realmAdminClient.realm(realm.getName()).clientScopes().get(clientScope.getId());

        // adding the allowed role should succeed
        clientScopeResource.getScopeMappings().realmLevel().add(List.of(allowedRole));

        // adding the denied role should fail
        try {
            clientScopeResource.getScopeMappings().realmLevel().add(List.of(deniedRole));
            fail("Expected ForbiddenException when adding scope mapping for a role without MAP_ROLE_CLIENT_SCOPE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // removing the allowed role should succeed
        clientScopeResource.getScopeMappings().realmLevel().remove(List.of(allowedRole));

        // add the denied role as super admin so we can test that a limited admin can't remove it
        realm.admin().clientScopes().get(clientScope.getId()).getScopeMappings().realmLevel().add(List.of(deniedRole));

        // removing the denied role should fail for the limited admin
        try {
            clientScopeResource.getScopeMappings().realmLevel().remove(List.of(deniedRole));
            fail("Expected ForbiddenException when removing scope mapping for a role without MAP_ROLE_CLIENT_SCOPE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
    }

    @Test
    public void testMapRoleClientScopeClientLevelRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.CLIENTS.getType(), onlyMyAdminUserPolicy, Set.of(VIEW, MANAGE));

        // create a client role
        ClientRepresentation myclient = realm.admin().clients().findByClientId("myclient").get(0);
        RoleRepresentation clientRole = new RoleRepresentation();
        clientRole.setName("testClientRole");
        clientRole.setClientRole(true);
        realm.admin().clients().get(myclient.getId()).roles().create(clientRole);
        clientRole = realm.admin().clients().get(myclient.getId()).roles().get("testClientRole").toRepresentation();

        UserPolicyRepresentation denyView = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny client view", myadmin.getId());
        createPermission(adminPermissionsClient, myclient.getId(), AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(VIEW), denyView);
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).clients().get(myclient.getId()).toRepresentation());

        // create a client-scope
        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName("test-client-scope-for-client-roles");
        clientScope.setProtocol("openid-connect");
        try (Response response = realm.admin().clientScopes().create(clientScope)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            clientScope.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.clientScopes().get(clientScope.getId()).remove());
        }

        ClientScopeResource clientScopeResource = realmAdminClient.realm(realm.getName()).clientScopes().get(clientScope.getId());

        // adding a client-level scope mapping should fail without MAP_ROLE_CLIENT_SCOPE permission
        try {
            clientScopeResource.getScopeMappings().clientLevel(myclient.getId()).add(List.of(clientRole));
            fail("Expected ForbiddenException when adding client scope mapping without MAP_ROLE_CLIENT_SCOPE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // grant MAP_ROLE_CLIENT_SCOPE for all roles
        createAllPermission(adminPermissionsClient, rolesType, onlyMyAdminUserPolicy, Set.of(MAP_ROLE_CLIENT_SCOPE));

        // adding the client-level scope mapping should now succeed
        clientScopeResource.getScopeMappings().clientLevel(myclient.getId()).add(List.of(clientRole));

        List<RoleRepresentation> clientMappings = clientScopeResource.getScopeMappings().clientLevel(myclient.getId()).listAll();
        ClientMappingsRepresentation aggregateMappings = clientScopeResource.getScopeMappings().getAll().getClientMappings().get(myclient.getClientId());
        assertThat(aggregateMappings.getMappings().stream().map(RoleRepresentation::getId).toList(),
                equalTo(clientMappings.stream().map(RoleRepresentation::getId).toList()));

        // removing the client-level scope mapping should also succeed
        clientScopeResource.getScopeMappings().clientLevel(myclient.getId()).remove(List.of(clientRole));
    }

    @Test
    public void testMapCompositeRoleAllRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);

        // create a role and sub-role
        RoleRepresentation role = new RoleRepresentation();
        role.setName("myRole");
        realm.admin().roles().create(role);
        realm.cleanup().add(r -> r.roles().get("myRole").remove());

        RoleRepresentation subRole = new RoleRepresentation();
        subRole.setName("mySubRole");
        realm.admin().roles().create(subRole);
        subRole = realm.admin().roles().get("mySubRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("mySubRole").remove());

        // the following operation should fail as the permission wasn't granted yet
        try {
            realmAdminClient.realm(realm.getName()).roles().get("myRole").addComposites(List.of(subRole));
            fail("Expected exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        String clientId = realm.admin().clients().findByClientId("realm-management").get(0).getId();
        RoleRepresentation manageRealmRole = realm.admin().clients().get(clientId).roles().get("manage-realm").toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(clientId).add(List.of(manageRealmRole));
        realmAdminClient.tokenManager().grantToken();

        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, rolesType, onlyMyAdminUserPolicy, Set.of(MAP_ROLE_COMPOSITE));

        realmAdminClient.realm(realm.getName()).roles().get("myRole").addComposites(List.of(subRole));
    }

    @Test
    public void testCreateRoleWithCompositesRequiresMapCompositePermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        ClientRepresentation myclient = realm.admin().clients().findByClientId("myclient").get(0);
        String myclientId = myclient.getId();

        RoleRepresentation allowedSubRole = new RoleRepresentation();
        allowedSubRole.setName("allowedCreateSubRole");
        realm.admin().clients().get(myclientId).roles().create(allowedSubRole);
        allowedSubRole = realm.admin().clients().get(myclientId).roles().get("allowedCreateSubRole").toRepresentation();

        RoleRepresentation restrictedSubRole = new RoleRepresentation();
        restrictedSubRole.setName("restrictedCreateSubRole");
        realm.admin().clients().get(myclientId).roles().create(restrictedSubRole);

        // grant FGAP MANAGE on myclient, but MAP_ROLE_COMPOSITE only on allowedSubRole
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, myclientId, AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(MANAGE), policy);
        createPermission(adminPermissionsClient, allowedSubRole.getId(), rolesType, Set.of(MAP_ROLE_COMPOSITE), policy);
        realmAdminClient.tokenManager().grantToken();

        var clientRoles = realmAdminClient.realm(realm.getName()).clients().get(myclientId).roles();

        // creating a role that includes a composite the admin cannot map is denied, and the role is not left behind
        RoleRepresentation denied = new RoleRepresentation();
        denied.setName("deniedCompositeRole");
        denied.setComposite(true);
        denied.setComposites(new RoleRepresentation.Composites());
        denied.getComposites().setClient(Map.of("myclient", List.of("restrictedCreateSubRole")));
        try {
            clientRoles.create(denied);
            fail("Should not be able to create a composite without MAP_ROLE_COMPOSITE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
        assertThat(realm.admin().clients().get(myclientId).roles().list().stream().map(RoleRepresentation::getName).collect(Collectors.toList()),
                not(hasItem("deniedCompositeRole")));

        // the composite the admin is allowed to map succeeds
        RoleRepresentation allowed = new RoleRepresentation();
        allowed.setName("allowedCompositeRole");
        allowed.setComposite(true);
        allowed.setComposites(new RoleRepresentation.Composites());
        allowed.getComposites().setClient(Map.of("myclient", List.of("allowedCreateSubRole")));
        clientRoles.create(allowed);
        assertThat(realm.admin().clients().get(myclientId).roles().get("allowedCompositeRole").getRoleComposites().stream()
                .map(RoleRepresentation::getName).collect(Collectors.toList()), hasItem("allowedCreateSubRole"));
    }

    @Test
    public void testDeleteCompositeRoleRequiresMapCompositePermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        ClientRepresentation myclient = realm.admin().clients().findByClientId("myclient").get(0);
        String myclientId = myclient.getId();

        // create client sub-roles on myclient (using client roles avoids manage-realm bypassing canMapComposite)
        RoleRepresentation allowedSubRole = new RoleRepresentation();
        allowedSubRole.setName("allowedSubRole");
        realm.admin().clients().get(myclientId).roles().create(allowedSubRole);
        allowedSubRole = realm.admin().clients().get(myclientId).roles().get("allowedSubRole").toRepresentation();

        RoleRepresentation restrictedSubRole = new RoleRepresentation();
        restrictedSubRole.setName("restrictedSubRole");
        realm.admin().clients().get(myclientId).roles().create(restrictedSubRole);
        restrictedSubRole = realm.admin().clients().get(myclientId).roles().get("restrictedSubRole").toRepresentation();

        // create parent realm role (for endpoint 1) and parent client role (for endpoints 2 & 3)
        RoleRepresentation parentRealmRole = new RoleRepresentation();
        parentRealmRole.setName("parentRealmRole");
        realm.admin().roles().create(parentRealmRole);
        parentRealmRole = realm.admin().roles().get("parentRealmRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("parentRealmRole").remove());

        RoleRepresentation parentClientRole = new RoleRepresentation();
        parentClientRole.setName("parentClientRole");
        realm.admin().clients().get(myclientId).roles().create(parentClientRole);
        parentClientRole = realm.admin().clients().get(myclientId).roles().get("parentClientRole").toRepresentation();

        // grant myadmin manage-realm (required for realm role endpoint's requireManage(RealmModel))
        String realmMgmtId = realm.admin().clients().findByClientId("realm-management").get(0).getId();
        RoleRepresentation manageRealmRole = realm.admin().clients().get(realmMgmtId).roles().get("manage-realm").toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmMgmtId).add(List.of(manageRealmRole));
        realmAdminClient.tokenManager().grantToken();

        // grant FGAP MANAGE on myclient (for client role endpoints' requireManage)
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, myclientId, AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(MANAGE), policy);

        // grant MAP_ROLE_COMPOSITE only on allowedSubRole
        createPermission(adminPermissionsClient, allowedSubRole.getId(), rolesType, Set.of(MAP_ROLE_COMPOSITE), policy);

        // as full admin, add both sub-roles as composites of both parent roles
        realm.admin().roles().get("parentRealmRole").addComposites(List.of(allowedSubRole, restrictedSubRole));
        realm.admin().clients().get(myclientId).roles().get("parentClientRole").addComposites(List.of(allowedSubRole, restrictedSubRole));

        // --- Endpoint 1: DELETE /admin/realms/{realm}/roles/{role-name}/composites ---
        try {
            realmAdminClient.realm(realm.getName()).roles().get("parentRealmRole").deleteComposites(List.of(restrictedSubRole));
            fail("Should not be able to delete composite without MAP_ROLE_COMPOSITE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
        realmAdminClient.realm(realm.getName()).roles().get("parentRealmRole").deleteComposites(List.of(allowedSubRole));

        // --- Endpoint 3: DELETE /admin/realms/{realm}/clients/{id}/roles/{role-name}/composites ---
        try {
            realmAdminClient.realm(realm.getName()).clients().get(myclientId).roles().get("parentClientRole").deleteComposites(List.of(restrictedSubRole));
            fail("Should not be able to delete composite without MAP_ROLE_COMPOSITE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
        realmAdminClient.realm(realm.getName()).clients().get(myclientId).roles().get("parentClientRole").deleteComposites(List.of(allowedSubRole));

        // --- Endpoint 2: DELETE /admin/realms/{realm}/roles-by-id/{role-id}/composites ---
        // re-add allowedSubRole as composite (was removed above)
        realm.admin().clients().get(myclientId).roles().get("parentClientRole").addComposites(List.of(allowedSubRole));

        try {
            realmAdminClient.realm(realm.getName()).rolesById().deleteComposites(parentClientRole.getId(), List.of(restrictedSubRole));
            fail("Should not be able to delete composite without MAP_ROLE_COMPOSITE permission");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
        realmAdminClient.realm(realm.getName()).rolesById().deleteComposites(parentClientRole.getId(), List.of(allowedSubRole));
    }

    @Test
    public void testMapRoleOnlySpecificRole() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);

        // create some roles
        RoleRepresentation role = new RoleRepresentation();
        role.setName("myRole");
        realm.admin().roles().create(role);
        role = realm.admin().roles().get("myRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("myRole").remove());

        RoleRepresentation otherRole = new RoleRepresentation();
        otherRole.setName("otherRole");
        realm.admin().roles().create(otherRole);
        otherRole = realm.admin().roles().get("otherRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("otherRole").remove());

        // the following operation should fail as the permission wasn't granted yet
        try {
            realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().realmLevel().add(List.of(role));
            fail("Expected exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        // create required permissions
        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, role.getId(), rolesType, Set.of(MAP_ROLE), onlyMyAdminUserPolicy);
        createPermission(adminPermissionsClient, myadmin.getId(), AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(MAP_ROLES), onlyMyAdminUserPolicy);

        // should pass
        realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().realmLevel().add(List.of(role));

        // the following operation should fail as there is no permission for "otherRole"
        try {
            realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().realmLevel().add(List.of(otherRole));
            fail("Expected exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }
    }

    @Test
    public void testMappingAdminRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        ClientRepresentation realmManagement = realm.admin().clients().findByClientId("realm-management").get(0);
        RoleRepresentation createClientRole = realm.admin().clients().get(realmManagement.getId()).roles().get(AdminRoles.CREATE_CLIENT).toRepresentation();

        // create permission to map roles from all clients and to all users
        UserPolicyRepresentation onlyMyAdminUserPolicy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, onlyMyAdminUserPolicy, Set.of(MAP_ROLES));
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.USERS_RESOURCE_TYPE, onlyMyAdminUserPolicy, Set.of(MAP_ROLES));

        // create a role
        RoleRepresentation role = new RoleRepresentation();
        role.setName("myRole");
        ClientRepresentation myclient = realm.admin().clients().findByClientId("myclient").get(0);
        realm.admin().clients().get(myclient.getId()).roles().create(role);
        role = realm.admin().clients().get(myclient.getId()).roles().get("myRole").toRepresentation();

        // should pass
        realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().clientLevel(myclient.getId()).add(List.of(role));

        // should fail as it is admin role and myadmin does not have master realm admin role assigned
        try {
            realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().clientLevel(realmManagement.getId())
                    .add(List.of(createClientRole));
            fail("Expected exception wasn't thrown.");
        } catch (Exception ex) {
            assertThat(ex, instanceOf(ForbiddenException.class));
        }

        RoleRepresentation realmAdminRole = realm.admin().clients().get(realmManagement.getId()).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmManagement.getId()).add(List.of(realmAdminRole));
        // should pass, user is a realm admin
        realmAdminClient.realm(realm.getName()).users().get(myadmin.getId()).roles().clientLevel(realmManagement.getId())
                .add(List.of(createClientRole));
    }

    @Test
    public void testBodylessRoleMappingDeleteFailsBeforeRemovingAnyRole() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserRepresentation targetUser = createUser("bodylessDeleteTarget");

        RoleRepresentation allowedRealmRole = createRealmRole("bodylessAllowedRealmRole");
        RoleRepresentation restrictedRealmRole = createRealmRole("bodylessRestrictedRealmRole");
        realm.admin().users().get(targetUser.getId()).roles().realmLevel()
                .add(List.of(allowedRealmRole, restrictedRealmRole));

        ClientRepresentation targetClient = realm.admin().clients().findByClientId("myclient").get(0);
        RoleRepresentation allowedClientRole = createClientRole(targetClient, "bodylessAllowedClientRole");
        RoleRepresentation restrictedClientRole = createClientRole(targetClient, "bodylessRestrictedClientRole");
        realm.admin().users().get(targetUser.getId()).roles().clientLevel(targetClient.getId())
                .add(List.of(allowedClientRole, restrictedClientRole));

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,
                "Bodyless Delete Admin Policy", myadmin.getId());
        createPermission(adminPermissionsClient, targetUser.getId(), AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(MAP_ROLES), policy);
        createPermission(adminPermissionsClient, allowedRealmRole.getId(), rolesType, Set.of(MAP_ROLE), policy);
        createPermission(adminPermissionsClient, allowedClientRole.getId(), rolesType, Set.of(MAP_ROLE), policy);

        assertThat(bodylessRoleMappingDelete(targetUser.getId(), "realm"),
                equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        assertThat(realm.admin().users().get(targetUser.getId()).roles().realmLevel().listAll().stream()
                .map(RoleRepresentation::getName).toList(),
                org.hamcrest.Matchers.hasItems(allowedRealmRole.getName(), restrictedRealmRole.getName()));

        assertThat(bodylessRoleMappingDelete(targetUser.getId(), "clients", targetClient.getId()),
                equalTo(Response.Status.FORBIDDEN.getStatusCode()));
        assertThat(realm.admin().users().get(targetUser.getId()).roles().clientLevel(targetClient.getId()).listAll().stream()
                .map(RoleRepresentation::getName).toList(),
                org.hamcrest.Matchers.hasItems(allowedClientRole.getName(), restrictedClientRole.getName()));
    }

    @Test
    public void testUiExtRoleMappingDeleteRespectsPerRolePermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserRepresentation targetUser = createUser("targetUser");

        RoleRepresentation allowedRole = new RoleRepresentation();
        allowedRole.setName("allowedRole");
        realm.admin().roles().create(allowedRole);
        allowedRole = realm.admin().roles().get("allowedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("allowedRole").remove());

        RoleRepresentation restrictedRole = new RoleRepresentation();
        restrictedRole.setName("restrictedRole");
        realm.admin().roles().create(restrictedRole);
        restrictedRole = realm.admin().roles().get("restrictedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("restrictedRole").remove());

        // assign both roles to the target user (as realm admin)
        realm.admin().users().get(targetUser.getId()).roles().realmLevel().add(List.of(allowedRole, restrictedRole));

        // grant myadmin user-level MAP_ROLES on the target user and role-level MAP_ROLE only for allowedRole
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, targetUser.getId(), AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(MAP_ROLES), policy);
        createPermission(adminPermissionsClient, allowedRole.getId(), rolesType, Set.of(MAP_ROLE), policy);

        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true)) {
            WebTarget target = httpClient.target(keycloakUrls.getBaseUrl().toString())
                    .path("admin").path("realms").path(realm.getName())
                    .path("ui-ext").path("role-mapping-delete").path("users").path(targetUser.getId())
                    .register(new BearerAuthFilter(realmAdminClient.tokenManager()));

            // deleting restrictedRole should be forbidden
            Response response = target.request(MediaType.APPLICATION_JSON)
                    .post(Entity.json(List.of(new RoleDeleteRequest(restrictedRole.getId(), restrictedRole.getName(), null))));
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));

            // deleting allowedRole should succeed
            response = target.request(MediaType.APPLICATION_JSON)
                    .post(Entity.json(List.of(new RoleDeleteRequest(allowedRole.getId(), allowedRole.getName(), null))));
            assertThat(response.getStatus(), equalTo(Response.Status.NO_CONTENT.getStatusCode()));
        }
    }

    private RoleRepresentation createRealmRole(String name) {
        RoleRepresentation role = new RoleRepresentation();
        role.setName(name);
        realm.admin().roles().create(role);
        RoleRepresentation created = realm.admin().roles().get(name).toRepresentation();
        realm.cleanup().add(r -> r.roles().get(name).remove());
        return created;
    }

    private RoleRepresentation createClientRole(ClientRepresentation client, String name) {
        RoleRepresentation role = new RoleRepresentation();
        role.setName(name);
        realm.admin().clients().get(client.getId()).roles().create(role);
        RoleRepresentation created = realm.admin().clients().get(client.getId()).roles().get(name).toRepresentation();
        realm.cleanup().add(r -> r.clients().get(client.getId()).roles().deleteRole(name));
        return created;
    }

    private int bodylessRoleMappingDelete(String userId, String... roleMappingPath) {
        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true)) {
            WebTarget target = httpClient.target(keycloakUrls.getBaseUrl().toString())
                    .path("admin").path("realms").path(realm.getName())
                    .path("users").path(userId).path("role-mappings")
                    .register(new BearerAuthFilter(realmAdminClient.tokenManager()));
            for (String segment : roleMappingPath) {
                target = target.path(segment);
            }
            try (Response response = target.request(MediaType.APPLICATION_JSON).delete()) {
                return response.getStatus();
            }
        }
    }

    @Test
    public void testUiExtGroupRoleMappingDeleteRespectsPerRolePermission() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        GroupRepresentation group = createGroup("testGroup");

        RoleRepresentation allowedRole = new RoleRepresentation();
        allowedRole.setName("allowedRole");
        realm.admin().roles().create(allowedRole);
        allowedRole = realm.admin().roles().get("allowedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("allowedRole").remove());

        RoleRepresentation restrictedRole = new RoleRepresentation();
        restrictedRole.setName("restrictedRole");
        realm.admin().roles().create(restrictedRole);
        restrictedRole = realm.admin().roles().get("restrictedRole").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("restrictedRole").remove());

        // assign both roles to the group (as realm admin)
        realm.admin().groups().group(group.getId()).roles().realmLevel().add(List.of(allowedRole, restrictedRole));

        // grant myadmin group-level MANAGE_MEMBERSHIP and role-level MAP_ROLE only for allowedRole
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createGroupPermission(group, Set.of(MANAGE_MEMBERSHIP), policy);
        createPermission(adminPermissionsClient, allowedRole.getId(), rolesType, Set.of(MAP_ROLE), policy);

        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true)) {
            WebTarget target = httpClient.target(keycloakUrls.getBaseUrl().toString())
                    .path("admin").path("realms").path(realm.getName())
                    .path("ui-ext").path("role-mapping-delete").path("groups").path(group.getId())
                    .register(new BearerAuthFilter(realmAdminClient.tokenManager()));

            // deleting restrictedRole should be forbidden
            Response response = target.request(MediaType.APPLICATION_JSON)
                    .post(Entity.json(List.of(new RoleDeleteRequest(restrictedRole.getId(), restrictedRole.getName(), null))));
            assertThat(response.getStatus(), equalTo(Response.Status.FORBIDDEN.getStatusCode()));

            // deleting allowedRole should succeed
            response = target.request(MediaType.APPLICATION_JSON)
                    .post(Entity.json(List.of(new RoleDeleteRequest(allowedRole.getId(), allowedRole.getName(), null))));
            assertThat(response.getStatus(), equalTo(Response.Status.NO_CONTENT.getStatusCode()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testUiExtAvailableRolesRespectClientVisibility(boolean hasQueryRoles) {
        String visibleClient = ApiUtil.getCreatedId(realm.admin().clients().create(ClientBuilder.create().clientId("visible-mapping-client").build()));
        String hiddenClient = ApiUtil.getCreatedId(realm.admin().clients().create(ClientBuilder.create().clientId("hidden-mapping-client").build()));
        realm.admin().clients().get(visibleClient).roles().create(new RoleRepresentation("picker-visible", null, false));
        realm.admin().clients().get(hiddenClient).roles().create(new RoleRepresentation("picker-hidden", null, false));

        String adminId = realm.admin().users().search("myadmin").get(0).getId();
        if (!hasQueryRoles) {
            String managementId = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
            var management = realm.admin().clients().get(managementId);
            List<RoleRepresentation> queryRoles = List.of(AdminRoles.QUERY_CLIENTS, AdminRoles.QUERY_GROUPS, AdminRoles.QUERY_USERS).stream()
                    .map(role -> management.roles().get(role).toRepresentation()).toList();
            realm.admin().users().get(adminId).roles().clientLevel(managementId).remove(queryRoles);
        }

        UserPolicyRepresentation allow = createUserPolicy(realm, adminPermissionsClient, "Allow mapping", adminId);
        String targetUserId = createUser("role-mapping-target").getId();
        createPermission(adminPermissionsClient, targetUserId, AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(VIEW, MAP_ROLES), allow);
        createAllPermission(adminPermissionsClient, AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, allow, Set.of(MAP_ROLES));
        createPermission(adminPermissionsClient, visibleClient, AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(VIEW), allow);

        assertThrows(ForbiddenException.class,
                () -> realmAdminClient.realm(realm.getName()).clients().get(hiddenClient).toRepresentation());

        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true);
                Response response = httpClient.target(keycloakUrls.getBaseUrl().toString())
                        .path("admin").path("realms").path(realm.getName()).path("ui-ext").path("available-roles").path("users").path(targetUserId)
                        .queryParam("search", "picker-")
                        .register(new BearerAuthFilter(realmAdminClient.tokenManager()))
                        .request(MediaType.APPLICATION_JSON).get()) {
            assertThat(response.getStatus(), equalTo(Response.Status.OK.getStatusCode()));
            List<Map<String, String>> roles = response.readEntity(new GenericType<>() {});
            assertThat(roles.stream().map(role -> role.get("role")).toList(), equalTo(List.of("picker-visible")));
        }
    }

    @Test
    public void testUiExtEndpointsFilterHiddenCompositeRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserRepresentation targetUser = createUser("targetUser");

        ClientRepresentation visibleClient = new ClientRepresentation();
        visibleClient.setClientId("visible-client");
        try (Response response = realm.admin().clients().create(visibleClient)) {
            visibleClient.setId(ApiUtil.getCreatedId(response));
        }

        ClientRepresentation secretClient = new ClientRepresentation();
        secretClient.setClientId("secret-client");
        try (Response response = realm.admin().clients().create(secretClient)) {
            secretClient.setId(ApiUtil.getCreatedId(response));
        }

        RoleRepresentation visibleChild = new RoleRepresentation();
        visibleChild.setName("VISIBLE_CHILD");
        realm.admin().clients().get(visibleClient.getId()).roles().create(visibleChild);
        visibleChild = realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_CHILD").toRepresentation();

        RoleRepresentation secretChild = new RoleRepresentation();
        secretChild.setName("SECRET_CHILD");
        realm.admin().clients().get(secretClient.getId()).roles().create(secretChild);
        secretChild = realm.admin().clients().get(secretClient.getId()).roles().get("SECRET_CHILD").toRepresentation();

        RoleRepresentation visibleParent = new RoleRepresentation();
        visibleParent.setName("VISIBLE_PARENT");
        realm.admin().clients().get(visibleClient.getId()).roles().create(visibleParent);
        visibleParent = realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT").toRepresentation();
        realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT").addComposites(List.of(visibleChild, secretChild));

        realm.admin().users().get(targetUser.getId()).roles().clientLevel(visibleClient.getId()).add(List.of(visibleParent));
        realm.admin().users().get(targetUser.getId()).roles().clientLevel(secretClient.getId()).add(List.of(secretChild));

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, visibleClient.getId(), AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(VIEW), policy);
        createPermission(adminPermissionsClient, targetUser.getId(), AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(VIEW), policy);

        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true)) {
            String baseUiExtPath = keycloakUrls.getBaseUrl().toString();
            BearerAuthFilter bearerAuth = new BearerAuthFilter(realmAdminClient.tokenManager());

            // RoleCompositeResource: GET /ui-ext/role-mappings/roles/{id}
            String body = getUiExtEndpoint(httpClient, baseUiExtPath, realm.getName(),
                    "role-mappings/roles/" + visibleParent.getId(), bearerAuth);
            assertThat("Visible child role should be present", body, containsString("VISIBLE_CHILD"));
            assertThat("Secret child role should be filtered out", body, not(containsString("SECRET_CHILD")));
            assertThat("Secret client should not be disclosed", body, not(containsString("secret-client")));

            // EffectiveRoleMappingResource: GET /ui-ext/effective-roles/users/{id}
            body = getUiExtEndpoint(httpClient, baseUiExtPath, realm.getName(),
                    "effective-roles/users/" + targetUser.getId(), bearerAuth);
            assertThat("Visible child role should be present", body, containsString("VISIBLE_CHILD"));
            assertThat("Secret child role should be filtered out", body, not(containsString("SECRET_CHILD")));
            assertThat("Secret client should not be disclosed", body, not(containsString("secret-client")));

            // AllEffectiveRoleMappingResource: GET /ui-ext/effective-roles-all/roles/{id}
            body = getUiExtEndpoint(httpClient, baseUiExtPath, realm.getName(),
                    "effective-roles-all/roles/" + visibleParent.getId(), bearerAuth);
            assertThat("Visible parent role should be present", body, containsString("VISIBLE_PARENT"));
            assertThat("Visible child role should be present", body, containsString("VISIBLE_CHILD"));
            assertThat("Secret child role should be filtered out", body, not(containsString("SECRET_CHILD")));
            assertThat("Secret client should not be disclosed", body, not(containsString("secret-client")));

            // AllEffectiveRoleMappingResource: GET /ui-ext/effective-roles-all/users/{id}
            body = getUiExtEndpoint(httpClient, baseUiExtPath, realm.getName(),
                    "effective-roles-all/users/" + targetUser.getId(), bearerAuth);
            assertThat("Visible child role should be present", body, containsString("VISIBLE_CHILD"));
            assertThat("Directly mapped secret role should be filtered out", body, not(containsString("SECRET_CHILD")));
            assertThat("Secret client should not be disclosed", body, not(containsString("secret-client")));
        }
    }

    @Test
    public void testAdminApiCompositesFilterHiddenClientRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);

        ClientRepresentation visibleClient = new ClientRepresentation();
        visibleClient.setClientId("visible-client");
        try (Response response = realm.admin().clients().create(visibleClient)) {
            visibleClient.setId(ApiUtil.getCreatedId(response));
        }

        ClientRepresentation secretClient = new ClientRepresentation();
        secretClient.setClientId("secret-client");
        try (Response response = realm.admin().clients().create(secretClient)) {
            secretClient.setId(ApiUtil.getCreatedId(response));
        }

        RoleRepresentation visibleChild = new RoleRepresentation();
        visibleChild.setName("VISIBLE_CHILD");
        realm.admin().clients().get(visibleClient.getId()).roles().create(visibleChild);
        visibleChild = realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_CHILD").toRepresentation();

        RoleRepresentation secretChild = new RoleRepresentation();
        secretChild.setName("SECRET_CHILD");
        realm.admin().clients().get(secretClient.getId()).roles().create(secretChild);
        secretChild = realm.admin().clients().get(secretClient.getId()).roles().get("SECRET_CHILD").toRepresentation();

        RoleRepresentation visibleParent = new RoleRepresentation();
        visibleParent.setName("VISIBLE_PARENT");
        realm.admin().clients().get(visibleClient.getId()).roles().create(visibleParent);
        visibleParent = realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT").toRepresentation();
        realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT").addComposites(List.of(visibleChild, secretChild));

        RoleRepresentation realmParent = new RoleRepresentation();
        realmParent.setName("REALM_PARENT");
        realm.admin().roles().create(realmParent);
        realmParent = realm.admin().roles().get("REALM_PARENT").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("REALM_PARENT").remove());
        realm.admin().roles().get("REALM_PARENT").addComposites(List.of(visibleChild, secretChild));

        String realmMgmtId = realm.admin().clients().findByClientId("realm-management").get(0).getId();
        RoleRepresentation manageRealmRole = realm.admin().clients().get(realmMgmtId).roles().get("manage-realm").toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmMgmtId).add(List.of(manageRealmRole));
        realmAdminClient.tokenManager().grantToken();

        UserRepresentation targetUser = createUser("targetUser");
        realm.admin().users().get(targetUser.getId()).roles().clientLevel(visibleClient.getId()).add(List.of(visibleChild));
        realm.admin().users().get(targetUser.getId()).roles().clientLevel(secretClient.getId()).add(List.of(secretChild));

        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, visibleClient.getId(), AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(VIEW), policy);
        createPermission(adminPermissionsClient, targetUser.getId(), AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(VIEW), policy);

        Set<String> roleNames;

        // GET /clients/{clientUuid}/roles/{roleName}/composites
        roleNames = realmAdminClient.realm(realm.getName())
                .clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT").getRoleComposites()
                .stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
        assertThat(roleNames, hasItem("VISIBLE_CHILD"));
        assertThat(roleNames, not(hasItem("SECRET_CHILD")));

        // GET /clients/{clientUuid}/roles/{roleName}/composites/clients/{hiddenClientUuid}
        assertThat(realmAdminClient.realm(realm.getName())
                .clients().get(visibleClient.getId()).roles().get("VISIBLE_PARENT")
                .getClientRoleComposites(secretClient.getId()), empty());

        // GET /roles-by-id/{roleId}/composites
        roleNames = realmAdminClient.realm(realm.getName())
                .rolesById().getRoleComposites(visibleParent.getId())
                .stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
        assertThat(roleNames, hasItem("VISIBLE_CHILD"));
        assertThat(roleNames, not(hasItem("SECRET_CHILD")));

        // GET /roles-by-id/{roleId}/composites/clients/{hiddenClientUuid}
        assertThat(realmAdminClient.realm(realm.getName())
                .rolesById().getClientRoleComposites(visibleParent.getId(), secretClient.getId()), empty());

        // GET /roles/{roleName}/composites
        roleNames = realmAdminClient.realm(realm.getName())
                .roles().get("REALM_PARENT").getRoleComposites()
                .stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
        assertThat(roleNames, hasItem("VISIBLE_CHILD"));
        assertThat(roleNames, not(hasItem("SECRET_CHILD")));

        // GET /users/{userId}/role-mappings — directly mapped roles from hidden clients should be filtered
        MappingsRepresentation mappings = realmAdminClient.realm(realm.getName())
                .users().get(targetUser.getId()).roles().getAll();
        Map<String, ClientMappingsRepresentation> clientMappings = mappings.getClientMappings();
        assertThat("visible-client mapping must be present", clientMappings, not(equalTo(null)));
        Set<String> allClientRoleNames = clientMappings.values().stream()
                .flatMap(m -> m.getMappings().stream())
                .map(RoleRepresentation::getName)
                .collect(Collectors.toSet());
        assertThat(allClientRoleNames, hasItem("VISIBLE_CHILD"));
        assertThat(allClientRoleNames, not(hasItem("SECRET_CHILD")));
        assertThat("secret-client should not appear in client mappings",
                clientMappings.containsKey("secret-client"), equalTo(false));
    }

    /**
     * Regression test for https://github.com/keycloak/keycloak/issues/52399
     *
     * An admin granted VIEW on a specific user (but without view-realm) must not see realm-level
     * role mappings on /role-mappings/realm or /role-mappings/realm/composite, consistently with the
     * combined /role-mappings endpoint.
     */
    @Test
    public void testRealmRoleMappingsFilterHiddenRoles() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);

        RoleRepresentation realmRole = new RoleRepresentation();
        realmRole.setName("SECRET_REALM_ROLE");
        realm.admin().roles().create(realmRole);
        realmRole = realm.admin().roles().get("SECRET_REALM_ROLE").toRepresentation();
        realm.cleanup().add(r -> r.roles().get("SECRET_REALM_ROLE").remove());

        UserRepresentation targetUser = createUser("targetUserRoleFilter");
        realm.admin().users().get(targetUser.getId()).roles().realmLevel().add(List.of(realmRole));

        // Create a client role on a visible client and assign it too (gives the narrow
        // admin something to see, so the user lookup itself is not forbidden)
        ClientRepresentation visibleClient = new ClientRepresentation();
        visibleClient.setClientId("visible-client-realm-test");
        try (Response response = realm.admin().clients().create(visibleClient)) {
            visibleClient.setId(ApiUtil.getCreatedId(response));
            realm.cleanup().add(r -> r.clients().get(visibleClient.getId()).remove());
        }
        RoleRepresentation clientRole = new RoleRepresentation();
        clientRole.setName("VISIBLE_CLIENT_ROLE");
        realm.admin().clients().get(visibleClient.getId()).roles().create(clientRole);
        clientRole = realm.admin().clients().get(visibleClient.getId()).roles().get("VISIBLE_CLIENT_ROLE").toRepresentation();
        realm.admin().users().get(targetUser.getId()).roles().clientLevel(visibleClient.getId()).add(List.of(clientRole));

        // myadmin can view the target user and the visible client, but has no view-realm
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient,
                "Only My Admin Policy (realm role filter)", myadmin.getId());
        createPermission(adminPermissionsClient, targetUser.getId(),
                AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(VIEW), policy);
        createPermission(adminPermissionsClient, visibleClient.getId(),
                AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE, Set.of(VIEW), policy);

        // without view-realm the realm role must be hidden by all three endpoints
        assertThat(listRealmRoleMappings(targetUser.getId()), not(hasItem("SECRET_REALM_ROLE")));
        assertThat(listEffectiveRealmRoleMappings(targetUser.getId()), not(hasItem("SECRET_REALM_ROLE")));
        assertThat(listAllRealmRoleMappings(targetUser.getId()), not(hasItem("SECRET_REALM_ROLE")));

        // grant view-realm so that the realm role becomes visible
        String realmMgmtClientId = realm.admin().clients().findByClientId("realm-management").get(0).getId();
        RoleRepresentation viewRealmRole = realm.admin().clients().get(realmMgmtClientId).roles()
                .get(AdminRoles.VIEW_REALM).toRepresentation();
        realm.admin().users().get(myadmin.getId()).roles().clientLevel(realmMgmtClientId).add(List.of(viewRealmRole));
        realm.cleanup().add(r -> r.users().get(myadmin.getId()).roles().clientLevel(realmMgmtClientId).remove(List.of(viewRealmRole)));
        realmAdminClient.tokenManager().grantToken();

        assertThat(listRealmRoleMappings(targetUser.getId()), hasItem("SECRET_REALM_ROLE"));
        assertThat(listEffectiveRealmRoleMappings(targetUser.getId()), hasItem("SECRET_REALM_ROLE"));
        assertThat(listAllRealmRoleMappings(targetUser.getId()), hasItem("SECRET_REALM_ROLE"));
    }

    private Set<String> listRealmRoleMappings(String userId) {
        return realmAdminClient.realm(realm.getName()).users().get(userId).roles().realmLevel().listAll()
                .stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
    }

    private Set<String> listEffectiveRealmRoleMappings(String userId) {
        return realmAdminClient.realm(realm.getName()).users().get(userId).roles().realmLevel().listEffective()
                .stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
    }

    private Set<String> listAllRealmRoleMappings(String userId) {
        MappingsRepresentation mappings = realmAdminClient.realm(realm.getName()).users().get(userId).roles().getAll();
        return mappings.getRealmMappings() == null
                ? Set.of()
                : mappings.getRealmMappings().stream().map(RoleRepresentation::getName).collect(Collectors.toSet());
    }

    private String getUiExtEndpoint(Client httpClient, String baseUrl, String realmName, String subPath, BearerAuthFilter bearerAuth) {
        WebTarget target = httpClient.target(baseUrl)
                .path("admin").path("realms").path(realmName)
                .path("ui-ext").path(subPath)
                .register(bearerAuth);
        Response response = target.request(MediaType.APPLICATION_JSON).get();
        assertThat(response.getStatus(), equalTo(Response.Status.OK.getStatusCode()));
        return response.readEntity(String.class);
    }
}
