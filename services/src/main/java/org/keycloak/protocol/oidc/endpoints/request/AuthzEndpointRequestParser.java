/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.constants.AdapterConstants;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.utils.StringUtil;

import org.jboss.logging.Logger;

/**
 * This endpoint parser supports, per default, up to
 * {@value org.keycloak.protocol.oidc.OIDCProviderConfig#DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_NUMBER} parameters with each
 * having a name and a value that are each at most {@value org.keycloak.protocol.oidc.OIDCProviderConfig#DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE} characters long.
 * If there are more authentication request parameters, or a parameter name or value is longer
 * than allowed, those parameters are silently ignored.
 * <p>
 * You can toggle the behavior by setting ({@code additionalReqParamsFailFast}) that enables the fail-fast principle.
 * Any request parameter in violation of the configuration results in an
 * error response, e.g.,
 * <ul>
 * <li>for a Pushed Authorization Request (PAR) this results in a JSON response.</li>
 * <li>For openid/auth in an error page with an "Back to Application" button using the client's base URL. (if valid) as redirect target.</li>
 * </ul>
 * The Pushed Authorization Request (PAR) endpoint always uses the fail-fast principle, regardless of this setting.
 *
 * <p>
 * Additionally, ({@code additionalReqParamMaxOverallSize}) can be configured
 * that sets the maximum of size of all additional parameter names and values combined. If not provided, {@link Integer#MAX_VALUE} will be used.
 *
 * @author <a href="mailto:manuel.schallar@prime-sign.com">Manuel Schallar</a>
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public abstract class AuthzEndpointRequestParser {

    private static final Logger logger = Logger.getLogger(AuthzEndpointRequestParser.class);

    protected final OIDCProviderConfig config;
    protected final int additionalReqParamsMaxNumber;
    protected final int additionalReqParamsMaxSize;
    protected final boolean additionalReqParamsFailFast;
    protected final int additionalReqParamsMaxOverallSize;

    public static final String AUTHZ_REQUEST_OBJECT = "ParsedRequestObject";
    public static final String AUTHZ_REQUEST_OBJECT_ENCRYPTED = "EncryptedRequestObject";
    /**
     * Set by the {@code secure-request-object} executor after it has checked the request object for the current
     * authorization request. The baseline {@code nbf} check is skipped only when this is set.
     */
    public static final String SECURE_REQUEST_OBJECT_HANDLED = "SecureRequestObjectHandled";

    /** Set of known protocol GET params not to be stored into additionalReqParams} */
    public static final Set<String> KNOWN_REQ_PARAMS = new HashSet<>();
    static {
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.CLIENT_ID_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.RESPONSE_TYPE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.RESPONSE_MODE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.REDIRECT_URI_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.STATE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.SCOPE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.RESOURCE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.LOGIN_HINT_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.PROMPT_PARAM);
        KNOWN_REQ_PARAMS.add(AdapterConstants.KC_IDP_HINT);
        KNOWN_REQ_PARAMS.add(Constants.KC_ACTION);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.NONCE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.MAX_AGE_PARAM);
        KNOWN_REQ_PARAMS.add(OAuth2Constants.DISPLAY);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.UI_LOCALES_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.REQUEST_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.REQUEST_URI_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.CLAIMS_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.ACR_PARAM);

        // https://tools.ietf.org/html/rfc7636#section-6.1
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.CODE_CHALLENGE_PARAM);
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.CODE_CHALLENGE_METHOD_PARAM);

        // https://datatracker.ietf.org/doc/html/rfc9449#section-12.3
        KNOWN_REQ_PARAMS.add(OIDCLoginProtocol.DPOP_JKT);

        // Those are not OAuth/OIDC parameters, but they should never be added to the additionalRequestParameters
        KNOWN_REQ_PARAMS.add(OAuth2Constants.CLIENT_ASSERTION_TYPE);
        KNOWN_REQ_PARAMS.add(OAuth2Constants.CLIENT_ASSERTION);
        KNOWN_REQ_PARAMS.add(OAuth2Constants.CLIENT_SECRET);
    }

    protected AuthzEndpointRequestParser(KeycloakSession keycloakSession) {
        this(keycloakSession, false);
    }

    /**
     * @param forceFailFast if {@code true}, oversized or excess parameters always fail the request, regardless of the
     *                      configured {@code add-req-params-fail-fast}. Used by endpoints such as PAR that respond directly
     *                      to the caller, so the caller can be told about the error instead of the parameter being
     *                      silently dropped.
     */
    protected AuthzEndpointRequestParser(KeycloakSession keycloakSession, boolean forceFailFast) {
        OIDCLoginProtocol loginProtocol = (OIDCLoginProtocol) keycloakSession.getProvider(LoginProtocol.class, OIDCLoginProtocol.LOGIN_PROTOCOL);
        this.config = loginProtocol.getConfig();
        this.additionalReqParamsMaxNumber = config.getAdditionalReqParamsMaxNumber();
        this.additionalReqParamsMaxSize = config.getAdditionalReqParamsMaxSize();
        this.additionalReqParamsFailFast = forceFailFast || config.isAdditionalReqParamsFailFast(false);
        this.additionalReqParamsMaxOverallSize = config.getAdditionalReqParamsMaxOverallSize();
    }

    public void parseRequest(AuthorizationEndpointRequest request) {
        String clientId = getAndValidateParameter(OIDCLoginProtocol.CLIENT_ID_PARAM);
        if (clientId != null && request.clientId != null && !request.clientId.equals(clientId)) {
            throw new IllegalArgumentException("The client_id parameter doesn't match the one from OIDC 'request' or 'request_uri'");
        }
        if (clientId != null) {
            request.clientId = clientId;
        }

        String responseType = getAndValidateParameter(OIDCLoginProtocol.RESPONSE_TYPE_PARAM);
        validateResponseTypeParameter(responseType, request);
        if (responseType != null) {
            request.responseType = responseType;
        }

        request.responseMode = replaceIfNotNull(request.responseMode, getAndValidateParameter(OIDCLoginProtocol.RESPONSE_MODE_PARAM));
        request.redirectUri = replaceIfNotNull(request.redirectUri, getAndValidateParameter(OIDCLoginProtocol.REDIRECT_URI_PARAM));
        request.state = replaceIfNotNull(request.state, getAndValidateParameter(OIDCLoginProtocol.STATE_PARAM));
        request.scope = replaceIfNotNull(request.scope, getAndValidateParameter(OIDCLoginProtocol.SCOPE_PARAM));
        request.resource = replaceIfNotNull(request.resource, getAndValidateParameter(OIDCLoginProtocol.RESOURCE_PARAM));
        request.loginHint = replaceIfNotNull(request.loginHint, getAndValidateParameter(OIDCLoginProtocol.LOGIN_HINT_PARAM));
        request.prompt = replaceIfNotNull(request.prompt, getAndValidateParameter(OIDCLoginProtocol.PROMPT_PARAM));
        request.idpHint = replaceIfNotNull(request.idpHint, getAndValidateParameter(AdapterConstants.KC_IDP_HINT));
        request.action = replaceIfNotNull(request.action, getAndValidateParameter(Constants.KC_ACTION));
        request.nonce = replaceIfNotNull(request.nonce, getAndValidateParameter(OIDCLoginProtocol.NONCE_PARAM));
        request.maxAge = replaceIfNotNull(request.maxAge, getIntParameter(OIDCLoginProtocol.MAX_AGE_PARAM));
        request.claims = replaceIfNotNull(request.claims, getAndValidateParameter(OIDCLoginProtocol.CLAIMS_PARAM));
        request.acr = replaceIfNotNull(request.acr, getAndValidateParameter(OIDCLoginProtocol.ACR_PARAM));
        request.display = replaceIfNotNull(request.display, getAndValidateParameter(OAuth2Constants.DISPLAY));
        request.uiLocales = replaceIfNotNull(request.uiLocales, getAndValidateParameter(OAuth2Constants.UI_LOCALES_PARAM));

        // https://tools.ietf.org/html/rfc7636#section-6.1
        request.codeChallenge = replaceIfNotNull(request.codeChallenge, getAndValidateParameter(OIDCLoginProtocol.CODE_CHALLENGE_PARAM));
        request.codeChallengeMethod = replaceIfNotNull(request.codeChallengeMethod, getAndValidateParameter(OIDCLoginProtocol.CODE_CHALLENGE_METHOD_PARAM));

        request.dpopJkt = replaceIfNotNull(request.dpopJkt, getAndValidateParameter(OIDCLoginProtocol.DPOP_JKT));

        extractAdditionalReqParams(request.additionalReqParams);
    }

    protected void validateResponseTypeParameter(String responseTypeParameter, AuthorizationEndpointRequest request) {
        if (responseTypeParameter != null && request.responseType != null && !request.responseType.equals(responseTypeParameter)) {
            logger.warnf("The response_type parameter doesn't match the one from OIDC 'request' or 'request_uri'");
            request.setInvalidRequestMessage("Parameter response_type does not match");
        }
    }

    protected void extractAdditionalReqParams(Map<String, String> additionalReqParams) {
        // Size contributed by each stored name, seeded from the entries stored by earlier passes (e.g. the query string
        // before the request object), so the overall limit applies to the whole map, not to a single pass, and a
        // parameter that is replaced is not counted twice.
        Map<String, Integer> sizeByName = new HashMap<>();
        int currentAdditionalReqParamMaxOverallSize = 0;
        for (Map.Entry<String, String> entry : additionalReqParams.entrySet()) {
            int size = entry.getKey().length() + (entry.getValue() == null ? 0 : entry.getValue().length());
            sizeByName.put(entry.getKey(), size);
            currentAdditionalReqParamMaxOverallSize += size;
        }
        // Computed once and then kept in sync on insert, so the check below is O(1) per parameter.
        int nonExemptCount = countNonExempt(additionalReqParams);
        for (String paramName : keySet()) {

          if (KNOWN_REQ_PARAMS.contains(paramName)) {
            logger.debugv("The additional OIDC param ''{0}'' is well known. Continue with the other additional parameters.", paramName);
            continue;
          }

          final String value = getParameter(paramName);

          if (value == null || value.trim().isEmpty()) {
            logger.debugv("The additional OIDC param ''{0}'' ignored because it's value is null or blank.", paramName);
            continue;
          }

          final boolean isNew = !additionalReqParams.containsKey(paramName);
          final boolean countsAgainstLimit = isNew && !isExemptFromAdditionalReqParamsMaxNumber(paramName);

          // Replacing an already stored parameter (e.g. PAR form parameter overridden by the request object) does not
          // increase the count, so only new, non-exempt parameters are checked against the limit.
          if (countsAgainstLimit && nonExemptCount >= additionalReqParamsMaxNumber) {

            if (additionalReqParamsFailFast) {
              logger.debugv("The maximum number of allowed parameters ({0}) is exceeded.", additionalReqParamsMaxNumber);
              throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "The maximum number of allowed parameters (" + additionalReqParamsMaxNumber + ") is exceeded.", Response.Status.BAD_REQUEST);
            } else {
              logger.debugv("The maximum number of allowed parameters ({0}) is exceeded.", additionalReqParamsMaxNumber);
              continue;
            }

          }

          // The name is stored like the value, so it is limited in the same way
          if (paramName.length() > additionalReqParamsMaxSize) {

            if (additionalReqParamsFailFast) {
              logger.debugv("The OIDC additional parameter name is longer ({0}) than allowed ({1}).", paramName.length(), additionalReqParamsMaxSize);
              throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "The OIDC additional parameter name is longer (" + paramName.length() + ") than allowed (" + additionalReqParamsMaxSize + ").", Response.Status.BAD_REQUEST);
            } else {
              logger.debugv("The OIDC additional parameter name is longer ({0}) than allowed ({1}).", paramName.length(), additionalReqParamsMaxSize);
              continue;
            }

          }

          // Sanitize only after the count and name-length checks, so parameters that are discarded by those
          // checks do not incur the cost of regex sanitization.
          final String sanitizedValue = StringUtil.removeControlCharacters(value);

          int paramSize = paramName.length() + sanitizedValue.length();
          int replacedSize = sizeByName.getOrDefault(paramName, 0);
          if (paramSize - replacedSize + currentAdditionalReqParamMaxOverallSize > additionalReqParamsMaxOverallSize) {

            if (additionalReqParamsFailFast) {
              logger.debugv("The OIDC additional parameter '{0}''s size ({1}) exceeds the maximum allowed size of all parameters ({2}).", paramName, paramSize, additionalReqParamsMaxOverallSize);
              throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "The OIDC additional parameter '" + paramName + "'s size (" + paramSize + ") exceeds the maximum allowed size of all parameters (" + additionalReqParamsMaxOverallSize + ").", Response.Status.BAD_REQUEST);
            } else {
              logger.debugv("The OIDC additional parameter '{0}''s size exceeds ({1}) the maximum allowed size of all parameters ({2}).", paramName, paramSize, additionalReqParamsMaxOverallSize);
              continue;
            }

          }

          if (sanitizedValue.length() > additionalReqParamsMaxSize) {

            if (additionalReqParamsFailFast) {
              logger.debugv("The OIDC additional parameter '{0}''s size is longer ({1}) than allowed ({2}).", paramName, sanitizedValue.length(), additionalReqParamsMaxSize);
              throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "The OIDC additional parameter '" + paramName + "'s size is longer (" + sanitizedValue.length() + ") than allowed (" + additionalReqParamsMaxSize + ").", Response.Status.BAD_REQUEST);
            } else {
              logger.debugv("The OIDC additional parameter '{0}''s size is longer ({1}) than allowed ({2}).", paramName, sanitizedValue.length(), additionalReqParamsMaxSize);
              continue;
            }

          }

          logger.debugv("Adding OIDC additional parameter ''{0}'' as additional parameter.", paramName);
          currentAdditionalReqParamMaxOverallSize += paramSize - replacedSize;
          sizeByName.put(paramName, paramSize);
          additionalReqParams.put(paramName, sanitizedValue);
          if (countsAgainstLimit) {
              nonExemptCount++;
          }
        }
    }

    /** Number of stored parameters that count against the maximum number of additional parameters. */
    private int countNonExempt(Map<String, String> additionalReqParams) {
        int count = 0;
        for (String name : additionalReqParams.keySet()) {
            if (!isExemptFromAdditionalReqParamsMaxNumber(name)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Whether the given parameter is not counted against the maximum number of additional parameters. Its name, value
     * and overall size are still validated. By default no parameter is exempt.
     */
    protected boolean isExemptFromAdditionalReqParamsMaxNumber(String paramName) {
        return false;
    }

    protected <T> T replaceIfNotNull(T previousVal, T newVal) {
        return newVal==null ? previousVal : newVal;
    }

    protected String getAndValidateParameter(String paramName) {
        String paramValue = getParameter(paramName);

        if (paramValue != null) {
            paramValue = StringUtil.removeControlCharacters(paramValue);
            int maxLength = config.getMaxLengthForTheParameter(paramName, false);
            if (paramValue.length() > maxLength) {
                logger.warnf("The size of OIDC parameter '%s' size is longer (%d) than allowed (%d). %s", paramName, paramValue.length(), maxLength, additionalReqParamsFailFast ? "Request not allowed." : "Ignoring the parameter.");
                if (additionalReqParamsFailFast) {
                    throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "The size of OIDC parameter '" + paramName + "' is longer than allowed.", Response.Status.BAD_REQUEST);
                } else {
                    return null;
                }
            }
        }

        return paramValue;
    }

    /**
     * Returns the raw value of a request parameter from the source this parser reads (query string, request object,
     * PAR entry, ...). It is called both with the names of the known protocol parameters and with the names returned
     * by {@link #keySet()}.
     *
     * <p>The implementation must expose the same parameters as {@link #keySet()}: a name that is not a request
     * parameter of the source (for example metadata stored next to it) must neither be returned by
     * {@link #keySet()} nor have a value here.
     *
     * @param paramName the parameter name
     * @return the value, or {@code null} if the source does not contain the parameter
     */
    protected abstract String getParameter(String paramName);

    /**
     * Same as {@link #getParameter(String)}, but the value is converted to an {@code Integer}.
     *
     * @param paramName the parameter name
     * @return the value, or {@code null} if the source does not contain the parameter
     */
    protected abstract Integer getIntParameter(String paramName);

    /**
     * Returns the names of all the request parameters present in the source. The iteration order is the order in
     * which they are processed as additional parameters.
     * Names that are not known protocol parameters are candidates for the additional request parameters, so
     * implementations must not include anything that is not a request parameter of the source.
     *
     * @return the parameter names
     */
    protected abstract Set<String> keySet();

}
