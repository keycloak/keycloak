/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.tests.x509;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel;
import org.keycloak.events.Details;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.AuthenticatorConfigRepresentation;
import org.keycloak.testframework.annotations.InjectHttpServer;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.conditions.DisabledForServers;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.tests.client.AbstractMutualTLSClientTest;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.IdentityMapperType.USERNAME_EMAIL;
import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.MappingSourceType.SUBJECTDN_EMAIL;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest
public class X509BrowserCRLTest extends AbstractX509AuthenticationTest {

    @InjectCertificates(config = X509CertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    @InjectHttpServer
    HttpServer httpServer;

    private CrlResponder crlResponder;

    private CrlResponder distributionPoints;

    private Path crlInConfigDirectory;

    @BeforeEach
    void clearCrlCache() {
        // The server caches CRLs by location for all realms. Without this, the server reuses a CRL that an earlier test
        // method or test class has loaded, and does not request it from the responder or read it from the file.
        managedRealm.admin().clearCrlCache();
    }

    @BeforeEach
    void startCrlResponder() {
        crlResponder = new CrlResponder(httpServer);
    }

    @AfterEach
    void stopCrlResponder() {
        crlResponder.close();
        if (distributionPoints != null) {
            distributionPoints.close();
        }
    }

    @AfterEach
    void deleteCrlFromConfigDirectory() throws IOException {
        if (crlInConfigDirectory != null) {
            Files.deleteIfExists(crlInConfigDirectory);
        }
    }

    @Test
    // Not possible to test file CRL on the embedded server, which has no jboss config dir, nor on the remote server, whose
    // config dir the test cannot write to
    @DisabledForServers({"embedded", "remote"})
    public void loginSuccessWithEmptyRevocationListFromFile() throws Exception {
        copyCrlToConfigDirectory(EMPTY_CRL_PATH);

        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(EMPTY_CRL_PATH)
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());
    }

    @Test
    // Not possible to test file CRL on the embedded server, which has no jboss config dir, nor on the remote server, whose
    // config dir the test cannot write to
    @DisabledForServers({"embedded", "remote"})
    public void loginFailureWithEmptyRevocationListFromFileButExpired() throws Exception {
        copyCrlToConfigDirectory(EMPTY_EXPIRED_CRL_PATH);

        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(EMPTY_EXPIRED_CRL_PATH)
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        assertLoginFailedDueRevokedCertificate();
    }

    @Test
    // Not possible to test file CRL on the embedded server, which has no jboss config dir, nor on the remote server, whose
    // config dir the test cannot write to
    @DisabledForServers({"embedded", "remote"})
    public void loginFailedWithIntermediateRevocationListFromFile() throws Exception {
        copyCrlToConfigDirectory(INTERMEDIATE_CA_CRL_PATH);

        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(INTERMEDIATE_CA_CRL_PATH)
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        assertLoginFailedDueRevokedCertificate();
    }


    @Test
    public void loginSuccessWithEmptyRevocationListFromHttp() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(EMPTY_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());

