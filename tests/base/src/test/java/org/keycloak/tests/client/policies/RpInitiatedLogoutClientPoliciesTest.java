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

import java.util.List;

import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.ClientPolicyConditionConfigurationRepresentation;
import org.keycloak.services.clientpolicy.ClientPolicyEvent;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.condition.ClientAccessTypeConditionFactory;
import org.keycloak.services.clientpolicy.executor.RejectRequestExecutorFactory;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.tests.providers.client.policies.TrackEventsClientPolicyExecutor;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.keycloak.tests.utils.ClientPoliciesUtil.createClientAccessTypeConditionConfig;

/**
 * Client policies are applied to OpenID Connect RP-Initiated Logout requests.
 */
@KeycloakIntegrationTest(config = RpInitiatedLogoutClientPoliciesTest.CustomProvidersServerConfig.class)
public class RpInitiatedLogoutClientPoliciesTest extends AbstractClientPoliciesTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectUser(config = TestUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectEvents
    Events events;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.client.policies", "org.keycloak.tests.providers.client.policies"})
    RunOnServerClient runOnServer;

    @AfterEach
    public void logoutUser() {
        // a request rejected by a policy leaves the user logged in, do not leak the SSO session to the next test
        user.admin().logout();
    }

    @Test
    public void rejectedByPolicyWithIdTokenHint() throws Exception {
        String idToken = login();
        setupRejectingPolicy(AnyClientConditionFactory.PROVIDER_ID, new ClientPolicyConditionConfigurationRepresentation());

        events.clear();
        oauth.logoutForm().idTokenHint(idToken).open();

        Assertions.assertTrue(driver.driver().getPageSource().contains("Request not allowed"));
        EventAssertion.assertError(events.poll())
                .type(EventType.LOGOUT_ERROR)
                .clientId(oauth.getClientId())
                .error(Errors.INVALID_REQUEST)
                .details(Details.REASON, Details.CLIENT_POLICY_ERROR);

        // the user was not logged out
        Assertions.assertEquals(1, userSessionCount());
    }

    @Test
    public void rejectedByPolicyWithClientIdOnly() throws Exception {
        login();
        setupRejectingPolicy(AnyClientConditionFactory.PROVIDER_ID, new ClientPolicyConditionConfigurationRepresentation());

        events.clear();
        oauth.logoutForm().withClientId().open();

        // the policy is applied before the logout confirmation page is shown
        Assertions.assertTrue(driver.driver().getPageSource().contains("Request not allowed"));
        EventAssertion.assertError(events.poll())
                .type(EventType.LOGOUT_ERROR)
                .error(Errors.INVALID_REQUEST)
                .details(Details.REASON, Details.CLIENT_POLICY_ERROR);
        Assertions.assertEquals(1, userSessionCount());
    }

    @Test
    public void notRejectedWhenPolicyConditionDoesNotMatch() throws Exception {
        String idToken = login();
        // the client is confidential
        setupRejectingPolicy(ClientAccessTypeConditionFactory.PROVIDER_ID,
                createClientAccessTypeConditionConfig(List.of(ClientAccessTypeConditionFactory.TYPE_PUBLIC)));

        oauth.logoutForm().idTokenHint(idToken).open();

        Assertions.assertFalse(driver.driver().getPageSource().contains("Request not allowed"));
        Assertions.assertEquals(0, userSessionCount());
    }

    @Test
    public void policyEventIsTriggeredOnlyWhenClientIsIdentified() throws Exception {
        String idToken = login();
        setupTrackingPolicy();

        // the unknown client is not identified, so there is no client for which a policy could be selected
        oauth.logoutForm().param(OIDCLoginProtocol.CLIENT_ID_PARAM, "unknown-client").open();
        Assertions.assertEquals(List.of(), snapshotAndClearEvents());
        Assertions.assertEquals(1, userSessionCount());

        oauth.logoutForm().idTokenHint(idToken).open();
        Assertions.assertEquals(List.of(ClientPolicyEvent.RP_INITIATED_LOGOUT_REQUEST), snapshotAndClearEvents());
        Assertions.assertEquals(0, userSessionCount());
    }

    private String login() {
        oauth.doLogin(user.getUsername(), user.getPassword());
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        Assertions.assertTrue(tokenResponse.isSuccess());
        return tokenResponse.getIdToken();
    }

    private int userSessionCount() {
        return realm.admin().users().get(user.getId()).getUserSessions().size();
    }

    private void setupRejectingPolicy(String conditionId, ClientPolicyConditionConfigurationRepresentation conditionConfig) throws Exception {
        setupPolicy(realm, RejectRequestExecutorFactory.PROVIDER_ID, null, conditionId, conditionConfig);
    }

    private void setupTrackingPolicy() throws Exception {
        snapshotAndClearEvents();
        setupPolicy(realm, TrackEventsClientPolicyExecutor.PROVIDER_ID, new TrackEventsClientPolicyExecutor.Configuration(),
                AnyClientConditionFactory.PROVIDER_ID, new ClientPolicyConditionConfigurationRepresentation());
    }

    private List<ClientPolicyEvent> snapshotAndClearEvents() {
        return List.of(runOnServer.fetch(new TrackEventsSnapshot(), ClientPolicyEvent[].class));
    }

    public static class CustomProvidersServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.dependency("org.keycloak.tests", "keycloak-tests-custom-providers");
        }
    }

    private static final class TestUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("test-user@localhost")
                    .email("test-user@localhost")
                    .password("password")
                    .name("test", "user");
        }
    }
}
