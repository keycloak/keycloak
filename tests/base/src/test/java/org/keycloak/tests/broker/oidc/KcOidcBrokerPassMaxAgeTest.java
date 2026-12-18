package org.keycloak.tests.broker.oidc;

import java.util.Map;

import org.keycloak.models.Constants;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.RequiredActionConfigRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.DeleteCredentialPage;
import org.keycloak.testframework.ui.page.ErrorPage;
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

    @InjectPage
    ErrorPage errorPage;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectPage
    DeleteCredentialPage deleteCredentialPage;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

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
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idpRep);

        timeOffSet.set(2);

        oauth.loginForm().maxAge(1).open();

        loginPage.assertCurrent();
        Assertions.assertTrue(webDriver.getCurrentUrl().contains("/realms/" + CONSUMER_REALM + "/protocol/openid-connect/auth"),
                "Driver should be on the consumer realm page right now");

        logInWithBroker();

        errorPage.assertCurrent();
        Assertions.assertEquals("Unexpected error when authenticating with identity provider",
                errorPage.getError());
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
    void deleteCredentialRetryRequiresFreshBrokerAuthentication() {
        RequiredActionConfigRepresentation actionConfig = new RequiredActionConfigRepresentation();
        actionConfig.setConfig(Map.of(Constants.MAX_AUTH_AGE_KEY, "30"));
        consumerRealm.admin().flows().updateRequiredActionConfig("delete_credential", actionConfig);

        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        idp.getConfig().put(IdentityProviderModel.PASS_MAX_AGE, "false");
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);

        logInAsUserInIDP();
        updateAccountInformation();
        UserRepresentation user = AccountHelper.getUserRepresentation(consumerRealm.admin(), getUserLogin());
        String userId = user.getId();
        String realmName = consumerRealm.getName();
        String credentialId = runOnServer.fetchString(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            UserModel account = session.users().getUserById(realm, userId);
            return account.credentialManager()
                    .createStoredCredential(OTPCredentialModel.createFromPolicy(realm, "test-delete-credential-secret"))
                    .getId();
        });

        oauth.loginForm().kcAction("delete_credential:" + credentialId).open();
        deleteCredentialPage.assertCurrent();
        timeOffSet.set(35);
        deleteCredentialPage.confirm();

        loginPage.assertCurrent();
        Assertions.assertTrue(consumerRealm.admin().users().get(userId).credentials().stream()
                .anyMatch(credential -> credentialId.equals(credential.getId())));

        // Restarting the flow must not drop the requirement to re-authenticate at the identity provider
        webDriver.open(webDriver.getCurrentUrl().replaceFirst("/login-actions/[^/?]+", "/login-actions/restart") + "&skip_logout=true");
        loginPage.assertCurrent();

        logInWithBroker();
        loginPage.assertCurrent();
        Assertions.assertTrue(webDriver.getCurrentUrl().contains("/realms/" + PROVIDER_REALM + "/"));
        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        deleteCredentialPage.assertCurrent();
        deleteCredentialPage.confirm();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
        Assertions.assertTrue(consumerRealm.admin().users().get(userId).credentials().stream()
                .noneMatch(credential -> credentialId.equals(credential.getId())));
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
                            .attribute("prompt", null));
        }
    }
}
