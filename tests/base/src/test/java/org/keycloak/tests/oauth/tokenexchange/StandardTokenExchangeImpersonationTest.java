package org.keycloak.tests.oauth.tokenexchange;

import java.io.IOException;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.common.Profile;
import org.keycloak.cookie.CookieType;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.ImpersonationSessionNote;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.mappers.AudienceProtocolMapper;
import org.keycloak.protocol.oidc.mappers.HardcodedClaim;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.DefaultOAuthClientConfiguration;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Cookie;

import static org.keycloak.representations.IDToken.ACT;
import static org.keycloak.representations.IDToken.MAY_ACT;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertActPresent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

/**
 * Standard token exchange of tokens that carry an "act" claim, with the token exchange delegation feature disabled.
 */
@KeycloakIntegrationTest(config = StandardTokenExchangeImpersonationTest.DelegationDisabledServerConfig.class)
public class StandardTokenExchangeImpersonationTest {

    private static final String USERNAME = "test-user";
    private static final String IMPERSONATOR = "impersonator";
    private static final String PASSWORD = "password";
    private static final String TEST_CLIENT_ID = "test-app";
    private static final String TEST_CLIENT_SECRET = "test-secret";
    private static final String ADMIN_CLIENT_ID = "admin-app";
    private static final String REQUESTER_CLIENT_ID = "requester";
    private static final String TARGET_CLIENT_ID = "target";
    private static final String CLIENT_SECRET = "secret";

