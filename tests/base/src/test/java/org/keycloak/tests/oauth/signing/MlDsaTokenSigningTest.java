package org.keycloak.tests.oauth.signing;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.stream.Stream;

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.jose.jwk.AKPPublicJWK;
import org.keycloak.jose.jwk.AKPUtils;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.tests.common.BasicUserConfig;
import org.keycloak.tests.common.ServerWithOAuthMlDsaEnabled;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.JWKSUtils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.keycloak.tests.common.BasicUserConfig.PASSWORD;
import static org.keycloak.tests.common.BasicUserConfig.USERNAME;
import static org.keycloak.tests.utils.ClientPoliciesUtil.generateSignedDPoPProof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = ServerWithOAuthMlDsaEnabled.class)
public class MlDsaTokenSigningTest {

    private static final String CLIENT_ID = "test-app";
    private static final String CLIENT_SECRET = "test-secret";

    @InjectRealm(config = MlDsaRealmConfig.class)
    ManagedRealm realm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    static Stream<String> mlDsaAlgorithms() {
        return Stream.of(Algorithm.ML_DSA_44, Algorithm.ML_DSA_65, Algorithm.ML_DSA_87);
    }

    @ParameterizedTest
    @MethodSource("mlDsaAlgorithms")
    public void tokenSigning(String algorithm) throws Exception {
        realm.updateClientWithCleanup(CLIENT_ID, c -> c
                .attribute(OIDCConfigAttributes.ACCESS_TOKEN_SIGNED_RESPONSE_ALG, algorithm)
                .attribute(OIDCConfigAttributes.ID_TOKEN_SIGNED_RESPONSE_ALG, algorithm));

        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        JWSInput accessTokenJws = new JWSInput(response.getAccessToken());
        assertEquals(algorithm, accessTokenJws.getHeader().getRawAlgorithm());

        JWSInput idTokenJws = new JWSInput(response.getIdToken());
        assertEquals(algorithm, idTokenJws.getHeader().getRawAlgorithm());

        JSONWebKeySet jwks = oauth.keys().getRealmKeys();

        verifyTokenSignature(response.getAccessToken(), algorithm, jwks);
        verifyTokenSignature(response.getIdToken(), algorithm, jwks);

        IDToken idToken = oauth.verifyToken(response.getIdToken(), IDToken.class);
        assertNotNull(idToken.getAccessTokenHash());
        String expectedAtHash = computeAtHash(response.getAccessToken());
        assertEquals(expectedAtHash, idToken.getAccessTokenHash());

        oauth.doLogout(response.getRefreshToken());
    }

    @Test
    public void tokenIntrospection() throws Exception {
        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        var introspection = oauth.doIntrospectionAccessTokenRequest(response.getAccessToken()).asTokenMetadata();
        assertTrue(introspection.isActive());

        oauth.doLogout(response.getRefreshToken());
    }

    @Test
    public void userInfo() throws Exception {
        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        var userInfoResponse = oauth.doUserInfoRequest(response.getAccessToken());
        assertEquals(200, userInfoResponse.getStatusCode());

        oauth.doLogout(response.getRefreshToken());
    }

    @Test
    public void refreshToken() throws Exception {
        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        AccessTokenResponse refreshResponse = oauth.doRefreshTokenRequest(response.getRefreshToken());
        assertEquals(Status.OK.getStatusCode(), refreshResponse.getStatusCode());

        JWSInput accessTokenJws = new JWSInput(refreshResponse.getAccessToken());
        assertEquals(Algorithm.ML_DSA_65, accessTokenJws.getHeader().getRawAlgorithm());

        oauth.doLogout(refreshResponse.getRefreshToken());
    }

    @Test
    public void clientCredentialGrant() throws Exception {
        AccessTokenResponse response = oauth.doClientCredentialsGrantAccessTokenRequest();
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode(),
                response.getError() + ": " + response.getErrorDescription());

