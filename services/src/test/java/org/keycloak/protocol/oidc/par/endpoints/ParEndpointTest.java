/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.protocol.oidc.par.endpoints;

import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.MultivaluedHashMap;

import org.keycloak.OAuth2Constants;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.utils.ScopeUtil;

import org.junit.Test;

import static org.keycloak.OAuth2Constants.AUTHORIZATION_DETAILS;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

/**
 * Unit tests for {@link ParEndpoint#flattenDecodedFormParametersToParamsMap}.
 */
public class ParEndpointTest {

    @SuppressWarnings("deprecation")
    private static OIDCProviderConfig lenientConfig() {
        return new OIDCProviderConfig(ScopeUtil.createScope(Map.of(
                OIDCLoginProtocolFactory.CONFIG_OIDC_ADD_REQ_PARAMS_MAX_NUMBER, "20")));
    }

    // -------------------------------------------------------------------------
    // Known OIDC parameters
    // -------------------------------------------------------------------------

    /**
     * Known OIDC params present in form parameters are stored under their canonical parameter names.
     */
    @Test
    public void testKnownParamsStored() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, OAuth2Constants.CODE);
        form.add(OIDCLoginProtocol.REDIRECT_URI_PARAM, "https://example.com/cb");
        form.add(OIDCLoginProtocol.SCOPE_PARAM, OAuth2Constants.SCOPE_OPENID);
        form.add(OIDCLoginProtocol.STATE_PARAM, "state123");
        form.add(OIDCLoginProtocol.NONCE_PARAM, "nonce456");
        form.add(OIDCLoginProtocol.CODE_CHALLENGE_PARAM, "challenge");
        form.add(OIDCLoginProtocol.CODE_CHALLENGE_METHOD_PARAM, "S256");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals(OAuth2Constants.CODE,           params.get(OIDCLoginProtocol.RESPONSE_TYPE_PARAM));
        assertEquals("https://example.com/cb",       params.get(OIDCLoginProtocol.REDIRECT_URI_PARAM));
        assertEquals(OAuth2Constants.SCOPE_OPENID,   params.get(OIDCLoginProtocol.SCOPE_PARAM));
        assertEquals("state123",                     params.get(OIDCLoginProtocol.STATE_PARAM));
        assertEquals("nonce456",                     params.get(OIDCLoginProtocol.NONCE_PARAM));
        assertEquals("challenge",                    params.get(OIDCLoginProtocol.CODE_CHALLENGE_PARAM));
        assertEquals("S256",                         params.get(OIDCLoginProtocol.CODE_CHALLENGE_METHOD_PARAM));
    }

    /**
     * Null or absent fields are omitted from the output map.
     */
    @Test
    public void testNullFieldsOmitted() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, OAuth2Constants.CODE);
        // all other fields are absent

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals(OAuth2Constants.CODE, params.get(OIDCLoginProtocol.RESPONSE_TYPE_PARAM));
        assertNull(params.get(OIDCLoginProtocol.SCOPE_PARAM));
        assertNull(params.get(OIDCLoginProtocol.STATE_PARAM));
        assertNull(params.get(OIDCLoginProtocol.NONCE_PARAM));
    }

    /**
     * The {@code max_age} parameter is stored.
     */
    @Test
    public void testMaxAgeStored() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.MAX_AGE_PARAM, "3600");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals("3600", params.get(OIDCLoginProtocol.MAX_AGE_PARAM));
    }

    /**
     * All the values of the {@code resource} parameter are stored, not only the first one.
     */
    @Test
    public void testMultipleResourcesStored() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.RESOURCE_PARAM, "https://service1");
        form.add(OIDCLoginProtocol.RESOURCE_PARAM, "https://service2");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals("https://service1 https://service2", params.get(OIDCLoginProtocol.RESOURCE_PARAM));
    }

    /**
     * The {@code display} parameter is stored as a known parameter.
     */
    @Test
    public void testDisplayStoredAsKnownParam() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OAuth2Constants.DISPLAY, "page");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals("page", params.get(OAuth2Constants.DISPLAY));
    }

    /**
     * Client authentication parameters and request_uri are ignored and not stored.
     */
    @Test
    public void testClientAuthAndRequestUriIgnored() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OAuth2Constants.CLIENT_SECRET, "secret123");
        form.add(OAuth2Constants.CLIENT_ASSERTION, "jwt.token.here");
        form.add(OAuth2Constants.CLIENT_ASSERTION_TYPE, OAuth2Constants.CLIENT_ASSERTION_TYPE_JWT);
        form.add(OIDCLoginProtocol.REQUEST_URI_PARAM, "urn:ietf:params:oauth:request_uri:123");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertNull(params.get(OAuth2Constants.CLIENT_SECRET));
        assertNull(params.get(OAuth2Constants.CLIENT_ASSERTION));
        assertNull(params.get(OAuth2Constants.CLIENT_ASSERTION_TYPE));
        assertNull(params.get(OIDCLoginProtocol.REQUEST_URI_PARAM));
    }

    // -------------------------------------------------------------------------
    // Additional (non-standard) parameters
    // -------------------------------------------------------------------------

    /**
     * Additional (non-standard) parameters already validated and size-bounded by the parser are
     * copied through to the stored map.
     */
    @Test
    public void testAdditionalParamsCopied() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        req.getAdditionalReqParams().put(AUTHORIZATION_DETAILS, "[{\"type\":\"foo\"}]");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, new MultivaluedHashMap<>(), lenientConfig());

        assertEquals("[{\"type\":\"foo\"}]", params.get(AUTHORIZATION_DETAILS));
    }

    /**
     * The internal PAR metadata is set by the server and read back as trusted data by the authorization endpoint,
     * so an additional parameter with one of these names is dropped instead of stored.
     */
    @Test
    public void testInternalKeysDroppedFromAdditionalParams() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        for (String internalKey : ParEndpoint.PAR_INTERNAL_KEYS) {
            req.getAdditionalReqParams().put(internalKey, "value");
        }
        req.getAdditionalReqParams().put("ext", "extValue");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, new MultivaluedHashMap<>(), lenientConfig());

        assertEquals(Map.of("ext", "extValue"), params);
    }

    /**
     * Raw form parameters with an internal name are not stored (only recognized and validated parameters are).
     */
    @Test
    public void testInternalKeysInFormNotStored() {
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        for (String internalKey : ParEndpoint.PAR_INTERNAL_KEYS) {
            form.add(internalKey, "value");
        }

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), form, lenientConfig());

        assertEquals(0, params.size());
    }

    // -------------------------------------------------------------------------
    // JAR request token
    // -------------------------------------------------------------------------

    /**
     * The JAR {@code request} JWT is copied from the raw form map because the parser consumes the
     * JWT during parsing but does not re-expose the original token string as a field on
     * {@link AuthorizationEndpointRequest}.
     */
    @Test
    public void testJarRequestJwtTakenFromFormMap() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.REQUEST_PARAM, "header.payload.sig");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, form, lenientConfig());

        assertEquals("header.payload.sig", params.get(OIDCLoginProtocol.REQUEST_PARAM));
    }

    /**
     * When no JAR token is present in the form, the {@code request} key is absent from the stored map.
     */
    @Test
    public void testNoJarRequestJwtWhenFormEmpty() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, new MultivaluedHashMap<>(), lenientConfig());

        assertNull(params.get(OIDCLoginProtocol.REQUEST_PARAM));
    }

    /**
     * Unrecognized raw form parameters are not stored directly into the params map.
     */
    @Test
    public void testFlattenDecodedFormParametersOnlyStoresValidatedEntries() {
        var decodedFormParameters = new MultivaluedHashMap<String, String>();
        decodedFormParameters.put("unvalidated_raw_param", List.of("value"));
        var req = new AuthorizationEndpointRequest();
        req.getAdditionalReqParams().put("validated_param", "value");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(req, decodedFormParameters, lenientConfig());

        assertEquals("value", params.get("validated_param"));
        assertNull(params.get("unvalidated_raw_param"));
    }

    /**
     * Only the recognized parameters are looked up by name, so a form key that merely resembles one
     * (e.g. {@code sta\rte}) is never stored.
     */
    @Test
    public void testReservedNameAliasInFormNotStored() {
        var decodedFormParameters = new MultivaluedHashMap<String, String>();
        decodedFormParameters.add(OIDCLoginProtocol.STATE_PARAM, "A");
        decodedFormParameters.add("sta\rte", "B");
        decodedFormParameters.add("client_se\ncret", "secret");

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), decodedFormParameters, lenientConfig());

        assertEquals("A", params.get(OIDCLoginProtocol.STATE_PARAM));
        assertEquals(1, params.size());
    }

    // -------------------------------------------------------------------------
    // Size guards
    // -------------------------------------------------------------------------
    /**
     * A value between the additional-parameter limit (2000) and the standard parameter limit (4000) is accepted,
     * as it is at the authorization endpoint.
     */
    @Test
    public void testSizeGuardG1AllowsValueUpToParserLimit() {
        var decodedFormParameters = new MultivaluedHashMap<String, String>();
        String value = "v".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE);
        decodedFormParameters.put(OIDCLoginProtocol.CLAIMS_PARAM, List.of(value));

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), decodedFormParameters, lenientConfig());

        assertEquals(value, params.get(OIDCLoginProtocol.CLAIMS_PARAM));
    }

    /**
     * {@code request} is a token parameter with the larger limit. The parser does not size-check it,
     * so this is the only guard.
     */
    @Test
    public void testSizeGuardG1RequestObjectUsesTokenLimit() {
        var decodedFormParameters = new MultivaluedHashMap<String, String>();
        String value = "v".repeat(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE);
        decodedFormParameters.put(OIDCLoginProtocol.REQUEST_PARAM, List.of(value));

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), decodedFormParameters, lenientConfig());

        assertEquals(value, params.get(OIDCLoginProtocol.REQUEST_PARAM));

        decodedFormParameters.put(OIDCLoginProtocol.REQUEST_PARAM, List.of(value + "v"));
        assertThrows(IllegalArgumentException.class, () -> ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), decodedFormParameters, lenientConfig()));
    }

    @Test
    public void testSizeGuardG2AggregateSizeTooLarge() {
        var decodedFormParameters = new MultivaluedHashMap<String, String>();
        var req = new AuthorizationEndpointRequest();
        // Aggregate size exceeds configured 5000 characters
        String val = "v".repeat(1900);
        for (int i = 1; i <= 5; i++) {
            req.getAdditionalReqParams().put("ext" + i, val);
        }

        OIDCProviderConfig config = new OIDCProviderConfig(ScopeUtil.createScope(Map.of(
                OIDCLoginProtocolFactory.CONFIG_OIDC_ADD_REQ_PARAMS_MAX_NUMBER, "20",
                OIDCLoginProtocolFactory.CONFIG_OIDC_ADD_REQ_PARAMS_MAX_OVERALL_SIZE, "5000")));
        assertThrows(IllegalArgumentException.class,
                () -> ParEndpoint.flattenDecodedFormParametersToParamsMap(req, decodedFormParameters, config));
    }

    /**
     * Known parameters are stored raw, so that the authorization endpoint sanitizes them exactly once, as the PAR
     * parser did during validation. Sanitizing at storage time as well would change the value between validation and
     * consumption (e.g. {@code before%<LF>0Aafter}).
     */
    @Test
    public void testStoredKnownParamIsNotSanitized() {
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        String value = "before%\n0Aafter";
        form.add(OIDCLoginProtocol.STATE_PARAM, value);

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), form, lenientConfig());

        assertEquals(value, params.get(OIDCLoginProtocol.STATE_PARAM));
    }

    /**
     * The parser measures a known parameter after removing printable sequences such as {@code %0A}, so a value made of
     * them passes the parser as one character. The stored raw value must still respect the limit.
     */
    @Test
    public void testStoredKnownParamLengthIsCheckedOnRawValue() {
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add(OIDCLoginProtocol.STATE_PARAM, "x" + "%0A".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE));

        assertThrows(IllegalArgumentException.class, () -> ParEndpoint.flattenDecodedFormParametersToParamsMap(
                new AuthorizationEndpointRequest(), form, lenientConfig()));
    }

    /**
     * Additional parameters are stored raw when present in form parameters, so that the authorization endpoint
     * sanitizes them exactly once upon consumption.
     */
    @Test
    public void testStoredAdditionalParamIsNotSanitized() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        req.getAdditionalReqParams().put("ext", "before%0Aafter");
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        String rawValue = "before%\n0Aafter";
        form.add("ext", rawValue);

        Map<String, String> params = ParEndpoint.flattenDecodedFormParametersToParamsMap(
                req, form, lenientConfig());

        assertEquals(rawValue, params.get("ext"));
    }

    /**
     * The raw stored value of an additional parameter must respect the additional-parameter length limit.
     */
    @Test
    public void testStoredAdditionalParamLengthIsCheckedOnRawValue() {
        AuthorizationEndpointRequest req = new AuthorizationEndpointRequest();
        req.getAdditionalReqParams().put("ext", "x");
        MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
        form.add("ext", "x" + "%0A".repeat(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE));

        assertThrows(IllegalArgumentException.class, () -> ParEndpoint.flattenDecodedFormParametersToParamsMap(
                req, form, lenientConfig()));
    }

}
