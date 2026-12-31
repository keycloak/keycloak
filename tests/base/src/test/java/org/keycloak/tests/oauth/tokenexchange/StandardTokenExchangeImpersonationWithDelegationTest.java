package org.keycloak.tests.oauth.tokenexchange;

import org.keycloak.common.Profile;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

/**
 * Runs the tests of {@link StandardTokenExchangeImpersonationTest} with the token exchange delegation feature enabled.
 */
@KeycloakIntegrationTest(config = StandardTokenExchangeImpersonationWithDelegationTest.DelegationEnabledServerConfig.class)
public class StandardTokenExchangeImpersonationWithDelegationTest extends StandardTokenExchangeImpersonationTest {

    public static class DelegationEnabledServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES, Profile.Feature.TOKEN_EXCHANGE_DELEGATION);
        }
    }
}
