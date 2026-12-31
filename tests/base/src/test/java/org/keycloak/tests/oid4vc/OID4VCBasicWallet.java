package org.keycloak.tests.oid4vc;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.ws.rs.HttpMethod;

import org.keycloak.OID4VCConstants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.authentication.authenticators.client.AttestationBasedClientAuthenticator.ClientAttestationPoPJwt;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.AsymmetricSignatureSignerContext;
import org.keycloak.crypto.ECDSASignatureSignerContext;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jwe.JWE;
import org.keycloak.jose.jwe.JWEConstants;
import org.keycloak.jose.jwe.JWEHeader;
import org.keycloak.jose.jwk.ECPublicJWK;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jwk.JWKParser;
import org.keycloak.jose.jwk.RSAPublicJWK;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.jose.jws.JWSInputException;
import org.keycloak.protocol.oid4vc.model.CredentialIssuer;
import org.keycloak.protocol.oid4vc.model.CredentialOfferURI;
import org.keycloak.protocol.oid4vc.model.CredentialRequest;
import org.keycloak.protocol.oid4vc.model.CredentialResponse;
import org.keycloak.protocol.oid4vc.model.CredentialResponse.Credential;
import org.keycloak.protocol.oid4vc.model.CredentialsOffer;
import org.keycloak.protocol.oid4vc.model.OID4VCAuthorizationDetail;
import org.keycloak.protocol.oid4vc.model.ProofType;
import org.keycloak.protocol.oid4vc.model.Proofs;
import org.keycloak.protocol.oid4vc.model.SupportedCredentialConfiguration;
import org.keycloak.protocol.oidc.representations.OIDCConfigurationRepresentation;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.sdjwt.vp.SdJwtVP;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.tests.oid4vc.abca.OIDCClientAttester;
import org.keycloak.tests.oid4vc.abca.OIDCMockClientAttester;
import org.keycloak.testsuite.util.oauth.AccessTokenRequest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.LoginUrlBuilder;
import org.keycloak.testsuite.util.oauth.PkceGenerator;
import org.keycloak.testsuite.util.oauth.RefreshRequest;
import org.keycloak.testsuite.util.oauth.oid4vc.CredentialOfferRequest;
import org.keycloak.testsuite.util.oauth.oid4vc.CredentialOfferResponse;
import org.keycloak.testsuite.util.oauth.oid4vc.CredentialOfferUriRequest;
import org.keycloak.testsuite.util.oauth.oid4vc.CredentialOfferUriResponse;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vcCredentialRequest;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vcCredentialResponse;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vcNonceRequest;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vpDirectPostResponse;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vpRequestObjectResponse;
import org.keycloak.testsuite.util.oauth.oid4vc.PreAuthorizedCodeGrantRequest;
import org.keycloak.util.DPoPGenerator;
import org.keycloak.util.JsonSerialization;
import org.keycloak.util.TokenUtil;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.keycloak.OAuth2Constants.DPOP_JWT_HEADER_TYPE;
import static org.keycloak.authentication.authenticators.client.AttestationBasedClientAuthenticator.OAUTH_CLIENT_ATTESTATION_POP_JWT_TYPE;
import static org.keycloak.constants.OID4VCIConstants.CREDENTIAL_OFFER_CREATE;
import static org.keycloak.tests.oid4vc.OID4VCAuthorizationDetailsUtil.getAuthorizationDetailsFromAccessToken;
import static org.keycloak.tests.oid4vc.OID4VCIssuerTestBase.TEST_PASSWORD;
import static org.keycloak.tests.oid4vc.OID4VCIssuerTestBase.VCTestRealmConfig.TEST_REALM_NAME;
import static org.keycloak.tests.oid4vc.OID4VCProofTestUtils.createRsaKeyPair;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.ACCESS_TOKEN_RESPONSE_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.AUTHORIZATION_SERVER_METADATA_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.AttachmentKey;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.CLIENT_ATTESTER_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.CREDENTIALS_OFFER_RESPONSE_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.CREDENTIALS_OFFER_URI_RESPONSE_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.CREDENTIALS_RESPONSE_ATTACHMENT_KEY;
import static org.keycloak.tests.oid4vc.OID4VCTestContext.ISSUER_METADATA_ATTACHMENT_KEY;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A specialized Wallet facade for OID4VCI integration tests.
 *
 * <p>This class orchestrates OID4VCI message flows (Credential Offer, Authorization Request,
 * Token Exchange, Credential Request) using the Keycloak test framework.
 *
 * <p>It maintains internal session state (tracks logged-in users) to facilitate
 * automated cleanup and mimics the behavior of a mobile wallet app.
 *
 * @author <a href="mailto:tdiesler@ibm.com">Thomas Diesler</a>
 */
