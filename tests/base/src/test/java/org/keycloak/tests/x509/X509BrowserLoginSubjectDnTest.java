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
public class X509BrowserLoginSubjectDnTest extends AbstractX509AuthenticationTest {

    // Among the asserted values, only the serial number distinguishes the certificate of TEST_USER_SAN_KEYSTORE from the
    // certificate of TEST_USER_CERT_INTERMEDIARY_CA_KEYSTORE, which has the same subject and issuer.
    @InjectCertificates(config = X509SanCertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    private String setup(boolean canonicalDnEnabled) {
        String subjectDn = canonicalDnEnabled ?
            "1.2.840.113549.1.9.1=#1613746573742d75736572406c6f63616c686f7374,cn=test-user,ou=keycloak,o=red hat,l=boston,st=ma,c=us" :
            "EMAILADDRESS=test-user@localhost, CN=test-user, OU=Keycloak, O=Red Hat, L=Boston, ST=MA, C=US";

        UserRepresentation user = x509User.admin().toRepresentation();
        user.singleAttribute("x509_certificate_identity", subjectDn);
        x509User.admin().update(user);
        return subjectDn;
    }

    @Test
    public void loginAsUserFromCertSubjectDnCanonical() {
        String subjectDn = setup(true);
        EventRepresentation event = x509BrowserLogin(createLoginSubjectDNToCustomAttributeConfig(true), x509User.getId(), x509User.getUsername(), subjectDn);
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }

    @Test
    public void loginAsUserFromCertSubjectDnNonCanonical() {
        String subjectDn = setup(false);
        EventRepresentation event = x509BrowserLogin(createLoginSubjectDNToCustomAttributeConfig(false), x509User.getId(), x509User.getUsername(), subjectDn);
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }
}
