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
package org.keycloak.broker.oidc;

import java.io.IOException;
import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.broker.provider.AbstractIdentityProvider;
import org.keycloak.broker.provider.AuthenticationRequest;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.ExchangeExternalToken;
import org.keycloak.broker.provider.ExchangeTokenToIdentityProviderToken;
import org.keycloak.broker.provider.IdentityBrokerException;
import org.keycloak.broker.provider.UserAuthenticationIdentityProvider;
import org.keycloak.broker.provider.util.IdentityBrokerState;
import org.keycloak.common.ClientConnection;
import org.keycloak.common.util.KeycloakUriBuilder;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.MacSignatureSignerContext;
import org.keycloak.crypto.SignatureProvider;
import org.keycloak.crypto.SignatureSignerContext;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.http.HttpRequest;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpRequest;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jwk.RSAPublicJWK;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.AccessTokenIntrospectionProviderFactory;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolService;
import org.keycloak.protocol.oidc.TokenExchangeContext;
import org.keycloak.protocol.oidc.TokenExchangeProvider;
import org.keycloak.protocol.oidc.endpoints.AuthorizationEndpoint;
import org.keycloak.protocol.oidc.endpoints.TokenIntrospectionEndpoint;
import org.keycloak.protocol.oidc.utils.JWKSServerUtils;
import org.keycloak.protocol.oidc.utils.PkceUtils;
import org.keycloak.representations.AccessTokenResponse;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.oidc.TokenMetadataRepresentation;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.ClientSessionCode;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.resources.RealmsResource;
import org.keycloak.services.util.DPoPUtil;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.urls.UrlType;
import org.keycloak.util.Booleans;
import org.keycloak.util.DPoPGenerator;
import org.keycloak.util.JsonSerialization;
import org.keycloak.utils.JsonUtils;
import org.keycloak.utils.StringUtil;
import org.keycloak.vault.VaultStringSecret;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jboss.logging.Logger;

/**
 * @author Pedro Igor
 */
public abstract class AbstractOAuth2IdentityProvider<C extends OAuth2IdentityProviderConfig> extends AbstractIdentityProvider<C> implements ExchangeTokenToIdentityProviderToken, ExchangeExternalToken {
    protected static final Logger logger = Logger.getLogger(AbstractOAuth2IdentityProvider.class);

    public static final String OAUTH2_GRANT_TYPE_REFRESH_TOKEN = "refresh_token";
    public static final String OAUTH2_GRANT_TYPE_AUTHORIZATION_CODE = "authorization_code";

    public static final String FEDERATED_REFRESH_TOKEN = "FEDERATED_REFRESH_TOKEN";
    public static final String FEDERATED_TOKEN_EXPIRATION = "FEDERATED_TOKEN_EXPIRATION";

    private static final String BROKER_STATE_PARAM = "BROKER_STATE";
    private static final String DPOP_NONCE_KEY_PREFIX = "kc.brokering.dpop.nonce.";
    private static final String DPOP_NONCE_NOTE = "nonce";
    // limits exp to 60 minutes after nbf
    // https://openid.net/specs/fapi-message-signing-2_0-final.html
    private static final int REQUEST_OBJECT_MAX_LIFESPAN = 3600;

    protected String getFederatedRefreshTokenKey() {
        return FEDERATED_REFRESH_TOKEN + ":" + getConfig().getAlias();
    }

    protected String getFederatedTokenExpirationKey() {
        return FEDERATED_TOKEN_EXPIRATION + ":" + getConfig().getAlias();
    }

    protected String getFederatedIdTokenKey() {
        return OIDCIdentityProvider.FEDERATED_ID_TOKEN + ":" + getConfig().getAlias();
    }

    protected String getFederatedRefreshToken(UserSessionModel userSession) {
        return getFederatedTokenNote(userSession, getFederatedRefreshTokenKey(), FEDERATED_REFRESH_TOKEN);
    }

    protected String getFederatedTokenExpiration(UserSessionModel userSession) {
        return getFederatedTokenNote(userSession, getFederatedTokenExpirationKey(), FEDERATED_TOKEN_EXPIRATION);
    }

    protected String getFederatedIdToken(UserSessionModel userSession) {
        return getFederatedTokenNote(userSession, getFederatedIdTokenKey(), OIDCIdentityProvider.FEDERATED_ID_TOKEN);
    }

    protected void setFederatedRefreshToken(UserSessionModel userSession, String token) {
        userSession.setNote(getFederatedRefreshTokenKey(), token);
    }

    protected void setFederatedRefreshToken(AuthenticationSessionModel authSession, String token) {
        authSession.setUserSessionNote(getFederatedRefreshTokenKey(), token);
    }

    protected void setFederatedTokenExpiration(UserSessionModel userSession, String value) {
        userSession.setNote(getFederatedTokenExpirationKey(), value);
    }

    protected void setFederatedTokenExpiration(AuthenticationSessionModel authSession, String value) {
        authSession.setUserSessionNote(getFederatedTokenExpirationKey(), value);
    }

    protected void setFederatedIdToken(UserSessionModel userSession, String token) {
        userSession.setNote(getFederatedIdTokenKey(), token);
    }

    protected void setFederatedIdToken(AuthenticationSessionModel authSession, String token) {
        authSession.setUserSessionNote(getFederatedIdTokenKey(), token);
    }

    public static final String ACCESS_DENIED = "access_denied";
    protected static ObjectMapper mapper = JsonSerialization.plainMapper;

    public static final String OAUTH2_PARAMETER_ACCESS_TOKEN = "access_token";
    public static final String OAUTH2_PARAMETER_SCOPE = "scope";
    public static final String OAUTH2_PARAMETER_STATE = "state";
    public static final String OAUTH2_PARAMETER_RESPONSE_TYPE = "response_type";
    public static final String OAUTH2_PARAMETER_REDIRECT_URI = "redirect_uri";
    public static final String OAUTH2_PARAMETER_CODE = "code";
    public static final String OAUTH2_PARAMETER_CLIENT_ID = "client_id";
    public static final String OAUTH2_PARAMETER_CLIENT_SECRET = "client_secret";
    public static final String OAUTH2_PARAMETER_GRANT_TYPE = "grant_type";

    private static final String BROKER_CODE_CHALLENGE_PARAM = "BROKER_CODE_CHALLENGE";
    private static final String BROKER_CODE_CHALLENGE_METHOD_PARAM = "BROKER_CODE_CHALLENGE_METHOD";

    public static final String ACCESS_TOKEN_EXPIRATION = "accessTokenExpiration";

    public AbstractOAuth2IdentityProvider(KeycloakSession session, C config) {
        super(session, config);

        if (config.getDefaultScope() == null || config.getDefaultScope().isEmpty()) {
            config.setDefaultScope(getDefaultScopes());
        }
    }

    @Override
    public Object callback(RealmModel realm, AuthenticationCallback callback, EventBuilder event) {
        return new Endpoint(callback, realm, event, this);
    }

    @Override
    public Response performLogin(AuthenticationRequest request) {
        try {
            return Response.seeOther(createAuthorizationUrl(request)).build();
        } catch (Exception e) {
            throw new IdentityBrokerException("Could not create authentication request.", e);
        }
    }

    protected URI createAuthorizationUrl(AuthenticationRequest request) throws IOException {
        Map<String, String> parameters = new LinkedHashMap<>();
        addAuthorizationParameters(request, parameters);

        boolean par = getConfig().isPushedAuthorizationRequestsEnabled();
        if (getConfig().isRequestObjectEnabled()) {
            parameters = toRequestObjectParameters(parameters, par);
        }
        return par ? pushAuthorizationRequest(parameters) : authorizationUrlWith(parameters);
    }

    /**
     * This is a custom variant of {@link AccessTokenResponse} which avoid primitives that would auto-add zero values
     * to the original responses. It also allows accessTokenExpiration to be handled as a long value.
     */
    public static class OAuthResponse {
        @JsonProperty(OAuth2Constants.ACCESS_TOKEN)
        protected String token;

        @JsonProperty(OAuth2Constants.EXPIRES_IN)
        protected Long expiresIn;

        @JsonProperty(OAuth2Constants.REFRESH_TOKEN)
        protected String refreshToken;

        @JsonProperty("refresh_expires_in")
        protected Long refreshExpiresIn;

        @JsonProperty(OAuth2Constants.ID_TOKEN)
        protected String idToken;

        @JsonProperty(ACCESS_TOKEN_EXPIRATION)
        protected Long accessTokenExpiration;

        protected Map<String, Object> otherClaims = new HashMap<>();

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public Long getExpiresIn() {
            return expiresIn;
        }

        public void setExpiresIn(Long expiresIn) {
            this.expiresIn = expiresIn;
        }

        public String getRefreshToken() {
            return refreshToken;
        }

        public void setRefreshToken(String refreshToken) {
            this.refreshToken = refreshToken;
        }

        public Long getRefreshExpiresIn() {
            return refreshExpiresIn;
        }

        public void setRefreshExpiresIn(Long refreshExpiresIn) {
            this.refreshExpiresIn = refreshExpiresIn;
        }

        public String getIdToken() {
            return idToken;
        }

        public void setIdToken(String idToken) {
            this.idToken = idToken;
        }

        public Long getAccessTokenExpiration() {
            return accessTokenExpiration;
        }

