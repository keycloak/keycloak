package org.keycloak.tests.model;

import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.models.GroupModel;
import org.keycloak.models.RealmModel;
import org.keycloak.storage.StorageId;
import org.keycloak.storage.UserStorageUtil;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@KeycloakIntegrationTest
public class UserFederatedStorageGroupMembershipTest {

    private static final String USER_ID = new StorageId("6a4ad7a9-1f0c-4c0e-9a51-0d5c0f0f3b7e", "user").getId();

    @InjectRealm
    ManagedRealm managedRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void joiningSameGroupAgainIsIgnored() {
        String realmName = managedRealm.getName();

        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            GroupModel parent = realm.createGroup("parent");
            GroupModel child = realm.createGroup("child", parent);
            UserStorageUtil.userFederatedStorage(session).joinGroup(realm, USER_ID, child);
        });

        // a separate transaction, as when the user logs in again through a broker with a group mapper
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            GroupModel parent = session.groups().getGroupByName(realm, null, "parent");
            GroupModel child = session.groups().getGroupByName(realm, parent, "child");
            UserStorageUtil.userFederatedStorage(session).joinGroup(realm, USER_ID, child);
            // membership of the child must not prevent joining its parent
            UserStorageUtil.userFederatedStorage(session).joinGroup(realm, USER_ID, parent);
        });

        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            Set<String> groups = UserStorageUtil.userFederatedStorage(session).getGroupsStream(realm, USER_ID)
                    .map(GroupModel::getName).collect(Collectors.toSet());
            assertEquals(Set.of("parent", "child"), groups);
        });
    }
}
