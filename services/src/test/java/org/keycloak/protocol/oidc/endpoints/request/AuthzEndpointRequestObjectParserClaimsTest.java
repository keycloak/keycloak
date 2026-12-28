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
package org.keycloak.protocol.oidc.endpoints.request;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import org.keycloak.Config;
import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.common.util.Time;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.TokenManager;
import org.keycloak.services.Urls;
import org.keycloak.services.resteasy.HttpRequestImpl;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.util.JsonSerialization;
import org.keycloak.utils.ScopeUtil;

import com.fasterxml.jackson.databind.JsonNode;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Request objects used to be accepted after signature verification alone.
 * These tests check that registered JWT claims are validated when they are present.
 */
public class AuthzEndpointRequestObjectParserClaimsTest {

    private static final String CLIENT_ID = "request-object-client";
    private static final String REALM = "demo";

    private static KeycloakSession baseSession;
    private static String issuer;

    @BeforeClass
    public static void setup() {
        HttpRequest httpRequest = new HttpRequestImpl(
                MockHttpRequest.create("GET", URI.create("https://keycloak.org/"), URI.create("https://keycloak.org")));

        Profile.defaults();
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());

        Config.init(new Config.ConfigProvider() {
            @Override
            public String getProvider(String spi) {
                return null;
            }

            @Override
            public String getDefaultProvider(String spi) {
                return null;
            }

            @Override
            public Config.Scope scope(String... scope) {
                return ScopeUtil.createScope(Map.of());
            }
        });

