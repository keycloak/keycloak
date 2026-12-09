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

package org.keycloak.tests.federation.ldap;

import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.UserCache;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.LDAPTestUtils;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.ldap.LDAPEmbeddedServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two LDAP providers in the same realm use a writable, non-unique attribute ({@code sn}) as the "UUID LDAP attribute".
 * A user of the second directory must never be able to take over a local user imported by the first provider.
 */
@KeycloakIntegrationTest
public class LDAPMultipleProvidersUuidConflictTest {

    private static final String PROVIDER_A = "ldap-a";
    private static final String PROVIDER_B = "ldap-b";
    private static final String SHARED_UUID = "Shared";
    private static final String ALICE_EMAIL = "alice@a.org";
    private static final String BOB_EMAIL = "bob@b.org";
    private static final String PASSWORD = "Password1";
    private static final String FIRST_BASE_DN = "dc=keycloak,dc=org";
    private static final String SECOND_BASE_DN = "dc=other,dc=org";

    private static LDAPEmbeddedServer ldapA;
    private static LDAPEmbeddedServer ldapB;

    private String providerAId;
    private String providerBId;

    @InjectRealm(config = RealmConfiguration.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectOAuthClient(config = ClientConfiguration.class, lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.federation.ldap", "org.keycloak.testsuite.util"}, lifecycle = LifeCycle.METHOD)
    RunOnServerClient runOnServer;

    @BeforeAll
    public static void startLdapServers() throws Exception {
        ldapA = startLdap(null);
        // The second directory needs its own base DN, otherwise both embedded servers share the same working directory
        ldapB = startLdap(Map.of(
                LDAPEmbeddedServer.PROPERTY_BASE_DN, SECOND_BASE_DN,
                LDAPEmbeddedServer.PROPERTY_LDIF_FILE, "classpath:ldap/second-directory.ldif"));
    }

    @AfterAll
    public static void stopLdapServers() throws Exception {
        if (ldapA != null) {
            ldapA.stop();
        }
        if (ldapB != null) {
            ldapB.stop();
        }
    }

    @BeforeEach
    public void configureLdap() {
        providerAId = createProvider(PROVIDER_A, ldapA, FIRST_BASE_DN);
        providerBId = createProvider(PROVIDER_B, ldapB, SECOND_BASE_DN);
        runOnServer.run(ServerCode.resetLdapUsers(PROVIDER_A));
        runOnServer.run(ServerCode.resetLdapUsers(PROVIDER_B));
    }

    @Test
    public void testLoginDoesNotTakeOverUserOfOtherProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "bob", "Bob", SHARED_UUID, BOB_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        AccessTokenResponse response = oauth.doPasswordGrantRequest("bob", PASSWORD);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        assertAliceUntouched(aliceId, providerAId);
        assertTrue(managedRealm.admin().users().searchByUsername("bob", true).isEmpty());
    }

    @Test
    public void testLoginByEmailDoesNotTakeOverUserOfOtherProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "bob", "Bob", SHARED_UUID, BOB_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        AccessTokenResponse response = oauth.doPasswordGrantRequest(BOB_EMAIL, PASSWORD);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        assertAliceUntouched(aliceId, providerAId);
        assertTrue(managedRealm.admin().users().searchByUsername("bob", true).isEmpty());
    }

