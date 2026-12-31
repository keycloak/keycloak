package org.keycloak.tests.oid4vc.preauth;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.common.VerificationException;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.ECDSASignatureSignerContext;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.jose.jws.JWSInputException;
import org.keycloak.models.RealmModel;
import org.keycloak.protocol.oid4vc.issuance.credentialoffer.CredentialOfferStorage;
import org.keycloak.protocol.oid4vc.issuance.credentialoffer.preauth.JwtPreAuthCodeHandler;
import org.keycloak.protocol.oid4vc.issuance.credentialoffer.preauth.PreAuthCodeHandler;
import org.keycloak.protocol.oid4vc.model.CredentialsOffer;
import org.keycloak.protocol.oid4vc.model.JwtPreAuthCode;
import org.keycloak.protocol.oid4vc.model.PreAuthCodeCtx;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.oid4vc.OID4VCIssuerTestBase;
import org.keycloak.tests.oid4vc.OID4VCTestContext;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.TokenUtil;

import org.apache.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.protocol.oid4vc.issuance.OID4VCIssuerEndpoint.CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY;
import static org.keycloak.protocol.oid4vc.issuance.OID4VCIssuerEndpoint.DEFAULT_CREDENTIAL_OFFER_LIFESPAN_S;
import static org.keycloak.tests.oid4vc.OID4VCIssuerTestBase.VCTestServerWithPreAuthCodeEnabled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = VCTestServerWithPreAuthCodeEnabled.class)
public class JwtPreAuthCodeHandlerTest extends OID4VCIssuerTestBase {

    OID4VCTestContext ctx;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @BeforeEach
    void beforeEach() {
        ctx = new OID4VCTestContext(client, jwtTypeCredentialScope);
    }

    @Test
    public void shouldGenerateValidJwtPreAuthCodes() {
        // Request a pre-auth code. This will create an offer state in the server
        // and return a pre-auth code linked to that state.
        String preAuthCode = createPreAuthOffer();
        assertValidPreAuthCodeJwt(preAuthCode);

        // Verify pre-auth code and recover associated context
        PreAuthCodeCtx preAuthCodeCtx = runOnServer.fetch((session) -> {
            try {
                JwtPreAuthCodeHandler handler = new JwtPreAuthCodeHandler(session);
                return handler.verifyPreAuthCode(preAuthCode);
            } catch (VerificationException e) {
                throw new RuntimeException(e);
            }
        }, PreAuthCodeCtx.class);

        // Validate the context embedded in the pre-auth code
        assertPreAuthCodeCtx(preAuthCodeCtx);

        // Ensure that the pre-auth code can be exchanged for an access token
        AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
        assertEquals(HttpStatus.SC_OK, resp.getStatusCode());
        assertNotNull(resp.getAccessToken(), "Access token must not be null");
    }

