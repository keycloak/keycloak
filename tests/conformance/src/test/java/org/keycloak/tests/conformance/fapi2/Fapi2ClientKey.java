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

import org.keycloak.tests.conformance.ConformanceSigningKey;

import static org.keycloak.tests.conformance.fapi2.Fapi2RealmUtil.REALM;

/**
 * The keys of the two clients of a FAPI 2.0 profile, generated at runtime so no private key material is committed to
 * the repository. Each signs the client assertions for private_key_jwt client authentication, and its CA issued
 * certificate is the TLS client certificate for MTLS client authentication and certificate bound access tokens. The
 * conformance suite holds the private keys, while Keycloak registers only the public JWKS and the certificate subjects
 * on each client and trusts the CAs.
 */
public final class Fapi2ClientKey {

    // Two independent keys, one per conformance client, as the suite asserts the clients use different keys
    private static final ConformanceSigningKey KEY = ConformanceSigningKey.generate(
            REALM, "fapi_client_signing_key", "FAPI Conformance Client", null);
    private static final ConformanceSigningKey KEY2 = ConformanceSigningKey.generate(
            REALM, "fapi_client2_signing_key", "FAPI Conformance Client 2", null);

    private Fapi2ClientKey() {
    }

    public static ConformanceSigningKey key() {
        return KEY;
    }

    public static ConformanceSigningKey key2() {
        return KEY2;
    }
}
