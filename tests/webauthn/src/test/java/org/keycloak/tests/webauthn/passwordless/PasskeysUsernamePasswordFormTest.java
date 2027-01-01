/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.webauthn.passwordless;

import org.keycloak.WebAuthnConstants;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.Constants;
import org.keycloak.models.credential.WebAuthnCredentialModel;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.organization.authentication.authenticators.browser.OrganizationAuthenticatorFactory;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.AuthenticatorConfigRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.tests.webauthn.AbstractWebAuthnVirtualTest;
import org.keycloak.tests.webauthn.authenticators.DefaultVirtualAuthOptions;

import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;

/**
 *
 * @author rmartinc
 */
public class PasskeysUsernamePasswordFormTest extends AbstractWebAuthnVirtualTest {

    @Override
    protected void switchExecutionInBrowserFormToPasswordless() {
        managedRealm.updateWithCleanup(r -> r.browserFlow(DefaultAuthenticationFlows.BROWSER_FLOW));
        UserRepresentation user = AdminApiUtil.findUserByUsername(managedRealm.admin(), USERNAME);
        if (user != null) {
            managedRealm.admin().users().delete(user.getId());
        }
    }

    @Override
    public boolean isPasswordless() {
        return true;
    }

    @ParameterizedTest
    @ValueSource(strings = {"conditional", "optional"})
    public void webauthnLoginWithDiscoverableCredential(String mediation) {
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.PASSKEYS.getOptions());

