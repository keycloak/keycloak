package org.keycloak.tests.oidc;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.OAuth2DeviceConfig;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginPasswordResetPage;
import org.keycloak.testframework.ui.page.OAuthGrantPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.PkceGenerator;
import org.keycloak.testsuite.util.oauth.device.DeviceAuthorizationResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class PkceEnforcedClientTest {

    private static final String USERNAME = "pkce-user";
    private static final String PASSWORD = "password";

    @InjectRealm(config = PkceRealmConfig.class)
    ManagedRealm realm;

    @InjectUser(config = PkceUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient(config = PkceClientConfig.class)
    OAuthClient oauth;

    @InjectOAuthClient(ref = "no-pkce", config = NoPkceClientConfig.class)
    OAuthClient noPkceOauth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginPasswordResetPage resetPasswordPage;

    @InjectPage
    OAuthGrantPage grantPage;

    @InjectEvents
    Events events;

    @Test
    public void codeFromAuthorizationEndpointIsExchangedWithCodeVerifier() {
        realm.cleanup().add(RealmResource::logoutAll);

        PkceGenerator pkce = PkceGenerator.s256();
        AuthorizationEndpointResponse authzResponse = oauth.loginForm().codeChallenge(pkce).doLogin(USERNAME, PASSWORD);
        assertTrue(authzResponse.isSuccess());

        AccessTokenResponse tokenResponse = oauth.accessTokenRequest(authzResponse.getCode()).codeVerifier(pkce).send();
        assertEquals(200, tokenResponse.getStatusCode());
    }

    @Test
    public void codeFromAuthorizationEndpointIsExchangedWithCodeVerifierButMethodChanged() {
        realm.cleanup().add(RealmResource::logoutAll);
        ClientRepresentation original = oauth.clientResource().toRepresentation();
        realm.cleanup().add(r -> r.clients().get(original.getId()).update(original));

        ClientRepresentation client = oauth.clientResource().toRepresentation();
        client.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, OAuth2Constants.PKCE_METHOD_PLAIN);
        oauth.clientResource().update(client);

        PkceGenerator plain = PkceGenerator.plain();
        AuthorizationEndpointResponse authzResponse = oauth.loginForm().codeChallenge(plain).doLogin(USERNAME, PASSWORD);
        assertTrue(authzResponse.isSuccess());
        EventAssertion.expectLoginSuccess(events.poll()).clientId(oauth.getClientId()).userId(user.getId());

        client.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, OAuth2Constants.PKCE_METHOD_S256);
        oauth.clientResource().update(client);
        AccessTokenResponse tokenResponse = oauth.accessTokenRequest(authzResponse.getCode()).codeVerifier(plain).send();
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());
        assertEquals("Invalid parameter: code challenge method is not matching the configured one", tokenResponse.getErrorDescription());

        EventAssertion.expectCodeToTokenError(events.poll())
                .clientId(oauth.getClientId())
                .userId(user.getId())
                .error(Errors.PKCE_VERIFICATION_FAILED)
                .details(Details.REASON, "Invalid parameter: code challenge method is not matching the configured one");
    }

    @Test
    public void codeFromDirectResetCredentialsLinkIsRejectedWithoutCodeChallenge() {
        realm.cleanup().add(RealmResource::logoutAll);

        String code = loginFromDirectResetCredentialsLink(oauth);
        events.clear();

        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());
        assertEquals("Missing parameter: code_challenge_method", tokenResponse.getErrorDescription());

        EventAssertion.expectCodeToTokenError(events.poll())
                .clientId(oauth.getClientId())
                .userId(user.getId())
                .error(Errors.PKCE_VERIFICATION_FAILED)
                .details(Details.REASON, "Missing parameter: code_challenge_method");
    }

    @Test
    public void codeFromDirectResetCredentialsLinkIsAcceptedForClientWithoutPkce() {
        realm.cleanup().add(RealmResource::logoutAll);

        String code = loginFromDirectResetCredentialsLink(noPkceOauth);

        AccessTokenResponse tokenResponse = noPkceOauth.doAccessTokenRequest(code);
        assertEquals(200, tokenResponse.getStatusCode());
    }

    @Test
    public void deviceCodeIsExchangedWithCodeVerifier() {
        realm.cleanup().add(RealmResource::logoutAll);

        PkceGenerator pkce = PkceGenerator.s256();
        String deviceCode = approvedDeviceCode(oauth, pkce);

        AccessTokenResponse tokenResponse = oauth.device().deviceTokenRequest(deviceCode).codeVerifier(pkce).send();
        assertEquals(200, tokenResponse.getStatusCode());
    }

    @Test
    public void deviceCodeIssuedBeforePkceWasEnabledIsRejected() {
        realm.cleanup().add(RealmResource::logoutAll);
        ClientRepresentation original = noPkceOauth.clientResource().toRepresentation();
        // an empty value removes the attribute on update
        original.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, "");
        realm.cleanup().add(r -> r.clients().get(original.getId()).update(original));

        String deviceCode = approvedDeviceCode(noPkceOauth, null);

        ClientRepresentation client = noPkceOauth.clientResource().toRepresentation();
        client.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, OAuth2Constants.PKCE_METHOD_S256);
        noPkceOauth.clientResource().update(client);

        events.clear();
        AccessTokenResponse tokenResponse = noPkceOauth.device().doDeviceTokenRequest(deviceCode);
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());
        assertEquals("Missing parameter: code_challenge_method", tokenResponse.getErrorDescription());

        EventAssertion.assertError(events.poll())
                .type(EventType.OAUTH2_DEVICE_CODE_TO_TOKEN_ERROR)
                .clientId(noPkceOauth.getClientId())
                .error(Errors.PKCE_VERIFICATION_FAILED)
                .details(Details.REASON, "Missing parameter: code_challenge_method");
    }

    @Test
    public void deviceCodeIssuedWithDifferentPkceMethodIsRejected() {
        realm.cleanup().add(RealmResource::logoutAll);
        ClientRepresentation original = noPkceOauth.clientResource().toRepresentation();
        // an empty value removes the attribute on update
        original.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, "");
        realm.cleanup().add(r -> r.clients().get(original.getId()).update(original));

        PkceGenerator plain = PkceGenerator.plain();
        String deviceCode = approvedDeviceCode(noPkceOauth, plain);

        ClientRepresentation client = noPkceOauth.clientResource().toRepresentation();
        client.getAttributes().put(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, OAuth2Constants.PKCE_METHOD_S256);
        noPkceOauth.clientResource().update(client);

        events.clear();
        AccessTokenResponse tokenResponse = noPkceOauth.device().deviceTokenRequest(deviceCode).codeVerifier(plain).send();
        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_GRANT, tokenResponse.getError());
        assertEquals("Invalid parameter: code challenge method is not matching the configured one", tokenResponse.getErrorDescription());

        EventAssertion.assertError(events.poll())
                .type(EventType.OAUTH2_DEVICE_CODE_TO_TOKEN_ERROR)
                .clientId(noPkceOauth.getClientId())
                .error(Errors.PKCE_VERIFICATION_FAILED)
                .details(Details.REASON, "Invalid parameter: code challenge method is not matching the configured one");
    }

    // requests a device code, then the user logs in and approves it in the browser
    private String approvedDeviceCode(OAuthClient client, PkceGenerator pkce) {
        DeviceAuthorizationResponse deviceResponse = client.device().deviceAuthorizationRequest().codeChallenge(pkce).send();

        driver.open(deviceResponse.getVerificationUriComplete());
        loginPage.assertCurrent();
        loginPage.fillLogin(USERNAME, PASSWORD);
        loginPage.submit();

        grantPage.assertCurrent();
        grantPage.accept();
        return deviceResponse.getDeviceCode();
    }

    // logs in through the direct reset-credentials link and returns the code Keycloak issues.
    // this link skips the authorization endpoint, so no code challenge is ever sent
    private String loginFromDirectResetCredentialsLink(OAuthClient client) {
        driver.open(realm.getBaseUrl() + "/login-actions/reset-credentials?client_id=" + client.getClientId() + "&redirect_uri=" + client.getRedirectUri());
        resetPasswordPage.assertCurrent();
        resetPasswordPage.backToLogin();

        loginPage.assertCurrent();
        loginPage.fillLogin(USERNAME, PASSWORD);
        loginPage.submit();

        AuthorizationEndpointResponse authzResponse = client.parseLoginResponse();
        assertTrue(authzResponse.isSuccess());
        return authzResponse.getCode();
    }

    private static class PkceRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.resetPasswordAllowed(true);
        }
    }

    private static class PkceUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username(USERNAME)
                    .name("Pkce", "User")
                    .email("pkce-user@localhost")
                    .emailVerified(true)
                    .password(PASSWORD);
        }
    }

    private static class PkceClientConfig implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("pkce-app")
                    .publicClient()
                    .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
                    .attribute(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, OAuth2Constants.PKCE_METHOD_S256);
        }
    }

    private static class NoPkceClientConfig implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("app")
                    .publicClient()
                    .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true");
        }
    }
}
