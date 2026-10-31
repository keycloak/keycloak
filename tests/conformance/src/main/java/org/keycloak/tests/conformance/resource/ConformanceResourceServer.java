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

package org.keycloak.tests.conformance.resource;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.TokenVerifier;
import org.keycloak.common.VerificationException;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.CryptoUtils;
import org.keycloak.http.HttpRequest;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.jose.jws.JWSInputException;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.TokenManager;
import org.keycloak.protocol.oidc.TokenManager.NotBeforeCheck;
import org.keycloak.protocol.oidc.verifier.TokenVerifierProvider;
import org.keycloak.protocol.oidc.verifier.TokenVerifierProviderManager;
import org.keycloak.representations.AccessToken;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.AppAuthManager;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.util.DPoPUtil;
import org.keycloak.services.util.MtlsHoKTokenUtil;
import org.keycloak.services.util.UserSessionUtil;
import org.keycloak.util.TokenUtil;

import org.jboss.logging.Logger;

/**
 * A resource server for the FAPI conformance tests, which call it as the resource endpoint with the sender constrained
 * access token. It stands in for a deployment's resource server or API gateway: it validates the access token the
 * way Keycloak's userinfo endpoint does, including its DPoP or certificate binding, but does not require the openid
 * scope, so the plain OAuth profiles can call it too, and it sends the Date and x-fapi-interaction-id headers FAPI
 * requires of resource server responses. As FAPI 2.0 requires, it only accepts DPoP proofs signed with PS256, ES256
 * or EdDSA, whereas Keycloak's DPoP proof validation accepts every asymmetric algorithm Keycloak supports.
 * <p>
 * It is test infrastructure, not a recommended way to protect resources with Keycloak.
 */
public class ConformanceResourceServer implements RealmResourceProvider {

    private static final Logger LOGGER = Logger.getLogger(ConformanceResourceServer.class);

    private static final String FAPI_INTERACTION_ID = "x-fapi-interaction-id";

    // The HTTP date format (RFC 9110, section 5.6.7), whose day has two digits, unlike RFC_1123_DATE_TIME
    private static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ENGLISH);

    // The signature algorithms FAPI 2.0 permits (FAPI 2.0 Security Profile, section 5.4)
    private static final Set<String> FAPI2_ALGORITHMS = Set.of(Algorithm.PS256, Algorithm.ES256, Algorithm.EdDSA);

    private final KeycloakSession session;

    public ConformanceResourceServer(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public Object getResource() {
        return this;
    }

    @GET
    @Path("/")
    @Produces(MediaType.APPLICATION_JSON)
    public Response get() {
        return resource();
    }

    @POST
    @Path("/")
    @Produces(MediaType.APPLICATION_JSON)
    public Response post() {
        return resource();
    }

    private Response resource() {
        HttpRequest request = session.getContext().getHttpRequest();
        String interactionId = request.getHttpHeaders().getHeaderString(FAPI_INTERACTION_ID);
        if (interactionId == null || interactionId.isBlank()) {
            interactionId = UUID.randomUUID().toString();
        }

        Response.ResponseBuilder response;
        try {
            AccessToken token = verifyAccessToken(request);
            response = Response.ok(Map.of("sub", token.getSubject(), "client_id", token.getIssuedFor()),
                    MediaType.APPLICATION_JSON_TYPE);
        } catch (VerificationException | RuntimeException e) {
            LOGGER.debugf("Rejected the access token: %s", e.getMessage());
            response = Response.status(Response.Status.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, challengeScheme(request) + " error=\"invalid_token\"");
        }
        return response
                .header(HttpHeaders.DATE, HTTP_DATE.format(ZonedDateTime.now(ZoneOffset.UTC)))
                .header(FAPI_INTERACTION_ID, interactionId)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .build();
    }

    private AccessToken verifyAccessToken(HttpRequest request) throws VerificationException {
        RealmModel realm = session.getContext().getRealm();
        AppAuthManager.AuthHeader authHeader =
                AppAuthManager.extractAuthorizationHeaderTokenOrReturnNull(request.getHttpHeaders());
        if (authHeader == null) {
            throw new VerificationException("Missing access token");
        }
        checkDPoPProofAlgorithm(request);

        TokenVerifier<AccessToken> verifier = TokenVerifier.create(authHeader.getToken(), AccessToken.class)
                .withDefaultChecks()
                .realmUrl(Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName()));
        new TokenVerifierProviderManager().additionalAccessTokenVerifications(
                new TokenVerifierProvider.TokenVerifierProviderContext(verifier, session, realm, session.getContext().getUri()));
        verifier = DPoPUtil.withDPoPVerifier(verifier, realm, new DPoPUtil.Validator(session)
                .request(request)
                .uriInfo(session.getContext().getUri())
                .accessToken(authHeader.getToken()));

        JWSHeader header = verifier.getHeader();
        if (header.getRawAlgorithm() == null) {
            throw new VerificationException("Missing token algorithm");
        }
        verifier.verifierContext(CryptoUtils.getSignatureProvider(session, header.getRawAlgorithm()).verifier(header.getKeyId()));
        AccessToken token = verifier.verify().getToken();

        ClientModel client = realm.getClientByClientId(token.getIssuedFor());
        if (client == null || !client.isEnabled()) {
            throw new VerificationException("Client not found or disabled");
        }
        TokenVerifier.createWithoutSignature(token)
                .withChecks(NotBeforeCheck.forModel(realm), NotBeforeCheck.forModel(client),
                        new TokenManager.TokenRevocationCheck(session))
                .verify();

        UserSessionUtil.UserSessionValidationResult userSession =
                UserSessionUtil.findValidSessionForAccessToken(session, realm, token, client, invalidUserSession -> {});
        if (userSession.getError() != null) {
            throw new VerificationException("Invalid user session: " + userSession.getError());
        }
        if (!TokenManager.isUserValid(session, realm, token, userSession.getUserSession().getUser())) {
            throw new VerificationException("User not found, disabled or not valid");
        }

        if (OIDCAdvancedConfigWrapper.fromClientModel(client).isUseMtlsHokToken()
                && !MtlsHoKTokenUtil.verifyTokenBindingWithClientCertificate(token, request, session)) {
            throw new VerificationException(MtlsHoKTokenUtil.CERT_VERIFY_ERROR_DESC);
        }
        return token;
    }

    private static void checkDPoPProofAlgorithm(HttpRequest request) throws VerificationException {
        String dPoP = request.getHttpHeaders().getHeaderString(OAuth2Constants.DPOP_HTTP_HEADER);
        if (dPoP == null) {
            return;
        }
        String algorithm;
        try {
            algorithm = new JWSInput(dPoP).getHeader().getRawAlgorithm();
        } catch (JWSInputException e) {
            throw new VerificationException("Malformed DPoP proof", e);
        }
        if (!FAPI2_ALGORITHMS.contains(algorithm)) {
            throw new VerificationException("DPoP proof signature algorithm not permitted by FAPI 2.0: " + algorithm);
        }
    }

    private static String challengeScheme(HttpRequest request) {
        String authorization = request.getHttpHeaders().getHeaderString(HttpHeaders.AUTHORIZATION);
        return authorization != null && authorization.regionMatches(true, 0, TokenUtil.TOKEN_TYPE_DPOP, 0,
                TokenUtil.TOKEN_TYPE_DPOP.length()) ? TokenUtil.TOKEN_TYPE_DPOP : TokenUtil.TOKEN_TYPE_BEARER;
    }

    @Override
    public void close() {
    }
}
