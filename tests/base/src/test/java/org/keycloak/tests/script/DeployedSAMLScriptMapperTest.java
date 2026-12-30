package org.keycloak.tests.script;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.protocol.AuthnRequestType;
import org.keycloak.dom.saml.v2.protocol.ResponseType;
import org.keycloak.protocol.saml.SamlConfigAttributes;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.protocol.saml.mappers.AttributeStatementHelper;
import org.keycloak.protocol.saml.mappers.ScriptBasedMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.saml.SAMLRequestParser;
import org.keycloak.saml.common.constants.JBossSAMLURIConstants;
import org.keycloak.saml.processing.api.saml.v2.request.SAML2Request;
import org.keycloak.saml.processing.core.saml.v2.common.SAMLDocumentHolder;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.saml.SamlClient;
import org.keycloak.tests.saml.SamlClientBuilder;
import org.keycloak.tests.utils.matchers.Matchers;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest(config = DeployedScriptsServerConfig.class)
public class DeployedSAMLScriptMapperTest {

    private static final String SAML_ASSERTION_CONSUMER_URL_EMPLOYEE_2 = "http://localhost:8080/employee2/";

    @InjectAdminClient
    Keycloak adminClient;

    @InjectCertificates
    ManagedCertificates certificates;

    @InjectRealm
    ManagedRealm realm;

    @InjectClient(config = Employee2ClientConfig.class)
    ManagedClient client;

    @InjectUser(config = BburkeUserConfig.class)
    ManagedUser bburkeUser;

    // ScriptBasedMapper still not available even if SCRIPTS feature is enabled
    @Test
    public void testScriptMapperNotAvailableThroughAdminRest() {
        assertFalse(adminClient.serverInfo().getInfo().getProtocolMapperTypes().get(SamlProtocol.LOGIN_PROTOCOL).stream()
                .anyMatch(
                        mapper -> ScriptBasedMapper.PROVIDER_ID.equals(mapper.getId())));

        // Doublecheck not possible to create mapper through admin REST
        ProtocolMapperRepresentation mapperRep = samlProtocolMapper(ScriptBasedMapper.PROVIDER_ID)
                .config(ProviderConfigProperty.SCRIPT_TYPE, "'hello_' + user.username")
                .build();

        try (Response response = client.admin().getProtocolMappers().createMapper(mapperRep)) {
            Assertions.assertEquals(404, response.getStatus());
        }
    }

    @Test
    public void testScriptMappingThroughServerDeploy() throws Exception {
        String mapperId = ApiUtil.getCreatedId(client.admin().getProtocolMappers()
                .createMapper(samlProtocolMapper("script-saml-mapper-a.js").build()));
        client.cleanup().add(c -> c.getProtocolMappers().delete(mapperId));

        assertLoginSuccessWithAttributeAvailable();
    }

    private static ProtocolMapperBuilder samlProtocolMapper(String protocolMapper) {
        return ProtocolMapperBuilder.create()
                .name(protocolMapper)
                .protocol(SamlProtocol.LOGIN_PROTOCOL)
                .protocolMapper(protocolMapper)
                .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAMEFORMAT, AttributeStatementHelper.BASIC)
                .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAME, "SCRIPT_ATTRIBUTE");
    }

    private void assertLoginSuccessWithAttributeAvailable() throws Exception {
        URI samlEndpoint = URI.create(realm.getBaseUrl() + "/protocol/" + SamlProtocol.LOGIN_PROTOCOL);
        AuthnRequestType loginRequest = SamlClient.createLoginRequestDocument(client.getClientId(), SAML_ASSERTION_CONSUMER_URL_EMPLOYEE_2, samlEndpoint);
        loginRequest.setProtocolBinding(SamlClient.Binding.POST.getBindingUri());

        SAMLDocumentHolder samlResponse = new SamlClientBuilder(certificates)
                .addStep((httpClient, currentURI, currentResponse, context) ->
                        SamlClient.Binding.POST.createSamlUnsignedRequest(samlEndpoint, null, SAML2Request.convert(loginRequest)))
                .login().user(bburkeUser.getUsername(), bburkeUser.getPassword()).build()
                .executeAndTransform(DeployedSAMLScriptMapperTest::extractSamlResponse);

        assertThat(samlResponse.getSamlObject(), Matchers.isSamlResponse(JBossSAMLURIConstants.STATUS_SUCCESS));

        String scriptAttrValue = ((ResponseType) samlResponse.getSamlObject()).getAssertions().stream()
                .flatMap(assertion -> assertion.getAssertion().getAttributeStatements().stream())
                .flatMap(statement -> statement.getAttributes().stream())
                .map(AttributeStatementType.ASTChoiceType::getAttribute)
                .filter(attribute -> "SCRIPT_ATTRIBUTE".equals(attribute.getName()))
                .map(attribute -> attribute.getAttributeValue().get(0).toString())
                .findFirst().orElseThrow(() -> new AssertionError("Attribute SCRIPT_ATTRIBUTE was not available in SAML assertion"));

        Assertions.assertEquals("hello_bburke", scriptAttrValue);
    }

    private static SAMLDocumentHolder extractSamlResponse(CloseableHttpResponse response) throws Exception {
        Assertions.assertEquals(200, response.getStatusLine().getStatusCode());
        String responsePage = EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
        String samlResponse = Jsoup.parse(responsePage).select("input[name=SAMLResponse]").val();
        return SAMLRequestParser.parseResponsePostBinding(samlResponse);
    }

    private static class Employee2ClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("http://localhost:8280/employee2/")
                    .protocol(SamlProtocol.LOGIN_PROTOCOL)
                    .redirectUris(SAML_ASSERTION_CONSUMER_URL_EMPLOYEE_2 + "*")
                    .attribute(SamlConfigAttributes.SAML_AUTHNSTATEMENT, "true")
                    .attribute(SamlConfigAttributes.SAML_CLIENT_SIGNATURE_ATTRIBUTE, "false");
        }
    }

    private static class BburkeUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("bburke").email("bburke@redhat.com").name("Bill", "Burke").password("password");
        }
    }
}
