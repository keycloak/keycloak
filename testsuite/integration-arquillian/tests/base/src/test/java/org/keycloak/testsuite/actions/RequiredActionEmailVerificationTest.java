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
package org.keycloak.testsuite.actions;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.authentication.actiontoken.verifyemail.VerifyEmailActionToken;
import org.keycloak.common.Profile;
import org.keycloak.common.util.KeycloakUriBuilder;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserModel.RequiredAction;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.realm.RealmAttributesBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testsuite.AbstractTestRealmKeycloakTest;
import org.keycloak.testsuite.AssertEvents;
import org.keycloak.testsuite.admin.AdminApiUtil;
import org.keycloak.testsuite.arquillian.AuthServerTestEnricher;
import org.keycloak.testsuite.cluster.AuthenticationSessionFailoverClusterTest;
import org.keycloak.testsuite.pages.ErrorPage;
import org.keycloak.testsuite.pages.InfoPage;
import org.keycloak.testsuite.pages.LoginPage;
import org.keycloak.testsuite.pages.LoginPasswordUpdatePage;
import org.keycloak.testsuite.pages.ProceedPage;
import org.keycloak.testsuite.pages.RegisterPage;
import org.keycloak.testsuite.pages.VerifyEmailPage;
import org.keycloak.testsuite.pages.VerifyProfilePage;
import org.keycloak.testsuite.updaters.UserAttributeUpdater;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.InfinispanTestTimeServiceRule;
import org.keycloak.testsuite.util.MailServer;
import org.keycloak.testsuite.util.MailUtils;
import org.keycloak.testsuite.util.SecondBrowser;
import org.keycloak.testsuite.util.TestAppHelper;
import org.keycloak.testsuite.util.oauth.OAuthClient;

import org.hamcrest.Matchers;
import org.jboss.arquillian.drone.api.annotation.Drone;
import org.jboss.arquillian.graphene.page.Page;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.jupiter.api.Assertions;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import static org.keycloak.authentication.requiredactions.VerifyEmail.EMAIL_RESEND_COOLDOWN_KEY_PREFIX;

import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
public class RequiredActionEmailVerificationTest extends AbstractTestRealmKeycloakTest {

    @Rule
    public AssertEvents events = new AssertEvents(this);

    @Rule
    public MailServer mail = new MailServer();

    @Rule
    public InfinispanTestTimeServiceRule ispnTestTimeService = new InfinispanTestTimeServiceRule(this);

    @Page
    protected LoginPage loginPage;

    @Page
    protected VerifyEmailPage verifyEmailPage;

    @Page
    protected VerifyProfilePage verifyProfilePage;

    @Page
    protected RegisterPage registerPage;

    @Page
    protected LoginPasswordUpdatePage updatePasswordPage;

    @Page
    protected InfoPage infoPage;

    @Page
    protected ProceedPage proceedPage;

    @Page
    protected ErrorPage errorPage;

    private String testUserId;

    @Drone
    @SecondBrowser
    protected WebDriver driver2;

    @Page
    @SecondBrowser
    protected LoginPasswordUpdatePage updatePasswordPageSecondBrowser;

    @Page
    @SecondBrowser
    protected InfoPage infoPageSecondBrowser;

    @Override
    public void configureTestRealm(RealmRepresentation testRealm) {
        testRealm.setVerifyEmail(Boolean.TRUE);
        ActionUtil.findUserInRealmRep(testRealm, "test-user@localhost").setEmailVerified(Boolean.FALSE);
    }

    @Before
    public void before() {
        AdminApiUtil.removeUserByUsername(managedRealm.admin(), "test-user@localhost");
        UserRepresentation user = UserBuilder.create().enabled(true)
                .username("test-user@localhost")
                .firstName("test-user")
                .lastName("test-user")
                .emailVerified(false)
                .email("test-user@localhost").build();
        testUserId = AdminApiUtil.createUserAndResetPasswordWithAdminClient(managedRealm.admin(), user, "password");

        clearCooldownForUser();
    }

    private void clearCooldownForUser() {
        String cooldownKey = EMAIL_RESEND_COOLDOWN_KEY_PREFIX + testUserId;
        testingClient.server().run(session -> session.singleUseObjects().remove(cooldownKey));
    }

    protected boolean removeVerifyProfileAtImport() {
        // in this test verify profile is enabled
        return false;
    }

    /**
     * see KEYCLOAK-4163
     */
    @Test
    public void verifyEmailConfig() throws MessagingException {

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        // see testsuite/integration-arquillian/tests/base/src/test/resources/testrealm.json
        Assertions.assertEquals("<auto+bounces@keycloak.org>", message.getHeader("Return-Path")[0]);
        // displayname <email@example.org>
        Assertions.assertEquals("Keycloak SSO <auto@keycloak.org>", message.getHeader("From")[0]);
        Assertions.assertEquals("Keycloak no-reply <reply-to@keycloak.org>", message.getHeader("Reply-To")[0]);
    }

