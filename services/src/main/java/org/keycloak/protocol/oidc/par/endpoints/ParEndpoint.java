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
 */

package org.keycloak.protocol.oidc.par.endpoints;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import org.keycloak.events.Details;
import org.keycloak.http.HttpRequest;
import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.headers.SecurityHeadersProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolService;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.endpoints.AuthorizationEndpointChecker;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.protocol.oidc.endpoints.request.AuthzEndpointRequestParser;
import org.keycloak.protocol.oidc.endpoints.request.AuthzEndpointRequestParser;
import org.keycloak.protocol.oidc.par.ParResponse;
import org.keycloak.protocol.oidc.par.clientpolicy.context.PushedAuthorizationRequestContext;
import org.keycloak.protocol.oidc.par.endpoints.request.ParEndpointRequestParserProcessor;
import org.keycloak.representations.dpop.DPoP;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.cors.Cors;
import org.keycloak.services.util.DPoPUtil;
import org.keycloak.utils.ProfileHelper;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;

import static org.keycloak.protocol.oidc.OIDCLoginProtocol.REQUEST_URI_PARAM;

/**
 * Pushed Authorization Request endpoint
 */
public class ParEndpoint extends AbstractParEndpoint {

    public static final String PAR_CREATED_TIME = "par.created.time";
    public static final String PAR_DPOP_PROOF_JKT = "par.dpop.proof.jkt";

    /**
     * Metadata that the PAR endpoint stores next to the request parameters. These keys are not request parameters:
     * they are set by the server only, so a request parameter with one of these names is dropped, and the
     * authorization endpoint removes them from the stored entry before parsing the request parameters.
     */
    public static final Set<String> PAR_INTERNAL_KEYS = Set.of(PAR_CREATED_TIME, PAR_DPOP_PROOF_JKT);

    public static final String REQUEST_URI_PREFIX = "urn:ietf:params:oauth:request_uri:";
    public static final int REQUEST_URI_PREFIX_LENGTH = REQUEST_URI_PREFIX.length();
    public static final String CACHE_KEY_PREFIX = "par:";

    private final HttpRequest httpRequest;

    private AuthorizationEndpointRequest authorizationRequest;

    public static UriBuilder parUrl(UriBuilder baseUriBuilder) {
        UriBuilder uriBuilder = OIDCLoginProtocolService.tokenServiceBaseUrl(baseUriBuilder);
        return uriBuilder.path(OIDCLoginProtocolService.class, "resolveExtension").resolveTemplate("extension", ParRootEndpoint.PROVIDER_ID, false).path(ParRootEndpoint.class, "request");
    }

    public ParEndpoint(KeycloakSession session, EventBuilder event) {
        super(session, event);
    this.httpRequest = session.getContext().getHttpRequest();
    }

    @Path("/")
    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response request() {
        ProfileHelper.requireFeature(Profile.Feature.PAR);

        cors = Cors.builder().auth().allowedMethods("POST").auth().exposedHeaders(Cors.ACCESS_CONTROL_ALLOW_METHODS);

        event.event(EventType.PUSHED_AUTHORIZATION_REQUEST);

        checkSsl();
        checkRealm();
        authorizeClient();

        MultivaluedMap<String, String> decodedFormParameters = httpRequest.getDecodedFormParameters();

        if (decodedFormParameters.containsKey(REQUEST_URI_PARAM)) {
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, "It is not allowed to include request_uri to PAR.", Response.Status.BAD_REQUEST);
        }

        // https://datatracker.ietf.org/doc/html/rfc9449#section-10.1
        DPoPUtil.handleDPoPHeader(session, event, cors, null);

