package org.keycloak.tests.model;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.storage.UserAttributeBulkLookupProvider;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.anEmptyMap;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

@KeycloakIntegrationTest
@DatabaseTest
public class UserAttributeBulkLookupTest {

    private static final String LONG_VALUE = "x".repeat(300);

    @InjectRealm(lifecycle = LifeCycle.METHOD, ref = "bulk-lookup")
    ManagedRealm managedRealm;

    @InjectRealm(lifecycle = LifeCycle.METHOD, ref = "bulk-lookup-other")
    ManagedRealm otherRealm;

    @TestOnServer
    public void usersAreFoundByTheirValue(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("bulk-lookup");
        addUser(session, realm, "alice", "color", "blue");
        addUser(session, realm, "bob", "color", "red");
        addUser(session, realm, "carol", "color", "red");
        addUser(session, realm, "dave", "color", "green");
        addUser(session, realm, "erin", "size", "blue");
        addUser(session, session.realms().getRealmByName("bulk-lookup-other"), "frank", "color", "blue");

        Map<String, List<UserModel>> users = find(session, realm, "blue", "red", "blue", "white", null);
        assertThat(users.keySet(), containsInAnyOrder("blue", "red"));
        assertThat(usernames(users.get("blue")), contains("alice"));
        assertThat(usernames(users.get("red")), containsInAnyOrder("bob", "carol"));

        assertThat(find(session, realm), is(anEmptyMap()));
        assertThat(find(session, realm, (String) null), is(anEmptyMap()));
    }

    @TestOnServer
    public void valuesCanExceedTheParameterLimitOfTheDatabase(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("bulk-lookup");
        addUser(session, realm, "alice", "color", "color0");
        addUser(session, realm, "bob", "color", "color2499");

        Map<String, List<UserModel>> users = find(session, realm, IntStream.range(0, 2500).mapToObj(i -> "color" + i).toArray(String[]::new));
        assertThat(users.keySet(), containsInAnyOrder("color0", "color2499"));
    }

    @TestOnServer
    public void valuesThatNeedTheirOwnLookupAreMissing(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("bulk-lookup");
        addUser(session, realm, "alice", "color", "Blue");
        addUser(session, realm, "bob", "color", LONG_VALUE);

        // some databases find "Blue" for "blue", but it has to be returned with the value in the database
        Map<String, List<UserModel>> users = find(session, realm, "blue", LONG_VALUE);
        assertThat(users, not(hasKey("blue")));
        assertThat(users, not(hasKey(LONG_VALUE)));

        UserProvider local = UserStoragePrivateUtil.userLocalStorage(session);
        assertThat(usernames(local.searchForUserByUserAttributeStream(realm, "color", LONG_VALUE).toList()), contains("bob"));
    }

    private static void addUser(KeycloakSession session, RealmModel realm, String username, String name, String value) {
        UserStoragePrivateUtil.userLocalStorage(session).addUser(realm, username).setSingleAttribute(name, value);
    }

    private static Map<String, List<UserModel>> find(KeycloakSession session, RealmModel realm, String... colors) {
        return ((UserAttributeBulkLookupProvider) UserStoragePrivateUtil.userLocalStorage(session))
                .findUsersByAttributeValues(realm, "color", Arrays.asList(colors));
    }

    private static List<String> usernames(List<UserModel> users) {
        return users.stream().map(UserModel::getUsername).toList();
    }
}
