/*
 * Copyright 2019 Red Hat, Inc. and/or its affiliates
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

import org.keycloak.events.Details;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;

import org.junit.jupiter.api.Test;

/**
 * @author Sebastian Loesch
 * @date 02/14/2019
 */
@KeycloakIntegrationTest
public class X509BrowserLoginIssuerDnTest extends AbstractX509AuthenticationTest {

    // Among the asserted values, only the serial number distinguishes the certificate of TEST_USER_SAN_KEYSTORE from the
    // default client certificate, which has the same issuer.
    @InjectCertificates(config = X509SanCertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    private String setup(boolean canonicalDnEnabled) {
        String issuerDn = canonicalDnEnabled ?
            "1.2.840.113549.1.9.1=#1614636f6e74616374406b6579636c6f616b2e6f7267,cn=keycloak intermediate ca,ou=keycloak,o=red hat,st=ma,c=us" :
            "EMAILADDRESS=contact@keycloak.org, CN=Keycloak Intermediate CA, OU=Keycloak, O=Red Hat, ST=MA, C=US";

        UserRepresentation user = x509User.admin().toRepresentation();
        user.singleAttribute("x509_certificate_identity", issuerDn);
        x509User.admin().update(user);
        return issuerDn;
    }

    @Test
    public void loginAsUserFromCertIssuerDnCanonical() {
        String issuerDn = setup(true);
        EventRepresentation event = x509BrowserLogin(createLoginIssuerDNToCustomAttributeConfig(true), x509User.getId(), x509User.getUsername(), issuerDn);
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }

    @Test
    public void loginAsUserFromCertIssuerDnNonCanonical() {
        String issuerDn = setup(false);
        EventRepresentation event = x509BrowserLogin(createLoginIssuerDNToCustomAttributeConfig(false), x509User.getId(), x509User.getUsername(), issuerDn);
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }
}