        try {
            authorizationRequest = ParEndpointRequestParserProcessor.parseRequest(event, session, client, decodedFormParameters);
        } catch (ErrorResponseException e) {
            // A form parameter violated a parameter limit. This is not a request object failure, even if one was sent.
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, e.getErrorDescription(), Response.Status.BAD_REQUEST);
        } catch (Exception e) {
            if (!decodedFormParameters.containsKey(OIDCLoginProtocol.REQUEST_PARAM)) {
                throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, e.getMessage(), Response.Status.BAD_REQUEST);
            }
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST_OBJECT, e.getMessage(), Response.Status.BAD_REQUEST);
        }

        AuthorizationEndpointChecker checker = new AuthorizationEndpointChecker()
                .event(event)
                .client(client)
                .realm(realm)
                .request(authorizationRequest)
                .session(session);

        try {
            checker.checkRedirectUri();
        } catch (AuthorizationEndpointChecker.AuthorizationCheckException ex) {
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Invalid parameter: redirect_uri", Response.Status.BAD_REQUEST);
        }

        try {
            checker.checkResponseType();
        } catch (AuthorizationEndpointChecker.AuthorizationCheckException ex) {
            if (ex.getError().equals(OAuthErrorException.UNSUPPORTED_RESPONSE_TYPE)) {
                throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Unsupported response type", Response.Status.BAD_REQUEST);
            } else {
                ex.throwAsCorsErrorResponseException(cors);
            }
        }

        try {
            checker.checkValidScope();
        } catch (AuthorizationEndpointChecker.AuthorizationCheckException ex) {
            // PAR throws this as "invalid_request" error
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, ex.getErrorDescription(), Response.Status.BAD_REQUEST);
        }

        try {
            checker.checkInvalidRequestMessage();
            checker.checkOIDCRequest();
            checker.checkOIDCParams();
            checker.checkPKCEParams();
            checker.checkParDPoPParams();
        } catch (AuthorizationEndpointChecker.AuthorizationCheckException ex) {
            ex.throwAsCorsErrorResponseException(cors);
        }

        try {
            session.clientPolicy().triggerOnEvent(new PushedAuthorizationRequestContext(authorizationRequest, decodedFormParameters));
        } catch (ClientPolicyException cpe) {
            event.detail(Details.REASON, Details.CLIENT_POLICY_ERROR);
            event.detail(Details.CLIENT_POLICY_ERROR, cpe.getError());
            event.detail(Details.CLIENT_POLICY_ERROR_DETAIL, cpe.getErrorDetail());
            event.error(cpe.getError());
            throw throwErrorResponseException(cpe.getError(), cpe.getErrorDetail(), Response.Status.BAD_REQUEST);
        }

        OIDCLoginProtocol loginProtocol = (OIDCLoginProtocol) session.getProvider(LoginProtocol.class, OIDCLoginProtocol.LOGIN_PROTOCOL);
        OIDCProviderConfig oidcConfig = loginProtocol.getConfig();

        Map<String, String> params;
        try {
            params = flattenDecodedFormParametersToParamsMap(authorizationRequest, decodedFormParameters, oidcConfig);
        } catch (IllegalArgumentException e) {
            throw throwErrorResponseException(OAuthErrorException.INVALID_REQUEST, e.getMessage(), Response.Status.BAD_REQUEST);
        }

        String key = SecretGenerator.getInstance().generateSecureID();
        String requestUri = REQUEST_URI_PREFIX + key;

        int expiresIn = realm.getParPolicy().getRequestUriLifespan();

        params.put(PAR_CREATED_TIME, String.valueOf(System.currentTimeMillis()));
        // If DPoP Proof exists, its public key needs to be matched with the one with Token Request afterward
        DPoP dpop = session.getAttribute(DPoPUtil.DPOP_SESSION_ATTRIBUTE, DPoP.class);
        if (dpop != null) {
            params.put(PAR_DPOP_PROOF_JKT, dpop.getThumbprint());
        }

        SingleUseObjectProvider singleUseStore = session.singleUseObjects();
        singleUseStore.put(CACHE_KEY_PREFIX + key, expiresIn, params);

        ParResponse parResponse = new ParResponse(requestUri, expiresIn);

        session.getProvider(SecurityHeadersProvider.class).options().allowEmptyContentType();
        return cors.add(Response.status(Response.Status.CREATED)
                .entity(parResponse)
                .type(MediaType.APPLICATION_JSON_TYPE));
    }

    private static final Set<String> IGNORED_PAR_PARAMS = Set.of(
            OAuth2Constants.CLIENT_ASSERTION_TYPE,
            OAuth2Constants.CLIENT_ASSERTION,
            OAuth2Constants.CLIENT_SECRET,
            OIDCLoginProtocol.REQUEST_URI_PARAM
    );

    /**
     * Builds the flat {@code Map<String, String>} persisted in the single-use object store: the raw values of the
     * recognized {@link AuthzEndpointRequestParser#KNOWN_REQ_PARAMS} (the authorization endpoint re-parses them, and
     * request object values must take precedence over direct ones, so the parsed fields cannot be stored instead),
     * plus the raw values of the additional parameters collected in {@link AuthorizationEndpointRequest#getAdditionalReqParams()}.
     * Unrecognized raw form parameters are never copied, which bounds what an attacker can persist in the cache.
     *
     * <p>The PAR parsers are always fail-fast, so by the time this runs they have already rejected
     * oversized known parameters (except {@code request}) and invalid additional
     * parameters (name, value and overall size). Only the following is checked here:
     * <ul>
     *   <li>the raw stored value of each known parameter and validated additional parameter is checked against its
     *       length limit (the {@code request} object, which the parser does not size-check, against the token
     *       parameter length). This is needed because the parser measures the value after sanitization, while the raw
     *       value is what gets stored;</li>
     *   <li>additional parameters named like one of the {@link #PAR_INTERNAL_KEYS} are silently dropped, as these
     *       are set by the server afterwards and read back as trusted metadata by the authorization endpoint;</li>
     *   <li>the aggregate length of all stored names and values is limited to
     *       {@code config.getAdditionalReqParamsMaxOverallSize()}. The parser applies that limit to additional
     *       parameters only, and separately to the query string and the request object.</li>
     * </ul>
     *
     * @param authorizationRequest the parsed request produced by {@link ParEndpointRequestParserProcessor}
     * @param decodedFormParameters form parameters sent in request body
     * @param config provider config supplying guard limits
     * @return map containing only the parameters to store
     * @throws IllegalArgumentException if a size guard is violated; the caller is responsible for
     *     converting this into a CORS-aware error response via
     *     {@link AbstractParEndpoint#throwErrorResponseException}
     */
    static Map<String, String> flattenDecodedFormParametersToParamsMap(
            AuthorizationEndpointRequest authorizationRequest,
            MultivaluedMap<String, String> decodedFormParameters,
            OIDCProviderConfig config) {

        Map<String, String> params = new HashMap<>();

        // Looking the names up (instead of iterating the form) means an alias such as "sta\rte" is never stored
        for (String name : AuthzEndpointRequestParser.KNOWN_REQ_PARAMS) {
            String value = decodedFormParameters == null || IGNORED_PAR_PARAMS.contains(name)
                    ? null : decodedFormParameters.getFirst(name);
            if (value != null) {
                // The raw value is stored, so that the authorization endpoint sanitizes it exactly once, as the PAR
                // parser did when validating it. Sanitizing here as well would change the value between validation
                // and consumption, because the sanitization of known parameters is not idempotent. The parser
                // length-checks the value after sanitization, so the raw value stored here must be checked again.
                int maxLength = config.getMaxLengthForTheParameter(name, OIDCLoginProtocol.REQUEST_PARAM.equals(name));
                if (value.length() > maxLength) {
                    throw new IllegalArgumentException(
                            "PAR parameter '" + name + "' value exceeds the maximum allowed length of " + maxLength + " characters.");
                }
                params.put(name, value);
            }
        }

        if (authorizationRequest != null && authorizationRequest.getAdditionalReqParams() != null) {
            for (Map.Entry<String, String> entry : authorizationRequest.getAdditionalReqParams().entrySet()) {
                String name = entry.getKey();
                if (PAR_INTERNAL_KEYS.contains(name)) {
                    continue;
                }
                String rawValue = decodedFormParameters == null ? null : decodedFormParameters.getFirst(name);
                String valueToStore = rawValue != null ? rawValue : entry.getValue();
                int maxLength = config.getAdditionalReqParamsMaxSize();
                if (valueToStore.length() > maxLength) {
                    throw new IllegalArgumentException(
                            "PAR parameter '" + name + "' value exceeds the maximum allowed length of " + maxLength + " characters.");
                }
                params.put(name, valueToStore);
            }
        }

        int maxOverallSize = config.getAdditionalReqParamsMaxOverallSize();
        long totalSize = 0;
        for (var entry : params.entrySet()) {
            totalSize += entry.getKey().length() + entry.getValue().length();
        }
        if (totalSize > maxOverallSize) {
            throw new IllegalArgumentException(
                    "PAR request parameters exceed the maximum aggregate size of " + maxOverallSize + " characters.");
        }

        return params;
    }

}
