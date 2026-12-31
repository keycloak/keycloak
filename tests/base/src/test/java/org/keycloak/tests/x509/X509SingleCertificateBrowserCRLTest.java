/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

import java.util.List;

import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel;
import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.IdentityMapperType;
import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.MappingSourceType;
import org.keycloak.events.Details;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.testframework.annotations.InjectHttpServer;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.tests.client.AbstractMutualTLSClientTest;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 *
 * @author rmartinc
 */
@KeycloakIntegrationTest
public class X509SingleCertificateBrowserCRLTest extends AbstractX509AuthenticationTest {

    // configure single certificate without CA cert
    @InjectCertificates(config = X509SingleCertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    @InjectHttpServer
    HttpServer httpServer;

    private CrlResponder crlResponder;

    @BeforeEach
    void clearCrlCache() {
        // The server caches CRLs by location for all realms. Without this, the server reuses a CRL that an earlier test
        // method or test class has loaded, and does not request it from the responder.
        managedRealm.admin().clearCrlCache();
    }

    @BeforeEach
    void startCrlResponder() {
        crlResponder = new CrlResponder(httpServer);
    }

    @AfterEach
    void stopCrlResponder() {
        crlResponder.close();
    }

    @Test
    public void loginSuccessWithSingleCertificateEmptyRevocationListFromHttp() {
        X509AuthenticatorConfigModel config =
                new X509AuthenticatorConfigModel()
                        .setCRLEnabled(true)
                        .setCRLRelativePath(crlResponder.getUrl(EMPTY_CRL_PATH))
                        .setConfirmationPageAllowed(true)
                        .setMappingSourceType(MappingSourceType.SUBJECTDN_EMAIL)
                        .setUserIdentityMapperType(IdentityMapperType.USERNAME_EMAIL)
                        .setCASubjectDN(List.of(AbstractMutualTLSClientTest.CA_CERTIFICATE_SUBJECT_DN));
        EventRepresentation event = x509BrowserLogin(config, x509User.getId(), x509User.getUsername(), x509User.getUsername());

        // The login also succeeds with the default certificate chain, so make sure that the single certificate was presented.
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, CLIENT_CA_CERTIFICATE_SERIAL_NUMBER);
        Assertions.assertEquals(1, crlResponder.getCounter(EMPTY_CRL_PATH));
    }
}
