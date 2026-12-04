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
package org.keycloak.tests.forms;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.keycloak.authentication.authenticators.access.DenyAccessAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.annotations.TestSetup;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.ErrorPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testsuite.util.FlowUtil;

import org.junit.jupiter.api.Test;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

@KeycloakIntegrationTest
public class DenyAccessBruteForceTest {

    private static final int BRUTE_FORCE_FAILURE_FACTOR = 3;
    private static final String DENY_ACCESS_FLOW = "deny-access-browser";

    @InjectRealm(config = BruteForceRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectUser(ref = "denied", config = DeniedUserConfig.class)
    ManagedUser deniedUser;

    @InjectUser(ref = "marker", config = MarkerUserConfig.class)
    ManagedUser markerUser;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    ErrorPage errorPage;

    @TestSetup
    public void configureDenyAccessAfterPassword() {
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session).copyBrowserFlow(DENY_ACCESS_FLOW));
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session)
                .selectFlow(DENY_ACCESS_FLOW)
                .inForms(forms -> forms
                        .clear()
                        .addAuthenticatorExecution(AuthenticationExecutionModel.Requirement.REQUIRED, UsernamePasswordFormFactory.PROVIDER_ID)
                        .addAuthenticatorExecution(AuthenticationExecutionModel.Requirement.REQUIRED, DenyAccessAuthenticatorFactory.PROVIDER_ID))
                .defineAsBrowserFlow());
    }

    @Test
    public void testDenyAccessDoesNotTriggerBruteForceLockout() {
        for (int i = 0; i <= BRUTE_FORCE_FAILURE_FACTOR + 3; i++) {
            oauth.openLoginForm();
            loginPage.fillLogin(deniedUser.getUsername(), deniedUser.getPassword());
            loginPage.submit();
            errorPage.assertCurrent();
            assertEquals("Access denied", errorPage.getError());
        }

        // Brute-force processing is async: a recorded failure of another user shows the queue has caught up
        oauth.doPasswordGrantRequest(markerUser.getUsername(), "wrong-password");
        await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .untilAsserted(() -> assertEquals(1,
                        managedRealm.admin().attackDetection().bruteForceUserStatus(markerUser.getId()).get("numFailures")));

        Map<String, Object> status = managedRealm.admin().attackDetection().bruteForceUserStatus(deniedUser.getId());
        assertEquals(Boolean.FALSE, status.get("disabled"), "User should not be brute force locked out");
        assertEquals(0, status.get("numFailures"), "No failures should be recorded");
    }

    public static class BruteForceRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.bruteForceProtected(true).failureFactor(BRUTE_FORCE_FAILURE_FACTOR);
        }
    }

    public static class DeniedUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("denied-user").password("password").email("denied@localhost").name("Denied", "User");
        }
    }

    public static class MarkerUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("marker-user").password("password").email("marker@localhost").name("Marker", "User");
        }
    }
}
