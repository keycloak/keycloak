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
import java.util.concurrent.atomic.AtomicReference;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;

import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.AuthenticationFlowException;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.authentication.FlowStatus;
import org.keycloak.authentication.authenticators.browser.UsernameForm;
import org.keycloak.authentication.jpa.AuthenticationSessionExpirationAction;
import org.keycloak.authentication.jpa.RootAuthenticationSessionEntity;
import org.keycloak.common.Profile;
import org.keycloak.common.util.Time;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.events.EventBuilder;
import org.keycloak.infinispan.util.InfinispanUtils;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.light.LightweightUserAdapter;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.ResetTimeOffsetEvent;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.ClientManager;
import org.keycloak.services.managers.RealmManager;
import org.keycloak.services.resources.LoginActionsService;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.CommonClientSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.testframework.remote.providers.timeoffset.InfinispanTimeUtil;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.hamcrest.core.IsNull.notNullValue;
import static org.hamcrest.core.IsNull.nullValue;
import static org.junit.Assume.assumeFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest(config = AuthenticationSessionProviderTest.ServerConfig.class)
public class AuthenticationSessionProviderTest {

    @InjectRealm(config = AuthenticationSessionProviderRealm.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @TestOnServer
    public void testLoginSessionsCRUD(KeycloakSession session) {
        AtomicReference<String> rootAuthSessionID = new AtomicReference<>();
        AtomicReference<String> tabID = new AtomicReference<>();
        final int timestamp = Time.currentTime();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionCRUD1) -> {
            KeycloakSession currentSession = sessionCRUD1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            ClientModel client1 = realm.getClientByClientId("test-app");

            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().createRootAuthenticationSession(realm);
            rootAuthSessionID.set(rootAuthSession.getId());

            AuthenticationSessionModel authSession = rootAuthSession.createAuthenticationSession(client1);
            tabID.set(authSession.getTabId());

            authSession.setAction("foo");
            rootAuthSession.setTimestamp(timestamp);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionCRUD2) -> {
            KeycloakSession currentSession = sessionCRUD2;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            ClientModel client1 = realm.getClientByClientId("test-app");

            // Ensure currentSession is here
            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, rootAuthSessionID.get());
            AuthenticationSessionModel authSession = rootAuthSession.getAuthenticationSession(client1, tabID.get());
            testAuthenticationSession(authSession, client1.getId(), null, "foo");

            assertThat(rootAuthSession.getTimestamp(), is(timestamp));

            // Update and commit
            authSession.setAction("foo-updated");
            rootAuthSession.setTimestamp(timestamp + 1000);
            authSession.setAuthenticatedUser(currentSession.users().getUserByUsername(realm, "user1"));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionCRUD3) -> {
            KeycloakSession currentSession = sessionCRUD3;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user1 = currentSession.users().getUserByUsername(realm, "user1");

            // Ensure currentSession was updated
            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, rootAuthSessionID.get());
            ClientModel client1 = realm.getClientByClientId("test-app");
            AuthenticationSessionModel authSession = rootAuthSession.getAuthenticationSession(client1, tabID.get());

            testAuthenticationSession(authSession, client1.getId(), user1.getId(), "foo-updated");

            assertThat(rootAuthSession.getTimestamp(), is(timestamp + 1000));