    @Test
    public void mustRejectNonPreAuthCodeJwts() {
        // Get a valid but not pre-auth code JWT
        String imposterPreAuthCode = runOnServer.fetch((session) -> {
            // Build a random JWT
            JsonWebToken jwt = new JsonWebToken()
                    .issuer("issuer")
                    .addAudience("audience")
                    .issuedNow()
                    .exp(Time.currentTimeSeconds() + 60);

            // Sign to yield a valid JWT
            RealmModel realm = session.getContext().getRealm();
            KeyWrapper keyWrapper = session.keys().getActiveKey(realm, KeyUse.SIG, Algorithm.ES256);
            ECDSASignatureSignerContext signer = new ECDSASignatureSignerContext(keyWrapper);
            return new JWSBuilder().jsonContent(jwt).sign(signer);
        }, String.class);

        // Ensure that it fails handler verification
        runOnServer.run((session) -> {
            JwtPreAuthCodeHandler handler = new JwtPreAuthCodeHandler(session);
            VerificationException exception = assertThrows(VerificationException.class,
                    () -> handler.verifyPreAuthCode(imposterPreAuthCode));

            assertEquals("Not a jwt pre-auth code: no pre-auth code context found",
                    exception.getMessage());
        });

        // Ensure that it cannot be exchanged for an access token
        AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, imposterPreAuthCode).send();
        assertEquals(HttpStatus.SC_BAD_REQUEST, resp.getStatusCode());
        assertEquals("Pre-authorized code failed handler verification (invalid_code)",
                resp.getErrorDescription());
    }

    @Test
    public void mustRejectJwtsOfAnotherTypeWithPreAuthCodeContext() {
        String preAuthCode = createPreAuthOffer();

        // Realm-signed tokens which only differ from the pre-auth code in their type
        for (String type : Arrays.asList(TokenUtil.TOKEN_TYPE_ID, null)) {
            String imposterPreAuthCode = runOnServer.fetch((session) -> {
                JwtPreAuthCode jwt = session.tokens().decode(preAuthCode, JwtPreAuthCode.class);
                jwt.type(type);
                return session.tokens().encode(jwt);
            }, String.class);

            // Ensure that it cannot be exchanged for an access token
            AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, imposterPreAuthCode).send();
            assertEquals(HttpStatus.SC_BAD_REQUEST, resp.getStatusCode());
            assertEquals("Pre-authorized code failed handler verification (invalid_code)",
                    resp.getErrorDescription());

            // Ensure that it fails handler verification because of its type
            runOnServer.run((session) -> {
                JwtPreAuthCodeHandler handler = new JwtPreAuthCodeHandler(session);
                VerificationException exception = assertThrows(VerificationException.class,
                        () -> handler.verifyPreAuthCode(imposterPreAuthCode));

                assertEquals("Unexpected type of jwt pre-auth code: pre-authorized-code (expected) != " + type + " (actual)",
                        exception.getMessage());
            });
        }

        // Ensure that the genuine code is still accepted
        AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
        assertEquals(HttpStatus.SC_OK, resp.getStatusCode());
    }

    @Test
    public void mustRejectNonPreAuthCodeJwts_MalformedJwt() {
        runOnServer.run((session) -> {
            JwtPreAuthCodeHandler handler = new JwtPreAuthCodeHandler(session);
            VerificationException exception = assertThrows(VerificationException.class,
                    () -> handler.verifyPreAuthCode("not-jwt-pre-auth-code"));

            assertEquals("Pre-auth code decoding/verification failed",
                    exception.getMessage());
        });
    }

    @Test
    public void mustRejectExpiredPreAuthCodeJwts() {
        // Request a pre-auth code. This will create an offer state in the server
        // and return a pre-auth code linked to that state.
        String preAuthCode = createPreAuthOffer();
        assertValidPreAuthCodeJwt(preAuthCode);

        // Assert that an expired pre-auth code fails verification
        runOnServer.run((session) -> {
            try {
                // Move time forward to ensure code is expired
                Time.setOffset(2 * DEFAULT_CREDENTIAL_OFFER_LIFESPAN_S);

                JwtPreAuthCodeHandler handler = new JwtPreAuthCodeHandler(session);
                VerificationException exception = assertThrows(VerificationException.class,
                        () -> handler.verifyPreAuthCode(preAuthCode));

                assertTrue(exception.getMessage().startsWith("Jwt pre-auth code not valid:"));
            } finally {
                Time.setOffset(0);
            }
        });
    }

    @Test
    public void mustRejectReplayedPreAuthCodeJwts() {
        // Request a pre-auth code. This will create an offer state in the server
        // and return a pre-auth code linked to that state.
        String preAuthCode = createPreAuthOffer();
        assertValidPreAuthCodeJwt(preAuthCode);

        // First use: the pre-auth code can be exchanged for an access token
        AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
        assertEquals(HttpStatus.SC_OK, resp.getStatusCode());

        // Second use: the same pre-auth code must be rejected as replayed
        AccessTokenResponse replayResp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
        assertEquals(HttpStatus.SC_BAD_REQUEST, replayResp.getStatusCode());
        assertEquals("Pre-authorized code has already been used", replayResp.getErrorDescription());
    }

    @Test
    public void mustRejectReplayedPreAuthCodeJwtsWithAlternateEncoding() {
        String preAuthCode = createPreAuthOffer();
        assertValidPreAuthCodeJwt(preAuthCode);

        AccessTokenResponse resp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
        assertEquals(HttpStatus.SC_OK, resp.getStatusCode());

        // Trailing padding on the signature segment is ignored when decoding, so this is the same signed code
        AccessTokenResponse replayResp = wallet.accessTokenRequestPreAuth(ctx, preAuthCode + "=").send();
        assertEquals(HttpStatus.SC_BAD_REQUEST, replayResp.getStatusCode());
        assertEquals("Pre-authorized code has already been used", replayResp.getErrorDescription());
    }

    @Test
    public void mustUseDefaultLifespanWhenConfiguredValueIsNotNumeric() {
        String originalLifespan = getRealmAttribute(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY);
        try {
            setRealmAttributes(Map.of(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY, "not-a-number"));

            String preAuthCode = createPreAuthOffer();
            AccessTokenResponse response = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();

            assertEquals(HttpStatus.SC_OK, response.getStatusCode());
            assertNotNull(response.getAccessToken());
        } finally {
            restoreCredentialOfferLifespan(originalLifespan);
        }
    }

    @Test
    public void mustRetireOfferStateWithExcessiveLifespan() throws JWSInputException {
        String preAuthCode = createPreAuthOffer();
        String offerId = new JWSInput(preAuthCode).readJsonContent(JwtPreAuthCode.class)
                .getContext().getCredentialsOfferId();
        String originalLifespan = getRealmAttribute(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY);

        try {
            setRealmAttributes(Map.of(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY, "1"));

            AccessTokenResponse response = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();
            assertEquals(HttpStatus.SC_BAD_REQUEST, response.getStatusCode());
            assertEquals("invalid_grant", response.getError());
            assertEquals("Code expiration is outside the configured credential offer lifespan",
                    response.getErrorDescription());
            assertTrue(runOnServer.fetch(session -> session.getProvider(CredentialOfferStorage.class)
                    .getOfferStateById(offerId) == null, Boolean.class));
        } finally {
            restoreCredentialOfferLifespan(originalLifespan);
        }
    }

    @Test
    public void mustRetireOfferStateWithIncompleteOriginatingSessionMetadata() throws JWSInputException {
        String preAuthCode = createPreAuthOffer();
        String offerId = new JWSInput(preAuthCode).readJsonContent(JwtPreAuthCode.class)
                .getContext().getCredentialsOfferId();
        runOnServer.run(session -> {
            CredentialOfferStorage offerStorage = session.getProvider(CredentialOfferStorage.class);
            var offerState = offerStorage.getOfferStateById(offerId);
            offerState.setOriginatingUserId(null);
            offerState.setOriginatingUserSessionId("corrupt-session");
            offerStorage.putOfferState(offerState);
        });

        AccessTokenResponse response = wallet.accessTokenRequestPreAuth(ctx, preAuthCode).send();

        assertEquals(HttpStatus.SC_BAD_REQUEST, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());
        assertEquals("Pre-authorized code has incomplete originating session metadata",
                response.getErrorDescription());
        assertTrue(runOnServer.fetch(session -> session.getProvider(CredentialOfferStorage.class)
                .getOfferStateById(offerId) == null, Boolean.class));
    }

    private void restoreCredentialOfferLifespan(String lifespan) {
        var realm = testRealm.admin().toRepresentation();
        Map<String, String> attributes = new HashMap<>(realm.getAttributesOrEmpty());
        if (lifespan == null) {
            attributes.remove(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY);
        } else {
            attributes.put(CREDENTIAL_OFFER_LIFESPAN_REALM_ATTRIBUTE_KEY, lifespan);
        }
        realm.setAttributes(attributes);
        testRealm.admin().update(realm);
    }

    private String createPreAuthOffer() {
        runOnServer.run(session -> {
            PreAuthCodeHandler handler = session.getProvider(PreAuthCodeHandler.class);
            assertInstanceOf(JwtPreAuthCodeHandler.class, handler,
                    "This testsuite expects JwtPreAuthCodeHandler as PreAuthCodeHandler provider");
        });

        CredentialsOffer offer = wallet.createCredentialOffer(ctx, req -> {
            req.targetUser(ctx.getHolder());
            req.preAuthorized(true);
        });

        return offer.getPreAuthorizedCode();
    }

    public static void assertValidPreAuthCodeJwt(String jwt) {
        JWSInput jws;
        JwtPreAuthCode payload;

        try {
            jws = new JWSInput(jwt);
            payload = jws.readJsonContent(JwtPreAuthCode.class);
        } catch (JWSInputException e) {
            throw new RuntimeException(e);
        }

        assertEquals(Algorithm.HS512, jws.getHeader().getRawAlgorithm(),
                "Must use expected signing algorithm");

        assertNotNull(payload.getContext(), "Must embed an associated context");
        assertNotNull(payload.getSalt(), "Must be salted");
        assertEquals(JwtPreAuthCode.TOKEN_TYPE, payload.getType(), "Must be typed as a pre-auth code");
    }

    private void assertPreAuthCodeCtx(PreAuthCodeCtx preAuthCodeCtx) {
        assertNull(preAuthCodeCtx.getTargetClientId());
        assertEquals(requireExistingUser(ctx.getHolder()).getId(), preAuthCodeCtx.getTargetUserId());
        assertEquals(List.of(ctx.getCredentialScope().getCredentialConfigurationId()),
                preAuthCodeCtx.getCredentialConfigurationIds());
    }
}
