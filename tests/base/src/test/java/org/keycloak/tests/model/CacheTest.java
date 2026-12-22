/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.model;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticationFlowModel;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.cache.infinispan.ClientAdapter;
import org.keycloak.models.cache.infinispan.RealmAdapter;
import org.keycloak.models.cache.infinispan.entities.CachedRealm;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.RealmModelDelegate;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
@KeycloakIntegrationTest
public class CacheTest {

    @InjectRealm(config = CacheRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void testStaleCache() throws Exception {
        runOnServer.run(session -> {
            // load up cache
            RealmModel realm = session.realms().getRealmByName("test");
            assertTrue(realm instanceof RealmAdapter);
            ClientModel testApp = realm.getClientByClientId("test-app");
            assertTrue(testApp instanceof ClientAdapter);
            assertNotNull(testApp);
            String appId = testApp.getId();
            assertTrue(testApp.isEnabled());

            // update realm, then get an AppModel and change it.  The AppModel would not be a cache adapter
            realm = session.realms().getRealmsStream().filter(r -> {
                assertTrue(r instanceof RealmAdapter);
                return "test".equals(r.getName());
            }).findFirst().orElse(null);

            assertNotNull(realm);

            realm.setAccessCodeLifespanLogin(200);
            testApp = realm.getClientByClientId("test-app");

            assertNotNull(testApp);
            testApp.setEnabled(false);

            // make sure that app cache was flushed and enabled changed
            realm = session.realms().getRealmByName("test");
            Assertions.assertEquals(200, realm.getAccessCodeLifespanLogin());
            testApp = session.clients().getClientById(realm, appId);
            Assertions.assertFalse(testApp.isEnabled());
        });
    }

    @Test
    public void testUserManagedAccessAllowedReadAfterRealmUpdated() {
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            assertTrue(realm instanceof RealmAdapter);
            assertTrue(realm.isEnabled());
            Assertions.assertFalse(realm.isUserManagedAccessAllowed());

            // any update to the realm makes the following reads go through the updated delegate
            realm.setDisplayName("cache-test");
            Assertions.assertFalse(realm.isUserManagedAccessAllowed());

            realm.setUserManagedAccessAllowed(true);
            assertTrue(realm.isUserManagedAccessAllowed());

            realm.setUserManagedAccessAllowed(false);
            realm.setDisplayName(null);
        });
    }

    @Test
    @DatabaseTest
    public void testSubFlowsCommittedWhileRealmIsLoaded() {
        String realmId = managedRealm.getId();

        runOnServer.run(session -> {
            KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();
            KeycloakModelUtils.runJobInTransaction(sessionFactory, s -> addFlow(s.realms().getRealm(realmId), "parent", null));

            // a new session, as the current one has already loaded the flows of the realm
            KeycloakModelUtils.runJobInTransaction(sessionFactory, s -> {
                RealmModel realm = s.getProvider(RealmProvider.class, "jpa").getRealm(realmId);
                CachedRealm cached = new CachedRealm(0L, new ConcurrentlyUpdatedRealm(realm, sessionFactory));

                Set<String> aliases = cached.getAuthenticationFlowList().stream().map(AuthenticationFlowModel::getAlias).collect(Collectors.toSet());
                assertTrue(aliases.contains("parent"));
                for (AuthenticationExecutionModel execution : cached.getExecutionsById().values()) {
                    if (execution.isAuthenticatorFlow()) {
                        assertNotNull(cached.getAuthenticationFlows().get(execution.getFlowId()), "Missing sub-flow of execution " + execution.getId());
                    }
                }
                assertTrue(aliases.containsAll(Set.of("child", "grandchild")), "Missing sub-flows in " + aliases);
            });
        });
    }

    private static void addFlow(RealmModel realm, String alias, String parentAlias) {
        AuthenticationFlowModel flow = new AuthenticationFlowModel();
        flow.setAlias(alias);
        flow.setProviderId("basic-flow");
        flow.setTopLevel(parentAlias == null);
        flow = realm.addAuthenticationFlow(flow);

        if (parentAlias != null) {
            AuthenticationExecutionModel execution = new AuthenticationExecutionModel();
            execution.setParentFlow(realm.getFlowByAlias(parentAlias).getId());
            execution.setFlowId(flow.getId());
            execution.setAuthenticatorFlow(true);
            execution.setRequirement(AuthenticationExecutionModel.Requirement.REQUIRED);
            realm.addAuthenticatorExecution(execution);
        }
    }

    @Test
    public void testAddUserNotAddedToCache() {

    	runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName("test");

            UserModel user = session.users().addUser(realm, "testAddUserNotAddedToCache");
            user.setFirstName("firstName");
            user.addRequiredAction(UserModel.RequiredAction.CONFIGURE_TOTP);

            UserSessionModel userSession = session.sessions().createUserSession(UUID.randomUUID().toString(), realm, user, "testAddUserNotAddedToCache",
					"127.0.0.1", "auth", false, null, null, UserSessionModel.SessionPersistenceState.PERSISTENT);
            user = userSession.getUser();

            user.setLastName("lastName");

            assertNotNull(user.getLastName());
       });

    }

    // KEYCLOAK-1842
    @Test
    public void testRoleMappingsInvalidatedWhenClientRemoved() {
      	runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            
            UserModel user = session.users().addUser(realm, "joel");
            ClientModel client = realm.addClient("foo");
            RoleModel fooRole = client.addRole("foo-role");
            user.grantRole(fooRole);
       });

        runOnServer.run(session -> {
        	RealmModel realm = session.realms().getRealmByName("test");
            UserModel user = session.users().getUserByUsername(realm, "joel");
            long grantedRolesCount = user.getRoleMappingsStream().count();

            ClientModel client = realm.getClientByClientId("foo");
            realm.removeClient(client.getId());

            realm = session.realms().getRealmByName("test");
            user = session.users().getUserByUsername(realm, "joel");
        
            Set<RoleModel> roles = user.getRoleMappingsStream().collect(Collectors.toSet());
            for (RoleModel role : roles) {
                Assertions.assertNotNull(role.getContainer());
            }
        
            Assertions.assertEquals(roles.size(), grantedRolesCount - 1);
        });

    }

    /**
     * Another transaction commits nested sub-flows after the flows of the realm were read, but before their executions are.
     */
    private static final class ConcurrentlyUpdatedRealm extends RealmModelDelegate {

        private final KeycloakSessionFactory sessionFactory;

        private ConcurrentlyUpdatedRealm(RealmModel realm, KeycloakSessionFactory sessionFactory) {
            super(realm);
            this.sessionFactory = sessionFactory;
        }

        @Override
        public Stream<AuthenticationFlowModel> getAuthenticationFlowsStream() {
            List<AuthenticationFlowModel> flows = super.getAuthenticationFlowsStream().toList();
            KeycloakModelUtils.runJobInTransaction(sessionFactory, session -> {
                RealmModel realm = session.realms().getRealm(getId());
                addFlow(realm, "child", "parent");
                addFlow(realm, "grandchild", "child");
            });
            return flows.stream();
        }
    }

    public static final class CacheRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("test");
            realm.clients(ClientBuilder.create("test-app"));
            return realm;
        }
    }

}
