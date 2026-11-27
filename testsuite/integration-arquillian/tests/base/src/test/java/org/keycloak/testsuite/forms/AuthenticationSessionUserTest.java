package org.keycloak.testsuite.forms;

import java.net.URI;
import java.time.Duration;

import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.authentication.authenticators.browser.WebAuthnPasswordlessAuthenticatorFactory;
import org.keycloak.authentication.authenticators.conditional.ConditionalUserConfiguredAuthenticatorFactory;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.WebAuthnCredentialModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.sessions.StickySessionEncoderProvider;
import org.keycloak.testsuite.AbstractTestRealmKeycloakTest;
import org.keycloak.testsuite.pages.LoginPage;
import org.keycloak.testsuite.util.FlowUtil;
import org.keycloak.testsuite.util.UserBuilder;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.jboss.arquillian.graphene.page.Page;
import org.junit.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.support.ui.WebDriverWait;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.CONDITIONAL;
import static org.keycloak.models.AuthenticationExecutionModel.Requirement.REQUIRED;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class AuthenticationSessionUserTest extends AbstractTestRealmKeycloakTest {

    private static final String FLOW = "immutable-user";

    @Page
    LoginPage loginPage;

    @Override
    public void configureTestRealm(RealmRepresentation testRealm) {
        testRealm.getUsers().add(UserBuilder.create().username("attacker").password("attacker-password")
                .firstName("Attacker").lastName("User").email("attacker@example.org").enabled(true).build());
        testRealm.getUsers().add(UserBuilder.create().username("victim").password("victim-password")
                .firstName("Victim").lastName("User").email("victim@example.org").enabled(true).build());
    }

    @Test
    public void submittedUsernameCannotReuseAnotherUsersPasswordSuccess() {
        configureConditionalWebAuthn();
        oauth.openLoginForm();
        loginPage.login("attacker", "attacker-password");
        waitForPage("login-webauthn-authenticate");

        String refreshUrl = driver.getCurrentUrl();
        String[] ids = authenticationSessionIds();
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        submitUsernameWithoutAssertion("victim");
        waitForPage("login-webauthn-error");
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        driver.get(refreshUrl);
        waitForPage("login-webauthn-authenticate");
        assertUserAndPasswordSuccess(ids[0], ids[1]);

        driver.findElement(By.id("reset-login")).click();
        loginPage.assertCurrent();
        testingClient.server("test").run(session -> {
            RealmModel realm = session.getContext().getRealm();
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, ids[0]);
            AuthenticationSessionModel authSession = root.getAuthenticationSessions().get(ids[1]);
            assertNull(authSession.getAuthenticatedUser());
            assertNull(authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
            assertFalse(authSession.getExecutionStatus().containsValue(AuthenticationSessionModel.ExecutionStatus.SUCCESS));
        });
        loginPage.login("victim", "attacker-password");
        new WebDriverWait(driver, Duration.ofSeconds(10)).until(webDriver -> "Invalid username or password.".equals(
                driver.findElement(By.id("input-error-username")).getText()));
        loginPage.login("victim", "victim-password");
        assertLoggedInAsVictim();
    }

    private void assertLoggedInAsVictim() {
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertEquals(200, tokens.getStatusCode());
        assertEquals(testRealm().users().search("victim", true).get(0).getId(),
                oauth.verifyToken(tokens.getAccessToken()).getSubject());
    }

    private String[] authenticationSessionIds() {
        String actionUrl = driver.findElement(By.id("webauth")).getAttribute("action");
        String tabId = UriUtils.parseQueryParameters(URI.create(actionUrl).getRawQuery(), true).getFirst("tab_id");
        assertNotNull("Missing tab_id in authentication form action", tabId);
        String cookie = driver.manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName()).getValue();
        String rootId = testingClient.server("test").fetch(session -> {
            String decoded = session.getProvider(StickySessionEncoderProvider.class).decodeSessionId(cookie);
            return KeycloakModelUtils.isValidUUID(decoded) ? decoded
                    : new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(decoded, true);
        }, String.class);
        assertNotNull(rootId);
        return new String[] {rootId, tabId};
    }

    private void submitUsernameWithoutAssertion(String username) {
        ((JavascriptExecutor) driver).executeScript("""
                const form = document.getElementById('webauth');
                const username = document.createElement('input');
                username.name = 'username';
                username.value = arguments[0];
                form.replaceChildren(username);
                form.submit();
                """, username);
    }

    private void configureConditionalWebAuthn() {
        String browserFlow = testRealm().toRepresentation().getBrowserFlow();
        getCleanup().addCleanup(() -> {
            RealmRepresentation realm = testRealm().toRepresentation();
            realm.setBrowserFlow(browserFlow);
            testRealm().update(realm);
        });
        testingClient.server("test").run(session -> {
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
        testingClient.server("test").run(session -> {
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
        new WebDriverWait(driver, Duration.ofSeconds(10)).until(webDriver -> pageId.equals(driver.findElement(By.tagName("body")).getAttribute("data-page-id")));
        assertEquals(pageId, driver.findElement(By.tagName("body")).getAttribute("data-page-id"));
    }

}