        public void setAccessTokenExpiration(Long accessTokenExpiration) {
            this.accessTokenExpiration = accessTokenExpiration;
        }

        @JsonAnyGetter
        public Map<String, Object> getOtherClaims() {
            return otherClaims;
        }

        @JsonAnySetter
        public void setOtherClaims(String name, Object value) {
            otherClaims.put(name, value);
        }

    }

    /**
     * Replaces the parameters with a signed request object
     * (<a href="https://datatracker.ietf.org/doc/html/rfc9101">RFC 9101</a>). With PAR only the client ID goes along
     * with it (<a href="https://datatracker.ietf.org/doc/html/rfc9126#section-3">RFC 9126 section 3</a>). Without PAR
     * the response type and scope are repeated for
     * <a href="https://openid.net/specs/openid-connect-core-1_0.html#RequestObject">OIDC Core 6.1</a>.
     */
    private Map<String, String> toRequestObjectParameters(Map<String, String> parameters, boolean par) {
        Map<String, String> requestObjectParameters = new LinkedHashMap<>();
        requestObjectParameters.put(OAUTH2_PARAMETER_CLIENT_ID, getConfig().getClientId());
        if (!par) {
            requestObjectParameters.put(OAUTH2_PARAMETER_RESPONSE_TYPE, parameters.get(OAUTH2_PARAMETER_RESPONSE_TYPE));
            requestObjectParameters.put(OAUTH2_PARAMETER_SCOPE, parameters.get(OAUTH2_PARAMETER_SCOPE));
        }
        requestObjectParameters.put(OIDCLoginProtocol.REQUEST_PARAM, createRequestObject(parameters));
        return requestObjectParameters;
    }

    private String createRequestObject(Map<String, String> parameters) {
        JsonWebToken requestObject = new JsonWebToken();
        // RFC 9101 section 4 does not allow request and request_uri in a request object
        parameters.entrySet().stream()
                .filter(entry -> !OIDCLoginProtocol.REQUEST_PARAM.equals(entry.getKey())
                        && !OIDCLoginProtocol.REQUEST_URI_PARAM.equals(entry.getKey()))
                .forEach(entry -> requestObject.setOtherClaims(entry.getKey(), toRequestObjectClaim(entry.getKey(), entry.getValue())));
        requestObject.id(SecretGenerator.getInstance().generateSecureID());
        requestObject.issuer(getConfig().getClientId());
        requestObject.audience(getConfig().getIssuer());
        requestObject.issuedNow();
        requestObject.nbf(requestObject.getIat());
        int lifespan = Math.min(session.getContext().getRealm().getAccessCodeLifespan(), REQUEST_OBJECT_MAX_LIFESPAN);
        requestObject.exp(requestObject.getIat() + lifespan);

        String alg = getConfig().getRequestObjectSigningAlg();
        return new JWSBuilder().type(OAuth2Constants.REQUEST_OBJECT_JWT_HEADER_TYPE).jsonContent(requestObject)
                .sign(session.getProvider(SignatureProvider.class, alg).signer());
    }

    private URI authorizationUrlWith(Map<String, String> parameters) {
        // jakarta UriBuilder#queryParam would read braces in values such as claims as template variables
        KeycloakUriBuilder uriBuilder = KeycloakUriBuilder.fromUri(getConfig().getAuthorizationUrl());
        parameters.forEach(uriBuilder::queryParam);
        return uriBuilder.build();
    }

    // OIDC Core defines max_age as a number and claims as a JSON object
    // the other parameters are strings
    // https://openid.net/specs/openid-connect-core-1_0.html#RequestObject
    private static Object toRequestObjectClaim(String name, String value) {
        try {
            if (OIDCLoginProtocol.MAX_AGE_PARAM.equals(name)) {
                return Long.valueOf(value);
            }
            if (OIDCLoginProtocol.CLAIMS_PARAM.equals(name)) {
                return mapper.readTree(value);
            }
        } catch (IOException | NumberFormatException e) {
            logger.debugf("Sending %s as a string as it is not valid: %s", name, e.getMessage());
        }
        return value;
    }

    /**
     * Pushes the authorization request (<a href="https://datatracker.ietf.org/doc/html/rfc9126">RFC 9126</a>) and
     * returns an authorization URL that references it.
     */
    protected URI pushAuthorizationRequest(Map<String, String> parameters) throws IOException {
        String parUrl = getConfig().getPushedAuthorizationRequestUrl();
        if (StringUtil.isBlank(parUrl)) {
            throw new IdentityBrokerException("Pushed authorization requests are enabled but no pushed authorization request endpoint is configured");
        }

        // the DPoP proof binds the authorization code to the key
        // https://datatracker.ietf.org/doc/html/rfc9449#section-10
        try (SimpleHttpResponse response = sendRequest(() -> {
            SimpleHttpRequest parRequest = SimpleHttp.create(session).doPost(parUrl);
            parameters.forEach(parRequest::param);
            return authenticateTokenRequest(parRequest);
        }, null)) {
            int status = response.getStatus();
            String body = response.asString();
            if (status != Response.Status.CREATED.getStatusCode() && status != Response.Status.OK.getStatusCode()) {
                throw new IdentityBrokerException("Unexpected response from pushed authorization request endpoint " + parUrl
                        + ". status=" + status + ", response=" + body);
            }
            JsonNode requestUri = asJsonNode(body).get(OIDCLoginProtocol.REQUEST_URI_PARAM);
            if (requestUri == null || requestUri.asText().isBlank()) {
                throw new IdentityBrokerException("The pushed authorization request endpoint " + parUrl + " did not return a request_uri");
            }
            Map<String, String> redirectParameters = new LinkedHashMap<>();
            redirectParameters.put(OAUTH2_PARAMETER_CLIENT_ID, getConfig().getClientId());
            redirectParameters.put(OIDCLoginProtocol.REQUEST_URI_PARAM, requestUri.asText());
            return authorizationUrlWith(redirectParameters);
        }
    }

    @Override
    public Response retrieveToken(KeycloakSession session, FederatedIdentityModel identity) {
        try {
            if (identity.getToken().startsWith("{")) {
                OAuthResponse previousResponse = JsonSerialization.readValue(identity.getToken(), OAuthResponse.class);
                Long exp = previousResponse.getAccessTokenExpiration();
                if (needsRefresh(exp) && previousResponse.getRefreshToken() != null) {
                    OAuthResponse newResponse = refreshToken(previousResponse, session);
                    if (newResponse.getExpiresIn() != null && newResponse.getExpiresIn() > 0) {
                        long accessTokenExpiration = Time.currentTime() + newResponse.getExpiresIn();
                        newResponse.setAccessTokenExpiration(accessTokenExpiration);
                    }
                    identity.setToken(JsonSerialization.writeValueAsString(newResponse));
                }
            }
        } catch (IOException | IdentityBrokerException e) {
            ErrorRepresentation error = new ErrorRepresentation();
            error.setErrorMessage("Unable to refresh token");
            throw new WebApplicationException("Unable to refresh token", e,
                    Response.status(Response.Status.BAD_GATEWAY).entity(error).type(MediaType.APPLICATION_JSON).build());
        }
        return Response.ok(identity.getToken()).type(MediaType.APPLICATION_JSON).build();
    }

    private boolean needsRefresh(Long exp) {
        return exp != null && exp != 0 && exp <= Time.currentTime() + getConfig().getMinValidityToken();
    }

