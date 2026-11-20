package org.keycloak.tests.forms;

import java.net.URI;

import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.authentication.authenticators.browser.WebAuthnPasswordlessAuthenticatorFactory;
import org.keycloak.authentication.authenticators.conditional.ConditionalUserConfiguredAuthenticatorFactory;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.WebAuthnCredentialModel;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.sessions.StickySessionEncoderProvider;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.RealmConfigBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.FlowUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.CONDITIONAL;
import static org.keycloak.models.AuthenticationExecutionModel.Requirement.REQUIRED;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@KeycloakIntegrationTest
public class AuthenticationSessionUserTest {

    private static final String FLOW = "immutable-user";

    @InjectRealm(config = UserRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @Test
    public void submittedUsernameCannotReuseAnotherUsersPasswordSuccess() {
        configureConditionalWebAuthn();
        oauth.openLoginForm();
        loginPage.fillLogin("attacker", "attacker-password");
        loginPage.submit();
        waitForPage("login-webauthn-authenticate");

        String refreshUrl = driver.getCurrentUrl();
        String[] ids = authenticationSessionIds();
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        submitUsernameWithoutAssertion("victim");
        waitForPage("login-webauthn-error");
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        driver.open(refreshUrl);
        waitForPage("login-webauthn-authenticate");
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        driver.findElement(By.id("reset-login")).click();
        loginPage.assertCurrent();
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            AuthenticationSessionModel authSession = root.getAuthenticationSessions().get(ids[1]);
            assertNull(authSession.getAuthenticatedUser());
            assertNull(authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
            assertFalse(authSession.getExecutionStatus().containsValue(AuthenticationSessionModel.ExecutionStatus.SUCCESS));
        });
        loginPage.fillLogin("victim", "attacker-password");
        loginPage.submit();
        driver.waiting().until(webDriver -> "Invalid username or password.".equals(loginPage.getUsernameInputError()));
        loginPage.fillLogin("victim", "victim-password");
        loginPage.submit();
        assertLoggedInAsVictim();
    }

    private void assertLoggedInAsVictim() {
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertEquals(200, tokens.getStatusCode());
        assertEquals(AdminApiUtil.findUserByUsername(realm.admin(), "victim").getId(),
                oauth.verifyToken(tokens.getAccessToken()).getSubject());
    }

    private String[] authenticationSessionIds() {
        String actionUrl = driver.findElement(By.id("webauth")).getAttribute("action");
        String tabId = UriUtils.parseQueryParameters(URI.create(actionUrl).getRawQuery(), true).getFirst("tab_id");
        assertNotNull(tabId, "Missing tab_id in authentication form action");
        String cookie = driver.cookies().get(CookieType.AUTH_SESSION_ID).getValue();
        String rootId = runOnServer.fetchString(session -> new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(
                session.getProvider(StickySessionEncoderProvider.class).decodeSessionIdAndRoute(cookie).sessionId()));
        assertNotNull(rootId);
        return new String[] {rootId, tabId};
    }

    private void submitUsernameWithoutAssertion(String username) {
        ((JavascriptExecutor) driver.driver()).executeScript("""
                const form = document.getElementById('webauth');
                const username = document.createElement('input');
                username.name = 'username';
                username.value = arguments[0];
                form.replaceChildren(username);
                form.submit();
                """, username);
    }

    private void configureConditionalWebAuthn() {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            UserModel attacker = session.users().getUserByUsername(realm, "attacker");
            // Only credential presence and rendering are needed; no assertion is submitted.
            attacker.credentialManager().createStoredCredential(WebAuthnCredentialModel.create(
                    WebAuthnCredentialModel.TYPE_PASSWORDLESS, "attacker-key", "00000000-0000-0000-0000-000000000000", "AQID", "", "", 0, "none"));
            UserModel victim = session.users().getUserByUsername(realm, "victim");
            assertFalse(victim.credentialManager().isConfiguredFor(WebAuthnCredentialModel.TYPE_PASSWORDLESS));
            FlowUtil.inCurrentRealm(session).copyBrowserFlow(FLOW)
                    .inForms(forms -> forms.clear()
                            .addAuthenticatorExecution(REQUIRED, UsernamePasswordFormFactory.PROVIDER_ID)
                            .addSubFlowExecution(CONDITIONAL, subflow -> subflow
                                    .addAuthenticatorExecution(REQUIRED, ConditionalUserConfiguredAuthenticatorFactory.PROVIDER_ID)
                                    .addAuthenticatorExecution(REQUIRED, WebAuthnPasswordlessAuthenticatorFactory.PROVIDER_ID)))
                    .defineAsBrowserFlow();
        });
    }

    private void assertUserAndPasswordSuccess(String rootId, String tabId) {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, rootId);
            assertNotNull(root);
            AuthenticationSessionModel authSession = root.getAuthenticationSessions().get(tabId);
            assertNotNull(authSession);
            assertEquals("attacker", authSession.getAuthenticatedUser().getUsername());
            String passwordExecution = realm.getAuthenticationExecutionsStream(realm.getFlowByAlias(FLOW + " forms").getId())
                    .filter(execution -> UsernamePasswordFormFactory.PROVIDER_ID.equals(execution.getAuthenticator()))
                    .findFirst().orElseThrow().getId();
            assertEquals(AuthenticationExecutionModel.Requirement.REQUIRED,
                    realm.getAuthenticationExecutionById(passwordExecution).getRequirement());
            assertEquals(AuthenticationSessionModel.ExecutionStatus.SUCCESS, authSession.getExecutionStatus().get(passwordExecution));
            assertEquals("true", authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
        });
    }

    private void waitForPage(String pageId) {
        driver.waiting().until(webDriver -> pageId.equals(driver.page().getCurrentPageId()));
        assertEquals(pageId, driver.page().getCurrentPageId());
    }

    public static class UserRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addUser("attacker").password("attacker-password").name("Attacker", "User").email("attacker@example.org");
            realm.addUser("victim").password("victim-password").name("Victim", "User").email("victim@example.org");
            return realm;
        }
    }
}
