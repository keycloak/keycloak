package org.keycloak.testsuite.broker;

import java.net.URI;

import org.keycloak.broker.saml.SAMLIdentityProviderConfig;
import org.keycloak.common.util.UriUtils;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.IdentityProviderRepresentation;

import org.junit.Test;
import org.junit.jupiter.api.Assertions;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebElement;

import static org.keycloak.testsuite.broker.BrokerTestTools.waitForPage;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Test of various scenarios related to the use of login hint
 */
public abstract class AbstractSamlLoginHintTest extends AbstractInitializedBaseBrokerTest {

    // KEYCLOAK-13950
    @Test
    public void testPassLoginHintShouldSendSubjectAndPrefillUsername() {
        assertLoginHintSubject(isLoginHintOptionEnabled());
    }

    // KEYCLOAK-13950
    @Test
    public void testPassEmptyLoginHintShouldNotSendSubjectAndShouldNotPrefillUsername() {
        String username = "all-info-set@localhost.com";
        createUser(bc.providerRealmName(), username, "password", "FirstName");

        oauth.client("broker-app");
        oauth.realm(bc.consumerRealmName());
        oauth.openLoginForm();

        log.debug("Clicking social " + bc.getIDPAlias());
        addLoginHintOnSocialButton("");
        loginPage.clickSocial(bc.getIDPAlias());
        waitForPage(driver, "sign in to", true);
        Assertions.assertTrue(driver.getCurrentUrl().contains("/auth/realms/" + bc.providerRealmName() + "/"),
                "Driver should be on the provider realm page right now");
        log.debug("Logging in");

        assertEquals("", loginPage.getUsername(), "Username input should not contain any username");
        Assertions.assertNull(getProviderLoginHintQueryParam(), "Provider URL should omit login_hint");
    }

    @Test
    public void testLoginHintForwardedAsQueryParam() {
        assertLoginHintQueryParam(isLoginHintOptionEnabled(), isLoginQueryHintOptionEnabled());
    }

    abstract boolean isLoginHintOptionEnabled();

    abstract boolean isLoginQueryHintOptionEnabled();

    protected void updateLoginHintOptions(boolean loginHint, boolean loginQueryHint) {
        IdentityProviderRepresentation idp = identityProviderResource.toRepresentation();
        idp.getConfig().put(IdentityProviderModel.LOGIN_HINT, String.valueOf(loginHint));
        idp.getConfig().put(SAMLIdentityProviderConfig.LOGIN_QUERY_HINT, String.valueOf(loginQueryHint));
        idp.getConfig().put(SAMLIdentityProviderConfig.POST_BINDING_AUTHN_REQUEST, String.valueOf(!(loginHint || loginQueryHint)));
        identityProviderResource.update(idp);
    }

    protected void assertLoginHintSubject(boolean loginHintOptionEnabled) {
        String username = "all-info-set@localhost.com";
        createUser(bc.providerRealmName(), username, "password");

        oauth.client("broker-app");
        oauth.realm(bc.consumerRealmName());
        oauth.openLoginForm();

        log.debug("Clicking social " + bc.getIDPAlias());
        addLoginHintOnSocialButton(username);
        loginPage.clickSocial(bc.getIDPAlias());
        waitForPage(driver, "sign in to", true);
        Assertions.assertTrue(driver.getCurrentUrl().contains("/auth/realms/" + bc.providerRealmName() + "/"),
                "Driver should be on the provider realm page right now");
        log.debug("Logging in");

        if (loginHintOptionEnabled) {
            assertEquals(loginPage.getUsername(), username, "Username input should contain the SAML subject");
        } else {
            assertEquals(loginPage.getUsername(), "", "Username input should the SAML subject");
        }
    }

    protected void assertLoginHintQueryParam(boolean loginHintOptionEnabled, boolean loginQueryHintOptionEnabled) {
        String username = "all-info-set@localhost.com";
        createUser(bc.providerRealmName(), username, "password", "FirstName");

        oauth.client("broker-app");
        oauth.realm(bc.consumerRealmName());
        oauth.openLoginForm();

        log.debug("Clicking social " + bc.getIDPAlias());
        addLoginHintOnSocialButton(username);
        loginPage.clickSocial(bc.getIDPAlias());
        waitForPage(driver, "sign in to", true);
        Assertions.assertTrue(driver.getCurrentUrl().contains("/auth/realms/" + bc.providerRealmName() + "/"),
                "Driver should be on the provider realm page right now");

        assertEquals(loginHintOptionEnabled ? username : "", loginPage.getUsername(),
                "Username input should reflect the SAML Subject setting");
        assertEquals(loginQueryHintOptionEnabled ? username : null, getProviderLoginHintQueryParam(),
                "Provider URL should reflect the login_hint query setting");
    }

    private String getProviderLoginHintQueryParam() {
        return UriUtils.decodeQueryString(URI.create(driver.getCurrentUrl()).getRawQuery())
                .getFirst(OIDCLoginProtocol.LOGIN_HINT_PARAM);
    }

    protected void addLoginHintOnSocialButton(String hint) {
        JavascriptExecutor executor = (JavascriptExecutor) driver;
        WebElement button = loginPage.findSocialButton(bc.getIDPAlias());
        String encodedHint = java.net.URLEncoder.encode(hint, java.nio.charset.StandardCharsets.UTF_8);
        String url = button.getAttribute("href") + "&" + OIDCLoginProtocol.LOGIN_HINT_PARAM + "=" + encodedHint;
        executor.executeScript("arguments[0].setAttribute('href', arguments[1]);", button, url);
    }

    @Override
    protected BrokerConfiguration getBrokerConfiguration() {
        return new KcSamlBrokerConfiguration(isLoginHintOptionEnabled(), isLoginQueryHintOptionEnabled());
    }
}
