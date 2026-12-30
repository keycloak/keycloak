package org.keycloak.tests.script;

import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.authentication.authenticators.browser.ScriptBasedAuthenticatorFactory;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.ScriptBasedOIDCProtocolMapper;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.protocol.saml.mappers.AttributeStatementHelper;
import org.keycloak.protocol.saml.mappers.ScriptBasedMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.ProtocolMapperTypeRepresentation;
import org.keycloak.representations.idm.authorization.PolicyProviderRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Script providers are deployed, but the scripts feature is disabled.
 */
@KeycloakIntegrationTest(config = ScriptsFeatureDisabledTest.ServerConfig.class)
public class ScriptsFeatureDisabledTest {

    @InjectAdminClient
    Keycloak adminClient;

    @InjectRealm
    ManagedRealm realm;

    @InjectClient(config = DefaultResourceServerConfig.class)
    ManagedClient client;

    @Test
    public void testScriptMapperNotAvailable() {
        List<String> mapperTypes = protocolMapperTypes(OIDCLoginProtocol.LOGIN_PROTOCOL);

        assertThat(mapperTypes, not(hasItem(ScriptBasedOIDCProtocolMapper.PROVIDER_ID)));
        assertThat(mapperTypes, not(hasItem(startsWith("script-"))));
    }

    @Test
    public void testSamlScriptMapperNotAvailableThroughAdminRest() {
        List<String> mapperTypes = protocolMapperTypes(SamlProtocol.LOGIN_PROTOCOL);

        assertThat(mapperTypes, not(hasItem(ScriptBasedMapper.PROVIDER_ID)));
        assertThat(mapperTypes, not(hasItem(startsWith("script-"))));

        // Doublecheck not possible to create mapper through admin REST
        assertCreateSamlMapperNotFound(ProtocolMapperBuilder.create()
                .protocolMapper(ScriptBasedMapper.PROVIDER_ID)
                .config(ProviderConfigProperty.SCRIPT_TYPE, "'hello_' + user.username"));
        assertCreateSamlMapperNotFound(ProtocolMapperBuilder.create()
                .protocolMapper("script-saml-mapper-a.js"));
    }

    @Test
    public void testScriptAuthenticatorNotAvailable() {
        List<String> authenticators = realm.admin().flows().getAuthenticatorProviders().stream()
                .map(provider -> (String) provider.get("id"))
                .toList();

        assertThat(authenticators, not(hasItem(ScriptBasedAuthenticatorFactory.PROVIDER_ID)));
        assertThat(authenticators, not(hasItem(startsWith("script-"))));
    }

    @Test
    public void testScriptPolicyNotAvailable() {
        List<String> policyTypes = client.admin().authorization().policies().policyProviders().stream()
                .map(PolicyProviderRepresentation::getType)
                .toList();

        assertThat(policyTypes, not(hasItem("js")));
        assertThat(policyTypes, not(hasItem(startsWith("script-"))));
    }

    private List<String> protocolMapperTypes(String protocol) {
        return adminClient.serverInfo().getInfo().getProtocolMapperTypes().get(protocol).stream()
                .map(ProtocolMapperTypeRepresentation::getId)
                .toList();
    }

    private void assertCreateSamlMapperNotFound(ProtocolMapperBuilder mapper) {
        ProtocolMapperRepresentation mapperRep = mapper
                .name("script-mapper")
                .protocol(SamlProtocol.LOGIN_PROTOCOL)
                .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAMEFORMAT, AttributeStatementHelper.BASIC)
                .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAME, "SCRIPT_ATTRIBUTE")
                .build();

        try (Response response = client.admin().getProtocolMappers().createMapper(mapperRep)) {
            assertEquals(404, response.getStatus());
        }
    }

    static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.dependency("org.keycloak.tests", "keycloak-tests-custom-scripts");
        }
    }
}
