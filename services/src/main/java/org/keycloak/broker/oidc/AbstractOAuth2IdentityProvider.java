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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.broker.provider.AbstractIdentityProvider;
import org.keycloak.broker.provider.AuthenticationRequest;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.IdentityBrokerException;
import org.keycloak.broker.provider.util.IdentityBrokerState;
import org.keycloak.common.ClientConnection;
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
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jwk.RSAPublicJWK;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.endpoints.AuthorizationEndpoint;
import org.keycloak.protocol.oidc.utils.PkceUtils;
import org.keycloak.representations.AccessTokenResponse;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.ClientSessionCode;
import org.keycloak.services.messages.Messages;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.util.Booleans;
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
public abstract class AbstractOAuth2IdentityProvider<C extends OAuth2IdentityProviderConfig> extends AbstractIdentityProvider<C> {
    protected static final Logger logger = Logger.getLogger(AbstractOAuth2IdentityProvider.class);

    public static final String OAUTH2_GRANT_TYPE_REFRESH_TOKEN = "refresh_token";
    public static final String OAUTH2_GRANT_TYPE_AUTHORIZATION_CODE = "authorization_code";

    public static final String FEDERATED_REFRESH_TOKEN = "FEDERATED_REFRESH_TOKEN";
    public static final String FEDERATED_TOKEN_EXPIRATION = "FEDERATED_TOKEN_EXPIRATION";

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
            URI authorizationUrl = createAuthorizationUrl(request).build();

            return Response.seeOther(authorizationUrl).build();
        } catch (Exception e) {
            throw new IdentityBrokerException("Could not create authentication request.", e);
        }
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
            SimpleHttpRequest refreshTokenRequest = getRefreshTokenRequest(session, previousResponse.getRefreshToken(), getConfig().getClientId(), vaultStringSecret.get().orElse(getConfig().getClientSecret()));
            try (SimpleHttpResponse refreshTokenResponse = refreshTokenRequest.asResponse()) {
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
                logger.debugf(e, "Can't store expiration date in JSON token");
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


    protected UriBuilder createAuthorizationUrl(AuthenticationRequest request) {
        final UriBuilder uriBuilder = UriBuilder.fromUri(getConfig().getAuthorizationUrl())
                .queryParam(OAUTH2_PARAMETER_SCOPE, getConfig().getDefaultScope())
                .queryParam(OAUTH2_PARAMETER_STATE, request.getState().getEncoded())
                .queryParam(OAUTH2_PARAMETER_RESPONSE_TYPE, "code")
                .queryParam(OAUTH2_PARAMETER_CLIENT_ID, getConfig().getClientId())
                .queryParam(OAUTH2_PARAMETER_REDIRECT_URI, request.getRedirectUri());
        AuthenticationSessionModel authenticationSession = request.getAuthenticationSession();
        String loginHint = authenticationSession.getClientNote(OIDCLoginProtocol.LOGIN_HINT_PARAM);

        if (Booleans.isTrue(getConfig().isLoginHint()) && loginHint != null) {
            uriBuilder.queryParam(OIDCLoginProtocol.LOGIN_HINT_PARAM, loginHint);
        }

        if (getConfig().isUiLocales()) {
            uriBuilder.queryParam(OIDCLoginProtocol.UI_LOCALES_PARAM, session.getContext().resolveLocale(null).toLanguageTag());
        }

        boolean forwardedPassiveLogin = "true".equals(
                authenticationSession.getAuthNote(AuthenticationProcessor.FORWARDED_PASSIVE_LOGIN));
        String prompt = forwardedPassiveLogin ? "none" : getConfig().getPrompt();
        if (prompt == null || prompt.isEmpty()) {
            prompt = authenticationSession.getClientNote(OAuth2Constants.PROMPT);
        }
        if (prompt != null) {
            uriBuilder.queryParam(OAuth2Constants.PROMPT, prompt);
        }

        if (getConfig().isPkceEnabled()) {
            String codeVerifier = PkceUtils.generateCodeVerifier();
            String codeChallengeMethod = getConfig().getPkceMethod();
            authenticationSession.setClientNote(BROKER_CODE_CHALLENGE_PARAM, codeVerifier);
            authenticationSession.setClientNote(BROKER_CODE_CHALLENGE_METHOD_PARAM, codeChallengeMethod);

            String codeChallenge = PkceUtils.encodeCodeChallenge(codeVerifier, codeChallengeMethod);
            uriBuilder.queryParam(OAuth2Constants.CODE_CHALLENGE, codeChallenge);
            uriBuilder.queryParam(OAuth2Constants.CODE_CHALLENGE_METHOD, codeChallengeMethod);
        }

        appendForwardedParameters(authenticationSession, uriBuilder);

        return uriBuilder;
    }

    private void appendForwardedParameters(AuthenticationSessionModel authenticationSession, UriBuilder uriBuilder) {
        C config = getConfig();
        String forwardParameterConfig = config.getForwardParameters() != null ? config.getForwardParameters(): OAuth2Constants.ACR_VALUES;
        List<String> parameterNames = List.of(forwardParameterConfig.split("\\s*,\\s*"));
        StringBuilder query = new StringBuilder(uriBuilder.build().getRawQuery());

        for (String name: parameterNames) {
            String noteKey = AuthorizationEndpoint.LOGIN_SESSION_NOTE_ADDITIONAL_REQ_PARAMS_PREFIX + name.trim();
            String value = authenticationSession.getClientNote(noteKey);

            if (value == null) {
                // try a value set as a client note
                value = authenticationSession.getClientNote(name);
            }

            if (value != null && !value.isEmpty()) {
                if (!query.isEmpty()) {
                    query.append("&");
                }
                query.append(name).append("=").append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        }

        uriBuilder.replaceQuery(query.toString());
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

                SimpleHttpRequest simpleHttp = generateTokenRequest(authorizationCode);
                String response;
                try (SimpleHttpResponse simpleResponse = simpleHttp.asResponse()) {
                    int status = simpleResponse.getStatus();
                    boolean success = status >= 200 && status < 400;
                    response = simpleResponse.asString();

                    if (!success) {
                        logger.errorf("Unexpected response from token endpoint %s. status=%s, response=%s",
                                simpleHttp.getUrl(), status, response);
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

    protected BrokeredIdentityContext extractIdentityFromProfile(EventBuilder event, JsonNode node) {
        return null;
    }

    @Override
    public boolean supportsLongStateParameter() {
        return !getConfig().isRequiresShortStateParameter();
    }
}
