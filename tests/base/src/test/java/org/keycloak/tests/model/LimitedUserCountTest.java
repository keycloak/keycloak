package org.keycloak.tests.model;

import java.util.Map;
import java.util.Set;

import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.storage.LimitedUserCountProvider;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests that the limited count of the local storage is the regular count, capped at the limit.
 */
@KeycloakIntegrationTest
@DatabaseTest
public class LimitedUserCountTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD, ref = "limited-count")
    ManagedRealm managedRealm;

    @TestOnServer
    public void countIsCappedAtTheLimit(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("limited-count");
        session.getContext().setRealm(realm);
        createUsers(session, realm);

        assertLimitedCount(session, realm, Map.of(), 7);
        assertLimitedCount(session, realm, Map.of(UserModel.INCLUDE_SERVICE_ACCOUNT, "false"), 6);
        assertLimitedCount(session, realm, Map.of(UserModel.SEARCH, "*alice*"), 4);
        assertLimitedCount(session, realm, Map.of(UserModel.SEARCH, "nobody"), 0);
        // the user attributes are joined
        assertLimitedCount(session, realm, Map.of("color", "blue"), 4);
        assertLimitedCount(session, realm, Map.of("color", "blue", "size", "xl"), 1);
    }

    @TestOnServer
    public void usersWithMultipleMatchesAreCountedOnce(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("limited-count");
        session.getContext().setRealm(realm);
        createUsers(session, realm);

        // alice0 has two identities with the same user id
        assertLimitedCount(session, realm, Map.of(UserModel.IDP_USER_ID, "external-id"), 2);
    }

    @TestOnServer
    public void groupMembersCountIsCappedAtTheLimit(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("limited-count");
        session.getContext().setRealm(realm);
        createUsers(session, realm);

        UserProvider local = UserStoragePrivateUtil.userLocalStorage(session);
        Set<String> groups = Set.of(realm.getGroupsStream().map(GroupModel::getId).findFirst().orElseThrow());
        assertEquals(4, local.getUsersCount(realm, groups));
        for (int limit = 1; limit <= 6; limit++) {
            assertEquals(Math.min(4, limit), ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, groups, limit), "limit " + limit);
        }
        assertEquals(4, ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, groups, -1), "no limit");
        assertEquals(0, ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, Set.of(), 5));
    }

    private static void createUsers(KeycloakSession session, RealmModel realm) {
        UserProvider local = UserStoragePrivateUtil.userLocalStorage(session);
        GroupModel group = realm.createGroup("group");
        for (int i = 0; i < 4; i++) {
            UserModel alice = local.addUser(realm, "alice" + i);
            alice.setSingleAttribute("color", "blue");
            alice.joinGroup(group);
        }
        UserModel first = local.getUserByUsername(realm, "alice0");
        first.setSingleAttribute("size", "xl");
        local.addFederatedIdentity(realm, first, new FederatedIdentityModel("idp-1", "external-id", "alice0"));
        local.addFederatedIdentity(realm, first, new FederatedIdentityModel("idp-2", "external-id", "alice0"));
        UserModel bob = local.addUser(realm, "bob0");
        local.addFederatedIdentity(realm, bob, new FederatedIdentityModel("idp-1", "external-id", "bob0"));
        local.addUser(realm, "bob1");
        local.addUser(realm, "service-account").setServiceAccountClientLink("client");
    }

    private static void assertLimitedCount(KeycloakSession session, RealmModel realm, Map<String, String> params, int expected) {
        UserProvider local = UserStoragePrivateUtil.userLocalStorage(session);
        assertEquals(expected, local.getUsersCount(realm, params), "full count of " + params);
        for (int limit = 1; limit <= expected + 2; limit++) {
            assertEquals(Math.min(expected, limit), ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, params, limit),
                    "count of " + params + " with limit " + limit);
        }
        assertEquals(expected, ((LimitedUserCountProvider) local).getLimitedUsersCount(realm, params, -1), "count of " + params + " without limit");
    }
}
