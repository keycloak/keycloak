/*
 * Copyright 2021 Red Hat, Inc. and/or its affiliates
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
 *
 */

package org.keycloak.protocol.oidc.grants.ciba.endpoints.request;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.keycloak.OAuth2Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.grants.ciba.CibaGrantType;
import org.keycloak.protocol.oidc.grants.ciba.channel.CIBAAuthenticationRequest;
import org.keycloak.representations.JsonWebToken;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:takashi.norimatsu.ws@hitachi.com">Takashi Norimatsu</a>
 */
public abstract class BackchannelAuthenticationEndpointRequestParser {

    private static final Logger logger = Logger.getLogger(BackchannelAuthenticationEndpointRequestParser.class);

    /**
     * Max number of additional req params copied into client session note to prevent DoS attacks. This limit is fixed
     * and is not affected by {@link OIDCProviderConfig#getAdditionalReqParamsMaxNumber()}.
     */
    public static final int ADDITIONAL_REQ_PARAMS_MAX_MUMBER = 5;

    /**
     * Max size of an additional req param name or value copied into client session note to prevent DoS attacks. This limit
     * is fixed and is not affected by {@link OIDCProviderConfig#getAdditionalReqParamsMaxSize()}.
     */
    public static final int ADDITIONAL_REQ_PARAMS_MAX_SIZE = 200;

    public static final String CIBA_SIGNED_AUTHENTICATION_REQUEST = "ParsedSignedAuthenticationRequest";

    protected final OIDCProviderConfig config;

