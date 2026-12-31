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

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.UserStorageProviderModel.SyncMode;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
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
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A manually triggered LDAP user sync must report a failure to the caller when the LDAP server rejects the
 * configured bind credentials, instead of answering with 200 and an empty result.
 *
 * @see <a href="https://github.com/keycloak/keycloak/issues/52293">Issue 52293</a>
 */
@KeycloakIntegrationTest
public class LDAPSyncErrorTest {

    private static LDAPEmbeddedServer ldap;

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.federation.ldap", "org.keycloak.testsuite.util"}, lifecycle = LifeCycle.METHOD)
    RunOnServerClient runOnServer;

    @BeforeAll
    static void startLdap() throws Exception {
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
    static void stopLdap() throws Exception {
        if (ldap != null) {
            ldap.stop();
        }
    }

    @Test
    void fullSyncWithWrongBindCredentialFails() {
        String id = createLdapProvider("wrong-secret");

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> realm.admin().userStorage().syncUsers(id, "triggerFullSync"));
        assertTrue(e.getResponse().readEntity(String.class).contains("AuthenticationFailure"));
    }

    @Test
    void changedUsersSyncWithWrongBindCredentialFails() {
        String id = createLdapProvider("wrong-secret");

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> realm.admin().userStorage().syncUsers(id, "triggerChangedUsersSync"));
        assertTrue(e.getResponse().readEntity(String.class).contains("AuthenticationFailure"));
    }

    @Test
    void scheduledSyncWithWrongBindCredentialDoesNotThrow() {
        createLdapProvider("wrong-secret");

        runOnServer.run(ServerCode.runFailingScheduledSyncs());
    }

    private String createLdapProvider(String bindCredential) {
        String ldapUrl = UriBuilder.newInstance().scheme("ldap").host(ldap.getBindHost()).port(ldap.getBindPort()).build().toString();
        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName("test-ldap");
        provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(new MultivaluedHashMap<>(Map.of(
                LDAPConstants.CONNECTION_URL, List.of(ldapUrl),
                LDAPConstants.USERS_DN, List.of("ou=People,dc=keycloak,dc=org"),
                LDAPConstants.BIND_DN, List.of("uid=admin,ou=system"),
                LDAPConstants.BIND_CREDENTIAL, List.of(bindCredential),
                LDAPConstants.EDIT_MODE, List.of(UserStorageProvider.EditMode.READ_ONLY.name()),
                UserStorageProviderModel.IMPORT_ENABLED, List.of("true"),
                UserStorageProviderModel.CACHE_POLICY, List.of(UserStorageProviderModel.CachePolicy.NO_CACHE.name()))));
        return ApiUtil.getCreatedId(realm.admin().components().add(provider));
    }

    public static class ServerCode {

        static RunOnServer runFailingScheduledSyncs() {
            return session -> {
                KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();
                RealmModel realm = session.getContext().getRealm();
                UserStorageProviderModel provider = new UserStorageProviderModel(LDAPTestUtils.getLdapProviderModel(realm));

                for (SyncMode mode : SyncMode.values()) {
                    // The scheduled run must only log the failure and not propagate it to the timer
                    assertDoesNotThrow(() -> UserStoragePrivateUtil.runScheduledSync(sessionFactory, provider, mode));
                    // A failed sync must not be recorded as a successful one
                    // lastSync is committed in a separate transaction, so read it in a fresh session instead of the cached realm
                    int lastSync = KeycloakModelUtils.runJobInTransactionWithResult(sessionFactory, freshSession -> {
                        RealmModel freshRealm = freshSession.realms().getRealm(realm.getId());
                        return new UserStorageProviderModel(freshRealm.getComponent(provider.getId())).getLastSync(mode);
                    });
                    assertEquals(0, lastSync);
                }
            };
        }
    }
}
