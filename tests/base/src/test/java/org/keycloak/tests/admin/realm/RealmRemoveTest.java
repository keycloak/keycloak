package org.keycloak.tests.admin.realm;

import java.util.List;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.jpa.entities.ClientEntity;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.Assert;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class RealmRemoveTest extends AbstractRealmTest {

    @Test
    public void removeRealm() {
        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        adminClient.realm(managedRealm.getName()).remove();

        Assert.assertNames(adminClient.realms().findAll(), "master");

        adminClient.realms().create(realmRep);
    }

    @Test
    public void removeRealmCleansUpClientsWithoutClientViewPermission() {
        String realmName = "realm-to-remove";
        adminClient.realms().create(RealmBuilder.create().name(realmName).adminPermissionsEnabled(true).build());
        RealmResource target = adminClient.realm(realmName);

        boolean removed = false;
        try {
            String realmManagementId = target.clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
            var admin = UserBuilder.create("realm-manager").enabled(true).name("Realm", "Manager")
                    .email("realm-manager@example.org").password("password").build();
            String adminId = ApiUtil.getCreatedId(target.users().create(admin));
            var manageRealm = target.clients().get(realmManagementId).roles().get(AdminRoles.MANAGE_REALM).toRepresentation();
            target.users().get(adminId).roles().clientLevel(realmManagementId).add(List.of(manageRealm));

            try (Keycloak delegated = adminClientFactory.create().realm(realmName)
                    .username(admin.getUsername()).password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()) {
                assertThrows(ForbiddenException.class, () -> delegated.realm(realmName).clients().get(realmManagementId).toRepresentation());
                delegated.realm(realmName).remove();
            }
            removed = true;

            runOnServer.run(session -> {
                assertNull(session.realms().getRealmByName(realmName));
                assertNull(session.getProvider(JpaConnectionProvider.class).getEntityManager().find(ClientEntity.class, realmManagementId));
            });
        } finally {
            if (!removed) {
                target.remove();
            }
        }
    }

    @Test
    public void removeMasterRealm() {
        // any attempt to remove the master realm should fail.
        try {
            adminClient.realm("master").remove();
            fail("It should not be possible to remove the master realm");
        } catch(BadRequestException ignored) {
        }
    }

    @Test
    public void loginAfterRemoveRealm() {
        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        adminClient.realm(managedRealm.getName()).remove();

        try (Keycloak client = adminClientFactory.create().realm("master")
                .username("admin").password("admin").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()) {
            client.serverInfo().getInfo();
        }

        adminClient.realms().create(realmRep);
    }
}
