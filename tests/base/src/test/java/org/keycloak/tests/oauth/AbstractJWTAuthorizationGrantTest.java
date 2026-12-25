package org.keycloak.tests.oauth;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantConfig;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.common.util.PemUtils;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.MacSignatureSignerContext;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserConsentModel;
import org.keycloak.models.UserModel;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.FederatedIdentityRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.UserConsentManager;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.oauth.OAuthIdentityProvider;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.JsonSerialization;

import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public abstract class AbstractJWTAuthorizationGrantTest extends BaseAbstractJWTAuthorizationGrantTest {

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void testPublicClient() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        oAuthClient.client("test-public");
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Public client not allowed to use authorization grant", response, events.poll());
        oAuthClient.client("test-app", "test-secret");
    }

    @Test
    public void testIdpNotAllowedForClient() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        oAuthClient.client("authorization-grant-not-allowed-idp-client", "test-secret");
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Identity Provider is not allowed for the client", response, events.poll());
        oAuthClient.client("test-app", "test-secret");
    }

    @Test
    public void testNotAllowedClient() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        oAuthClient.client("authorization-grant-disabled-client", "test-secret");
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("JWT Authorization Grant is not supported for the requested client", response, events.poll());
        oAuthClient.client("test-app", "test-secret");
    }

    @Test
    public void testMissingAssertionParameter() {
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(null).send();
        assertFailure("Missing parameter:" + OAuth2Constants.ASSERTION, response, events.poll());
    }

    @Test
    public void testBadAssertionParameter() {
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest("fake-jwt").send();
        assertFailure("The provided assertion is not a valid JWT", response, events.poll());
    }

    @Test
    public void testExpiredAssertion() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, null));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token exp claim is required", response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() - 1L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token is not active", response, events.poll());

        //test max exp default settings
        // margin of more than 1s over the limit avoids flakiness when the clock ticks between test and server
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 310L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token expiration is too far in the future and iat claim not present in token", response, events.poll());

        //reduce max expiration to 10 seconds
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_MAX_ALLOWED_ASSERTION_EXPIRATION, "10");
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_LIMIT_ACCESS_TOKEN_EXP, "false");
        });

        // margin of more than 1s over the limit avoids flakiness when the clock ticks between test and server
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 12L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token expiration is too far in the future and iat claim not present in token", response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 5L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        //test with iat
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 20L, (long) Time.currentTime()));
        timeOffSet.set(15);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token was issued too far in the past to be used now", response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 20L, (long) Time.currentTime()));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testAudience() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", null, IDP_ISSUER, Time.currentTime() + 300L));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "fake-audience", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // Issuer as audience works
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // Token endpoint as audience works
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getToken(), IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // Introspection endpoint as audience does not work
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIntrospection(), IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // Multiple audiences does not work
        JsonWebToken jwtToken = createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER);
        jwtToken.addAudience("fake");
        jwt = getIdentityProvider().encodeToken(jwtToken);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Multiple audiences not allowed", response, events.poll());

        // Multiple audiences does not work (even if both are valid)
        jwtToken = createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER);
        jwtToken.addAudience(oAuthClient.getEndpoints().getToken());
        jwt = getIdentityProvider().encodeToken(jwtToken);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Multiple audiences not allowed", response, events.poll());
    }

    @Test
    public void testBadIssuer() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), null, Time.currentTime() + 300L));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Missing claim: " + OAuth2Constants.ISSUER, response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), "fake-issuer", Time.currentTime() + 300L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        EventAssertion event = assertFailure("No Identity Provider for provided issuer", response, events.poll());
        event.details(Details.IDENTITY_PROVIDER_ISSUER, "fake-issuer");
    }

    @Test
    public void testBadSubject() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken(null, oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 300L));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Missing claim: " + IDToken.SUBJECT, response, events.poll());

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("fake-user", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 300L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        EventAssertion event =  assertFailure("User not found", response, events.poll());
        event.details(Details.IDENTITY_PROVIDER, IDP_ALIAS);
        event.details(Details.IDENTITY_PROVIDER_ISSUER, IDP_ISSUER);
        event.details(Details.IDENTITY_PROVIDER_USER_ID, "fake-user");
    }

    @Test
    public void testReplayToken() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token reuse detected", response, events.poll());

        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_ASSERTION_REUSE_ALLOWED, "true");
        });

        jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testSignatureAlg() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_ASSERTION_SIGNATURE_ALG, Algorithm.ES256);
        });
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_ASSERTION_SIGNATURE_ALG, Algorithm.ES512);
        });
        jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid signature algorithm", response, events.poll());
    }

    @Test
    public void testInvalidSignature() {
        JsonWebToken token = createDefaultAuthorizationGrantToken();
        OAuthIdentityProvider.OAuthIdentityProviderKeys newKeys = getIdentityProvider().createKeys();
        OAuthIdentityProvider.OAuthIdentityProviderKeys keys = getIdentityProvider().getKeys();
        newKeys.getKeyWrapper().setKid(keys.getKeyWrapper().getKid());
        String jwt = getIdentityProvider().encodeToken(token, newKeys);
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid signature", response, events.poll());
    }


    @Test
    public void testSignatureWithNoneAlgorithm() {
        JsonWebToken token = createDefaultAuthorizationGrantToken();

        String noneRequest = new JWSBuilder().jsonContent(token).none();
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(noneRequest).send();
        assertFailure("Invalid signature algorithm", response, events.poll());

        token = createDefaultAuthorizationGrantToken();
        OAuthIdentityProvider.OAuthIdentityProviderKeys keys = getIdentityProvider().getKeys();
        String noneRequestWithKid = new JWSBuilder().kid(keys.getKeyWrapper().getKid()).jsonContent(token).none();
        response = oAuthClient.jwtAuthorizationGrantRequest(noneRequestWithKid).send();
        assertFailure("Invalid signature algorithm", response, events.poll());
    }

    @Test
    public void testValidateSignatureFixedKey() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER,
                    PemUtils.encodeKey(identityProvider.getKeys().getKeyWrapper().getPublicKey()));
        });

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testValidateSignatureFixedKeyAndKeyId() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER,
                    PemUtils.encodeKey(identityProvider.getKeys().getKeyWrapper().getPublicKey()));
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER_KEY_ID,
                    identityProvider.getKeys().getKeyWrapper().getKid());
        });

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testValidateSignatureFixedKeyUsingJwks() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER, identityProvider.getKeys().getJwksString());
        });

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testScope() {
        oAuthClient.openid(false).scope("address phone");
        try {
            String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
            AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
            AccessToken token = assertSuccess("test-app", response);
            MatcherAssert.assertThat(List.of(token.getScope().split(" ")), Matchers.containsInAnyOrder(new String[]{"email", "profile", "address", "phone"}));

            jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
            oAuthClient.scope("address phone wrong-scope");
            response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
            assertFailure("invalid_scope", "Invalid scopes: address phone wrong-scope", response, events.poll());
        } finally {
            oAuthClient.openid(true).scope(null);
        }
    }

    @Test
    public void textLimitAccessTokenExpiration() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_LIMIT_ACCESS_TOKEN_EXP, "true");
        });

        int accessCodeLifeSpan = realm.admin().toRepresentation().getAccessTokenLifespan();
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken(accessCodeLifeSpan));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        MatcherAssert.assertThat(response.getExpiresIn(), Matchers.allOf(Matchers.lessThanOrEqualTo(accessCodeLifeSpan), Matchers.greaterThan(accessCodeLifeSpan - 5)));

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken(120L));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        MatcherAssert.assertThat(response.getExpiresIn(), Matchers.allOf(Matchers.lessThanOrEqualTo(120), Matchers.greaterThan(115)));
    }

    @Test
    public void testSuccessGrant() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testDisabledIdentityProvider() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.setEnabled(false);
        });

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("No Identity Provider for provided issuer", response, events.poll());
    }

    @Test
    public void testLinkOnlyIdentityProvider() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.setLinkOnly(true);
        });

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Identity Provider is not allowed to perform a login", response, events.poll());
    }

    @Test
    public void testUserDisabled() {
        UserRepresentation userRep = user.admin().toRepresentation();
        userRep.setEnabled(false);
        user.admin().update(userRep);

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("User is not enabled", response, events.poll());

        userRep.setEnabled(true);
        user.admin().update(userRep);
    }

    @Test
    public void testUserWithRequiredAction() {
        UserRepresentation userRep = user.admin().toRepresentation();
        userRep.setRequiredActions(Collections.singletonList("UPDATE_PASSWORD"));
        user.admin().update(userRep);

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Account is not fully set up", response, events.poll());

        userRep = user.admin().toRepresentation();
        userRep.setRequiredActions(Collections.emptyList());
        user.admin().update(userRep);
    }

    @Test
    public void testCustomAudiences() throws Exception {
        // set attribute for custom audiences
        realm.updateClientWithCleanup("test-app", c -> c.attribute(OIDCConfigAttributes.JWT_AUTHORIZATION_GRANT_AUDIENCE,
                String.format("[{\"key\":\"%s\",\"value\":\"allowed-aud1\"},{\"key\":\"%s\",\"value\":\"allowed-aud2\"}]", IDP_ALIAS, IDP_ALIAS)));

        // test normal issuer audience is not valid
        String jwt = identityProvider.encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test allowed-aud1 is valid
        jwt = identityProvider.encodeToken(createAuthorizationGrantToken("basic-user-id", "allowed-aud1", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // test allowed-aud2 is valid
        jwt = identityProvider.encodeToken(createAuthorizationGrantToken("basic-user-id", "allowed-aud2", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // test any other audience is wrong
        jwt = identityProvider.encodeToken(createAuthorizationGrantToken("basic-user-id", "other-aud", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test client-id audience is wrong
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "test-client", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test two audiences are always wrong
        JsonWebToken jwtToken = createDefaultAuthorizationGrantToken();
        jwtToken.addAudience("allowed-aud2");
        jwt = getIdentityProvider().encodeToken(jwtToken);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Multiple audiences not allowed", response, events.poll());
    }

    @Test
    public void testHS256AlgorithmConfusion() {
        JsonWebToken token = createDefaultAuthorizationGrantToken();
        MacSignatureSignerContext signerContext = new MacSignatureSignerContext(
                org.keycloak.crypto.KeyWrapper.create().algorithm(Algorithm.HS256)
                        .secretKey(new javax.crypto.spec.SecretKeySpec(identityProvider.getKeys().getKeyWrapper().getPublicKey().getEncoded(), "HmacSHA256"))
                        .build());
        String encodedToken = new JWSBuilder().type("JWT").jsonContent(token).sign(signerContext);

        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(encodedToken).send();
        assertFailure("Invalid signature algorithm", response, events.poll());
    }

    @Test
    public void testHS256AlgorithmConfusionWithHardcodedPublicKey() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER,
                    PemUtils.encodeKey(identityProvider.getKeys().getKeyWrapper().getPublicKey()));
        });

        JsonWebToken token = createDefaultAuthorizationGrantToken();
        MacSignatureSignerContext signerContext = new MacSignatureSignerContext(
                org.keycloak.crypto.KeyWrapper.create().algorithm(Algorithm.HS256)
                        .secretKey(new javax.crypto.spec.SecretKeySpec(identityProvider.getKeys().getKeyWrapper().getPublicKey().getEncoded(), "HmacSHA256"))
                        .build());
        String encodedToken = new JWSBuilder().type("JWT").jsonContent(token).sign(signerContext);

        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(encodedToken).send();
        assertFailure("Invalid signature algorithm", response, events.poll());
    }

    @Test
    public void testHS256AlgorithmConfusionWithHardcodedJWKS() throws IOException {
        // Remove "alg" from jwks (optional for RFC 7517)
        JSONWebKeySet jwks = JsonSerialization.readValue(identityProvider.getKeys().getJwksString(), org.keycloak.jose.jwk.JSONWebKeySet.class);
        // Remove alg
        for (JWK key : jwks.getKeys()) {
            key.setAlgorithm(null);
        }
        String jwksWithoutAlg = org.keycloak.util.JsonSerialization.writeValueAsString(jwks);

        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER, jwksWithoutAlg);
        });

        JsonWebToken token = createDefaultAuthorizationGrantToken();
        MacSignatureSignerContext signerContext = new MacSignatureSignerContext(
                org.keycloak.crypto.KeyWrapper.create().algorithm(Algorithm.HS256)
                        .secretKey(new javax.crypto.spec.SecretKeySpec(identityProvider.getKeys().getKeyWrapper().getPublicKey().getEncoded(), "HmacSHA256"))
                        .build());
        String encodedToken = new JWSBuilder().type("JWT").jsonContent(token).sign(signerContext);

        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(encodedToken).send();
        assertFailure("Invalid signature algorithm", response, events.poll());
    }

    @Test
    public void testInvalidSignatureDoesNotConsumeJti() {
        String jti = "test-sig-jti-" + System.currentTimeMillis();
        JsonWebToken token = createDefaultAuthorizationGrantToken();
        token.id(jti);

        // Create request with invalid signature
        OAuthIdentityProvider.OAuthIdentityProviderKeys newKeys = getIdentityProvider().createKeys();
        OAuthIdentityProvider.OAuthIdentityProviderKeys keys = getIdentityProvider().getKeys();
        newKeys.getKeyWrapper().setKid(keys.getKeyWrapper().getKid());
        String jwtInvalidSig = getIdentityProvider().encodeToken(token, newKeys);

        // First request with invalid signature should fail
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwtInvalidSig).send();
        assertFailure("Invalid signature", response, events.poll());

        // Second request with valid signature and same jti
        String jwtValidSig = getIdentityProvider().encodeToken(token);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwtValidSig).send();
        assertSuccess("test-app", response);

        response = oAuthClient.jwtAuthorizationGrantRequest(jwtValidSig).send();
        assertFailure("Token reuse detected", response, events.poll());
    }

    @Test
    public void testInvalidAudienceDoesNotConsumeJti() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "allowed-aud1", IDP_ISSUER));

        // First request with an audience not allowed for the client should fail
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // Allow the audience and send the same assertion again
        realm.updateClientWithCleanup("test-app", c -> c.attribute(OIDCConfigAttributes.JWT_AUTHORIZATION_GRANT_AUDIENCE,
                String.format("[{\"key\":\"%s\",\"value\":\"allowed-aud1\"}]", IDP_ALIAS)));

        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Token reuse detected", response, events.poll());
    }

    @Test
    public void testConsentRequiredIsRejected() {
        realm.updateClientWithCleanup("test-app", c -> c.consentRequired(true));

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();

        Assertions.assertFalse(response.isSuccess());
        Assertions.assertEquals(OAuthErrorException.INVALID_SCOPE, response.getError());
        Assertions.assertEquals("Missing consents for the client test-app", response.getErrorDescription());
        EventAssertion.assertError(events.poll())
                .type(EventType.JWT_AUTHORIZATION_GRANT_ERROR)
                .userId(user.getId())
                .error(Errors.CONSENT_DENIED)
                .details(Details.REASON, "Missing consents for the client test-app");
    }

    @Test
    public void testConsentRequiredWithGrantedConsentSucceeds() {
        realm.updateClientWithCleanup("test-app", c -> c.consentRequired(true));
        realm.cleanup().add(r -> r.users().get(user.getId()).revokeConsent("test-app"));

        runOnServer.run(session -> {
            RealmModel r = session.getContext().getRealm();
            ClientModel client = session.clients().getClientByClientId(r, "test-app");
            UserModel u = session.users().getUserByUsername(r, "basic-user");
            UserConsentModel consent = new UserConsentModel(client);
            client.getClientScopes(true).values().stream()
                    .filter(ClientScopeModel::isDisplayOnConsentScreen)
                    .forEach(consent::addGrantedClientScope);
            UserConsentManager.addConsent(session, r, u, consent);
        });

        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testLinkExistingUserByEmailDisabledByDefault() {
        createUnlinkedUser("link-user", "link-user@localhost", true);

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("User not found", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmail() {
        String userId = createUnlinkedUser("link-user", "link-user@localhost", true);
        enableLinkExistingUserByEmail(true, null);

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "Link-User@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        Assertions.assertTrue(response.isSuccess());
        AccessToken accessToken = oAuthClient.parseToken(response.getAccessToken(), AccessToken.class);
        Assertions.assertEquals("link-user", accessToken.getPreferredUsername());
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.JWT_AUTHORIZATION_GRANT)
                .userId(userId)
                .details(Details.IDENTITY_PROVIDER, IDP_ALIAS)
                .details(Details.IDENTITY_PROVIDER_USER_ID, "link-user-id")
                .details(Details.IDENTITY_PROVIDER_LINKED_BY_EMAIL, "true");

        List<FederatedIdentityRepresentation> links = realm.admin().users().get(userId).getFederatedIdentity();
        Assertions.assertEquals(1, links.size());
        Assertions.assertEquals(IDP_ALIAS, links.get(0).getIdentityProvider());
        Assertions.assertEquals("link-user-id", links.get(0).getUserId());

        // the second request resolves the user through the federated identity link
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        Assertions.assertTrue(response.isSuccess());
        EventRepresentation event = events.poll();
        EventAssertion.assertSuccess(event).userId(userId);
        Assertions.assertFalse(event.getDetails().containsKey(Details.IDENTITY_PROVIDER_LINKED_BY_EMAIL));
    }

    @Test
    public void testLinkExistingUserByEmailRequiresTrustEmail() {
        createUnlinkedUser("link-user", "link-user@localhost", true);
        enableLinkExistingUserByEmail(false, null);

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Linking users by email requires the identity provider to trust emails", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmailRejectsUnverifiedLocalEmail() {
        createUnlinkedUser("link-user", "link-user@localhost", false);
        enableLinkExistingUserByEmail(true, null);

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("User email is not verified", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmailRejectsUnverifiedAssertedEmail() {
        createUnlinkedUser("link-user", "link-user@localhost", true);
        enableLinkExistingUserByEmail(true, null);

        JsonWebToken token = createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost");
        token.setOtherClaims(IDToken.EMAIL_VERIFIED, false);
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(getIdentityProvider().encodeToken(token)).send();
        assertFailure("Email not verified by the identity provider", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmailDomainNotAllowed() {
        createUnlinkedUser("link-user", "link-user@localhost", true);
        enableLinkExistingUserByEmail(true, "example.org" + Constants.CFG_DELIMITER + "example.com");

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Email domain not allowed for linking", response, events.poll());

        enableLinkExistingUserByEmail(true, "example.org" + Constants.CFG_DELIMITER + "LOCALHOST");
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        Assertions.assertTrue(response.isSuccess());
        events.poll();
    }

    @Test
    public void testLinkExistingUserByEmailUnknownEmail() {
        enableLinkExistingUserByEmail(true, null);

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("unknown-user-id", "unknown@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("User not found", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmailUserAlreadyLinked() {
        enableLinkExistingUserByEmail(true, null);

        // basic-user is already linked to the identity provider with another subject
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("another-user-id", "basic@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("User is already linked to another identity of the identity provider", response, events.poll());
    }

    @Test
    public void testLinkExistingUserByEmailLinkOnlyIdentityProvider() {
        String userId = createUnlinkedUser("link-user", "link-user@localhost", true);
        enableLinkExistingUserByEmail(true, null);
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.setLinkOnly(true);
        });

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantTokenWithEmail("link-user-id", "link-user@localhost"));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Identity Provider is not allowed to perform a login", response, events.poll());
        Assertions.assertTrue(realm.admin().users().get(userId).getFederatedIdentity().isEmpty());
    }

    private JsonWebToken createAuthorizationGrantTokenWithEmail(String subject, String email) {
        JsonWebToken token = createAuthorizationGrantToken(subject, oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER, Time.currentTime() + 300L);
        token.setOtherClaims(IDToken.EMAIL, email);
        return token;
    }

    private void enableLinkExistingUserByEmail(boolean trustEmail, String domains) {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.setTrustEmail(trustEmail);
            rep.getConfig().put(JWTAuthorizationGrantConfig.JWT_AUTHORIZATION_GRANT_LINK_EXISTING_USER_BY_EMAIL, Boolean.TRUE.toString());
            if (domains == null) {
                rep.getConfig().remove(JWTAuthorizationGrantConfig.JWT_AUTHORIZATION_GRANT_LINK_EMAIL_DOMAINS);
            } else {
                rep.getConfig().put(JWTAuthorizationGrantConfig.JWT_AUTHORIZATION_GRANT_LINK_EMAIL_DOMAINS, domains);
            }
        });
    }

    private String createUnlinkedUser(String username, String email, boolean emailVerified) {
        try (Response response = realm.admin().users().create(UserBuilder.create()
                .username(username)
                .email(email)
                .emailVerified(emailVerified)
                .name("Link", "User")
                .build())) {
            String id = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.users().delete(id).close());
            return id;
        }
    }
}
