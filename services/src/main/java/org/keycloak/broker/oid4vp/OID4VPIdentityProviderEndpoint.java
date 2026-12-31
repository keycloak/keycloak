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

package org.keycloak.broker.oid4vp;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.OID4VCConstants;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.UserAuthenticationIdentityProvider.AuthenticationCallback;
import org.keycloak.common.VerificationException;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.jose.jwe.JWEException;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.sdjwt.IssuerSignedJwtVerificationOpts;
import org.keycloak.sdjwt.consumer.SdJwtPresentationConsumer;
import org.keycloak.sdjwt.consumer.TrustedSdJwtIssuer;
import org.keycloak.sdjwt.vp.KeyBindingJWT;
import org.keycloak.sdjwt.vp.KeyBindingJwtVerificationOpts;
import org.keycloak.sdjwt.vp.SdJwtVP;
import org.keycloak.sdjwt.vp.SdJwtVpVerificationResult;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.util.CacheControlUtil;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.util.JsonSerialization;
import org.keycloak.utils.StringUtil;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jboss.logging.Logger;

/**
 * JAX-RS endpoint backing the OID4VP wallet flow, routed at
 * {@code /realms/{realm}/broker/{alias}/endpoint}.
 *
 * <ul>
 *   <li>{@code GET /request-object/{handle}} serves the signed authorization request object.</li>
 *   <li>{@code POST /} receives the wallet's {@code direct_post} presentation, verifies it, and
 *       returns the browser redirect that finalizes login, or an empty JSON object for the cross
 *       device flow where the remote wallet cannot drive the browser. An error response of the wallet
 *       is answered the same way, so that the browser learns that the login failed.</li>
 *   <li>{@code GET /status} tells the polling login page whether the cross device presentation
 *       arrived.</li>
 *   <li>{@code GET /complete-auth} resolves the deferred identity and hands control back to Keycloak.</li>
 * </ul>
 */
public class OID4VPIdentityProviderEndpoint {

    private static final Logger logger = Logger.getLogger(OID4VPIdentityProviderEndpoint.class);

    private static final int CLOCK_SKEW_SECONDS = 60;
    private static final int KB_JWT_MAX_AGE_SECONDS = 300;

    // Broker-internal endpoint routing, not part of the OID4VP protocol.
    public static final String REQUEST_OBJECT_PATH = "request-object";
    public static final String COMPLETE_AUTH_PATH = "complete-auth";
    public static final String STATUS_PATH = "status";

    // The cross device signal, carried as a query parameter on the request_uri and echoed on the
    // response_uri the request object advertises. Flipping it gains a wallet nothing, completion is
    // bound to the browser session cookie either way.
    public static final String FLOW_PARAM = "flow";
    public static final String FLOW_CROSS_DEVICE = "cross_device";

    // Status poll protocol with the login page.
    public static final String STATUS_KEY = "status";
    public static final String STATUS_REDIRECT_URI_KEY = "redirectUri";
    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_COMPLETE = "complete";
    public static final String STATUS_EXPIRED = "expired";
    public static final String STATUS_ERROR = "error";

    private final KeycloakSession session;
    private final RealmModel realm;
    private final OID4VPIdentityProvider provider;
    private final AuthenticationCallback callback;
    private final EventBuilder event;

    public OID4VPIdentityProviderEndpoint(
            KeycloakSession session,
            RealmModel realm,
            OID4VPIdentityProvider provider,
            AuthenticationCallback callback,
            EventBuilder event) {
        this.session = session;
        this.realm = realm;
        this.provider = provider;
        this.callback = callback;
        this.event = event;
    }

