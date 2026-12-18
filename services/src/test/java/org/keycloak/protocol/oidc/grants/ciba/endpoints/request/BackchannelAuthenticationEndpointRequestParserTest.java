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

package org.keycloak.protocol.oidc.grants.ciba.endpoints.request;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;

import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.grants.ciba.CibaGrantType;
import org.keycloak.services.resteasy.HttpRequestImpl;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.utils.ScopeUtil;

import org.jboss.resteasy.mock.MockHttpRequest;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class BackchannelAuthenticationEndpointRequestParserTest {

    private static KeycloakSession session;

    @BeforeClass
    public static void setup() {
        HttpRequest httpRequest = new HttpRequestImpl(
                MockHttpRequest.create("POST", URI.create("https://keycloak.org/"),
                        URI.create("https://keycloak.org"))
        );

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
                return ScopeUtil.createScope(new HashMap<>());
            }
        });

        ResteasyKeycloakSessionFactory sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        session = new ResteasyKeycloakSession(sessionFactory);
        session.getContext().setHttpRequest(httpRequest);
    }

    @Test
    public void testKnownParamsParsed() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.SCOPE_PARAM, "openid profile");
        form.add(OIDCLoginProtocol.LOGIN_HINT_PARAM, "testuser");
        form.add(CibaGrantType.BINDING_MESSAGE, "msg123");
        form.add(OIDCLoginProtocol.ACR_PARAM, "acr1");
        form.add(OIDCLoginProtocol.NONCE_PARAM, "nonce123");
        form.add(OIDCLoginProtocol.PROMPT_PARAM, "consent");
        form.add(OIDCLoginProtocol.UI_LOCALES_PARAM, "en");
        form.add(OIDCLoginProtocol.CLAIMS_PARAM, "{\"id_token\":{}}");

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals("openid profile", req.getScope());
        assertEquals("testuser", req.getLoginHint());
        assertEquals("msg123", req.getBindingMessage());
        assertEquals("acr1", req.getAcr());
        assertEquals("nonce123", req.getNonce());
        assertEquals("consent", req.getPrompt());
        assertEquals("en", req.getUiLocales());
        assertEquals("{\"id_token\":{}}", req.getClaims());
    }

    @Test
    public void testValidLoginHintAccepted() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(255));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(255, req.getLoginHint().length());
    }

    @Test
    public void testOversizedLoginHintIgnored() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(256));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertNull("Oversized login_hint must be ignored (dropped)", req.getLoginHint());
    }

    @Test
    public void testValidStandardParamUpTo4000Accepted() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.SCOPE_PARAM, "s".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE));
        form.add(OIDCLoginProtocol.NONCE_PARAM, "n".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE, req.getScope().length());
        assertEquals(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE, req.getNonce().length());
    }

    @Test
    public void testOversizedStandardParamsIgnored() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.SCOPE_PARAM, "s".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(OIDCLoginProtocol.NONCE_PARAM, "n".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(OIDCLoginProtocol.ACR_PARAM, "a".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(OIDCLoginProtocol.PROMPT_PARAM, "p".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(OIDCLoginProtocol.UI_LOCALES_PARAM, "u".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(OIDCLoginProtocol.CLAIMS_PARAM, "c".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertNull("Oversized scope should be ignored", req.getScope());
        assertNull("Oversized nonce should be ignored", req.getNonce());
        assertNull("Oversized acr should be ignored", req.getAcr());
        assertNull("Oversized prompt should be ignored", req.getPrompt());
        assertNull("Oversized ui_locales should be ignored", req.getUiLocales());
        assertNull("Oversized claims should be ignored", req.getClaims());
    }

    /**
     * The endpoint only rejects {@code user_code} and a poll mode {@code client_notification_token} when the parsed value
     * is not null, so ignoring an oversized value would skip those checks.
     */
    @Test
    public void testOversizedClientNotificationTokenAndUserCodeAreRejected() {
        for (String name : new String[] {CibaGrantType.CLIENT_NOTIFICATION_TOKEN, CibaGrantType.USER_CODE}) {
            MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
            form.add(name, "x".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1));

            BackchannelAuthenticationEndpointRequestBodyParser parser =
                    new BackchannelAuthenticationEndpointRequestBodyParser(session, form);

            assertThrows(name, RuntimeException.class, () -> parser.parseRequest(new BackchannelAuthenticationEndpointRequest()));
        }
    }

    @Test
    public void testValidTokenParamsUpTo20000Accepted() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.ID_TOKEN_HINT, "t".repeat(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE));
        form.add(CibaGrantType.LOGIN_HINT_TOKEN, "l".repeat(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE, req.getIdTokenHint().length());
        assertEquals(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE, req.getLoginHintToken().length());
    }

    @Test
    public void testOversizedTokenParamsIgnored() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.ID_TOKEN_HINT, "t".repeat(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE + 1));
        form.add(CibaGrantType.LOGIN_HINT_TOKEN, "l".repeat(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE + 1));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertNull("Oversized id_token_hint should be ignored", req.getIdTokenHint());
        assertNull("Oversized login_hint_token should be ignored", req.getLoginHintToken());
    }

    @Test
    public void testAdditionalParamCountLimit() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        for (int i = 0; i < BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_MUMBER + 3; i++) {
            form.add("custom_param_" + i, "value" + i);
        }

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_MUMBER, req.getAdditionalReqParams().size());
    }

    @Test
    public void testAdditionalParamValueLengthLimit() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add("valid_param", "v".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE));
        form.add("oversized_param", "v".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1));

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(1, req.getAdditionalReqParams().size());
        assertNotNull(req.getAdditionalReqParams().get("valid_param"));
        assertNull(req.getAdditionalReqParams().get("oversized_param"));
    }

    @Test
    public void testAdditionalParamNameLengthLimit() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add("v".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1), "value");

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(0, req.getAdditionalReqParams().size());
    }

    @Test
    public void testAdditionalParamEmptyOrBlankIgnored() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add("empty_param", "");
        form.add("blank_param", "   ");
        form.add("valid_param", "value");

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertEquals(1, req.getAdditionalReqParams().size());
        assertEquals("value", req.getAdditionalReqParams().get("valid_param"));
    }

    @Test
    public void testKnownParamsDoNotLeakToAdditionalParams() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OAuth2Constants.CLIENT_ID, "test-client");
        form.add(OAuth2Constants.CLIENT_SECRET, "secret");
        form.add(OIDCLoginProtocol.LOGIN_HINT_PARAM, "user");

        BackchannelAuthenticationEndpointRequestBodyParser parser =
                new BackchannelAuthenticationEndpointRequestBodyParser(session, form);
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        parser.parseRequest(req);

        assertFalse(req.getAdditionalReqParams().containsKey(OAuth2Constants.CLIENT_ID));
        assertFalse(req.getAdditionalReqParams().containsKey(OAuth2Constants.CLIENT_SECRET));
        assertFalse(req.getAdditionalReqParams().containsKey(OIDCLoginProtocol.LOGIN_HINT_PARAM));
    }

    @Test
    public void testDisabledParamsDoNotLeakToAdditionalParams() {
        MultivaluedMap<String, String> form = new MultivaluedHashMap<>();
        form.add("custom_param", "value");
        // Add every reserved name — the parent-class guard must block them all.
        for (String reserved : BackchannelAuthenticationEndpointRequestParser.DISABLED_REQ_PARAMS) {
            form.add(reserved, "attacker");
        }

        // Use a test-only subclass that does NOT throw on DISABLED_REQ_PARAMS,
        // so we exercise the parent-class filter in extractAdditionalReqParams directly.
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        new BackchannelAuthenticationEndpointRequestParser(session) {
            @Override protected String getParameter(String p) { return form.getFirst(p); }
            @Override protected Integer getIntParameter(String p) { String v = form.getFirst(p); return v == null ? null : Integer.valueOf(v); }
            @Override protected Set<String> keySet() { return form.keySet(); }
        }.parseRequest(req);

        for (String reserved : BackchannelAuthenticationEndpointRequestParser.DISABLED_REQ_PARAMS) {
            assertFalse("Reserved param '" + reserved + "' must not appear in additionalReqParams",
                    req.getAdditionalReqParams().containsKey(reserved));
        }
        assertEquals("value", req.getAdditionalReqParams().get("custom_param"));
    }

    /**
     * The signed request is parsed after the form body. An oversized claim in it must fail the request: ignoring it
     * would silently keep the unsigned login_hint from the body.
     */
    @Test
    public void testOversizedSignedClaimIsRejectedInsteadOfFallingBackToBodyValue() {
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        req.loginHint = "unsigned-user";

        Map<String, String> claims = Map.of(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(256));
        ClaimsParser signedLike = new ClaimsParser(claims, true);

        assertThrows(RuntimeException.class, () -> signedLike.parseRequest(req));
        assertEquals("unsigned-user", req.getLoginHint());
    }

    @Test
    public void testOversizedClaimIsIgnoredWhenNotRejecting() {
        BackchannelAuthenticationEndpointRequest req = new BackchannelAuthenticationEndpointRequest();
        req.loginHint = "unsigned-user";

        new ClaimsParser(Map.of(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(256)), false).parseRequest(req);

        assertEquals("unsigned-user", req.getLoginHint());
    }

    /** Reads parameters from a plain map, like the signed request parser does from the JWT claims. */
    private static class ClaimsParser extends BackchannelAuthenticationEndpointRequestParser {
        private final Map<String, String> claims;
        private final boolean reject;

        ClaimsParser(Map<String, String> claims, boolean reject) {
            super(session);
            this.claims = claims;
            this.reject = reject;
        }

        @Override
        protected boolean rejectOversizedParameters() {
            return reject;
        }

        @Override
        protected String getParameter(String paramName) {
            return claims.get(paramName);
        }

        @Override
        protected Integer getIntParameter(String paramName) {
            String val = claims.get(paramName);
            return val == null ? null : Integer.valueOf(val);
        }

        @Override
        protected Set<String> keySet() {
            return claims.keySet();
        }
    }
}
