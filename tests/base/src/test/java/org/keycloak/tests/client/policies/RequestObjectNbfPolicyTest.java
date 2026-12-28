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
package org.keycloak.tests.client.policies;

import java.security.KeyPair;
import java.util.List;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.util.KeyUtils;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.ECDSASignatureSignerContext;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.condition.ClientAccessTypeConditionFactory;
import org.keycloak.services.clientpolicy.executor.SecureRequestObjectExecutorFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.common.BasicRealmWithUserConfig;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.tests.utils.ClientPoliciesUtil.createAnyClientConditionConfig;
import static org.keycloak.tests.utils.ClientPoliciesUtil.createClientAccessTypeConditionConfig;
import static org.keycloak.tests.utils.ClientPoliciesUtil.createSecureRequestObjectExecutorConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The baseline nbf check is skipped only when the secure-request-object executor handled the current request.
 */
@KeycloakIntegrationTest
public class RequestObjectNbfPolicyTest extends AbstractClientPoliciesTest {

    private static final String SCOPE = "openid";
    private static final String RESPONSE_TYPE = "code";

    @InjectRealm(config = BasicRealmWithUserConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    private KeyWrapper signingKey;

    @BeforeEach
    public void configureClientSigning() throws Exception {
        KeyPair keyPair = KeyUtils.generateEcKeyPair("secp256r1");
        signingKey = new KeyWrapper();
        signingKey.setAlgorithm(Algorithm.ES256);
        signingKey.setPrivateKey(keyPair.getPrivate());

        JSONWebKeySet jwks = new JSONWebKeySet();
        jwks.setKeys(new JWK[] {
                JWKBuilder.create().algorithm(Algorithm.ES256).kid(KeycloakModelUtils.generateId()).ec(keyPair.getPublic(), KeyUse.SIG)
        });

        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        OIDCAdvancedConfigWrapper.fromClientRepresentation(clientRep).setRequestObjectSignatureAlg(Algorithm.ES256);
        OIDCAdvancedConfigWrapper.fromClientRepresentation(clientRep).setUseJwksString(true);
        OIDCAdvancedConfigWrapper.fromClientRepresentation(clientRep).setJwksString(JsonSerialization.writeValueAsString(jwks));
        oauth.clientResource().update(clientRep);
    }

    @Test
    public void futureNbfIsRejectedWhenNoExecutorHandlesTheRequest() {
        assertRejected(futureNbfRequestObject(), "Request object is not yet valid");
    }

    @Test
    public void futureNbfIsAcceptedWhenExecutorDisablesNbfVerification() throws Exception {
        setupPolicy(realm, SecureRequestObjectExecutorFactory.PROVIDER_ID, createSecureRequestObjectExecutorConfig(60, false),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        oauth.loginForm().request(sign(futureNbfRequestObject())).open();
        oauth.fillLoginForm(BasicRealmWithUserConfig.USERNAME, BasicRealmWithUserConfig.PASSWORD);
        assertNotNull(oauth.parseLoginResponse().getCode());
    }

    @Test
    public void futureNbfIsRejectedWhenPolicyConditionDoesNotMatch() throws Exception {
        setupPolicy(realm, SecureRequestObjectExecutorFactory.PROVIDER_ID, createSecureRequestObjectExecutorConfig(60, false),
                ClientAccessTypeConditionFactory.PROVIDER_ID,
                createClientAccessTypeConditionConfig(List.of(ClientAccessTypeConditionFactory.TYPE_PUBLIC)));

        assertRejected(futureNbfRequestObject(), "Request object is not yet valid");
    }

    private void assertRejected(ObjectNode requestObject, String expectedDescription) {
        oauth.loginForm().request(sign(requestObject)).open();
        AuthorizationEndpointResponse response = oauth.parseLoginResponse();
        assertEquals(OAuthErrorException.INVALID_REQUEST_OBJECT, response.getError());
        assertEquals(expectedDescription, response.getErrorDescription());
    }

    private ObjectNode futureNbfRequestObject() {
        ObjectNode token = validRequestObject();
        token.put("nbf", (long) Time.currentTime() + 600);
        return token;
    }

    private ObjectNode validRequestObject() {
        long now = Time.currentTime();
        ObjectNode token = JsonSerialization.createObjectNode();
        token.put("jti", KeycloakModelUtils.generateId());
        token.put("iat", now);
        token.put("nbf", now);
        token.put("exp", now + 300);
        token.put("iss", oauth.getClientId());
        token.put("aud", oauth.getEndpoints().getIssuer());
        token.put(OIDCLoginProtocol.CLIENT_ID_PARAM, oauth.getClientId());
        token.put(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, RESPONSE_TYPE);
        token.put(OIDCLoginProtocol.REDIRECT_URI_PARAM, oauth.getRedirectUri());
        token.put(OAuth2Constants.SCOPE, SCOPE);
        token.put(OIDCLoginProtocol.NONCE_PARAM, KeycloakModelUtils.generateId());
        return token;
    }

    private String sign(ObjectNode token) {
        return new JWSBuilder().jsonContent(token).sign(new ECDSASignatureSignerContext(signingKey));
    }
}
