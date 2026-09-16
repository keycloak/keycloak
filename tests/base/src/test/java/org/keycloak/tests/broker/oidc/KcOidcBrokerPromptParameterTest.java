package org.keycloak.tests.broker.oidc;

import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.RegisterPage;
import org.keycloak.tests.broker.AbstractKcOidcBrokerTest;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;

@KeycloakIntegrationTest
public class KcOidcBrokerPromptParameterTest extends AbstractKcOidcBrokerTest {

    private static final String PROMPT_CONSENT = "consent";
    private static final String PROMPT_LOGIN = "login";

    @InjectRealm(ref = "consumer", lifecycle = LifeCycle.METHOD,
            config = PromptConsumerRealmConfig.class)
    ManagedRealm consumerRealm;

    @InjectPage
    RegisterPage registerPage;

    @Override
    protected void loginUser() {
        oauth.loginForm()
                .param(OIDCLoginProtocol.PROMPT_PARAM, PROMPT_CONSENT)
                .open();

        logInWithBroker();

        webDriver.waiting().until(d -> webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_LOGIN + " should not be part of the url",
                webDriver.getCurrentUrl(), not(containsString(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_LOGIN)));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT + " should be part of the url",
                webDriver.getCurrentUrl(), containsString(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT));

        logInAsUserInIDPForFirstTime();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();
    }

    @Test
    public void testPromptCreateNotForwardedToIdp() {
        oauth.loginForm()
                .param(OIDCLoginProtocol.PROMPT_PARAM, OIDCLoginProtocol.PROMPT_VALUE_CREATE)
                .open();

        // The prompt stays in the authentication session after going back to the login page
        registerPage.assertCurrent();
        registerPage.clickBackToLogin();
        logInWithBroker();

        webDriver.waiting().until(d -> webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + " should not be part of the url",
                webDriver.getCurrentUrl(), not(containsString(OIDCLoginProtocol.PROMPT_PARAM + "=")));
    }

    @Test
    public void testPromptCreateRemovedFromForwardedPrompt() {
        oauth.loginForm()
                .param(OIDCLoginProtocol.PROMPT_PARAM, OIDCLoginProtocol.PROMPT_VALUE_CREATE + " " + PROMPT_CONSENT)
                .open();

        logInWithBroker();

        webDriver.waiting().until(d -> webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT + " should be part of the url",
                webDriver.getCurrentUrl(), containsString(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + "=" + OIDCLoginProtocol.PROMPT_VALUE_CREATE + " should not be part of the url",
                webDriver.getCurrentUrl(), not(containsString(OIDCLoginProtocol.PROMPT_PARAM + "=" + OIDCLoginProtocol.PROMPT_VALUE_CREATE)));
    }

    @Test
    public void testPromptNotForwardedWhenPassPromptDisabled() {
        setPassPrompt("false");

        oauth.loginForm()
                .param(OIDCLoginProtocol.PROMPT_PARAM, PROMPT_CONSENT)
                .open();

        logInWithBroker();

        webDriver.waiting().until(d -> webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + " should not be part of the url",
                webDriver.getCurrentUrl(), not(containsString(OIDCLoginProtocol.PROMPT_PARAM + "=")));
    }

    @Test
    public void testPromptForwardedWhenPassPromptEnabled() {
        setPassPrompt("true");

        oauth.loginForm()
                .param(OIDCLoginProtocol.PROMPT_PARAM, PROMPT_CONSENT)
                .open();

        logInWithBroker();

        webDriver.waiting().until(d -> webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        assertThat(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT + " should be part of the url",
                webDriver.getCurrentUrl(), containsString(OIDCLoginProtocol.PROMPT_PARAM + "=" + PROMPT_CONSENT));
    }

    private void setPassPrompt(String value) {
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idp.getConfig().put("passPrompt", value);
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);
    }

    // The shared createOidcIdentityProvider() sets prompt=login, which the broker prefers over the
    // client-forwarded prompt (except for a forwarded prompt=none when the IDP accepts passive forwards).
    // This test needs the client's prompt to pass through, so it clears the
    // IDP-configured prompt - mirroring the legacy KcOidcBrokerConfiguration2, which removed the attribute.
    // Registration is enabled so that prompt=create is accepted. forwardParameters includes prompt to verify
    // that the generic parameter forwarding does not send the unfiltered prompt again.
    static class PromptConsumerRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return configureConsumerRealm(realm,
                    createOidcIdentityProvider().attribute("prompt", null).attribute("forwardParameters", "prompt"))
                    .registrationAllowed(true);
        }
    }
}