    /** Set of known protocol POST params not to be stored into additionalReqParams} */
    public static final Set<String> KNOWN_REQ_PARAMS = new HashSet<>();
    static {
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.REQUEST_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.REQUEST_URI_PARAM);

        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.SCOPE_PARAM);

        // CIBA
        KNOWN_REQ_PARAMS.add(CibaGrantType.CLIENT_NOTIFICATION_TOKEN);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.ACR_PARAM);
        KNOWN_REQ_PARAMS.add(CibaGrantType.LOGIN_HINT_TOKEN);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.ID_TOKEN_HINT);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.LOGIN_HINT_PARAM);
        KNOWN_REQ_PARAMS.add(CibaGrantType.BINDING_MESSAGE);
        KNOWN_REQ_PARAMS.add(CibaGrantType.USER_CODE);
        KNOWN_REQ_PARAMS.add(CibaGrantType.REQUESTED_EXPIRY);

        // OIDC
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.PROMPT_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.NONCE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.MAX_AGE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.UI_LOCALES_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.CLAIMS_PARAM);

        // these parameters are not included in Authentication Channel Request
        // if these are included in Backchannel Authentication Request's body part for "client_secret_post" client authentication
        KNOWN_REQ_PARAMS.add(OAuth2Constants.CLIENT_ID);
        KNOWN_REQ_PARAMS.add(OAuth2Constants.CLIENT_SECRET);
    }

    /**
     * Reserved protocol claim names that map to server-controlled top-level
     * {@link CIBAAuthenticationRequest} claims. Supplied as request parameters they would be
     * serialized as top-level claims and could overwrite server-controlled claims (or forge
     * initially unset ones) when the authentication request is deserialized, so they are never
     * copied into the additional request parameters.
     */
    public static final Set<String> DISABLED_REQ_PARAMS = new HashSet<>();
    static {
        DISABLED_REQ_PARAMS.add(JsonWebToken.SUBJECT);
        DISABLED_REQ_PARAMS.add(JsonWebToken.AUD);
        DISABLED_REQ_PARAMS.add(JsonWebToken.AZP);
        DISABLED_REQ_PARAMS.add(JsonWebToken.ISSUER);
        DISABLED_REQ_PARAMS.add(JsonWebToken.JTI);
        DISABLED_REQ_PARAMS.add(JsonWebToken.EXPIRED);
        DISABLED_REQ_PARAMS.add(JsonWebToken.ISSUED_AT);
        DISABLED_REQ_PARAMS.add(JsonWebToken.NOT_BEFORE);
        DISABLED_REQ_PARAMS.add(JsonWebToken.TYPE);
        DISABLED_REQ_PARAMS.add(CIBAAuthenticationRequest.AUTH_RESULT_ID);
    }

    protected BackchannelAuthenticationEndpointRequestParser(KeycloakSession session) {
        OIDCLoginProtocol loginProtocol = (OIDCLoginProtocol) session.getProvider(LoginProtocol.class, OIDCLoginProtocol.LOGIN_PROTOCOL);
        this.config = loginProtocol.getConfig();
    }

    public void parseRequest(BackchannelAuthenticationEndpointRequest request) {
        request.scope = replaceIfNotNull(request.scope, getAndValidateParameter(OIDCLoginProtocol.SCOPE_PARAM));

        request.clientNotificationToken = replaceIfNotNull(request.clientNotificationToken, getAndRejectOversizedParameter(CibaGrantType.CLIENT_NOTIFICATION_TOKEN));
        request.acr = replaceIfNotNull(request.acr, getAndValidateParameter(OIDCLoginProtocol.ACR_PARAM));
        // login_hint_token and id_token_hint are JWTs — use the token-parameter limit (default 20 000 chars)
        request.loginHintToken = replaceIfNotNull(request.loginHintToken, getAndValidateParameter(CibaGrantType.LOGIN_HINT_TOKEN, true));
        request.idTokenHint = replaceIfNotNull(request.idTokenHint, getAndValidateParameter(OIDCLoginProtocol.ID_TOKEN_HINT, true));
        request.loginHint = replaceIfNotNull(request.loginHint, getAndValidateParameter(OIDCLoginProtocol.LOGIN_HINT_PARAM));
        // The binding message is not subject to the generic size limit: it is never stored as is, and the endpoint rejects
        // every value that is not a short plain-text string with invalid_binding_message. Ignoring an oversized value
        // would instead skip that validation and start the authentication without the requested binding message.
        request.bindingMessage = replaceIfNotNull(request.bindingMessage, getParameter(CibaGrantType.BINDING_MESSAGE));
        request.userCode = replaceIfNotNull(request.userCode, getAndRejectOversizedParameter(CibaGrantType.USER_CODE));
        request.requestedExpiry = replaceIfNotNull(request.requestedExpiry, getIntParameter(CibaGrantType.REQUESTED_EXPIRY));

        request.prompt = replaceIfNotNull(request.prompt, getAndValidateParameter(OIDCLoginProtocol.PROMPT_PARAM));
        request.nonce = replaceIfNotNull(request.nonce, getAndValidateParameter(OIDCLoginProtocol.NONCE_PARAM));
        request.maxAge = replaceIfNotNull(request.maxAge, getIntParameter(OIDCLoginProtocol.MAX_AGE_PARAM));
        request.uiLocales = replaceIfNotNull(request.uiLocales, getAndValidateParameter(OIDCLoginProtocol.UI_LOCALES_PARAM));
        request.claims = replaceIfNotNull(request.claims, getAndValidateParameter(OIDCLoginProtocol.CLAIMS_PARAM));

        extractAdditionalReqParams(request.additionalReqParams);
    }

    protected String getAndValidateParameter(String paramName) {
        return getAndValidateParameter(paramName, false, false);
    }

    protected String getAndValidateParameter(String paramName, boolean isTokenParam) {
        return getAndValidateParameter(paramName, isTokenParam, false);
    }

    /**
     * For parameters whose absence changes how the request is processed: the endpoint rejects a request that sends
     * {@code user_code}, and a poll mode client that sends {@code client_notification_token}, only when the parsed value
     * is not {@code null}. Ignoring an oversized value would skip those checks, so it always fails the request.
     */
    protected String getAndRejectOversizedParameter(String paramName) {
        return getAndValidateParameter(paramName, false, true);
    }

    private String getAndValidateParameter(String paramName, boolean isTokenParam, boolean alwaysReject) {
        String paramValue = getParameter(paramName);
        if (paramValue != null) {
            int maxLength = config.getMaxLengthForTheParameter(paramName, isTokenParam);
            if (paramValue.length() > maxLength) {
                if (alwaysReject || rejectOversizedParameters()) {
                    logger.warnf("The size of CIBA parameter '%s' is longer (%d) than allowed (%d). Request not allowed.", paramName, paramValue.length(), maxLength);
                    throw new RuntimeException("The size of parameter '" + paramName + "' is longer than allowed.");
                }
                logger.warnf("The size of CIBA parameter '%s' is longer (%d) than allowed (%d). Ignoring the parameter.", paramName, paramValue.length(), maxLength);
                return null;
            }
        }
        return paramValue;
    }

    /**
     * Whether an oversized known parameter fails the request instead of being ignored. Ignoring is only safe when no
     * other source can supply a value for the same parameter: a parameter dropped from the signed request would
     * otherwise silently fall back to the unsigned value from the form body.
     */
    protected boolean rejectOversizedParameters() {
        return false;
    }

    protected void extractAdditionalReqParams(Map<String, String> additionalReqParams) {
        for (String paramName : keySet()) {
            if (DISABLED_REQ_PARAMS.contains(paramName)) {
                // Never copy reserved names into additional request parameters: they could overwrite
                // internal CIBA authentication request properties on deserialization.
                // Some are required claims of the client's signed request JWT; skip them here.
                // The form-body parser rejects reserved names before calling this method.
                continue;
            }
            if (!KNOWN_REQ_PARAMS.contains(paramName)) {
                String value = getParameter(paramName);
                if (value != null && value.trim().isEmpty()) {
                    value = null;
                }
                // The name is stored like the value, so it is limited in the same way
                if (value != null && value.length() <= ADDITIONAL_REQ_PARAMS_MAX_SIZE && paramName.length() <= ADDITIONAL_REQ_PARAMS_MAX_SIZE) {
                    if (additionalReqParams.size() >= ADDITIONAL_REQ_PARAMS_MAX_MUMBER) {
                        logger.debug("Maximal number of additional OIDC CIBA params (" + ADDITIONAL_REQ_PARAMS_MAX_MUMBER + ") exceeded, ignoring rest of them!");
                        break;
                    }
                    additionalReqParams.put(paramName, value);
                } else {
                    logger.debug("OIDC CIBA additional param ignored because its name or value is empty or longer than " + ADDITIONAL_REQ_PARAMS_MAX_SIZE);
                }
            }

        }
    }

    protected <T> T replaceIfNotNull(T previousVal, T newVal) {
        return newVal==null ? previousVal : newVal;
    }

    protected abstract String getParameter(String paramName);

    protected abstract Integer getIntParameter(String paramName);

    protected abstract Set<String> keySet();

}
