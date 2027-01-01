/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.authentication.authenticators.browser.IdentityProviderAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.OTPFormAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.UsernameFormFactory;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.authentication.authenticators.conditional.ConditionalLoaAuthenticator;
import org.keycloak.authentication.authenticators.conditional.ConditionalLoaAuthenticatorFactory;
import org.keycloak.common.util.UriUtils;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.UserCredentialModel;
import org.keycloak.models.UserModel.RequiredAction;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.models.utils.TimeBasedOTP;
import org.keycloak.organization.authentication.authenticators.browser.OrganizationAuthenticatorFactory;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.ClaimsRepresentation;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.AuthenticatorConfigRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.FederatedIdentityRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.validation.Validation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.CredentialBuilder;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.ErrorPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginPasswordResetPage;
import org.keycloak.testframework.ui.page.LoginPasswordUpdatePage;
import org.keycloak.testframework.ui.page.LoginTotpPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.page.OAuthGrantPage;
import org.keycloak.testframework.ui.page.SelectOrganizationPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.FlowUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.JavascriptExecutor;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.ALTERNATIVE;
import static org.keycloak.models.AuthenticationExecutionModel.Requirement.REQUIRED;

import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class OrganizationAuthenticationTest extends AbstractOrganizationTest {

    @InjectRealm(ref = "provider", config = AbstractOrganizationTest.ProviderRealmConf.class)
    ManagedRealm providerRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectPage
    LoginPasswordUpdatePage loginPasswordUpdatePage;

    @InjectPage
    LoginPasswordResetPage loginPasswordResetPage;

    @InjectPage
    LoginTotpPage loginTotpPage;

    @InjectPage
    ErrorPage errorPage;

    @InjectPage
    OAuthGrantPage oauthGrantPage;

    @InjectPage
    SelectOrganizationPage selectOrganizationPage;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectEvents
    Events events;

    @BeforeEach
    public void resetOAuthScope() {
        oauth.scope(null);
    }

    @Test
    public void testAuthenticateUnmanagedMember() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        UserRepresentation member = addMember(organization, "contractor@contractor.org", "Contractor", "User");

        // first try to log in using only the email
        openIdentityFirstLoginPage(member.getEmail(), false, null, false, false);

        assertTrue(loginPage.isPasswordInputPresent());
        // no idp should be shown because there is only a single idp that is bound to an organization
        assertFalse(loginPage.isSocialButtonPresent(organizationName + "-identity-provider"));

        // the member should be able to log in using the credentials
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
    }

    @Test
    public void testTryLoginWithUsernameNotAnEmail() {
        realm.admin().organizations().get(createOrganization().getId());

        openIdentityFirstLoginPage("user", false, null, false, false);

        // check if the login page is shown
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());
    }

    @Test
    public void testEmptyUserNameValidation() {
        createOrganization();

        oauth.openLoginForm();
        assertFalse(loginPage.isPasswordInputPresent());
        loginUsernamePage.fillLoginWithUsernameOnly("");
        loginUsernamePage.submit();

        loginUsernamePage.waitForUsernameInputError("Invalid username.");
    }

    @Test
    public void testMaxLengthUserNameValidation() {
        createOrganization();

        oauth.openLoginForm();
        assertFalse(loginPage.isPasswordInputPresent());
        loginUsernamePage.fillLoginWithUsernameOnly("a".repeat(Validation.MAX_USERNAME_LENGTH + 1));
        loginUsernamePage.submit();

        loginUsernamePage.waitForUsernameInputError("Invalid username.");
    }

    @Test
    public void testExactMaxLengthUserNameValidation() {
        createOrganization();

        oauth.openLoginForm();
        assertFalse(loginPage.isPasswordInputPresent());
        loginUsernamePage.fillLoginWithUsernameOnly("a".repeat(Validation.MAX_USERNAME_LENGTH));
        loginUsernamePage.submit();

        assertNull(loginUsernamePage.getUsernameInputError());
        assertTrue(loginPage.isPasswordInputPresent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"user@neworg;org", "user@neworg org", "user@neworg.org.", "user@new_org.org", "user@2802@neworg.org"})
    public void testMalformedDomainInUsernameContinuesToPasswordStep(String username) {
        createOrganization();

        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(username);
        loginUsernamePage.submit();

        // a malformed domain matches no organization, so the flow continues to the password step
        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword("password");
        loginPage.submit();
        assertThat(loginPage.getPasswordInputError().orElse(null), is("Invalid username or password."));
    }

    @Test
    public void testMalformedDomainInUsernameWhenOrganizationHasNoDomain() {
        createOrganization(organizationName, new String[0]);

        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("user@neworg;org");
        loginUsernamePage.submit();

        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword("password");
        loginPage.submit();
        assertThat(loginPage.getPasswordInputError().orElse(null), is("Invalid username or password."));
    }

    @Test
    public void testMalformedDomainInLoginHintContinuesToPasswordStep() {
        createOrganization();

        oauth.loginForm().loginHint("user@neworg;org").open();

        // the login_hint bypasses the username form, but a malformed domain must still match no organization
        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword("password");
        loginPage.submit();
        assertThat(loginPage.getPasswordInputError().orElse(null), is("Invalid username or password."));
    }

    @Test
    public void testDefaultAuthenticationMechanismIfNotOrganizationMember() {
        realm.admin().organizations().get(createOrganization().getId());

        openIdentityFirstLoginPage("user@noorg.org", false, null, false, false);

        // check if the login page is shown
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());
    }

    @Test
    public void testAuthenticateUnmanagedMemberWhenProviderDisabled() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        UserRepresentation member = addMember(organization, "contractor@contractor.org", "Contractor", "User");

        // first try to access login page
        oauth.openLoginForm();
        assertFalse(loginPage.isPasswordInputPresent());
        assertFalse(loginUsernamePage.isSocialButtonPresent(organizationName + "-identity-provider"));

        // disable the organization provider
        realm.updateWithCleanup(r -> r.organizationsEnabled(false));

        try {
            // access the page again, now it should be present username and password fields
            oauth.openLoginForm();
            assertThat("Driver should be on the consumer realm page right now",
                    driver.getCurrentUrl(), Matchers.containsString("/realms/" + realm.getName() + "/"));
            assertTrue(loginPage.isPasswordInputPresent());
            // no idp should be shown because there is only a single idp that is bound to an organization
            assertFalse(loginPage.isSocialButtonPresent(organizationName + "-identity-provider"));

            // the member should be able to log in using the credentials
            loginPage.fillLogin(member.getEmail(), memberPassword);
            loginPage.submit();
            assertLoginSuccess();
        } finally {
            // re-enable organizations before cleanup runs so org deletion works
            RealmRepresentation realmRep = realm.admin().toRepresentation();
            realmRep.setOrganizationsEnabled(true);
            realm.admin().update(realmRep);
        }
    }

    @Test
    public void testForceReAuthenticationBeforeRequiredAction() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        UserRepresentation member = addMember(organization, memberEmail, "John", "Doe");

        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();

        timeOffSet.set(10);
        oauth.loginForm().maxAge(1).kcAction(RequiredAction.UPDATE_PASSWORD.name()).open();
        loginPage.assertCurrent();
        assertThat(loginPage.getInfoMessage().orElse(null), is("Please re-authenticate to continue"));
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        loginPasswordUpdatePage.changePassword(memberPassword, memberPassword);
        assertLoginSuccess();
    }

    @Test
    public void testRequiresUserMembership() {
        setAuthenticatorConfig(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.TRUE.toString());

        try {
            OrganizationRepresentation org = createOrganization();
            OrganizationResource organization = realm.admin().organizations().get(org.getId());
            UserRepresentation member = addMember(organization);
            organization.members().member(member.getId()).delete().close();
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
            loginUsernamePage.submit();
            // user is not a member of any organization
            assertThat(errorPage.getError(), Matchers.containsString("User is not a member of the organization " + org.getName()));

            organization.members().addMember(member.getId()).close();
            OrganizationRepresentation orgB = createOrganization("org-b");
            oauth.scope("organization:org-b");
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
            loginUsernamePage.submit();
            // user is not a member of the organization selected by the client
            assertThat(errorPage.getError(), Matchers.containsString("User is not a member of the organization " + orgB.getName()));
            assertFalse(loginPage.isTryAnotherWayPresent());

            organization.members().member(member.getId()).delete().close();
            oauth.scope("organization:*");
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
            loginUsernamePage.submit();
            // user is not a member of any organization
            assertThat(errorPage.getError(), Matchers.containsString("User is not a member of any organization"));

            organization.members().addMember(member.getId()).close();
            realm.admin().organizations().get(orgB.getId()).members().addMember(member.getId()).close();
            oauth.scope("organization");
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
            loginUsernamePage.submit();
            selectOrganizationPage.assertCurrent();
            organization.members().member(member.getId()).delete().close();
            selectOrganizationPage.selectOrganization(org.getAlias());
            // user is not a member of any organization
            assertThat(errorPage.getError(), Matchers.containsString("User is not a member of the organization " + org.getName()));
        } finally {
            setAuthenticatorConfig(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.FALSE.toString());
        }
    }

    @Test
    public void testRequiresUserMembershipNotBypassedBySubmittedOrganization() {
        setAuthenticatorConfig(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.TRUE.toString());

        try {
            OrganizationRepresentation orgA = createOrganization();
            OrganizationRepresentation orgB = createOrganization("org-b");
            // the user is a member of orgA only
            UserRepresentation member = addMember(realm.admin().organizations().get(orgA.getId()));

            // the client requests authentication in the scope of org-b, where the user is not a member
            oauth.scope("organization:" + orgB.getAlias());
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());

            // the organization is resolved from a form parameter, and select-organization.ftl only ever renders the
            // organizations the user belongs to. Submitting an organization the form never offered must not decide
            // the membership check for a request scoped to a different organization.
            submitIdentityFirstFormWithOrganization(orgA.getAlias());

            assertFalse(loginPage.isPasswordInputPresent(),
                    "Membership requirement bypassed: a non-member of " + orgB.getName()
                            + " was prompted for a password by naming an organization they do belong to");
            assertThat(errorPage.getError(),
                    Matchers.containsString("User is not a member of the organization " + orgB.getName()));
        } finally {
            setAuthenticatorConfig(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.FALSE.toString());
        }
    }

    @Test
    public void testSubmittedOrganizationIgnoredForSpecificScope() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        // the user is a member of orgA only
        UserRepresentation member = addMember(realm.admin().organizations().get(orgA.getId()));

        // membership is not required, the client requests a specific organization
        oauth.scope("organization:" + orgB.getAlias());
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgA.getAlias());

        // the parameter is ignored: the user is not treated as having selected an organization
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());

        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();

        // the submitted organization must not be mapped to the token, and the requested one is not granted as the user is not a member
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertThat(accessToken.getOtherClaims().keySet(), not(hasItem(OAuth2Constants.ORGANIZATION)));
        assertThat(accessToken.getScope(), not(Matchers.containsString("organization")));
    }

    @Test
    public void testSelectedOrganizationIgnoredWhenNotMember() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationRepresentation orgC = createOrganization("org-c");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        // the user is a member of orgA and orgB only
        UserRepresentation member = addMember(orgAResource, memberEmail, "John", "Doe");
        realm.admin().organizations().get(orgB.getId()).members().addMember(member.getId()).close();

        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        selectOrganizationPage.assertCurrent();
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgA.getAlias()));
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgB.getAlias()));
        assertFalse(selectOrganizationPage.isOrganizationButtonPresent(orgC.getAlias()));

        // tamper the selection to submit an organization the user is not a member of
        ((JavascriptExecutor) driver.driver()).executeScript(
                "document.getElementById(arguments[0]).value = arguments[1];",
                "organization-" + orgA.getAlias(), orgC.getAlias());
        selectOrganizationPage.selectOrganization(orgA.getAlias());

        // membership is not required: the tampered selection is ignored and the user is asked to select an organization again
        selectOrganizationPage.assertCurrent();
        assertFalse(loginPage.isPasswordInputPresent());
    }

    @Test
    public void testSubmittedOrganizationIgnoredWhenNotMember() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        // the user is a member of orgA only, so the selection page is never shown
        UserRepresentation member = addMember(realm.admin().organizations().get(orgA.getId()));

        // membership is not required, the request maps to the scope that allows selecting an organization
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgB.getAlias());

        // the organization the user is not a member of is ignored and the login proceeds as if it was not sent
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());
    }

    @Test
    public void testSubmittedOrganizationIgnoredForUnknownUser() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        UserRepresentation member = addMember(realm.admin().organizations().get(orgA.getId()));

        // an existing user that is not a member of the selected organization
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgB.getAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());

        // an existing user that is a member of the selected organization must not be distinguishable either,
        // switching is only enabled for users that belong to multiple organizations
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgA.getAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());

        // an unknown user must get the same response so that the selected organization cannot be used to probe for accounts
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("unknown@example.com");
        submitIdentityFirstFormWithOrganization(orgB.getAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());

        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("unknown@example.com");
        submitIdentityFirstFormWithOrganization(orgA.getAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());
    }

    @Test
    public void testSubmittedOrganizationIgnoredWhenDisabled() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        UserRepresentation member = addMember(realm.admin().organizations().get(orgA.getId()));
        realm.admin().organizations().get(orgB.getId()).members().addMember(member.getId()).close();

        orgB.setEnabled(false);
        realm.admin().organizations().get(orgB.getId()).update(orgB).close();

        // a disabled organization is treated as if no organization was selected, so the user is resolved
        // to the only enabled organization they are a member of
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgB.getAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSwitchOrganizationPresent());
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertTrue(oauth.parseLoginResponse().isRedirected());
        realm.admin().users().get(member.getId()).logout();

        // when the user is a member of multiple enabled organizations, a disabled selection results in the selection prompt
        OrganizationRepresentation orgC = createOrganization("org-c");
        realm.admin().organizations().get(orgC.getId()).members().addMember(member.getId()).close();
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        submitIdentityFirstFormWithOrganization(orgB.getAlias());
        selectOrganizationPage.assertCurrent();
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgA.getAlias()));
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgC.getAlias()));
        assertFalse(selectOrganizationPage.isOrganizationButtonPresent(orgB.getAlias()));
    }

    @ParameterizedTest
    @CsvSource({
            "member@neworg.org, true",
            "not-a-member@neworg.org, false",
            "somebody@other.org, false"
    })
    public void testDisabledUserIsAnsweredAsUnknownUser(String email, boolean member) {
        OrganizationRepresentation representation = createOrganization();
        // no redirect to the identity provider of the domain, so that the password page is reached
        representation.getDomains().forEach(domain -> domain.setAutoRedirect(false));
        OrganizationResource organization = realm.admin().organizations().get(representation.getId());
        organization.update(representation).close();
        String userId;

        if (member) {
            userId = addMember(organization, email).getId();
        } else {
            String createdId;
            try (Response response = realm.admin().users().create(UserBuilder.create(email)
                    .email(email)
                    .name("First", "Last")
                    .password(memberPassword)
                    .build())) {
                createdId = ApiUtil.getCreatedId(response);
            }
            realm.cleanup().add(r -> r.users().get(createdId).remove());
            userId = createdId;
        }

        disableUser(userId);

        // neither a wrong nor the right password may tell that the account exists and is disabled
        for (String password : List.of("wrong-password", memberPassword)) {
            events.clear();
            oauth.openLoginForm();
            loginUsernamePage.fillLoginWithUsernameOnly(email);
            loginUsernamePage.submit();

            assertTrue(loginPage.isPasswordInputPresent());
            assertTrue(loginPage.getPasswordInputError().isEmpty());
            EventAssertion.assertError(events.poll())
                    .type(EventType.LOGIN_ERROR)
                    .userId(userId)
                    .error(Errors.USER_DISABLED);

            loginPage.fillPassword(password);
            loginPage.submit();

            assertThat(loginPage.getPasswordInputError().orElse(null), is("Invalid username or password."));
        }
    }

    @Test
    public void testDisabledUserEventCarriesTheUsernameOfTheAccount() {
        createOrganization();
        String userId;
        try (Response response = realm.admin().users().create(UserBuilder.create("jdoe")
                .email("jane@neworg.org")
                .name("Jane", "Doe")
                .enabled(false)
                .build())) {
            userId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.users().get(userId).remove());

        events.clear();
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("jane@neworg.org");
        loginUsernamePage.submit();

        EventAssertion.assertError(events.poll())
                .type(EventType.LOGIN_ERROR)
                .userId(userId)
                .details(Details.USERNAME, "jdoe")
                .error(Errors.USER_DISABLED);
    }

    @Test
    public void testDisabledUserIsRedirectedToBrokerAsUnknownUser() {
        OrganizationResource organization = createOrganizationWithBroker(providerRealm, false, MembershipType.UNMANAGED);
        String email = "member@neworg.org";
        String userId = addMember(organization, email).getId();
        disableUser(userId);

        events.clear();
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(email);
        loginUsernamePage.submit();

        assertTrue(driver.getCurrentUrl().startsWith(providerRealm.getBaseUrl()), "should be redirected to the identity provider of the domain");
        EventAssertion.assertError(events.poll())
                .type(EventType.LOGIN_ERROR)
                .userId(userId)
                .error(Errors.USER_DISABLED);
    }

    private void disableUser(String userId) {
        UserRepresentation user = realm.admin().users().get(userId).toRepresentation();
        user.setEnabled(false);
        realm.admin().users().get(userId).update(user);
    }

    @Test
    public void testLoginHint() {
        OrganizationRepresentation organization = createOrganization();
        OrganizationResource organizationResource = realm.admin().organizations().get(organization.getId());
        UserRepresentation member = addMember(organizationResource, memberEmail, "John", "Doe");

        // login hint populates the username field
        String expectedUsername = URLEncoder.encode(member.getEmail(), StandardCharsets.UTF_8);
        oauth.loginForm().loginHint(expectedUsername).open();
        assertThat(loginPage.getAttemptedUsername(), Matchers.equalTo(URLDecoder.decode(expectedUsername, StandardCharsets.UTF_8)));

        // continue authenticating without setting the username
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
    }

    @ParameterizedTest
    @CsvSource({
            "false, false, false",
            "false, false, true",
            "false, true, false",
            "false, true, true",
            "true, false, false",
            "true, false, true",
            "true, true, false",
            "true, true, true"
    })
    public void testAutomaticBrokerLoginHint(boolean managed, boolean loginWithEmail, boolean multipleOrganizations) {
        OrganizationResource organization = createLoginHintOrganization(true);
        UserRepresentation member = addMember(organization, "john.doe@neworg.org", memberEmail, "John", "Doe", false);

        if (managed) {
            clearDomainRouting(organization);
            linkBrokerIdentity(member, "external-user-id", member.getUsername());
            try (Response response = organization.members().member(member.getId()).updateMembershipType(MembershipType.MANAGED)) {
                assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
            }
        }

        if (multipleOrganizations) {
            OrganizationRepresentation secondOrg = createOrganization("org-b");
            realm.admin().organizations().get(secondOrg.getId()).members().addMember(member.getId()).close();
            oauth.scope("organization");
        }

        String username = loginWithEmail ? member.getEmail() : member.getUsername();
        submitUsername(username);

        if (multipleOrganizations) {
            selectOrganizationPage.assertCurrent();
            selectOrganizationPage.selectOrganization(organizationName);
        }

        assertBrokerLoginHint(username);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testTamperedOrganizationSelectionUsesAuthenticatedBrokerIdentity(boolean memberOfSelectedOrganization) {
        assertTamperedOrganizationSelectionUsesAuthenticatedBrokerIdentity(memberOfSelectedOrganization, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testTamperedOrganizationSelectionRequiredActionUsesAuthenticatedBrokerIdentity(boolean memberOfSelectedOrganization) {
        assertTamperedOrganizationSelectionUsesAuthenticatedBrokerIdentity(memberOfSelectedOrganization, true);
    }

    private void assertTamperedOrganizationSelectionUsesAuthenticatedBrokerIdentity(boolean memberOfSelectedOrganization,
            boolean updatePassword) {
        OrganizationResource organization = createLoginHintOrganization(true);
        clearDomainRouting(organization);

        // Do not let broker login legitimately enroll the other account in the selected organization.
        OrganizationIdentityProviderLinkRepresentation link = new OrganizationIdentityProviderLinkRepresentation();
        link.setAutoMembership(false);
        link.setMembershipType(MembershipType.UNMANAGED.name());
        try (Response response = organization.identityProviders().get(orgBrokerAlias()).update(link)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        UserRepresentation initialUser = addMember(organization, "initial-user", "initial@neworg.org", "Initial", "User", false);
        linkBrokerIdentity(initialUser, "initial-external-id", initialUser.getUsername());
        try (Response response = organization.members().member(initialUser.getId()).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        OrganizationRepresentation secondOrg = createOrganization("org-b");
        try (Response response = realm.admin().organizations().get(secondOrg.getId()).members().addMember(initialUser.getId())) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }

        UserRepresentation authenticatedUser = addMember(organization, "authenticated-user", "authenticated@neworg.org",
                "Authenticated", "User", false);
        if (!memberOfSelectedOrganization) {
            try (Response response = organization.members().member(authenticatedUser.getId()).delete()) {
                assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
            }
        }
        UserRepresentation providerUser = UserBuilder.create()
                .username(authenticatedUser.getUsername())
                .email(authenticatedUser.getEmail())
                .emailVerified(true)
                .name("Authenticated", "User")
                .enabled(true)
                .password(memberPassword)
                .build();
        String providerUserId;
        try (Response response = providerRealm.admin().users().create(providerUser)) {
            providerUserId = ApiUtil.getCreatedId(response);
        }
        linkBrokerIdentity(authenticatedUser, providerUserId, providerUser.getUsername());

        if (updatePassword) {
            UserRepresentation update = new UserRepresentation();
            update.setRequiredActions(List.of(RequiredAction.UPDATE_PASSWORD.name()));
            for (UserRepresentation user : List.of(initialUser, authenticatedUser)) {
                realm.admin().users().get(user.getId()).update(update);
            }
        }

        oauth.scope("organization");
        submitUsername(initialUser.getUsername());
        selectOrganizationPage.assertCurrent();

        String tamperedUsername = "different@org-b.org";
        ((JavascriptExecutor) driver.driver()).executeScript(
                "var input = document.createElement('input');"
                        + "input.type = 'hidden';"
                        + "input.name = 'username';"
                        + "input.value = arguments[0];"
                        + "document.getElementById('kc-user-organizations').closest('form').appendChild(input);",
                tamperedUsername);
        selectOrganizationPage.selectOrganization(organizationName);
        assertBrokerLoginHint(tamperedUsername);

        loginPage.fillLogin(providerUser.getUsername(), memberPassword);
        loginPage.submit();

        String updatedPassword = "updated-password";
        if (updatePassword) {
            loginPasswordUpdatePage.assertCurrent();
            assertTrue(driver.getCurrentUrl().startsWith(realm.getBaseUrl()));
            loginPasswordUpdatePage.changePassword(updatedPassword, updatedPassword);
        }

        String code = oauth.parseLoginResponse().getCode();
        assertNotNull(code);
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatusCode());
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());

        assertEquals(authenticatedUser.getId(), accessToken.getSubject());
        assertEquals(memberOfSelectedOrganization ? List.of(organizationName) : null,
                accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION));
        assertTrue(realm.admin().users().get(initialUser.getId()).getUserSessions().isEmpty());
        assertEquals(providerUserId, realm.admin().users().get(authenticatedUser.getId()).getFederatedIdentity().get(0).getUserId());

        if (updatePassword) {
            assertTrue(realm.admin().users().get(initialUser.getId()).credentials().isEmpty());
            assertEquals(List.of(RequiredAction.UPDATE_PASSWORD.name()),
                    realm.admin().users().get(initialUser.getId()).toRepresentation().getRequiredActions());
            assertTrue(realm.admin().users().get(authenticatedUser.getId()).toRepresentation().getRequiredActions().isEmpty());

            String authenticatedUserId = authenticatedUser.getId();
            runOnServer.run(session -> assertTrue(session.users()
                    .getUserById(session.getContext().getRealm(), authenticatedUserId)
                    .credentialManager().isValid(UserCredentialModel.password(updatedPassword))));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "false, false, true",
            "true, false, true",
            "true, true, true",
            "false, false, false",
            "true, false, false",
            "true, true, false"
    })
    public void testManualBrokerLoginHint(boolean knownUser, boolean multipleOrganizations, boolean loginHintEnabled) {
        OrganizationResource organization = createLoginHintOrganization(loginHintEnabled);
        clearDomainRouting(organization);
        String username = "john.doe+login@neworg.org";

        if (knownUser) {
            UserRepresentation member = addMember(organization, username, memberEmail, "John", "Doe", true);

            if (multipleOrganizations) {
                OrganizationRepresentation secondOrg = createOrganization("org-b");
                realm.admin().organizations().get(secondOrg.getId()).members().addMember(member.getId()).close();
                oauth.scope("organization");
            }
        }

        submitUsername(username);

        if (multipleOrganizations) {
            selectOrganizationPage.assertCurrent();
            selectOrganizationPage.selectOrganization(organizationName);
        }

        assertEquals(username, loginPage.getAttemptedUsername());
        String expectedHint = loginHintEnabled ? username : null;
        assertBrokerLoginLinkHint(expectedHint);
        loginPage.clickSocial(orgBrokerAlias());
        assertBrokerLoginHint(expectedHint);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testManualBrokerLoginLinkWithBraces(boolean loginHintEnabled) {
        OrganizationResource organization = createLoginHintOrganization(loginHintEnabled);
        clearDomainRouting(organization);
        String username = "john{tag}@neworg.org";

        submitUsername(username);

        assertEquals(username, loginPage.getAttemptedUsername());
        assertBrokerLoginLinkHint(loginHintEnabled ? username : null);
    }

    @Test
    public void testManualBrokerLoginWithoutIdentifier() {
        createLoginHintOrganization(true);
        oauth.scope("organization:" + organizationName).openLoginForm();

        loginPage.clickSocial(orgBrokerAlias());
        assertBrokerLoginHint(null);
    }

    @Test
    public void testPreEstablishedUserPreservesAttemptedUsername() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        UserRepresentation member = addMember(organization, "john.doe", memberEmail, "John", "Doe", true);
        realm.dirty();
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session)
                .copyBrowserFlow("username-before-organization")
                .inForms(forms -> forms
                        .clear()
                        .addAuthenticatorExecution(REQUIRED, UsernameFormFactory.PROVIDER_ID)
                        .addSubFlowExecution(REQUIRED, flow -> flow
                                .addAuthenticatorExecution(ALTERNATIVE, OrganizationAuthenticatorFactory.ID)
                                .addAuthenticatorExecution(ALTERNATIVE, UsernamePasswordFormFactory.PROVIDER_ID)))
                .defineAsBrowserFlow());

        submitUsername(member.getEmail());

        assertEquals(member.getEmail(), loginPage.getAttemptedUsername());
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
    }

    private void linkBrokerIdentity(UserRepresentation user, String providerUserId, String providerUsername) {
        FederatedIdentityRepresentation identity = new FederatedIdentityRepresentation();
        identity.setUserId(providerUserId);
        identity.setUserName(providerUsername);
        try (Response response = realm.admin().users().get(user.getId()).addFederatedIdentity(orgBrokerAlias(), identity)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }

    private OrganizationResource createLoginHintOrganization(boolean loginHintEnabled) {
        IdentityProviderRepresentation broker = IdentityProviderBuilder.update(createRealOrgBroker(orgBrokerAlias(), providerRealm))
                .attribute(IdentityProviderModel.LOGIN_HINT, Boolean.toString(loginHintEnabled))
                .build();
        OrganizationRepresentation org = createOrganization(realm, organizationName, broker, organizationName + ".org");
        providerRealm.dirty();
        return realm.admin().organizations().get(org.getId());
    }

    private void assertBrokerLoginLinkHint(String username) {
        URI loginUri = URI.create(loginPage.findSocialButton(orgBrokerAlias()).getDomAttribute("href"));
        Map<String, List<String>> parameters = UriUtils.parseQueryParameters(loginUri.getRawQuery(), true);
        assertEquals(username == null ? null : List.of(username), parameters.get(OIDCLoginProtocol.LOGIN_HINT_PARAM));
    }

    private void assertBrokerLoginHint(String username) {
        assertTrue(driver.getCurrentUrl().startsWith(providerRealm.getBaseUrl()),
                "User should be redirected to the identity provider");
        Map<String, List<String>> parameters = UriUtils.parseQueryParameters(URI.create(driver.getCurrentUrl()).getRawQuery(), true);
        assertEquals(username == null ? null : List.of(username), parameters.get(OIDCLoginProtocol.LOGIN_HINT_PARAM));
        assertEquals(username == null ? "" : username, loginPage.getUsername());
    }

    @Test
    public void testDuplicateEmailsEnabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();

        realmRep.setDuplicateEmailsAllowed(true);
        realmRep.setLoginWithEmailAllowed(false);
        realmRep.setRegistrationEmailAsUsername(false);

        realm.admin().update(realmRep);
        realm.cleanup().add(r -> {
            RealmRepresentation rep = r.toRepresentation();
            rep.setDuplicateEmailsAllowed(false);
            rep.setLoginWithEmailAllowed(true);
            rep.setRegistrationEmailAsUsername(false);
            r.update(rep);
        });

        OrganizationRepresentation organization = createOrganization();
        OrganizationResource organizationResource = realm.admin().organizations().get(organization.getId());
        UserRepresentation member = addMember(organizationResource, memberEmail, "John", "Doe");
        UserRepresentation duplicatedUser = UserBuilder.create()
                .username("duplicated-user")
                .password("duplicated-user")
                .email(member.getEmail())
                .firstName("Duplicate")
                .lastName("User")
                .enabled(true).build();
        try (Response response = realm.admin().users().create(duplicatedUser)) {
            duplicatedUser.setId(ApiUtil.getCreatedId(response));
        }
        String duplicatedUserId = duplicatedUser.getId();
        realm.cleanup().add(r -> r.users().get(duplicatedUserId).remove());

        // user with a unique username can authenticate to his account using a unique username
        oauth.loginForm().open();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getUsername());
        loginUsernamePage.submit();
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
        realm.admin().users().get(member.getId()).logout();

        // a different account with the same email can also authenticate using a unique username
        oauth.loginForm().open();
        loginUsernamePage.fillLoginWithUsernameOnly(duplicatedUser.getUsername());
        loginUsernamePage.submit();
        loginPage.fillPassword(duplicatedUser.getUsername());
        loginPage.submit();
        assertLoginSuccess();
        realm.admin().users().get(duplicatedUser.getId()).logout();

        // trying to authenticate with the duplicated user using the email will fail because the username is the email of a different account
        oauth.loginForm().open();
        loginUsernamePage.fillLoginWithUsernameOnly(duplicatedUser.getEmail());
        loginUsernamePage.submit();
        loginPage.fillPassword(duplicatedUser.getEmail());
        loginPage.submit();
        assertThat(loginPage.getPasswordInputError().orElse(null), is("Invalid username or password."));

        // trying to authenticate to the account that has the email as username is ok
        oauth.loginForm().open();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
    }

    @Test
    public void testRestartLogin() {
        realm.admin().organizations().get(createOrganization().getId());

        openIdentityFirstLoginPage("user@noorg.org", false, null, false, false);

        // check if the login page is shown
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());

        loginPage.clickResetLogin();
        assertTrue(loginPage.isUsernameInputPresent());
        assertFalse(loginPage.isPasswordInputPresent());
    }

    @Test
    public void testAttemptedUsernameKeptAfterPasswordFailures() {
        realm.admin().organizations().get(createOrganization().getId());

        openIdentityFirstLoginPage("user@noorg.org", false, null, false, false);

        // check if the login page is shown
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());

        for (int i = 0; i < 3; i++) {
            loginPage.fillPassword("wrong-password");
            loginPage.submit();
            assertNotNull(loginPage.getAttemptedUsername());
            assertTrue(loginPage.isPasswordInputPresent());
        }
    }

    @Test
    public void testHideUsernameKeptAfterPasswordFailuresBruteForceEnabled() {
        realm.admin().organizations().get(createOrganization().getId());

        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setBruteForceProtected(true);
        realmRep.setBruteForceStrategy(RealmRepresentation.BruteForceStrategy.MULTIPLE);
        realmRep.setFailureFactor(1);
        realmRep.setMaxDeltaTimeSeconds(30);
        realmRep.setMaxFailureWaitSeconds(30);
        realmRep.setWaitIncrementSeconds(30);
        realm.admin().update(realmRep);
        realm.cleanup().add(r -> {
            RealmRepresentation rep = r.toRepresentation();
            rep.setBruteForceProtected(false);
            rep.setRegistrationEmailAsUsername(false);
            r.update(rep);
        });

        String email = "existing-user@" + organizationName + ".org";
        UserRepresentation user = UserBuilder.create()
                .username("existing-user")
                .password(memberPassword)
                .firstName("John")
                .lastName("Doe")
                .email(email)
                .enabled(true)
                .build();
        try (Response response = realm.admin().users().create(user)) {
            String userId = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.users().get(userId).remove());
        }

        openIdentityFirstLoginPage(email, false, null, false, false);
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());

        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());

        openIdentityFirstLoginPage(email, false, null, false, false);
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());
    }

    @Test
    public void testUsernameExposureWhenEnteringEmail() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());

        UserRepresentation member = UserBuilder.create()
                .username("secretusername123")  // Different from email
                .email("contractor@contractor.org")
                .firstName("John")
                .lastName("Doe")
                .enabled(true)
                .password(memberPassword)
                .build();

        String memberId;
        try (Response response = realm.admin().users().create(member)) {
            memberId = ApiUtil.getCreatedId(response);
        }
        realm.admin().users().get(memberId).resetPassword(CredentialBuilder.password(memberPassword).build());
        organization.members().addMember(memberId).close();
        String memberIdFinal = memberId;
        realm.cleanup().add(r -> r.users().get(memberIdFinal).remove());

        // Enter the email address in the login form
        openIdentityFirstLoginPage(member.getEmail(), false, null, false, false);

        // when we enter an email, the attempted username should show the email, not the actual username of the resolved user account
        assertNotNull(loginPage.getAttemptedUsername());
        String displayedUsername = loginPage.getAttemptedUsername();

        assertEquals(member.getEmail(), displayedUsername, "Entering email should not expose actual username");

        // Enter email with different case (should still work with case-insensitive comparison)
        String upperCaseEmail = member.getEmail().toUpperCase();
        openIdentityFirstLoginPage(upperCaseEmail, false, null, false, false);

        assertNotNull(loginPage.getAttemptedUsername());
        String displayedUsernameUpper = loginPage.getAttemptedUsername();
        assertEquals(upperCaseEmail, displayedUsernameUpper, "Should show what user entered (uppercase email)");

        assertTrue(loginPage.isPasswordInputPresent(), "Password input should be present");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSwitchOrganizationDuringLogin() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        UserRepresentation member = addMember(orgAResource, memberEmail, "John", "Doe");
        orgBResource.members().addMember(member.getId()).close();

        // login with "organization" scope (ANY) to trigger org selection
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        // org selection page should be shown
        selectOrganizationPage.assertCurrent();
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgA.getAlias()));
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgB.getAlias()));

        // select org A
        selectOrganizationPage.selectOrganization(orgA.getAlias());

        // should be on the password page now
        assertNotNull(loginPage.getAttemptedUsername());
        assertTrue(loginPage.isPasswordInputPresent());

        // switch organization link should be available
        assertTrue(loginPage.isSwitchOrganizationPresent());

        // click switch organization
        loginPage.clickSwitchOrganization();

        // org selection page should be shown again
        selectOrganizationPage.assertCurrent();
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgA.getAlias()));
        assertTrue(selectOrganizationPage.isOrganizationButtonPresent(orgB.getAlias()));

        // select org B this time
        selectOrganizationPage.selectOrganization(orgB.getAlias());

        // should be on the password page again
        assertTrue(loginPage.isPasswordInputPresent());

        // complete login
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();

        // verify the token contains org B (the final selection), not org A
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertThat(accessToken.getOtherClaims().keySet(), hasItem(OAuth2Constants.ORGANIZATION));
        List<String> organizations = (List<String>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(organizations, hasItem(orgB.getAlias()));
        assertThat(organizations, not(hasItem(orgA.getAlias())));
    }

    @Test
    public void testConsentScreenRendersForMultiOrgUser() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        UserRepresentation member = addMember(orgAResource, memberEmail, "John", "Doe");
        orgBResource.members().addMember(member.getId()).close();

        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        clientRep.setConsentRequired(true);
        oauth.clientResource().update(clientRep);
        realm.cleanup().add(r -> {
            clientRep.setConsentRequired(false);
            r.clients().get(clientRep.getId()).update(clientRep);
        });

        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        selectOrganizationPage.assertCurrent();
        selectOrganizationPage.selectOrganization(orgA.getAlias());

        loginPage.fillPassword(memberPassword);
        loginPage.submit();

        oauthGrantPage.assertCurrent();
        oauthGrantPage.accept();
        assertLoginSuccess();
    }

    @Test
    public void testSwitchOrganizationNotAvailableForSingleOrgUser() {
        OrganizationRepresentation org = createOrganization();
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());
        UserRepresentation member = addMember(orgResource);

        // login with "organization" scope — single org member should NOT see org selection
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        // should go directly to password page (no org selection for single-org users)
        assertTrue(loginPage.isPasswordInputPresent());

        // switch organization link should NOT be available
        assertFalse(loginPage.isSwitchOrganizationPresent());
    }

    @Test
    public void testOrganizationClientScopeDefault() {
        OrganizationRepresentation org = createOrganization();
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());
        UserRepresentation member = addMember(orgResource, memberEmail, "John", "Doe");

        // add organization as default scope to the client
        final String testAppId = oauth.clientResource().toRepresentation().getId();
        final String orgScopeId = AdminApiUtil.findClientScopeByName(realm.admin(), OAuth2Constants.ORGANIZATION).toRepresentation().getId();
        oauth.clientResource().removeOptionalClientScope(orgScopeId);
        oauth.clientResource().addDefaultClientScope(orgScopeId);
        realm.cleanup().add(r -> {
            ClientResource res = r.clients().get(testAppId);
            res.removeDefaultClientScope(orgScopeId);
            res.addOptionalClientScope(orgScopeId);
        });

        // set the organization scope although the client scope is default
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getUsername());
        loginUsernamePage.submit();
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        assertLoginSuccess();
    }

    @Test
    public void testSwitchOrganizationNotAvailableWithSpecificScope() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        UserRepresentation member = addMember(orgAResource);
        orgBResource.members().addMember(member.getId()).close();

        // login with specific organization scope — no org selection should be shown
        oauth.scope("organization:" + orgA.getAlias());
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        // should go directly to password page (specific org requested by client)
        assertTrue(loginPage.isPasswordInputPresent());

        // switch organization link should NOT be available
        assertFalse(loginPage.isSwitchOrganizationPresent());
    }

    @Test
    public void testSwitchOrganizationNotAvailableWithWildcardScope() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        UserRepresentation member = addMember(orgAResource);
        orgBResource.members().addMember(member.getId()).close();

        // login with wildcard organization scope — no org selection should be shown
        oauth.scope("organization:*");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        // should go directly to password page (all orgs mapped)
        assertTrue(loginPage.isPasswordInputPresent());

        // switch organization link should NOT be available
        assertFalse(loginPage.isSwitchOrganizationPresent());
    }

    @Test
    public void testUsernamePreservedAfterSwitchOrganization() {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        UserRepresentation member = addMember(orgAResource);
        orgBResource.members().addMember(member.getId()).close();

        // login with "organization" scope to trigger org selection
        oauth.scope("organization");
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();

        // select org A
        selectOrganizationPage.assertCurrent();
        selectOrganizationPage.selectOrganization(orgA.getAlias());

        // verify username is shown on password page
        assertNotNull(loginPage.getAttemptedUsername());
        assertThat(loginPage.getAttemptedUsername(), is(member.getEmail()));

        // switch organization
        loginPage.clickSwitchOrganization();

        // select org B
        selectOrganizationPage.assertCurrent();
        selectOrganizationPage.selectOrganization(orgB.getAlias());

        // username should still be preserved after switching
        assertNotNull(loginPage.getAttemptedUsername());
        assertThat(loginPage.getAttemptedUsername(), is(member.getEmail()));
    }

    @Test
    // See issue #52268
    public void testFallThroughToDefaultIdpForwardsLoginHint() {
        IdentityProviderRepresentation defaultIdp = IdentityProviderBuilder.update(createOrgBroker(organizationName))
                .attribute(IdentityProviderModel.LOGIN_HINT, "true")
                .attribute("authorizationUrl", providerRealm.getBaseUrl() + "/protocol/openid-connect/auth")
                .attribute("tokenUrl", providerRealm.getBaseUrl() + "/protocol/openid-connect/token")
                .attribute("userInfoUrl", providerRealm.getBaseUrl() + "/protocol/openid-connect/userinfo")
                .build();
        createOrganization(realm, organizationName, defaultIdp, organizationName + ".org");
        configureDefaultIdpRedirector(defaultIdp.getAlias());
        providerRealm.dirty();

        // Type an email whose domain does NOT match "neworg.org" — triggers fall-through
        String nonMatchingEmail = "alice@other.example";
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(nonMatchingEmail);
        loginUsernamePage.submit();

        // The username field must be pre-filled with the entered email.
        assertTrue(driver.getCurrentUrl().startsWith(providerRealm.getBaseUrl()), "typed username doesn't match the organization which should cause a redirect to the IdP (provider realm)");
        assertEquals(nonMatchingEmail, loginPage.getUsername(), "login_hint must be forwarded and pre-filled on the IdP login page");
    }

    @Test
    public void testStaleSsoAuthNoteAccountTakeover() {
        // allow the reset-credentials transition used to clear the authenticated user mid-session
        realm.updateWithCleanup(r -> r.resetPasswordAllowed(true));

        // attacker: member of two orgs (forced to the select-organization challenge, which keeps SSO_AUTH set)
        // victim: member of a single org whose email domain resolves to that org
        StaleNoteAttackContext ctx = createStaleNoteAttackContext(null, null);
        Runnable openLogin = () -> {
            oauth.scope("organization");
            oauth.openLoginForm();
        };

        // 1) attacker logs in to establish an SSO session and harvest their identity cookie
        openLogin.run();
        loginAttackerThroughSelectOrganization(ctx);
        assertLoginSuccess();
        Cookie identityCookie = harvestIdentityCookieAndClearSession();

        // 2-5) in a fresh session: restart the flow with the attacker cookie so the cookie authenticator stamps
        // SSO_AUTH with the attacker id, clear the authenticated user through reset-credentials and then submit the
        // victim's username on the identity-first page.
        //
        // Secure expectation: the authentication session still carries the attacker's SSO_AUTH note (never removed
        // by clearUser). Re-authentication must only be trusted for the user it was started for, so binding that note
        // to a now-different user (the victim) must abort the flow instead of silently reusing the attacker's prior
        // authentication state. No authorization code is issued for the victim.
        replayStaleNotesAgainstVictim(openLogin, identityCookie, ctx.victimEmail());
    }

    @Test
    public void testStaleLoaMapStepUpBypass() {
        // allow the reset-credentials transition used to clear the authenticated user mid-session
        realm.updateWithCleanup(r -> r.resetPasswordAllowed(true));

        // add a LoA-based OTP step-up to the browser flow: when an authentication of level >= 2 is requested, the
        // OTP form is required UNLESS level 2 was already reached in a previous authentication. "Previous level"
        // is read from the per-level LOA_MAP note, which the cookie authenticator copies from the identity cookie.
        addLoaOtpStepUp();

        // attacker holds their OWN OTP credential, so they can legitimately reach level 2; the victim is protected
        // by an OTP the attacker does NOT know (the attacker only needs the victim's password)
        StaleNoteAttackContext ctx = createStaleNoteAttackContext(ATTACKER_TOTP_SECRET, VICTIM_TOTP_SECRET);
        Runnable openLogin = this::openOrgLoginRequestingLoa2;

        // 1) attacker performs a full level-2 login (password + their own OTP). This records level 2 in the
        // LOA_MAP note of the attacker's SSO session, which the attacker identity cookie references.
        openLogin.run();
        loginAttackerThroughSelectOrganization(ctx);
        loginTotpPage.assertCurrent();
        // refresh the OTP generator clock just before use so it stays aligned with the server
        setOtpTimeOffset();
        loginTotpPage.login(totp.generateTOTP(ATTACKER_TOTP_SECRET));
        assertLoginSuccess();
        Cookie identityCookie = harvestIdentityCookieAndClearSession();

        // 2-5) in a fresh session: restart the level-2 flow with the attacker cookie so the cookie authenticator copies
        // the attacker's LOA_MAP (containing level 2) into the authentication session, clear the authenticated user
        // through reset-credentials and then submit the victim's username on the identity-first page.
        //
        // Secure expectation: same as above, the stale SSO_AUTH note bound to a different user aborts the flow, so the
        // attacker can never reuse the attacker's LOA_MAP to skip the victim's OTP.
        replayStaleNotesAgainstVictim(openLogin, identityCookie, ctx.victimEmail());
    }

    // --- Helper methods ---

    private void submitIdentityFirstFormWithOrganization(String alias) {
        ((JavascriptExecutor) driver.driver()).executeScript(
                "var form = document.getElementById('kc-form-login');"
                        + "var input = document.createElement('input');"
                        + "input.type = 'hidden';"
                        + "input.name = arguments[0];"
                        + "input.value = arguments[1];"
                        + "form.appendChild(input);",
                OrganizationModel.ORGANIZATION_ATTRIBUTE, alias);
        loginUsernamePage.submit();
    }

    private static final String STEPUP_BROWSER_FLOW = "stepup-loa-browser";
    private static final String ATTACKER_EMAIL = "attacker@attacker.test";
    private static final String ATTACKER_TOTP_SECRET = "attackerotpsecret";
    private static final String VICTIM_TOTP_SECRET = "victimotpsecret99";

    private final TimeBasedOTP totp = new TimeBasedOTP();

    private record StaleNoteAttackContext(String attackerEmail, String victimEmail, String orgAlias) {
    }

    /**
     * Two organizations, an attacker that is a member of both (forced to the select-organization challenge, which keeps
     * the cookie authenticator from completing the flow so it only stamps its notes and defers) and a victim that is a
     * member of a single org whose email domain resolves to that org.
     *
     * @param attackerTotpSecret optional TOTP secret for the attacker, {@code null} for password only
     * @param victimTotpSecret   optional TOTP secret for the victim, {@code null} for password only
     */
    private StaleNoteAttackContext createStaleNoteAttackContext(String attackerTotpSecret, String victimTotpSecret) {
        OrganizationRepresentation orgA = createOrganization();
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());

        // attacker email domain matches neither org
        String attackerId = createOrgMember(orgAResource, ATTACKER_EMAIL, attackerTotpSecret);
        orgBResource.members().addMember(attackerId).close();

        String victimEmail = "victim@" + orgA.getName() + ".org";
        createOrgMember(orgAResource, victimEmail, victimTotpSecret);

        return new StaleNoteAttackContext(ATTACKER_EMAIL, victimEmail, orgA.getAlias());
    }

    /**
     * Identity-first login as the attacker up to and including the password form.
     */
    private void loginAttackerThroughSelectOrganization(StaleNoteAttackContext ctx) {
        loginUsernamePage.fillLoginWithUsernameOnly(ctx.attackerEmail());
        loginUsernamePage.submit();
        selectOrganizationPage.assertCurrent();
        selectOrganizationPage.selectOrganization(ctx.orgAlias());
        assertTrue(loginPage.isPasswordInputPresent());
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
    }

    /**
     * Reads the (HttpOnly) attacker identity cookie from the Keycloak domain and then drops all cookies: the attack
     * runs in a FRESH session, so the root authentication session gets a random id with no bound user session and the
     * completion-time DIFFERENT_USER_AUTHENTICATED guard alone has nothing to compare against.
     */
    private Cookie harvestIdentityCookieAndClearSession() {
        driver.open(oauth.getEndpoints().getIssuer());
        Cookie identityCookie = driver.driver().manage().getCookieNamed("KEYCLOAK_IDENTITY");
        assertNotNull(identityCookie, "attacker identity cookie not established");
        driver.driver().manage().deleteAllCookies();
        return identityCookie;
    }

    /**
     * Replays the stale-notes attack and asserts it is rejected:
     * <ol>
     * <li>start a new request with no cookies -> identity-first username page, extract the login-actions URLs</li>
     * <li>re-inject the attacker identity cookie and restart the flow: resetFlow clears the execution statuses, so the
     * cookie authenticator runs again and stamps its notes (SSO_AUTH, LOA_MAP) for the attacker, then defers to the
     * select-organization challenge. The identity cookie is dropped again.</li>
     * <li>clear the authenticated user without finalizing the flow: the reset-credentials choose-user form renders (no
     * identity cookie) and submitting an unknown username triggers clearUser(). The notes stay set on the still-open
     * authentication session.</li>
     * <li>re-enter the identity-first username page and submit the victim's username</li>
     * <li>expect the error page and no authorization code</li>
     * </ol>
     */
    private void replayStaleNotesAgainstVictim(Runnable openLogin, Cookie identityCookie, String victimEmail) {
        openLogin.run();
        loginUsernamePage.assertCurrent();

        String flowUrl = driver.driver().findElements(By.tagName("form")).stream()
                .map(f -> f.getAttribute("action"))
                .filter(a -> a != null && a.contains("/login-actions/"))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no login-actions form found on identity-first page"));
        String clientId = queryParam(flowUrl, OAuth2Constants.CLIENT_ID);
        String tabId = queryParam(flowUrl, "tab_id");
        String clientData = queryParam(flowUrl, "client_data");
        String loginActionsBase = flowUrl.substring(0, flowUrl.indexOf("/login-actions/")) + "/login-actions/";
        String restartUrl = loginAction(loginActionsBase, "restart", clientId, tabId, clientData);
        String resetUrl = loginAction(loginActionsBase, "reset-credentials", clientId, tabId, clientData);
        String authenticateUrl = loginAction(loginActionsBase, "authenticate", clientId, tabId, clientData);

        driver.driver().manage().addCookie(identityCookie);
        driver.open(restartUrl);
        selectOrganizationPage.assertCurrent();
        driver.driver().manage().deleteCookieNamed("KEYCLOAK_IDENTITY");
        driver.driver().manage().deleteCookieNamed("KEYCLOAK_IDENTITY_LEGACY");

        driver.open(resetUrl);
        loginPasswordResetPage.assertCurrent();
        loginPasswordResetPage.changePassword("does-not-exist@nowhere.test");

        driver.open(authenticateUrl);
        loginUsernamePage.assertCurrent();
        loginUsernamePage.fillLoginWithUsernameOnly(victimEmail);
        loginUsernamePage.submit();

        errorPage.assertCurrent();
        assertThat(errorPage.getError(), Matchers.containsString("Invalid username or password"));
        assertNull(queryParam(driver.getCurrentUrl(), "code"),
                "no authorization code should be issued for the victim without a credential");
    }

    private void setOtpTimeOffset() {
        int offset = TimeBasedOTP.DEFAULT_INTERVAL_SECONDS;
        timeOffSet.set(offset);
        Calendar calendar = Calendar.getInstance();
        calendar.add(Calendar.SECOND, offset);
        totp.setCalendar(calendar);
    }

    private void openOrgLoginRequestingLoa2() {
        ClaimsRepresentation.ClaimValue<String> acr = new ClaimsRepresentation.ClaimValue<>();
        acr.setEssential(true);
        acr.setValues(List.of("2"));
        ClaimsRepresentation claims = new ClaimsRepresentation();
        claims.setIdTokenClaims(Map.of(IDToken.ACR, acr));
        oauth.loginForm().scope("openid", "organization").claims(claims).open();
    }

    private String createOrgMember(OrganizationResource organization, String email, String totpSecret) {
        UserRepresentation user = new UserRepresentation();
        user.setEmail(email);
        user.setUsername(email);
        user.setEnabled(true);
        user.setEmailVerified(true);
        user.setFirstName("First");
        user.setLastName("Last");
        List<CredentialRepresentation> credentials = new ArrayList<>();
        credentials.add(CredentialBuilder.password(memberPassword).build());
        if (totpSecret != null) {
            credentials.add(CredentialBuilder.totp(totpSecret).build());
        }
        user.setCredentials(credentials);

        String userId;
        try (Response response = realm.admin().users().create(user)) {
            userId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> {
            try {
                r.users().get(userId).remove();
            } catch (NotFoundException ignored) {
            }
        });
        organization.members().addMember(userId).close();
        return userId;
    }

    private void addLoaOtpStepUp() {
        // Built-in flows cannot be modified, so copy the browser flow and edit the copy. copyBrowserFlow() is
        // idempotent: it restores the default binding and drops any previous copy with the same alias first.
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session)
                .copyBrowserFlow(STEPUP_BROWSER_FLOW)
                .inForms(forms -> {
                    // Disable the built-in conditional 2FA subflow so the LoA step-up below is the ONLY OTP gate;
                    // otherwise a user with an OTP credential would be prompted for OTP unconditionally, masking the
                    // LoA behaviour. The organization identity-first authenticator in this subflow must be kept.
                    List<AuthenticationExecutionModel> executions = forms.getExecutions();
                    for (int i = 0; i < executions.size(); i++) {
                        String flowId = executions.get(i).getFlowId();
                        if (flowId != null && forms.getRealm().getAuthenticationFlowById(flowId).getAlias()
                                .endsWith("Conditional 2FA")) {
                            forms.updateExecution(i, e -> e.setRequirement(AuthenticationExecutionModel.Requirement.DISABLED));
                        }
                    }

                    // CONDITIONAL subflow: run only when a level >= 2 authentication is required and not yet satisfied
                    forms.addSubFlowExecution(AuthenticationExecutionModel.Requirement.CONDITIONAL, subflow -> subflow
                            .addAuthenticatorExecution(AuthenticationExecutionModel.Requirement.REQUIRED,
                                    ConditionalLoaAuthenticatorFactory.PROVIDER_ID, config -> {
                                        config.getConfig().put(ConditionalLoaAuthenticator.LEVEL, "2");
                                        config.getConfig().put(ConditionalLoaAuthenticator.MAX_AGE, "36000");
                                    })
                            // the second factor enforced by the step-up
                            .addAuthenticatorExecution(AuthenticationExecutionModel.Requirement.REQUIRED,
                                    OTPFormAuthenticatorFactory.PROVIDER_ID));
                })
                .defineAsBrowserFlow());
    }

    private String loginAction(String base, String path, String clientId, String tabId, String clientData) {
        String url = base + path + "?client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                + "&tab_id=" + URLEncoder.encode(tabId, StandardCharsets.UTF_8);
        if (clientData != null) {
            url += "&client_data=" + URLEncoder.encode(clientData, StandardCharsets.UTF_8);
        }
        return url;
    }

    private String queryParam(String url, String name) {
        return UriUtils.parseQueryParameters(
                URI.create(url).getRawQuery(), true).getFirst(name);
    }

    private void openIdentityFirstLoginPage(String username, boolean autoIDPRedirect, String idpAlias, boolean isVisible, boolean clickIdp) {
        oauth.openLoginForm();

        assertTrue(loginPage.isUsernameInputPresent());
        assertNull(loginPage.getUsernameInputError());
        assertFalse(loginPage.isPasswordInputPresent());
        assertFalse(loginPage.isSocialButtonPresent(organizationName + "-identity-provider"));
        if (idpAlias != null) {
            if (isVisible) {
                assertTrue(loginPage.isSocialButtonPresent(idpAlias));
            } else {
                assertFalse(loginPage.isSocialButtonPresent(idpAlias));
            }
        }
        loginUsernamePage.fillLoginWithUsernameOnly(username);
        loginUsernamePage.submit();

        if (clickIdp) {
            assertTrue(loginPage.isPasswordInputPresent());
            assertTrue(loginPage.isSocialButtonPresent(idpAlias));
            loginPage.clickSocial(idpAlias);
        }

        if (autoIDPRedirect) {
            assertThat("Driver should be on the provider realm page right now",
                    driver.getCurrentUrl(), Matchers.containsString("/realms/"));
        } else {
            assertThat("Driver should be on the consumer realm page right now",
                    driver.getCurrentUrl(), Matchers.containsString("/realms/" + realm.getName() + "/"));
        }
    }

    private void assertLoginSuccess() {
        assertNotNull(oauth.parseLoginResponse().getCode());
    }

    private void setAuthenticatorConfig(String key, String value) {
        List<AuthenticationExecutionInfoRepresentation> executions = realm.admin().flows().getExecutions("browser");
        for (AuthenticationExecutionInfoRepresentation execution : executions) {
            if (OrganizationAuthenticatorFactory.ID.equals(execution.getProviderId())) {
                String configId = execution.getAuthenticationConfig();
                if (configId != null) {
                    AuthenticatorConfigRepresentation config = realm.admin().flows().getAuthenticatorConfig(configId);
                    config.getConfig().put(key, value);
                    realm.admin().flows().updateAuthenticatorConfig(configId, config);
                } else {
                    AuthenticatorConfigRepresentation config = new AuthenticatorConfigRepresentation();
                    config.setAlias(OrganizationAuthenticatorFactory.ID + "-config");
                    config.setConfig(new HashMap<>(Map.of(key, value)));
                    try (Response response = realm.admin().flows().newExecutionConfig(execution.getId(), config)) {
                        // config created
                    }
                }
                return;
            }
        }
    }

    private void configureDefaultIdpRedirector(String idpAlias) {
        String copyAlias = "browser-with-default-idp";
        Response response = realm.admin().flows().copy(DefaultAuthenticationFlows.BROWSER_FLOW, Map.of("newName", copyAlias));
        // set the copied flow as default
        realm.updateWithCleanup(r -> r.browserFlow(copyAlias));
        String flowId = ApiUtil.getCreatedId(response);
        realm.cleanup().add(r -> r.flows().deleteFlow(flowId));

        List<AuthenticationExecutionInfoRepresentation> executions = realm.admin().flows().getExecutions(copyAlias);
        AuthenticationExecutionInfoRepresentation redirectorExecution = executions.stream()
                .filter(e -> e.getLevel() == 0
                        && IdentityProviderAuthenticatorFactory.PROVIDER_ID.equals(e.getProviderId()))
                .findFirst()
                .orElseThrow(() -> new RuntimeException("top-level identity-provider-redirector not found in copied browser flow"));

        AuthenticatorConfigRepresentation config = new AuthenticatorConfigRepresentation();
        config.setAlias("default-idp-config");
        config.setConfig(new HashMap<>(Map.of(IdentityProviderAuthenticatorFactory.DEFAULT_PROVIDER, idpAlias)));
        realm.admin().flows().newExecutionConfig(redirectorExecution.getId(), config).close();

        // Move the redirector below the forms subflow so OrganizationAuthenticator
        // shows the username page before the redirector fires.
        long topLevelCount = executions.stream().filter(e -> e.getLevel() == 0).count();
        for (long i = redirectorExecution.getIndex(); i < topLevelCount - 2; i++) {
            realm.admin().flows().lowerPriority(redirectorExecution.getId());
        }
    }

    @Test
    public void testGenericFormForNonOrgDomain() {
        createOrganization();

        submitUsername("user@noorg.org");

        assertTrue(loginPage.isPasswordInputPresent(), "generic form must present the password field");
        assertTrue(loginPage.getErrorMessage().isEmpty(), "no error message expected for a non-org domain");
        assertFalse(loginPage.isSocialButtonPresent(orgBrokerAlias()), "no org broker button expected for a non-org domain");
    }

    @Test
    public void testNoLeakForUnknownUserMatchingOrgDomain() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");

        assertTrue(loginPage.getErrorMessage().isEmpty(),
                "must not leak the 'email domain matches an organization' message");
        assertTrue(loginPage.isPasswordInputPresent(),
                "password field must be shown regardless of whether the user exists");
    }

    @Test
    public void testPublicOrgBrokerShownForUnknownUserIsIntentional() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization(organizationName, true).getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");

        assertTrue(loginPage.isSocialButtonPresent(orgBrokerAlias()),
                "a public org broker is shown by admin configuration (hideOnLogin=false)");
        assertTrue(loginPage.getErrorMessage().isEmpty(),
                "must not leak the 'email domain matches an organization' message");
        assertTrue(loginPage.isPasswordInputPresent(),
                "password field must be shown regardless of whether the user exists");
    }

    @Test
    public void testResponseIndistinguishableFromNonOrgDomain() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");
        boolean orgPasswordPresent = loginPage.isPasswordInputPresent();
        boolean orgErrorPresent = loginPage.getErrorMessage().isPresent();
        boolean orgBrokerPresent = loginPage.isSocialButtonPresent(orgBrokerAlias());
        boolean orgRegisterPresent = loginPage.isRegisterLinkPresent();

        submitUsername("user@noorg.org");
        boolean nonOrgPasswordPresent = loginPage.isPasswordInputPresent();
        boolean nonOrgErrorPresent = loginPage.getErrorMessage().isPresent();
        boolean nonOrgBrokerPresent = loginPage.isSocialButtonPresent(orgBrokerAlias());
        boolean nonOrgRegisterPresent = loginPage.isRegisterLinkPresent();

        assertEquals(nonOrgPasswordPresent, orgPasswordPresent, "password field presence must match");
        assertEquals(nonOrgErrorPresent, orgErrorPresent, "error message presence must match");
        assertEquals(nonOrgBrokerPresent, orgBrokerPresent, "org broker button presence must match");
        assertEquals(nonOrgRegisterPresent, orgRegisterPresent, "registration link presence must match");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testUnknownOrgUserGetsSamePasswordFormAsKnownUser(boolean publicBroker) {
        // with a public organization broker the registration link is hidden, and must stay hidden after a wrong password
        realm.updateWithCleanup(r -> r.registrationAllowed(publicBroker));
        OrganizationResource organization = realm.admin().organizations().get(createOrganization(organizationName, publicBroker).getId());
        clearDomainRouting(organization);
        addMember(organization);
        // a broker of the realm that belongs to no organization
        IdentityProviderRepresentation realmBroker = createOrgBroker("realm-level");
        realmBroker.setHideOnLogin(false);
        realm.admin().identityProviders().create(realmBroker).close();
        realm.cleanup().add(r -> r.identityProviders().get(realmBroker.getAlias()).remove());

        List<Object> known = submitUsernameAndWrongPassword(memberEmail, realmBroker.getAlias());
        List<Object> unknown = submitUsernameAndWrongPassword("nobody@neworg.org", realmBroker.getAlias());

        assertEquals(known, unknown, "the password form must not tell whether the account exists");
    }

    // what the password form shows, before and after a wrong password
    private List<Object> submitUsernameAndWrongPassword(String username, String realmBrokerAlias) {
        List<Object> seen = new ArrayList<>();
        submitUsername(username);
        seen.add("before: execution=" + formExecution() + " register=" + loginPage.isRegisterLinkPresent()
                + " broker=" + loginPage.isSocialButtonPresent(orgBrokerAlias())
                + " realmBroker=" + loginPage.isSocialButtonPresent(realmBrokerAlias));
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        seen.add("after: execution=" + formExecution() + " register=" + loginPage.isRegisterLinkPresent()
                + " broker=" + loginPage.isSocialButtonPresent(orgBrokerAlias())
                + " realmBroker=" + loginPage.isSocialButtonPresent(realmBrokerAlias)
                + " error=" + loginPage.getPasswordInputError().orElse(null));
        return seen;
    }

    private String formExecution() {
        String action = driver.findElement(By.id("kc-form-login")).getAttribute("action");
        return UriUtils.decodeQueryString(URI.create(action).getRawQuery()).getFirst("execution");
    }

    @Test
    public void testUsernameAddedToTheFormOfAnUnknownUserIsIgnored() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        clearDomainRouting(organization);
        addMember(organization);

        submitUsername("nobody@neworg.org");
        ((JavascriptExecutor) driver.driver()).executeScript(
                "var input = document.createElement('input'); input.type = 'hidden'; input.name = 'username'; input.value = arguments[0];"
                        + "document.getElementById('kc-form-login').appendChild(input);", memberEmail);
        loginPage.fillPassword(memberPassword);
        loginPage.submit();

        assertEquals("Invalid username or password.", loginPage.getPasswordInputError().orElse(null),
                "the form of an unknown user must not authenticate another one");
    }

    @Test
    public void testGenericInvalidCredentialsForUnknownOrgUser() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");
        assertTrue(loginPage.isPasswordInputPresent(), "password field must be shown to allow submission");

        loginPage.fillPassword("some-password");
        loginPage.submit();

        assertEquals("Invalid username or password.", loginPage.getPasswordInputError().orElse(null),
                "must return the generic invalid-credentials error");
    }

    @Test
    public void testKnownMemberWrongPasswordShowsGenericInvalidCredentialsError() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        // the member is created with a password credential, so the password form is offered
        addMember(organization);

        submitUsername(memberEmail);
        assertTrue(loginPage.isPasswordInputPresent(), "password field must be shown for a known member");

        loginPage.fillPassword("wrong-password");
        loginPage.submit();

        assertEquals("Invalid username or password.", loginPage.getPasswordInputError().orElse(null),
                "known member with a wrong password must get the same generic error as an unknown user");
    }

    @Test
    public void testPublicOrgBrokerShownOnInvalidPasswordForKnownAndUnknownUser() {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization(organizationName, true).getId());
        clearDomainRouting(organization);
        // known member with a domain-matching email and a password credential
        addMember(organization);

        // unknown user: submit a wrong password and capture the broker visibility on the error response
        submitUsername("nobody@neworg.org");
        assertTrue(loginPage.isPasswordInputPresent(), "password field must be shown for an unknown org user");
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        boolean unknownBrokerPresent = loginPage.isSocialButtonPresent(orgBrokerAlias());

        // known member: submit a wrong password and capture the broker visibility on the error response
        submitUsername(memberEmail);
        assertTrue(loginPage.isPasswordInputPresent(), "password field must be shown for a known member");
        loginPage.fillPassword("wrong-password");
        loginPage.submit();
        boolean knownBrokerPresent = loginPage.isSocialButtonPresent(orgBrokerAlias());

        assertTrue(knownBrokerPresent, "public org broker must remain visible on a known member's invalid-password response");
        assertEquals(knownBrokerPresent, unknownBrokerPresent,
                "public org broker visibility on the invalid-password response must be identical for known and unknown users");
    }

    @Test
    public void testSelfRegistrationSuppressedWithPublicOrgBroker() {
        realm.updateWithCleanup(r -> r.registrationAllowed(true));
        OrganizationResource organization = realm.admin().organizations().get(createOrganization(organizationName, true).getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");

        assertFalse(loginPage.isRegisterLinkPresent(),
                "self-registration link must be suppressed when the org has a public broker");
        assertTrue(loginPage.isSocialButtonPresent(orgBrokerAlias()),
                "the org public broker button must be shown");
    }

    @Test
    public void testSelfRegistrationShownWithoutPublicOrgBroker() {
        realm.updateWithCleanup(r -> r.registrationAllowed(true));
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        clearDomainRouting(organization);

        submitUsername("nobody@neworg.org");

        assertTrue(loginPage.isRegisterLinkPresent(),
                "self-registration link must be shown when there is no public org broker");
        assertFalse(loginPage.isSocialButtonPresent(orgBrokerAlias()),
                "no org broker button expected when the broker is hidden");
    }

    private void submitUsername(String username) {
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(username);
        loginUsernamePage.submit();
    }

    private String orgBrokerAlias() {
        return organizationName + "-identity-provider";
    }

    private void clearDomainRouting(OrganizationResource organization) {
        OrganizationRepresentation orgRep = organization.toRepresentation();
        orgRep.getDomains().forEach(domain -> {
            domain.setIdentityProviderAlias(null);
            domain.setAutoRedirect(false);
        });
        organization.update(orgRep).close();
    }
}
