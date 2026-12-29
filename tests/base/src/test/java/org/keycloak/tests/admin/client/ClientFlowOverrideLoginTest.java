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

package org.keycloak.tests.admin.client;

import org.keycloak.OAuthErrorException;
import org.keycloak.models.AuthenticationFlowBindings;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.representations.AccessToken;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Tests clients with a client authentication flow as flow override, stored before such overrides were rejected.
 */
@KeycloakIntegrationTest
public class ClientFlowOverrideLoginTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = LoginUserConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedUser user;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void testBrowserLoginUsesFlowOfRealm() {
        storeClientAuthenticationFlow(AuthenticationFlowBindings.BROWSER_BINDING);

        oauth.openLoginForm();
        loginPage.assertCurrent();
        loginPage.fillLogin(user.getUsername(), user.getPassword());
        loginPage.submit();

        AccessTokenResponse response = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertNotNull(response.getAccessToken(), response.getErrorDescription());
        assertEquals(user.getId(), oauth.parseToken(response.getAccessToken(), AccessToken.class).getSubject());
    }

    @Test
    public void testDirectGrantUsesFlowOfRealm() {
        storeClientAuthenticationFlow(AuthenticationFlowBindings.DIRECT_GRANT_BINDING);

        AccessTokenResponse response = oauth.doPasswordGrantRequest(user.getUsername(), "invalid");
        assertNull(response.getAccessToken());
        assertEquals(OAuthErrorException.INVALID_GRANT, response.getError());

        response = oauth.doPasswordGrantRequest(user.getUsername(), user.getPassword());
        assertNotNull(response.getAccessToken(), response.getErrorDescription());
    }

    private void storeClientAuthenticationFlow(String binding) {
        String realmName = realm.getName();
        String clientId = oauth.getClientId();

        // skips the validation of the client
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            String flowId = realm.getFlowByAlias(DefaultAuthenticationFlows.CLIENT_AUTHENTICATION_FLOW).getId();
            realm.getClientByClientId(clientId).setAuthenticationFlowBindingOverride(binding, flowId);
        });
    }

    public static class LoginUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("login-user")
                    .name("Login", "User")
                    .email("login-user@localhost")
                    .password("password");
        }
    }
}
