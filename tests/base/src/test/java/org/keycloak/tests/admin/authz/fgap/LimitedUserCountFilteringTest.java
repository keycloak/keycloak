package org.keycloak.tests.admin.authz.fgap;

import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.storage.LimitedUserCountProvider;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.junit.jupiter.api.Test;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;

import static org.junit.jupiter.api.Assertions.assertEquals;

@KeycloakIntegrationTest
public class LimitedUserCountFilteringTest extends AbstractPermissionTest {

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    @Test
    public void limitedCountOnlyIncludesTheUsersTheAdminCanView() {
        GroupRepresentation group = createGroup("viewable");
        for (int i = 0; i < 8; i++) {
            String id = createUser("user-" + i).getId();
            if (i < 4) {
                realm.admin().users().get(id).joinGroup(group.getId());
            }
        }

        String adminId = realm.admin().users().search("myadmin").get(0).getId();
        UserPolicyRepresentation allow = createUserPolicy(realm, adminPermissionsClient, "Allow My Admin", adminId);
        createPermission(adminPermissionsClient, group.getId(), GROUPS_RESOURCE_TYPE, Set.of(VIEW_MEMBERS), allow);
        createPermission(adminPermissionsClient, realm.admin().users().search("user-7").get(0).getId(), USERS_RESOURCE_TYPE, Set.of(VIEW), allow);

        String realmName = realm.getName();
        assertEquals("5 [1, 2, 3, 4, 5, 5, 5]", runOnServer.fetch(session -> counts(session, realmName, adminId), String.class));
    }

    private static String counts(KeycloakSession session, String realmName, String adminId) {
        RealmModel realm = session.realms().getRealmByName(realmName);
        session.getContext().setRealm(realm);
        AdminPermissionsSchema.setAdminUser(session, session.users().getUserById(realm, adminId));

        UserProvider local = UserStoragePrivateUtil.userLocalStorage(session);
        Map<String, String> params = Map.of(UserModel.SEARCH, "*user-*");
        return local.getUsersCount(realm, params) + " " + IntStream.rangeClosed(1, 7)
                .map(limit -> ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, params, limit))
                .boxed().toList();
    }
}
