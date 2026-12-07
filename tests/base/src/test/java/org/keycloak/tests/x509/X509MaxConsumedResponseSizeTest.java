package org.keycloak.tests.x509;

import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel;
import org.keycloak.representations.idm.AuthenticatorConfigRepresentation;
import org.keycloak.testframework.annotations.InjectHttpServer;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.client.AbstractMutualTLSClientTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import com.sun.net.httpserver.HttpServer;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.IdentityMapperType.USERNAME_EMAIL;
import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.MappingSourceType.SUBJECTDN_EMAIL;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 *
 * @author rmartinc
 */
// set max consumed size to only 10 bytes, so any ocsp or crl access should fail
@KeycloakIntegrationTest(config = X509MaxConsumedResponseSizeTest.MaxConsumedResponseSizeServerConfig.class)
public class X509MaxConsumedResponseSizeTest extends AbstractX509AuthenticationTest {

    @InjectCertificates(config = X509CertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    @InjectHttpServer
    HttpServer httpServer;

    private CrlResponder crlResponder;

    private OcspResponder ocspResponder;

    @Test
    public void loginFailedWithEmptyRevocationListFromHttp() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(EMPTY_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        oauth.openLoginForm();
        loginPage.assertCurrent();

        // Verify there is an error message
        Assertions.assertTrue(loginPage.getErrorMessage().isPresent());

        assertThat(loginPage.getErrorMessage().get(), containsString("Certificate validation's failed. Certificate revoked or incorrect."));

        // Any failure to load the CRL shows the same error, so make sure that the CRL responder served the CRL.
        assertEquals(1, crlResponder.getCounter(EMPTY_CRL_PATH));
    }

    @Test
    public void loginFailedClientCertSignedByIntermediateCA() throws Exception {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setOCSPEnabled(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setOCSPResponder(ocspResponder.getUrl())
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-directgrant-config", config.getConfig());
        String cfgId = createConfig(directGrantExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        try (CloseableHttpClient client = newCloseableHttpClient(managedCertificates, TEST_USER_CERT_INTERMEDIARY_CA_KEYSTORE)) {
            oauth.httpClient().set(client);
            AccessTokenResponse response = oauth.doPasswordGrantRequest("", "");

            assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatusCode());
            assertEquals("invalid_request", response.getError());

            // the OCSP response exceeds the configured 10-byte limit, so the revocation check fails
            assertThat(response.getErrorDescription(), is("OCSP check failed"));

            // Any failure to get an OCSP response returns the same error, so make sure that the OCSP responder was asked.
            assertEquals(1, ocspResponder.getRequestCount());
        } finally {
            oauth.httpClient().reset();
        }
    }

    @BeforeEach
    void startCrlResponder() {
        crlResponder = new CrlResponder(httpServer);
    }

    @AfterEach
    void stopCrlResponder() {
        crlResponder.close();
    }

    @BeforeEach
    void startOCSPResponder() throws Exception {
        ocspResponder = new OcspResponder(httpServer, OcspHandler.OCSP_RESPONDER_CERT_PATH, OcspHandler.OCSP_RESPONDER_KEYPAIR_PATH);
    }

    @AfterEach
    void stopOCSPResponder() {
        ocspResponder.close();
    }

    static class MaxConsumedResponseSizeServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.spiOption("connections-http-client", "default", "max-consumed-response-size", "10");
        }
    }
}
