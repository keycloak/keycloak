package org.keycloak.tests.broker.oidc;

import java.net.URI;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.AuthenticationManagementResource;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.authentication.AuthenticationFlow;
import org.keycloak.authentication.authenticators.broker.IdpEmailVerificationAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderSyncMode;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.HardcodedClaim;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.resources.LoginActionsService;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.sessions.StickySessionEncoderProvider;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.AuthenticationFlowBuilder;
import org.keycloak.testframework.realm.FederatedIdentityBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.IdpConfirmLinkPage;
import org.keycloak.testframework.ui.page.LoginPasswordResetPage;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.broker.AbstractKcOidcBrokerTest;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.MailServerConfiguration;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.DISABLED;
import static org.keycloak.models.AuthenticationExecutionModel.Requirement.REQUIRED;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class KcOidcBrokerTest extends AbstractKcOidcBrokerTest {

    @InjectPage
    IdpConfirmLinkPage idpConfirmLinkPage;

    @InjectPage
    LoginPasswordResetPage resetPasswordPage;

    @InjectMailServer
    MailServer mailServer;

    @InjectRunOnServer(realmRef = "consumer")
    RunOnServerClient runOnServer;

    @ParameterizedTest
    @CsvSource({"consumer,false", "other-user,false", "consumer,true", "other-user,true"})
    public void testLinkAccountByPasswordCanChooseSuggestedOrDifferentUser(String username, boolean resetPassword) {
        startAccountLinking();
        String userId = AdminApiUtil.findUserByUsername(consumerRealm.admin(), username).getId();

        if (resetPassword) {
            String linkingUrl = webDriver.getCurrentUrl();
            consumerRealm.updateWithCleanup(realm -> realm.smtp(MailServerConfiguration.HOST,
                    Integer.parseInt(MailServerConfiguration.PORT), MailServerConfiguration.FROM));
            loginPage.resetPassword();
            resetPasswordPage.assertCurrent();
            resetPasswordPage.changePassword("consumer");
            loginPage.assertCurrent();
            assertTrue(mailServer.waitForIncomingEmail(1));

            webDriver.open(linkingUrl);
            idpConfirmLinkPage.assertCurrent();
            assertNumFederatedIdentities("consumer", 0);
            assertNumFederatedIdentities("other-user", 0);
            idpConfirmLinkPage.clickLinkAccount();
            loginPage.assertCurrent();
            assertEquals("consumer", loginPage.getUsername());
        }

        loginPage.fillLogin("consumer", "wrong-password");
        loginPage.submit();
        loginPage.waitForUsernameInputError("Invalid username or password.");
        assertNumFederatedIdentities("consumer", 0);
        assertNumFederatedIdentities("other-user", 0);

        loginPage.fillLogin(username, username + "-password");
        loginPage.submit();
        assertTrue(oauth.parseLoginResponse().isSuccess());
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertEquals(200, tokens.getStatusCode());
        assertEquals(userId, oauth.verifyToken(tokens.getAccessToken()).getSubject());
        assertNumFederatedIdentities("consumer", "consumer".equals(username) ? 1 : 0);
        assertNumFederatedIdentities("other-user", "other-user".equals(username) ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void testPostBrokerLoginWithPasswordReset(boolean resetPassword) {
        configurePostBrokerPasswordFlow();

        String providerUserId = AdminApiUtil.findUserByUsername(providerRealm.admin(), getUserLogin()).getId();
        consumerRealm.addUser(UserBuilder.create("consumer").email(getUserEmail()).emailVerified(true)
                .password("consumer-password").name("Consumer", "User")
                .federatedLink(FederatedIdentityBuilder.create(getIdpAlias(), providerUserId, getUserLogin())));
        consumerRealm.updateWithCleanup(realm -> realm.smtp(MailServerConfiguration.HOST,
                Integer.parseInt(MailServerConfiguration.PORT), MailServerConfiguration.FROM));

        logInAsUserInIDP();
        loginPage.assertCurrent();
        String postBrokerUrl = webDriver.getCurrentUrl();
        assertTrue(URI.create(postBrokerUrl).getPath().endsWith("/" + LoginActionsService.POST_BROKER_LOGIN_PATH));
        if (resetPassword) {
            loginPage.resetPassword();
            resetPasswordPage.assertCurrent();
            resetPasswordPage.changePassword("consumer");
            loginPage.assertCurrent();
            assertTrue(mailServer.waitForIncomingEmail(1));

            // Returning to the original post-broker URL should restart browser authentication.
            webDriver.open(postBrokerUrl);
            loginPage.assertCurrent();
            assertTrue(URI.create(webDriver.getCurrentUrl()).getPath().endsWith("/" + LoginActionsService.AUTHENTICATE_PATH));
            assertAuthenticationSessionUser("kc-form-login", null);

            AccountHelper.logout(providerRealm.admin(), getUserLogin());
            logInWithBroker();
            logInAsUserInIDPForFirstTime();
            loginPage.assertCurrent();
            assertTrue(URI.create(webDriver.getCurrentUrl()).getPath().endsWith("/" + LoginActionsService.POST_BROKER_LOGIN_PATH));
        }

        assertAuthenticationSessionUser("kc-form-login", "consumer");
        loginPage.fillPassword("consumer-password");
        loginPage.submit();

        var response = oauth.parseLoginResponse();
        assertTrue(response.isSuccess());
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(response.getCode());
        assertEquals(200, tokens.getStatusCode());
        String consumerId = AdminApiUtil.findUserByUsername(consumerRealm.admin(), "consumer").getId();
        assertEquals(consumerId, oauth.verifyToken(tokens.getAccessToken()).getSubject());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown-user", "disabled-user"})
    public void testInvalidPasswordResetUsernameDoesNotSendEmailToSelectedBrokerUser(String username) {
        startAccountLinking();
        consumerRealm.updateWithCleanup(realm -> realm.smtp(MailServerConfiguration.HOST,
                Integer.parseInt(MailServerConfiguration.PORT), MailServerConfiguration.FROM));
        consumerRealm.addUser(UserBuilder.create("disabled-user").email("disabled@example.org").enabled(false));

        loginPage.resetPassword();
        resetPasswordPage.assertCurrent();
        assertAuthenticationSessionUser("kc-reset-password-form", "consumer");
        int receivedMessages = mailServer.getReceivedMessages().length;
        resetPasswordPage.changePassword(username);

        loginPage.assertCurrent();
        assertEquals("You should receive an email shortly with further instructions.", loginPage.getSuccessMessage());
        assertEquals(receivedMessages, mailServer.getReceivedMessages().length);
        assertTrue(loginPage.isUsernameInputPresent());
        assertAuthenticationSessionUser("kc-form-login", null);
        assertNumFederatedIdentities("consumer", 0);
        assertNumFederatedIdentities("other-user", 0);
    }

    @Test
    public void testTrustEmailWhenEmailVerifiedClaimIsMissingFromUserInfo() {
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idp.setTrustEmail(true);
        idp.getConfig().put("disableUserInfo", "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);

        sendEmailOnlyThroughUserInfoWithoutEmailVerified();

        disableUpdateProfileOnFirstLogin();
        logInAsUserInIDP();
        assertTrue(oauth.parseLoginResponse().isSuccess());
        UserRepresentation consumerUser = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        assertEquals(getUserEmail(), consumerUser.getEmail());
        assertTrue(consumerUser.isEmailVerified());
    }

    @Test
    public void testUserInfoOnlyEmailWithoutEmailVerifiedPreservesTokenEmailVerifiedFalse() {
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idp.setTrustEmail(true);
        idp.getConfig().put("disableUserInfo", "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);

        // The ID token has no email claim and UserInfo has the email without email_verified.
        sendEmailOnlyThroughUserInfoWithoutEmailVerified();

        // The ID token carries only email_verified=false.
        ClientResource providerClient = providerRealm.admin().clients().get(
                providerRealm.admin().clients().findByClientId(CLIENT_ID).get(0).getId());
        addIdTokenEmailVerifiedFalseMapper(providerClient, "id-token-email-verified-false-no-email");

        disableUpdateProfileOnFirstLogin();
        logInAsUserInIDP();
        assertTrue(oauth.parseLoginResponse().isSuccess());

        UserRepresentation consumerUser = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        assertEquals(getUserEmail(), consumerUser.getEmail());
        assertFalse(consumerUser.isEmailVerified(),
                "email_verified=false from ID token must be applied when the ID token has no email and UserInfo omits email_verified");
    }

    // Send the email only through UserInfo and omit email_verified from UserInfo.
    private void sendEmailOnlyThroughUserInfoWithoutEmailVerified() {
        ClientScopeResource emailScope = AdminApiUtil.findClientScopeByName(providerRealm.admin(), "email");
        emailScope.getProtocolMappers().getMappers().forEach(mapper -> {
            if (IDToken.EMAIL_VERIFIED.equals(mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME))) {
                emailScope.getProtocolMappers().delete(mapper.getId());
            } else if (IDToken.EMAIL.equals(mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME))) {
                mapper.getConfig().put(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "false");
                emailScope.getProtocolMappers().update(mapper.getId(), mapper);
            }
        });
        ClientResource providerClient = providerRealm.admin().clients().get(
                providerRealm.admin().clients().findByClientId(CLIENT_ID).get(0).getId());
        providerClient.getProtocolMappers().getMappers().forEach(mapper -> {
            if (IDToken.EMAIL.equals(mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME))) {
                mapper.getConfig().put(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "false");
                providerClient.getProtocolMappers().update(mapper.getId(), mapper);
            }
        });
    }

    @Test
    public void testUserInfoEmailWithoutEmailVerifiedPreservesTokenValue() {
        IdentityProviderRepresentation idpRep = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idpRep.setTrustEmail(true);
        idpRep.getConfig().put("disableUserInfo", "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);

        ClientScopeResource emailScope = AdminApiUtil.findClientScopeByName(providerRealm.admin(), "email");
        emailScope.getProtocolMappers().getMappers().forEach(mapper -> {
            if (IDToken.EMAIL_VERIFIED.equals(mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME))) {
                emailScope.getProtocolMappers().delete(mapper.getId());
            }
        });

        ClientResource brokerAppResource = providerRealm.admin().clients().get(
                providerRealm.admin().clients().findByClientId(CLIENT_ID).get(0).getId());

        addIdTokenEmailVerifiedFalseMapper(brokerAppResource, "id-token-email-verified-false");

        disableUpdateProfileOnFirstLogin();
        logInAsUserInIDP();
        assertTrue(oauth.parseLoginResponse().isSuccess());

        UserRepresentation consumerUser = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        assertEquals(getUserEmail(), consumerUser.getEmail());
        assertFalse(consumerUser.isEmailVerified(),
                "email_verified=false from ID token should be preserved when userinfo provides email without email_verified");
    }

    @Test
    public void testForceSyncReLoginPreservesTokenEmailVerifiedFalse() {
        // configure the IdP: trustEmail=true, FORCE sync, UserInfo enabled
        IdentityProviderRepresentation idpRep = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idpRep.setTrustEmail(true);
        idpRep.getConfig().put("disableUserInfo", "false");
        idpRep.getConfig().put(IdentityProviderModel.SYNC_MODE, IdentityProviderSyncMode.FORCE.toString());
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);

        // remove email_verified from the email scope so it is absent from UserInfo
        ClientScopeResource emailScope = AdminApiUtil.findClientScopeByName(providerRealm.admin(), "email");
        emailScope.getProtocolMappers().getMappers().forEach(mapper -> {
            if (IDToken.EMAIL_VERIFIED.equals(mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME))) {
                emailScope.getProtocolMappers().delete(mapper.getId());
            }
        });

        // add email_verified=false to the ID token only
        ClientResource brokerAppResource = providerRealm.admin().clients().get(
                providerRealm.admin().clients().findByClientId(CLIENT_ID).get(0).getId());

        addIdTokenEmailVerifiedFalseMapper(brokerAppResource, "id-token-email-verified-false-force");

        // first login: user is created with emailVerified=false
        disableUpdateProfileOnFirstLogin();
        logInAsUserInIDP();
        assertTrue(oauth.parseLoginResponse().isSuccess());

        UserRepresentation consumerUser = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        assertEquals(getUserEmail(), consumerUser.getEmail());
        assertFalse(consumerUser.isEmailVerified(),
                "first login: email_verified=false from ID token must be applied");

        // admin marks the account as verified
        consumerUser.setEmailVerified(true);
        consumerRealm.admin().users().get(consumerUser.getId()).update(consumerUser);
        assertTrue(AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin()).isEmailVerified(),
                "pre-condition: admin must be able to set emailVerified=true");

        AccountHelper.logout(consumerRealm.admin(), getUserLogin());
        AccountHelper.logout(providerRealm.admin(), getUserLogin());

        logInAsUserInIDP();
        assertTrue(oauth.parseLoginResponse().isSuccess());

        // FORCE sync must re-apply the token's false, overriding the locally-set true
        UserRepresentation reloginUser = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        assertFalse(reloginUser.isEmailVerified(),
                "second login with FORCE sync: email_verified=false from ID token must override locally-set true");
    }

    private void addIdTokenEmailVerifiedFalseMapper(ClientResource client, String mapperName) {
        ProtocolMapperRepresentation mapper = new ProtocolMapperRepresentation();
        mapper.setName(mapperName);
        mapper.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        mapper.setProtocolMapper(HardcodedClaim.PROVIDER_ID);
        mapper.getConfig().put(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, IDToken.EMAIL_VERIFIED);
        mapper.getConfig().put(OIDCAttributeMapperHelper.JSON_TYPE, "boolean");
        mapper.getConfig().put(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "false");
        mapper.getConfig().put(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "true");
        mapper.getConfig().put(OIDCAttributeMapperHelper.INCLUDE_IN_USERINFO, "false");
        mapper.getConfig().put(HardcodedClaim.CLAIM_VALUE, "false");

        Response response = client.getProtocolMappers().createMapper(mapper);
        // asserts the 201 status and closes the response
        ApiUtil.getCreatedId(response);
    }

    private void configurePostBrokerPasswordFlow() {
        String flow = "post-broker-password";
        AuthenticationManagementResource flows = consumerRealm.admin().flows();
        ApiUtil.getCreatedId(flows.createFlow(AuthenticationFlowBuilder.create(flow, "Post-broker password check",
                AuthenticationFlow.BASIC_FLOW, true, false).build()));
        flows.addExecution(flow, Map.of("provider", UsernamePasswordFormFactory.PROVIDER_ID));
        AuthenticationExecutionInfoRepresentation passwordForm = flows.getExecutions(flow).get(0);
        passwordForm.setRequirement(REQUIRED.name());
        flows.updateExecutions(flow, passwordForm);

        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idp.setPostBrokerLoginFlowAlias(flow);
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);
    }

    private void startAccountLinking() {
        disableUpdateProfileOnFirstLogin();
        AuthenticationManagementResource flows = consumerRealm.admin().flows();
        AuthenticationExecutionInfoRepresentation emailVerification = flows.getExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW).stream()
                .filter(execution -> IdpEmailVerificationAuthenticatorFactory.PROVIDER_ID.equals(execution.getProviderId()))
                .findFirst().orElseThrow();
        emailVerification.setRequirement(DISABLED.name());
        flows.updateExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW, emailVerification);

        consumerRealm.addUser(UserBuilder.create("consumer").email(getUserEmail()).emailVerified(true)
                .password("consumer-password").name("Consumer", "User"));
        consumerRealm.addUser(UserBuilder.create("other-user").email("other@example.org").emailVerified(true)
                .password("other-user-password").name("Other", "User"));

        logInAsUserInIDP();
        idpConfirmLinkPage.assertCurrent();
        idpConfirmLinkPage.clickLinkAccount();
        loginPage.assertCurrent();
        assertEquals("consumer", loginPage.getUsername());
    }

    private void assertAuthenticationSessionUser(String formId, String expectedUsername) {
        String actionUrl = webDriver.findElement(By.id(formId)).getAttribute("action");
        String tabId = UriUtils.parseQueryParameters(URI.create(actionUrl).getRawQuery(), true).getFirst("tab_id");
        assertNotNull(tabId, "Missing tab_id in authentication form action");
        String cookie = webDriver.cookies().get(CookieType.AUTH_SESSION_ID).getValue();
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            String rootId = new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(
                    session.getProvider(StickySessionEncoderProvider.class).decodeSessionIdAndRoute(cookie).sessionId());
            assertNotNull(rootId);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, rootId);
            assertNotNull(root);
            AuthenticationSessionModel authSession = root.getAuthenticationSessions().get(tabId);
            assertNotNull(authSession);
            if (expectedUsername == null) {
                assertNull(authSession.getAuthenticatedUser());
                assertNull(authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
                assertFalse(authSession.getExecutionStatus().containsValue(AuthenticationSessionModel.ExecutionStatus.SUCCESS));
            } else {
                assertNotNull(authSession.getAuthenticatedUser());
                assertEquals(expectedUsername, authSession.getAuthenticatedUser().getUsername());
            }
        });
    }
}
