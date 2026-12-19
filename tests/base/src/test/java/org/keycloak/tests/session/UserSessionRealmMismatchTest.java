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
package org.keycloak.tests.session;

import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@KeycloakIntegrationTest
public class UserSessionRealmMismatchTest {

    private static final String USERNAME = "alice";
    private static final String OTHER_REALM = "master";

    @InjectRealm(config = TestRealmConfig.class)
    ManagedRealm realm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void repeatedReadThroughAnotherRealmKeepsSession() {
        String sessionId = createUserSession();

        runOnServer.run(session -> {
            RealmModel otherRealm = session.realms().getRealmByName(OTHER_REALM);
            assertNull(session.sessions().getUserSession(otherRealm, sessionId));
            // the second read in the same transaction must not find the session either, nor remove it
            assertNull(session.sessions().getUserSession(otherRealm, sessionId));
        });

        assertSessionExists(sessionId);
    }

    @Test
    public void readThroughAnotherRealmAfterOwnRealmKeepsSession() {
        String sessionId = createUserSession();

        runOnServer.run(session -> {
            RealmModel currentRealm = session.getContext().getRealm();
            RealmModel otherRealm = session.realms().getRealmByName(OTHER_REALM);
            assertNotNull(session.sessions().getUserSession(currentRealm, sessionId));
            assertNull(session.sessions().getUserSession(otherRealm, sessionId));
        });

        assertSessionExists(sessionId);
    }

    private String createUserSession() {
        return runOnServer.fetchString(session -> {
            RealmModel currentRealm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(currentRealm, USERNAME);
            return session.sessions().createUserSession(null, currentRealm, user, USERNAME, "127.0.0.1", "form",
                    false, null, null, UserSessionModel.SessionPersistenceState.PERSISTENT).getId();
        });
    }

    private void assertSessionExists(String sessionId) {
        runOnServer.run(session -> {
            RealmModel currentRealm = session.getContext().getRealm();
            assertNotNull(session.sessions().getUserSession(currentRealm, sessionId));
        });
    }

    public static class TestRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.users(UserBuilder.create(USERNAME).password("password"));
        }
    }
}
