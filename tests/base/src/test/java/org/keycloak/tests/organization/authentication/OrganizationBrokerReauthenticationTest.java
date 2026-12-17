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
package org.keycloak.tests.organization.authentication;

import java.util.Optional;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.events.Details;
import org.keycloak.events.EventType;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.tests.providers.broker.oidc.TestKeycloakOidcIdentityProviderFactory;
import org.keycloak.testsuite.util.AccountHelper;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A managed member is sent to the identity provider of the organization automatically. When that identity provider
 * does not re-authenticate the user, the error is shown instead of sending the user back to it.
 */
@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class OrganizationBrokerReauthenticationTest extends AbstractOrganizationTest {

    @InjectRealm(ref = "provider", config = AbstractOrganizationTest.ProviderRealmConf.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm providerRealm;

    @InjectUser(ref = "alice", realmRef = "provider", config = AbstractOrganizationTest.AliceUserConf.class)
    ManagedUser alice;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectEvents
    Events events;

    @Test
    public void rejectedReauthenticationIsShownToManagedMember() {
        createOrganizationWithIdentityProviderIgnoringPrompt();
        loginViaBroker(alice.getEmail(), alice.getUsername(), alice.getPassword(), oauth, loginUsernamePage, loginPage, providerRealm);

        events.clear();
        timeOffSet.set(30);
        oauth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                .param(OIDCLoginProtocol.LOGIN_HINT_PARAM, alice.getEmail())
                .open();

        // the user stays on the login page instead of being sent back to the identity provider
        loginPage.assertCurrent();
        assertTrue(driver.getCurrentUrl().startsWith(realm.getBaseUrl() + "/"), driver.getCurrentUrl());
        assertEquals(Optional.of("The identity provider did not ask you to sign in again. Please try again."), loginPage.getErrorMessage());

        EventRepresentation event = realm.admin().getEvents().stream()
                .filter(e -> EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name().equals(e.getType()))
                .findFirst()
                .orElse(null);
        assertNotNull(event, "The identity provider must have rejected the login");
        assertEquals(organizationName + "-identity-provider", event.getDetails().get(Details.IDENTITY_PROVIDER));
        assertEquals("User not re-authenticated by the target OpenID Provider", event.getDetails().get(Details.REASON));
    }

    @Test
    public void managedMemberIsRedirectedAgainAfterLoginTimeout() {
        createOrganizationWithIdentityProviderIgnoringPrompt();
        UserRepresentation member = loginViaBroker(alice.getEmail(), alice.getUsername(), alice.getPassword(), oauth, loginUsernamePage, loginPage, providerRealm);
        AccountHelper.logout(realm.admin(), member.getUsername());
        AccountHelper.logout(providerRealm.admin(), alice.getUsername());
        realm.updateWithCleanup(r -> r.accessCodeLifespanLogin(60));

        oauth.loginForm().param(OIDCLoginProtocol.LOGIN_HINT_PARAM, alice.getEmail()).open();
        loginPage.assertCurrent();
        assertTrue(driver.getCurrentUrl().startsWith(providerRealm.getBaseUrl() + "/"), driver.getCurrentUrl());

        // the login at the consumer times out while the user is at the identity provider
        timeOffSet.set(120);
        loginPage.fillLogin(alice.getUsername(), alice.getPassword());
        loginPage.submit();

        assertTrue(oauth.parseLoginResponse().isSuccess(), driver.getCurrentUrl());
    }

    private void createOrganizationWithIdentityProviderIgnoringPrompt() {
        String alias = organizationName + "-identity-provider";
        IdentityProviderRepresentation broker = createRealOrgBroker(alias, providerRealm);
        broker.setProviderId(TestKeycloakOidcIdentityProviderFactory.ID);
        TestKeycloakOidcIdentityProviderFactory.setIgnorePromptParam(broker);

        OrganizationRepresentation org = createOrganization(realm, organizationName, broker, organizationName + ".org");
        OrganizationResource organization = realm.admin().organizations().get(org.getId());
        OrganizationIdentityProviderLinkRepresentation link = new OrganizationIdentityProviderLinkRepresentation();
        link.setAutoMembership(true);
        link.setMembershipType(MembershipType.MANAGED.name());
        try (Response response = organization.identityProviders().get(alias).update(link)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }
}
