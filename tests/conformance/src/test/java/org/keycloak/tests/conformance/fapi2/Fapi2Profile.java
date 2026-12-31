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

import java.util.Map;

import org.keycloak.authentication.authenticators.client.JWTClientAuthenticator;
import org.keycloak.authentication.authenticators.client.X509ClientAuthenticator;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;

/**
 * The FAPI 2.0 Security Profile conformance profiles OAuth SIG runs against Keycloak
 * (https://github.com/keycloak/keycloak-oauth-sig#fapi-20-security-profile-final), each a variant of the suite's
 * plans with the plain FAPI profile. CI runs each as its own test suite.
 */
public enum Fapi2Profile {

    MTLS_MTLS("FAPI2SP MTLS + MTLS", ClientAuth.MTLS, SenderConstrain.MTLS, false),
    PRIVATE_KEY_MTLS("FAPI2SP private key + MTLS", ClientAuth.PRIVATE_KEY_JWT, SenderConstrain.MTLS, false),
    OPENID_CONNECT("FAPI2SP OpenID Connect", ClientAuth.MTLS, SenderConstrain.MTLS, true),
    MTLS_DPOP("FAPI2SP MTLS + DPoP", ClientAuth.MTLS, SenderConstrain.DPOP, false),
    PRIVATE_KEY_DPOP("FAPI2SP private key + DPoP", ClientAuth.PRIVATE_KEY_JWT, SenderConstrain.DPOP, false),
    OPENID_CONNECT_DPOP("FAPI2SP OpenID Connect (DPoP)", ClientAuth.MTLS, SenderConstrain.DPOP, true);

    private final String displayName;
    private final ClientAuth clientAuth;
    private final SenderConstrain senderConstrain;
    private final boolean openId;

    Fapi2Profile(String displayName, ClientAuth clientAuth, SenderConstrain senderConstrain, boolean openId) {
        this.displayName = displayName;
        this.clientAuth = clientAuth;
        this.senderConstrain = senderConstrain;
        this.openId = openId;
    }

    public String displayName() {
        return displayName;
    }

    public ClientAuth clientAuth() {
        return clientAuth;
    }

    public SenderConstrain senderConstrain() {
        return senderConstrain;
    }

    public Map<String, String> planVariant() {
        return Map.of(
                "fapi_profile", "plain_fapi",
                "client_auth_type", clientAuth.variant,
                "sender_constrain", senderConstrain.variant,
                "openid", openId ? "openid_connect" : "plain_oauth");
    }

    // The plain OAuth profiles do not request the openid scope, so they get no ID token
    public String scope() {
        return openId ? "openid profile" : "profile";
    }

    public String clientId() {
        return Fapi2RealmUtil.clientId(clientAuth, senderConstrain, false);
    }

    public String client2Id() {
        return Fapi2RealmUtil.clientId(clientAuth, senderConstrain, true);
    }

    public enum ClientAuth {
        MTLS("mtls", X509ClientAuthenticator.PROVIDER_ID),
        PRIVATE_KEY_JWT("private_key_jwt", JWTClientAuthenticator.PROVIDER_ID);

        private final String variant;
        private final String authenticator;

        ClientAuth(String variant, String authenticator) {
            this.variant = variant;
            this.authenticator = authenticator;
        }

        public String variant() {
            return variant;
        }

        public String authenticator() {
            return authenticator;
        }
    }

    public enum SenderConstrain {
        MTLS("mtls", OIDCConfigAttributes.USE_MTLS_HOK_TOKEN),
        DPOP("dpop", OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS);

        private final String variant;
        // The client attribute binding the access tokens, which also selects the client policy enforcing the profile
        private final String bindingAttribute;

        SenderConstrain(String variant, String bindingAttribute) {
            this.variant = variant;
            this.bindingAttribute = bindingAttribute;
        }

        public String variant() {
            return variant;
        }

        public String bindingAttribute() {
            return bindingAttribute;
        }
    }
}
