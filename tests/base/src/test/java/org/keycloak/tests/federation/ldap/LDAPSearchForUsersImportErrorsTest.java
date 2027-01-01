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
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.ModelException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
import org.keycloak.storage.ldap.idm.model.LDAPDn;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.LDAPTestUtils;
import org.keycloak.util.ldap.LDAPEmbeddedServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class LDAPSearchForUsersImportErrorsTest {

    private static LDAPEmbeddedServer ldap;
    private String ldapId;

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.federation.ldap", "org.keycloak.testsuite.util"}, lifecycle = LifeCycle.METHOD)
    RunOnServerClient runOnServer;

    @BeforeAll
    public static void startLdap() throws Exception {
        Properties properties = new Properties();
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_DSF, LDAPEmbeddedServer.DSF_INMEMORY);
        try (ServerSocket socket = new ServerSocket(0)) {
            properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_PORT, Integer.toString(socket.getLocalPort()));
        }
        ldap = new LDAPEmbeddedServer(properties);
        ldap.init();
        ldap.start();
    }

    @AfterAll
    public static void stopLdap() throws Exception {
        if (ldap != null) {
            ldap.stop();
        }
    }

    @BeforeEach
    public void configureLdap() {
        String ldapUrl = UriBuilder.newInstance().scheme("ldap").host(ldap.getBindHost()).port(ldap.getBindPort()).build().toString();
        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName("test-ldap");
        provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(new MultivaluedHashMap<>(Map.of(
                LDAPConstants.CONNECTION_URL, List.of(ldapUrl),
                LDAPConstants.USERS_DN, List.of("ou=People,dc=keycloak,dc=org"),
                LDAPConstants.BIND_DN, List.of("uid=admin,ou=system"),
                LDAPConstants.BIND_CREDENTIAL, List.of("secret"),
                LDAPConstants.EDIT_MODE, List.of(UserStorageProvider.EditMode.READ_ONLY.name()),
                UserStorageProviderModel.IMPORT_ENABLED, List.of("true"),
                UserStorageProviderModel.CACHE_POLICY, List.of(UserStorageProviderModel.CachePolicy.NO_CACHE.name()))));
        ldapId = ApiUtil.getCreatedId(managedRealm.admin().components().add(provider));
    }

    @Test
    public void testSearchUsersWithDuplicateEmailSkipsDuplicateAndSucceeds() {
        runOnServer.run(ServerCode.seedDuplicateEmailUsers());

        // Listing users triggers import within read-only session.
        // User with duplicate email should be skipped, and valid users returned without failing the request.
        List<UserRepresentation> users = managedRealm.admin().users().search(null, 0, 10);
        Set<String> usernames = users.stream().map(UserRepresentation::getUsername).collect(Collectors.toSet());

        assertEquals(2, users.size(), "Expected only 2 valid users to be listed");
        assertTrue(usernames.contains("user3"));
        assertTrue(usernames.contains("user1") ^ usernames.contains("user2"), "Expected exactly one of the duplicate email users to be imported");
        String skippedUser = usernames.contains("user1") ? "user2" : "user1";

        // Verify in a separate request, using local storage only, that the imports were committed and the skipped user was not
        final String importedUser = skippedUser.equals("user1") ? "user2" : "user1";
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            assertNotNull(UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, "user3"));
            assertNotNull(UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, importedUser));
            assertNull(UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, skippedUser));
        });

        // Second list call should still succeed
        users = managedRealm.admin().users().search(null, 0, 10);
        assertEquals(2, users.size());

        // Forced import of duplicate user via drill-down ID (getUserById / getUserByUsername) must throw ModelDuplicateException,
        // mark rollback-only, and remove the partially imported user
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            assertThrows(org.keycloak.models.ModelDuplicateException.class, () -> {
                session.users().getUserByUsername(realm, skippedUser);
            });
            assertTrue(session.getTransactionManager().getRollbackOnly());
        });

        // the failed forced import must not have been persisted
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            assertNull(UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, skippedUser));
        });

    }

    @Test
    public void testExistingUserRefreshDuplicateEmailSetsRollbackOnly() {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
            LDAPTestUtils.removeAllLDAPUsers(provider, realm);

            LDAPObject user1 = LDAPTestUtils.addLDAPUser(provider, realm, "user1", "First1", "Last1", "user1@email.org", null, "1234");
            LDAPTestUtils.updateLDAPPassword(provider, user1, "Password1");

            // Add a local user with conflict@email.org
            UserModel localUser = UserStoragePrivateUtil.userLocalStorage(session).addUser(realm, "localuser");
            localUser.setEmail("conflict@email.org");
        });

        // Search imports user1 into Keycloak DB
        List<UserRepresentation> users = managedRealm.admin().users().search(null, 0, 10);
        assertEquals(2, users.size());

        // Update user1's email in LDAP to conflict with localuser's email
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);

            LDAPObject user1 = provider.loadLDAPUserByUsername(realm, "user1");
            user1.removeReadOnlyAttributeName(LDAPConstants.EMAIL);
            user1.setSingleAttribute(LDAPConstants.EMAIL, "conflict@email.org");
            provider.getLdapIdentityStore().update(user1);

            // 1. Direct refresh via provider.getUserByEmail for existing user must fail and mark rollback-only
            assertThrows(org.keycloak.models.ModelDuplicateException.class, () -> {
                provider.getUserByEmail(realm, "conflict@email.org");
            });
            assertTrue(session.getTransactionManager().getRollbackOnly());
        });

        // 2. Forced re-import of existing user via getUserByUsername must also fail and mark rollback-only
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);

            assertThrows(org.keycloak.models.ModelDuplicateException.class, () -> {
                provider.getUserByUsername(realm, "user1");
            });
            assertTrue(session.getTransactionManager().getRollbackOnly());
        });
    }

    @Test
    public void testSearchUsersPaginationDeepPageWithDuplicateEmail() {
        runOnServer.run(ServerCode.seedDuplicateEmailUsers());

        // Deep page with skip path (first=1, max=10)
        List<UserRepresentation> users = managedRealm.admin().users().search(null, 1, 10);
        assertNotNull(users);
        assertEquals(1, users.size());
    }

    @Test
    public void testSearchUsersWithInvalidLDAPUserSkipsInvalidAndSucceeds() {
        runOnServer.run(ServerCode.seedInvalidLdapUser());

        // Listing users must skip the invalid LDAP user (null username) and succeed
        List<UserRepresentation> users = managedRealm.admin().users().search(null, 0, 10);
        assertEquals(1, users.size());
        assertEquals("validuser", users.get(0).getUsername());

        // Attribute search must skip the invalid LDAP user too
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
            List<UserModel> result = provider.searchForUserByUserAttributeStream(realm, LDAPConstants.SN, "NoUid").toList();
            assertTrue(result.isEmpty());
        });
    }

    @Test
    public void testImportFlushFailureFailsFastInsteadOfSkipping() {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
            LDAPTestUtils.removeAllLDAPUsers(provider, realm);

            LDAPTestUtils.addLDAPUser(provider, realm, "validuser", "Valid", "User", "valid@email.org", null, "1234");
            LDAPTestUtils.addLDAPUser(provider, realm, "collider", "Col", "Lider", "collider@email.org", null, "1234");
            // a local user with the same username but unrelated to LDAP, the import fails when the new user is flushed
            UserStoragePrivateUtil.userLocalStorage(session).addUser(realm, "collider");

            // the failed flush leaves the transaction rollback-only, so the import must fail instead of being skipped
            assertThrows(ModelException.class, () -> provider
                    .loadUsersByUniqueAttribute(realm, LDAPConstants.UID, List.of("validuser", "collider"), 0, 10)
                    .collect(Collectors.toList()));
            assertTrue(session.getTransactionManager().getRollbackOnly());
        });
    }

    public static class ServerCode {

        public static RunOnServer seedDuplicateEmailUsers() {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
                LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
                LDAPTestUtils.removeAllLDAPUsers(provider, realm);

                // Add 2 users sharing the same email and 1 user with unique email
                LDAPObject user1 = LDAPTestUtils.addLDAPUser(provider, realm, "user1", "First1", "Last1", "duplicate@email.org", null, "1234");
                LDAPTestUtils.updateLDAPPassword(provider, user1, "Password1");

                LDAPObject user2 = LDAPTestUtils.addLDAPUser(provider, realm, "user2", "First2", "Last2", "duplicate@email.org", null, "1234");
                LDAPTestUtils.updateLDAPPassword(provider, user2, "Password2");

                LDAPObject user3 = LDAPTestUtils.addLDAPUser(provider, realm, "user3", "First3", "Last3", "unique@email.org", null, "1234");
                LDAPTestUtils.updateLDAPPassword(provider, user3, "Password3");
            };
        }

        public static RunOnServer seedInvalidLdapUser() {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
                LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
                LDAPTestUtils.removeAllLDAPUsers(provider, realm);

                LDAPObject user1 = LDAPTestUtils.addLDAPUser(provider, realm, "validuser", "Valid", "User", "valid@email.org", null, "1234");
                LDAPTestUtils.updateLDAPPassword(provider, user1, "Password1");

                LDAPObject invalidUser = new LDAPObject();
                invalidUser.setRdnAttributeName(LDAPConstants.CN);
                invalidUser.setObjectClasses(provider.getLdapIdentityStore().getConfig().getUserObjectClasses());
                invalidUser.setSingleAttribute(LDAPConstants.CN, "noUidUser");
                invalidUser.setSingleAttribute(LDAPConstants.SN, "NoUid");
                LDAPDn dn = LDAPDn.fromString(provider.getLdapIdentityStore().getConfig().getUsersDn());
                dn.addFirst(LDAPConstants.CN, "noUidUser");
                invalidUser.setDn(dn);
                provider.getLdapIdentityStore().add(invalidUser);
            };
        }
    }
}
