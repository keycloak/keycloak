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

import java.util.ArrayList;
import java.util.List;

import org.keycloak.authentication.authenticators.client.X509ClientAuthenticator;
import org.keycloak.crypto.Algorithm;
import org.keycloak.models.ParConfig;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.testframework.conformance.ConformanceResourceServer;
import org.keycloak.testframework.conformance.OpenIdConformanceServer;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.tests.conformance.ConformanceRealmUtil;
import org.keycloak.tests.conformance.ConformanceSigningKey;
import org.keycloak.tests.conformance.fapi2.Fapi2Profile.ClientAuth;
import org.keycloak.tests.conformance.fapi2.Fapi2Profile.SenderConstrain;

/**
 * Shared building blocks for the FAPI 2.0 conformance realms. A realm registers the two confidential clients of every
 * client authentication and sender constraining combination of the {@link Fapi2Profile}s, so the profiles share it.
 * Client policies enforce Keycloak's built-in FAPI 2.0 client profile for the client's sender constraining method:
 * {@code fapi-2-security-profile} on the clients binding their access tokens to their TLS client certificate and
 * {@code fapi-2-dpop-security-profile} on those binding them to DPoP proofs.
 *
 * The client profiles auto-configure some client settings (PKCE, the token binding, consent) only when a client is
 * registered or updated, which does not happen on realm import, so the clients set these explicitly. Consent stays
 * disabled so the login flow needs no extra browser step; the user-rejects-authentication module enables it.
 *
 * A realm also registers the client as which the {@link ConformanceResourceServer} introspects the access tokens,
 * which the clients therefore have in the audience of their access tokens.
 */
public final class Fapi2RealmUtil {

    public static final String REALM = "fapi";
    public static final String USER = "john";
    public static final String PASSWORD = "password";
    public static final String CONFORMANCE_CALLBACK = OpenIdConformanceServer.INTERNAL_BASE_URI + "/test/a/keycloak/callback";
    public static final String FAPI2_SECURITY_PROFILE = "fapi-2-security-profile";
    public static final String FAPI2_DPOP_SECURITY_PROFILE = "fapi-2-dpop-security-profile";

    private Fapi2RealmUtil() {
    }

    public static String clientId(ClientAuth clientAuth, SenderConstrain senderConstrain, boolean second) {
        return "fapi-" + clientAuth.variant().replace('_', '-') + "-" + senderConstrain.variant() + (second ? "-2" : "");
    }

    /**
     * Configures a FAPI 2.0 Security Profile conformance realm with the given name.
     */
    public static RealmBuilder applyCommon(RealmBuilder realm, String name) {
        List<ClientBuilder> clients = new ArrayList<>();
        clients.add(resourceServerClient());
        for (ClientAuth clientAuth : ClientAuth.values()) {
            for (SenderConstrain senderConstrain : SenderConstrain.values()) {
                clients.add(fapiClient(clientAuth, senderConstrain, false, Fapi2ClientKey.key()));
                clients.add(fapiClient(clientAuth, senderConstrain, true, Fapi2ClientKey.key2()));
            }
        }
        return realm.name(name)
                .eventsEnabled(true)
                .eventsListeners("jboss-logging")
                // FAPI 2.0 only permits PS256, ES256 and EdDSA, so the realm signs tokens with ES256
                .defaultSignatureAlgorithm(Algorithm.ES256)
                // The expired authorization code tests wait 62 seconds, just past Keycloak's default code lifespan of
                // 60 seconds, so a backward correction of the system clock during the wait made them fail
                // intermittently. A shorter lifespan leaves a margin.
                .accessCodeLifespan(30)
                .users(UserBuilder.create()
                        .username(USER)
                        .enabled(true)
                        .email("john@example.test")
                        .emailVerified(true)
                        .firstName("John")
                        .lastName("Doe")
                        .password(PASSWORD))
                .clients(clients.toArray(ClientBuilder[]::new))
                .clientPolicy(ConformanceRealmUtil.clientPolicy("fapi-2-mtls-bound",
                        SenderConstrain.MTLS.bindingAttribute(), "true", FAPI2_SECURITY_PROFILE))
                .clientPolicy(ConformanceRealmUtil.clientPolicy("fapi-2-dpop-bound",
                        SenderConstrain.DPOP.bindingAttribute(), "true", FAPI2_DPOP_SECURITY_PROFILE))
                .update(ConformanceRealmUtil::applyEs256SigningKey);
    }

    private static ClientBuilder fapiClient(ClientAuth clientAuth, SenderConstrain senderConstrain, boolean second,
            ConformanceSigningKey key) {
        return ClientBuilder.create(clientId(clientAuth, senderConstrain, second))
                .serviceAccountsEnabled(false)
                .directAccessGrantsEnabled(false)
                .consentRequired(false)
                .authenticatorType(clientAuth.authenticator())
                // The public JWKS for private_key_jwt, and the certificate subjects for MTLS client authentication
                .attribute(OIDCConfigAttributes.USE_JWKS_STRING, "true")
                .attribute(OIDCConfigAttributes.JWKS_STRING, key.publicJwks().toString())
                .attribute(X509ClientAuthenticator.ATTR_SUBJECT_DN, key.subjectDn())
                .attribute(X509ClientAuthenticator.ATTR_CA_SUBJECT_DN, key.caSubjectDn())
                .attribute(OIDCConfigAttributes.TOKEN_ENDPOINT_AUTH_SIGNING_ALG, Algorithm.ES256)
                .attribute(OIDCConfigAttributes.REQUEST_OBJECT_SIGNATURE_ALG, Algorithm.ES256)
                .attribute(OIDCConfigAttributes.ID_TOKEN_SIGNED_RESPONSE_ALG, Algorithm.ES256)
                .attribute(OIDCConfigAttributes.PKCE_CODE_CHALLENGE_METHOD, "S256")
                .attribute(senderConstrain.bindingAttribute(), "true")
                .attribute(ParConfig.REQUIRE_PUSHED_AUTHORIZATION_REQUESTS, "true")
                // The suite warns about Keycloak's typ and sid claims and the unrequested email claims in the ID token
                .protocolMappers(ConformanceRealmUtil.idTokenScriptMapper("conformance test adjustment of the id token",
                        "conformance-adjustment-fapi-id-token.js"),
                        ConformanceRealmUtil.accessTokenAudienceMapper(ConformanceResourceServer.CLIENT_ID))
                .redirectUris(CONFORMANCE_CALLBACK + (second ? "*" : ""))
                .webOrigins(OpenIdConformanceServer.INTERNAL_BASE_URI.toString());
    }

    // The client the conformance resource server authenticates as at the token introspection endpoint
    private static ClientBuilder resourceServerClient() {
        return ClientBuilder.create(ConformanceResourceServer.CLIENT_ID)
                .secret(ConformanceResourceServer.CLIENT_SECRET)
                .bearerOnly(true);
    }
}