    @InjectRealm(config = ImpersonationRealmConfig.class)
    ManagedRealm realm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = ADMIN_CLIENT_ID, user = IMPERSONATOR)
    Keycloak impersonatorClient;

    @InjectOAuthClient(config = SubjectClientConfig.class)
    OAuthClient oauth;

    @InjectEvents
    Events events;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectWebDriver
    ManagedWebDriver driver;

    @AfterEach
    public void afterEach() {
        realm.admin().users().get(getUserId(USERNAME)).logout();
    }

    @Test
    public void impersonatedSessionTokenIsExchangedAndKeepsAct() {
        String subjectToken = loginImpersonated();
        assertActPresent(oauth.verifyToken(subjectToken), getUserId(IMPERSONATOR), null, IMPERSONATOR);

        AccessTokenResponse response = exchange(REQUESTER_CLIENT_ID, subjectToken, TARGET_CLIENT_ID);
        assertExchangedForImpersonator(response, REQUESTER_CLIENT_ID);

        // the target exchanges the exchanged token once more
        response = exchange(TARGET_CLIENT_ID, response.getAccessToken(), REQUESTER_CLIENT_ID);
        assertExchangedForImpersonator(response, TARGET_CLIENT_ID);
    }

    @Test
    public void actThatDiffersFromImpersonatorOfSessionIsRejected() {
        String subjectToken = loginImpersonated();
        String sessionId = oauth.verifyToken(subjectToken).getSessionId();
        String realmName = realm.getName();
        String noteName = ImpersonationSessionNote.IMPERSONATOR_ID.toString();
        runOnServer.run(session -> session.sessions().getUserSession(session.realms().getRealmByName(realmName), sessionId)
                .setNote(noteName, "other-impersonator"));

        assertExchangeRejected(subjectToken);
    }

    @Test
    public void actFromMapperIsRejected() {
        // not even an "act" claim that names a real impersonator is accepted when the session is not impersonated
        addHardcodedClaim(ACT, "{\"sub\": \"" + getUserId(IMPERSONATOR) + "\", \"preferred_username\": \"" + IMPERSONATOR + "\"}");

        String subjectToken = loginWithPassword();
        assertActPresent(oauth.verifyToken(subjectToken), getUserId(IMPERSONATOR), null, IMPERSONATOR);

        assertExchangeRejected(subjectToken);
    }

    @Test
    public void mayActIsRejectedInImpersonatedSession() {
        addHardcodedClaim(MAY_ACT, "{\"sub\": \"" + getUserId(IMPERSONATOR) + "\"}");

        String subjectToken = loginImpersonated();
        AccessToken token = oauth.verifyToken(subjectToken);
        assertActPresent(token, getUserId(IMPERSONATOR), null, IMPERSONATOR);
        DelegationAssertions.assertMayActPresent(token, getUserId(IMPERSONATOR));

        assertExchangeRejected(subjectToken);
    }

    private String loginWithPassword() {
        AccessTokenResponse response = oauth.client(TEST_CLIENT_ID, TEST_CLIENT_SECRET).doPasswordGrantRequest(USERNAME, PASSWORD);
        assertThat(response.getErrorDescription(), response.isSuccess(), is(true));
        return response.getAccessToken();
    }

    private String loginImpersonated() {
        AdminApiUtil.addAdminApiClientScope(realm.admin(), ADMIN_CLIENT_ID);

        BasicCookieStore cookieStore = new BasicCookieStore();
        HttpPost request = new HttpPost(keycloakUrls.getBase() + "/admin/realms/" + realm.getName() + "/users/" + getUserId(USERNAME) + "/impersonation");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + impersonatorClient.tokenManager().grantToken().getToken());
        try (CloseableHttpClient httpClient = HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build();
             CloseableHttpResponse response = httpClient.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(200));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        driver.open(keycloakUrls.getBase());
        cookieStore.getCookies().stream()
                .filter(c -> c.getName().startsWith(CookieType.IDENTITY.getName()))
                .forEach(c -> driver.cookies().add(new Cookie(c.getName(), c.getValue(), c.getDomain(), c.getPath(), c.getExpiryDate(), c.isSecure(), true)));

        oauth.client(TEST_CLIENT_ID, TEST_CLIENT_SECRET).openLoginForm();
        AccessTokenResponse response = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertThat(response.getErrorDescription(), response.isSuccess(), is(true));
        return response.getAccessToken();
    }

    private AccessTokenResponse exchange(String clientId, String subjectToken, String audience) {
        events.skipAll();
        return oauth.client(clientId, CLIENT_SECRET).tokenExchangeRequest(subjectToken).audience(audience).send();
    }

    private void assertExchangedForImpersonator(AccessTokenResponse response, String clientId) {
        assertThat(response.getErrorDescription(), response.isSuccess(), is(true));
        AccessToken token = oauth.verifyToken(response.getAccessToken());
        assertThat(token.getSubject(), is(getUserId(USERNAME)));
        assertThat(token.getIssuedFor(), is(clientId));
        assertActPresent(token, getUserId(IMPERSONATOR), null, IMPERSONATOR);
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.TOKEN_EXCHANGE)
                .clientId(clientId)
                .details(Details.IMPERSONATOR, IMPERSONATOR)
                .details(Details.IMPERSONATOR_ID, getUserId(IMPERSONATOR));
    }

    private void assertExchangeRejected(String subjectToken) {
        AccessTokenResponse response = exchange(REQUESTER_CLIENT_ID, subjectToken, TARGET_CLIENT_ID);
        assertThat(response.getStatusCode(), is(Response.Status.BAD_REQUEST.getStatusCode()));
        assertThat(response.getAccessToken(), nullValue());
        assertThat(response.getError(), is(OAuthErrorException.INVALID_REQUEST));
        assertThat(response.getErrorDescription(), is("Subject token with a delegation claim is not allowed for standard token exchange"));
        EventAssertion.assertError(events.poll())
                .type(EventType.TOKEN_EXCHANGE_ERROR)
                .clientId(REQUESTER_CLIENT_ID)
                .error(Errors.INVALID_REQUEST)
                .details(Details.REASON, "subject_token with a 'may_act' or 'act' claim is not allowed for standard token exchange");
    }

    private void addHardcodedClaim(String claim, String value) {
        ProtocolMapperModel mapper = HardcodedClaim.create(claim + "-mapper", claim, value, "JSON", true, false, false);
        String clientUuid = AdminApiUtil.findClientByClientId(realm.admin(), TEST_CLIENT_ID).toRepresentation().getId();
        try (Response response = realm.admin().clients().get(clientUuid).getProtocolMappers()
                .createMapper(ModelToRepresentation.toRepresentation(mapper))) {
            String mapperId = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.clients().get(clientUuid).getProtocolMappers().delete(mapperId));
        }
    }

    private String getUserId(String username) {
        return AdminApiUtil.findUserByUsername(realm.admin(), username).getId();
    }

    public static class DelegationDisabledServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.featuresDisabled(Profile.Feature.TOKEN_EXCHANGE_DELEGATION);
        }
    }

    public static class ImpersonationRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm
                    .users(UserBuilder.create(USERNAME).password(PASSWORD)
                                    .email("test-user@localhost").emailVerified(true).name("Test", "User"),
                            UserBuilder.create(IMPERSONATOR).password(PASSWORD)
                                    .email("impersonator@localhost").emailVerified(true).name("Test", "Impersonator")
                                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.IMPERSONATION, AdminRoles.VIEW_USERS))
                    .clients(ClientBuilder.create(ADMIN_CLIENT_ID).secret(CLIENT_SECRET).directAccessGrantsEnabled(true),
                            exchangeClient(REQUESTER_CLIENT_ID, TARGET_CLIENT_ID),
                            exchangeClient(TARGET_CLIENT_ID, REQUESTER_CLIENT_ID));
        }

        private static ClientBuilder exchangeClient(String clientId, String audience) {
            return ClientBuilder.create(clientId).secret(CLIENT_SECRET)
                    .attribute(OIDCConfigAttributes.STANDARD_TOKEN_EXCHANGE_ENABLED, Boolean.TRUE.toString())
                    .protocolMappers(audienceMapper(audience));
        }
    }

    public static class SubjectClientConfig extends DefaultOAuthClientConfiguration {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return super.configure(client).protocolMappers(audienceMapper(REQUESTER_CLIENT_ID));
        }
    }

    private static ProtocolMapperRepresentation audienceMapper(String clientId) {
        return ModelToRepresentation.toRepresentation(
                AudienceProtocolMapper.createClaimMapper("audience-" + clientId, clientId, null, true, false, true));
    }
}