            // Remove and commit
            currentSession.authenticationSessions().removeRootAuthenticationSession(realm, rootAuthSession);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionCRUD4) -> {
            KeycloakSession currentSession = sessionCRUD4;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            // Ensure currentSession was removed
            assertThat(currentSession.authenticationSessions().getRootAuthenticationSession(realm, rootAuthSessionID.get()), nullValue());
        });
    }

    @TestOnServer
    public void testAuthenticationSessionRestart(KeycloakSession session) {
        AtomicReference<String> parentAuthSessionID = new AtomicReference<>();
        AtomicReference<String> tabID = new AtomicReference<>();
        final int timestamp = Time.currentTime();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionRestart1) -> {
            KeycloakSession currentSession = sessionRestart1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            ClientModel client1 = realm.getClientByClientId("test-app");
            UserModel user1 = currentSession.users().getUserByUsername(realm, "user1");

            AuthenticationSessionModel authSession = currentSession.authenticationSessions().createRootAuthenticationSession(realm)
                    .createAuthenticationSession(client1);

            parentAuthSessionID.set(authSession.getParentSession().getId());
            tabID.set(authSession.getTabId());

            authSession.setAction("foo");
            authSession.getParentSession().setTimestamp(timestamp);

            authSession.setAuthenticatedUser(user1);
            authSession.setAuthNote("foo", "bar");
            authSession.setClientNote("foo2", "bar2");
            authSession.setExecutionStatus("123", CommonClientSessionModel.ExecutionStatus.SUCCESS);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionRestart2) -> {
            KeycloakSession currentSession = sessionRestart2;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            // Test restart root authentication session
            ClientModel client1 = realm.getClientByClientId("test-app");
            AuthenticationSessionModel authSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, parentAuthSessionID.get())
                    .getAuthenticationSession(client1, tabID.get());
            authSession.getParentSession().restartSession(realm);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionRestart3) -> {
            KeycloakSession currentSession = sessionRestart3;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            ClientModel client1 = realm.getClientByClientId("test-app");

            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, parentAuthSessionID.get());

            assertThat(rootAuthSession.getAuthenticationSession(client1, tabID.get()), nullValue());
            assertThat(rootAuthSession.getTimestamp() > 0, is(true));
        });
    }

    @TestOnServer
    public void testSelectedUserCannotChangeWithoutReset(KeycloakSession serverSession) {
        String[] ids = KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            UserModel first = session.users().addUser(realm, "immutable-first");
            UserModel second = session.users().addUser(realm, "immutable-second");
            RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
            AuthenticationSessionModel authSession = root.createAuthenticationSession(realm.getClientByClientId("test-app"));
            authSession.setAuthenticatedUser(null);
            authSession.setAuthenticatedUser(first);
            authSession.setAuthNote("password-validated", "true");
            authSession.setExecutionStatus("password", AuthenticationSessionModel.ExecutionStatus.SUCCESS);
            return new String[] {root.getId(), authSession.getTabId(), first.getId(), second.getId()};
        });

        KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            AuthenticationSessionModel authSession = root.getAuthenticationSession(realm.getClientByClientId("test-app"), ids[1]);
            UserModel first = session.users().getUserById(realm, ids[2]);
            UserModel second = session.users().getUserById(realm, ids[3]);

            authSession.setAuthenticatedUser(first);
            assertThrows(IllegalStateException.class, () -> authSession.setAuthenticatedUser(second));
            assertThrows(IllegalStateException.class, () -> authSession.setAuthenticatedUser(null));
            assertEquals(first.getId(), authSession.getAuthenticatedUser().getId());
            assertEquals("true", authSession.getAuthNote("password-validated"));
            assertEquals(AuthenticationSessionModel.ExecutionStatus.SUCCESS, authSession.getExecutionStatus().get("password"));
            return null;
        });
    }

    @TestOnServer
    public void testDeletedSelectedUserCannotBeReplacedWithoutReset(KeycloakSession serverSession) {
        String[] ids = KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            UserModel user = session.users().addUser(realm, "deleted-selected-user");
            RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
            AuthenticationSessionModel authSession = root.createAuthenticationSession(realm.getClientByClientId("test-app"));
            authSession.setAuthenticatedUser(user);
            authSession.setExecutionStatus("password", AuthenticationSessionModel.ExecutionStatus.SUCCESS);
            return new String[] {root.getId(), authSession.getTabId(), user.getId()};
        });

        KeycloakModelUtils.runJobInTransaction(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            session.users().removeUser(realm, session.users().getUserById(realm, ids[2]));
        });

        KeycloakModelUtils.runJobInTransaction(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            AuthenticationSessionModel authSession = root.getAuthenticationSession(realm.getClientByClientId("test-app"), ids[1]);
            UserModel replacement = session.users().getUserByUsername(realm, "user2");
            assertNull(authSession.getAuthenticatedUser());
            assertThrows(IllegalStateException.class, () -> authSession.setAuthenticatedUser(replacement));
            assertThrows(IllegalStateException.class, () -> authSession.setAuthenticatedUser(null));
            assertEquals(AuthenticationSessionModel.ExecutionStatus.SUCCESS, authSession.getExecutionStatus().get("password"));

            authSession.resetAuthentication();
            authSession.setAuthenticatedUser(replacement);
            assertEquals(replacement.getId(), authSession.getAuthenticatedUser().getId());
            assertTrue(authSession.getExecutionStatus().isEmpty());
        });
    }

    @TestOnServer
    @SuppressWarnings("deprecation")
    public void testClearUserResetsFlowAndDiscardsAttachedUserSession(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("test");
        session.getContext().setRealm(realm);
        UserModel user = session.users().getUserByUsername(realm, "user1");
        AuthenticationSessionModel authSession = session.authenticationSessions().createRootAuthenticationSession(realm)
                .createAuthenticationSession(realm.getClientByClientId("test-app"));
        authSession.setAuthenticatedUser(user);
        authSession.setExecutionStatus("password", AuthenticationSessionModel.ExecutionStatus.SUCCESS);
        authSession.setAuthNote(AuthenticationManager.PASSWORD_VALIDATED, "true");
        authSession.setUserSessionNote("loa-map", "previous");
        authSession.addRequiredAction(UserModel.RequiredAction.UPDATE_PASSWORD);
        authSession.setClientNote("state", "request-state");
        AuthenticationProcessor processor = new AuthenticationProcessor().setSession(session).setRealm(realm)
                .setAuthenticationSession(authSession).setFlowPath(LoginActionsService.AUTHENTICATE_PATH);
        AuthenticationProcessor.Result context = processor.createAuthenticatorContext(null, null, List.of());
        UserSessionModel userSession = session.sessions().createUserSession(null, realm, user, user.getUsername(), "127.0.0.1",
                "form", false, null, null, UserSessionModel.SessionPersistenceState.TRANSIENT);
        context.attachUserSession(userSession);
        session.getContext().setUserSession(userSession);

        context.clearUser();

        assertNull(context.getUser());
        assertNull(processor.getUserSession());
        assertNull(session.getContext().getUserSession());
        assertTrue(authSession.getExecutionStatus().isEmpty());
        assertTrue(authSession.getUserSessionNotes().isEmpty());
        assertTrue(authSession.getRequiredActions().isEmpty());
        assertNull(authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
        assertEquals("request-state", authSession.getClientNote("state"));
        assertEquals(CommonClientSessionModel.Action.AUTHENTICATE.name(), authSession.getAction());
        assertEquals(LoginActionsService.AUTHENTICATE_PATH, authSession.getAuthNote(AuthenticationProcessor.CURRENT_FLOW_PATH));
        assertEquals(FlowStatus.FLOW_RESET, context.getStatus());

        context.setUser(session.users().getUserByUsername(realm, "user2"));
        context.success("password");
        assertEquals(FlowStatus.FLOW_RESET, context.getStatus());
        context.attempted();
        assertEquals(FlowStatus.FLOW_RESET, context.getStatus());
        context.failure(AuthenticationFlowError.INVALID_CREDENTIALS);
        assertEquals(FlowStatus.FLOW_RESET, context.getStatus());

        processor.resetFlow();
        assertNull(context.getUser());
        assertTrue(authSession.getExecutionStatus().isEmpty());
        assertTrue(authSession.getUserSessionNotes().isEmpty());
    }

    @TestOnServer
    public void testUsernameValidationCannotReuseSelectedUsersPasswordSuccess(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("test");
        session.getContext().setRealm(realm);
        UserModel selected = session.users().getUserByUsername(realm, "user1");
        AuthenticationSessionModel authSession = session.authenticationSessions().createRootAuthenticationSession(realm)
                .createAuthenticationSession(realm.getClientByClientId("test-app"));
        authSession.setAuthenticatedUser(selected);
        authSession.setExecutionStatus("password", AuthenticationSessionModel.ExecutionStatus.SUCCESS);
        authSession.setAuthNote(AuthenticationManager.PASSWORD_VALIDATED, "true");
        AuthenticationProcessor processor = new AuthenticationProcessor().setSession(session).setRealm(realm)
                .setAuthenticationSession(authSession).setEventBuilder(new EventBuilder(realm, session, session.getContext().getConnection()));
        AuthenticationProcessor.Result context = processor.createAuthenticatorContext(null, null, List.of());
        MultivaluedMap<String, String> formData = new MultivaluedHashMap<>();
        formData.add("username", "user2");
        formData.add("password", "submitted-password");
        UsernameForm authenticator = new UsernameForm();

        AuthenticationFlowException usernameError = assertThrows(AuthenticationFlowException.class,
                () -> authenticator.validateUser(context, formData));
        AuthenticationFlowException passwordError = assertThrows(AuthenticationFlowException.class,
                () -> authenticator.validateUserAndPassword(context, formData));

        assertEquals(AuthenticationFlowError.USER_CONFLICT, usernameError.getError());
        assertEquals(AuthenticationFlowError.USER_CONFLICT, passwordError.getError());
        assertEquals(selected.getId(), authSession.getAuthenticatedUser().getId());
        assertEquals(AuthenticationSessionModel.ExecutionStatus.SUCCESS, authSession.getExecutionStatus().get("password"));
        assertEquals("true", authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
    }

    @TestOnServer
    public void testResetAuthenticationClearsProgressOnlyForSelectedTab(KeycloakSession serverSession) {
        String[] ids = KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            UserModel first = session.users().addUser(realm, "reset-first");
            UserModel second = session.users().addUser(realm, "reset-second");
            RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
            ClientModel client = realm.getClientByClientId("test-app");
            AuthenticationSessionModel authSession = root.createAuthenticationSession(client);
            AuthenticationSessionModel sibling = root.createAuthenticationSession(client);
            authSession.setAuthenticatedUser(first);
            authSession.setAuthNote("password-validated", "true");
            authSession.setUserSessionNote("loa-map", "previous");
            authSession.setExecutionStatus("password", AuthenticationSessionModel.ExecutionStatus.SUCCESS);
            authSession.addRequiredAction(UserModel.RequiredAction.UPDATE_PASSWORD);
            authSession.addRequiredAction(UserModel.RequiredAction.VERIFY_EMAIL);
            authSession.setClientNote("state", "request-state");
            sibling.setAuthenticatedUser(first);
            sibling.setAuthNote("sibling", "preserved");

            authSession.resetAuthentication();
            assertNull(authSession.getAuthenticatedUser());
            assertTrue(authSession.getExecutionStatus().isEmpty());
            assertTrue(authSession.getUserSessionNotes().isEmpty());
            assertTrue(authSession.getRequiredActions().isEmpty());
            assertNull(authSession.getAuthNote("password-validated"));
            authSession.setAuthenticatedUser(second);
            return new String[] {root.getId(), authSession.getTabId(), sibling.getTabId(), first.getId(), second.getId()};
        });

        KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            ClientModel client = realm.getClientByClientId("test-app");
            AuthenticationSessionModel authSession = root.getAuthenticationSession(client, ids[1]);
            AuthenticationSessionModel sibling = root.getAuthenticationSession(client, ids[2]);
            assertEquals(ids[4], authSession.getAuthenticatedUser().getId());
            assertNull(authSession.getAuthNote("password-validated"));
            assertTrue(authSession.getExecutionStatus().isEmpty());
            assertTrue(authSession.getUserSessionNotes().isEmpty());
            assertTrue(authSession.getRequiredActions().isEmpty());
            assertEquals("request-state", authSession.getClientNote("state"));
            assertEquals(ids[3], sibling.getAuthenticatedUser().getId());
            assertEquals("preserved", sibling.getAuthNote("sibling"));
            return null;
        });
    }

    @TestOnServer
    public void testLightweightUsersRemainIsolatedAfterReset(KeycloakSession serverSession) {
        String[] ids = KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
            ClientModel client = realm.getClientByClientId("test-app");
            AuthenticationSessionModel first = root.createAuthenticationSession(client);
            AuthenticationSessionModel second = root.createAuthenticationSession(client);
            LightweightUserAdapter firstUser = new LightweightUserAdapter(session, realm, "first-tab");
            LightweightUserAdapter secondUser = new LightweightUserAdapter(session, realm, "second-tab");
            first.setAuthenticatedUser(firstUser);
            second.setAuthenticatedUser(secondUser);
            assertThrows(IllegalStateException.class, () -> first.setAuthenticatedUser(secondUser));
            assertThrows(IllegalStateException.class, () -> first.setAuthenticatedUser(null));
            assertSame(firstUser, first.getAuthenticatedUser());
            assertSame(secondUser, second.getAuthenticatedUser());
            return new String[] {root.getId(), first.getTabId(), second.getTabId()};
        });

        KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            ClientModel client = realm.getClientByClientId("test-app");
            AuthenticationSessionModel first = root.getAuthenticationSession(client, ids[1]);
            AuthenticationSessionModel second = root.getAuthenticationSession(client, ids[2]);
            UserModel firstUser = first.getAuthenticatedUser();
            UserModel secondUser = second.getAuthenticatedUser();
            assertEquals(LightweightUserAdapter.ID_PREFIX + "first-tab", firstUser.getId());
            assertEquals(LightweightUserAdapter.ID_PREFIX + "second-tab", secondUser.getId());
            secondUser.setEmail("second@example.org");
            String secondUserNote = second.getUserSessionNotes().get(Constants.SESSION_NOTE_LIGHTWEIGHT_USER);

            first.resetAuthentication();
            assertNull(first.getAuthenticatedUser());
            firstUser.setEmail("stale@example.org");
            assertTrue(first.getUserSessionNotes().isEmpty());

            LightweightUserAdapter replacement = new LightweightUserAdapter(session, realm, "first-tab");
            first.setAuthenticatedUser(replacement);
            replacement.setEmail("replacement@example.org");
            String replacementNote = first.getUserSessionNotes().get(Constants.SESSION_NOTE_LIGHTWEIGHT_USER);
            firstUser.setEmail("stale-again@example.org");
            assertSame(replacement, first.getAuthenticatedUser());
            assertEquals(replacementNote, first.getUserSessionNotes().get(Constants.SESSION_NOTE_LIGHTWEIGHT_USER));
            assertSame(secondUser, second.getAuthenticatedUser());
            assertEquals(secondUserNote, second.getUserSessionNotes().get(Constants.SESSION_NOTE_LIGHTWEIGHT_USER));
            return null;
        });

        KeycloakModelUtils.runJobInTransactionWithResult(serverSession.getKeycloakSessionFactory(), session -> {
            RealmModel realm = session.realms().getRealmByName("test");
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            ClientModel client = realm.getClientByClientId("test-app");
            AuthenticationSessionModel first = root.getAuthenticationSession(client, ids[1]);
            AuthenticationSessionModel second = root.getAuthenticationSession(client, ids[2]);
            assertEquals(LightweightUserAdapter.ID_PREFIX + "first-tab", first.getAuthenticatedUser().getId());
            assertEquals("replacement@example.org", first.getAuthenticatedUser().getEmail());
            assertEquals(LightweightUserAdapter.ID_PREFIX + "second-tab", second.getAuthenticatedUser().getId());
            assertEquals("second@example.org", second.getAuthenticatedUser().getEmail());
            return null;
        });
    }

    @TestOnServer
    public void testExpiredAuthSessions(KeycloakSession session) {
        assumeFalse(InfinispanUtils.isRemoteInfinispan());
        InfinispanTimeUtil.enableTestingTimeService(session);
        AtomicReference<String> authSessionID = new AtomicReference<>();

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), mainSession -> {
                try {
                    // AccessCodeLifespan = 10 ; AccessCodeLifespanUserAction = 10 ; AccessCodeLifespanLogin = 30
                    setAccessCodeLifespan(mainSession, 10, 10, 30);

                    createAuthSession(mainSession, authSessionID);
                    testExpiredOffset(mainSession, 25, false, authSessionID.get());
                    testExpiredOffset(mainSession, 35, true, authSessionID.get());

                    // AccessCodeLifespan = Not set ; AccessCodeLifespanUserAction = 10 ; AccessCodeLifespanLogin = Not set
                    setAccessCodeLifespan(mainSession, -1, 40, -1);

                    createAuthSession(mainSession, authSessionID);
                    testExpiredOffset(mainSession, 35, false, authSessionID.get());
                    testExpiredOffset(mainSession, 45, true, authSessionID.get());

                    // AccessCodeLifespan = 50 ; AccessCodeLifespanUserAction = Not set ; AccessCodeLifespanLogin = Not set
                    setAccessCodeLifespan(mainSession, 50, -1, -1);

                    createAuthSession(mainSession, authSessionID);
                    testExpiredOffset(mainSession, 45, false, authSessionID.get());
                    testExpiredOffset(mainSession, 55, true, authSessionID.get());

                } finally {
                    Time.setOffset(0);
                    session.getKeycloakSessionFactory().publish(new ResetTimeOffsetEvent());
                    setAccessCodeLifespan(mainSession, 60, 300, 1800);
                }
            });
        } finally {
            InfinispanTimeUtil.disableTestingTimeService(session);
        }
    }

    @TestOnServer
    public void testOnRealmRemoved(KeycloakSession session) {
        AtomicReference<String> authSessionID = new AtomicReference<>();
        AtomicReference<String> authSessionID2 = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved1) -> {
            KeycloakSession currentSession = sesRealmRemoved1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            RealmModel fooRealm = currentSession.realms().createRealm("foo-realm");
            fooRealm.setDefaultRole(currentSession.roles().addRealmRole(fooRealm, Constants.DEFAULT_ROLES_ROLE_PREFIX  + "-" + fooRealm.getName()));
            fooRealm.setAccessCodeLifespanLogin(1800);
            fooRealm.addClient("foo-client");

            authSessionID.set(currentSession.authenticationSessions().createRootAuthenticationSession(realm).getId());
            authSessionID2.set(currentSession.authenticationSessions().createRootAuthenticationSession(fooRealm).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved2) -> {
            KeycloakSession currentSession = sesRealmRemoved2;
            RealmModel fooRealm = currentSession.realms().getRealmByName("foo-realm");
            currentSession.getContext().setRealm(fooRealm);
            new RealmManager(currentSession).removeRealm(fooRealm);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved3) -> {
            KeycloakSession currentSession = sesRealmRemoved3;
            RealmModel realm = currentSession.realms().getRealmByName("test");

            RootAuthenticationSessionModel authSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get());

            assertThat(authSession, notNullValue());
            assertThat(currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID2.get()), nullValue());
        });
    }

    @TestOnServer
    public void testOnClientRemoved(KeycloakSession session) {
        AtomicReference<String> tab1ID = new AtomicReference<>();
        AtomicReference<String> tab2ID = new AtomicReference<>();
        AtomicReference<String> authSessionID = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved1) -> {
            KeycloakSession currentSession = sesRealmRemoved1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            authSessionID.set(currentSession.authenticationSessions().createRootAuthenticationSession(realm).getId());

            AuthenticationSessionModel authSession1 = currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get()).createAuthenticationSession(realm.getClientByClientId("test-app"));
            AuthenticationSessionModel authSession2 = currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get()).createAuthenticationSession(realm.getClientByClientId("third-party"));
            tab1ID.set(authSession1.getTabId());
            tab2ID.set(authSession2.getTabId());

            authSession1.setAuthNote("foo", "bar");
            authSession2.setAuthNote("foo", "baz");
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved1) -> {
            KeycloakSession currentSession = sesRealmRemoved1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get());

            assertThat(rootAuthSession.getAuthenticationSessions().size(), is(2));
            assertThat(rootAuthSession.getAuthenticationSession(realm.getClientByClientId("test-app"), tab1ID.get()).getAuthNote("foo"), is("bar"));
            assertThat(rootAuthSession.getAuthenticationSession(realm.getClientByClientId("third-party"), tab2ID.get()).getAuthNote("foo"), is("baz"));

            new ClientManager(new RealmManager(currentSession)).removeClient(realm, realm.getClientByClientId("third-party"));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sesRealmRemoved1) -> {
            KeycloakSession currentSession = sesRealmRemoved1;
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            RootAuthenticationSessionModel rootAuthSession = currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get());

            assertThat(rootAuthSession.getAuthenticationSession(realm.getClientByClientId("test-app"), tab1ID.get()).getAuthNote("foo"), is("bar"));
            assertThat(rootAuthSession.getAuthenticationSession(realm.getClientByClientId("third-party"), tab2ID.get()), nullValue());

            // Revert client
            realm.addClient("third-party");
        });
    }

    private void testAuthenticationSession(AuthenticationSessionModel authSession, String expectedClientId, String expectedUserId, String expectedAction) {
        assertThat(authSession.getClient().getId(), is(expectedClientId));

        if (expectedUserId == null) {
            assertThat(authSession.getAuthenticatedUser(), nullValue());
        } else {
            assertThat(authSession.getAuthenticatedUser().getId(), is(expectedUserId));
        }

        if (expectedAction == null) {
            assertThat(authSession.getAction(), nullValue());
        } else {
            assertThat(authSession.getAction(), is(expectedAction));
        }
    }

    @TestOnServer
    public void testNearMissAuthSessionSurvivesCoarseExpiration(KeycloakSession session) {
        assumeTrue(Profile.isFeatureEnabled(Profile.Feature.STATELESS));
        InfinispanTimeUtil.enableTestingTimeService(session);

        try {
            AtomicReference<String> authSessionID = new AtomicReference<>();

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                // lifespan = 100 → granularity = 50
                realm.setAccessCodeLifespan(10);
                realm.setAccessCodeLifespanUserAction(10);
                realm.setAccessCodeLifespanLogin(100);
            });

            // Step 1: Create session at base time
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                Time.setOffset(0);
                authSessionID.set(s.authenticationSessions().createRootAuthenticationSession(realm).getId());
            });

            // Step 2: Refresh timestamp at +25 (middle of first 50-second coarse bucket).
            // The coarse value stays at the original value.
            Time.setOffset(25);
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                RootAuthenticationSessionModel rootAuth = s.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get());
                assertThat(rootAuth, notNullValue());
                rootAuth.setTimestamp(Time.currentTime());
            });

            // Verify precondition: coarse < timestamp (the near-miss setup)
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                var em = s.getProvider(JpaConnectionProvider.class).getEntityManager();
                var entity = em.find(RootAuthenticationSessionEntity.class, authSessionID.get());
                assertThat("Entity should exist", entity, notNullValue());
                assertThat("Precondition: timestampCoarse should be less than timestamp",
                        entity.getTimestampCoarse() < entity.getTimestamp(), is(true));
            });

            // Step 3: At +112, threshold = T0+12. coarse = T0 < T0+12 (candidate), but
            // timestamp = T0+25 > T0+12 (near-miss). Session survives, coarse corrected.
            Time.setOffset(112);
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                AuthenticationSessionExpirationAction.INSTANCE.removeExpired(s, realm.getId(), Time.currentTime(), Integer.MAX_VALUE, removed -> {});
            });

            // Verify: session survived, and coarse was corrected to equal timestamp
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                var em = s.getProvider(JpaConnectionProvider.class).getEntityManager();
                var entity = em.find(RootAuthenticationSessionEntity.class, authSessionID.get());
                assertThat("Near-miss session should survive the first expiration pass", entity, notNullValue());
                assertThat("Coarse should be corrected to equal timestamp",
                        entity.getTimestampCoarse(), is(entity.getTimestamp()));
            });

            // Step 4: Run expiration again at the same time. Coarse is now corrected to the
            // exact timestamp, which is above the threshold. Session still survives.
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                AuthenticationSessionExpirationAction.INSTANCE.removeExpired(s, realm.getId(), Time.currentTime(), Integer.MAX_VALUE, removed -> {});
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                assertThat("Session should still exist after second expiration pass",
                        s.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get()), notNullValue());
            });

            // Step 5: At +135, threshold = T0+35 > timestamp T0+25. Truly expired. Deleted.
            Time.setOffset(135);
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                AuthenticationSessionExpirationAction.INSTANCE.removeExpired(s, realm.getId(), Time.currentTime(), Integer.MAX_VALUE, removed -> {});
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                assertThat("Session should be deleted after truly expiring",
                        s.authenticationSessions().getRootAuthenticationSession(realm, authSessionID.get()), nullValue());
            });
        } finally {
            Time.setOffset(0);
            session.getKeycloakSessionFactory().publish(new ResetTimeOffsetEvent());
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                RealmModel realm = s.realms().getRealmByName("test");
                realm.setAccessCodeLifespan(60);
                realm.setAccessCodeLifespanUserAction(300);
                realm.setAccessCodeLifespanLogin(1800);
            });
            InfinispanTimeUtil.disableTestingTimeService(session);
        }
    }

    private void createAuthSession(KeycloakSession session, AtomicReference<String> authSessionID) {

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession createAuthSession) -> {
            KeycloakSession currentSession = createAuthSession;
            RealmModel realm = currentSession.realms().getRealmByName("test");

            Time.setOffset(0);
            authSessionID.set(currentSession.authenticationSessions().createRootAuthenticationSession(realm).getId());
        });
    }

    private void testExpiredOffset(KeycloakSession session, int offset, boolean isSessionNull, String authSessionID) {

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionExp) -> {
            KeycloakSession currentSession = sessionExp;
            RealmModel realm = currentSession.realms().getRealmByName("test");

            Time.setOffset(offset);
            currentSession.authenticationSessions().removeExpired(realm);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionExpVerify) -> {
            KeycloakSession currentSession = sessionExpVerify;
            RealmModel realm = currentSession.realms().getRealmByName("test");

            if (isSessionNull)
                assertThat(currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID), nullValue());
            else
                assertThat(currentSession.authenticationSessions().getRootAuthenticationSession(realm, authSessionID), notNullValue());
        });
    }

    // If parameter is -1, then the parameter won't change.
    private void setAccessCodeLifespan(KeycloakSession session, int lifespan, int lifespanUserAction, int lifespanLogin) {

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionLifespan) -> {
            KeycloakSession currentSession = sessionLifespan;
            RealmModel realm = currentSession.realms().getRealmByName("test");

            if (lifespan != -1)
                realm.setAccessCodeLifespan(lifespan);

            if (lifespanUserAction != -1)
                realm.setAccessCodeLifespanUserAction(lifespanUserAction);

            if (lifespanLogin != -1)
                realm.setAccessCodeLifespanLogin(lifespanLogin);
        });
    }

    public static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.TRANSIENT_USERS);
        }
    }

    private static final class AuthenticationSessionProviderRealm implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("test");
            realm.users(UserBuilder.create("user1").email("user1@localhost"));
            realm.users(UserBuilder.create("user2").email("user2@localhost"));
            realm.clients(ClientBuilder.create("test-app"));
            realm.clients(ClientBuilder.create("third-party"));
            return realm;
        }
    }

}
