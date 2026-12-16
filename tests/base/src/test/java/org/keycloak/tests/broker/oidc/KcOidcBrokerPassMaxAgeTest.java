package org.keycloak.tests.broker.oidc;

import java.util.Optional;

import org.keycloak.OAuthErrorException;
import org.keycloak.events.Details;
import org.keycloak.events.EventType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.tests.broker.AbstractKcOidcBrokerTest;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.broker.oidc.TestKeycloakOidcIdentityProviderFactory;
import org.keycloak.testsuite.util.AccountHelper;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class KcOidcBrokerPassMaxAgeTest extends AbstractKcOidcBrokerTest {

    @InjectRealm(ref = "consumer", lifecycle = LifeCycle.METHOD,
            config = PassMaxAgeConsumerRealmConfig.class)
    ManagedRealm consumerRealm;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    // The standard login flow doesn't apply cleanly to this config (no client-forwarded prompt, custom
    // provider factory) - legacy disabled the same inherited test for this exact configuration and
    // overrode the other with its own max_age-specific logic instead. Same shape here.
    @Override
    @Test
    @Disabled("PassMaxAge config needs its own login flow; see testLoginWithExistingUser() below")
    public void testLogInAsUserInIDP() {
    }

    @Override
    @Test
    public void testLoginWithExistingUser() {
        logInAsUserInIDP();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();

        oauth.openLoginForm();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess(), "Should be logged in");
        logoutFromConsumerRealm();
        AccountHelper.logout(providerRealm.admin(), getUserLogin());
        oauth.openLoginForm();
        loginPage.assertCurrent();

        logInWithBroker();

        loginPage.fillLogin(getUserLogin(), getUserPassword());
        loginPage.submit();

        timeOffSet.set(2);

        oauth.loginForm().maxAge(1).open();

        loginPage.assertCurrent();
        Assertions.assertTrue(webDriver.getCurrentUrl().contains("/realms/" + CONSUMER_REALM + "/protocol/openid-connect/auth"),
                "Driver should be on the consumer realm page right now");

        logInWithBroker();

        Assertions.assertTrue(webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"),
                "Driver should be on the provider realm page right now");
        loginPage.assertCurrent();

        loginPage.fillPassword(getUserPassword());
        loginPage.submit();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    void testEnforceReAuthenticationWhenMaxAgeIsSet() {
        logInAsUserInIDP();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();

        oauth.openLoginForm();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess(), "Should be logged in");
        logoutFromConsumerRealm();
        AccountHelper.logout(providerRealm.admin(), getUserLogin());
        oauth.openLoginForm();
        loginPage.assertCurrent();

        logInWithBroker();

        loginPage.fillLogin(getUserLogin(), getUserPassword());
        loginPage.submit();

        IdentityProviderRepresentation idpRep = consumerRealm.admin()
                .identityProviders().get(getIdpAlias()).toRepresentation();
        TestKeycloakOidcIdentityProviderFactory.setIgnoreMaxAgeParam(idpRep);
        TestKeycloakOidcIdentityProviderFactory.setIgnorePromptParam(idpRep);
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);

        timeOffSet.set(2);

        oauth.loginForm().maxAge(1).open();

        loginPage.assertCurrent();
        Assertions.assertTrue(webDriver.getCurrentUrl().contains("/realms/" + CONSUMER_REALM + "/protocol/openid-connect/auth"),
                "Driver should be on the consumer realm page right now");

        logInWithBroker();

        loginPage.assertCurrent();
        Assertions.assertEquals(Optional.of("The identity provider did not ask you to sign in again. Please try again."),
                loginPage.getErrorMessage());
    }

    @Test
    void testEnforceMaxAgeWithoutConsumerSession() {
        logInAsUserInIDP();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();

        // keeps the provider session when the consumer session is removed, so the consumer does not require
        // re-authentication and only the max_age check applies
        IdentityProviderRepresentation idpRep = consumerRealm.admin()
                .identityProviders().get(getIdpAlias()).toRepresentation();
        TestKeycloakOidcIdentityProviderFactory.setIgnoreMaxAgeParam(idpRep);
        idpRep.getConfig().put("backchannelSupported", "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);
        AccountHelper.logout(consumerRealm.admin(), getUserLogin());

        timeOffSet.set(2);

        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        logInWithBroker();

        loginPage.assertCurrent();
        Assertions.assertEquals(Optional.of("The identity provider did not ask you to sign in again. Please try again."),
                loginPage.getErrorMessage());
    }

    @Test
    void testNoRejectionWhenMaxAgeIsIntegerMaxValue() {
        logInAsUserInIDP();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();

        oauth.openLoginForm();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess(), "Should be logged in");
        logoutFromConsumerRealm();
        AccountHelper.logout(providerRealm.admin(), getUserLogin());

        // max_age close to Integer.MAX_VALUE must not overflow the authTime+maxAge sum on the
        // consumer side and incorrectly reject a genuinely fresh authentication at the provider
        oauth.loginForm().maxAge(Integer.MAX_VALUE).open();
        loginPage.assertCurrent();

        logInWithBroker();

        loginPage.fillLogin(getUserLogin(), getUserPassword());
        loginPage.submit();

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess(),
                "Should be logged in; a huge max_age must not overflow and wrongly reject the response");
    }

    @Test
    void testPassiveLoginWithExpiredMaxAgeReturnsLoginRequired() {
        logInAsUserInIDP();
        updateAccountInformation();
        assertUserCreatedInConsumerRealm();

        // without a consumer session the client's max_age is only checked through Pass max_age, so the passive login
        // is forwarded to the provider, which keeps its session
        IdentityProviderRepresentation idpRep = consumerRealm.admin()
                .identityProviders().get(getIdpAlias()).toRepresentation();
        TestKeycloakOidcIdentityProviderFactory.setIgnoreMaxAgeParam(idpRep);
        idpRep.getConfig().put("acceptsPromptNoneForwardFromClient", "true");
        idpRep.getConfig().put("backchannelSupported", "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);
        AccountHelper.logout(consumerRealm.admin(), getUserLogin());

        consumerRealm.admin().clearEvents();
        timeOffSet.set(2);

        oauth.loginForm()
                .maxAge(1)
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_NONE)
                .param("kc_idp_hint", getIdpAlias())
                .open();

        Assertions.assertEquals(OAuthErrorException.LOGIN_REQUIRED, oauth.parseLoginResponse().getError());

        EventRepresentation event = consumerRealm.admin().getEvents().stream()
                .filter(e -> EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name().equals(e.getType()))
                .findFirst()
                .orElse(null);
        Assertions.assertNotNull(event, "The identity provider must have rejected the login");
        Assertions.assertEquals(getIdpAlias(), event.getDetails().get(Details.IDENTITY_PROVIDER));
        Assertions.assertEquals("User not re-authenticated by the target OpenID Provider", event.getDetails().get(Details.REASON));
    }

    static class PassMaxAgeConsumerRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return configureConsumerRealm(realm,
                    createOidcIdentityProvider()
                            .providerId(TestKeycloakOidcIdentityProviderFactory.ID)
                            .attribute(IdentityProviderModel.LOGIN_HINT, "false")
                            .attribute(IdentityProviderModel.PASS_MAX_AGE, "true")
                            // Legacy KcOidcBrokerConfigurationWithPassMaxAge removed the "prompt" attribute so the
                            // broker does not force an interactive login; without this the provider always shows its
                            // login page and the ignore-max-age error path is never exercised.
                            .attribute("prompt", null))
                    .eventsEnabled(true)
                    .enabledEventTypes(EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name());
        }
    }
}