    @GET
    @Path("/request-object/{state}")
    public Response requestObject(@PathParam("state") String state, @QueryParam(FLOW_PARAM) String flow) {
        Map<String, String> stored = session.singleUseObjects().get(OID4VPIdentityProvider.CONTEXT_PREFIX + state);
        if (stored == null) {
            return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                    "Unknown or expired state", Errors.INVALID_REQUEST);
        }
        String requestObject;
        try {
            requestObject = buildRequestObject(state, RequestContext.fromMap(stored), isCrossDevice(flow))
                    .sign(provider.signingKey());
        } catch (RuntimeException e) {
            logger.errorf(e, "Failed to build the OID4VP request object: %s", e.getMessage());
            return loginError(Response.Status.INTERNAL_SERVER_ERROR, OAuthErrorException.SERVER_ERROR,
                    "Failed to build the request object", Errors.IDENTITY_PROVIDER_ERROR);
        }
        return Response.ok(requestObject).type(OID4VCConstants.REQUEST_OBJECT_MEDIA_TYPE)
                .cacheControl(CacheControlUtil.noCache()).build();
    }

    @POST
    @Path("/")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response directPost(@FormParam(OID4VCConstants.VP_TOKEN) String vpToken,
            @FormParam(OAuth2Constants.STATE) String state,
            @FormParam(OAuth2Constants.RESPONSE) String response,
            @FormParam(OAuth2Constants.ERROR) String error,
            @FormParam(OAuth2Constants.ERROR_DESCRIPTION) String errorDescription,
            @QueryParam(FLOW_PARAM) String flow) {
        RequestContext requestContext;
        if (StringUtil.isNotBlank(response)) {
            // direct_post.jwt, a JWE whose plaintext carries vp_token or error, and state.
            DecryptedResponse decrypted;
            try {
                decrypted = decryptResponse(response);
            } catch (VerificationException e) {
                logger.warnf("OID4VP encrypted response rejected: %s", e.getMessage());
                return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                        e.getMessage(), Errors.INVALID_REQUEST);
            }
            vpToken = decrypted.vpToken();
            error = decrypted.error();
            errorDescription = decrypted.errorDescription();
            state = decrypted.state();
            requestContext = decrypted.context();
        } else {
            if ((StringUtil.isBlank(vpToken) && StringUtil.isBlank(error)) || StringUtil.isBlank(state)) {
                return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                        "Missing vp_token, error or state", Errors.INVALID_REQUEST);
            }
            Map<String, String> stored = session.singleUseObjects().get(OID4VPIdentityProvider.CONTEXT_PREFIX + state);
            if (stored == null) {
                return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                        "Unknown or expired state", Errors.INVALID_REQUEST);
            }
            requestContext = RequestContext.fromMap(stored);
            // The request object promised an encrypted response, so a plain post is a downgrade. Only an
            // error may be sent unencrypted, by a wallet unable to encrypt it (OID4VP 1.0 §8.3.1).
            if (requestContext.isEncrypted() && StringUtil.isBlank(error)) {
                return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                        "Expected an encrypted response", Errors.INVALID_REQUEST);
            }
        }

        AuthenticationSessionModel authSession =
                resolveAuthSession(requestContext.rootSessionId(), requestContext.tabId());
        if (authSession == null) {
            return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                    "Authentication session not found", Errors.INVALID_REQUEST);
        }
        event.client(authSession.getClient());

        if (StringUtil.isNotBlank(error)) {
            return walletError(state, requestContext, error, errorDescription, isCrossDevice(flow));
        }

        String claimsJson;
        try {
            claimsJson = JsonSerialization.writeValueAsString(verifyPresentations(vpToken, requestContext.nonce()));
        } catch (Exception e) {
            logger.warnf("OID4VP presentation rejected: %s", e.getMessage());
            return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.ACCESS_DENIED, e.getMessage(),
                    Errors.IDENTITY_PROVIDER_LOGIN_FAILURE);
        }

        // Consuming the request context commits this presentation. The single use store guarantees one
        // winner, so a repeated direct_post or one racing on the other flow fails cleanly.
        if (session.singleUseObjects().remove(OID4VPIdentityProvider.CONTEXT_PREFIX + state) == null) {
            return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                    "Unknown or expired state", Errors.INVALID_REQUEST);
        }

        // The wallet cannot finish the browser login. Stash the verified claims for complete-auth,
        // where the browser turns them into the brokered identity, and mark the login as deferred
        // under a fresh response_code. Deliberately only the claims and not a serialized identity
        // context: deserializing and later reserializing a context restores stale user property
        // entries over whatever the identity provider mappers set in between.
        authSession.setAuthNote(OID4VPIdentityProvider.VERIFIED_CLAIMS_NOTE, claimsJson);
        return deferToBrowser(state, requestContext, null, isCrossDevice(flow));
    }

    // An error response of the wallet ends the presentation like a verified one does, and
    // complete-auth reports it in the browser. The wallet is not authenticated, so whoever knows the
    // state can end the presentation, but only the browser that started the login sees the result
    // and it can start over.
    protected Response walletError(String state, RequestContext requestContext, String error,
            String errorDescription, boolean crossDevice) {
        if (session.singleUseObjects().remove(OID4VPIdentityProvider.CONTEXT_PREFIX + state) == null) {
            return loginError(Response.Status.BAD_REQUEST, OAuthErrorException.INVALID_REQUEST,
                    "Unknown or expired state", Errors.INVALID_REQUEST);
        }
        event.event(EventType.IDENTITY_PROVIDER_LOGIN)
                .detail(Details.IDENTITY_PROVIDER, provider.getConfig().getAlias())
                .detail(Details.REASON, StringUtil.isBlank(errorDescription) ? error : error + ": " + errorDescription)
                .error(Errors.IDENTITY_PROVIDER_LOGIN_FAILURE);
        return deferToBrowser(state, requestContext, error, crossDevice);
    }

    // Leaves the outcome for complete-auth under a fresh response_code. The state may have leaked
    // through the request_uri, so only this direct_post response reveals the response_code (OID4VP
    // session fixation defense).
    protected Response deferToBrowser(String state, RequestContext requestContext, String error,
            boolean crossDevice) {
        String responseCode = UUID.randomUUID().toString();
        Map<String, String> deferred = new HashMap<>();
        deferred.put(OID4VPIdentityProvider.KEY_ROOT_SESSION_ID, requestContext.rootSessionId());
        deferred.put(OID4VPIdentityProvider.KEY_TAB_ID, requestContext.tabId());
        deferred.put(OID4VPIdentityProvider.KEY_RESPONSE_CODE, responseCode);
        if (crossDevice) {
            deferred.put(OID4VPIdentityProvider.KEY_CROSS_DEVICE, Boolean.TRUE.toString());
        }
        if (error != null) {
            deferred.put(OID4VPIdentityProvider.KEY_ERROR, error);
        }
        session.singleUseObjects().put(OID4VPIdentityProvider.DEFERRED_PREFIX + state,
                realm.getAccessCodeLifespanLogin(), deferred);

        return crossDevice
                ? Response.ok(Map.of())
                        .type(MediaType.APPLICATION_JSON_TYPE).cacheControl(CacheControlUtil.noCache()).build()
                : Response.ok(Map.of(OAuth2Constants.REDIRECT_URI, completeAuthUrl(state, responseCode)))
                        .type(MediaType.APPLICATION_JSON_TYPE).cacheControl(CacheControlUtil.noCache()).build();
    }

    // Tells the polling login page whether the cross device presentation arrived. It only reads, the
    // deferred identity is consumed by complete-auth alone. The state may have leaked through the QR
    // code, so nothing is revealed before the browser session cookie matches.
    @GET
    @Path("/" + STATUS_PATH)
    @Produces(MediaType.APPLICATION_JSON)
    public Response status(@QueryParam(OAuth2Constants.STATE) String state) {
        if (StringUtil.isBlank(state)) {
            return statusResponse(Response.Status.BAD_REQUEST, STATUS_ERROR, null);
        }
        RootAuthenticationSessionModel cookieRootSession =
                new AuthenticationSessionManager(session).getCurrentRootAuthenticationSession(realm);
        if (cookieRootSession == null) {
            return statusResponse(Response.Status.OK, STATUS_ERROR, null);
        }

        Map<String, String> complete = session.singleUseObjects().get(OID4VPIdentityProvider.DEFERRED_PREFIX + state);
        if (complete != null) {
            if (!cookieRootSession.getId().equals(complete.get(OID4VPIdentityProvider.KEY_ROOT_SESSION_ID))
                    || !Boolean.parseBoolean(complete.get(OID4VPIdentityProvider.KEY_CROSS_DEVICE))) {
                return statusResponse(Response.Status.OK, STATUS_ERROR, null);
            }

            return statusResponse(Response.Status.OK, STATUS_COMPLETE,
                    completeAuthUrl(state, complete.get(OID4VPIdentityProvider.KEY_RESPONSE_CODE)));
        }

        Map<String, String> stored = session.singleUseObjects().get(OID4VPIdentityProvider.CONTEXT_PREFIX + state);
        if (stored != null) {
            if (!cookieRootSession.getId().equals(RequestContext.fromMap(stored).rootSessionId())) {
                return statusResponse(Response.Status.OK, STATUS_ERROR, null);
            }
            return statusResponse(Response.Status.OK, STATUS_PENDING, null);
        }
        // Expired, already consumed by complete-auth or finished on the same device. All terminal.
        return statusResponse(Response.Status.OK, STATUS_EXPIRED, null);
    }

    @GET
    @Path("/complete-auth")
    public Response completeAuth(@QueryParam(OID4VPIdentityProvider.KEY_STATE) String state,
            @QueryParam(OID4VCConstants.RESPONSE_CODE) String responseCode) {
        // Validate the response_code before consuming the entry. The state may have leaked, so a
        // request without the matching response_code must not be able to void a pending completion.
        Map<String, String> deferred =
                session.singleUseObjects().get(OID4VPIdentityProvider.DEFERRED_PREFIX + state);
        if (deferred == null || responseCode == null
                || !responseCode.equals(deferred.get(OID4VPIdentityProvider.KEY_RESPONSE_CODE))) {
            return loginErrorPage(null, Messages.SESSION_NOT_ACTIVE);
        }
        // The atomic remove picks a single winner among racing requests that carry the correct code.
        if (session.singleUseObjects().remove(OID4VPIdentityProvider.DEFERRED_PREFIX + state) == null) {
            return loginErrorPage(null, Messages.SESSION_NOT_ACTIVE);
        }

        AuthenticationSessionModel authSession = resolveAuthSession(
                deferred.get(OID4VPIdentityProvider.KEY_ROOT_SESSION_ID), deferred.get(OID4VPIdentityProvider.KEY_TAB_ID));
        if (authSession == null) {
            return loginErrorPage(null, Messages.SESSION_NOT_ACTIVE);
        }

        // Bind completion to the browser that started the login. Its authentication session cookie must
        // match the session the request handle was issued for, so a leaked handle alone cannot finish it.
        RootAuthenticationSessionModel cookieRootSession =
                new AuthenticationSessionManager(session).getCurrentRootAuthenticationSession(realm);
        if (cookieRootSession == null
                || !cookieRootSession.getId().equals(deferred.get(OID4VPIdentityProvider.KEY_ROOT_SESSION_ID))) {
            return loginErrorPage(authSession, Messages.SESSION_NOT_ACTIVE);
        }

        session.getContext().setAuthenticationSession(authSession);
        session.getContext().setClient(authSession.getClient());

        String error = deferred.get(OID4VPIdentityProvider.KEY_ERROR);
        if (error != null) {
            // Both lead back to the login page, where the user can try again.
            return OAuthErrorException.ACCESS_DENIED.equals(error)
                    ? callback.cancelled(provider.getConfig())
                    : callback.error(provider.getConfig(), Errors.IDENTITY_PROVIDER_LOGIN_FAILURE,
                            Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
        }

        String claimsJson = authSession.getAuthNote(OID4VPIdentityProvider.VERIFIED_CLAIMS_NOTE);
        if (claimsJson == null) {
            return loginErrorPage(authSession, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
        }
        authSession.removeAuthNote(OID4VPIdentityProvider.VERIFIED_CLAIMS_NOTE);

        BrokeredIdentityContext context;
        try {
            context = toBrokeredContext(JsonSerialization.readValue(claimsJson, JsonNode.class), authSession);
        } catch (IllegalStateException | IOException e) {
            logger.warnf("OID4VP login not completed: %s", e.getMessage());
            return loginErrorPage(authSession, Messages.IDENTITY_PROVIDER_UNEXPECTED_ERROR);
        }
        return callback.authenticated(context);
    }

    protected RequestObject buildRequestObject(String state, RequestContext requestContext, boolean crossDevice) {
        String clientId = provider.clientId();
        Instant now = Instant.now();

        RequestObject requestObject = new RequestObject()
                .clientId(clientId)
                .responseType(OID4VCConstants.VP_TOKEN)
                .responseMode(requestContext.isEncrypted()
                        ? OID4VCConstants.RESPONSE_MODE_DIRECT_POST_JWT
                        : OID4VCConstants.RESPONSE_MODE_DIRECT_POST)
                .responseUri(responseUri(crossDevice))
                .nonce(requestContext.nonce())
                .state(state)
                .clientMetadata(requestContext.clientMetadata())
                .dcqlQuery(dcqlQuery());
        requestObject.id(UUID.randomUUID().toString());
        requestObject.iat(now.getEpochSecond());
        requestObject.exp(now.plusSeconds(realm.getAccessCodeLifespanLogin()).getEpochSecond());
        requestObject.issuer(clientId);
        requestObject.audience(OID4VCConstants.SELF_ISSUED_V2);
        return requestObject;
    }

    protected DcqlQuery dcqlQuery() {
        OID4VPIdentityProviderConfig config = provider.getConfig();
        return DcqlQuery.fromMappers(session.getKeycloakSessionFactory(),
                session.identityProviders().getMappersByAliasStream(config.getAlias()),
                config.getRequestedCredentials());
    }

    protected DecryptedResponse decryptResponse(String response) throws VerificationException {
        ParsedResponse parsed;
        try {
            parsed = ResponseEncryption.parse(response);
        } catch (JWEException e) {
            throw new VerificationException("Malformed encrypted response", e);
        }
        // The ephemeral key was issued with the state as its kid.
        String state = parsed.keyId();
        if (StringUtil.isBlank(state)) {
            throw new VerificationException("Encrypted response is missing the key id");
        }

        Map<String, String> stored = session.singleUseObjects().get(OID4VPIdentityProvider.CONTEXT_PREFIX + state);
        if (stored == null) {
            // The kid is the state, so a consumed or expired login lands here. The message matches the
            // plain mode so a late second presentation reads the same in both response modes.
            throw new VerificationException("Unknown or expired state");
        }
        RequestContext requestContext = RequestContext.fromMap(stored);
        if (!requestContext.isEncrypted()) {
            // A plain flow never advertised a key, so a JWE naming its state as kid must not resolve one.
            throw new VerificationException("Unknown or expired response encryption key");
        }

        JsonNode payload;
        try {
            String plaintext = ResponseEncryption.decrypt(parsed,
                    requestContext.encryptionKey().privateKey());
            payload = JsonSerialization.readValue(plaintext, JsonNode.class);
        } catch (JWEException | IOException e) {
            throw new VerificationException("Failed to decrypt the response", e);
        }

        String error = payload.path(OAuth2Constants.ERROR).asText(null);
        JsonNode vpTokenNode = payload.get(OID4VCConstants.VP_TOKEN);
        if (StringUtil.isBlank(error) && (vpTokenNode == null || vpTokenNode.isNull()
                || (vpTokenNode.isTextual() && StringUtil.isBlank(vpTokenNode.asText())))) {
            throw new VerificationException("Encrypted response is missing vp_token");
        }
        // The state sealed inside the ciphertext must match the one this key id was issued for.
        JsonNode stateNode = payload.get(OAuth2Constants.STATE);
        if (stateNode == null || !state.equals(stateNode.asText())) {
            throw new VerificationException("Encrypted response state mismatch");
        }
        if (StringUtil.isNotBlank(error)) {
            return new DecryptedResponse(null, error,
                    payload.path(OAuth2Constants.ERROR_DESCRIPTION).asText(null), state, requestContext);
        }

        String vpToken;
        try {
            vpToken = vpTokenNode.isTextual() ? vpTokenNode.asText()
                    : JsonSerialization.writeValueAsString(vpTokenNode);
        } catch (IOException e) {
            throw new VerificationException("Malformed vp_token in the encrypted response", e);
        }
        return new DecryptedResponse(vpToken, null, null, state, requestContext);
    }

    /**
     * Verifies the presentation of each presented credential against its credential query.
     * The presented credentials must satisfy the required credential sets.
     *
     * @return the disclosed claims of the presented credentials by credential id
     */
    protected ObjectNode verifyPresentations(String vpToken, String nonce) throws VerificationException {
        RequestedCredentials requested = provider.getConfig().getRequestedCredentials();
        Map<String, String> presentations = extractPresentations(vpToken, requested);
        if (!requested.isSatisfiedBy(presentations.keySet())) {
            throw new VerificationException("vp_token does not contain the required credentials, presented were "
                    + presentations.keySet());
        }
        Map<String, DcqlQuery.CredentialQuery> queries = dcqlQuery().credentials().stream()
                .collect(Collectors.toMap(DcqlQuery.CredentialQuery::id, Function.identity()));
        ObjectNode claims = JsonSerialization.mapper.createObjectNode();
        for (RequestedCredentials.Credential credential : requested.credentials()) {
            String presentation = presentations.get(credential.id());
            if (presentation == null) {
                continue;
            }
            SdJwtVpVerificationResult result = verifyPresentation(credential, Objects.requireNonNull(queries.get(credential.id())),
                    presentation, nonce);
            claims.set(credential.id(), result.getClaims());
        }
        return claims;
    }

    protected SdJwtVpVerificationResult verifyPresentation(RequestedCredentials.Credential credential,
            DcqlQuery.CredentialQuery query, String presentation, String nonce) throws VerificationException {
        SdJwtVP sdJwtVP;
        try {
            sdJwtVP = SdJwtVP.of(presentation);
        } catch (IllegalArgumentException e) {
            throw new VerificationException("Malformed vp_token presentation", e);
        }

        requireAcceptedAlgorithm(sdJwtVP.getIssuerSignedJWT().getJwsHeader().getRawAlgorithm(), "issuer signed JWT");
        Optional<KeyBindingJWT> keyBindingJwt = sdJwtVP.getKeyBindingJWT();
        if (keyBindingJwt.isPresent()) {
            requireAcceptedAlgorithm(keyBindingJwt.get().getJwsHeader().getRawAlgorithm(), "key binding JWT");
        }

        // Credentials can be arbitrarily old, so the issuer JWT iat is not bounded. Expiry is still
        // enforced via exp. The key binding JWT must instead be fresh.
        IssuerSignedJwtVerificationOpts issuerOpts = IssuerSignedJwtVerificationOpts.builder()
                .withClockSkew(CLOCK_SKEW_SECONDS)
                .withIatCheck(null)
                .withExpCheck(true)
                .withNbfCheck(true)
                .build();
        KeyBindingJwtVerificationOpts kbOpts = KeyBindingJwtVerificationOpts.builder()
                .withKeyBindingRequired(true)
                .withClockSkew(CLOCK_SKEW_SECONDS)
                .withIatCheck(KB_JWT_MAX_AGE_SECONDS)
                .withExpCheck(true)
                .withNbfCheck(true)
                .withAudCheck(provider.clientId())
                .withNonceCheck(nonce)
                .build();

        TrustedSdJwtIssuer trustedIssuer = provider.trustedIssuerResolver(credential)
                .resolve(sdJwtVP.getIssuerSignedJWT());
        return new SdJwtPresentationConsumer().verifySdJwtPresentation(
                sdJwtVP, query, List.of(trustedIssuer), issuerOpts, kbOpts);
    }

    private static void requireAcceptedAlgorithm(String algorithm, String jwt) throws VerificationException {
        if (!OID4VPIdentityProvider.ACCEPTED_ALGORITHMS.contains(algorithm)) {
            throw new VerificationException("Unsupported " + jwt + " signature algorithm " + algorithm);
        }
    }

    /**
     * The DCQL vp_token is a JSON object keyed by credential id whose value is an array of
     * presentations (OID4VP 1.0 §8.1). A single presentation is also accepted as a string. Only one
     * presentation per credential is supported, since no credential query allows multiple.
     *
     * @return the presentation by credential id
     */
    static Map<String, String> extractPresentations(String vpToken, RequestedCredentials requested)
            throws VerificationException {
        JsonNode token;
        try {
            token = JsonSerialization.readValue(vpToken, JsonNode.class);
        } catch (IOException e) {
            throw new VerificationException("vp_token must be a JSON object keyed by credential id", e);
        }
        if (token == null || !token.isObject()) {
            throw new VerificationException("vp_token must be a JSON object keyed by credential id");
        }

        Map<String, String> presentations = new HashMap<>();
        for (Map.Entry<String, JsonNode> entry : token.properties()) {
            String credentialId = entry.getKey();
            if (requested.credential(credentialId).isEmpty()) {
                throw new VerificationException("vp_token contains the credential '" + credentialId
                        + "', which is not requested");
            }
            JsonNode presentation = entry.getValue();
            if (presentation.isArray()) {
                if (presentation.size() != 1) {
                    throw new VerificationException(
                            "vp_token must carry exactly one presentation of the credential '" + credentialId + "'");
                }
                presentation = presentation.get(0);
            }
            if (!presentation.isTextual() || StringUtil.isBlank(presentation.textValue())) {
                throw new VerificationException(
                        "vp_token does not contain a presentation of the credential '" + credentialId + "'");
            }
            presentations.put(credentialId, presentation.textValue());
        }
        return presentations;
    }

    // The principal claim becomes the brokered subject. Rejects presentations without a usable value.
    protected String requirePrincipalClaim(RequestedCredentials.Principal principal, JsonNode claims) {
        List<JsonNode> values = principal.claimPath().select(claims);
        JsonNode value = values.size() == 1 ? values.get(0) : null;
        if (value == null || value.isNull() || !value.isValueNode() || StringUtil.isBlank(value.asText())) {
            throw new IllegalStateException("The credential '" + principal.credential()
                    + "' does not contain a usable value for the principal claim '" + principal.claim() + "'");
        }
        return value.asText();
    }

    protected BrokeredIdentityContext toBrokeredContext(JsonNode claims, AuthenticationSessionModel authSession) {
        RequestedCredentials.Principal principal = provider.getConfig().getRequestedCredentials().principal();
        JsonNode principalClaims = claims.get(principal.credential());
        String subject = requirePrincipalClaim(principal, principalClaims);
        // A subject is only unique within its credential type, so the link carries the verified vct
        String federatedUserId = principalClaims.get(OID4VCConstants.CLAIM_NAME_VCT).asText() + "#" + subject;

        BrokeredIdentityContext context = new BrokeredIdentityContext(federatedUserId, provider.getConfig());
        context.setIdp(provider);
        context.setUsername(subject);
        context.setModelUsername(subject);
        context.setBrokerUserId(provider.getConfig().getAlias() + "." + federatedUserId);
        context.setAuthenticationSession(authSession);

        JsonNode email = principalClaims.get(IDToken.EMAIL);
        if (email != null && email.isValueNode()) {
            context.setEmail(email.asText());
        }

        // Expose disclosed claims so the OID4VP identity provider mappers can consume them.
        context.getContextData().put(OID4VPIdentityProvider.CREDENTIAL_CLAIMS, claims);
        return context;
    }

    protected AuthenticationSessionModel resolveAuthSession(String rootSessionId, String tabId) {
        if (StringUtil.isBlank(rootSessionId) || StringUtil.isBlank(tabId)) {
            return null;
        }
        RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, rootSessionId);
        return root == null ? null : root.getAuthenticationSessions().get(tabId);
    }

    // The broker endpoint base, shared with the provider that builds the request_uri.
    public static UriBuilder endpointBaseUri(UriBuilder baseUriBuilder, String realmName, String alias) {
        return baseUriBuilder.path("realms").path(realmName).path("broker").path(alias).path("endpoint");
    }

    // The response_uri advertised in the request object. The wallet posts back to it verbatim, which
    // carries the cross device signal into directPost.
    protected String responseUri(boolean crossDevice) {
        UriBuilder uri = endpointBaseUri(session.getContext().getUri().getBaseUriBuilder(), realm.getName(),
                provider.getConfig().getAlias());
        if (crossDevice) {
            uri.queryParam(FLOW_PARAM, FLOW_CROSS_DEVICE);
        }
        return uri.build().toString();
    }

    protected static boolean isCrossDevice(String flow) {
        return FLOW_CROSS_DEVICE.equals(flow);
    }

    protected static Response statusResponse(Response.Status httpStatus, String status, String redirectUri) {
        Map<String, String> body = redirectUri == null
                ? Map.of(STATUS_KEY, status)
                : Map.of(STATUS_KEY, status, STATUS_REDIRECT_URI_KEY, redirectUri);
        return Response.status(httpStatus).entity(body)
                .type(MediaType.APPLICATION_JSON_TYPE).cacheControl(CacheControlUtil.noCache()).build();
    }

    protected String completeAuthUrl(String state, String responseCode) {
        return endpointBaseUri(session.getContext().getUri().getBaseUriBuilder(), realm.getName(),
                provider.getConfig().getAlias())
                .path(COMPLETE_AUTH_PATH)
                .queryParam(OID4VPIdentityProvider.KEY_STATE, state)
                .queryParam(OID4VCConstants.RESPONSE_CODE, responseCode)
                .build().toString();
    }

    // Wallet facing failures, fired as a broker login error and returned as an OAuth error response.
    protected Response loginError(Response.Status status, String error, String description, String eventError) {
        event.event(EventType.IDENTITY_PROVIDER_LOGIN).detail(Details.REASON, description).error(eventError);
        return errorResponse(status, error, description);
    }

    // Browser facing failures during complete-auth, fired as a broker login error and rendered as a
    // localized error page from the given message bundle key.
    protected Response loginErrorPage(AuthenticationSessionModel authSession, String messageKey) {
        event.event(EventType.IDENTITY_PROVIDER_LOGIN).detail(Details.REASON, messageKey)
                .error(Errors.IDENTITY_PROVIDER_LOGIN_FAILURE);
        return ErrorPage.error(session, authSession, Response.Status.BAD_REQUEST, messageKey);
    }

    protected static Response errorResponse(Response.Status status, String error, String description) {
        return Response.status(status)
                .entity(new OAuth2ErrorRepresentation(error, description))
                .type(MediaType.APPLICATION_JSON_TYPE)
                .cacheControl(CacheControlUtil.noCache())
                .build();
    }
}