public class OID4VCBasicWallet {

    private final Keycloak keycloak;
    private final OAuthClient oauth;

    final Set<String> loginUsers = new HashSet<>();

    public OID4VCBasicWallet(Keycloak keycloak, OAuthClient oauth) {
        this.keycloak = keycloak;
        this.oauth = oauth;
    }

    /**
     * A composite action to create a credential offer uri with caller provided properties
     */
    public CredentialOfferURI createCredentialOfferUri(OID4VCTestContext ctx, Consumer<CredentialOfferUriRequest> consumer) {

        // Get Issuer AccessToken
        //
        AccessTokenResponse issTokenResponse = getAccessToken(ctx.getIssuer());

        // Exclude scope: <credScope>
        // Require role: credential-offer-create
        String issToken = validateIssuerAccessToken(issTokenResponse,
                List.of(), List.of(ctx.getScope()),
                List.of(CREDENTIAL_OFFER_CREATE.getName()), List.of());

        // Create CredentialOfferURI
        //
        CredentialOfferUriResponse credOfferUriRes;
        CredentialOfferUriRequest uriRequest = null;
        try {
            String credConfigId = ctx.getCredentialConfigurationId();
            uriRequest = credentialOfferUriRequest(ctx, credConfigId);
            consumer.accept(uriRequest.bearerToken(issToken));
            credOfferUriRes = uriRequest.send();
        } finally {
            if (uriRequest == null || !uriRequest.isPreAuthorized()) {
                logout(ctx.getIssuer());
            }
        }

        return credOfferUriRes.getCredentialOfferURI();
    }

    /**
     * A composite action to create a credential offer with caller provided properties
     */
    public CredentialsOffer createCredentialOffer(OID4VCTestContext ctx, Consumer<CredentialOfferUriRequest> consumer) {

        // Create CredentialOfferURI
        //
        CredentialOfferURI credOfferUri = createCredentialOfferUri(ctx, consumer);

        // Fetch the CredentialsOffer
        //
        CredentialOfferResponse credOfferResponse = credentialsOfferRequest(ctx, credOfferUri).send();
        return credOfferResponse.getCredentialsOffer();
    }

    public AccessTokenResponse getAccessToken(String username, String... scope) {
        PkceGenerator pkce = PkceGenerator.s256();
        AuthorizationEndpointResponse authResponse = authorizationRequest()
                .scope(scope)
                .codeChallenge(pkce)
                .send(username, TEST_PASSWORD);
        String authCode = authResponse.getCode();
        assertNotNull(authCode, "No auth code");
        AccessTokenResponse tokenResponse = oauth.accessTokenRequest(authCode)
                .codeVerifier(pkce)
                .send();
        assertNotNull(tokenResponse.getAccessToken(), "No AccessToken");
        return tokenResponse;
    }

    public CredentialIssuer getIssuerMetadata(OID4VCTestContext ctx) {
        var issuerMetadata = Optional.ofNullable(ctx.getAttachment(ISSUER_METADATA_ATTACHMENT_KEY))
                .orElse(oauth.oid4vc().doIssuerMetadataRequest().getMetadata());
        ctx.putAttachment(ISSUER_METADATA_ATTACHMENT_KEY, issuerMetadata);
        return issuerMetadata;
    }

    public OIDCConfigurationRepresentation getAuthorizationServerMetadata(OID4VCTestContext ctx) {
        var authServerMetadata = Optional.ofNullable(ctx.getAttachment(AUTHORIZATION_SERVER_METADATA_ATTACHMENT_KEY))
                .orElse(oauth.doWellKnownRequest());
        ctx.putAttachment(AUTHORIZATION_SERVER_METADATA_ATTACHMENT_KEY, authServerMetadata);
        return authServerMetadata;
    }

    public OIDCClientAttester getClientAttester(OID4VCTestContext ctx) {
        OIDCClientAttester attester = ctx.getAttachment(CLIENT_ATTESTER_ATTACHMENT_KEY);
        if (attester == null) {
            var kw = createRsaKeyPair("openid-abca-attester-key");
            attester = new OIDCMockClientAttester(kw);
            ctx.putAttachment(CLIENT_ATTESTER_ATTACHMENT_KEY, attester);
        }
        return attester;
    }