    @Test
    public void verifyEmailExisting() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getReceivedMessages()[0];

        String verificationUrl = getEmailLink(message);

        EventAssertion emailEvent = EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL).details("email", "test-user@localhost");
        EventRepresentation sendEvent = emailEvent.getEvent();
        String mailCodeId = sendEvent.getDetails().get(Details.CODE_ID);

        driver.navigate().to(verificationUrl.trim());

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_EMAIL)
          .userId(testUserId)
          .details(Details.USERNAME, "test-user@localhost")
          .details(Details.EMAIL, "test-user@localhost")
          .details(Details.CODE_ID, mailCodeId);

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        EventAssertion.expectLoginSuccess(events.poll()).userId(testUserId).sessionId(mailCodeId).details(Details.USERNAME, "test-user@localhost");
    }

    @Test
    public void verifyEmailRegister() throws IOException {
        oauth.openLoginForm();
        loginPage.clickRegister();
        registerPage.registerWithoutPassword("firstName", "lastName", "email@mail.com", "verifyEmail");

        String userId = EventAssertion.expectRegisterSuccess(events.poll()).clientId(oauth.getClientId()).details(Details.USERNAME, "verifyEmail").details(Details.EMAIL, "email@mail.com").getEvent().getUserId();

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getReceivedMessages()[0];

        EventRepresentation sendEvent = EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL).userId(userId).details(Details.USERNAME, "verifyemail").details("email", "email@mail.com").getEvent();
        String mailCodeId = sendEvent.getDetails().get(Details.CODE_ID);

        String verificationUrl = getEmailLink(message);

        driver.navigate().to(verificationUrl.trim());

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_EMAIL)
          .userId(userId)
          .details(Details.USERNAME, "verifyemail")
          .details(Details.EMAIL, "email@mail.com")
          .details(Details.CODE_ID, mailCodeId);

        updatePasswordOnChangePasswordPage(updatePasswordPage, userId);

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        EventAssertion.expectLoginSuccess(events.poll()).userId(userId).sessionId(mailCodeId).details(Details.USERNAME, "verifyemail");
    }

    private void updatePasswordOnChangePasswordPage(LoginPasswordUpdatePage updatePasswordPage, String userId) {
        updatePasswordPage.assertCurrent();
        updatePasswordPage.changePassword("password", "password");
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.UPDATE_PASSWORD)
                .hasCodeId()
                .details(Details.CREDENTIAL_TYPE, PasswordCredentialModel.TYPE)
                .userId(userId)
                .withoutDetails(Details.CONSENT);
        EventAssertion.expectRequiredAction(events.poll()).type(EventType.UPDATE_CREDENTIAL)
                .details(Details.CREDENTIAL_TYPE, PasswordCredentialModel.TYPE)
                .userId(userId);
    }

    @Test
    public void verifyEmailRegisterWithSecondBrowser() throws IOException {
        oauth.openLoginForm();
        loginPage.clickRegister();
        registerPage.registerWithoutPassword("firstName", "lastName", "email-br2@mail.com", "verifyemail-br2");

        String userId = EventAssertion.expectRegisterSuccess(events.poll()).clientId(oauth.getClientId()).details(Details.USERNAME, "verifyemail-br2").details(Details.EMAIL, "email-br2@mail.com").getEvent().getUserId();
        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getReceivedMessages()[0];
        EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL).userId(userId).details(Details.USERNAME, "verifyemail-br2").details("email", "email-br2@mail.com");

        // open link in the second browser without the session and follow the link
        String verificationUrl = getEmailLink(message);
        driver2.navigate().to(verificationUrl.trim());
        final WebElement proceedLink = driver2.findElement(By.linkText("» Click here to proceed"));
        assertThat(proceedLink, Matchers.notNullValue());

        // check if the initial client is preserved
        String link = proceedLink.getAttribute("href");
        assertThat(link, Matchers.containsString("client_id=test-app"));
        proceedLink.click();
        events.clear();

        // should update password in the second browser
        updatePasswordPageSecondBrowser.setDriver(driver2);
        updatePasswordOnChangePasswordPage(updatePasswordPageSecondBrowser, userId);
        infoPageSecondBrowser.setDriver(driver2);
        infoPageSecondBrowser.assertCurrent();
        Assertions.assertEquals("Your account has been updated.", infoPageSecondBrowser.getInfo());

        // Refresh in the original browser. Authentication session is expired and user needs to login from the beginning
        infoPage.setDriver(driver);
        driver.navigate().refresh();
        loginPage.assertCurrent();
        Assertions.assertEquals("Your login attempt timed out. Login will start from the beginning.", loginPage.getError());
        loginPage.login("verifyemail-br2", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void verifyEmailRegisterSetLocale() throws IOException {
        RealmRepresentation realm = managedRealm.admin().toRepresentation();
        realm.setInternationalizationEnabled(true);
        realm.setSupportedLocales(Set.of("en", "pt"));
        managedRealm.admin().update(realm);
        oauth.openLoginForm();
        loginPage.clickRegister();
        loginPage.openLanguage("Português");
        registerPage.registerWithoutPassword("firstName", "lastName", "locale@mail.com", "locale");

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getReceivedMessages()[0];
        String verificationUrl = getEmailLink(message);

        driver.manage().deleteAllCookies();
        driver.navigate().to(verificationUrl.trim());
        assertTrue(driver.getPageSource().contains("Confirme a validade do endereço"));
    }

    @Test
    public void verifyEmailPagesUseUserLocale() throws IOException {
        RealmRepresentation realm = managedRealm.admin().toRepresentation();
        realm.setInternationalizationEnabled(true);
        realm.setSupportedLocales(Set.of("en", "de"));
        managedRealm.admin().update(realm);
        UserResource userResource = managedRealm.admin().users().get(testUserId);
        UserRepresentation user = userResource.toRepresentation();
        user.singleAttribute(UserModel.LOCALE, "de");
        userResource.update(user);

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");
        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        String verificationUrl = getEmailLink(mail.getLastReceivedMessage());

        // the browser asks for English, every page of the flow uses the user's locale, heading included
        driver.manage().deleteAllCookies();
        driver.navigate().to(verificationUrl.trim());
        infoPage.assertCurrent();
        assertPageInGerman("E-Mail-Adresse bestätigen");
        assertTrue(infoPage.getInfo().startsWith("Bestätigen Sie, dass die E-Mail-Adresse"));

        infoPage.clickToContinueDe();
        infoPage.assertCurrent();
        assertPageInGerman("E-Mail-Adresse verifiziert");

        userResource.sendVerifyEmail();
        driver.navigate().to(getEmailLink(mail.getLastReceivedMessage()).trim());
        infoPage.assertCurrent();
        assertPageInGerman("E-Mail-Adresse verifiziert");
    }

    private void assertPageInGerman(String heading) {
        assertEquals("de", driver.findElement(By.tagName("html")).getAttribute("lang"));
        assertEquals(heading, driver.findElement(By.id("kc-page-title")).getText());
    }

    @Test
    public void verifyEmailFromAnotherAccountWhenUserIsAuthenticated() throws Exception {
        oauth.openLoginForm();
        loginPage.clickRegister();
        String username1 = KeycloakModelUtils.generateId();
        registerPage.registerWithoutPassword("firstName", "lastName", username1 + "@mail.com", username1);
        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getReceivedMessages()[0];
        String verificationLink1 = getEmailLink(message);

        oauth.openLoginForm();
        loginPage.clickRegister();
        String username2 = KeycloakModelUtils.generateId();
        registerPage.registerWithoutPassword("firstName", "lastName", username2 + "@mail.com", username2);
        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(2, mail.getReceivedMessages().length);
        message = mail.getReceivedMessages()[1];
        String verificationLink2 = getEmailLink(message);
        driver.navigate().to(verificationLink2.trim());
        updatePasswordPage.assertCurrent();
        updatePasswordPage.changePassword("password", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
        driver.navigate().to(verificationLink1.trim());
        assertTrue(errorPage.getError().contains("You are already authenticated as different user"));
        UserRepresentation user1 = managedRealm.admin().users().search(username1).get(0);
        UserRepresentation user2 = managedRealm.admin().users().search(username2).get(0);
        assertFalse(user1.isEmailVerified());
        assertTrue(user2.isEmailVerified());
    }

    @Test
    public void verifyEmailFromAnotherAccountAfterEmalIsVerified() throws Exception {
        oauth.openLoginForm();
        loginPage.clickRegister();
        String username1 = KeycloakModelUtils.generateId();
        registerPage.registerWithoutPassword("firstName", "lastName", username1 + "@mail.com", username1);
        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getReceivedMessages()[0];
        String verificationLink1 = getEmailLink(message);

        oauth.openLoginForm();
        loginPage.clickRegister();
        String username2 = KeycloakModelUtils.generateId();
        registerPage.registerWithoutPassword("firstName", "lastName", username2 + "@mail.com", username2);
        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(2, mail.getReceivedMessages().length);
        message = mail.getReceivedMessages()[1];
        String verificationLink2 = getEmailLink(message);

        driver.navigate().to(verificationLink1.trim());
        updatePasswordPage.assertCurrent();
        updatePasswordPage.changePassword("password", "password");

        driver.navigate().to(verificationLink2.trim());
        assertTrue(errorPage.getError().contains("You are already authenticated as different user"));
    }

    @Test
    public void verifyEmailResend() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        EventRepresentation sendEvent = EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL)
          .details("email", "test-user@localhost")
          .getEvent();
        String mailCodeId = sendEvent.getDetails().get(Details.CODE_ID);

        clearCooldownForUser();
        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL)
          .details(Details.CODE_ID, mailCodeId)
          .details("email", "test-user@localhost");

        Assertions.assertEquals(2, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();
        String verificationUrl = getEmailLink(message);

        driver.navigate().to(verificationUrl.trim());

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_EMAIL)
          .userId(testUserId)
          .details(Details.USERNAME, "test-user@localhost")
          .details(Details.EMAIL, "test-user@localhost")
          .details(Details.CODE_ID, mailCodeId);

        EventAssertion.expectLoginSuccess(events.poll()).userId(testUserId).sessionId(mailCodeId).details(Details.USERNAME, "test-user@localhost");
    }

    @Test
    public void verifyEmailResendTooFast() {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        verifyEmailPage.clickResendEmail();
        assertThat(verifyEmailPage.getFeedbackText(), Matchers.containsString("You must wait"));
        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        try {
            timeOffSet.set(40);
            verifyEmailPage.clickResendEmail();
            Assertions.assertEquals(2, mail.getReceivedMessages().length);
        } finally {
            timeOffSet.set(0);
        }

    }

    @Test
    public void verifyEmailResendWithRefreshes() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();
        driver.navigate().refresh();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        EventRepresentation sendEvent = EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL)
          .details("email", "test-user@localhost").getEvent();
        String mailCodeId = sendEvent.getDetails().get(Details.CODE_ID);

        clearCooldownForUser();
        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();
        driver.navigate().refresh();

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL)
          .details(Details.CODE_ID, mailCodeId)
          .details("email", "test-user@localhost");

        Assertions.assertEquals(2, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();
        String verificationUrl = getEmailLink(message);

        driver.navigate().to(verificationUrl.trim());

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_EMAIL)
          .userId(testUserId)
          .details(Details.USERNAME, "test-user@localhost")
          .details(Details.EMAIL, "test-user@localhost")
          .details(Details.CODE_ID, mailCodeId);

        EventAssertion.expectLoginSuccess(events.poll()).userId(testUserId).sessionId(mailCodeId).details(Details.USERNAME, "test-user@localhost");
    }

    @Test
    public void verifyEmailResendFirstStillValidEvenWithSecond() throws IOException {
        // Email verification can be performed any number of times
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        clearCooldownForUser();
        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(2, mail.getReceivedMessages().length);

        MimeMessage message1 = mail.getReceivedMessages()[0];

        String verificationUrl1 = getEmailLink(message1);

        driver.navigate().to(verificationUrl1.trim());

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        MimeMessage message2 = mail.getReceivedMessages()[1];

        String verificationUrl2 = getEmailLink(message2);

        events.clear();
        driver.navigate().to(verificationUrl2.trim());
        EventRepresentation eventRep = EventAssertion.assertError(events.poll()).type(EventType.VERIFY_EMAIL_ERROR)
                .error(Errors.EMAIL_ALREADY_VERIFIED)
                .getEvent();
        Assertions.assertNotEquals(oauth.getRedirectUri(), eventRep.getDetails().get(Details.REDIRECT_URI));
        infoPage.assertCurrent();
        Assertions.assertEquals("Your email address has been verified already.", infoPage.getInfo());
    }

    @Test
    public void verifyEmailResendFirstAndSecondStillValid() throws IOException {
        // Email verification can be performed any number of times
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        clearCooldownForUser();
        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(2, mail.getReceivedMessages().length);

        MimeMessage message1 = mail.getReceivedMessages()[0];

        String verificationUrl1 = getEmailLink(message1);

        driver.navigate().to(verificationUrl1.trim());

        AccountHelper.logout(managedRealm.admin(), "test-user@localhost");

        MimeMessage message2 = mail.getReceivedMessages()[1];

        String verificationUrl2 = getEmailLink(message2);

        driver.navigate().to(verificationUrl2.trim());

        assertEquals("Your email address has been verified already.", infoPage.getInfo());
    }

    @Test
    public void verifyEmailResendAndVerifyWithLatestLink() throws IOException {
        // Email verification can be performed any number of times
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");
        clearCooldownForUser();
        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();
        Assertions.assertEquals(2, mail.getReceivedMessages().length);
        MimeMessage message1 = mail.getReceivedMessages()[0];
        String verificationUrl1 = getEmailLink(message1);

        MimeMessage message2 = mail.getReceivedMessages()[1];
        String verificationUrl2 = getEmailLink(message2);
        driver.navigate().to(verificationUrl2.trim());
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        driver.navigate().to(verificationUrl1.trim());
        assertEquals("Your email address has been verified already.", infoPage.getInfo());
    }

    @Test
    public void verifyEmailNewBrowserSession() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        EventAssertion emailEvent = EventAssertion.expectRequiredAction(events.poll()).type(EventType.SEND_VERIFY_EMAIL).details("email", "test-user@localhost");
        EventRepresentation sendEvent = emailEvent.getEvent();

        String mailCodeId = sendEvent.getDetails().get(Details.CODE_ID);

        driver.manage().deleteAllCookies();

        driver.navigate().to(verificationUrl.trim());
        proceedPage.assertCurrent();
        proceedPage.clickProceedLink();
        infoPage.assertCurrent();

        EventRepresentation eventRep = EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_EMAIL)
          .userId(testUserId)
          .clientId(oauth.getClientId())   // the "test-app" client specified in loginPage.open() is expected
          .getEvent();
        Assertions.assertNotEquals(mailCodeId, eventRep.getDetails().get(Details.CODE_ID));
        Assertions.assertNotEquals(oauth.getRedirectUri(), eventRep.getDetails().get(Details.REDIRECT_URI));

        infoPage.assertCurrent();
        assertEquals("Your email address has been verified.", infoPage.getInfo());

        oauth.openLoginForm();
        loginPage.assertCurrent();
    }

    @Test
    public void verifyEmailInvalidKeyInVerficationLink() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        verificationUrl = KeycloakUriBuilder.fromUri(verificationUrl).replaceQueryParam(Constants.KEY, "foo").build().toString();

        events.poll();

        driver.navigate().to(verificationUrl.trim());

        errorPage.assertCurrent();
        assertEquals("An error occurred, please login again through your application.", errorPage.getError());

        EventAssertion.assertError(events.poll()).type(EventType.EXECUTE_ACTION_TOKEN_ERROR)
                .error(Errors.INVALID_CODE)
                .clientId(null)
                .userId(null)
                .sessionId(null);
    }

    @Test
    public void verifyEmailExpiredCode() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        events.poll();

        try {
            timeOffSet.set(360);

            driver.navigate().to(verificationUrl.trim());

            loginPage.assertCurrent();
            assertEquals("Action expired. Please start again.", loginPage.getError());

            EventAssertion.assertError(events.poll()).type(EventType.EXECUTE_ACTION_TOKEN_ERROR)
                    .error(Errors.EXPIRED_CODE)
                    .clientId(null)
                    .userId(testUserId)
                    .sessionId(null)
                    .details(Details.ACTION, VerifyEmailActionToken.TOKEN_TYPE);
        } finally {
            timeOffSet.set(0);
        }
    }

    @Test
    public void verifyEmailExpiredCodedPerActionLifespan() throws IOException {
        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        Map<String, String> originalAttributes = Map.copyOf(realmRep.getAttributes());

        realmRep.setAttributes(RealmAttributesBuilder.create().verifyEmailLifespan(60).build());
        managedRealm.admin().update(realmRep);

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        events.poll();

        try {
            timeOffSet.set(70);

            driver.navigate().to(verificationUrl.trim());

            loginPage.assertCurrent();
            assertEquals("Action expired. Please start again.", loginPage.getError());

            EventAssertion.assertError(events.poll()).type(EventType.EXECUTE_ACTION_TOKEN_ERROR)
                    .error(Errors.EXPIRED_CODE)
                    .clientId(null)
                    .userId(testUserId)
                    .sessionId(null)
                    .details(Details.ACTION, VerifyEmailActionToken.TOKEN_TYPE);
        } finally {
            timeOffSet.set(0);
            realmRep.setAttributes(originalAttributes);
            managedRealm.admin().update(realmRep);
        }
    }

    @Test
    public void verifyEmailExpiredCodedPerActionMultipleTimeouts() throws IOException {
        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        Map<String, String> originalAttributes = Map.copyOf(realmRep.getAttributes());

        //Make sure that one attribute settings won't affect the other
        realmRep.setAttributes(RealmAttributesBuilder.create().verifyEmailLifespan(60).resetCredentialsLifespan(300).build());
        managedRealm.admin().update(realmRep);

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        events.poll();

        try {
            timeOffSet.set(70);

            driver.navigate().to(verificationUrl.trim());

            loginPage.assertCurrent();
            assertEquals("Action expired. Please start again.", loginPage.getError());

            EventAssertion.assertError(events.poll()).type(EventType.EXECUTE_ACTION_TOKEN_ERROR)
                    .error(Errors.EXPIRED_CODE)
                    .clientId(null)
                    .userId(testUserId)
                    .sessionId(null)
                    .details(Details.ACTION, VerifyEmailActionToken.TOKEN_TYPE);
        } finally {
            timeOffSet.set(0);
            realmRep.setAttributes(originalAttributes);
            managedRealm.admin().update(realmRep);
        }
    }

    @Test
    public void verifyEmailExpiredCodeAndExpiredSession() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        events.poll();

        try {
            timeOffSet.set(3600);

            driver.manage().deleteAllCookies();

            driver.navigate().to(verificationUrl.trim());

            errorPage.assertCurrent();
            assertEquals("Action expired.", errorPage.getError());

            EventAssertion.assertError(events.poll()).type(EventType.EXECUTE_ACTION_TOKEN_ERROR)
                    .error(Errors.EXPIRED_CODE)
                    .clientId(null)
                    .userId(testUserId)
                    .sessionId(null)
                    .details(Details.ACTION, VerifyEmailActionToken.TOKEN_TYPE);
        } finally {
            timeOffSet.set(0);
        }
    }


    public static String getEmailLink(MimeMessage message) throws IOException {
        return MailUtils.getPasswordResetEmailLink(message);
    }

    // https://issues.jboss.org/browse/KEYCLOAK-5861
    @Test
    public void verifyEmailNewBrowserSessionWithClientRedirect() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
          .setEmailVerified(false)
          .update()) {
            managedRealm.admin().users().get(testUserId).executeActionsEmail(List.of(RequiredAction.VERIFY_EMAIL.name()));

            Assertions.assertEquals(1, mail.getReceivedMessages().length);
            MimeMessage message = mail.getLastReceivedMessage();

            String verificationUrl = getEmailLink(message);

            driver.manage().deleteAllCookies();

            driver.navigate().to(verificationUrl.trim());
            proceedPage.assertCurrent();
            proceedPage.clickProceedLink();

            infoPage.assertCurrent();
            assertEquals("Your account has been updated.", infoPage.getInfo());

            // Now login to app
            TestAppHelper testAppHelper = new TestAppHelper(oauth, loginPage);
            testAppHelper.login("test-user@localhost", "password");
            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
        }
    }

    @Test
    public void verifyEmailNewBrowserSessionPreserveClient() throws IOException {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        // open link in the second browser without the session
        driver2.navigate().to(verificationUrl.trim());

        // follow the link
        final WebElement proceedLink = driver2.findElement(By.linkText("» Click here to proceed"));
        assertThat(proceedLink, Matchers.notNullValue());

        // check if the initial client is preserved
        String link = proceedLink.getAttribute("href");
        assertThat(link, Matchers.containsString("client_id=test-app"));
        proceedLink.click();

        // confirmation in the second browser
        assertThat(driver2.getPageSource(), Matchers.containsString("kc-info-message"));
        assertThat(driver2.getPageSource(), Matchers.containsString("Your email address has been verified."));

        final WebElement backToApplicationLink = driver2.findElement(By.linkText("« Back to Application"));
        assertThat(backToApplicationLink, Matchers.notNullValue());
    }

    @Test
    public void verifyEmailDuringAuthFlow() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                .setEmailVerified(false)
                .setRequiredActions(RequiredAction.VERIFY_EMAIL)
                .update()) {

            oauth.openLoginForm();
            loginPage.assertCurrent();
            loginPage.login("test-user@localhost", "password");

            verifyEmailPage.assertCurrent();

            Assertions.assertEquals(1, mail.getReceivedMessages().length);
            MimeMessage message = mail.getLastReceivedMessage();

            String verificationUrl = getEmailLink(message);

            driver.navigate().to(verificationUrl.trim());

            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
        }
    }

    @Test
    public void verifyEmailDuringAuthFlowFirstClickLink() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                .setEmailVerified(false)
                .setRequiredActions(RequiredAction.VERIFY_EMAIL)
                .update()) {
            managedRealm.admin().users().get(testUserId).executeActionsEmail(List.of(RequiredAction.VERIFY_EMAIL.name()));

            Assertions.assertEquals(1, mail.getReceivedMessages().length);
            MimeMessage message = mail.getLastReceivedMessage();

            String verificationUrl = getEmailLink(message);

            driver.manage().deleteAllCookies();

            driver.navigate().to(verificationUrl);

            oauth.openLoginForm();
            loginPage.assertCurrent();
            loginPage.login("test-user@localhost", "password");

            verifyEmailPage.assertCurrent();
        }
    }

    @Test
    public void verifyEmailClickLinkRequiredActionsCleared() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                .setEmailVerified(true)
                .setRequiredActions()
                .update()) {
            managedRealm.admin().users().get(testUserId).executeActionsEmail(List.of(RequiredAction.VERIFY_EMAIL.name()));

            Assertions.assertEquals(1, mail.getReceivedMessages().length);
            MimeMessage message = mail.getLastReceivedMessage();

            String verificationUrl = getEmailLink(message);

            driver.manage().deleteAllCookies();

            driver.navigate().to(verificationUrl);

            oauth.openLoginForm();
            loginPage.assertCurrent();
            loginPage.login("test-user@localhost", "password");

            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
        }
    }

    @Test
    public void verifyEmailDuringAuthFlowAfterLogout() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                .setEmailVerified(true)
                .update()) {

            TestAppHelper testAppHelper = new TestAppHelper(oauth, loginPage);
            testAppHelper.login("test-user@localhost", "password");
            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

            testAppHelper.logout();
            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

            verifyEmailDuringAuthFlow();
        }
    }

    @Test
    public void verifyEmailDuringAuthFlowAfterRefresh() throws IOException {
        try (Closeable u = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                .setEmailVerified(true)
                .update()) {
            final String testRealmName = managedRealm.admin().toRepresentation().getRealm();

            // Browser 1: Log in
            TestAppHelper testAppHelper = new TestAppHelper(oauth, loginPage);
            testAppHelper.login("test-user@localhost", "password");
            Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

            // Browser 2: Log in
            driver2.navigate().to(oauth.loginForm().build());

            assertThat(driver2.getTitle(), is("Sign in to " + testRealmName));
            driver2.findElement(By.id("username")).sendKeys("test-user@localhost");
            driver2.findElement(By.id("password")).sendKeys("password");
            driver2.findElement(By.id("password")).submit();

            assertThat(driver2.getCurrentUrl(), Matchers.startsWith(OAuthClient.APP_AUTH_ROOT));

            // Admin: set required action to VERIFY_EMAIL
            try (Closeable u1 = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId))
                    .setEmailVerified(false)
                    .setRequiredActions(RequiredAction.VERIFY_EMAIL)
                    .update()) {
                // Browser 2: Refresh window
                driver2.navigate().refresh();
                assertThat(driver2.getCurrentUrl(), Matchers.startsWith(OAuthClient.APP_AUTH_ROOT));

                // Browser 1: Logout
                testAppHelper.logout();
                Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

                // Browser 1: Log in
                testAppHelper.login("test-user@localhost", "password");

                verifyEmailPage.assertCurrent();

                // Browser 2 [still logged in]: Click the email verification link
                Assertions.assertEquals(1, mail.getReceivedMessages().length);
                MimeMessage message = mail.getLastReceivedMessage();

                String verificationUrl = getEmailLink(message);

                driver2.navigate().to(verificationUrl.trim());

                // Browser 2: Confirm email belongs to the user
                final WebElement proceedLink = driver2.findElement(By.linkText("» Click here to proceed"));
                assertThat(proceedLink, Matchers.notNullValue());
                proceedLink.click();

                // Browser 2: Expect confirmation
                assertThat(driver2.getPageSource(), Matchers.containsString("kc-info-message"));
                assertThat(driver2.getPageSource(), Matchers.containsString("Your email address has been verified."));

                // Browser 1: Expect that it needs to authenticate from scratch after browser refresh
                driver.navigate().refresh();
                testAppHelper.login("test-user@localhost", "password");
                Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
            }
        }
    }

    @Test
    public void verifyEmailWhileLoggedIn() throws IOException {
        UserAttributeUpdater userAttributeUpdater = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId));
        userAttributeUpdater.setEmailVerified(true).update();

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        userAttributeUpdater.setEmailVerified(false).setRequiredActions(RequiredAction.VERIFY_EMAIL).update();

        // this will result in email verification
        oauth.openLoginForm();
        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        // confirm
        driver.navigate().to(verificationUrl);

        // back to app, already logged in
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        // email should be verified and required actions empty
        UserRepresentation user = managedRealm.admin().users().get(testUserId).toRepresentation();
        assertTrue(user.isEmailVerified());
        assertThat(user.getRequiredActions(), Matchers.empty());
    }

    @Test
    public void verifyEmailViaAuthSessionWhileLoggedIn() throws IOException {
        Assume.assumeTrue("Works only on auth-server-undertow",
                AuthServerTestEnricher.AUTH_SERVER_CONTAINER.equals(AuthServerTestEnricher.AUTH_SERVER_CONTAINER_DEFAULT));

        UserAttributeUpdater userAttributeUpdater = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId));
        userAttributeUpdater.setEmailVerified(false).update();

        oauth.openLoginForm();

        String authSessionId = AuthenticationSessionFailoverClusterTest.getAuthSessionCookieValue(driver);
        String realmId = managedRealm.admin().toRepresentation().getId();
        testingClient.server().run(session -> {
            RealmModel realm = session.realms().getRealm(realmId);
            session.getContext().setRealm(realm);
            RootAuthenticationSessionModel ras = session.authenticationSessions()
                    .getRootAuthenticationSession(realm, new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(authSessionId));
            assertThat("Expecting single auth session", ras.getAuthenticationSessions().keySet(), Matchers.hasSize(1));
            ras.getAuthenticationSessions().forEach((id, as) -> as.addRequiredAction(RequiredAction.VERIFY_EMAIL));
        });
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        // confirm
        driver.navigate().to(verificationUrl);

        // back to app, already logged in
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        // email should be verified and required actions empty
        UserRepresentation user = managedRealm.admin().users().get(testUserId).toRepresentation();
        assertTrue(user.isEmailVerified());
        assertThat(user.getRequiredActions(), Matchers.empty());
    }

    @Test
    public void verifyEmailInNewBrowserWhileLoggedInFirstBrowser() throws IOException {
        UserAttributeUpdater userAttributeUpdater = new UserAttributeUpdater(managedRealm.admin().users().get(testUserId));
        userAttributeUpdater.setEmailVerified(true).update();

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        userAttributeUpdater.setEmailVerified(false).setRequiredActions(RequiredAction.VERIFY_EMAIL).update();

        // this will result in email verification
        oauth.openLoginForm();
        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        // confirm in the second browser
        driver2.navigate().to(verificationUrl);

        // follow the link
        final WebElement proceedLink = driver2.findElement(By.linkText("» Click here to proceed"));
        assertThat(proceedLink, Matchers.notNullValue());
        proceedLink.click();

        // confirmation in the second browser
        assertThat(driver2.getPageSource(), Matchers.containsString("kc-info-message"));
        assertThat(driver2.getPageSource(), Matchers.containsString("Your email address has been verified."));

        driver2.navigate().to(oauth.loginForm().build());

        // login page should be shown in the second browser
        assertThat(driver2.getPageSource(), Matchers.containsString("kc-login"));
        assertThat(driver2.getPageSource(), Matchers.containsString("Sign in"));

        // email should be verified and required actions empty
        UserRepresentation user = managedRealm.admin().users().get(testUserId).toRepresentation();
        assertTrue(user.isEmailVerified());
        assertThat(user.getRequiredActions(), Matchers.empty());

        // after refresh in the first browser the app should be shown
        driver.navigate().refresh();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void verifyEmailExpiredRegistration() throws IOException {
        final String COMMON_ATTR = "verifyEmailRegistrationUser";

        driver.navigate().to(oauth.registrationForm().build());

        registerPage.assertCurrent();
        registerPage.registerWithoutPassword(COMMON_ATTR, COMMON_ATTR, COMMON_ATTR + "@" + COMMON_ATTR, COMMON_ATTR);

        verifyEmailPage.assertCurrent();

        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getLastReceivedMessage();

        String verificationUrl = getEmailLink(message);

        try {
            timeOffSet.set(360);

            driver.navigate().to(verificationUrl.trim());

            loginPage.assertCurrent();
            assertEquals("Action expired. Please start again.", loginPage.getError());
        } finally {
            timeOffSet.set(0);
        }
    }

    // KEYCLOAK-15170
    @Test
    public void changeEmailAddressAfterSendingEmail() throws Exception {
        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        verifyEmailPage.assertCurrent();

        assertEquals(1, mail.getReceivedMessages().length);

        MimeMessage message = mail.getReceivedMessages()[0];
        String verificationUrl = getEmailLink(message);

        UserResource user = managedRealm.admin().users().get(testUserId);
        UserRepresentation userRep = user.toRepresentation();
        userRep.setEmail("vmuzikar@redhat.com");
        user.update(userRep);

        driver.navigate().to(verificationUrl.trim());
        errorPage.assertCurrent();
        assertEquals("The link you clicked is an old stale link and is no longer valid. Maybe you have already verified your email.", errorPage.getError());
    }

    @Test
    public void actionTokenWithInvalidRequiredActions() throws IOException {
        // Send email with required action
        managedRealm.admin().users().get(testUserId).executeActionsEmail(List.of(RequiredAction.UPDATE_EMAIL.name()));

        Assertions.assertEquals(1, mail.getReceivedMessages().length);
        MimeMessage message = mail.getLastReceivedMessage();

        MailUtils.EmailBody body = MailUtils.getBody(message);
        assertThat(body, notNullValue());

        final String link = MailUtils.getLink(body.getText());
        assertThat(link, notNullValue());

        // Disable feature and the required action UPDATE_EMAIL provider is not present
        testingClient.disableFeature(Profile.Feature.UPDATE_EMAIL);

        driver.navigate().to(link);

        errorPage.assertCurrent();

        // Required action included in the action token is not valid anymore, because we don't know the provider for it
        assertThat(errorPage.getError(), is("Required actions included in the link are not valid"));
    }

    @Test
    public void testVerifyEmailWithNoEmailAndVerifyProfile() throws Exception {
        UserResource user = managedRealm.admin().users().get(testUserId);
        UserRepresentation userRep = user.toRepresentation();
        userRep.setEmail("");
        user.update(userRep);

        oauth.openLoginForm();
        loginPage.login("test-user@localhost", "password");

        // verify profile should be presented first as the verify email is ignored without email
        verifyProfilePage.assertCurrent();
        EventAssertion.expectRequiredAction(events.poll()).type(EventType.VERIFY_PROFILE)
                .userId(testUserId)
                .details(Details.FIELDS_TO_UPDATE, UserModel.EMAIL);

        verifyProfilePage.updateEmail("test-user@localhost", "test-user", "test-user");

        verifyEmailPage.assertCurrent();

        EventAssertion.expectRequiredAction(events.poll()).type(EventType.UPDATE_PROFILE)
                .userId(testUserId)
                .details(Details.UPDATED_EMAIL, "test-user@localhost");

        // verify email is presented now
        Assertions.assertEquals(1, mail.getReceivedMessages().length);

        final MimeMessage message = mail.getLastReceivedMessage();

        final String verificationUrl = getEmailLink(message);

        // confirm
        driver.navigate().to(verificationUrl);

        // back to app, already logged in
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        // email should be verified and required actions empty
        userRep = user.toRepresentation();
        assertTrue(userRep.isEmailVerified());
        assertThat(userRep.getRequiredActions(), Matchers.empty());
    }
}
