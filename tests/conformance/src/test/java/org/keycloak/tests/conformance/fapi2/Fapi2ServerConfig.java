/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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


package org.keycloak.tests.conformance.fapi2;

import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.conformance.ConformanceServerConfig;

/**
 * The shared OpenID provider configuration with mutual TLS for the FAPI 2.0 profiles authenticating clients or binding
 * access tokens with TLS client certificates. The suite reaches Keycloak through the Testcontainers host tunnel, which
 * forwards the TLS connection as is, so Keycloak reads the client certificate from the TLS session. It requests a
 * certificate on every connection but does not require one, and trusts the CAs of the clients' certificates.
 */
public class Fapi2ServerConfig extends ConformanceServerConfig {

    @Override
    public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
        return super.configure(config).option("https-client-auth", "request");
    }

    @Override
    protected String trustedCertificatesPem() {
        return super.trustedCertificatesPem()
                + Fapi2ClientKey.key().caCertificatePem() + "\n"
                + Fapi2ClientKey.key2().caCertificatePem() + "\n";
    }
}