    public String buildClientAttestationJWT(OID4VCTestContext ctx, KeyWrapper walletKey) {
        KeyWrapper pubKeyWrapper = walletKey.cloneKey();
        pubKeyWrapper.setPrivateKey(null);
        String clientId = ctx.getClient().getClientId();
        OIDCClientAttester attester = getClientAttester(ctx);
        String attestationJwt = attester.attestWalletKey(clientId, pubKeyWrapper);
        return attestationJwt;
    }

    public String buildClientAttestationPoPJWT(OID4VCTestContext ctx, KeyWrapper walletKey) {
        var issuer = getIssuerMetadata(ctx).getCredentialIssuer();

        // Build Client Attestation PoP JWT
        //
        String clientId = ctx.getClient().getClientId();
        ClientAttestationPoPJwt body = new ClientAttestationPoPJwt()
                .audience(issuer)
                .issuer(clientId)
                .issuedNowWithTTL(300) // 5min
                .randomId();

        String attestationPoPJwt = new JWSBuilder()
                .type(OAUTH_CLIENT_ATTESTATION_POP_JWT_TYPE)
                .kid(walletKey.getKid())
                .jsonContent(body)
                .sign(new AsymmetricSignatureSignerContext(walletKey));
        return attestationPoPJwt;
    }

    public Proofs generateAttestationProof(OID4VCTestContext ctx, KeyWrapper attestationKey) {
        KeyWrapper proofKey = getECKeyPair(ctx, "proofKey");
        JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
        proofJwk.setKeyId(proofKey.getKid());
        proofJwk.setAlgorithm(proofKey.getAlgorithm());

        String nonce = oauth.oid4vc().doNonceRequest().getNonce();

        return Proofs.create(ProofType.ATTESTATION, OID4VCProofTestUtils.generateAttestationProof(
                attestationKey,
                nonce,
                List.of(proofJwk),
                List.of(OID4VCConstants.KeyAttestationResistanceLevels.HIGH),
                List.of(OID4VCConstants.KeyAttestationResistanceLevels.HIGH),
                null
        ));
    }

    public Proofs generateJwtProof(OID4VCTestContext ctx) {
        String nonce = nonceRequest().send().getNonce();
        KeyWrapper vcKey = getECKeyPair(ctx, null);
        return generateJwtProofs(ctx, nonce, vcKey);
    }

    public Proofs generateJwtProofs(OID4VCTestContext ctx, String nonce, KeyWrapper... keys) {
        String aud = getIssuerMetadata(ctx).getCredentialIssuer();
        if (keys == null || keys.length == 0) {
            throw new IllegalArgumentException("keys cannot be null or empty");
        }
        if (Arrays.stream(keys).anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("keys cannot contain null elements");
        }
        String[] proofValues = Arrays.stream(keys)
                .map(k -> OID4VCProofTestUtils.generateJwtProof(aud, nonce, k))
                .toArray(String[]::new);
        return Proofs.create(ProofType.JWT, proofValues);
    }

    /**
     * Builds an OID4VP presentation of an issued SD-JWT VC: it discloses every claim and adds a key
     * binding JWT signed by {@code holderKey} and bound to the verifier ({@code audience}, {@code nonce}).
     */
    public String present(String sdJwtVc, KeyWrapper holderKey, String audience, String nonce) {
        return SdJwtVP.of(sdJwtVc)
                .present(null, true, keyBindingClaims(audience, nonce), new ECDSASignatureSignerContext(holderKey));
    }

    private static ObjectNode keyBindingClaims(String audience, String nonce) {
        ObjectNode keyBindingClaims = JsonSerialization.mapper.createObjectNode();
        keyBindingClaims.put("aud", audience);
        keyBindingClaims.put("nonce", nonce);
        keyBindingClaims.put("iat", Time.currentTimeSeconds());
        return keyBindingClaims;
    }