        ResteasyKeycloakSessionFactory sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        ResteasyKeycloakSession session = new ResteasyKeycloakSession(sessionFactory);
        session.getContext().setHttpRequest(httpRequest);
        session.getContext().setRealm(realm());
        baseSession = session;
        issuer = Urls.realmIssuer(session.getContext().getUri().getBaseUri(), REALM);
    }

    @Test
    public void expiredRequestObjectIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("exp", Time.currentTimeSeconds() - 60);

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Request object expired", error.getMessage());
    }

    @Test
    public void requestObjectWithExpirationEqualToNowIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("exp", Time.currentTimeSeconds());

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Request object expired", error.getMessage());
    }

    @Test
    public void requestObjectWithFractionalExpirationStillInTheFutureIsAccepted() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("exp", Time.currentTimeSeconds() + 300.5);

        AuthorizationEndpointRequest request = parse(claims);
        assertEquals(CLIENT_ID, request.clientId);
    }

    @Test
    public void requestObjectWithNotBeforeInsideDefaultClockSkewIsAccepted() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("nbf", Time.currentTimeSeconds() + 10);

        AuthorizationEndpointRequest request = parse(claims);
        assertEquals(CLIENT_ID, request.clientId);
    }

    @Test
    public void requestObjectThatIsNotYetValidIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("nbf", Time.currentTimeSeconds() + 120);

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Request object is not yet valid", error.getMessage());
    }

    @Test
    public void futureNbfIsAcceptedWhenSecureRequestObjectExecutorHandledTheRequest() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("nbf", Time.currentTimeSeconds() + 120);

        JsonNode node = JsonSerialization.mapper.valueToTree(claims);
        KeycloakSession session = session(node);
        ClientModel client = client();
        AuthzEndpointRequestObjectParser parser = new AuthzEndpointRequestObjectParser(session, "request-object", client);
        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
        parser.parseRequest(request);
        session.setAttribute(AuthzEndpointRequestParser.SECURE_REQUEST_OBJECT_HANDLED, Boolean.TRUE);
        try {
            AuthzEndpointRequestObjectParser.validateRegisteredClaims(session, client);
        } finally {
            session.removeAttribute(AuthzEndpointRequestParser.SECURE_REQUEST_OBJECT_HANDLED);
        }
        assertEquals(CLIENT_ID, request.clientId);
    }

    @Test
    public void requestObjectWithWrongAudienceIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("aud", "https://other.example/realms/demo");

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Invalid request object audience", error.getMessage());
    }

    @Test
    public void requestObjectWithWrongIssuerIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("iss", "some-other-client");

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Invalid request object issuer", error.getMessage());
    }

    @Test
    public void requestObjectWithMalformedExpirationIsRejected() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("exp", "soon");

        RuntimeException error = assertThrows(RuntimeException.class, () -> parse(claims));
        assertEquals("Invalid request object claim: exp", error.getMessage());
    }

    @Test
    public void validRequestObjectClaimsAreAccepted() throws Exception {
        AuthorizationEndpointRequest request = parse(validClaims());
        assertEquals(CLIENT_ID, request.clientId);
        assertEquals("code", request.responseType);
    }

    @Test
    public void requestObjectWithoutRegisteredClaimsIsAccepted() throws Exception {
        Map<String, Object> claims = new HashMap<>();
        claims.put("client_id", CLIENT_ID);
        claims.put("response_type", "code");

        AuthorizationEndpointRequest request = parse(claims);
        assertEquals(CLIENT_ID, request.clientId);
    }

    @Test
    public void audienceArrayContainingRealmIssuerIsAccepted() throws Exception {
        Map<String, Object> claims = validClaims();
        claims.put("aud", new String[] {"https://other.example/realms/demo", issuer});

        AuthorizationEndpointRequest request = parse(claims);
        assertEquals(CLIENT_ID, request.clientId);
    }

    private static Map<String, Object> validClaims() {
        long now = Time.currentTimeSeconds();
        Map<String, Object> claims = new HashMap<>();
        claims.put("client_id", CLIENT_ID);
        claims.put("response_type", "code");
        claims.put("iss", CLIENT_ID);
        claims.put("aud", issuer);
        claims.put("iat", now);
        claims.put("nbf", now);
        claims.put("exp", now + 300);
        return claims;
    }

    private static AuthorizationEndpointRequest parse(Map<String, Object> claims) throws Exception {
        JsonNode node = JsonSerialization.mapper.valueToTree(claims);
        KeycloakSession session = session(node);
        session.removeAttribute(AuthzEndpointRequestParser.SECURE_REQUEST_OBJECT_HANDLED);
        ClientModel client = client();
        AuthzEndpointRequestObjectParser parser = new AuthzEndpointRequestObjectParser(session, "request-object", client);
        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
        parser.parseRequest(request);
        AuthzEndpointRequestObjectParser.validateRegisteredClaims(session, client);
        return request;
    }

    private static ClientModel client() {
        return (ClientModel) Proxy.newProxyInstance(ClientModel.class.getClassLoader(), new Class<?>[] {ClientModel.class},
                (proxy, method, args) -> {
                    if ("getClientId".equals(method.getName())) {
                        return CLIENT_ID;
                    }
                    if ("getAttribute".equals(method.getName())) {
                        return null;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static RealmModel realm() {
        return (RealmModel) Proxy.newProxyInstance(RealmModel.class.getClassLoader(), new Class<?>[] {RealmModel.class},
                (proxy, method, args) -> "getName".equals(method.getName()) ? REALM : defaultValue(method.getReturnType()));
    }

    private static KeycloakSession session(JsonNode claims) {
        TokenManager tokens = (TokenManager) Proxy.newProxyInstance(TokenManager.class.getClassLoader(), new Class<?>[] {TokenManager.class},
                (proxy, method, args) -> {
                    if ("decodeClientJWT".equals(method.getName())) {
                        return claims;
                    }
                    return defaultValue(method.getReturnType());
                });
        return (KeycloakSession) Proxy.newProxyInstance(KeycloakSession.class.getClassLoader(), new Class<?>[] {KeycloakSession.class},
                (proxy, method, args) -> {
                    if ("tokens".equals(method.getName())) {
                        return tokens;
                    }
                    return method.invoke(baseSession, args);
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }
}