        Assertions.assertEquals(1, crlResponder.getCounter(EMPTY_CRL_PATH));
    }

    @Test
    public void loginFailureWithEmptyRevocationListFromHttpButExpired() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(EMPTY_EXPIRED_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        assertLoginFailedDueRevokedCertificate();

        Assertions.assertEquals(1, crlResponder.getCounter(EMPTY_EXPIRED_CRL_PATH));
    }

    @Test
    public void loginTestCRLCaching() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCRLRelativePath(crlResponder.getUrl("cached-crl"))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        // change CRL to the empty but expired, it should login OK
        crlResponder.addHandler("cached-crl", EMPTY_EXPIRED_CRL_PATH);
        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());
        x509User.admin().logout();
        Assertions.assertEquals(1, crlResponder.getCounter("cached-crl"));

        // change the CRL to the new one but it is cached the min time
        crlResponder.setCrlForHandler("cached-crl", INTERMEDIATE_CA_CRL_PATH);
        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());
        x509User.admin().logout();
        Assertions.assertEquals(1, crlResponder.getCounter("cached-crl"));

        // wait the min time and it should be refreshed now and fail
        timeOffSet.set(10);
        assertLoginFailedDueRevokedCertificate();
        x509User.admin().logout();
        Assertions.assertEquals(2, crlResponder.getCounter("cached-crl"));

        // now it's cached until next update 50 years
        timeOffSet.set(3600);
        assertLoginFailedDueRevokedCertificate();
        x509User.admin().logout();
        Assertions.assertEquals(2, crlResponder.getCounter("cached-crl"));

        // clear the cache
        managedRealm.admin().clearCrlCache();
        assertLoginFailedDueRevokedCertificate();
        x509User.admin().logout();
        Assertions.assertEquals(3, crlResponder.getCounter("cached-crl"));
    }

    @Test
    public void loginFailedWithIntermediateRevocationListFromHttp() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(INTERMEDIATE_CA_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        assertLoginFailedDueRevokedCertificate();

        Assertions.assertEquals(1, crlResponder.getCounter(INTERMEDIATE_CA_CRL_PATH));
    }


    @Test
    public void loginFailedWithInvalidSignatureCRL() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(INTERMEDIATE_CA_INVALID_SIGNATURE_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        // Verify there is an error message. The server rejects the CRL as not refreshed before it checks the invalid signature
        assertLoginFailedWithExpectedX509Error("Certificate validation's failed. Certificate revoked or incorrect.");

        Assertions.assertEquals(1, crlResponder.getCounter(INTERMEDIATE_CA_INVALID_SIGNATURE_CRL_PATH));
    }


    @Test
    public void loginSuccessWithCRLSignedWithIntermediateCA3FromTruststore() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(false)
                        .setCRLRelativePath(crlResponder.getUrl(INTERMEDIATE_CA_3_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        // Verify the login succeeds with a CRL of an issuer that is not in the certificate chain but in the truststore
        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());

        Assertions.assertEquals(1, crlResponder.getCounter(INTERMEDIATE_CA_3_CRL_PATH));
    }


    @Test
    public void loginWithMultipleRevocationLists() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLRelativePath(crlResponder.getUrl(EMPTY_CRL_PATH) + Constants.CFG_DELIMITER + crlResponder.getUrl(INTERMEDIATE_CA_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        assertLoginFailedDueRevokedCertificate();

        Assertions.assertEquals(1, crlResponder.getCounter(EMPTY_CRL_PATH));
        Assertions.assertEquals(1, crlResponder.getCounter(INTERMEDIATE_CA_CRL_PATH));
    }

    @Test
    public void loginWithMultipleRevocationListsUsingInvalidCert() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(false)
                        .setCRLRelativePath(crlResponder.getUrl(INVALID_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());

        Assertions.assertEquals(1, crlResponder.getCounter(INVALID_CRL_PATH));
    }

    @Test
    public void loginFailedWithRevocationListFromDistributionPoints() throws IOException {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCrlAbortIfNonUpdated(true)
                        .setCRLDistributionPointEnabled(true)
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        AuthenticatorConfigRepresentation cfg = newConfig("x509-browser-config", config.getConfig());
        String cfgId = createConfig(browserExecution.getId(), cfg);
        Assertions.assertNotNull(cfgId);

        distributionPoints = CrlResponder.startAtDistributionPoints();

        assertLoginFailedDueRevokedCertificate();

        Assertions.assertEquals(1, distributionPoints.getCounter(EMPTY_CRL_PATH));
        Assertions.assertEquals(1, distributionPoints.getCounter(INTERMEDIATE_CA_CRL_PATH));
    }

    private void copyCrlToConfigDirectory(String crlFileName) throws Exception {
        Path source = Paths.get(getClass().getResource(crlFileName).toURI());
        crlInConfigDirectory = Paths.get(runOnServer.fetchString(CrlFileLoaderProbe.configDir()), crlFileName);
        Files.copy(source, crlInConfigDirectory, StandardCopyOption.REPLACE_EXISTING);
    }

    private void assertLoginFailedDueRevokedCertificate() {
        assertLoginFailedWithExpectedX509Error("Certificate validation's failed. Certificate revoked or incorrect.");
    }

    private void assertLoginFailedWithExpectedX509Error(String expectedError) {
        oauth.openLoginForm();
        loginPage.assertCurrent();

        // Verify there is an error message
        Assertions.assertTrue(loginPage.getErrorMessage().isPresent());

        assertThat(loginPage.getErrorMessage().get(), containsString(expectedError));

        // Continue with form based login
        loginPage.fillLogin(x509User.getUsername(), x509User.getPassword());
        loginPage.submit();

        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());

        EventAssertion.expectLoginSuccess(events.poll())
                .userId(x509User.getId())
                .details(Details.USERNAME, x509User.getUsername());
    }
}
