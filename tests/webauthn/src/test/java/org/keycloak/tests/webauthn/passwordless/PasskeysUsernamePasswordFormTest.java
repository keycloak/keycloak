package org.keycloak.tests.webauthn.passwordless;

import org.keycloak.WebAuthnConstants;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.authentication.authenticators.browser.WebAuthnPasswordlessAuthenticatorFactory;
import org.keycloak.authentication.requiredactions.WebAuthnPasswordlessRegisterFactory;
import org.keycloak.events.Errors;
import org.keycloak.services.messages.Messages;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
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
import org.keycloak.tests.webauthn.authenticators.DefaultVirtualAuthOptions;
import org.keycloak.tests.webauthn.page.WebAuthnErrorPage;
import org.keycloak.tests.webauthn.page.WebAuthnLoginPage;
import org.keycloak.tests.webauthn.page.WebAuthnRegisterPage;
import org.keycloak.testsuite.util.FlowUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.virtualauthenticator.Credential;
import org.openqa.selenium.virtualauthenticator.HasVirtualAuthenticator;
import org.openqa.selenium.virtualauthenticator.VirtualAuthenticator;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.REQUIRED;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@KeycloakIntegrationTest
public class PasskeysUsernamePasswordFormTest {

    @InjectRealm(config = PasskeyRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectEvents
    Events events;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    WebAuthnRegisterPage registerPage;

    @InjectPage
    WebAuthnLoginPage webAuthnLoginPage;

    @InjectPage
    WebAuthnErrorPage webAuthnErrorPage;

    private VirtualAuthenticator authenticator;

    @BeforeEach
    public void addVirtualAuthenticator() {
        authenticator = ((HasVirtualAuthenticator) driver.driver()).addVirtualAuthenticator(DefaultVirtualAuthOptions.PASSKEYS.getOptions());
    }

    @AfterEach
    public void removeVirtualAuthenticator() {
        if (authenticator != null) {
            ((HasVirtualAuthenticator) driver.driver()).removeVirtualAuthenticator(authenticator);
        }
    }

    @Test
    public void anotherUsersAssertionCannotReusePasswordSuccess() {
        String selectedUserId = registerPasskey("selected-user");
        Credential selectedCredential = authenticator.getCredentials().get(0);
        authenticator.removeAllCredentials();
        String otherUserId = registerPasskey("other-user");
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session).copyBrowserFlow("immutable-passkey-user")
                .inForms(forms -> forms.clear()
                        .addAuthenticatorExecution(REQUIRED, UsernamePasswordFormFactory.PROVIDER_ID)
                        .addAuthenticatorExecution(REQUIRED, WebAuthnPasswordlessAuthenticatorFactory.PROVIDER_ID))
                .defineAsBrowserFlow());

        oauth.openLoginForm();
        loginPage.assertCurrent();
        loginPage.fillLogin("selected-user", "password");
        loginPage.submit();
        webAuthnLoginPage.assertCurrent();
        ((JavascriptExecutor) driver.driver()).executeScript("""
                const get = navigator.credentials.get.bind(navigator.credentials);
                navigator.credentials.get = options => {
                    options.publicKey.allowCredentials = [];
                    return get(options);
                };
                const username = document.createElement('input');
                username.type = 'hidden';
                username.name = 'username';
                username.value = arguments[0];
                document.getElementById('webauth').appendChild(username);
                """, "other-user");
        events.clear();
        webAuthnLoginPage.clickAuthenticate();

        webAuthnErrorPage.assertCurrent();
        EventAssertion.assertError(events.poll()).error(Errors.DIFFERENT_USER_AUTHENTICATED)
                .details(WebAuthnConstants.AUTH_ERR_LABEL, Messages.WEBAUTHN_ERROR_DIFFERENT_USER)
                .details(WebAuthnConstants.FIRST_AUTHENTICATED_USER_ID, selectedUserId)
                .details(WebAuthnConstants.AUTHENTICATED_USER_ID, otherUserId);

        authenticator.removeAllCredentials();
        authenticator.addCredential(selectedCredential);
        webAuthnErrorPage.clickTryAgain();
        webAuthnLoginPage.assertCurrent();
        webAuthnLoginPage.clickAuthenticate();
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertEquals(200, tokens.getStatusCode());
        assertEquals(selectedUserId, oauth.verifyToken(tokens.getAccessToken()).getSubject());
    }

    private String registerPasskey(String username) {
        oauth.openLoginForm();
        loginPage.assertCurrent();
        loginPage.fillLogin(username, "password");
        loginPage.submit();
        registerPage.assertCurrent();
        registerPage.clickRegister();
        registerPage.registerWebAuthnCredential(username + "-key");
        assertNotNull(oauth.parseLoginResponse().getCode());
        String userId = AdminApiUtil.findUserByUsername(realm.admin(), username).getId();
        realm.admin().users().get(userId).logout();
        driver.driver().manage().deleteAllCookies();
        return userId;
    }

    public static class PasskeyRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addUser("selected-user").password("password").name("Selected", "User").email("selected@example.org")
                    .requiredActions(WebAuthnPasswordlessRegisterFactory.PROVIDER_ID);
            realm.addUser("other-user").password("password").name("Other", "User").email("other@example.org")
                    .requiredActions(WebAuthnPasswordlessRegisterFactory.PROVIDER_ID);
            return realm.webAuthnPolicyPasswordlessRequireResidentKey("Yes")
                    .webAuthnPolicyPasswordlessUserVerificationRequirement("required")
                    .update(rep -> rep.setWebAuthnPolicyPasswordlessPasskeysEnabled(false));
        }
    }
}