    @Test
    public void testLoginByEmailDoesNotTakeOverUserWithSameUsernameOfOtherProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        // both providers have the same priority, so alice must be imported by provider A before provider B has an entry with the same username
        String aliceId = importAliceWithRoleAndGroup();
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "alice", "Alice", SHARED_UUID, "alice@b.org"));

        // the email lookup of the second provider finds the local user by username, it must not adopt it
        AccessTokenResponse response = oauth.doPasswordGrantRequest("alice@b.org", PASSWORD);
        assertEquals(401, response.getStatusCode());
        assertEquals("invalid_request", response.getError());
        assertEquals("Invalid user credentials", response.getErrorDescription());

        assertAliceUntouched(aliceId, providerAId);
    }

    @Test
    public void testLoginDoesNotTakeOverDisabledUserOfOtherProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "bob", "Bob", SHARED_UUID, BOB_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        UserRepresentation alice = managedRealm.admin().users().get(aliceId).toRepresentation();
        alice.setEnabled(false);
        managedRealm.admin().users().get(aliceId).update(alice);

        AccessTokenResponse response = oauth.doPasswordGrantRequest("bob", PASSWORD);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        alice = managedRealm.admin().users().get(aliceId).toRepresentation();
        assertEquals("alice", alice.getUsername());
        assertEquals(ALICE_EMAIL, alice.getEmail());
        assertEquals(providerAId, alice.getFederationLink());
        assertFalse(alice.isEnabled());
        assertTrue(managedRealm.admin().users().searchByUsername("bob", true).isEmpty());
    }

    @Test
    public void testLoginDoesNotTakeOverUnlinkedUser() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "bob", "Bob", SHARED_UUID, BOB_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        managedRealm.admin().userStorage().unlink(providerAId);
        assertNull(managedRealm.admin().users().get(aliceId).toRepresentation().getFederationLink());

        AccessTokenResponse response = oauth.doPasswordGrantRequest("bob", PASSWORD);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        assertAliceUntouched(aliceId, null);
        assertTrue(managedRealm.admin().users().searchByUsername("bob", true).isEmpty());
    }

    @Test
    public void testLoginDoesNotTakeOverUnlinkedUserWhenRenamed() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        managedRealm.admin().userStorage().unlink(providerAId);
        assertNull(managedRealm.admin().users().get(aliceId).toRepresentation().getFederationLink());

        // rename the local unlinked user, so username lookup misses and the user can only be found by its LDAP ID
        runOnServer.run(ServerCode.renameLocalUser("alice", "alice-renamed"));

        // login for alice against provider A is refused because the matching local user with SHARED_UUID is not linked
        AccessTokenResponse response = oauth.doPasswordGrantRequest("alice", PASSWORD);
        assertEquals(400, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());

        UserRepresentation alice = managedRealm.admin().users().get(aliceId).toRepresentation();
        assertEquals("alice-renamed", alice.getUsername());
        assertEquals(ALICE_EMAIL, alice.getEmail());
        assertNull(alice.getFederationLink());
        assertTrue(alice.isEnabled());
        assertTrue(managedRealm.admin().users().get(aliceId).roles().realmLevel().listAll()
                .stream().anyMatch(role -> "alice-role".equals(role.getName())));
        assertEquals(1, managedRealm.admin().users().get(aliceId).groups().size());
        assertTrue(managedRealm.admin().users().searchByUsername("alice", true).isEmpty());
    }

    @Test
    public void testLoginOfSameProviderUserStillWorks() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        // a repeated login of the user that is already imported by the same provider keeps working
        assertEquals(200, oauth.doPasswordGrantRequest("alice", PASSWORD).getStatusCode());

        assertAliceUntouched(aliceId, providerAId);
    }

    @Test
    public void testLoginAdoptsRenamedUserOfSameProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        // rename the local user only, so the username lookup misses and the user can only be found by its LDAP ID
        runOnServer.run(ServerCode.renameLocalUser("alice", "alice-renamed"));
        assertTrue(managedRealm.admin().users().searchByUsername("alice", true).isEmpty());

        assertEquals(200, oauth.doPasswordGrantRequest("alice", PASSWORD).getStatusCode());

        // the same local user is adopted by its own provider instead of a duplicate being created
        List<UserRepresentation> users = managedRealm.admin().users().searchByUsername("alice", true);
        assertEquals(1, users.size());
        assertEquals(aliceId, users.get(0).getId());
        assertTrue(managedRealm.admin().users().searchByUsername("alice-renamed", true).isEmpty());
        assertAliceUntouched(aliceId, providerAId);
    }

    @Test
    public void testUsersWithDifferentUuidsAreImportedByTheirOwnProvider() {
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_A, "alice", "Alice", SHARED_UUID, ALICE_EMAIL));
        runOnServer.run(ServerCode.addLdapUser(PROVIDER_B, "bob", "Bob", "Different", BOB_EMAIL));
        String aliceId = importAliceWithRoleAndGroup();

        assertEquals(200, oauth.doPasswordGrantRequest("bob", PASSWORD).getStatusCode());

        List<UserRepresentation> bobs = managedRealm.admin().users().searchByUsername("bob", true);
        assertEquals(1, bobs.size());
        assertEquals(providerBId, bobs.get(0).getFederationLink());
        assertEquals(BOB_EMAIL, bobs.get(0).getEmail());
        assertNotEquals(aliceId, bobs.get(0).getId());
        assertAliceUntouched(aliceId, providerAId);
    }

    private String importAliceWithRoleAndGroup() {
        assertEquals(200, oauth.doPasswordGrantRequest("alice", PASSWORD).getStatusCode());
        List<UserRepresentation> users = managedRealm.admin().users().searchByUsername("alice", true);
        assertEquals(1, users.size());
        String aliceId = users.get(0).getId();
        assertEquals(providerAId, users.get(0).getFederationLink());

        managedRealm.admin().users().get(aliceId).roles().realmLevel()
                .add(List.of(managedRealm.admin().roles().get("alice-role").toRepresentation()));
        String groupId = ApiUtil.getCreatedId(managedRealm.admin().groups().add(GroupBuilder.create("alice-group").build()));
        managedRealm.admin().users().get(aliceId).joinGroup(groupId);
        return aliceId;
    }

    private void assertAliceUntouched(String aliceId, String expectedFederationLink) {
        UserRepresentation alice = managedRealm.admin().users().get(aliceId).toRepresentation();
        assertEquals("alice", alice.getUsername());
        assertEquals(ALICE_EMAIL, alice.getEmail());
        assertEquals(expectedFederationLink, alice.getFederationLink());
        assertTrue(alice.isEnabled());
        assertTrue(managedRealm.admin().users().get(aliceId).roles().realmLevel().listAll()
                .stream().anyMatch(role -> "alice-role".equals(role.getName())));
        assertEquals(1, managedRealm.admin().users().get(aliceId).groups().size());
    }

    private String createProvider(String name, LDAPEmbeddedServer ldap, String baseDn) {
        String ldapUrl = UriBuilder.newInstance().scheme("ldap").host(ldap.getBindHost()).port(ldap.getBindPort()).build().toString();
        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName(name);
        provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(new MultivaluedHashMap<>(Map.of(
                LDAPConstants.CONNECTION_URL, List.of(ldapUrl),
                LDAPConstants.USERS_DN, List.of("ou=People," + baseDn),
                LDAPConstants.BIND_DN, List.of("uid=admin,ou=system"),
                LDAPConstants.BIND_CREDENTIAL, List.of("secret"),
                LDAPConstants.EDIT_MODE, List.of(UserStorageProvider.EditMode.WRITABLE.name()),
                // the UUID attribute is writable and not unique among the providers
                LDAPConstants.UUID_LDAP_ATTRIBUTE, List.of("sn"),
                UserStorageProviderModel.CACHE_POLICY, List.of(UserStorageProviderModel.CachePolicy.NO_CACHE.name()))));
        return ApiUtil.getCreatedId(managedRealm.admin().components().add(provider));
    }

    private static LDAPEmbeddedServer startLdap(Map<String, String> extraProperties) throws Exception {
        Properties properties = new Properties();
        if (extraProperties != null) {
            properties.putAll(extraProperties);
        }
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_DSF, LDAPEmbeddedServer.DSF_INMEMORY);
        try (ServerSocket socket = new ServerSocket(0)) {
            properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_PORT, Integer.toString(socket.getLocalPort()));
        }
        LDAPEmbeddedServer ldap = new LDAPEmbeddedServer(properties);
        ldap.init();
        ldap.start();
        return ldap;
    }

    public static class RealmConfiguration implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.roles("alice-role");
        }
    }

    public static class ClientConfiguration implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("test-app").secret("password").directAccessGrantsEnabled(true);
        }
    }

    // Keep server-side lambdas separate from the client-side LDAP server and admin client dependencies.
    public static class ServerCode {

        public static RunOnServer resetLdapUsers(String providerName) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm, providerName);
                LDAPTestUtils.removeAllLDAPUsers(LDAPTestUtils.getLdapProvider(session, model), realm);
            };
        }

        public static RunOnServer renameLocalUser(String username, String newUsername) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                UserModel user = UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, username);
                user.setUsername(newUsername);
                UserCache userCache = session.getProvider(UserCache.class);
                if (userCache != null) {
                    userCache.evict(realm, user);
                }
            };
        }

        public static RunOnServer addLdapUser(String providerName, String username, String firstName, String lastName, String email) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm, providerName);
                LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
                LDAPObject user = LDAPTestUtils.addLDAPUser(provider, realm, username, firstName, lastName, email, null, "1234");
                LDAPTestUtils.updateLDAPPassword(provider, user, PASSWORD);
            };
        }
    }
}
