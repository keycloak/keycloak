/*
 * Copyright 2018 Red Hat, Inc. and/or its affiliates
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
 * @author <a href="mailto:brat000012001@gmail.com">Peter Nalyvayko</a>
 * @version $Revision: 1 $
 * @date 8/12/2016
 */
@KeycloakIntegrationTest
public class X509BrowserLoginSubjectAltNameTest extends AbstractX509AuthenticationTest {

    @InjectCertificates(config = X509SanCertificatesEnabled.class)
    ManagedCertificates managedCertificates;

    @Test
    public void loginAsUserFromCertSANEmail() {
        // X509UserConfig sets alternative_email and upn as well. The user of the first test method of a class is created
        // before unmanaged attributes are enabled and therefore does not have them.
        UserRepresentation user = x509User.admin().toRepresentation();
        user.singleAttribute("alternative_email", "test-user-altmail@localhost");
        x509User.admin().update(user);

        EventRepresentation event = x509BrowserLogin(createLoginSubjectAltNameEmail2UserAttributeConfig(), x509User.getId(), x509User.getUsername(), "test-user-altmail@localhost");
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }

    @Test
    public void loginAsUserFromCertSANUpn() {
        UserRepresentation user = x509User.admin().toRepresentation();
        user.singleAttribute("upn", "test_upn_name@localhost");
        x509User.admin().update(user);

        EventRepresentation event = x509BrowserLogin(createLoginSubjectAltNameOtherName2UserAttributeConfig(), x509User.getId(), x509User.getUsername(), "test_upn_name@localhost");
        EventAssertion.assertSuccess(event).details(Details.X509_CERTIFICATE_SERIAL_NUMBER, TEST_USER_SAN_CERTIFICATE_SERIAL_NUMBER);
    }
}
