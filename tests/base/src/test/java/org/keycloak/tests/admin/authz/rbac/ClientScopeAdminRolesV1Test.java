package org.keycloak.tests.admin.authz.rbac;

import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.RoleMappingResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.RoleBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.admin.authz.fgap.KeycloakAdminPermissionsV1ServerConfig;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the administrative role checks applied when mapping roles to client scopes with FGAP v1.
 */
@KeycloakIntegrationTest(config = KeycloakAdminPermissionsV1ServerConfig.class)
public class ClientScopeAdminRolesV1Test extends AbstractAdminRBACTest {

    private static final String REALM_NAME = "test-realm";
    private static final String ADMIN_NAME = "client-admin";

    @Test
    public void testManageClientsAdminCannotMapAdminRolesToClientScopeMapping() {
        RealmResource testRealm = createRealm(adminClient, REALM_NAME);
        createUser(testRealm, ADMIN_NAME);
        grantRealmManagementRole(testRealm, ADMIN_NAME, AdminRoles.MANAGE_CLIENTS);
        grantRealmManagementRole(testRealm, ADMIN_NAME, AdminRoles.VIEW_CLIENTS);

        ClientRepresentation mgmtClient = testRealm.clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation realmAdminRole = testRealm.clients().get(mgmtClient.getId()).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        RoleRepresentation manageUsersRole = testRealm.clients().get(mgmtClient.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
        RoleRepresentation wrapper = createCompositeWrapper(testRealm, realmAdminRole);
        RoleRepresentation plainRole = createPlainRole(testRealm);

        ClientRepresentation targetClient = ClientBuilder.create("target-client").build();
        try (Response response = testRealm.clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }

        runAs(REALM_NAME, ADMIN_NAME, attackerClient -> {
            RoleMappingResource scopeMappings = attackerClient.realm(REALM_NAME).clients().get(targetClient.getId()).getScopeMappings();

            assertForbidden("manage-clients admin should not map realm-admin to client scope mapping directly",
                    () -> scopeMappings.clientLevel(mgmtClient.getId()).add(List.of(realmAdminRole)));
            assertForbidden("manage-clients admin should not map manage-users to client scope mapping directly",
                    () -> scopeMappings.clientLevel(mgmtClient.getId()).add(List.of(manageUsersRole)));
            assertForbidden("manage-clients admin should not map composite wrapping realm-admin to client scope mapping",
                    () -> scopeMappings.realmLevel().add(List.of(wrapper)));

            List<String> availableRealmRoles = scopeMappings.realmLevel().listAvailable().stream()
                    .map(RoleRepresentation::getName).toList();
            assertFalse(availableRealmRoles.contains("composite-wrapper"));
            assertTrue(availableRealmRoles.contains("plain-role"));

            scopeMappings.realmLevel().add(List.of(plainRole));
        });

        assertTrue(testRealm.clients().get(targetClient.getId()).getScopeMappings().realmLevel().listAll().stream()
                .map(RoleRepresentation::getName).toList().contains("plain-role"));

        // when the admin is legitimately granted manage-users, mapping manage-users succeeds
        grantRealmManagementRole(testRealm, ADMIN_NAME, AdminRoles.MANAGE_USERS);
        runAs(REALM_NAME, ADMIN_NAME, attackerClient -> attackerClient.realm(REALM_NAME).clients().get(targetClient.getId())
                .getScopeMappings().clientLevel(mgmtClient.getId()).add(List.of(manageUsersRole)));

        assertTrue(testRealm.clients().get(targetClient.getId()).getScopeMappings().clientLevel(mgmtClient.getId()).listAll().stream()
                .map(RoleRepresentation::getName).toList().contains(AdminRoles.MANAGE_USERS));
    }

    @Test
    public void testManageClientsAdminCannotMapAdminRolesToClientScope() {
        RealmResource testRealm = createRealm(adminClient, REALM_NAME);
        createUser(testRealm, ADMIN_NAME);
        grantRealmManagementRole(testRealm, ADMIN_NAME, AdminRoles.MANAGE_CLIENTS);
        grantRealmManagementRole(testRealm, ADMIN_NAME, AdminRoles.VIEW_CLIENTS);

        ClientRepresentation mgmtClient = testRealm.clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation realmAdminRole = testRealm.clients().get(mgmtClient.getId()).roles().get(AdminRoles.REALM_ADMIN).toRepresentation();
        RoleRepresentation wrapper = createCompositeWrapper(testRealm, realmAdminRole);
        RoleRepresentation plainRole = createPlainRole(testRealm);

        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName("test-scope");
        clientScope.setProtocol("openid-connect");
        try (Response response = testRealm.clientScopes().create(clientScope)) {
            clientScope.setId(ApiUtil.getCreatedId(response));
        }

        runAs(REALM_NAME, ADMIN_NAME, attackerClient -> {
            RoleMappingResource scopeMappings = attackerClient.realm(REALM_NAME).clientScopes().get(clientScope.getId()).getScopeMappings();

            assertForbidden("manage-clients admin should not map realm-admin to client scope directly",
                    () -> scopeMappings.clientLevel(mgmtClient.getId()).add(List.of(realmAdminRole)));
            assertForbidden("manage-clients admin should not map composite wrapping realm-admin to client scope",
                    () -> scopeMappings.realmLevel().add(List.of(wrapper)));

            scopeMappings.realmLevel().add(List.of(plainRole));
        });

        assertTrue(testRealm.clientScopes().get(clientScope.getId()).getScopeMappings().realmLevel().listAll().stream()
                .map(RoleRepresentation::getName).toList().contains("plain-role"));
    }

    private RoleRepresentation createCompositeWrapper(RealmResource realm, RoleRepresentation child) {
        realm.roles().create(RoleBuilder.create().name("composite-wrapper").build());
        realm.roles().get("composite-wrapper").addComposites(List.of(child));
        return realm.roles().get("composite-wrapper").toRepresentation();
    }

    private RoleRepresentation createPlainRole(RealmResource realm) {
        realm.roles().create(RoleBuilder.create().name("plain-role").build());
        return realm.roles().get("plain-role").toRepresentation();
    }
}
