package org.keycloak.tests.oauth;

import org.keycloak.models.OAuth2DeviceConfig;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.InfoPage;
import org.keycloak.testframework.ui.page.OAuthGrantPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.testsuite.util.oauth.device.DeviceAuthorizationResponse;
import org.keycloak.theme.DefaultThemeSelectorProvider;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class DeviceGrantClientThemeTest {

    // text that is only rendered by the info page of the "organization" login theme
    private static final String CLIENT_THEME_TEXT = "Sign-in to the realm";

    @InjectRealm
    ManagedRealm realm;

    @InjectUser(config = DeviceUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient(config = DeviceClientConfig.class)
    OAuthClient oauth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    OAuthGrantPage grantPage;

    @InjectPage
    InfoPage infoPage;

    @Test
    public void testClientThemeUsedWhenApproved() {
        loginWithDeviceCode();
        grantPage.accept();

        infoPage.assertCurrent();
        String page = driver.page().getPageSource();
        assertThat(page, containsString("Device Login Successful"));
        assertThat(page, containsString(CLIENT_THEME_TEXT));
    }

    @Test
    public void testClientThemeUsedWhenDenied() {
        loginWithDeviceCode();
        grantPage.cancel();

        infoPage.assertCurrent();
        String page = driver.page().getPageSource();
        assertThat(page, containsString("Device Login Failed"));
        assertThat(page, containsString(CLIENT_THEME_TEXT));
    }

    @Test
    public void testRealmThemeUsedWhenClientUnknown() {
        String statusUrl = realm.getBaseUrl() + "/device/status";

        for (String url : new String[] { statusUrl, statusUrl + "?client_id=unknown" }) {
            driver.open(url);

            infoPage.assertCurrent();
            String page = driver.page().getPageSource();
            assertThat(page, containsString("Device Login Successful"));
            assertThat(page, not(containsString(CLIENT_THEME_TEXT)));
        }
    }

    private void loginWithDeviceCode() {
        // the browser is shared between tests, make sure the login form is shown
        user.admin().logout();

        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();
        driver.open(response.getVerificationUriComplete());
        oauth.fillLoginForm(user.getUsername(), user.getPassword());
        grantPage.assertCurrent();
    }

    private static class DeviceUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("device-user")
                    .password("password")
                    .name("Device", "User")
                    .email("device-user@example.com")
                    .emailVerified(true);
        }
    }

    private static class DeviceClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("device-theme-client")
                    .publicClient(true)
                    .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
                    .attribute(DefaultThemeSelectorProvider.LOGIN_THEME_KEY, "organization");
        }
    }
}