        JWSInput accessTokenJws = new JWSInput(response.getAccessToken());
        assertEquals(Algorithm.ML_DSA_65, accessTokenJws.getHeader().getRawAlgorithm());
    }

    @Test
    public void adminEndpoints() {
        assertNotNull(realm.admin().toRepresentation());
    }

    @Test
    public void accountConsole() throws Exception {
        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        String accountUrl = realm.getBaseUrl() + "/account";
        int status = simpleHttp.doGet(accountUrl).auth(response.getAccessToken())
                .header("Accept", "application/json").asStatus();
        assertEquals(200, status);

        oauth.doLogout(response.getRefreshToken());
    }

    @Test
    public void tokenExchange() throws Exception {
        realm.updateClientWithCleanup(CLIENT_ID, c -> c
                .attribute(OIDCConfigAttributes.STANDARD_TOKEN_EXCHANGE_ENABLED, Boolean.TRUE.toString()));

        oauth.doLogin(USERNAME, PASSWORD);
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        AccessTokenResponse exchangeResponse = oauth.tokenExchangeRequest(response.getAccessToken())
                .client(CLIENT_ID, CLIENT_SECRET).send();
        assertEquals(Status.OK.getStatusCode(), exchangeResponse.getStatusCode());

        JWSInput accessTokenJws = new JWSInput(exchangeResponse.getAccessToken());
        assertEquals(Algorithm.ML_DSA_65, accessTokenJws.getHeader().getRawAlgorithm());

        oauth.doLogout(response.getRefreshToken());
    }

    @Test
    public void dpop() throws Exception {
        KeyPair keyPair = KeyPairGenerator.getInstance(Algorithm.ML_DSA_65).generateKeyPair();

        JWK jwk = JWKBuilder.create().algorithm(Algorithm.ML_DSA_65).akp(keyPair.getPublic());
        jwk.getOtherClaims().put(AKPPublicJWK.PUB,
                AKPUtils.toEncodedPub(keyPair.getPublic(), Algorithm.ML_DSA_65));
        String jkt = JWKSUtils.computeThumbprint(jwk);

        JWSHeader jwsHeader = new JWSHeader(Algorithm.ML_DSA_65, OAuth2Constants.DPOP_JWT_HEADER_TYPE,
                jwk.getKeyId(), jwk);

        realm.updateClientWithCleanup(CLIENT_ID, c -> c
                .attribute(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS, Boolean.TRUE.toString()));

        oauth.doLogin(USERNAME, PASSWORD);

        String dpopProof = generateSignedDPoPProof(UUID.randomUUID().toString(), HttpMethod.POST,
                oauth.getEndpoints().getToken(), Time.currentTimeSeconds(), Algorithm.ML_DSA_65,
                jwsHeader, keyPair.getPrivate(), null);

        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.accessTokenRequest(code).dpopProof(dpopProof).send();
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode());

        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertNotNull(accessToken.getConfirmation());
        assertEquals(jkt, accessToken.getConfirmation().getKeyThumbprint());

        oauth.doLogout(response.getRefreshToken());
    }

    private void verifyTokenSignature(String token, String algorithm, JSONWebKeySet jwks)
            throws Exception {
        JWSInput jws = new JWSInput(token);
        String kid = jws.getHeader().getKeyId();

        JWK matchingKey = Arrays.stream(jwks.getKeys())
                .filter(k -> k.getKeyId().equals(kid) && k.getAlgorithm().equals(algorithm))
                .findFirst()
                .orElseThrow(
                        () -> new AssertionError("No matching key found in JWKS for kid=" + kid));

        assertEquals(KeyType.AKP, matchingKey.getKeyType());
        oauth.verifyToken(token);
    }

    private String computeAtHash(String accessToken) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHAKE256");
        byte[] hash = md.digest(accessToken.getBytes());
        byte[] leftHalf = Arrays.copyOf(hash, hash.length / 2);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(leftHalf);
    }

    public static class MlDsaRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.defaultSignatureAlgorithm(Algorithm.ML_DSA_65);
        }
    }

}
