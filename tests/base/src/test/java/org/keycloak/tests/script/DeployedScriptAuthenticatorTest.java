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
package org.keycloak.tests.script;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.AuthenticationManagementResource;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.AuthenticationExecutionRepresentation;
import org.keycloak.representations.idm.AuthenticationFlowRepresentation;
import org.keycloak.representations.idm.AuthenticatorConfigRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.annotations.TestSetup;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.AuthenticationExecutionBuilder;
import org.keycloak.testframework.realm.AuthenticationFlowBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
@KeycloakIntegrationTest(config = DeployedScriptsServerConfig.class)
public class DeployedScriptAuthenticatorTest {

    private static final String SCRIPT_AUTHENTICATOR = "script-authenticator-a.js";
    private static final String SCRIPT_FLOW = "scriptBrowser";

    @InjectRealm
    ManagedRealm managedRealm;

    @InjectUser(config = OkayUserConfig.class)
    ManagedUser okayUser;

    @InjectUser(ref = "fail", config = FailUserConfig.class)
    ManagedUser failUser;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectEvents
    Events events;

    @InjectPage
    LoginPage loginPage;

    // The flow is created through the Admin API as adding an execution of a deployed script is part of what is tested
    @TestSetup
    public void configureFlows() {
        AuthenticationFlowRepresentation scriptBrowserFlow = AuthenticationFlowBuilder.create()
                .alias(SCRIPT_FLOW)
                .description("dummy pass through registration")
                .providerId("basic-flow")
                .topLevel(true)
                .builtIn(false)
                .build();

        String flowId = ApiUtil.getCreatedId(managedRealm.admin().flows().createFlow(scriptBrowserFlow));

        AuthenticationExecutionRepresentation usernamePasswordFormExecution = AuthenticationExecutionBuilder.create()
                .parentFlow(flowId)
                .requirement(AuthenticationExecutionModel.Requirement.REQUIRED.name())
                .authenticator(UsernamePasswordFormFactory.PROVIDER_ID)
                .build();

        AuthenticationExecutionRepresentation authScriptExecution = AuthenticationExecutionBuilder.create()
                .parentFlow(flowId)
                .requirement(AuthenticationExecutionModel.Requirement.REQUIRED.name())
                .authenticator(SCRIPT_AUTHENTICATOR)
                .build();

        ApiUtil.getCreatedId(managedRealm.admin().flows().addExecution(usernamePasswordFormExecution));
        ApiUtil.getCreatedId(managedRealm.admin().flows().addExecution(authScriptExecution));

        RealmRepresentation realm = managedRealm.admin().toRepresentation();
        realm.setBrowserFlow(SCRIPT_FLOW);
        managedRealm.admin().update(realm);
    }

    /**
     * KEYCLOAK-3491
     */
    @Test
    public void loginShouldWorkWithScriptAuthenticator() {
        oauth.openLoginForm();

        loginPage.fillLogin(okayUser.getUsername(), okayUser.getPassword());
        loginPage.submit();

        EventAssertion.expectLoginSuccess(events.poll()).userId(okayUser.getId()).details(Details.USERNAME, "user");
    }

    // Issue 20005
    @Test
    public void testManyScriptAuthenticatorInstances() {
        AuthenticationManagementResource authMgmtResource = managedRealm.admin().flows();

        // Endpoint used by admin console
        Map<String, Object> scriptExecution = new HashMap<>();
        scriptExecution.put("provider", SCRIPT_AUTHENTICATOR);

        // It should be possible to add another script-authenticator to the flow
        authMgmtResource.addExecution(SCRIPT_FLOW, scriptExecution);

        List<AuthenticationExecutionInfoRepresentation> scriptExecutions = authMgmtResource.getExecutions(SCRIPT_FLOW).stream()
                .filter(execution -> execution.getDisplayName().equals("My Authenticator"))
                .toList();

        // Both executions refers to same config of deployed script provider
        Assertions.assertEquals(2, scriptExecutions.size());
        managedRealm.cleanup().add(realm -> realm.flows().removeExecution(scriptExecutions.get(1).getId()));
        for (AuthenticationExecutionInfoRepresentation execution : scriptExecutions) {
            Assertions.assertEquals(SCRIPT_AUTHENTICATOR, execution.getAuthenticationConfig());
        }

        // Assert updating config should fail due it's read-only
        AuthenticatorConfigRepresentation configRep = authMgmtResource.getAuthenticatorConfig(SCRIPT_AUTHENTICATOR);
        configRep.getConfig().put("scriptCode", "Something");
        Assertions.assertThrows(BadRequestException.class,
                () -> authMgmtResource.updateAuthenticatorConfig(SCRIPT_AUTHENTICATOR, configRep));

        // Test copy flow is OK
        Map<String, Object> newFlow = new HashMap<>();
        newFlow.put("newName", "Copy of script flow");
        try (Response resp = authMgmtResource.copy(SCRIPT_FLOW, newFlow)) {
            Assertions.assertEquals(201, resp.getStatus());
        }
        String copiedFlowId = authMgmtResource.getFlows().stream()
                .filter(flow -> "Copy of script flow".equals(flow.getAlias()))
                .map(AuthenticationFlowRepresentation::getId)
                .findFirst()
                .orElseThrow();
        managedRealm.cleanup().add(realm -> realm.flows().deleteFlow(copiedFlowId));
    }

    /**
     * KEYCLOAK-3491
     */
    @Test
    public void loginShouldFailWithScriptAuthenticator() {
        oauth.openLoginForm();

        loginPage.fillLogin(failUser.getUsername(), failUser.getPassword());
        loginPage.submit();

        EventAssertion.assertError(events.poll()).type(EventType.LOGIN_ERROR).userId(null).error(Errors.USER_NOT_FOUND);
    }

    private static class OkayUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("user").email("user@test.com").name("Okay", "User").password("password");
        }
    }

    private static class FailUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("fail").email("fail@test.com").name("Fail", "User").password("password");
        }
    }
}
