package org.keycloak.tests.admin.client.v2;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.common.Profile;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.services.error.ProblemDetail;
import org.keycloak.services.error.ProblemType;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Authorization tests for Client API V2.
 * <p>
 * These tests verify that the Client API V2 follows the same authorization rules as the Client V1 API.
 * <p>
 * Based on this spike <a href="https://github.com/keycloak/keycloak/issues/45940#issuecomment-3840875460">GitHub Issue #45940</a>
 */
@KeycloakIntegrationTest(config = ClientApiV2AuthorizationTest.AdminV2WithAuthzConfig.class)
public class ClientApiV2AuthorizationTest extends AbstractClientApiV2Test {
    private static final String FGAP_USER_ID = "00000000000000000000";

    @InjectRealm(config = AuthorizationRealmConfig.class)
    ManagedRealm testRealm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "realm-admin",
        client = "test-client",
        ref = "realmAdmin")
    Keycloak realmAdminAdminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "view-clients",
        client = "test-client",
        ref = "viewClients")
    Keycloak viewClientsAdminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "query-clients",
        client = "test-client",
        ref = "queryClients")
    Keycloak queryClientsAdminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "manage-clients",
        client = "test-client",
        ref = "manageClients")
    Keycloak manageClientsAdminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "no-access",
        client = "test-client",
        ref = "noAccess")
    Keycloak noAccessAdminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM,
        user = "fgap-user",
        client = "test-client",
        ref = "fgapUser")
    Keycloak fgapAdminClient;

    @Override
    public String getRealmName() {
        return testRealm.getName();
    }

    /**
     * GET /clients
     * Permissions: auth.clients().requireList() || auth.clients().requireView()
     */
    @Test
    public void listClients() {
        // realm-admin: should be able to list clients (has all permissions)
        try (var response = getClientsApi(realmAdminAdminClient).getClients()) {
            assertThat(response.toList().size(), greaterThan(0));
        }

        // view-clients: should be able to list clients (has requireList via canView)
        try (var response = getClientsApi(viewClientsAdminClient).getClients()) {
            assertThat(response.toList().size(), greaterThan(0));
        }

        // query-clients: should be able to list clients (has requireList via QUERY_CLIENTS role)
        try (var response = getClientsApi(queryClientsAdminClient).getClients()) {
            assertThat(response.toList().size(), equalTo(0));
        }

        // manage-clients: should be able to list clients (has requireList via MANAGE_CLIENTS role)
        try (var response = getClientsApi(manageClientsAdminClient).getClients()) {
            assertThat(response.toList().size(), greaterThan(0));
        }

        // no-access: should get 403 (lacks requireList)
        ForbiddenException ex = assertThrows(
            ForbiddenException.class,
            () -> getClientsApi(noAccessAdminClient).getClients()
        );

        assertForbiddenProblem(ex);
    }

    /**
     * POST /clients
     * Permissions: auth.clients().requireManage() + ClientPolicyEvent.REGISTER
     */
    @Test
    public void createClient() throws Exception {
        // realm-admin: should be able to create clients (has requireManage)
        try (var response = getClientsApi(realmAdminAdminClient).createClient(createClientRep("test-create-admin", "new-role1", "new-role2"))) {
            assertThat(response.getStatus(), is(201));
        }

        // manage-clients: should be able to create clients (has requireManage)
        try (var response = getClientsApi(manageClientsAdminClient).createClient(createClientRep("test-create-manage", "new-role1", "new-role2"))) {
            assertThat(response.getStatus(), is(201));
        }

        var testRep = createClientRep("test-create-view", "new-role1", "new-role2");
        // view-clients: should get 403 (lacks requireManage)
        try (var response = getClientsApi(viewClientsAdminClient).createClient(testRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when creating client without access");
        }

        // query-clients: should get 403 (lacks requireManage)
        try (var response = getClientsApi(queryClientsAdminClient).createClient(testRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when creating client without access");
        }

        // no-access: should get 403 (lacks requireManage)
        try (var response = getClientsApi(noAccessAdminClient).createClient(testRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when creating client without access");
        }
    }

    /**
     * GET /clients/{client}
     * Permissions: auth.clients().requireView(client) + ClientPolicyEvent.VIEW
     */
    @Test
    public void getClient() {
        // view-clients: should be able to get individual client (has requireView)
        String testClientId = "test-client";
        BaseClientRepresentation baseRep = getClientsApi(viewClientsAdminClient).client(testClientId).getClient();
        assertThat(baseRep.getClientId(), is(testClientId));

        // manage-clients: should be able to get individual client (has requireView)
        baseRep = getClientsApi(manageClientsAdminClient).client(testClientId).getClient();
        assertThat(baseRep.getClientId(), is(testClientId));

        // query-clients: should get 403 (can list but not view individual clients)
        ForbiddenException ex = assertThrows(
            ForbiddenException.class,
            () -> getClientsApi(queryClientsAdminClient).client(testClientId).getClient()
        );
        assertForbiddenProblem(ex);

        // no-access: should get 403 (lacks requireView)
        ex = assertThrows(
            ForbiddenException.class,
            () -> getClientsApi(noAccessAdminClient).client(testClientId).getClient()
        );
        assertForbiddenProblem(ex);
    }

    /**
     * GET /clients/{client} - client secret masking for view-only users.
     * View-only users should see masked secrets, matching v1 behavior.
     */
    @Test
    public void getClientSecretMaskedForViewOnly() {
        String testClientId = "test-client";

        // view-clients: should get masked secret, not plaintext
        OIDCClientRepresentation viewRep = (OIDCClientRepresentation) getClientsApi(viewClientsAdminClient).client(testClientId).getClient();
        assertThat(viewRep.getAuth().getSecret(), is("**********"));

        // manage-clients: should get the real secret
        OIDCClientRepresentation manageRep = (OIDCClientRepresentation) getClientsApi(manageClientsAdminClient).client(testClientId).getClient();
        assertThat(manageRep.getAuth().getSecret(), is("test-secret"));
    }

    /**
     * GET /clients/{client} and GET /clients - service account roles are filtered by per-role view permission,
     * consistent with the v1 role-mapping endpoints.
     */
    @Test
    public void serviceAccountRolesFilteredByRoleViewPermission() throws Exception {
        String clientId = "sa-roles-visibility";
        OIDCClientRepresentation rep = createClientRep(clientId, "cr1");
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setSecret("test-sa-secret");
        rep.setAuth(auth);
        rep.setServiceAccountRoles(Set.of("offline_access", "cr1"));
        try (var response = getClientsApi(realmAdminAdminClient).createClient(rep)) {
            assertThat(response.getStatus(), is(201));
        }

        // realm-admin can view the realm role and client role
        OIDCClientRepresentation adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder("offline_access", "cr1"));

        // view-clients can view the client, but cannot view users so service account roles are empty
        OIDCClientRepresentation viewOnly = (OIDCClientRepresentation) getClientApi(viewClientsAdminClient, getRealmName(), clientId).getClient();
        assertThat(viewOnly.getServiceAccountRoles(), is(empty()));

        try (var response = getClientsApi(viewClientsAdminClient).getClients()) {
            OIDCClientRepresentation listed = response.toList().stream()
                    .filter(r -> clientId.equals(r.getClientId()))
                    .map(r -> (OIDCClientRepresentation) r)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(clientId + " not found in list"));
            assertThat(listed.getServiceAccountRoles(), is(empty()));
        }

        // manage-clients cannot map roles on the service account user without map-roles permission:
        // attempting to change roles is rejected with 403 Forbidden
        OIDCClientRepresentation rolePatch = new OIDCClientRepresentation();
        rolePatch.setServiceAccountRoles(Set.of("uma_authorization"));
        assertThrows(ForbiddenException.class, () -> getClientApi(manageClientsAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(rolePatch))));
        rolePatch.setServiceAccountRoles(Set.of("offline_access"));
        assertThrows(ForbiddenException.class, () -> getClientApi(manageClientsAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(rolePatch))));
        assertThat(((OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient()).getServiceAccountRoles(),
                containsInAnyOrder("offline_access", "cr1"));

        // the permissions are required before the names are resolved, so a role that does not exist
        // is reported the same way as one that does and cannot be used to probe for role names
        rolePatch.setServiceAccountRoles(Set.of("does-not-exist"));
        assertThrows(ForbiddenException.class, () -> getClientApi(manageClientsAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(rolePatch))));

        // sending back the roles that manage-clients sees, which are none, is not a change, so the roles that it cannot see are kept
        // and the request does not reveal that there are any
        getClientApi(manageClientsAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream("{\"serviceAccountRoles\":[]}".getBytes(StandardCharsets.UTF_8)));
        assertThat(((OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient()).getServiceAccountRoles(),
                containsInAnyOrder("offline_access", "cr1"));

        // a patch that does not mention the roles leaves existing role mappings in place,
        // so manage-clients can update other attributes without requiring map-roles permission
        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("patched by manage-clients");
        getClientApi(manageClientsAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getDescription(), is("patched by manage-clients"));
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder("offline_access", "cr1"));
    }

    @Test
    public void fgapAdminServiceAccountRolesWithHiddenDefaultRole() throws Exception {
        String clientId = "sa-fgap-hidden-default-role";
        String defaultRoles = "default-roles-" + getRealmName();
        OIDCClientRepresentation rep = createClientRep(clientId, "cr1");
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setSecret("test-sa-secret");
        rep.setAuth(auth);
        // every new service account is granted the realm default role; keep it, as a client created through v1 does
        rep.setServiceAccountRoles(Set.of(defaultRoles));
        try (var response = getClientsApi(realmAdminAdminClient).createClient(rep)) {
            assertThat(response.getStatus(), is(201));
        }

        // fgap-user may view and manage the client and map its roles, and may map roles of users
        createFgapPermissionForClient(clientId, FGAP_USER_ID, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.MAP_ROLES);
        ClientResource adminPermissionClient = AdminApiUtil.findClientByClientId(testRealm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation userPolicy = new UserPolicyRepresentation();
        userPolicy.setName("fgap-user-policy-map-roles");
        userPolicy.setUsers(Set.of(FGAP_USER_ID));
        String userPolicyId;
        try (var response = adminPermissionClient.authorization().policies().user().create(userPolicy)) {
            assertThat(response.getStatus(), is(201));
            userPolicyId = response.readEntity(UserPolicyRepresentation.class).getId();
        }
        ScopePermissionRepresentation mapRoles = new ScopePermissionRepresentation();
        mapRoles.setName("fgap-permission-users-map-roles");
        mapRoles.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        mapRoles.setScopes(Set.of(AdminPermissionsSchema.MAP_ROLES));
        mapRoles.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(mapRoles)) {
            assertThat(response.getStatus(), is(201));
        }

        // fgap-user cannot view the default role
        OIDCClientRepresentation fgapView = (OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId).getClient();
        assertThat(fgapView.getServiceAccountRoles(), is(empty()));

        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setServiceAccountRoles(Set.of("cr1"));

        // fgap-user may view the service account user
        String clientUuid = testRealm.admin().clients().findByClientId(clientId).get(0).getId();
        String serviceAccountUserId = testRealm.admin().clients().get(clientUuid).toRepresentation().getServiceAccountUserId();
        ScopePermissionRepresentation viewServiceAccount = new ScopePermissionRepresentation();
        viewServiceAccount.setName("fgap-permission-view-service-account-" + clientUuid);
        viewServiceAccount.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        viewServiceAccount.setResources(Set.of(serviceAccountUserId));
        viewServiceAccount.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        viewServiceAccount.setPolicies(Set.of(userPolicyId));
        String viewPermissionId;
        try (var response = adminPermissionClient.authorization().permissions().scope().create(viewServiceAccount)) {
            assertThat(response.getStatus(), is(201));
            viewPermissionId = response.readEntity(ScopePermissionRepresentation.class).getId();
        }
        assertThat(((OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId).getClient()).getServiceAccountRoles(), is(empty()));

        // the declared roles replace the roles that fgap-user can see, the role that it cannot see is kept
        OIDCClientRepresentation granted = (OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));
        assertThat(granted.getServiceAccountRoles(), containsInAnyOrder("cr1"));

        OIDCClientRepresentation adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(defaultRoles, "cr1"));

        // a patch that does not mention the roles leaves existing role mappings in place
        OIDCClientRepresentation descPatch = new OIDCClientRepresentation();
        descPatch.setDescription("patched by fgap");
        getClientApi(fgapAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(descPatch)));

        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getDescription(), is("patched by fgap"));
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(defaultRoles, "cr1"));

        // fgap-user may map the default role
        String defaultRoleId = testRealm.admin().roles().get(defaultRoles).toRepresentation().getId();
        ScopePermissionRepresentation mapDefaultRole = new ScopePermissionRepresentation();
        mapDefaultRole.setName("fgap-permission-map-default-role");
        mapDefaultRole.setResourceType(AdminPermissionsSchema.ROLES_RESOURCE_TYPE);
        mapDefaultRole.setResources(Set.of(defaultRoleId));
        mapDefaultRole.setScopes(Set.of(AdminPermissionsSchema.MAP_ROLE));
        mapDefaultRole.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(mapDefaultRole)) {
            assertThat(response.getStatus(), is(201));
        }

        // without permission to view the service account user, no role can be seen, and changing the role mappings is not allowed
        adminPermissionClient.authorization().permissions().scope().findById(viewPermissionId).remove();
        assertThrows(ForbiddenException.class, () -> getClientApi(fgapAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));

        // once fgap-user may both view the service account user and map the default role, the update that removes it is allowed
        try (var response = adminPermissionClient.authorization().permissions().scope().create(viewServiceAccount)) {
            assertThat(response.getStatus(), is(201));
        }

        OIDCClientRepresentation updated = (OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId)
                .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));
        assertThat(updated.getServiceAccountRoles(), containsInAnyOrder("cr1"));

        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder("cr1"));
    }

    /**
     * PUT /clients/{client} - the declared service account roles replace the roles that the admin can see.
     * The roles that the admin cannot see are neither compared with nor removed, and the result does not reveal them.
     */
    @Test
    public void putServiceAccountRolesKeepsHiddenRoles() throws Exception {
        String clientId = "sa-put-hidden-roles";
        // a realm role that is not granted to fgap-user by any other test, as the realm is shared by them
        String hiddenRole = "uma_authorization";
        OIDCClientRepresentation rep = createClientRep(clientId, "cr1", "cr2");
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setSecret("test-sa-secret");
        rep.setAuth(auth);
        rep.setServiceAccountRoles(Set.of(hiddenRole, "cr1"));
        try (var response = getClientsApi(realmAdminAdminClient).createClient(rep)) {
            assertThat(response.getStatus(), is(201));
        }

        // manage-clients sees no roles: sending back what it sees is not a change, so every mapped role is kept
        OIDCClientRepresentation manageRep = (OIDCClientRepresentation) getClientApi(manageClientsAdminClient, getRealmName(), clientId).getClient();
        assertThat(manageRep.getServiceAccountRoles(), is(empty()));
        manageRep.setDescription("put by manage-clients");
        try (var response = getClientApi(manageClientsAdminClient, getRealmName(), clientId).createOrUpdateClient(manageRep)) {
            assertEquals(200, response.getStatus());
        }
        OIDCClientRepresentation adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getDescription(), is("put by manage-clients"));
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(hiddenRole, "cr1"));

        // any other value needs permission on the service account user, which is checked before the names are resolved,
        // so a role that does not exist is reported the same way as one that does
        for (String role : List.of("cr2", "offline_access", "does-not-exist")) {
            manageRep.setServiceAccountRoles(Set.of(role));
            try (var response = getClientApi(manageClientsAdminClient, getRealmName(), clientId).createOrUpdateClient(manageRep)) {
                assertEquals(403, response.getStatus(), "Expected 403 Forbidden when changing the roles of " + role);
            }
        }
        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(hiddenRole, "cr1"));

        // fgap-user may view and manage the client, and view and map the roles of its service account.
        // It is not given permission to map the roles of the client as a whole, only the role that is granted below.
        createFgapPermissionForClient(clientId, FGAP_USER_ID, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE);
        ClientResource adminPermissionClient = AdminApiUtil.findClientByClientId(testRealm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation userPolicy = new UserPolicyRepresentation();
        userPolicy.setName("fgap-user-policy-put-hidden-roles");
        userPolicy.setUsers(Set.of(FGAP_USER_ID));
        String userPolicyId;
        try (var response = adminPermissionClient.authorization().policies().user().create(userPolicy)) {
            assertThat(response.getStatus(), is(201));
            userPolicyId = response.readEntity(UserPolicyRepresentation.class).getId();
        }
        String clientUuid = testRealm.admin().clients().findByClientId(clientId).get(0).getId();
        String serviceAccountUserId = testRealm.admin().clients().get(clientUuid).toRepresentation().getServiceAccountUserId();
        ScopePermissionRepresentation viewServiceAccount = new ScopePermissionRepresentation();
        viewServiceAccount.setName("fgap-permission-view-service-account-" + clientUuid);
        viewServiceAccount.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        viewServiceAccount.setResources(Set.of(serviceAccountUserId));
        viewServiceAccount.setScopes(Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MAP_ROLES));
        viewServiceAccount.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(viewServiceAccount)) {
            assertThat(response.getStatus(), is(201));
        }

        // fgap-user may map cr1, and it sees the client roles as it may view the client, but it does not see the realm role
        String cr1Id = testRealm.admin().clients().get(clientUuid).roles().get("cr1").toRepresentation().getId();
        ScopePermissionRepresentation mapCr1 = new ScopePermissionRepresentation();
        mapCr1.setName("fgap-permission-map-cr1-" + clientUuid);
        mapCr1.setResourceType(AdminPermissionsSchema.ROLES_RESOURCE_TYPE);
        mapCr1.setResources(Set.of(cr1Id));
        mapCr1.setScopes(Set.of(AdminPermissionsSchema.MAP_ROLE));
        mapCr1.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(mapCr1)) {
            assertThat(response.getStatus(), is(201));
        }
        OIDCClientRepresentation fgapRep = (OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId).getClient();
        assertThat(fgapRep.getServiceAccountRoles(), containsInAnyOrder("cr1"));

        // a document that is the same as what it sees is not a change
        try (var response = getClientApi(fgapAdminClient, getRealmName(), clientId).createOrUpdateClient(fgapRep)) {
            assertEquals(200, response.getStatus());
        }
        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(hiddenRole, "cr1"));

        // removing the role that it sees keeps the one that it does not see
        fgapRep.setServiceAccountRoles(Set.of());
        try (var response = getClientApi(fgapAdminClient, getRealmName(), clientId).createOrUpdateClient(fgapRep)) {
            assertEquals(200, response.getStatus());
            assertThat(response.readEntity(OIDCClientRepresentation.class).getServiceAccountRoles(), is(empty()));
        }
        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(hiddenRole));

        // a role that it cannot map is rejected with 403, and a role that does not exist is reported to it as invalid,
        // as it is allowed to map the roles of this service account
        fgapRep.setServiceAccountRoles(Set.of("cr2"));
        try (var response = getClientApi(fgapAdminClient, getRealmName(), clientId).createOrUpdateClient(fgapRep)) {
            assertEquals(403, response.getStatus());
        }
        fgapRep.setServiceAccountRoles(Set.of("does-not-exist"));
        try (var response = getClientApi(fgapAdminClient, getRealmName(), clientId).createOrUpdateClient(fgapRep)) {
            assertEquals(400, response.getStatus());
        }
        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder(hiddenRole));

        // an admin that sees every role replaces all of them
        adminView.setServiceAccountRoles(Set.of("cr2"));
        try (var response = getClientApi(realmAdminAdminClient, getRealmName(), clientId).createOrUpdateClient(adminView)) {
            assertEquals(200, response.getStatus());
        }
        adminView = (OIDCClientRepresentation) getClientApi(realmAdminAdminClient, getRealmName(), clientId).getClient();
        assertThat(adminView.getServiceAccountRoles(), containsInAnyOrder("cr2"));
    }

    /**
     * GET /clients/{client} and GET /clients - an admin that can view the service account user, but only some of the
     * assigned roles, sees only those roles.
     */
    @Test
    public void fgapAdminServiceAccountRolesPartiallyVisible() throws Exception {
        String clientId = "sa-fgap-partial-roles";
        OIDCClientRepresentation rep = createClientRep(clientId, "cr1");
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setSecret("test-sa-secret");
        rep.setAuth(auth);
        rep.setServiceAccountRoles(Set.of("offline_access", "cr1"));
        try (var response = getClientsApi(realmAdminAdminClient).createClient(rep)) {
            assertThat(response.getStatus(), is(201));
        }

        // fgap-user may view the client, so it can view the client role, but not the realm role
        createFgapPermissionForClient(clientId, FGAP_USER_ID, AdminPermissionsSchema.VIEW);

        // fgap-user may also view the service account user
        String clientUuid = testRealm.admin().clients().findByClientId(clientId).get(0).getId();
        String serviceAccountUserId = testRealm.admin().clients().get(clientUuid).toRepresentation().getServiceAccountUserId();
        ClientResource adminPermissionClient = AdminApiUtil.findClientByClientId(testRealm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation userPolicy = new UserPolicyRepresentation();
        userPolicy.setName("fgap-user-policy-partial-roles");
        userPolicy.setUsers(Set.of(FGAP_USER_ID));
        String userPolicyId;
        try (var response = adminPermissionClient.authorization().policies().user().create(userPolicy)) {
            assertThat(response.getStatus(), is(201));
            userPolicyId = response.readEntity(UserPolicyRepresentation.class).getId();
        }
        ScopePermissionRepresentation viewServiceAccount = new ScopePermissionRepresentation();
        viewServiceAccount.setName("fgap-permission-view-service-account-" + clientUuid);
        viewServiceAccount.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        viewServiceAccount.setResources(Set.of(serviceAccountUserId));
        viewServiceAccount.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        viewServiceAccount.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(viewServiceAccount)) {
            assertThat(response.getStatus(), is(201));
        }

        // only the roles that can be viewed are returned, for both the individual client and the list
        assertThat(getFgapUserServiceAccountRoles(clientId), containsInAnyOrder("cr1"));
        assertThat(getFgapUserListedServiceAccountRoles(clientId), containsInAnyOrder("cr1"));

        // once fgap-user may map the realm role it can see it as well
        String offlineAccessId = testRealm.admin().roles().get("offline_access").toRepresentation().getId();
        ScopePermissionRepresentation mapRole = new ScopePermissionRepresentation();
        mapRole.setName("fgap-permission-map-offline-access-" + clientUuid);
        mapRole.setResourceType(AdminPermissionsSchema.ROLES_RESOURCE_TYPE);
        mapRole.setResources(Set.of(offlineAccessId));
        mapRole.setScopes(Set.of(AdminPermissionsSchema.MAP_ROLE));
        mapRole.setPolicies(Set.of(userPolicyId));
        try (var response = adminPermissionClient.authorization().permissions().scope().create(mapRole)) {
            assertThat(response.getStatus(), is(201));
        }

        assertThat(getFgapUserServiceAccountRoles(clientId), containsInAnyOrder("offline_access", "cr1"));
        assertThat(getFgapUserListedServiceAccountRoles(clientId), containsInAnyOrder("offline_access", "cr1"));
    }

    private Set<String> getFgapUserServiceAccountRoles(String clientId) {
        return ((OIDCClientRepresentation) getClientApi(fgapAdminClient, getRealmName(), clientId).getClient()).getServiceAccountRoles();
    }

    private Set<String> getFgapUserListedServiceAccountRoles(String clientId) {
        try (var response = getClientsApi(fgapAdminClient).getClients()) {
            return response.toList().stream()
                    .filter(r -> clientId.equals(r.getClientId()))
                    .map(r -> (OIDCClientRepresentation) r)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(clientId + " not found in list"))
                    .getServiceAccountRoles();
        }
    }

    /**
     * GET /clients - client secret masking for view-only users.
     */
    @Test
    public void getClientListSecretMaskedForViewOnly() {
        // view-clients: list should have masked secrets
        try (var response = getClientsApi(viewClientsAdminClient).getClients()) {
            var viewClients = response.toList();
            assertThat(viewClients.size(), greaterThan(0));

            OIDCClientRepresentation testClient = viewClients.stream()
                    .filter(r -> r instanceof OIDCClientRepresentation)
                    .map(r -> (OIDCClientRepresentation) r)
                    .filter(r -> "test-client".equals(r.getClientId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("test-client not found in list"));

            assertThat(testClient.getAuth().getSecret(), is("**********"));
        }

        // manage-clients: list should have the real secret
        try (var manageResponse = getClientsApi(manageClientsAdminClient).getClients()) {
            var manageClients = manageResponse.toList();
            OIDCClientRepresentation testClientManaged = manageClients.stream()
                    .filter(r -> r instanceof OIDCClientRepresentation)
                    .map(r -> (OIDCClientRepresentation) r)
                    .filter(r -> "test-client".equals(r.getClientId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("test-client not found in list"));

            assertThat(testClientManaged.getAuth().getSecret(), is("test-secret"));
        }
    }

    /**
     * GET /clients/{client} (client == null)
     * Permissions: if auth.clients().canList() return 404, else return 403
     */
    @Test
    public void getNonExistentClient() {
        String nonExistentClientId = "non-existent-client";

        // view-clients: should get 404 (has canList, client doesn't exist)
        assertThrows(NotFoundException.class,
            () -> getClientsApi(viewClientsAdminClient).client(nonExistentClientId).getClient());

        // manage-clients: should get 404 (has canList, client doesn't exist)
        assertThrows(NotFoundException.class,
            () -> getClientsApi(manageClientsAdminClient).client(nonExistentClientId).getClient());

        // query-clients: should get 404 (has canList, client doesn't exist)
        assertThrows(NotFoundException.class,
            () -> getClientsApi(queryClientsAdminClient).client(nonExistentClientId).getClient());

        // no-access: should get 403 (lacks canList, prevents ID phishing)
        ForbiddenException ex = assertThrows(ForbiddenException.class,
            () -> getClientsApi(noAccessAdminClient).client(nonExistentClientId).getClient());
        assertForbiddenProblem(ex);
    }

    /**
     * PUT /clients/{client}
     * Permissions: auth.clients().requireConfigure(client) + ClientPolicyEvent.UPDATE + ClientPolicyEvent.UPDATED
     */
    @Test
    public void updateClient() throws Exception {
        // realm-admin: should be able to update clients (has requireConfigure)
        createTestClient("test-update-admin");
        BaseClientRepresentation updateRep = createClientRep("test-update-admin", "role123", "my-role");
        try (var response = getClientApi(realmAdminAdminClient, getRealmName(), "test-update-admin").createOrUpdateClient(updateRep)) {
            assertThat(response.getStatus(), is(200));
            OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
            assertThat(client.getClientId(), is("test-update-admin"));
            assertThat(client.getRoles(), containsInAnyOrder("role123", "my-role"));
        }

        // manage-clients: should be able to update clients (has requireConfigure)
        createTestClient("test-update-manage");
        updateRep = createClientRep("test-update-manage", "role123", "my-role");
        try (var response = getClientApi(manageClientsAdminClient, getRealmName(), "test-update-manage").createOrUpdateClient(updateRep)) {
            assertThat(response.getStatus(), is(200));
            OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
            assertThat(client.getClientId(), is("test-update-manage"));
            assertThat(client.getRoles(), containsInAnyOrder("role123", "my-role"));
        }

        // view-clients: should get 403 (lacks requireConfigure)
        createTestClient("test-update-view");
        BaseClientRepresentation viewRep = createClientRep("test-update-view", "role123", "my-role");
        try (var response = getClientApi(viewClientsAdminClient, getRealmName(), "test-update-view").createOrUpdateClient(viewRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when updating client without access");
        }

        // query-clients: should get 403 (lacks requireConfigure)
        try (var response = getClientApi(queryClientsAdminClient, getRealmName(), "test-update-view").createOrUpdateClient(viewRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when updating client without access");
        }
        
        try (var response = getClientApi(noAccessAdminClient, getRealmName(), "test-update-view").createOrUpdateClient(viewRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when updating client without access");
        }
        
        // having a mismatched or non-existing client id should not change the response code
        try (var response = getClientApi(noAccessAdminClient, getRealmName(), "does not exist").createOrUpdateClient(viewRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when updating client without access");
        }
        viewRep.setClientId("does not exist");
        try (var response = getClientApi(noAccessAdminClient, getRealmName(), "test-update-view").createOrUpdateClient(viewRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden when updating client without access");
        }
    }

    /**
     * PATCH /clients/{client}
     * Permissions: auth.clients().requireConfigure(client) + ClientPolicyEvent.UPDATE + ClientPolicyEvent.UPDATED
     */
    @Test
    public void patchClient() throws Exception {
        // realm-admin: should be able to patch clients (has requireConfigure)
        createTestClient("test-patch-admin");
        final OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("Patched");
        getClientApi(realmAdminAdminClient, getRealmName(), "test-patch-admin").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        // view-clients: should get 403 (lacks requireConfigure)
        createTestClient("test-patch-view");
        assertThrows(ForbiddenException.class,
            () -> getClientApi(viewClientsAdminClient, getRealmName(), "test-patch-view").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));

        // query-clients: should get 403 (lacks requireConfigure)
        assertThrows(ForbiddenException.class,
            () -> getClientApi(queryClientsAdminClient, getRealmName(), "test-patch-view").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));

        // manage-clients: should be able to patch clients (has manage-clients)
        getClientApi(manageClientsAdminClient, getRealmName(), "test-patch-view").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        // does not exist
        // no-access: not existing - should get 403 (lacks canList, prevents ID phishing)
        final OIDCClientRepresentation noAccessPatch = new OIDCClientRepresentation();
        noAccessPatch.setDescription("Patched-non-existing");
        assertThrows(ForbiddenException.class,
            () -> getClientApi(noAccessAdminClient, getRealmName(), "does-not-exist").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(noAccessPatch))));

        // query-clients: not existing - should get 404
        assertThrows(NotFoundException.class,
            () -> getClientApi(queryClientsAdminClient, getRealmName(), "does-not-exist").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(noAccessPatch))));

        // view-clients: not existing - should get 404
        assertThrows(NotFoundException.class,
            () -> getClientApi(viewClientsAdminClient, getRealmName(), "does-not-exist").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(noAccessPatch))));
        
        // manage should see 404
        assertThrows(NotFoundException.class,
            () -> getClientApi(manageClientsAdminClient, getRealmName(), "does-not-exist").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(noAccessPatch))));
    }

    /**
     * DELETE /clients/{client}
     * Permissions: auth.clients().requireManage(client) + !isAdminPermissionClient + ClientPolicyEvent.UNREGISTER
     */
    @Test
    public void deleteClient() throws Exception {
        // realm-admin: should be able to delete clients (has requireManage)
        createTestClient("test-delete-admin");
        try (var response = getClientApi(realmAdminAdminClient, getRealmName(), "test-delete-admin").deleteClient()) {
            assertEquals(204, response.getStatus());
        }

        // manage-clients: should be able to delete clients (has requireManage)
        createTestClient("test-delete-manage");
        try (var response = getClientApi(manageClientsAdminClient, getRealmName(), "test-delete-manage").deleteClient()) {
            assertEquals(204, response.getStatus());
        }

        // view-clients: should get 403 (lacks requireManage)
        createTestClient("test-delete-view");
        try (var response = getClientApi(viewClientsAdminClient, getRealmName(), "test-delete-view").deleteClient()) {
            assertEquals(403, response.getStatus());
        }

        // query-clients: should get 403 (lacks requireManage)
        try (var response = getClientApi(queryClientsAdminClient, getRealmName(), "test-delete-view").deleteClient()) {
            assertEquals(403, response.getStatus());
        }

        // no-access: should get 403 (lacks requireManage)
        try (var response = getClientApi(noAccessAdminClient, getRealmName(), "test-delete-view").deleteClient()) {
            assertEquals(403, response.getStatus());
        }

        // no-access: not existing - should get 403 (lacks canList, prevents ID phishing)
        try (var response = getClientApi(noAccessAdminClient, getRealmName(), "does-not-exist").deleteClient()) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden");
        }

        // query-clients: not existing - should get 404
        try (var response = getClientApi(queryClientsAdminClient, getRealmName(), "does-not-exist").deleteClient()) {
            assertEquals(404, response.getStatus());
        }

        // view-clients: not existing - should get 404
        try (var response = getClientApi(viewClientsAdminClient, getRealmName(), "does-not-exist").deleteClient()) {
            assertEquals(404, response.getStatus());
        }

        // manage-clients: not existing - should get 404
        try (var response = getClientApi(manageClientsAdminClient, getRealmName(), "does-not-exist").deleteClient()) {
            assertEquals(404, response.getStatus());
        }
    }

    /**
     * DELETE /clients/{client} - Admin Permissions Client
     * Should not allow deletion of the admin permissions client (used for FGAP)
     */
    @Test
    public void cannotDeleteAdminPermissionsClient() {
        var adminPermissionsClientRep = Optional.ofNullable(testRealm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID))
            .filter(f -> !f.isEmpty())
            .map(f -> f.get(0))
            .orElseThrow(() -> new AssertionError("Cannot find admin permissions client"));

        // the client is internal, so the request is rejected by the permission check the same way it is for realm-management
        try (var response = getClientApi(realmAdminAdminClient, getRealmName(), adminPermissionsClientRep.getClientId()).deleteClient()) {
            assertThat(response.getStatus(), is(403));
        }

        // Verify the client still exists (was not deleted)
        BaseClientRepresentation rep = getClientApi(realmAdminAdminClient, getRealmName(), adminPermissionsClientRep.getClientId()).getClient();
        assertThat(rep.getClientId(), is(adminPermissionsClientRep.getClientId()));
    }

    /**
     * GET /admin/realms/{realm}
     * Permissions: if realm == null return 404, if !isAdministrationRealm && !auth.realm.equals(realm) return 403
     */
    @Test
    public void getRealmAdmin() {
        // should successfully access own realm (200 OK)
        assertThat(realmAdminAdminClient.realm(getRealmName()).toRepresentation().getRealm(), is(getRealmName()));

        // Test accessing non-existent realm - should return 404
        assertThrows(NotFoundException.class,
            () -> realmAdminAdminClient.realm("non-existent-realm").toRepresentation());

        // When accessing a different realm from a non-administration realm, should return 403
        // Note: This test validates that when authenticated to 'authztest' realm (which is not an admin realm),
        // trying to access another realm's admin resource should be forbidden
        assertThrows(ForbiddenException.class,
            () -> realmAdminAdminClient.realm("master").toRepresentation());
    }

    @Test
    public void fgapGetClient() throws Exception {
        createTestClient("fgap-view-test");

        // BEFORE permission: fgap-user cannot view fgap-view-test (403)
        assertThrows(ForbiddenException.class,
            () -> getClientApi(fgapAdminClient, getRealmName(), "fgap-view-test").getClient());

        // Create FGAP permission for fgap-view-test
        createFgapPermissionForClient("fgap-view-test");

        // AFTER permission: fgap-user CAN view fgap-view-test (200)
        BaseClientRepresentation rep = getClientApi(fgapAdminClient, getRealmName(), "fgap-view-test").getClient();
        assertThat(rep.getClientId(), is("fgap-view-test"));

        // fgap-user CANNOT view fgap-denied-client (no permission granted) (403)
        assertThrows(ForbiddenException.class,
            () -> getClientApi(fgapAdminClient, getRealmName(), "fgap-denied-client").getClient());
    }

    @Test
    public void fgapUpdateClient() throws Exception {
        createTestClient("fgap-update-test");
        BaseClientRepresentation updateRep = createClientRep("fgap-update-test", "updated-role");

        // BEFORE permission: fgap-user cannot update fgap-update-test (403)
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-update-test").createOrUpdateClient(updateRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden before permission is granted");
            assertForbiddenProblem(response);
        }

        // Create FGAP permission for fgap-update-test
        createFgapPermissionForClient("fgap-update-test");

        // AFTER permission: fgap-user CAN update fgap-update-test (200)
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-update-test").createOrUpdateClient(updateRep)) {
            assertThat(response.getStatus(), is(200));
        }

        // fgap-user CANNOT update fgap-denied-client (no permission granted) (403)
        BaseClientRepresentation deniedRep = createClientRep("fgap-denied-client", "updated-role");
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-denied-client").createOrUpdateClient(deniedRep)) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden for denied client");
            assertForbiddenProblem(response);
        }
    }

    @Test
    public void fgapPatchClient() throws Exception {
        createTestClient("fgap-patch-test");
        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("Patched by FGAP user");

        // BEFORE permission: fgap-user cannot patch fgap-patch-test (403)
        assertThrows(ForbiddenException.class,
            () -> getClientApi(fgapAdminClient, getRealmName(), "fgap-patch-test").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));

        // Create FGAP permission for fgap-patch-test
        createFgapPermissionForClient("fgap-patch-test");

        // AFTER permission: fgap-user CAN patch fgap-patch-test (200)
        getClientApi(fgapAdminClient, getRealmName(), "fgap-patch-test").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        // fgap-user CANNOT patch fgap-denied-client (no permission granted) (403)
        patch.setDescription("Should not be patched");
        assertThrows(ForbiddenException.class,
            () -> getClientApi(fgapAdminClient, getRealmName(), "fgap-denied-client").patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch))));
    }

    @Test
    public void fgapDeleteClient() throws Exception {
        createTestClient("fgap-delete-test");

        // BEFORE permission: fgap-user cannot delete fgap-delete-test (403)
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-delete-test").deleteClient()) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden before permission is granted");
            assertForbiddenProblem(response);
        }

        // Create FGAP permission for fgap-delete-test
        createFgapPermissionForClient("fgap-delete-test");

        // AFTER permission: fgap-user CAN delete fgap-delete-test (204)
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-delete-test").deleteClient()) {
            assertThat(response.getStatus(), is(204));
        }

        // fgap-user CANNOT delete fgap-denied-client (no permission granted) (403)
        try (var response = getClientApi(fgapAdminClient, getRealmName(), "fgap-denied-client").deleteClient()) {
            assertEquals(403, response.getStatus(), "Expected 403 Forbidden for denied client");
            assertForbiddenProblem(response);
        }
    }

    private static void assertForbiddenProblem(ForbiddenException exception) {
        assertForbiddenProblem(exception.getResponse());
    }

    private static void assertForbiddenProblem(Response response) {
        ProblemDetail problem = response.readEntity(ProblemDetail.class);
        assertEquals(ProblemType.FORBIDDEN.getType(), problem.type());
        assertEquals(403, problem.status());
    }

    private OIDCClientRepresentation createClientRep(String clientId, String... roles) {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(clientId);
        rep.setEnabled(true);
        rep.setRoles(new HashSet<>(List.of(roles)));
        return rep;
    }

    private void createTestClient(String clientId) {
        try (var response = getClientsApi(realmAdminAdminClient).createClient(createClientRep(clientId, "test-role1", "test-role2"))) {
            assertThat(response.getStatus(), is(201));
        }
    }

    private void createFgapPermissionForClient(String clientId) throws Exception {
        createFgapPermissionForClient(clientId, FGAP_USER_ID, AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW);
    }

    /**
     * Creates a fine-grained permission for a specific client.
     * This grants MANAGE and VIEW scopes for the specified client.
     */
    private void createFgapPermissionForClient(String clientId, String userId, String... scopes) throws Exception {
        var clientUuid = Optional.ofNullable(testRealm.admin().clients().findByClientId(clientId))
                .filter(f -> !f.isEmpty())
                .map(f -> f.get(0))
                .map(ClientRepresentation::getId)
                .orElseThrow(() -> new AssertionError("Cannot find client"));

        // Create user policy for fgap-user
        UserPolicyRepresentation userPolicy = new UserPolicyRepresentation();
        userPolicy.setName("fgap-user-policy-" + clientUuid);
        userPolicy.setUsers(Set.of(userId));
        userPolicy.setLogic(Logic.POSITIVE);

        String userPolicyId;
        ClientResource adminPermissionClient = AdminApiUtil.findClientByClientId(testRealm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);

        try (var response = adminPermissionClient.authorization().policies().user().create(userPolicy)) {
            assertThat(response.getStatusInfo().getStatusCode(), is(201));
            userPolicyId = response.readEntity(UserPolicyRepresentation.class).getId();
        }

        // Create scope permission for the specific client
        ScopePermissionRepresentation scopePermission = new ScopePermissionRepresentation();
        scopePermission.setName("fgap-permission-" + clientUuid);
        scopePermission.setResourceType(AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE);
        scopePermission.setResources(Set.of(clientUuid));
        scopePermission.setScopes(Set.of(scopes));
        scopePermission.setPolicies(Set.of(userPolicyId));
        scopePermission.setLogic(Logic.POSITIVE);

        try (var response = adminPermissionClient.authorization().permissions().scope().create(scopePermission)) {
            assertThat(response.getStatusInfo().getStatusCode(), is(201));
        }
    }

    public static class AdminV2WithAuthzConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.CLIENT_ADMIN_API_V2);
        }
    }

    public static class AuthorizationRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("authztest");
            realm.adminPermissionsEnabled(true);
            realm.clients(ClientBuilder.create("test-client").secret("test-secret").directAccessGrantsEnabled(true));

            // Role: realm-admin
            realm.users(UserBuilder.create("realm-admin")
                    .name("Realm", "Admin")
                    .email("realmadmin@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.REALM_ADMIN));

            // Role: view-clients
            realm.users(UserBuilder.create("view-clients")
                    .name("View", "Clients")
                    .email("viewclients@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.VIEW_CLIENTS));

            // Role: manage-clients
            realm.users(UserBuilder.create("manage-clients")
                    .name("Manage", "Clients")
                    .email("manageclients@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.MANAGE_CLIENTS));

            // Role: query-clients
            realm.users(UserBuilder.create("query-clients")
                    .name("Query", "Clients")
                    .email("queryclients@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.QUERY_CLIENTS));

            // NO role
            realm.users(UserBuilder.create("no-access")
                    .name("No", "Access")
                    .email("noaccess@localhost")
                    .emailVerified(true)
                    .password("password"));

            // Role: manage-realm
            realm.users(UserBuilder.create("manage-realm")
                    .name("Manage", "Realm")
                    .email("managerealm@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.MANAGE_REALM));

            // FGAP v2
            // fgap-user has QUERY_CLIENTS role but will be granted fine-grained permissions for specific clients
            realm.users(UserBuilder.create("fgap-user")
                    .id(FGAP_USER_ID)
                    .name("FGAP", "User")
                    .email("fgapuser@localhost")
                    .emailVerified(true)
                    .password("password")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.QUERY_CLIENTS));

            realm.clients(ClientBuilder.create("fgap-denied-client").enabled(true));

            return realm;
        }
    }
}
