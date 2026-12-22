package org.keycloak.tests.actions;

import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.common.BasicRealmWithUserConfig;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class AppInitiatedActionParameterTest {

    @InjectRealm(config = BasicRealmWithUserConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @AfterEach
    public void logout() {
        AccountHelper.logout(realm.admin(), BasicRealmWithUserConfig.USERNAME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"idp_link:", "idp_link::", ":", "::"})
    public void emptyParameterReturnsErrorStatus(String kcAction) {
        AuthorizationEndpointResponse response = oauth.loginForm().kcAction(kcAction).doLogin(BasicRealmWithUserConfig.USERNAME, BasicRealmWithUserConfig.PASSWORD);

        assertTrue(response.isSuccess());
        assertEquals("error", response.getKcActionStatus());
    }

}
