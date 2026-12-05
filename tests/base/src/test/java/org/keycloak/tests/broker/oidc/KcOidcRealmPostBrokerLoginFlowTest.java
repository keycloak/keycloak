package org.keycloak.tests.broker.oidc;

import java.util.Calendar;
import java.util.Map;

import org.keycloak.admin.client.resource.AuthenticationManagementResource;
import org.keycloak.authentication.authenticators.access.AllowAccessAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.OTPFormAuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.utils.TimeBasedOTP;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.AuthenticationFlowRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginConfigTotpPage;
import org.keycloak.testframework.ui.page.LoginTotpPage;
import org.keycloak.tests.broker.AbstractKcOidcBrokerTest;
import org.keycloak.testsuite.util.AccountHelper;

import org.junit.jupiter.api.Test;

import static org.keycloak.models.utils.TimeBasedOTP.DEFAULT_INTERVAL_SECONDS;

import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class KcOidcRealmPostBrokerLoginFlowTest extends AbstractKcOidcBrokerTest {

    private final TimeBasedOTP totp = new TimeBasedOTP();

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectPage
    LoginConfigTotpPage loginConfigTotpPage;

    @InjectPage
    LoginTotpPage loginTotpPage;

    @Test
    public void testRealmPostBrokerLoginFlowRunsOnEveryBrokerLogin() {
        disableUpdateProfileOnFirstLogin();
        bindRealmPostBrokerLoginFlowWithOtp();

        logInAsUserInIDP();

        loginConfigTotpPage.assertCurrent();
        String totpSecret = loginConfigTotpPage.getTotpSecret();
        loginConfigTotpPage.configure(totp.generateTOTP(totpSecret));

        assertTrue(oauth.parseLoginResponse().isSuccess());
        AccountHelper.logout(consumerRealm.admin(), getUserLogin());
        AccountHelper.logout(providerRealm.admin(), getUserLogin());

        // The OTP code used to configure the credential cannot be reused
        timeOffSet.set(DEFAULT_INTERVAL_SECONDS);
        Calendar calendar = Calendar.getInstance();
        calendar.add(Calendar.SECOND, DEFAULT_INTERVAL_SECONDS);
        totp.setCalendar(calendar);

        logInAsUserInIDP();

        loginTotpPage.assertCurrent();
        loginTotpPage.login(totp.generateTOTP(totpSecret));

        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void testIdentityProviderPostBrokerLoginFlowOverridesRealmFlow() {
        disableUpdateProfileOnFirstLogin();
        bindRealmPostBrokerLoginFlowWithOtp();
        addPostBrokerLoginFlow("allow access post-broker", AllowAccessAuthenticatorFactory.PROVIDER_ID);
        consumerRealm.updateIdentityProvider(IDP_OIDC_ALIAS, identityProvider -> identityProvider.setPostBrokerLoginFlowAlias("allow access post-broker"));

        logInAsUserInIDP();

        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    private void bindRealmPostBrokerLoginFlowWithOtp() {
        addPostBrokerLoginFlow("realm post-broker", OTPFormAuthenticatorFactory.PROVIDER_ID);
        RealmRepresentation realm = consumerRealm.admin().toRepresentation();
        realm.setPostBrokerLoginFlow("realm post-broker");
        consumerRealm.admin().update(realm);
    }

    private void addPostBrokerLoginFlow(String alias, String authenticator) {
        AuthenticationManagementResource flows = consumerRealm.admin().flows();

        AuthenticationFlowRepresentation flow = new AuthenticationFlowRepresentation();
        flow.setAlias(alias);
        flow.setProviderId("basic-flow");
        flow.setTopLevel(true);
        flow.setBuiltIn(false);
        flows.createFlow(flow).close();

        flows.addExecution(alias, Map.of("provider", authenticator));
        AuthenticationExecutionInfoRepresentation execution = flows.getExecutions(alias).get(0);
        execution.setRequirement(AuthenticationExecutionModel.Requirement.REQUIRED.name());
        flows.updateExecutions(alias, execution);
    }
}
