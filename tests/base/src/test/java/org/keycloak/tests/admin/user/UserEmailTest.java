package org.keycloak.tests.admin.user;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.mail.internet.MimeMessage;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

import org.keycloak.TokenVerifier;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.common.VerificationException;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.Constants;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.SystemClientUtil;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RequiredActionProviderRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.ErrorPage;
import org.keycloak.testframework.ui.page.InfoPage;
import org.keycloak.testframework.ui.page.LoginPasswordUpdatePage;
import org.keycloak.testframework.ui.page.ProceedPage;
import org.keycloak.testframework.ui.page.TermsAndConditionsPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.MailUtils;
import org.keycloak.tests.utils.admin.AdminEventPaths;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class UserEmailTest extends AbstractUserTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectClient(config = UserEmailTestAppClientConf.class)
    ManagedClient client;

    @InjectMailServer
    MailServer mailServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectPage
    LoginPasswordUpdatePage passwordUpdatePage;

    @InjectPage
    TermsAndConditionsPage termsPage;

    @InjectPage
    InfoPage infoPage;

    @InjectPage
    ProceedPage proceedPage;

    @InjectPage
    ErrorPage errorPage;

    @InjectWebDriver(ref = "secondBrowser")
    ManagedWebDriver secondDriver;

    @InjectPage(ref = "secondProceedPage", webDriverRef = "secondBrowser")
    ProceedPage secondProceedPage;

    @InjectPage(ref = "secondPasswordUpdatePage", webDriverRef = "secondBrowser")
    LoginPasswordUpdatePage secondPasswordUpdatePage;

    @InjectPage(ref = "secondInfoPage", webDriverRef = "secondBrowser")
    InfoPage secondInfoPage;

    @InjectPage(ref = "secondErrorPage", webDriverRef = "secondBrowser")
    ErrorPage secondErrorPage;

    @Test
    public void sendResetPasswordEmail() {
        UserRepresentation userRep = new UserRepresentation();
        userRep.setUsername("user1");

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        try {
            user.executeActionsEmail(actions);
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("User email missing", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }
        try {
            userRep = user.toRepresentation();
            userRep.setEmail("user1@localhost");
            userRep.setEnabled(false);
            updateUser(user, userRep);

            user.executeActionsEmail(actions);
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("User is disabled", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }
        try {
            userRep.setEnabled(true);
            updateUser(user, userRep);

            user.executeActionsEmail(Arrays.asList(
                    UserModel.RequiredAction.UPDATE_PASSWORD.name(),
                    "invalid\"<img src=\"alert(0)\">")
            );
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Provided invalid required actions", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }

        try {
            user.executeActionsEmail(
                    "invalidClientId",
                    "invalidUri",
                    Collections.singletonList(UserModel.RequiredAction.UPDATE_PASSWORD.name())
            );
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Client doesn't exist", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }
    }

    @Test
    public void sendResetPasswordEmailSuccess() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);

        assertTrue(body.getText().contains("Update Password"));
        assertTrue(body.getText().contains("your Default account"));
        assertTrue(body.getText().contains("This link will expire within 12 hours"));

        String link = MailUtils.getPasswordResetEmailLink(body);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertThat(driver.getCurrentUrl(), Matchers.containsString("client_id=" + Constants.ACCOUNT_MANAGEMENT_CLIENT_ID));

        assertEquals("Your account has been updated.", infoPage.getInfo());

        driver.open(link);

        errorPage.assertCurrent();
        assertEquals("Action expired. Please continue with login now.", errorPage.getError());
    }

    @Test
    public void sendExecuteActionsEmailWithoutVerifyEmailDoesNotVerifyEmail() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        Assertions.assertFalse(user.toRepresentation().isEmailVerified());

        user.executeActionsEmail(Collections.singletonList(UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Your account has been updated.", infoPage.getInfo());

        //the email should not be marked as verified as VERIFY_EMAIL was not among the actions
        Assertions.assertFalse(user.toRepresentation().isEmailVerified());
    }

    @Test
    public void sendExecuteActionsEmailWithVerifyEmailVerifiesEmail() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        Assertions.assertFalse(user.toRepresentation().isEmailVerified());

        user.executeActionsEmail(Arrays.asList(
                UserModel.RequiredAction.VERIFY_EMAIL.name(),
                UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        driver.open(link);

        proceedPage.assertCurrent();
        proceedPage.clickProceedLink();

        // VERIFY_EMAIL was among the actions, so the email is marked as verified
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Your account has been updated.", infoPage.getInfo());

        Assertions.assertTrue(user.toRepresentation().isEmailVerified());
    }

    @Test
    public void sendExecuteActionsEmailTokenInvalidatedAfterFirstRequiredAction() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        user.executeActionsEmail(Arrays.asList(
                UserModel.RequiredAction.VERIFY_EMAIL.name(),
                UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        driver.open(link);
        proceedPage.assertCurrent();
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        // The consuming session must still be able to finish the required actions.
        passwordUpdatePage.changePassword("new-pass", "new-pass");
        assertEquals("Your account has been updated.", infoPage.getInfo());

        // The token was consumed by the first session. A second session started
        // from the very same link must not be able to run the remaining actions.
        driver.cookies().deleteAll();
        driver.open("about:blank");
        driver.open(link);
        errorPage.assertCurrent();
    }

    @Test
    public void sendExecuteActionsEmailTokenConfirmedBeforeExpiryCannotCompleteAfterExpiry() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        int originalLifespan = realmRep.getActionTokenGeneratedByAdminLifespan();
        realmRep.setActionTokenGeneratedByAdminLifespan(60);
        managedRealm.admin().update(realmRep);
        AdminEventAssertion.assertSuccess(adminEvents.poll()).operationType(OperationType.UPDATE).representation(realmRep).resourceType(ResourceType.REALM);

        try {
            UserResource user = managedRealm.admin().users().get(id);
            user.executeActionsEmail(Arrays.asList(
                    UserModel.RequiredAction.VERIFY_EMAIL.name(),
                    UserModel.RequiredAction.UPDATE_PASSWORD.name()));
            AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

            String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

            // Confirm before expiry: this session revokes the token and keeps the
            // expiry metadata on its authentication session.
            driver.open(link);
            proceedPage.assertCurrent();
            proceedPage.clickProceedLink();
            passwordUpdatePage.assertCurrent();

            timeOffSet.set(70);

            // The consuming session must still be rejected once the token has expired.
            passwordUpdatePage.changePassword("new-pass", "new-pass");
            errorPage.assertCurrent();
            assertEquals("Action expired.", errorPage.getError());

            // The second session is rejected as well.
            driver.cookies().deleteAll();
            driver.open("about:blank");
            driver.open(link);
            errorPage.assertCurrent();
        } finally {
            realmRep.setActionTokenGeneratedByAdminLifespan(originalLifespan);
            managedRealm.admin().update(realmRep);
        }
    }

    @Test
    public void sendExecuteActionsEmailTokenInvalidatedMidFlow() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        user.executeActionsEmail(Arrays.asList(
                UserModel.RequiredAction.VERIFY_EMAIL.name(),
                UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        driver.open(link);
        proceedPage.assertCurrent();
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        // The first required action completed, so the token is already revoked.
        // A second session presenting the same link must be rejected now, not
        // only after the consuming session has finished every action.
        driver.cookies().deleteAll();
        driver.open("about:blank");
        driver.open(link);
        errorPage.assertCurrent();
    }

    @Test
    public void sendExecuteActionsEmailConcurrentConfirmationsOnlyOneWins() throws Exception {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").emailVerified(false).build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        user.executeActionsEmail(Arrays.asList(
                UserModel.RequiredAction.VERIFY_EMAIL.name(),
                UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        // Prepare two independent authentication sessions on their confirmation
        // pages before either one confirms the token.
        driver.open(link);
        proceedPage.assertCurrent();
        secondDriver.cookies().deleteAll();
        secondDriver.open("about:blank");
        secondDriver.open(link);
        secondProceedPage.assertCurrent();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Future<?> firstClick = executor.submit(() -> {
                ready.countDown();
                start.await();
                proceedPage.clickProceedLink();
                return null;
            });
            Future<?> secondClick = executor.submit(() -> {
                ready.countDown();
                start.await();
                secondProceedPage.clickProceedLink();
                return null;
            });

            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            firstClick.get(30, TimeUnit.SECONDS);
            secondClick.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        String firstPage = driver.page().getCurrentPageId();
        String secondPage = secondDriver.page().getCurrentPageId();
        boolean firstWon = "login-login-update-password".equals(firstPage);
        boolean secondWon = "login-login-update-password".equals(secondPage);

        // Only the session whose atomic put won may enter required actions;
        // the other must stop on the expired-action error page.
        assertTrue(firstWon ^ secondWon, "expected exactly one confirmation to enter required actions, got " + firstPage + " and " + secondPage);
        if (firstWon) {
            passwordUpdatePage.assertCurrent();
            assertEquals("login-error", secondPage);
            secondErrorPage.assertCurrent();
            passwordUpdatePage.changePassword("new-pass", "new-pass");
            assertEquals("Your account has been updated.", infoPage.getInfo());
        } else {
            secondPasswordUpdatePage.assertCurrent();
            assertEquals("login-error", firstPage);
            errorPage.assertCurrent();
            secondPasswordUpdatePage.changePassword("new-pass", "new-pass");
            assertEquals("Your account has been updated.", secondInfoPage.getInfo());
        }
        Assertions.assertTrue(user.toRepresentation().isEmailVerified());
    }

    @Test
    public void sendTermsAndConditionsEmailSuccess() throws IOException {
        RequiredActionProviderRepresentation termsAndConds = managedRealm.admin().flows().getRequiredAction(UserModel.RequiredAction.TERMS_AND_CONDITIONS.name());
        termsAndConds.setEnabled(true);
        managedRealm.admin().flows().updateRequiredAction(termsAndConds.getAlias(), termsAndConds);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE,
                AdminEventPaths.authRequiredActionPath(termsAndConds.getAlias()), termsAndConds, ResourceType.REQUIRED_ACTION);
        termsAndConds.setEnabled(false);
        managedRealm.cleanup().add(r -> r.flows().updateRequiredAction(termsAndConds.getAlias(), termsAndConds));

        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.TERMS_AND_CONDITIONS.name());
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);

        assertTrue(body.getText().contains("Terms and Conditions"));
        assertTrue(body.getText().contains("your Default account"));
        assertTrue(body.getText().contains("This link will expire within 12 hours"));

        String link = MailUtils.getPasswordResetEmailLink(body);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Terms and Conditions"));
        proceedPage.clickProceedLink();
        termsPage.assertCurrent();

        termsPage.acceptTerms();
        assertThat(driver.getCurrentUrl(), Matchers.containsString("client_id=" + Constants.ACCOUNT_MANAGEMENT_CLIENT_ID));
        assertEquals("Your account has been updated.", infoPage.getInfo());

        driver.open(link);

        errorPage.assertCurrent();
        assertEquals("Action expired. Please continue with login now.", errorPage.getError());
    }

    @Test
    public void sendResetPasswordEmailSuccessWithAccountClientDisabled() throws IOException {
        ClientRepresentation clientRepresentation = managedRealm.admin().clients().findByClientId(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).get(0);
        clientRepresentation.setEnabled(false);
        managedRealm.admin().clients().get(clientRepresentation.getId()).update(clientRepresentation);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientResourcePath(clientRepresentation.getId()), clientRepresentation, ResourceType.CLIENT);

        UserRepresentation userRep = new UserRepresentation();
        userRep.setEnabled(true);
        userRep.setUsername("user1");
        userRep.setEmail("user1@test.com");

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);

        String link = MailUtils.getPasswordResetEmailLink(body);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertThat(driver.getCurrentUrl(), Matchers.containsString("client_id=" + SystemClientUtil.SYSTEM_CLIENT_ID));

        clientRepresentation.setEnabled(true);
        managedRealm.admin().clients().get(clientRepresentation.getId()).update(clientRepresentation);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientResourcePath(clientRepresentation.getId()), clientRepresentation, ResourceType.CLIENT);
    }

    @Test
    public void testEmailLinkBasedOnRealmFrontEndUrl() throws Exception {
        try {
            updateRealmFrontEndUrl(adminClient.realm("master"), keycloakUrls.getBase());
            String expectedFrontEndUrl = "https://mytestrealm";
            updateRealmFrontEndUrl(adminClient.realm(managedRealm.getName()), expectedFrontEndUrl);

            UserRepresentation userRep = new UserRepresentation();
            userRep.setEnabled(true);
            userRep.setUsername("user1");
            userRep.setEmail("user1@test.com");

            String id = createUser(userRep, false);
            UserResource user = managedRealm.admin().users().get(id);
            List<String> actions = new LinkedList<>();
            actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
            user.executeActionsEmail(actions);
            Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

            MimeMessage message = mailServer.getReceivedMessages()[0];
            MailUtils.EmailBody body = MailUtils.getBody(message);
            String link = MailUtils.getPasswordResetEmailLink(body);
            assertTrue(link.contains(expectedFrontEndUrl));
        } finally {
            updateRealmFrontEndUrl(adminClient.realm("master"), null);
            updateRealmFrontEndUrl(adminClient.realm(managedRealm.getName()), null);
        }
    }

    @Test
    public void sendResetPasswordEmailWithCustomLifespan() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());

        final int lifespan = (int) TimeUnit.HOURS.toSeconds(5);
        user.executeActionsEmail(actions, lifespan);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);

        assertTrue(body.getText().contains("Update Password"));
        assertTrue(body.getText().contains("your Default account"));
        assertTrue(body.getText().contains("This link will expire within 5 hours"));

        String link = MailUtils.getPasswordResetEmailLink(body);

        String token = link.substring(link.indexOf("key=") + "key=".length());

        try {
            final AccessToken accessToken = TokenVerifier.create(token, AccessToken.class).getToken();
            assertThat(accessToken.getExp() - accessToken.getIat(), allOf(greaterThanOrEqualTo(lifespan - 1L), lessThanOrEqualTo(lifespan + 1L)));
            assertEquals(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, accessToken.getIssuedFor());
        } catch (VerificationException e) {
            throw new IOException(e);
        }


        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Your account has been updated.", infoPage.getInfo());

        driver.open(link);

        errorPage.assertCurrent();
    }

    @Test
    public void sendResetPasswordEmailSuccessTwoLinks() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
        user.executeActionsEmail(actions);
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(2, mailServer.getReceivedMessages().length);

        int i = 1;
        for (MimeMessage message : mailServer.getReceivedMessages()) {
            String link = MailUtils.getPasswordResetEmailLink(message);

            driver.open(link);

            proceedPage.assertCurrent();
            assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
            proceedPage.clickProceedLink();
            passwordUpdatePage.assertCurrent();

            passwordUpdatePage.changePassword("new-pass" + i, "new-pass" + i);
            i++;

            assertEquals("Your account has been updated.", infoPage.getInfo());
        }

        for (MimeMessage message : mailServer.getReceivedMessages()) {
            String link = MailUtils.getPasswordResetEmailLink(message);
            driver.open(link);
            errorPage.assertCurrent();
        }
    }

    @Test
    public void sendResetPasswordEmailSuccessTwoLinksReverse() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
        user.executeActionsEmail(actions);
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(2, mailServer.getReceivedMessages().length);

        int i = 1;
        for (int j = mailServer.getReceivedMessages().length - 1; j >= 0; j--) {
            MimeMessage message = mailServer.getReceivedMessages()[j];

            String link = MailUtils.getPasswordResetEmailLink(message);

            driver.open(link);

            proceedPage.assertCurrent();
            assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
            proceedPage.clickProceedLink();
            passwordUpdatePage.assertCurrent();

            passwordUpdatePage.changePassword("new-pass" + i, "new-pass" + i);
            i++;

            assertEquals("Your account has been updated.", infoPage.getInfo());
        }

        for (MimeMessage message : mailServer.getReceivedMessages()) {
            String link = MailUtils.getPasswordResetEmailLink(message);
            driver.open(link);
            errorPage.assertCurrent();
        }
    }

    @Test
    public void sendResetPasswordEmailSuccessLinkOpenDoesNotExpireWhenOpenedOnly() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        String link = MailUtils.getPasswordResetEmailLink(message);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));

        driver.cookies().deleteAll();
        driver.open("about:blank");

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Your account has been updated.", infoPage.getInfo());
    }

    @Test
    public void sendResetPasswordEmailSuccessTokenShortLifespan() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        final AtomicInteger originalValue = new AtomicInteger();

        RealmRepresentation realmRep = managedRealm.admin().toRepresentation();
        originalValue.set(realmRep.getActionTokenGeneratedByAdminLifespan());
        realmRep.setActionTokenGeneratedByAdminLifespan(60);
        managedRealm.admin().update(realmRep);

        try {
            UserResource user = managedRealm.admin().users().get(id);
            List<String> actions = new LinkedList<>();
            actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());
            user.executeActionsEmail(actions);

            Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

            MimeMessage message = mailServer.getReceivedMessages()[0];

            String link = MailUtils.getPasswordResetEmailLink(message);

            timeOffSet.set(70);

            driver.open(link);

            errorPage.assertCurrent();
            assertEquals("Action expired.", errorPage.getError());
        } finally {
            realmRep.setActionTokenGeneratedByAdminLifespan(originalValue.get());
            managedRealm.admin().update(realmRep);
        }
    }

    @Test
    public void sendResetPasswordEmailSuccessWithRecycledAuthSession() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);
        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());

        // The following block creates a client and requests updating password with redirect to this client.
        // After clicking the link (starting a fresh auth session with client), the user goes away and sends the email
        // with password reset again - now without the client - and attempts to complete the password reset.
        {
            ClientRepresentation client = new ClientRepresentation();
            client.setClientId("myclient2");
            client.setRedirectUris(new LinkedList<>());
            client.getRedirectUris().add("http://myclient.com/*");
            client.setName("myclient2");
            client.setEnabled(true);
            Response response = managedRealm.admin().clients().create(client);
            String createdId = ApiUtil.getCreatedId(response);
            AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(createdId), client, ResourceType.CLIENT);

            user.executeActionsEmail("myclient2", "http://myclient.com/home.html", actions);
            AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

            Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

            MimeMessage message = mailServer.getReceivedMessages()[0];

            String link = MailUtils.getPasswordResetEmailLink(message);

            driver.open(link);
        }

        user.executeActionsEmail(actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(2, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[mailServer.getReceivedMessages().length - 1];

        String link = MailUtils.getPasswordResetEmailLink(message);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Your account has been updated.", infoPage.getInfo());

        driver.open(link);

        errorPage.assertCurrent();
    }

    @Test
    public void sendResetPasswordEmailWithRedirect() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);

        ClientRepresentation client = new ClientRepresentation();
        client.setClientId("myclient");
        client.setRedirectUris(new LinkedList<>());
        client.getRedirectUris().add("http://myclient.com/*");
        client.setName("myclient");
        client.setEnabled(true);
        Response response = managedRealm.admin().clients().create(client);
        String createdId = ApiUtil.getCreatedId(response);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(createdId), client, ResourceType.CLIENT);


        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());

        try {
            // test that an invalid redirect uri is rejected.
            user.executeActionsEmail("myclient", "http://unregistered-uri.com/", actions);
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Invalid redirect uri.", error.getErrorMessage());
        }


        user.executeActionsEmail("myclient", "http://myclient.com/home.html", actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        String link = MailUtils.getPasswordResetEmailLink(message);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Account updated", driver.findElement(By.id("kc-page-title")).getText());

        String pageSource = driver.page().getPageSource();

        // check to make sure the back link is set.
        Assertions.assertTrue(pageSource.contains("http://myclient.com/home.html"));

        driver.open(link);

        errorPage.assertCurrent();
    }

    @Test
    public void sendResetPasswordEmailWithRedirectAndCustomLifespan() throws IOException {

        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);

        ClientRepresentation client = new ClientRepresentation();
        client.setClientId("myclient");
        client.setRedirectUris(new LinkedList<>());
        client.getRedirectUris().add("http://myclient.com/*");
        client.setName("myclient");
        client.setEnabled(true);
        Response response = managedRealm.admin().clients().create(client);
        String createdId = ApiUtil.getCreatedId(response);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(createdId), client, ResourceType.CLIENT);


        List<String> actions = new LinkedList<>();
        actions.add(UserModel.RequiredAction.UPDATE_PASSWORD.name());

        final int lifespan = (int) TimeUnit.DAYS.toSeconds(128);

        try {
            // test that an invalid redirect uri is rejected.
            user.executeActionsEmail("myclient", "http://unregistered-uri.com/", lifespan, actions);
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Invalid redirect uri.", error.getErrorMessage());
        }


        user.executeActionsEmail("myclient", "http://myclient.com/home.html", lifespan, actions);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/execute-actions-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);

        assertTrue(body.getText().contains("This link will expire within 128 days"));
        assertTrue(body.getHtml().contains("This link will expire within 128 days"));

        String link = MailUtils.getPasswordResetEmailLink(message);

        String token = link.substring(link.indexOf("key=") + "key=".length());

        try {
            final AccessToken accessToken = TokenVerifier.create(token, AccessToken.class).getToken();
            assertEquals(lifespan, accessToken.getExp() - accessToken.getIat());
        } catch (VerificationException e) {
            throw new IOException(e);
        }

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Update Password"));
        proceedPage.clickProceedLink();
        passwordUpdatePage.assertCurrent();

        passwordUpdatePage.changePassword("new-pass", "new-pass");

        assertEquals("Account updated", driver.findElement(By.id("kc-page-title")).getText());

        String pageSource = driver.page().getPageSource();

        // check to make sure the back link is set.
        Assertions.assertTrue(pageSource.contains("http://myclient.com/home.html"));

        driver.open(link);

        errorPage.assertCurrent();
    }


    @Test
    public void sendVerifyEmail() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").build();

        String id = createUser(userRep);
        UserResource user = managedRealm.admin().users().get(id);

        try {
            user.sendVerifyEmail();
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("User email missing", error.getErrorMessage());
        }
        try {
            userRep = user.toRepresentation();
            userRep.setEmail("user1@localhost");
            userRep.setEnabled(false);
            updateUser(user, userRep);

            user.sendVerifyEmail();
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("User is disabled", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }
        try {
            userRep.setEnabled(true);
            updateUser(user, userRep);

            user.sendVerifyEmail("invalidClientId");
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Client doesn't exist", error.getErrorMessage());
            Assertions.assertNull(adminEvents.poll());
        }

        user.sendVerifyEmail();
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/send-verify-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        String link = MailUtils.getPasswordResetEmailLink(mailServer.getReceivedMessages()[0]);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Confirm validity of e-mail address"));
        proceedPage.clickProceedLink();

        Assertions.assertEquals("Your account has been updated.", infoPage.getInfo());
        driver.open("about:blank");

        driver.open(link);
        infoPage.assertCurrent();
        assertEquals("Your email address has been verified already.", infoPage.getInfo());
    }

    @Test
    public void sendVerifyEmailWithRedirect() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);

        String clientId = client.getClientId();
        String redirectUri = keycloakUrls.getBase() + "/auth/some-page";
        try {
            // test that an invalid redirect uri is rejected.
            user.sendVerifyEmail(clientId, "http://unregistered-uri.com/");
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Invalid redirect uri.", error.getErrorMessage());
        }


        user.sendVerifyEmail(clientId, redirectUri);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/send-verify-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);

        MimeMessage message = mailServer.getReceivedMessages()[0];

        String link = MailUtils.getPasswordResetEmailLink(message);

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Confirm validity of e-mail address"));
        proceedPage.clickProceedLink();

        assertEquals("Your account has been updated.", infoPage.getInfo());

        String pageSource = driver.page().getPageSource();
        Assertions.assertTrue(pageSource.contains(redirectUri));
    }

    @Test
    public void sendVerifyEmailWithRedirectAndCustomLifespan() throws IOException {
        UserRepresentation userRep = UserBuilder.create()
                .username("user1").name("User", "One").email("user1@test.com").build();

        String id = createUser(userRep);

        UserResource user = managedRealm.admin().users().get(id);

        final int lifespan = (int) TimeUnit.DAYS.toSeconds(1);
        String redirectUri = keycloakUrls.getBase() + "/auth/some-page";
        try {
            // test that an invalid redirect uri is rejected.
            user.sendVerifyEmail(client.getClientId(), "http://unregistered-uri.com/", lifespan);
            fail("Expected failure");
        } catch (ClientErrorException e) {
            assertEquals(400, e.getResponse().getStatus());

            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Invalid redirect uri.", error.getErrorMessage());
        }


        user.sendVerifyEmail(client.getClientId(), redirectUri, lifespan);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.userResourcePath(id) + "/send-verify-email", ResourceType.USER);

        Assertions.assertEquals(1, mailServer.getReceivedMessages().length);
        MimeMessage message = mailServer.getReceivedMessages()[0];

        MailUtils.EmailBody body = MailUtils.getBody(message);
        assertThat(body.getText(), Matchers.containsString("This link will expire within 1 day"));
        assertThat(body.getHtml(), Matchers.containsString("This link will expire within 1 day"));

        String link = MailUtils.getPasswordResetEmailLink(message);
        String token = link.substring(link.indexOf("key=") + "key=".length());

        try {
            final AccessToken accessToken = TokenVerifier.create(token, AccessToken.class).getToken();
            assertEquals(lifespan, accessToken.getExp() - accessToken.getIat());
        } catch (VerificationException e) {
            throw new IOException(e);
        }

        driver.open(link);

        proceedPage.assertCurrent();
        assertThat(proceedPage.getInfo(), Matchers.containsString("Confirm validity of e-mail address"));
        proceedPage.clickProceedLink();

        assertEquals("Your account has been updated.", infoPage.getInfo());

        String pageSource = driver.page().getPageSource();
        Assertions.assertTrue(pageSource.contains(redirectUri));
    }

    private void updateRealmFrontEndUrl(RealmResource realm, String url) throws Exception {
        RealmRepresentation master = realm.toRepresentation();
        Map<String, String> attributes = Optional.ofNullable(master.getAttributes()).orElse(new HashMap<>());

        if (url == null) {
            attributes.remove("frontendUrl");
        } else {
            attributes.put("frontendUrl", url);
        }

        realm.update(master);
    }

    private static class UserEmailTestAppClientConf implements ClientConfig {

        public ClientBuilder configure(ClientBuilder builder) {
            builder.clientId("test-app-email");
            builder.secret("password");
            builder.baseUrl("http://localhost:8080/auth/");
            builder.redirectUris("http://localhost:8080/auth/*");
            builder.adminUrl("http://localhost:8080/auth/admin");

            return builder;
        }
    }
}
