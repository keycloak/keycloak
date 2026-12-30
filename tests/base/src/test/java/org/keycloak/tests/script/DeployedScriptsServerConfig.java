package org.keycloak.tests.script;

import org.keycloak.common.Profile;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

class DeployedScriptsServerConfig implements KeycloakServerConfig {

    @Override
    public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
        return config
                .features(Profile.Feature.SCRIPTS)
                .dependency("org.keycloak.tests", "keycloak-tests-custom-scripts");
    }
}
