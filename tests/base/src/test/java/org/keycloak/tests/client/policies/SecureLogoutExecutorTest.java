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
package org.keycloak.tests.client.policies;

import java.util.Map;

import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.SecureLogoutExecutor;
import org.keycloak.services.clientpolicy.executor.SecureLogoutExecutorFactory;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.TestApp;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectTestApp;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RepresentationUtils;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LogoutConfirmPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebElement;

import static org.keycloak.tests.utils.ClientPoliciesUtil.createAnyClientConditionConfig;

import static org.junit.jupiter.api.Assertions.assertFalse;

@KeycloakIntegrationTest
public class SecureLogoutExecutorTest extends AbstractClientPoliciesTest {

    private static final String LOGOUT_REJECTED = "Front-channel logout is not allowed for this client";

    @InjectRealm
    ManagedRealm realm;

    @InjectUser(config = TestUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectTestApp
    TestApp testApp;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectEvents
    Events events;

    @InjectPage
    LogoutConfirmPage logoutConfirmPage;

    @BeforeEach
    void configureSecureLogout() throws Exception {
        realm.admin().logoutAll();
        driver.driver().manage().deleteAllCookies();
        setupSecureLogoutPolicy(true);

        ClientRepresentation original = oauth.clientResource().toRepresentation();
        realm.cleanup().add(r -> r.clients().get(original.getId()).update(original));
        ClientRepresentation client = RepresentationUtils.clone(original);
        client.setFrontchannelLogout(true);
        OIDCAdvancedConfigWrapper.fromClientRepresentation(client).setFrontChannelLogoutUrl(testApp.getFrontChannelLogoutUri());
        oauth.clientResource().update(client);

        setupSecureLogoutPolicy(false);
    }

    @Test
    void rpInitiatedPostLogoutIsRejected() {
        AccessTokenResponse tokens = login();
        events.clear();

        postLogout(Map.of(OIDCLoginProtocol.ID_TOKEN_HINT, tokens.getIdToken()));

        assertLogoutRejected();
    }

    @Test
    void logoutConfirmationPostIsRejected() {
        login();
        oauth.logoutForm().withClientId().open();
        logoutConfirmPage.assertCurrent();
        events.clear();

        logoutConfirmPage.confirmLogout();

        assertLogoutRejected();
    }

    private AccessTokenResponse login() {
        oauth.doLogin(user.getUsername(), user.getPassword());
        return oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
    }

    private void setupSecureLogoutPolicy(boolean allowFrontChannelLogout) throws Exception {
        SecureLogoutExecutor.Configuration config = new SecureLogoutExecutor.Configuration();
        config.setAllowFrontChannelLogout(allowFrontChannelLogout);
        setupPolicy(realm, SecureLogoutExecutorFactory.PROVIDER_ID, config,
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());
    }

    private void postLogout(Map<String, String> params) {
        WebElement page = driver.findElement(By.tagName("html"));
        ((JavascriptExecutor) driver.driver()).executeScript(
                "var params = arguments[1];" +
                "var form = document.createElement('form');" +
                "form.method = 'POST';" +
                "form.action = arguments[0];" +
                "Object.keys(params).forEach(function (name) {" +
                "  var input = document.createElement('input');" +
                "  input.type = 'hidden';" +
                "  input.name = name;" +
                "  input.value = params[name];" +
                "  form.appendChild(input);" +
                "});" +
                "document.body.appendChild(form);" +
                "form.submit();",
                oauth.getEndpoints().getLogout(), params);
        driver.waiting().waitUntilStale(page);
    }

    private void assertLogoutRejected() {
        EventAssertion.assertError(events.poll())
                .type(EventType.LOGOUT_ERROR)
                .error(Errors.INVALID_REGISTRATION)
                .details(Details.CLIENT_POLICY_ERROR_DETAIL, LOGOUT_REJECTED);
        assertFalse(user.admin().getUserSessions().isEmpty());
    }

    public static class TestUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("secure-logout-user")
                    .email("secure-logout-user@localhost")
                    .password("password")
                    .name("Secure", "Logout");
        }
    }
}
