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

package org.keycloak.tests.loginfailures;

import java.util.Map;

import org.keycloak.OAuthErrorException;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@KeycloakIntegrationTest
public class BruteForceUserWithoutPasswordTest {

    private static final int FAILURE_FACTOR = 2;
    private static final String USER_WITHOUT_PASSWORD = "no-password-user";
    private static final String USER_WITH_PASSWORD = "password-user";
    private static final String PASSWORD = "correct-password";

    @InjectRealm(config = BruteForceRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @Test
    public void passwordGrantDoesNotCountFailuresForUserWithoutPassword() {
        for (int i = 0; i <= FAILURE_FACTOR; i++) {
            assertInvalidGrant(oauth.doPasswordGrantRequest(USER_WITHOUT_PASSWORD, "wrong-password"));
        }

        assertBruteForceStatus(USER_WITHOUT_PASSWORD, 0, false);
    }

    @Test
    public void passwordGrantCountsFailuresForUserWithPassword() {
        for (int i = 0; i < FAILURE_FACTOR; i++) {
            assertInvalidGrant(oauth.doPasswordGrantRequest(USER_WITH_PASSWORD, "wrong-password"));
        }

        assertBruteForceStatus(USER_WITH_PASSWORD, FAILURE_FACTOR, true);
    }

    @Test
    public void loginFormDoesNotCountFailuresForUserWithoutPassword() {
        for (int i = 0; i <= FAILURE_FACTOR; i++) {
            submitWrongPassword(USER_WITHOUT_PASSWORD);
        }

        assertBruteForceStatus(USER_WITHOUT_PASSWORD, 0, false);
    }

    @Test
    public void loginFormCountsFailuresForUserWithPassword() {
        for (int i = 0; i < FAILURE_FACTOR; i++) {
            submitWrongPassword(USER_WITH_PASSWORD);
        }

        assertBruteForceStatus(USER_WITH_PASSWORD, FAILURE_FACTOR, true);
    }

    private void submitWrongPassword(String username) {
        oauth.openLoginForm();
        loginPage.fillLogin(username, "wrong-password");
        loginPage.submit();
        loginPage.waitForUsernameInputError("Invalid username or password.");
    }

    private static void assertInvalidGrant(AccessTokenResponse response) {
        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, response.getError());
        assertEquals("Invalid user credentials", response.getErrorDescription());
    }

    private void assertBruteForceStatus(String username, int expectedFailures, boolean expectedDisabled) {
        String userId = realm.admin().users().searchByUsername(username, true).get(0).getId();
        Map<String, Object> status = realm.admin().attackDetection().bruteForceUserStatus(userId);
        assertEquals(expectedFailures, status.get("numFailures"));
        assertEquals(expectedDisabled, status.get("disabled"));
    }

    public static class BruteForceRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.bruteForceProtected(true)
                    .failureFactor(FAILURE_FACTOR)
                    .permanentLockout(false)
                    .users(UserBuilder.create(USER_WITHOUT_PASSWORD)
                                    .email(USER_WITHOUT_PASSWORD + "@localhost")
                                    .name("No", "Password"),
                            UserBuilder.create(USER_WITH_PASSWORD)
                                    .password(PASSWORD)
                                    .email(USER_WITH_PASSWORD + "@localhost")
                                    .name("With", "Password"));
        }
    }
}
