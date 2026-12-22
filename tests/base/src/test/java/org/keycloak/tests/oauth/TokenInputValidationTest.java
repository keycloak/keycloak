package org.keycloak.tests.oauth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.keycloak.OAuthErrorException;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.Time;
import org.keycloak.cookie.CookieType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.oidc.TokenMetadataRepresentation;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testsuite.util.oauth.IntrospectionResponse;
import org.keycloak.testsuite.util.oauth.UserInfoResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class TokenInputValidationTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @Test
    public void userInfoRejectsAlgNoneToken() {
        String noneToken = new JWSBuilder().jsonContent(createDefaultToken()).none();
        UserInfoResponse response = oauth.doUserInfoRequest(noneToken);

        assertEquals(401, response.getStatusCode());
        assertFalse(response.isSuccess());
        assertEquals(OAuthErrorException.INVALID_TOKEN, response.getError());
    }

    @Test
    public void userInfoRejectsTokensWithoutAlgorithmHeader() {
        assertUserInfoRejectsInvalidToken("eyJhbGciOm51bGx9.eyJzdWIiOiJ0ZXN0In0.ZmFrZQ");
        assertUserInfoRejectsInvalidToken("eyJ0eXAiOiJKV1QifQ.eyJzdWIiOiJ0ZXN0In0.ZmFrZQ");
        assertUserInfoRejectsInvalidToken("e30.eyJzdWIiOiJ0ZXN0In0.ZmFrZQ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"alg\":null}", "{\"typ\":\"JWT\"}", "{}", "null"})
    public void bearerTokenWithoutAlgorithmHeaderIsRejected(String header) throws IOException {
        String token = createTokenWithoutAlgorithm(header);

        assertUserInfoRejectsInvalidToken(token);
        assertBearerTokenRejected(keycloakUrls.getAdmin() + "/realms", token);
        assertBearerTokenRejected(realm.getBaseUrl() + "/account", token);
        assertBearerTokenRejected(realm.getBaseUrl() + "/clients-registrations/openid-connect/test-app", token);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"alg\":null}", "{\"typ\":\"JWT\"}", "{}", "null"})
    public void identityCookieWithoutAlgorithmHeaderShowsLoginPage(String header) throws IOException {
        String loginPage = simpleHttp.doGet(oauth.loginForm().build())
                .header("Cookie", CookieType.IDENTITY.getName() + "=" + createTokenWithoutAlgorithm(header))
                .asString();

        assertTrue(loginPage.contains("kc-form-login"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"alg\":null}", "{\"typ\":\"JWT\"}", "{}", "null"})
    public void actionTokenWithoutAlgorithmHeaderIsRejected(String header) throws IOException {
        String token = createToken(header, "{\"typ\":\"verify-email\",\"iss\":\"" + realm.getBaseUrl() + "\",\"exp\":" + (Time.currentTime() + 300) + "}");

        assertEquals(400, simpleHttp.doGet(realm.getBaseUrl() + "/login-actions/action-token").param("key", token).asStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"iss\":null}", "{\"iss\":\"http://localhost/realms/%FF\"}", "{}", "null"})
    public void adminRejectsTokenWithInvalidIssuer(String payload) throws IOException {
        assertBearerTokenRejected(keycloakUrls.getAdmin() + "/realms", createToken("{\"alg\":\"RS256\"}", payload));
    }

    @Test
    public void clientRegistrationRejectsTokenWithNullPayload() throws IOException {
        assertBearerTokenRejected(realm.getBaseUrl() + "/clients-registrations/openid-connect/test-app", createToken("{\"alg\":\"RS256\"}", "null"));
    }

    @Test
    public void introspectionRejectsAlgNoneToken() throws IOException {
        String noneToken = new JWSBuilder().jsonContent(createDefaultToken()).none();
        IntrospectionResponse response = oauth.doIntrospectionAccessTokenRequest(noneToken);

        assertFalse(response.asJsonNode().get(TokenMetadataRepresentation.ACTIVE).asBoolean());
    }

    @Test
    public void introspectionReportsTokenWithNullHeaderAsInactive() throws IOException {
        assertIntrospectionReportsInactive(createTokenWithoutAlgorithm("null"));
    }

    @Test
    public void introspectionReportsTokenWithNullPayloadAsInactive() throws IOException {
        assertIntrospectionReportsInactive(createToken("{\"alg\":\"RS256\"}", "null"));
    }

    private JsonWebToken createDefaultToken() {
        JsonWebToken token = new JsonWebToken();
        token.id(SecretGenerator.getInstance().generateSecureID());
        token.issuer("http://127.0.0.1:8500");
        token.audience(oauth.getEndpoints().getIssuer());
        token.iat((long) Time.currentTime());
        token.exp((long) (Time.currentTime() + 300));
        token.subject("attacker");
        return token;
    }

    private String createTokenWithoutAlgorithm(String header) {
        return createToken(header, "{\"iss\":\"" + realm.getBaseUrl() + "\",\"typ\":\"Bearer\"}");
    }

    private String createToken(String header, String payload) {
        return encode(header) + "." + encode(payload) + ".ZmFrZQ";
    }

    private String encode(String json) {
        return Base64Url.encode(json.getBytes(StandardCharsets.UTF_8));
    }

    private void assertBearerTokenRejected(String url, String token) throws IOException {
        assertEquals(401, simpleHttp.doGet(url).auth(token).acceptJson().asStatus());
    }

    private void assertIntrospectionReportsInactive(String token) throws IOException {
        IntrospectionResponse response = oauth.doIntrospectionAccessTokenRequest(token);

        assertEquals(200, response.getStatusCode());
        assertFalse(response.asJsonNode().get(TokenMetadataRepresentation.ACTIVE).asBoolean());
    }

    private void assertUserInfoRejectsInvalidToken(String token) {
        UserInfoResponse response = oauth.doUserInfoRequest(token);

        assertEquals(401, response.getStatusCode());
        assertFalse(response.isSuccess());
        assertEquals(OAuthErrorException.INVALID_TOKEN, response.getError());
    }

}