        // set passwordless policy for discoverable credentials
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(null)
                            .userVerificationRequirement(null)
                            .passkeysEnabled(true)
                            .mediation(mediation)
            ));

            checkWebAuthnConfiguration(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED, Constants.WEBAUTHN_POLICY_OPTION_REQUIRED);

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();
            events.clear();

            // the user should be automatically logged in using the discoverable credential
            oAuthClient.openLoginForm();

            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            logout();
        }
    }

    @Test
    public void passwordLoginWithNonDiscoverableCredential() {
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.PASSKEYS.getOptions());

        // set passwordless policy not specified, key will not be discoverable
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(Constants.DEFAULT_WEBAUTHN_POLICY_NOT_SPECIFIED)
                            .userVerificationRequirement(Constants.DEFAULT_WEBAUTHN_POLICY_NOT_SPECIFIED)
                            .passkeysEnabled(true)
            ));

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();

            events.clear();

            // login should be done manually but webauthn is enabled
            oAuthClient.openLoginForm();
            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // invalid login first
            loginPage.fillLogin(USERNAME, "invalid-password");
            loginPage.submit();
            loginPage.waitForUsernameInputError("Invalid username or password.");
            Assertions.assertTrue(loginPage.getPasswordInputError().isEmpty());
            EventAssertion.assertError(events.poll())
                    .type(EventType.LOGIN_ERROR)
                    .hasCodeId()
                    .userId(user.getId())
                    .details(Details.USERNAME, USERNAME)
                    .error(Errors.INVALID_USER_CREDENTIALS);

            // login OK now
            loginPage.fillLogin(USERNAME, PASSWORD);
            loginPage.submit();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, USERNAME)
                    .withoutDetails(Details.CREDENTIAL_TYPE);

            logout();
        }
    }

    @Test
    public void passwordLoginWithExternalKey() {
        // use a default resident key which is not shown in conditional UI
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.DEFAULT_RESIDENT_KEY.getOptions());

        // set passwordless policy for discoverable credentials
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .userVerificationRequirement(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .passkeysEnabled(true)
            ));

            checkWebAuthnConfiguration(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED, Constants.WEBAUTHN_POLICY_OPTION_REQUIRED);

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();
            events.clear();

            // open login page, the key is not internal so not opened by default
            oAuthClient.openLoginForm();

            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // force login using webauthn link
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            logout();
            events.clear();

            // set authenticatorAttachment to platform with modal mediation;
            // no platform authenticator is available so the modal must not be shown
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.authenticatorAttachment("platform")
                            .mediation("optional")
            ));

            oAuthClient.openLoginForm();

            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // no modal was shown, force login using webauthn link
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            logout();
        }
    }

    // Test users is able to authenticate with passkey during re-authentication (for example when OIDC parameter prompt=login is used)
    @Test
    public void webauthnLoginWithExternalKey_reauthentication() {
        // use a default resident key which is not shown in conditional UI
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.DEFAULT_RESIDENT_KEY.getOptions());

        // set passwordless policy for discoverable credentials
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .userVerificationRequirement(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .passkeysEnabled(Boolean.TRUE)
            ));

            checkWebAuthnConfiguration(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED, Constants.WEBAUTHN_POLICY_OPTION_REQUIRED);

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();
            events.clear();

            // open login page, the key is not internal so not opened by default
            oAuthClient.openLoginForm();

            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // force login using webauthn link
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            // Re-authentication now with prompt=login. Passkeys login should be possible.
            oAuthClient.loginForm()
                    .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                    .open();

            loginPage.assertCurrent();
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());
            Assertions.assertEquals("Please re-authenticate to continue", loginPage.getInfoMessage().orElse(null));

            // force login using webauthn link
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            logout();
        }
    }

    // Test user re-authentication with password when passkeys feature enabled, but passkeys is not enabled for the realm. Passkeys should not be shown during re-authentication
    @Test
    public void reauthenticationOfUserWithoutPasskey() {
        // set passwordless policy for discoverable credentials
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.passkeysEnabled(false)
            ));

            // Login with password
            oAuthClient.openLoginForm();

            // WebAuthn elements not available
            loginPage.assertCurrent();
            Assertions.assertThrows(NoSuchElementException.class, () -> driver.findElement(By.xpath("//form[@id='webauth']")));

            // Login with password
            loginPage.fillLogin("test-user@localhost", PASSWORD);
            loginPage.submit();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            events.clear();

            // Re-authentication now with prompt=login. Passkeys login should not be available on the page as this user does not have passkey
            oAuthClient.loginForm()
                    .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                    .open();

            loginPage.assertCurrent();
            Assertions.assertEquals("Please re-authenticate to continue", loginPage.getInfoMessage().orElse(null));
            Assertions.assertThrows(NoSuchElementException.class, () -> driver.findElement(By.xpath("//form[@id='webauth']")));

            // Login with password
            loginPage.fillPassword(PASSWORD);
            loginPage.submit();

            UserRepresentation testUser = AdminApiUtil.findUserByUsername(managedRealm.admin(), "test-user@localhost");

            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(testUser.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, testUser.getUsername())
                    .withoutDetails(Details.CREDENTIAL_TYPE, WebAuthnConstants.USER_VERIFICATION_CHECKED);

            logout();
        }
    }

    // Test user, which has both passkey and password, is able to re-authenticate with any of those. Also checks that re-authentication works after failed login (incorrect password)
    @Test
    public void webauthnLoginWithExternalKey_reauthenticationWithPasswordOrPasskey() {
        // use a default resident key which is not shown in conditional UI
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.DEFAULT_RESIDENT_KEY.getOptions());

        // set passwordless policy for discoverable credentials
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .userVerificationRequirement(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .passkeysEnabled(true)
            ));

            checkWebAuthnConfiguration(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED, Constants.WEBAUTHN_POLICY_OPTION_REQUIRED);

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();

            // open login page, the key is not internal so not opened by default
            oAuthClient.openLoginForm();

            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // force login using webauthn link
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            // Re-authentication now with prompt=login. Passkeys login should be possible.
            oAuthClient.loginForm()
                    .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                    .open();

            loginPage.assertCurrent();
            Assertions.assertEquals("Please re-authenticate to continue", loginPage.getInfoMessage().orElse(null));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // incorrect password (password of different user)
            loginPage.fillPassword("invalid-password");
            loginPage.submit();
            Assertions.assertEquals("Invalid username or password.", loginPage.waitForPasswordInputError());

            // Check that passkeys elements still available for this user
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            events.clear();

            // re-authenticate using passkey credential
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            // Successful event - passkey login
            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            // Re-authenticate again
            oAuthClient.loginForm()
                    .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                    .open();

            // incorrect password (password of different user)
            loginPage.fillPassword("invalid-password");
            loginPage.submit();
            Assertions.assertEquals("Invalid username or password.", loginPage.waitForPasswordInputError());

            events.clear();

            // Remove the server-side passkey while the virtual authenticator still holds it.
            CredentialRepresentation passkey = userResource().credentials().stream()
                    .filter(credential -> WebAuthnCredentialModel.TYPE_PASSWORDLESS.equals(credential.getType()))
                    .findFirst()
                    .orElseThrow();
            userResource().removeCredential(passkey.getId());

            webAuthnLoginPage.clickAuthenticate();
            loginPage.assertCurrent();
            Assertions.assertEquals("Unknown user authenticated by the Passkey.", loginPage.getErrorMessage().orElse(null));
            Assertions.assertThrows(NoSuchElementException.class, () -> driver.findElement(By.xpath("//form[@id='webauth']")));

            events.clear();

            // re-authenticate using password now
            loginPage.fillPassword(PASSWORD);
            loginPage.submit();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            // Succesful event - password login
            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .withoutDetails(Details.CREDENTIAL_TYPE, WebAuthnConstants.USER_VERIFICATION_CHECKED);

            logout();
        }
    }

    @Test
    public void passwordLoginWithExternalKeyAndRememberMe() {
        // use a default resident key which is not shown in conditional UI
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.DEFAULT_RESIDENT_KEY.getOptions());

        // set passwordless policy for discoverable credentials and enable remember me
        {
            managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                    builder.rpEntityName("localhost")
                            .residentKey(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .userVerificationRequirement(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                            .passkeysEnabled(Boolean.TRUE)
            ));
            managedRealm.updateWithCleanup(r -> r.setRememberMe(Boolean.TRUE));

            registerDefaultUser();

            UserRepresentation user = userResource().toRepresentation();
            MatcherAssert.assertThat(user, Matchers.notNullValue());

            logout();

            events.clear();

            // login should be done manually but webauthn is enabled
            oAuthClient.openLoginForm();
            loginPage.assertCurrent();
            MatcherAssert.assertThat(loginPage.getUsernameAutocomplete(), Matchers.is("username webauthn"));
            MatcherAssert.assertThat(driver.findElement(By.xpath("//form[@id='webauth']")), Matchers.notNullValue());

            // force login using webauthn link
            loginPage.rememberMe(true);
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion loginEvent = EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.REMEMBER_ME, "true")
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true");

            // clear the session and check remember me is present
            managedRealm.admin().deleteSession(loginEvent.getEvent().getSessionId(), false);
            oAuthClient.openLoginForm();
            loginPage.assertCurrent();
            Assertions.assertEquals(user.getUsername(), loginPage.getUsername());
            Assertions.assertTrue(loginPage.isRememberMe());

            // uncheck remember me and process normally
            loginPage.rememberMe(false);
            webAuthnLoginPage.clickAuthenticate();
            Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.LOGIN)
                    .hasSessionId()
                    .userId(user.getId())
                    .hasCodeId()
                    .details(Details.USERNAME, user.getUsername())
                    .details(Details.CREDENTIAL_TYPE, WebAuthnCredentialModel.TYPE_PASSWORDLESS)
                    .details(WebAuthnConstants.USER_VERIFICATION_CHECKED, "true")
                    .withoutDetails(Details.REMEMBER_ME);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "true, nobody@example.test",
            "true, nobody@outside.test",
            "false, nobody@example.test",
            "false, nobody@outside.test"
    })
    public void unknownAddressWithMembershipRequired(boolean membershipRequired, String address) {
        // use a default resident key which is not shown in conditional UI
        getVirtualAuthManager().useAuthenticator(DefaultVirtualAuthOptions.DEFAULT_RESIDENT_KEY.getOptions());

        managedRealm.updateWithCleanup(r -> r.webAuthn(true, builder ->
                builder.rpEntityName("localhost")
                        .residentKey(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                        .userVerificationRequirement(Constants.WEBAUTHN_POLICY_OPTION_REQUIRED)
                        .passkeysEnabled(true)
        ));

        // the user has a passkey but is not a member of any organization
        registerDefaultUser();
        logout();

        managedRealm.updateWithCleanup(r -> r.organizationsEnabled(true));
        OrganizationRepresentation organization = new OrganizationRepresentation();
        organization.setName("org");
        organization.setAlias("org");
        organization.addDomain(new OrganizationDomainRepresentation("example.test"));
        String organizationId = ApiUtil.getCreatedId(managedRealm.admin().organizations().create(organization));
        try {
            setRequiresUserMembership(membershipRequired);
            events.clear();

            oAuthClient.openLoginForm();
            loginUsernamePage.assertCurrent();
            loginUsernamePage.fillLoginWithUsernameOnly(address);
            loginUsernamePage.submit();

            loginPage.assertCurrent();
            // outside of the organization domains no passkey is offered when membership is required
            boolean passkeyOffered = !membershipRequired || address.endsWith("@example.test");
            Assertions.assertEquals(passkeyOffered, !driver.driver().findElements(By.id("webauth")).isEmpty());

            if (!membershipRequired) {
                return;
            }

            if (passkeyOffered) {
                // on an organization domain the passkey is offered, and membership is checked for its owner
                webAuthnLoginPage.clickAuthenticate();
                errorPage.assertCurrent();
                MatcherAssert.assertThat(errorPage.getError(), Matchers.containsString("not a member of"));
            } else {
                // a passkey response posted to this page anyway is not processed
                ((JavascriptExecutor) driver.driver()).executeScript("""
                        const form = document.createElement('form');
                        form.method = 'post';
                        form.action = document.getElementById('kc-form-login').action;
                        const error = document.createElement('input');
                        error.name = 'error';
                        error.value = 'NotAllowedError';
                        form.appendChild(error);
                        document.body.appendChild(form);
                        form.submit();
                        """);
                Assertions.assertEquals("Invalid username or password.", loginPage.waitForPasswordInputError());
            }
        } finally {
            // has to run while organizations are still enabled for the realm
            managedRealm.admin().organizations().get(organizationId).delete().close();
        }
    }

    private void setRequiresUserMembership(boolean value) {
        AuthenticationExecutionInfoRepresentation execution = managedRealm.admin().flows()
                .getExecutions(DefaultAuthenticationFlows.BROWSER_FLOW).stream()
                .filter(e -> OrganizationAuthenticatorFactory.ID.equals(e.getProviderId()))
                .findFirst()
                .orElseThrow();
        AuthenticatorConfigRepresentation config = new AuthenticatorConfigRepresentation();
        config.setAlias("organization-membership");
        config.getConfig().put(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.toString(value));
        String configId = ApiUtil.getCreatedId(managedRealm.admin().flows().newExecutionConfig(execution.getId(), config));
        managedRealm.cleanup().add(r -> r.flows().removeAuthenticatorConfig(configId));
    }
}