    private Long parseTokenExpiration(String expirationNote) {
        if (expirationNote == null || expirationNote.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(expirationNote);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private OAuthResponse doTokenRefresh(EventBuilder event, OAuthResponse previousResponse) {
        OAuthResponse newResponse;
        try {
            newResponse = refreshToken(previousResponse, session);
        } catch (WebApplicationException e) {
            logger.debugf(e, "Failed to refresh token from %s", getConfig().getAlias());
            if (event != null) {
                event.detail(Details.REASON, "requested_issuer token expired");
                event.error(Errors.INVALID_TOKEN);
            }
            return null;
        } catch (IOException e) {
            // Transient failure (network error, timeout, malformed response). Don't discard the
            // stored refresh token for this, since the IdP hasn't actually rejected it.
            throw new IdentityBrokerException("Failed to refresh external token from " + getConfig().getAlias() + ": " + e.getMessage(), e);
        }
        if (newResponse.getExpiresIn() != null && newResponse.getExpiresIn() > 0) {
            newResponse.setAccessTokenExpiration(Time.currentTime() + newResponse.getExpiresIn());
        } else {
            newResponse.setAccessTokenExpiration(0L);
            logger.debugf("Refreshed token from %s has no expiration info", getConfig().getAlias());
        }
        return newResponse;
    }

    private OAuthResponse refreshToken(OAuthResponse previousResponse, KeycloakSession session) throws IOException {
        try (VaultStringSecret vaultStringSecret = session.vault().getStringSecret(getConfig().getClientSecret())) {
            try (SimpleHttpResponse refreshTokenResponse = sendRequest(() -> getRefreshTokenRequest(session,
                    previousResponse.getRefreshToken(), getConfig().getClientId(), vaultStringSecret.get().orElse(getConfig().getClientSecret())), null)) {
                int status = refreshTokenResponse.getStatus();
                String response = refreshTokenResponse.asString();
                String errorCode = extractOAuthErrorCode(response);

                // invalid_grant definitively indicates that the refresh token is unusable, so convert it
                // to an expired-token response; other errors are propagated as transient/configuration failures.
                if (OAuthErrorException.INVALID_GRANT.equals(errorCode)) {
                    throw new WebApplicationException("Refresh token request to " + getConfig().getAlias() + " was rejected with HTTP status " + status + " and error '" + errorCode + "'",
                            Response.status(Response.Status.BAD_GATEWAY).entity(errorRepresentation()).type(MediaType.APPLICATION_JSON).build());
                }
                // Any other non-2xx response - with or without a recognizable OAuth error body (invalid_client,
                // unauthorized_client, a 429/5xx outage, an opaque proxy error page, ...) - may reflect a
                // transient/config issue rather than a dead refresh token, so don't destroy stored state for it,
                // and don't treat it as a successful token response either.
                if (status < 200 || status >= 300) {
                    throw new IdentityBrokerException("Refresh token request to " + getConfig().getAlias() + " failed with HTTP status " + status
                            + (errorCode != null ? " and error '" + errorCode + "'" : ""));
                }
                if (StringUtil.isBlank(response)) {
                    throw new IdentityBrokerException("Refresh token response from " + getConfig().getAlias() + " (HTTP status " + status + ") did not contain an access token");
                }
                OAuthResponse newResponse = JsonSerialization.readValue(response, OAuthResponse.class);

                if (newResponse == null || StringUtil.isBlank(newResponse.getToken())) {
                    // No explicit error reported, so this doesn't prove the refresh token is invalid - treat as transient.
                    throw new IdentityBrokerException("Refresh token response from " + getConfig().getAlias() + " (HTTP status " + status + ") did not contain an access token");
                }

                verifyTokenType((String) newResponse.getOtherClaims().get(OAuth2Constants.TOKEN_TYPE));

                if (newResponse.getRefreshToken() == null && previousResponse.getRefreshToken() != null) {
                    newResponse.setRefreshToken(previousResponse.getRefreshToken());
                    newResponse.setRefreshExpiresIn(previousResponse.getRefreshExpiresIn());
                }
                if (newResponse.getIdToken() == null && previousResponse.getIdToken() != null) {
                    newResponse.setIdToken(previousResponse.getIdToken());
                }
                return newResponse;
            }
        }
    }

    private static ErrorRepresentation errorRepresentation() {
        ErrorRepresentation error = new ErrorRepresentation();
        error.setErrorMessage("Unable to refresh token");
        return error;
    }

    private String extractOAuthErrorCode(String response) {
        if (StringUtil.isBlank(response)) {
            return null;
        }
        try {
            // Parsed as a generic tree, not bound to OAuth2ErrorRepresentation, since IdPs may include
            // extension fields (e.g. error_uri) that would otherwise fail strict POJO deserialization
            // and hide a legitimate error code such as invalid_grant.
            return getJsonProperty(asJsonNode(response), OAuth2Constants.ERROR);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public Response retrieveToken(KeycloakSession session, FederatedIdentityModel identity, UserSessionModel userSession, UserModel user) {
        UriInfo uriInfo = session.getContext().getUri();
        Response response = null;
        if (userSession != null && getConfig().isStoreTokenInSession()) {
            // use the session if present and configured to be used, only in V2
            String federatedAccessToken = getFederatedAccessToken(userSession);
            if (federatedAccessToken != null) {
                response = exchangeSessionToken(uriInfo, null, null, userSession, user);
                if (Response.Status.Family.familyOf(response.getStatus()) == Response.Status.Family.SUCCESSFUL) {
                    return response;
                }
            }
        }

        if (Booleans.isTrue(getConfig().isStoreToken())) {
            response = exchangeStoredToken(uriInfo, null, null, userSession, user);
        }

        if (response == null) {
            return exchangeErrorResponse(uriInfo, null, userSession, "token_expired", "No token stored.");
        }

        return response;
    }

    protected SimpleHttpRequest getRefreshTokenRequest(KeycloakSession session, String refreshToken, String clientId, String clientSecret) {
        SimpleHttpRequest refreshTokenRequest = SimpleHttp.create(session).doPost(getConfig().getTokenUrl())
                .param(OAUTH2_GRANT_TYPE_REFRESH_TOKEN, refreshToken)
                .param(OAUTH2_PARAMETER_GRANT_TYPE, OAUTH2_GRANT_TYPE_REFRESH_TOKEN);
        return authenticateTokenRequest(refreshTokenRequest);
    }

    @Override
    public C getConfig() {
        return super.getConfig();
    }

    protected String extractTokenFromResponse(String response, String tokenName) {
        if(response == null)
            return null;

        if (response.startsWith("{")) {
            try {
                JsonNode node = mapper.readTree(response);
                if(node.has(tokenName)){
                    String s = node.get(tokenName).textValue();
                    if(s == null || s.trim().isEmpty())
                        return null;
                    return s;
                } else {
                    return null;
                }
            } catch (IOException e) {
                throw new IdentityBrokerException("Could not extract token [" + tokenName + "] from response [" + response + "] due: " + e.getMessage(), e);
            }
        } else {
            Matcher matcher = Pattern.compile(tokenName + "=([^&]+)").matcher(response);

            if (matcher.find()) {
                return matcher.group(1);
            }
        }

        return null;
    }

    @Override
    public Response exchangeFromToken(UriInfo uriInfo, EventBuilder event, ClientModel authorizedClient, UserSessionModel tokenUserSession, UserModel tokenSubject, MultivaluedMap<String, String> params) {
        // check to see if we have a token exchange in session
        // in other words check to see if this session was created by an external exchange
        Response tokenResponse = hasExternalExchangeToken(event, tokenUserSession, params);
        if (tokenResponse != null) return tokenResponse;

        // going further we only support access token type?  Why?
        String requestedType = params.getFirst(OAuth2Constants.REQUESTED_TOKEN_TYPE);
        if (requestedType != null && !requestedType.equals(OAuth2Constants.ACCESS_TOKEN_TYPE)) {
            event.detail(Details.REASON, "requested_token_type unsupported");
            event.error(Errors.INVALID_REQUEST);
            return exchangeUnsupportedRequiredType();
        }
        if (Booleans.isFalse(getConfig().isStoreToken())) {
            // if token isn't stored, we need to see if this session has been linked
            String brokerId = tokenUserSession.getNote(Details.IDENTITY_PROVIDER);
            brokerId = brokerId == null ? tokenUserSession.getNote(UserAuthenticationIdentityProvider.EXTERNAL_IDENTITY_PROVIDER) : brokerId;
            if (brokerId == null || !brokerId.equals(getConfig().getAlias())) {
                event.detail(Details.REASON, "requested_issuer has not linked");
                event.error(Errors.INVALID_REQUEST);
                return exchangeNotLinkedNoStore(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
            }
            return exchangeSessionToken(uriInfo, event, authorizedClient, tokenUserSession, tokenSubject);
        } else {
            return exchangeStoredToken(uriInfo, event, authorizedClient, tokenUserSession, tokenSubject);
        }
    }

    /**
     * check to see if we have a token exchange in session
     * in other words check to see if this session was created by an external exchange
     * @param tokenUserSession
     * @param params
     * @return
     */
    protected Response hasExternalExchangeToken(EventBuilder event, UserSessionModel tokenUserSession, MultivaluedMap<String, String> params) {
        if (getConfig().getAlias().equals(tokenUserSession.getNote(OIDCIdentityProvider.EXCHANGE_PROVIDER))) {
            String requestedType = params.getFirst(OAuth2Constants.REQUESTED_TOKEN_TYPE);
            if ((requestedType == null || requestedType.equals(OAuth2Constants.ACCESS_TOKEN_TYPE))) {
                String accessToken = getFederatedAccessToken(tokenUserSession);
                if (accessToken != null) {
                    AccessTokenResponse tokenResponse = new AccessTokenResponse();
                    tokenResponse.setToken(accessToken);
                    return buildTokenResponse(session.getContext().getUri(), event, null, tokenUserSession, tokenResponse, OAuth2Constants.ACCESS_TOKEN_TYPE);
                }
            } else if (OAuth2Constants.ID_TOKEN_TYPE.equals(requestedType)) {
                String idToken = getFederatedIdToken(tokenUserSession);
                if (idToken != null) {
                    AccessTokenResponse tokenResponse = new AccessTokenResponse();
                    tokenResponse.setToken(null);
                    tokenResponse.setIdToken(idToken);
                    tokenResponse.setRefreshToken(null);
                    tokenResponse.setRefreshExpiresIn(0);
                    tokenResponse.setExpiresIn(0);
                    tokenResponse.getOtherClaims().clear();
                    tokenResponse.getOtherClaims().put(OAuth2Constants.ISSUED_TOKEN_TYPE, OAuth2Constants.ID_TOKEN_TYPE);
                    event.success();
                    return Response.ok(tokenResponse).type(MediaType.APPLICATION_JSON_TYPE).build();
                }

            }

        }
        return null;
    }

    protected Response exchangeStoredToken(UriInfo uriInfo, EventBuilder event, ClientModel authorizedClient, UserSessionModel tokenUserSession, UserModel tokenSubject) {
        RealmModel realm = authorizedClient != null ? authorizedClient.getRealm() : session.getContext().getRealm();
        FederatedIdentityModel model = session.users().getFederatedIdentity(realm, tokenSubject, getConfig().getAlias());

        if (model == null || model.getToken() == null) {
            if (event != null) {
                event.detail(Details.REASON, "requested_issuer is not linked");
                event.error(Errors.INVALID_TOKEN);
            }
            return exchangeNotLinked(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
        }

        Long storedExpiration = null;
        if (model.getToken().startsWith("{")) {
            OAuthResponse previousResponse;
            try {
                previousResponse = JsonSerialization.readValue(model.getToken(), OAuthResponse.class);
            } catch (IOException e) {
                logger.errorf(e, "Failed to parse token from %s", getConfig().getAlias());
                throw new IdentityBrokerException("Failed to parse external token: " + e.getMessage(), e);
            }
            Long exp = previousResponse.getAccessTokenExpiration();
            storedExpiration = exp;
            if (needsRefresh(exp)) {
                if (previousResponse.getRefreshToken() != null) {
                    OAuthResponse newResponse = doTokenRefresh(event, previousResponse);
                    if (newResponse == null) {
                        // Don't clear the stored token here: a concurrent request may have already refreshed it
                        // successfully, and overwriting that with null would discard a valid token due to this
                        // request's own refresh attempt failing (e.g. against an already-rotated refresh token).
                        return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
                    }
                    storedExpiration = newResponse.getAccessTokenExpiration();
                    try {
                        model.setToken(JsonSerialization.writeValueAsString(newResponse));
                    } catch (IOException e) {
                        logger.errorf(e, "Failed to serialize refreshed token from %s", getConfig().getAlias());
                        throw new IdentityBrokerException("Failed to refresh external token: " + e.getMessage(), e);
                    }
                    session.users().updateFederatedIdentity(realm, tokenSubject, model);
                    if (tokenUserSession != null) {
                        String sessionAccessToken = getFederatedAccessToken(tokenUserSession);
                        if (sessionAccessToken != null && sessionAccessToken.equals(previousResponse.getToken())) {
                            onTokenRefreshed(tokenUserSession, newResponse);
                        }
                    }
                } else {
                    logger.debugf("Token for %s expired with no refresh_token", getConfig().getAlias());
                    if (event != null) {
                        event.detail(Details.REASON, "requested_issuer token expired");
                        event.error(Errors.INVALID_TOKEN);
                    }
                    return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
                }
            }
        }

        String accessToken = extractTokenFromResponse(model.getToken(), getAccessTokenResponseParameter());
        if (accessToken == null) {
            model.setToken(null);
            session.users().updateFederatedIdentity(realm, tokenSubject, model);
            if (event != null) {
                event.detail(Details.REASON, "requested_issuer token expired");
                event.error(Errors.INVALID_TOKEN);
            }
            return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
        }

        final int currentTime = Time.currentTime();
        AccessTokenResponse tokenResponse = new AccessTokenResponse();
        tokenResponse.setToken(accessToken);
        if (storedExpiration != null && storedExpiration > currentTime) {
            tokenResponse.setExpiresIn(storedExpiration - currentTime);
        }
        return buildTokenResponse(uriInfo, event, authorizedClient, tokenUserSession, tokenResponse, OAuth2Constants.ACCESS_TOKEN_TYPE);
    }

    protected Response exchangeSessionToken(UriInfo uriInfo, EventBuilder event, ClientModel authorizedClient, UserSessionModel tokenUserSession, UserModel tokenSubject) {
        String accessToken = getFederatedAccessToken(tokenUserSession);

        if (accessToken == null) {
            if (event != null) {
                event.detail(Details.REASON, "requested_issuer is not linked");
                event.error(Errors.INVALID_TOKEN);
            }
            return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
        }

        String expirationNote = getFederatedTokenExpiration(tokenUserSession);
        final int currentTime = Time.currentTime();

        if (expirationNote != null) {
            Long expiration = parseTokenExpiration(expirationNote);
            if (expiration == null) {
                logger.warnf("Failed to parse FEDERATED_TOKEN_EXPIRATION: %s, will attempt refresh", expirationNote);
                expiration = (long) currentTime;
            }

            if (expiration == 0 || expiration > currentTime + getConfig().getMinValidityToken()) {
                AccessTokenResponse tokenResponse = new AccessTokenResponse();
                tokenResponse.setToken(accessToken);
                tokenResponse.setExpiresIn(expiration > 0 ? expiration - currentTime : 0);
                return buildTokenResponse(uriInfo, event, authorizedClient, tokenUserSession, tokenResponse, OAuth2Constants.ACCESS_TOKEN_TYPE);
            }

            String refreshToken = getFederatedRefreshToken(tokenUserSession);
            if (refreshToken != null) {
                OAuthResponse previousResponse = new OAuthResponse();
                previousResponse.setToken(accessToken);
                previousResponse.setRefreshToken(refreshToken);
                previousResponse.setAccessTokenExpiration(expiration);
                OAuthResponse newResponse = doTokenRefresh(event, previousResponse);
                if (newResponse == null) {
                    return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
                }
                long newExpiration = newResponse.getAccessTokenExpiration() != null ? newResponse.getAccessTokenExpiration() : 0;
                onTokenRefreshed(tokenUserSession, newResponse);

                RealmModel realm = session.getContext().getRealm();
                if (Booleans.isTrue(getConfig().isStoreToken())) {
                    FederatedIdentityModel model = session.users().getFederatedIdentity(realm, tokenSubject, getConfig().getAlias());
                    if (model != null) {
                        try {
                            model.setToken(JsonSerialization.writeValueAsString(newResponse));
                        } catch (IOException e) {
                            logger.errorf(e, "Failed to serialize refreshed token from %s", getConfig().getAlias());
                            throw new IdentityBrokerException("Failed to refresh external token: " + e.getMessage(), e);
                        }
                        session.users().updateFederatedIdentity(realm, tokenSubject, model);
                    }
                }

                AccessTokenResponse tokenResponse = new AccessTokenResponse();
                tokenResponse.setToken(newResponse.getToken());
                int refreshedTime = Time.currentTime();
                if (newExpiration > refreshedTime) {
                    tokenResponse.setExpiresIn(newExpiration - refreshedTime);
                }
                return buildTokenResponse(uriInfo, event, authorizedClient, tokenUserSession, tokenResponse, OAuth2Constants.ACCESS_TOKEN_TYPE);
            }

            logger.debugf("Token for %s expired with no refresh_token in session", getConfig().getAlias());
            if (event != null) {
                event.detail(Details.REASON, "requested_issuer token expired");
                event.error(Errors.INVALID_TOKEN);
            }
            return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
        }

        logger.debugf("No expiration metadata for %s session token (legacy session before migration)", getConfig().getAlias());
        if (Booleans.isTrue(getConfig().isStoreToken())) {
            // Don't refresh the DB-stored token here - leave this session token as unusable and let the
            // caller (retrieveToken) fall back to exchangeStoredToken itself, so that fallback is only
            // attempted once instead of being retried a second time against the IdP if it also fails.
            return exchangeTokenExpired(uriInfo, authorizedClient, tokenUserSession, tokenSubject);
        }

        // storeToken is disabled, so there is no DB-persisted token to fall back to. Preserve the
        // pre-migration behavior for this configuration: return the session token as-is, since its
        // freshness cannot be established without expiration metadata.
        AccessTokenResponse tokenResponse = new AccessTokenResponse();
        tokenResponse.setToken(accessToken);
        tokenResponse.setExpiresIn(0);
        return buildTokenResponse(uriInfo, event, authorizedClient, tokenUserSession, tokenResponse, OAuth2Constants.ACCESS_TOKEN_TYPE);
    }

    /**
     * Called after an external token has been refreshed, to sync the refreshed values into the user session notes.
     * Subclasses can override to also sync provider-specific session notes (e.g. an ID token).
     */
    protected void onTokenRefreshed(UserSessionModel tokenUserSession, OAuthResponse newResponse) {
        if (getConfig().isStoreTokenInSession()) {
            setFederatedAccessToken(tokenUserSession, newResponse.getToken());
            setFederatedTokenExpiration(tokenUserSession, Long.toString(newResponse.getAccessTokenExpiration() != null ? newResponse.getAccessTokenExpiration() : 0));
            if (newResponse.getRefreshToken() != null) {
                setFederatedRefreshToken(tokenUserSession, newResponse.getRefreshToken());
            }
        }
    }

    public BrokeredIdentityContext getFederatedIdentity(String response) {
        String accessToken = extractTokenFromResponse(response, getAccessTokenResponseParameter());

        if (accessToken == null) {
            throw new IdentityBrokerException("No access token available in OAuth server response: " + response);
        }

        verifyTokenType(extractTokenFromResponse(response, OAuth2Constants.TOKEN_TYPE));

        BrokeredIdentityContext context = doGetFederatedIdentity(accessToken);

        if (response.startsWith("{")) {
            try {
                OAuthResponse tokenResponse = JsonSerialization.readValue(response, OAuthResponse.class);
                long accessTokenExpiration = 0L;
                if (tokenResponse.getExpiresIn() != null && tokenResponse.getExpiresIn() > 0) {
                    accessTokenExpiration = Time.currentTime() + tokenResponse.getExpiresIn();
                    tokenResponse.setAccessTokenExpiration(accessTokenExpiration);
                    response = JsonSerialization.writeValueAsString(tokenResponse);
                }
                context.getContextData().put(FEDERATED_TOKEN_EXPIRATION, accessTokenExpiration);
                if (tokenResponse.getRefreshToken() != null) {
                    context.getContextData().put(FEDERATED_REFRESH_TOKEN, tokenResponse.getRefreshToken());
                }
                if (Booleans.isTrue(getConfig().isStoreToken())) {
                    context.setToken(response);
                }
            } catch (IOException e) {
                logger.debugf("Can't store expiration date in JSON token", e);
            }
        } else {
            context.getContextData().put(FEDERATED_TOKEN_EXPIRATION, 0L);
            if (Booleans.isTrue(getConfig().isStoreToken())) {
                context.setToken(response);
            }
        }

        context.getContextData().put(FEDERATED_ACCESS_TOKEN, accessToken);
        return context;
    }

    protected String getAccessTokenResponseParameter() {
        return OAUTH2_PARAMETER_ACCESS_TOKEN;
    }


    protected BrokeredIdentityContext doGetFederatedIdentity(String accessToken) {
        return null;
    }


    /**
     * Adds the authorization request parameters. Subclasses override this to add their own.
     */
    protected void addAuthorizationParameters(AuthenticationRequest request, Map<String, String> parameters) {
        parameters.put(OAUTH2_PARAMETER_SCOPE, getConfig().getDefaultScope());
        parameters.put(OAUTH2_PARAMETER_STATE, request.getState().getEncoded());
        parameters.put(OAUTH2_PARAMETER_RESPONSE_TYPE, "code");
        parameters.put(OAUTH2_PARAMETER_CLIENT_ID, getConfig().getClientId());
        parameters.put(OAUTH2_PARAMETER_REDIRECT_URI, request.getRedirectUri());
        AuthenticationSessionModel authenticationSession = request.getAuthenticationSession();
        String loginHint = authenticationSession.getClientNote(OIDCLoginProtocol.LOGIN_HINT_PARAM);

        if (Booleans.isTrue(getConfig().isLoginHint()) && loginHint != null) {
            parameters.put(OIDCLoginProtocol.LOGIN_HINT_PARAM, loginHint);
        }

        if (getConfig().isUiLocales()) {
            parameters.put(OIDCLoginProtocol.UI_LOCALES_PARAM, session.getContext().resolveLocale(null).toLanguageTag());
        }

        boolean forwardedPassiveLogin = "true".equals(
                authenticationSession.getAuthNote(AuthenticationProcessor.FORWARDED_PASSIVE_LOGIN));
        String prompt = forwardedPassiveLogin ? "none" : getConfig().getPrompt();
        if (prompt == null || prompt.isEmpty()) {
            prompt = authenticationSession.getClientNote(OAuth2Constants.PROMPT);
        }
        if (prompt != null) {
            parameters.put(OAuth2Constants.PROMPT, prompt);
        }

        authenticationSession.setClientNote(BROKER_STATE_PARAM, request.getState().getEncoded());

        if (getConfig().isPkceEnabled()) {
            String codeVerifier = PkceUtils.generateCodeVerifier();
            String codeChallengeMethod = getConfig().getPkceMethod();
            authenticationSession.setClientNote(BROKER_CODE_CHALLENGE_PARAM, codeVerifier);
            authenticationSession.setClientNote(BROKER_CODE_CHALLENGE_METHOD_PARAM, codeChallengeMethod);

            String codeChallenge = PkceUtils.encodeCodeChallenge(codeVerifier, codeChallengeMethod);
            parameters.put(OAuth2Constants.CODE_CHALLENGE, codeChallenge);
            parameters.put(OAuth2Constants.CODE_CHALLENGE_METHOD, codeChallengeMethod);
        }

        appendForwardedParameters(authenticationSession, parameters);
    }

    private void appendForwardedParameters(AuthenticationSessionModel authenticationSession, Map<String, String> parameters) {
        C config = getConfig();
        String forwardParameterConfig = config.getForwardParameters() != null ? config.getForwardParameters(): OAuth2Constants.ACR_VALUES;
        List<String> parameterNames = List.of(forwardParameterConfig.split("\\s*,\\s*"));

        for (String name: parameterNames) {
            String noteKey = AuthorizationEndpoint.LOGIN_SESSION_NOTE_ADDITIONAL_REQ_PARAMS_PREFIX + name.trim();
            String value = authenticationSession.getClientNote(noteKey);

            if (value == null) {
                // try a value set as a client note
                value = authenticationSession.getClientNote(name);
            }

            if (value != null && !value.isEmpty()) {
                // RFC 6749 section 3.1 does not allow a parameter more than once
                parameters.putIfAbsent(name, value);
            }
        }
    }

    /**
     * Get JSON property as text.
     *
     * <p>Supports literal keys containing dots and nested lookup via dot-notation (e.g. "data.id" resolves
     * json.data.id). Use backslash escaping for literal dots in nested paths (e.g. "data\.id" matches key "data.id").
     * See {@link org.keycloak.utils.JsonUtils#splitClaimPath(String)}.
     *
     * <p>Resolution order: 1) Exact key match (literal) 2) Nested path lookup
     *
     * <p>JSON numbers and booleans are converted to text. Empty string is converted to null.
     *
     * @param jsonNode to get property from
     * @param name of property to get (supports dot-notation for nested paths, backslash-escaped dots for literal keys)
     * @return string value of the property or null.
     */
    public String getJsonProperty(JsonNode jsonNode, String name) {
        return Optional.ofNullable(JsonUtils.getJsonValue(jsonNode, name)).map(Object::toString).orElse(null);
    }

    public JsonNode asJsonNode(String json) throws IOException {
        return mapper.readTree(json);
    }

    protected abstract String getDefaultScopes();

    @Override
    public void authenticationFinished(AuthenticationSessionModel authSession, BrokeredIdentityContext context) {
        if (getConfig().isStoreTokenInSession()) {
            String token = (String) context.getContextData().get(FEDERATED_ACCESS_TOKEN);
            if (token != null) {
                setFederatedAccessToken(authSession, token);
            }
            Long expiration = (Long) context.getContextData().get(FEDERATED_TOKEN_EXPIRATION);
            if (expiration != null) {
                setFederatedTokenExpiration(authSession, Long.toString(expiration));
            }
            String refreshToken = (String) context.getContextData().get(FEDERATED_REFRESH_TOKEN);
            if (refreshToken != null) {
                setFederatedRefreshToken(authSession, refreshToken);
            }
        }
    }

    public SimpleHttpRequest authenticateTokenRequest(final SimpleHttpRequest tokenRequest) {

        if (getConfig().isJWTAuthentication()) {
            String sha1x509Thumbprint = null;
            SignatureSignerContext signer = getSignatureContext();
            if (getConfig().isJwtX509HeadersEnabled()) {
                KeyWrapper key = session.keys().getKey(session.getContext().getRealm(), signer.getKid(), KeyUse.SIG, signer.getAlgorithm());
                if (key != null
                        && key.getStatus().isEnabled()
                        && key.getPublicKey() != null
                        && key.getUse().equals(KeyUse.SIG)
                        && key.getType().equals(KeyType.RSA)) {
                    JWKBuilder builder = JWKBuilder.create().kid(key.getKid()).algorithm(key.getAlgorithmOrDefault());
                    List<X509Certificate> certificates = Optional.ofNullable(key.getCertificateChain())
                            .filter(certs -> !certs.isEmpty())
                            .orElseGet(() -> Collections.singletonList(key.getCertificate()));
                    RSAPublicJWK jwk = (RSAPublicJWK) builder.rsa(key.getPublicKey(), certificates, key.getUse());
                    sha1x509Thumbprint = jwk.getSha1x509Thumbprint();
                }
            }
            String jws = new JWSBuilder().type(OAuth2Constants.JWT).x5t(sha1x509Thumbprint).jsonContent(generateToken()).sign(signer);
            return tokenRequest
                    .param(OAuth2Constants.CLIENT_ASSERTION_TYPE, OAuth2Constants.CLIENT_ASSERTION_TYPE_JWT)
                    .param(OAuth2Constants.CLIENT_ASSERTION, jws)
                    .param(OAuth2Constants.CLIENT_ID, getConfig().getClientId());
        } else {
            try (VaultStringSecret vaultStringSecret = session.vault().getStringSecret(getConfig().getClientSecret())) {
                if (getConfig().isBasicAuthentication()) {
                    String clientSecret = vaultStringSecret.get().orElse(getConfig().getClientSecret());
                    String header = org.keycloak.util.BasicAuthHelper.RFC6749.createHeader(getConfig().getClientId(), clientSecret);
                    return tokenRequest.header(HttpHeaders.AUTHORIZATION, header);
                }
                if (getConfig().isBasicAuthenticationUnencoded()) {
                    return tokenRequest.authBasic(getConfig().getClientId(), vaultStringSecret.get().orElse(getConfig().getClientSecret()));
                }
                return tokenRequest
                        .param(OAUTH2_PARAMETER_CLIENT_ID, getConfig().getClientId())
                        .param(OAUTH2_PARAMETER_CLIENT_SECRET, vaultStringSecret.get().orElse(getConfig().getClientSecret()));
            }
        }
    }

    protected JsonWebToken generateToken() {
        JsonWebToken jwt = new JsonWebToken();
        jwt.id(SecretGenerator.getInstance().generateSecureID());
        jwt.type(OAuth2Constants.JWT);
        jwt.issuer(getConfig().getClientId());
        jwt.subject(getConfig().getClientId());
        String audience = getConfig().getClientAssertionAudience();
        if (StringUtil.isBlank(audience)) {
            audience = getConfig().getTokenUrl();
        }
        jwt.audience(audience);
        long expirationDelay = session.getContext().getRealm().getAccessCodeLifespan();
        jwt.exp(Time.currentTime() + expirationDelay);
        jwt.issuedNow();
        return jwt;
    }

    /**
     * Sends a request with DPoP when enabled and retries once if the server asks for a nonce
     * (<a href="https://datatracker.ietf.org/doc/html/rfc9449#section-8">RFC 9449 section 8</a> and
     * <a href="https://datatracker.ietf.org/doc/html/rfc9449#section-9">section 9</a>).
     *
     * @param requestSupplier called again for the retry so the client assertion and the DPoP proof are new
     * @param accessToken the access token to present or {@code null}
     */
    protected SimpleHttpResponse sendRequest(Supplier<SimpleHttpRequest> requestSupplier, String accessToken) throws IOException {
        if (!getConfig().isDPoPEnabled()) {
            SimpleHttpRequest request = requestSupplier.get();
            return (accessToken == null ? request : request.auth(accessToken)).asResponse();
        }

        // requests with an access token go to the resource server and the others to the authorization server
        // a nonce is only used at the server that issued it
        // https://datatracker.ietf.org/doc/html/rfc9449#section-9
        String nonceKey = getDPoPNonceKey(accessToken == null ? "authorization-server" : "resource-server");
        String storedNonce = getStoredDPoPNonce(nonceKey);
        SimpleHttpResponse response = withDPoP(requestSupplier.get(), accessToken, storedNonce).asResponse();
        try {
            String challenge = getDPoPNonceChallenge(response);
            if (challenge != null) {
                response.close();
                response = withDPoP(requestSupplier.get(), accessToken, challenge).asResponse();
            }

            // the client uses the nonce until the server supplies a new one
            // https://datatracker.ietf.org/doc/html/rfc9449#section-8.2
            String suppliedNonce = response.getFirstHeader(OAuth2Constants.DPOP_NONCE_HEADER);
            String latestNonce = suppliedNonce != null ? suppliedNonce : challenge;
            if (latestNonce != null && !latestNonce.equals(storedNonce)) {
                session.singleUseObjects().put(nonceKey, session.getContext().getRealm().getAccessCodeLifespan(),
                        Map.of(DPOP_NONCE_NOTE, latestNonce));
            }
            return response;
        } catch (IOException | RuntimeException e) {
            response.close();
            throw e;
        }
    }

    private SimpleHttpRequest withDPoP(SimpleHttpRequest request, String accessToken, String nonce) {
        if (accessToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, DPoPUtil.DPOP_SCHEME + " " + accessToken);
        }
        return request.header(OAuth2Constants.DPOP_HTTP_HEADER,
                createDPoPProof(request.getMethod().name(), request.getUrl(), accessToken, nonce));
    }

    /**
     * @param server the server that issues the nonce
     */
    private String getDPoPNonceKey(String server) {
        return DPOP_NONCE_KEY_PREFIX + server + "." + session.getContext().getRealm().getId() + "." + getConfig().getAlias();
    }

    private String getStoredDPoPNonce(String nonceKey) {
        Map<String, String> notes = session.singleUseObjects().get(nonceKey);
        return notes == null ? null : notes.get(DPOP_NONCE_NOTE);
    }

    private String createDPoPProof(String method, String url, String accessToken, String nonce) {
        String algorithm = getConfig().getDPoPSigningAlg();
        KeyWrapper key = session.keys().getActiveKey(session.getContext().getRealm(), KeyUse.SIG, algorithm);
        if (key == null || key.getPublicKey() == null || key.getPrivateKey() == null) {
            throw new IdentityBrokerException("No realm key available to sign DPoP proofs with " + algorithm);
        }

        JWK jwk = JWKSServerUtils.toJwk(key);
        if (jwk == null) {
            throw new IdentityBrokerException("Unsupported key type for DPoP proofs: " + key.getType());
        }

        JWSHeader header = new JWSHeader(org.keycloak.jose.jws.Algorithm.valueOf(algorithm), OAuth2Constants.DPOP_JWT_HEADER_TYPE, key.getKid(), jwk);
        SignatureSignerContext signer = session.getProvider(SignatureProvider.class, algorithm).signer(key);
        return DPoPGenerator.generateSignedDPoPProof(KeycloakModelUtils.generateId(), method, toDPoPHttpTargetUri(url),
                (long) Time.currentTime(), header, signer, accessToken, nonce);
    }

    protected void verifyTokenType(String tokenType) {
        if (getConfig().isDPoPEnabled() && !DPoPUtil.DPOP_SCHEME.equalsIgnoreCase(tokenType)) {
            throw new IdentityBrokerException("DPoP is enabled but the token type of the access token is " + tokenType);
        }
    }

    // https://datatracker.ietf.org/doc/html/rfc9449#section-4.2
    private static String toDPoPHttpTargetUri(String url) {
        return KeycloakUriBuilder.fromUri(url).replaceQuery(null).fragment(null).build().toString();
    }

    private String getDPoPNonceChallenge(SimpleHttpResponse response) throws IOException {
        int status = response.getStatus();
        String nonce = response.getFirstHeader(OAuth2Constants.DPOP_NONCE_HEADER);
        if (nonce == null || (status != Response.Status.BAD_REQUEST.getStatusCode() && status != Response.Status.UNAUTHORIZED.getStatusCode())) {
            return null;
        }
        // an authorization server answers with an error response and a resource server with a challenge
        String challenge = response.getFirstHeader(HttpHeaders.WWW_AUTHENTICATE);
        if (challenge != null && challenge.contains(OAuthErrorException.USE_DPOP_NONCE)) {
            return nonce;
        }
        return OAuthErrorException.USE_DPOP_NONCE.equals(extractOAuthErrorCode(response.asString())) ? nonce : null;
    }

    protected SignatureSignerContext getSignatureContext() {
        if (getConfig().getClientAuthMethod().equals(OIDCLoginProtocol.CLIENT_SECRET_JWT)) {
            try (VaultStringSecret vaultStringSecret = session.vault().getStringSecret(getConfig().getClientSecret())) {
                KeyWrapper key = new KeyWrapper();
                String alg = getConfig().getClientAssertionSigningAlg() != null ? getConfig().getClientAssertionSigningAlg() : Algorithm.HS256;
                key.setAlgorithm(alg);
                byte[] decodedSecret = vaultStringSecret.get().orElse(getConfig().getClientSecret()).getBytes();
                SecretKey secret = new SecretKeySpec(decodedSecret, 0, decodedSecret.length, alg);
                key.setSecretKey(secret);
                return new MacSignatureSignerContext(key);
            }
        }
        String alg = getConfig().getClientAssertionSigningAlg() != null ? getConfig().getClientAssertionSigningAlg() : Algorithm.RS256;
        return session.getProvider(SignatureProvider.class, alg).signer();
    }

    protected static class Endpoint {
        protected final AuthenticationCallback callback;
        protected final RealmModel realm;
        protected final EventBuilder event;
        private final AbstractOAuth2IdentityProvider provider;

        protected final KeycloakSession session;

        protected final ClientConnection clientConnection;

        protected final HttpHeaders headers;

        protected final HttpRequest httpRequest;

        public Endpoint(AuthenticationCallback callback, RealmModel realm, EventBuilder event, AbstractOAuth2IdentityProvider provider) {
            this.callback = callback;
            this.realm = realm;
            this.event = event;
            this.provider = provider;
            this.session = provider.session;
            this.clientConnection = session.getContext().getConnection();
            this.httpRequest = session.getContext().getHttpRequest();
            this.headers = session.getContext().getRequestHeaders();
        }

        @GET
        public Response authResponse(@QueryParam(AbstractOAuth2IdentityProvider.OAUTH2_PARAMETER_STATE) String state,
                                     @QueryParam(AbstractOAuth2IdentityProvider.OAUTH2_PARAMETER_CODE) String authorizationCode,
                                     @QueryParam(OAuth2Constants.ERROR) String error,
                                     @QueryParam(OAuth2Constants.ERROR_DESCRIPTION) String errorDescription) {
            OAuth2IdentityProviderConfig providerConfig = provider.getConfig();
            
            if (state == null) {
                logErroneousRedirectUrlError("Redirection URL does not contain a state parameter", providerConfig);
                return errorIdentityProviderLogin(Response.Status.BAD_REQUEST, Messages.IDENTITY_PROVIDER_MISSING_STATE_ERROR);
            }

            try {
                AuthenticationSessionModel authSession = this.callback.getAndVerifyAuthenticationSession(state);
                session.getContext().setAuthenticationSession(authSession);

                String rejectionReason = validateAuthorizationResponse(state, authSession);
                if (rejectionReason != null) {
                    logErroneousRedirectUrlError(rejectionReason, providerConfig);
                    return errorIdentityProviderLogin(Response.Status.BAD_GATEWAY, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
                }

                if (error != null) {
                    logErroneousRedirectUrlError("Redirection URL contains an error", providerConfig);
                    if (error.equals(ACCESS_DENIED)) {
                        return callback.cancelled(providerConfig);
                    } else if (error.equals(OAuthErrorException.LOGIN_REQUIRED) || error.equals(OAuthErrorException.INTERACTION_REQUIRED)) {
                        return callback.error(providerConfig, Errors.IDENTITY_PROVIDER_LOGIN_FAILURE, error);
                    } else if (error.equals(OAuthErrorException.TEMPORARILY_UNAVAILABLE) && Constants.AUTHENTICATION_EXPIRED_MESSAGE.equals(errorDescription)) {
                        return callback.retryLogin(this.provider, authSession);
                    } else {
                        return callback.error(providerConfig, Errors.IDENTITY_PROVIDER_ERROR, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
                    }
                }

                if (authorizationCode == null) {
                    logErroneousRedirectUrlError("Redirection URL neither contains a code nor error parameter",
                            providerConfig);
                    return errorIdentityProviderLogin(Response.Status.BAD_REQUEST, Messages.IDENTITY_PROVIDER_MISSING_CODE_OR_ERROR_ERROR);
                }

                String response;
                try (SimpleHttpResponse simpleResponse = provider.sendRequest(() -> generateTokenRequest(authorizationCode), null)) {
                    int status = simpleResponse.getStatus();
                    boolean success = status >= 200 && status < 400;
                    response = simpleResponse.asString();

                    if (!success) {
                        logger.errorf("Unexpected response from token endpoint %s. status=%s, response=%s",
                                providerConfig.getTokenUrl(), status, response);
                        return errorIdentityProviderLogin(Response.Status.BAD_GATEWAY, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
                    }
                }

                BrokeredIdentityContext federatedIdentity = provider.getFederatedIdentity(response);

                if (Booleans.isTrue(providerConfig.isStoreToken())) {
                    // make sure that token wasn't already set by getFederatedIdentity();
                    // want to be able to allow provider to set the token itself.
                    if (federatedIdentity.getToken() == null)federatedIdentity.setToken(response);
                }

                federatedIdentity.setIdp(provider);
                federatedIdentity.setAuthenticationSession(authSession);

                return callback.authenticated(federatedIdentity);
            } catch (WebApplicationException e) {
                return e.getResponse();
            } catch (IdentityBrokerException e) {
                if (e.getMessageCode() != null) {
                    return errorIdentityProviderLogin(Response.Status.BAD_GATEWAY, e.getMessageCode());
                }
                logger.error("Failed to make identity provider oauth callback", e);
                return errorIdentityProviderLogin(Response.Status.BAD_GATEWAY, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
            } catch (Exception e) {
                logger.error("Failed to make identity provider oauth callback", e);
                return errorIdentityProviderLogin(Response.Status.INTERNAL_SERVER_ERROR, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
            }
        }

        /**
         * @return the rejection reason or {@code null} if the response is accepted
         */
        private String validateAuthorizationResponse(String state, AuthenticationSessionModel authSession) {
            OAuth2IdentityProviderConfig providerConfig = provider.getConfig();
            // https://datatracker.ietf.org/doc/html/rfc6749#section-10.12
            // no note when a subclass builds its own authorization URL
            String sentState = authSession.getClientNote(BROKER_STATE_PARAM);
            if (sentState != null && !state.equals(sentState)) {
                return "Redirection URL contains a state that was not sent";
            }
            if (providerConfig.isAuthorizationResponseIssuerRequired()) {
                // https://datatracker.ietf.org/doc/html/rfc9207#section-2.4
                String issuer = session.getContext().getUri().getQueryParameters().getFirst(OAuth2Constants.ISSUER);
                if (issuer == null) {
                    return "Redirection URL does not contain the issuer (iss) parameter that is required";
                }
                if (!issuer.equals(providerConfig.getIssuer())) {
                    return "Redirection URL contains an unexpected issuer (iss) parameter [" + issuer + "]";
                }
            }
            return null;
        }

        private void logErroneousRedirectUrlError(String mainMessage, OAuth2IdentityProviderConfig providerConfig) {
            String providerId = providerConfig.getProviderId();
            String redirectionUrl = session.getContext().getUri().getRequestUri().toString();

            logger.errorf("%s. providerId=%s, redirectionUrl=%s", mainMessage, providerId, redirectionUrl);
        }

        private Response errorIdentityProviderLogin(Response.Status status, String message) {
            event.event(EventType.IDENTITY_PROVIDER_LOGIN);
            event.error(Errors.IDENTITY_PROVIDER_LOGIN_FAILURE);
            return ErrorPage.error(session, null, status, message);
        }

        public SimpleHttpRequest generateTokenRequest(String authorizationCode) {
            KeycloakContext context = session.getContext();
            OAuth2IdentityProviderConfig providerConfig = provider.getConfig();
            SimpleHttpRequest tokenRequest = SimpleHttp.create(session).doPost(providerConfig.getTokenUrl())
                    .param(OAUTH2_PARAMETER_CODE, authorizationCode)
                    .param(OAUTH2_PARAMETER_REDIRECT_URI, Urls.identityProviderAuthnResponse(context.getUri().getBaseUri(),
                            providerConfig.getAlias(), context.getRealm().getName()).toString())
                    .param(OAUTH2_PARAMETER_GRANT_TYPE, OAUTH2_GRANT_TYPE_AUTHORIZATION_CODE);

            if (providerConfig.isPkceEnabled()) {

                // reconstruct the original code verifier that was used to generate the code challenge from the HttpRequest.
                String stateParam = session.getContext().getUri().getQueryParameters().getFirst(OAuth2Constants.STATE);
                if (stateParam == null) {
                    logger.warn("Cannot lookup PKCE code_verifier: state param is missing.");
                    return tokenRequest;
                }

                RealmModel realm = context.getRealm();
                IdentityBrokerState idpBrokerState = IdentityBrokerState.encoded(stateParam, realm);
                ClientModel client = realm.getClientByClientId(idpBrokerState.getClientId());

                AuthenticationSessionModel authSession = ClientSessionCode.getClientSession(
                        idpBrokerState.getEncoded(),
                        idpBrokerState.getTabId(),
                        session,
                        realm,
                        client,
                        event,
                        AuthenticationSessionModel.class);

                if (authSession == null) {
                    logger.warnf("Cannot lookup PKCE code_verifier: authSession not found. state=%s", stateParam);
                    return tokenRequest;
                }

                String brokerCodeChallenge = authSession.getClientNote(BROKER_CODE_CHALLENGE_PARAM);
                if (brokerCodeChallenge == null) {
                    logger.warnf("Cannot lookup PKCE code_verifier: brokerCodeChallenge not found. state=%s", stateParam);
                    return tokenRequest;
                }

                tokenRequest.param(OAuth2Constants.CODE_VERIFIER, brokerCodeChallenge);
            }

            return provider.authenticateTokenRequest(tokenRequest);
        }

    }

    protected String getProfileEndpointForValidation(EventBuilder event) {
        event.detail(Details.REASON, "exchange unsupported");
        event.error(Errors.INVALID_TOKEN);
        throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "invalid token", Response.Status.BAD_REQUEST);
    }

    protected BrokeredIdentityContext extractIdentityFromProfile(EventBuilder event, JsonNode node) {
        return null;
    }

    protected BrokeredIdentityContext validateExternalTokenThroughUserInfo(EventBuilder event, String subjectToken, String subjectTokenType) {
        event.detail("validation_method", "user info");

        JsonNode profile;
        try {
            String userInfoUrl = getProfileEndpointForValidation(event);
            try (SimpleHttpResponse response = buildUserInfoRequest(subjectToken, userInfoUrl).asResponse()) {
                if (response.getStatus() != 200) {
                    logger.debugf("Failed to invoke user info status: %d", response.getStatus());
                    event.detail(Details.REASON, "user info call failure");
                    event.error(Errors.INVALID_TOKEN);
                    throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "invalid token", Response.Status.BAD_REQUEST);
                }
                profile = response.asJson();
            }
        } catch (IOException e) {
            logger.debug("Failed to invoke user info for external exchange", e);
            event.detail(Details.REASON, "user info call failure");
            event.error(Errors.INVALID_TOKEN);
            throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "invalid token", Response.Status.BAD_REQUEST);
        }
        BrokeredIdentityContext context = extractIdentityFromProfile(event, profile);
        if (context.getId() == null) {
            event.detail(Details.REASON, "user info call failure");
            event.error(Errors.INVALID_TOKEN);
            throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "invalid token", Response.Status.BAD_REQUEST);
        }
        return context;
    }

    protected SimpleHttpRequest buildUserInfoRequest(String subjectToken, String userInfoUrl) {
        return SimpleHttp.create(session).doGet(userInfoUrl)
                  .header("Authorization", "Bearer " + subjectToken);
    }


    protected boolean supportsExternalExchange() {
        return false;
    }

    @Override
    public boolean isIssuer(String issuer, MultivaluedMap<String, String> params) {
        if (!supportsExternalExchange()) return false;
        String requestedIssuer = params.getFirst(OAuth2Constants.SUBJECT_ISSUER);
        if (requestedIssuer == null) requestedIssuer = issuer;
        return requestedIssuer.equals(getConfig().getAlias());
    }

    @Override
    final public BrokeredIdentityContext exchangeExternal(TokenExchangeProvider tokenExchangeProvider, TokenExchangeContext tokenExchangeContext) {
        if (!supportsExternalExchange()) return null;

        BrokeredIdentityContext context = exchangeExternalImpl(tokenExchangeContext.getEvent(), tokenExchangeContext.getFormParams());

        if (context != null) {
            context.setIdp(this);
        }
        return context;
    }

    /**
     * Usage with external-internal token-exchange
     *
     * @param event event builder
     * @param params parameters of the token-exchange request
     * @return brokered identity context with the details about user from the IDP
     */
    protected BrokeredIdentityContext exchangeExternalImpl(EventBuilder event, MultivaluedMap<String, String> params) {
        return exchangeExternalUserInfoValidationOnly(event, params);

    }

    /**
     * Called usually during external-internal token exchange for validation of external token, which is the token issued by the IDP.
     * The validation of external token is done by calling OAuth2 introspection endpoint on the IDP side and validate if the response contains all the necessary claims
     * and token is authorized for the token exchange (including validating of claims like aud from introspection response)
     *
     * @param tokenExchangeContext token exchange context with the external token (subject token) and other details related to token exchange
     * @throws ErrorResponseException in case that validation failed for any reason
     */
    protected void validateExternalTokenWithIntrospectionEndpoint(TokenExchangeContext tokenExchangeContext) {
        EventBuilder event = tokenExchangeContext.getEvent();

        TokenMetadataRepresentation tokenMetadata = sendTokenIntrospectionRequest(tokenExchangeContext.getParams().getSubjectToken(), event);

        boolean clientValid = false;
        String tokenClientId = tokenMetadata.getClientId();
        List<String> tokenAudiences = null;
        if (tokenClientId != null && tokenClientId.equals(getConfig().getClientId())) {
            // Consider external token valid if issued to same client, which was configured as the client on IDP side
            clientValid = true;
        } else if (tokenMetadata.getAudience() != null && tokenMetadata.getAudience().length > 0) {
            tokenAudiences = Arrays.stream(tokenMetadata.getAudience()).toList();
            if (tokenAudiences.contains(getConfig().getClientId())) {
                // Consider external token valid if client configured as the IDP client included in token audience
                clientValid = true;
            } else {
                // Consider valid introspection also if token contains audience where URL is Keycloak server (either as issuer or as token-endpoint URL).
                // Aligned with https://datatracker.ietf.org/doc/html/rfc7523#section-3 - point 3
                UriInfo frontendUriInfo = session.getContext().getUri(UrlType.FRONTEND);
                UriInfo backendUriInfo = session.getContext().getUri(UrlType.BACKEND);
                RealmModel realm = session.getContext().getRealm();
                String realmIssuer = Urls.realmIssuer(frontendUriInfo.getBaseUri(), realm.getName());
                String realmTokenUrl = RealmsResource.protocolUrl(backendUriInfo).clone()
                        .path(OIDCLoginProtocolService.class, "token")
                        .build(realm.getName(), OIDCLoginProtocol.LOGIN_PROTOCOL).toString();
                if (tokenAudiences.contains(realmIssuer) || tokenAudiences.contains(realmTokenUrl)) {
                    clientValid = true;
                }
            }
        }
        if (!clientValid) {
            logger.debugf("Token not authorized for token exchange. Token client Id: %s, Token audiences: %s", tokenClientId, tokenAudiences);
            throwErrorResponse(event, Errors.INVALID_TOKEN, OAuthErrorException.INVALID_TOKEN, "Token not authorized for token exchange");
        }
    }

    /**
     * Send introspection request as specified in the OAuth2 token introspection specification. It requires
     *
     * @param idpAccessToken access token issued by the IDP
     * @param event event builder
     * @return token metadata in case that token introspection was successful and token is valid and active
     * @throws ErrorResponseException in case that introspection response was not correct for any reason (other status than 200) or the token was not active
     */
    protected TokenMetadataRepresentation sendTokenIntrospectionRequest(String idpAccessToken, EventBuilder event) {
        String introspectionEndointUrl = getConfig().getTokenIntrospectionUrl();
        if (introspectionEndointUrl == null) {
            throwErrorResponse(event, Errors.INVALID_CONFIG, OAuthErrorException.INVALID_REQUEST, "Introspection endpoint not configured for IDP");
        }

        try {

            // Supporting only access-tokens for now
            SimpleHttpRequest introspectionRequest = SimpleHttp.create(session).doPost(introspectionEndointUrl)
                    .param(TokenIntrospectionEndpoint.PARAM_TOKEN, idpAccessToken)
                    .param(TokenIntrospectionEndpoint.PARAM_TOKEN_TYPE_HINT, AccessTokenIntrospectionProviderFactory.ACCESS_TOKEN_TYPE);
            introspectionRequest = authenticateTokenRequest(introspectionRequest);

            try (SimpleHttpResponse introspectionResponse = introspectionRequest.asResponse()) {
                int status = introspectionResponse.getStatus();

                if (status != 200) {
                    try {
                        logger.warnf("Failed to invoke introspection endpoint. Status: %d, Introspection response details: %s", status, introspectionResponse.asString());
                    } catch (Exception ioe) {
                        logger.warnf("Failed to invoke introspection endpoint. Status: %d", status);
                    }
                    throwErrorResponse(event, Errors.INVALID_REQUEST, OAuthErrorException.INVALID_REQUEST, "Introspection endpoint call failure. Introspection response status: " + status);
                }

                TokenMetadataRepresentation tokenMetadata = null;
                try {
                    tokenMetadata = introspectionResponse.asJson(TokenMetadataRepresentation.class);
                } catch (IOException e) {
                    throwErrorResponse(event, Errors.INVALID_TOKEN, OAuthErrorException.INVALID_TOKEN, "Invalid format of the introspection response");
                }

                if (!tokenMetadata.isActive()) {
                    throwErrorResponse(event, Errors.INVALID_TOKEN, OAuthErrorException.INVALID_TOKEN, "Token not active");
                }

                return tokenMetadata;
            }
        } catch (IOException e) {
            logger.debug("Failed to invoke introspection endpoint", e);
            throwErrorResponse(event, Errors.INVALID_TOKEN, OAuthErrorException.INVALID_TOKEN, "Failed to invoke introspection endpoint");
            return null; // Unreachable
        }
    }

    private void throwErrorResponse(EventBuilder event, String eventError, String oauthError, String errorDetails) {
        event.detail(Details.REASON, errorDetails);
        event.error(eventError);
        throw new ErrorResponseException(oauthError, errorDetails, Response.Status.BAD_REQUEST);
    }

    protected BrokeredIdentityContext exchangeExternalUserInfoValidationOnly(EventBuilder event, MultivaluedMap<String, String> params) {
        String subjectToken = params.getFirst(OAuth2Constants.SUBJECT_TOKEN);
        if (subjectToken == null) {
            event.detail(Details.REASON, OAuth2Constants.SUBJECT_TOKEN + " param unset");
            event.error(Errors.INVALID_TOKEN);
            throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "token not set", Response.Status.BAD_REQUEST);
        }
        String subjectTokenType = params.getFirst(OAuth2Constants.SUBJECT_TOKEN_TYPE);
        if (subjectTokenType == null) {
            subjectTokenType = OAuth2Constants.ACCESS_TOKEN_TYPE;
        }
        if (!OAuth2Constants.ACCESS_TOKEN_TYPE.equals(subjectTokenType)) {
            event.detail(Details.REASON, OAuth2Constants.SUBJECT_TOKEN_TYPE + " invalid");
            event.error(Errors.INVALID_TOKEN_TYPE);
            throw new ErrorResponseException(OAuthErrorException.INVALID_TOKEN, "invalid token type", Response.Status.BAD_REQUEST);
        }
        return validateExternalTokenThroughUserInfo(event, subjectToken, subjectTokenType);
    }

    @Override
    public void exchangeExternalComplete(UserSessionModel userSession, BrokeredIdentityContext context, MultivaluedMap<String, String> params) {
        if (getConfig().isStoreTokenInSession()) {
            if (context.getContextData().containsKey(OIDCIdentityProvider.VALIDATED_ACCESS_TOKEN)) {
                String subjectToken = params.getFirst(OAuth2Constants.SUBJECT_TOKEN);
                setFederatedAccessToken(userSession, subjectToken);
            }
            if (context.getContextData().containsKey(OIDCIdentityProvider.VALIDATED_ID_TOKEN)) {
                String subjectToken = params.getFirst(OAuth2Constants.SUBJECT_TOKEN);
                setFederatedIdToken(userSession, subjectToken);
            }
            userSession.setNote(OIDCIdentityProvider.EXCHANGE_PROVIDER, getConfig().getAlias());
        }
    }

    @Override
    public boolean supportsLongStateParameter() {
        return !getConfig().isRequiresShortStateParameter();
    }
}
