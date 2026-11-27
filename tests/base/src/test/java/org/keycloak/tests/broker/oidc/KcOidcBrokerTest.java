package org.keycloak.tests.broker.oidc;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.authentication.authenticators.broker.IdpEmailVerificationAuthenticatorFactory;
import org.keycloak.authentication.authenticators.broker.IdpReviewProfileAuthenticatorFactory;
import org.keycloak.authentication.authenticators.broker.IdpUsernamePasswordFormFactory;
import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.sessions.StickySessionEncoderProvider;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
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
import org.keycloak.testsuite.util.MailServerConfiguration;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.support.ui.WebDriverWait;

import static org.keycloak.models.AuthenticationExecutionModel.Requirement.DISABLED;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class KcOidcBrokerTest {

    private static final String IDP_ALIAS = "immutable-user-idp";

    @InjectRealm(ref = "provider", config = ProviderRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm providerRealm;

    @InjectRealm(ref = "consumer", config = ConsumerRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm consumerRealm;

    @InjectOAuthClient(realmRef = "consumer")
    OAuthClient oauth;

    @InjectRunOnServer(realmRef = "consumer")
    RunOnServerClient runOnServer;

    @InjectWebDriver
    WebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectMailServer
    MailServer mailServer;

    @BeforeEach
    public void configureIdentityProvider() {
        String baseUrl = providerRealm.getBaseUrl() + "/protocol/openid-connect/";
        IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
        idp.setAlias(IDP_ALIAS);
        idp.setProviderId(OIDCIdentityProviderFactory.PROVIDER_ID);
        idp.setEnabled(true);
        idp.setTrustEmail(true);
        idp.setConfig(Map.of("clientId", "broker-client", "clientSecret", "broker-secret",
                "authorizationUrl", baseUrl + "auth", "tokenUrl", baseUrl + "token",
                "userInfoUrl", baseUrl + "userinfo", "jwksUrl", baseUrl + "certs"));
        try (Response response = consumerRealm.admin().identityProviders().create(idp)) {
            assertEquals(201, response.getStatus());
        }
        for (AuthenticationExecutionInfoRepresentation execution : consumerRealm.admin().flows()
                .getExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW)) {
            if (IdpReviewProfileAuthenticatorFactory.PROVIDER_ID.equals(execution.getProviderId())
                    || IdpEmailVerificationAuthenticatorFactory.PROVIDER_ID.equals(execution.getProviderId())) {
                execution.setRequirement(DISABLED.name());
                consumerRealm.admin().flows().updateExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW, execution);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"consumer", "other-user"})
    public void testLinkAccountByPasswordCanChooseSuggestedOrDifferentUser(String username) {
        startAccountLinking();
        String userId = consumerRealm.admin().users().search(username, true).get(0).getId();

        loginPage.clearUsernameInput();
        driver.findElement(By.id("password")).clear();
        loginPage.fillLogin("consumer", "wrong-password");
        loginPage.submit();
        waitForLoginPage();
        assertEquals("Invalid username or password.", driver.findElement(By.id("input-error-username")).getText());
        assertAuthenticationSessionUser("kc-form-login", null);
        assertNumFederatedIdentities("consumer", 0);
        assertNumFederatedIdentities("other-user", 0);

        loginPage.clearUsernameInput();
        driver.findElement(By.id("password")).clear();
        loginPage.fillLogin(username, username + "-password");
        loginPage.submit();
        new WebDriverWait(driver, Duration.ofSeconds(5), Duration.ofMillis(50))
                .until(webDriver -> webDriver.getCurrentUrl().contains("code=") || webDriver.getCurrentUrl().contains("error="));
        AuthorizationEndpointResponse loginResponse = oauth.parseLoginResponse();
        assertTrue(loginResponse.isRedirected());
        assertNull(loginResponse.getError(), loginResponse.getErrorDescription());
        assertNotNull(loginResponse.getCode());
        AccessTokenResponse tokens = oauth.doAccessTokenRequest(loginResponse.getCode());
        assertEquals(200, tokens.getStatusCode());
        assertEquals(userId, oauth.verifyToken(tokens.getAccessToken()).getSubject());
        assertNumFederatedIdentities("consumer", "consumer".equals(username) ? 1 : 0);
        assertNumFederatedIdentities("other-user", "other-user".equals(username) ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown-user", "disabled-user"})
    public void testInvalidPasswordResetUsernameDoesNotSendEmailToSelectedBrokerUser(String username) {
        startAccountLinking();
        driver.findElement(By.linkText("Forgot Password?")).click();
        assertFalse(driver.findElements(By.id("kc-reset-password-form")).isEmpty());
        assertAuthenticationSessionUser("kc-reset-password-form", "consumer");
        int receivedMessages = mailServer.getReceivedMessages().length;

        driver.findElement(By.id("username")).clear();
        driver.findElement(By.id("username")).sendKeys(username);
        driver.findElement(By.cssSelector("#kc-reset-password-form [type=submit]")).click();

        waitForLoginPage();
        assertEquals("You should receive an email shortly with further instructions.",
                driver.findElement(By.cssSelector(".alert-success, .pf-v5-c-alert__title")).getText());
        assertEquals(receivedMessages, mailServer.getReceivedMessages().length);
        assertFalse(driver.findElements(By.id("username")).isEmpty());
        assertAuthenticationSessionUser("kc-form-login", null);
        assertNumFederatedIdentities("consumer", 0);
        assertNumFederatedIdentities("other-user", 0);
    }

    private void startAccountLinking() {
        oauth.openLoginForm();
        loginPage.clickSocial(IDP_ALIAS);
        waitForLoginPage();
        loginPage.clearUsernameInput();
        driver.findElement(By.id("password")).clear();
        loginPage.fillLogin("provider-user", "provider-password");
        loginPage.submit();
        new WebDriverWait(driver, Duration.ofSeconds(10)).until(webDriver -> !webDriver.findElements(By.id("linkAccount")).isEmpty());
        driver.findElement(By.id("linkAccount")).click();
        waitForLoginPage();
        assertEquals("consumer", loginPage.getUsername());
    }

    private void waitForLoginPage() {
        new WebDriverWait(driver, Duration.ofSeconds(5), Duration.ofMillis(50))
                .ignoring(WebDriverException.class)
                .until(webDriver -> loginPage.getExpectedPageId().equals(loginPage.getCurrentPageId()));
    }

    private void assertNumFederatedIdentities(String username, int expected) {
        String userId = consumerRealm.admin().users().search(username, true).get(0).getId();
        assertEquals(expected, consumerRealm.admin().users().get(userId).getFederatedIdentity().size());
    }

    private void assertAuthenticationSessionUser(String formId, String expectedUsername) {
        String actionUrl = driver.findElement(By.id(formId)).getAttribute("action");
        String tabId = UriUtils.parseQueryParameters(URI.create(actionUrl).getRawQuery(), true).getFirst("tab_id");
        assertNotNull(tabId);
        String cookie = driver.manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName()).getValue();
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            String rootId = session.getProvider(StickySessionEncoderProvider.class).decodeSessionId(cookie);
            if (!KeycloakModelUtils.isValidUUID(rootId)) {
                rootId = new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(rootId, true);
            }
            assertNotNull(rootId);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, rootId);
            assertNotNull(root);
            AuthenticationSessionModel authSession = root.getAuthenticationSessions().get(tabId);
            assertNotNull(authSession);
            if (expectedUsername == null) {
                assertNull(authSession.getAuthenticatedUser());
                assertNull(authSession.getAuthNote(AuthenticationManager.PASSWORD_VALIDATED));
                assertTrue(authSession.getExecutionStatus().entrySet().stream()
                        .filter(entry -> entry.getValue() == AuthenticationSessionModel.ExecutionStatus.SUCCESS)
                        .map(entry -> realm.getAuthenticationExecutionById(entry.getKey()))
                        .noneMatch(execution -> IdpUsernamePasswordFormFactory.PROVIDER_ID.equals(execution.getAuthenticator())));
            } else {
                assertNotNull(authSession.getAuthenticatedUser());
                assertEquals(expectedUsername, authSession.getAuthenticatedUser().getUsername());
            }
        });
    }

    public static class ProviderRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addUser("provider-user").password("provider-password").name("Provider", "User")
                    .email("consumer@example.org").emailVerified(true);
            realm.addClient("broker-client").secret("broker-secret").redirectUris("*");
            return realm;
        }
    }

    public static class ConsumerRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addUser("consumer").password("consumer-password").name("Consumer", "User").email("consumer@example.org");
            realm.addUser("other-user").password("other-user-password").name("Other", "User").email("other@example.org");
            realm.addUser("disabled-user").enabled(false).email("disabled@example.org");
            return realm.update(rep -> rep.setResetPasswordAllowed(true)).smtp(MailServerConfiguration.HOST,
                    Integer.parseInt(MailServerConfiguration.PORT), MailServerConfiguration.FROM);
        }
    }
}