    public String requestUri(String walletUrl) {
        Matcher matcher = Pattern.compile("request_uri=([^&]+)").matcher(walletUrl);
        if (!matcher.find()) {
            throw new IllegalStateException("Wallet link is missing request_uri: " + walletUrl);
        }
        return URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8);
    }

    public Oid4vpRequestObjectResponse fetchRequestObject(String requestUri) {
        return oauth.oid4vc().doOid4vpRequestObjectRequest(requestUri);
    }

    public String present(OID4VCTestContext ctx, JsonNode request) {
        return present(ctx, request, request.path("nonce").asText());
    }

    public String present(OID4VCTestContext ctx, JsonNode request, String nonce) {
        return vpToken(request, presentation(ctx, request, nonce));
    }

    public String presentation(OID4VCTestContext ctx, JsonNode request) {
        return presentation(ctx, request, request.path("nonce").asText());
    }

    public String presentation(OID4VCTestContext ctx, JsonNode request, String nonce) {
        String sdJwtVc = (String) ctx.getCredentialResponse().getCredentials().get(0).getCredential();
        return present(sdJwtVc, getECKeyPair(ctx), request.path("client_id").asText(), nonce);
    }

    /**
     * Builds a presentation that discloses the requested claims of a credential and leaves out the
     * withheld ones. The requested claims are those of the DCQL credential query with the id
     * {@code credentialId}. Claims are matched by name, so a nested claim goes with its top level
     * claim. Always disclosed claims like vct cannot be withheld.
     */
    public String presentationOfRequestedClaims(OID4VCTestContext ctx, JsonNode request, String credentialId,
            String... withheldClaims) {
        Set<String> disclosed = new HashSet<>();
        for (JsonNode credential : request.path("dcql_query").path("credentials")) {
            if (credential.path("id").asText().equals(credentialId)) {
                credential.path("claims").forEach(claim -> claim.path("path").forEach(component -> {
                    if (component.isTextual()) {
                        disclosed.add(component.textValue());
                    }
                }));
            }
        }
        disclosed.removeAll(List.of(withheldClaims));
        String sdJwtVc = (String) ctx.getCredentialResponse().getCredentials().get(0).getCredential();
        return SdJwtVP.of(sdJwtVc).presentWithSpecifiedClaims(List.copyOf(disclosed), false,
                keyBindingClaims(request.path("client_id").asText(), request.path("nonce").asText()),
                new ECDSASignatureSignerContext(getECKeyPair(ctx)));
    }

    /**
     * Wraps a presentation into a vp_token keyed by the id of the first credential the DCQL query
     * of the request asks for.
     */
    public static String vpToken(JsonNode request, String presentation) {
        String credentialId = request.path("dcql_query").path("credentials").path(0).path("id").asText();
        ObjectNode vpToken = JsonSerialization.mapper.createObjectNode();
        vpToken.putArray(credentialId).add(presentation);
        return vpToken.toString();
    }

    public Oid4vpDirectPostResponse directPost(JsonNode request, String vpToken) {
        return oauth.oid4vc().oid4vpDirectPostRequest(request.path("response_uri").asText())
                .vpToken(vpToken)
                .state(request.path("state").asText())
                .send();
    }

    public Oid4vpDirectPostResponse directPostError(JsonNode request, String error, String errorDescription) {
        return oauth.oid4vc().oid4vpDirectPostRequest(request.path("response_uri").asText())
                .error(error, errorDescription)
                .state(request.path("state").asText())
                .send();
    }

    public Oid4vpDirectPostResponse directPostJwt(JsonNode request, String encryptedResponse) {
        return oauth.oid4vc().oid4vpDirectPostRequest(request.path("response_uri").asText())
                .response(encryptedResponse)
                .send();
    }

    public static JsonNode encryptionJwk(JsonNode request) {
        return request.path("client_metadata").path("jwks").path("keys").path(0);
    }

    public String encryptedResponse(JsonNode request, String vpToken) {
        JsonNode jwk = encryptionJwk(request);
        return encryptResponse(request, vpToken, request.path("state").asText(), jwk, jwk.path("kid").asText());
    }

    public String encryptedError(JsonNode request, String error, String errorDescription) {
        JsonNode jwk = encryptionJwk(request);
        ObjectNode payload = JsonSerialization.mapper.createObjectNode();
        payload.put("error", error);
        payload.put("error_description", errorDescription);
        payload.put("state", request.path("state").asText());
        return encryptPayload(request, payload, jwk, jwk.path("kid").asText(), JWEConstants.A128GCM);
    }

    // Encrypts as a HAIP wallet would (apv bound to the request nonce).
    public String encryptResponse(JsonNode request, String vpToken, String state, JsonNode jwkNode, String kid) {
        return encryptResponse(request, vpToken, state, jwkNode, kid, JWEConstants.A128GCM);
    }

    public String encryptResponse(JsonNode request, String vpToken, String state, JsonNode jwkNode, String kid,
            String enc) {
        ObjectNode payload = JsonSerialization.mapper.createObjectNode();
        payload.put(OID4VCConstants.VP_TOKEN, vpToken);
        payload.put("state", state);
        return encryptPayload(request, payload, jwkNode, kid, enc);
    }

    private static String encryptPayload(JsonNode request, ObjectNode payload, JsonNode jwkNode, String kid, String enc) {
        try {
            JWK jwk = JsonSerialization.mapper.convertValue(jwkNode, JWK.class);
            PublicKey publicKey = JWKParser.create(jwk).toPublicKey();

            JWEHeader header = JWEHeader.builder()
                    .algorithm(JWEConstants.ECDH_ES)
                    .encryptionAlgorithm(enc)
                    .keyId(kid)
                    .agreementPartyVInfo(Base64Url.encode(request.path("nonce").asText().getBytes(StandardCharsets.UTF_8)))
                    .build();

            JWE jwe = new JWE().header(header)
                    .content(JsonSerialization.writeValueAsBytes(payload));
            jwe.getKeyStorage().setEncryptionKey(publicKey);
            return jwe.encodeJwe();
        } catch (Exception e) {
            throw new RuntimeException("Failed to encrypt the wallet response", e);
        }
    }

    public KeyWrapper getECKeyPair(OID4VCTestContext ctx) {
        return getECKeyPair(ctx, null);
    }

    public KeyWrapper getECKeyPair(OID4VCTestContext ctx, String keyId) {
        String cacheKey = keyId != null ? keyId : ctx.getHolder() + "_ec_key";
        AttachmentKey<KeyWrapper> attachmentKey = new AttachmentKey<>(cacheKey, KeyWrapper.class);
        KeyWrapper kw = ctx.getAttachment(attachmentKey);
        if (kw == null) {
            kw = OID4VCProofTestUtils.createEcKeyPair(keyId);
            ctx.putAttachment(attachmentKey, kw);
        }
        return kw;
    }

    public JWK getECJwk(KeyWrapper ecKey) {
        JWK jwkEc = JWKBuilder.create().ec(ecKey.getPublicKey());
        jwkEc.getOtherClaims().put(ECPublicJWK.CRV, ((ECPublicJWK) jwkEc).getCrv());
        jwkEc.getOtherClaims().put(ECPublicJWK.X, ((ECPublicJWK) jwkEc).getX());
        jwkEc.getOtherClaims().put(ECPublicJWK.Y, ((ECPublicJWK) jwkEc).getY());
        return jwkEc;
    }

    public KeyWrapper getRSAKeyPair(OID4VCTestContext ctx) {
        return getRSAKeyPair(ctx, null);
    }

    public KeyWrapper getRSAKeyPair(OID4VCTestContext ctx, String keyId) {
        String cacheKey = keyId != null ? keyId : ctx.getHolder() + "_rsa_key";
        AttachmentKey<KeyWrapper> attachmentKey = new AttachmentKey<>(cacheKey, KeyWrapper.class);
        KeyWrapper kw = ctx.getAttachment(attachmentKey);
        if (kw == null) {
            kw = OID4VCProofTestUtils.createRsaKeyPair(keyId);
            ctx.putAttachment(attachmentKey, kw);
        }
        return kw;
    }

    public JWK getRSAJwk(KeyWrapper rsaKey) {
        JWK jwkRsa = DPoPGenerator.createRsaJwk(rsaKey.getPublicKey());
        jwkRsa.getOtherClaims().put(RSAPublicJWK.MODULUS, ((RSAPublicJWK) jwkRsa).getModulus());
        jwkRsa.getOtherClaims().put(RSAPublicJWK.PUBLIC_EXPONENT, ((RSAPublicJWK) jwkRsa).getPublicExponent());
        return jwkRsa;
    }

    public String generateSignedDPoPProof(String htu, KeyWrapper ecKey, String accessToken) {
        JWK jwkEc = getECJwk(ecKey);
        JWSHeader jwsEcHeader = new JWSHeader(Algorithm.ES256, DPOP_JWT_HEADER_TYPE, jwkEc.getKeyId(), jwkEc);
        return DPoPGenerator.generateSignedDPoPProof(
                UUID.randomUUID().toString(),
                HttpMethod.POST,
                htu,
                Time.currentTimeSeconds(),
                jwsEcHeader, ecKey, accessToken);
    }

    public AuthorizationEndpointRequest authorizationRequest() {
        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest() {
            public AuthorizationEndpointResponse send(String username, String password) {
                loginUsers.add(username);
                return super.send(username, password);
            }
        };
        return request;
    }

    public AccessTokenRequest accessTokenRequest(OID4VCTestContext ctx, String authCode) {
        AccessTokenRequest request = new AccessTokenRequest(oauth, authCode) {
            public AccessTokenResponse send() {
                AccessTokenResponse response = super.send();
                ctx.putAttachment(ACCESS_TOKEN_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        return request;
    }

    public RefreshRequest refreshRequest(OID4VCTestContext ctx) {
        String refreshToken = ctx.getAccessTokenResponse().getRefreshToken();
        if (refreshToken == null) {
            fail("Refresh token not available");
        }
        RefreshRequest request = new RefreshRequest(refreshToken, oauth) {
            public AccessTokenResponse send() {
                AccessTokenResponse response = super.send();
                ctx.putAttachment(ACCESS_TOKEN_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        return request;
    }

    public PreAuthorizedCodeGrantRequest accessTokenRequestPreAuth(OID4VCTestContext ctx, String preAuthCode) {
        PreAuthorizedCodeGrantRequest request = new PreAuthorizedCodeGrantRequest(oauth, preAuthCode) {
            public AccessTokenResponse send() {
                AccessTokenResponse response = super.send();
                ctx.putAttachment(ACCESS_TOKEN_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        return request;
    }

    public CredentialOfferUriRequest credentialOfferUriRequest(OID4VCTestContext ctx, String credConfigId) {
        CredentialOfferUriRequest request = new CredentialOfferUriRequest(oauth, credConfigId) {
            public CredentialOfferUriResponse send() {
                CredentialOfferUriResponse response = super.send();
                ctx.putAttachment(CREDENTIALS_OFFER_URI_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        return request;
    }

    public CredentialOfferRequest credentialsOfferRequest(OID4VCTestContext ctx, CredentialOfferURI credOfferUri) {
        CredentialOfferRequest request = new CredentialOfferRequest(oauth, credOfferUri) {
            public CredentialOfferResponse send() {
                CredentialOfferResponse response = super.send();
                ctx.putAttachment(CREDENTIALS_OFFER_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        return request;
    }

    public Oid4vcCredentialRequest credentialRequest(OID4VCTestContext ctx, String tokenType, String accessToken) {
        Oid4vcCredentialRequest request = new Oid4vcCredentialRequest(oauth, new CredentialRequest()) {
            public Oid4vcCredentialResponse send() {
                Oid4vcCredentialResponse response = super.send();
                ctx.putAttachment(CREDENTIALS_RESPONSE_ATTACHMENT_KEY, response);
                return response;
            }
        };
        request.authToken(tokenType, accessToken);
        return request;
    }

    public Oid4vcCredentialRequest credentialRequest(OID4VCTestContext ctx, String accessToken) {
        return credentialRequest(ctx, TokenUtil.TOKEN_TYPE_BEARER, accessToken);
    }

    public Oid4vcCredentialResponse fetchCredentialByOffer(OID4VCTestContext ctx, CredentialsOffer offer) {

        AccessTokenResponse tokenResponse;
        if (offer.hasPreAuthorizedGrant()) {

            tokenResponse = accessTokenRequestPreAuth(ctx, offer.getPreAuthorizedCode()).send();

        } else {

            String scope = ctx.getScope();
            String issuerState = offer.getIssuerState();
            String credConfigId = offer.getCredentialConfigurationIds().get(0);
            if (!ctx.getCredentialConfigurationId().equals(credConfigId)) {
                SupportedCredentialConfiguration credConfig = getIssuerMetadata(ctx).getCredentialsSupported().get(credConfigId);
                scope = credConfig.getScope();
            }

            AuthorizationEndpointResponse authResponse = authorizationRequest()
                    .scope(scope)
                    .issuerState(issuerState)
                    .send(ctx.getHolder(), TEST_PASSWORD);

            String errorDescription = authResponse.getErrorDescription();
            assertNull(errorDescription, "Authorization error: " + errorDescription);
            String authCode = authResponse.getCode();
            assertNotNull(authCode, "No Authorization Code");

            tokenResponse = accessTokenRequest(ctx, authCode).send();
        }

        String errorDescription = tokenResponse.getErrorDescription();
        assertNull(errorDescription, "Access Token error: " + errorDescription);
        String credentialIdentifier = ctx.getAuthorizedCredentialIdentifier();
        assertNotNull(credentialIdentifier, "No Credential Identifier");

        Oid4vcCredentialResponse credResponse = credentialRequest(ctx, tokenResponse.getAccessToken())
                .credentialIdentifier(credentialIdentifier)
                .proofs(generateJwtProof(ctx))
                .send();

        errorDescription = credResponse.getErrorDescription();
        assertNull(errorDescription, "Credential request error: " + errorDescription);

        return credResponse;
    }

    public Oid4vcCredentialResponse fetchCredentialByScope(OID4VCTestContext ctx, String scope) {

        AuthorizationEndpointResponse authResponse = authorizationRequest()
                .scope(scope)
                .send(ctx.getHolder(), TEST_PASSWORD);
        String errorDescription = authResponse.getErrorDescription();
        assertNull(errorDescription, "Authorization error: " + errorDescription);
        String authCode = authResponse.getCode();
        assertNotNull(authCode, "No Authorization Code");

        AccessTokenResponse tokenResponse = accessTokenRequest(ctx, authCode).send();
        errorDescription = tokenResponse.getErrorDescription();
        assertNull(errorDescription, "Access Token error: " + errorDescription);
        String credentialIdentifier = ctx.getAuthorizedCredentialIdentifier();
        assertNotNull(credentialIdentifier, "No Credential Identifier");

        Oid4vcCredentialResponse credResponse = credentialRequest(ctx, tokenResponse.getAccessToken())
                .credentialIdentifier(credentialIdentifier)
                .proofs(generateJwtProof(ctx))
                .send();
        errorDescription = credResponse.getErrorDescription();
        assertNull(errorDescription, "Credential request error: " + errorDescription);

        return credResponse;
    }

    /**
     * Terminates all active user sessions tracked by this wallet instance.
     * Recommended to be called in {@code @AfterEach} methods.
     */
    public void logout() {
        for (String user : loginUsers) {
            logout(user);
        }
        loginUsers.clear();
    }

    /**
     * Terminates a specific user session via the Keycloak Admin API.
     *
     * @param username the username of the user to logout.
     */
    public void logout(String username) {
        RealmResource realm = keycloak.realm(TEST_REALM_NAME);
        UserRepresentation userRep = realm.users().search(username, true).stream()
                .findFirst()
                .orElseThrow(() -> new RuntimeException("User not found for logout: " + username));
        UserResource userResource = realm.users().get(userRep.getId());
        userResource.logout();
    }

    public Oid4vcNonceRequest nonceRequest() {
        return new Oid4vcNonceRequest(oauth);
    }


    // State Validation ------------------------------------------------------------------------------------------------

    public void verifyCredentialsSignature(CredentialResponse credResponse) {
        for (Credential credEntry : credResponse.getCredentials()) {
            String encodedCredential = credEntry.getCredential().toString();
            oauth.verifyToken(encodedCredential, JsonWebToken.class);
        }
    }

    public String validateIssuerAccessToken(
            AccessTokenResponse tokenResponse,
            List<String> includeScopes, List<String> excludeScopes,
            List<String> includeRoles, List<String> excludeRoles
    ) {

        String accessToken = tokenResponse.getAccessToken();

        JsonWebToken jwt;
        try {
            jwt = JsonSerialization.readValue(new JWSInput(accessToken).getContent(), JsonWebToken.class);
        } catch (IOException | JWSInputException ex) {
            throw new IllegalStateException(ex);
        }

        List<String> wasScopes = Arrays.stream(((String) jwt.getOtherClaims().get("scope")).split("\\s")).toList();
        includeScopes.forEach(it -> assertTrue(wasScopes.contains(it), "Missing scope: " + it));
        excludeScopes.forEach(it -> assertFalse(wasScopes.contains(it), "Invalid scope: " + it));

        List<String> allRoles = new ArrayList<>();
        Object realmAccess = jwt.getOtherClaims().get("realm_access");
        if (realmAccess != null) {
            @SuppressWarnings("unchecked")
            var realmRoles = ((Map<String, List<String>>) realmAccess).get("roles");
            allRoles.addAll(realmRoles);
        }
        Object resourceAccess = jwt.getOtherClaims().get("resource_access");
        if (resourceAccess != null) {
            @SuppressWarnings("unchecked")
            var resourceAccessMapping = (Map<String, Map<String, List<String>>>) resourceAccess;
            resourceAccessMapping.forEach((k, v) ->
                allRoles.addAll(v.get("roles")));
        }
        includeRoles.forEach(it -> assertTrue(allRoles.contains(it), "Missing role: " + it));
        excludeRoles.forEach(it -> assertFalse(allRoles.contains(it), "Invalid role: " + it));

        return accessToken;
    }

    public String validateHolderAccessToken(OID4VCTestContext ctx, AccessTokenResponse tokenResponse) {

        // Check that we can extract the AccessToken
        if (!tokenResponse.isSuccess()) {
            fail("Error in AccessToken response: " + tokenResponse.getErrorDescription());
        }

        String accessToken = tokenResponse.getAccessToken();
        assertNotNull(accessToken, "No AccessToken");

        // Extract authorization_details from AccessTokenResponse
        //
        List<OID4VCAuthorizationDetail> tokenAuthDetails = tokenResponse.getOID4VCAuthorizationDetails();
        assertTrue(tokenAuthDetails != null && !tokenAuthDetails.isEmpty(), "No authorization_details in AccessTokenResponse");

        // Extract authorization_details from AccessToken (JWT)
        //
        List<OID4VCAuthorizationDetail> jwtAuthDetails = getAuthorizationDetailsFromAccessToken(tokenResponse.getAccessToken());
        assertTrue(jwtAuthDetails != null && !jwtAuthDetails.isEmpty(), "No authorization_details in AccessTokenJWT");

        assertEquals(1, tokenAuthDetails.size(), "Expected one authorization_details entry");
        var tokenAuthDetail = tokenAuthDetails.get(0);

        assertEquals(1, jwtAuthDetails.size(), "Expected one authorization_details entry");
        var jwtAuthDetail = jwtAuthDetails.get(0);

        assertEquals(ctx.getCredentialConfigurationId(), tokenAuthDetail.getCredentialConfigurationId());
        assertEquals(ctx.getCredentialConfigurationId(), jwtAuthDetail.getCredentialConfigurationId());

        return accessToken;
    }

    /**
     * The Authorization request/response follows the known pattern that we have for other message exchanges on
     * 'OID4VCClient'. The response does not only capture a successful authorization, but (like the other APIs)
     * also error cases, like ...
     *
     *      - login page does not get displayed, because of an invalid request
     *      - invalid credentials on login page (i.e. redirect url without code)
     *
     * In all three cases (i.e. success + 2x error cases), we like to return a response as soon as we have it,
     * instead of waiting for a timeout like we currently have with authorization through the 'OAuthClient'.
     *
     * This API also abstracts to the low level details of web driver and login forms that are specific for the interactive
     * Authorization Code Flow. In future, we can use the same API for non-interactive flows (e.g. as required by EBSI)
     *
     * Historically, this Authorization request abstractions was with the 'OID4VCClient', rather than with the 'OAuthClient'
     * because we did not want to expose all Keycloak tests to go through this still experimental code. It never got
     * approved there and is now only available through the Wallet. We can assume that code similar to this would be found
     * in a real OID4VCI Wallet.
     *
     * 'OID4VCPublicClientTest' covers authorization success and the error cases.
     */
    public class AuthorizationEndpointRequest {

        private final LoginUrlBuilder loginForm;

        public AuthorizationEndpointRequest() {
            this.loginForm = oauth.loginForm();
        }

        public AuthorizationEndpointRequest authorizationDetails(OID4VCAuthorizationDetail authDetail) {
            loginForm.authorizationDetails(List.of(authDetail));
            return this;
        }

        public AuthorizationEndpointRequest codeChallenge(PkceGenerator pkce) {
            loginForm.codeChallenge(pkce);
            return this;
        }

        public AuthorizationEndpointRequest dpopJkt(String dpopJkt) {
            loginForm.dpopJkt(dpopJkt);
            return this;
        }

        public AuthorizationEndpointRequest issuerState(String issuerState) {
            loginForm.issuerState(issuerState);
            return this;
        }

        public AuthorizationEndpointRequest request(String request) {
            loginForm.request(request);
            return this;
        }

        public AuthorizationEndpointRequest requestUri(String requestUri) {
            loginForm.requestUri(requestUri);
            return this;
        }

        public AuthorizationEndpointRequest scope(String... scopes) {
            if (scopes != null && scopes.length > 0) {
                loginForm.scope(scopes);
            }
            return this;
        }

        public AuthorizationEndpointRequest state(String state) {
            loginForm.state(state);
            return this;
        }

        public boolean openLoginForm() {
            loginForm.open();
            String currUrl = oauth.getDriver().getCurrentUrl();
            return currUrl != null && !currUrl.contains("error=") && !currUrl.contains("error_description=");
        }

        public AuthorizationEndpointRequest fillLoginForm(String username, String password) {
            oauth.fillLoginForm(username, password);
            return this;
        }

        public AuthorizationEndpointResponse parseLoginResponse() {
            return oauth.parseLoginResponse();
        }

        public AuthorizationEndpointResponse send(String username, String password) {
            openLoginForm();
            fillLoginForm(username, password);
            return parseLoginResponse();
        }

        public AuthorizationEndpointResponse send() {
            openLoginForm();
            return parseLoginResponse();
        }
    }

    public void assertAccessTokenAudience(String accessToken, String... expectedAudience) {
        assertNotNull(accessToken);
        assertNotNull(expectedAudience);

        AccessToken token = oauth.verifyToken(accessToken);
        assertNotNull(token);

        String[] audience = token.getAudience();
        assertNotNull(audience);
        assertEquals(expectedAudience.length, audience.length);
        assertArrayEquals(expectedAudience, audience, "Access token audience should be limited to credential endpoint");
    }
}
