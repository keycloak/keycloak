package org.keycloak.tests.x509;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.keycloak.TokenVerifier;
import org.keycloak.authentication.authenticators.browser.UsernamePasswordFormFactory;
import org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel;
import org.keycloak.authentication.authenticators.x509.X509ClientCertificateAuthenticatorFactory;
import org.keycloak.common.VerificationException;
import org.keycloak.common.util.KeycloakUriBuilder;
import org.keycloak.common.util.Time;
import org.keycloak.common.util.UriUtils;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserLoginFailureModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.AccessTokenResponse;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.https.CertificatesConfig;
import org.keycloak.testframework.https.CertificatesConfigBuilder;
import org.keycloak.testframework.https.InjectCertificates;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientConfigBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.RealmConfigBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.FlowUtil;
import org.keycloak.util.JsonSerialization;

import org.apache.http.Header;
import org.apache.http.client.HttpClient;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.IdentityMapperType.USERNAME_EMAIL;
import static org.keycloak.authentication.authenticators.x509.X509AuthenticatorConfigModel.MappingSourceType.SUBJECTDN_CN;
import static org.keycloak.models.AuthenticationExecutionModel.Requirement.ALTERNATIVE;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class X509BrowserLoginTest {

    private static final String CALLBACK = "https://example.org/callback";
    private static final String FLOW = "immutable-x509-user";

    @InjectRealm(config = CertificateRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectCertificates(config = ClientCertificatesConfig.class)
    ManagedCertificates certificates;

    @InjectHttpClient(followRedirects = false)
    HttpClient httpClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    private HttpClientContext httpContext;

    @BeforeEach
    public void configureCertificateFlow() {
        httpContext = HttpClientContext.create();
        httpContext.setCookieStore(new BasicCookieStore());
        runOnServer.run(session -> FlowUtil.inCurrentRealm(session).copyBrowserFlow(FLOW).clear()
                .addAuthenticatorExecution(ALTERNATIVE, X509ClientCertificateAuthenticatorFactory.PROVIDER_ID,
                        config -> config.setConfig(new X509AuthenticatorConfigModel()
                                .setConfirmationPageAllowed(true).setMappingSourceType(SUBJECTDN_CN)
                                .setUserIdentityMapperType(USERNAME_EMAIL).getConfig()))
                .addAuthenticatorExecution(ALTERNATIVE, UsernamePasswordFormFactory.PROVIDER_ID)
                .defineAsBrowserFlow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ignore", "delete", "lock"})
    public void passwordLoginUsesNewIdentityAfterRejectingCertificate(String certificateAction) throws IOException, VerificationException {
        LoginResponse confirmation = openLogin();
        String actionUrl = formAction(confirmation.body(), "kc-x509-login-info");
        switch (certificateAction) {
            case "ignore" -> {
            }
            case "delete" -> realm.admin().users().get(AdminApiUtil.findUserByUsername(realm.admin(), "myclient").getId()).remove();
            case "lock" -> {
                runOnServer.run(session -> {
                    RealmModel realm = session.getContext().getRealm();
                    realm.setBruteForceProtected(true);
                    realm.setPermanentLockout(false);
                    UserModel user = session.users().getUserByUsername(realm, "myclient");
                    UserLoginFailureModel failure = session.loginFailures().addUserLoginFailure(realm, user.getId());
                    failure.setLastFailure(Time.currentTimeMillis());
                    failure.incrementFailures();
                    failure.setFailedLoginNotBefore(Time.currentTime() + 600);
                });
            }
            default -> throw new IllegalArgumentException("Unknown certificate action: " + certificateAction);
        }

        LoginResponse passwordForm = submit(actionUrl,
                Map.of("ignore".equals(certificateAction) ? "cancel" : "login", "true"));
        assertEquals(200, passwordForm.status());
        String passwordAction = formAction(passwordForm.body(), "kc-form-login");
        LoginResponse callback = submit(passwordAction, Map.of("username", "password-user", "password", "password"));
        assertEquals(302, callback.status());
        assertNotNull(callback.location());
        String code = UriUtils.parseQueryParameters(URI.create(callback.location()).getRawQuery(), true).getFirst("code");
        assertNotNull(code);

        LoginResponse tokens = submit(realm.getBaseUrl() + "/protocol/openid-connect/token",
                Map.of("grant_type", "authorization_code", "client_id", "certificate-client",
                        "redirect_uri", CALLBACK, "code", code));
        assertEquals(200, tokens.status());
        AccessTokenResponse tokenResponse = JsonSerialization.readValue(tokens.body(), AccessTokenResponse.class);
        AccessToken accessToken = TokenVerifier.create(tokenResponse.getToken(), AccessToken.class).getToken();
        assertEquals(AdminApiUtil.findUserByUsername(realm.admin(), "password-user").getId(), accessToken.getSubject());
    }

    @Test
    public void ignoredCertificateIsOfferedAgainAfterRestart() throws IOException {
        LoginResponse confirmation = openLogin();
        String actionUrl = formAction(confirmation.body(), "kc-x509-login-info");
        String restartUrl = KeycloakUriBuilder.fromUri(realm.getBaseUrl() + "/login-actions/restart")
                .replaceQuery(URI.create(actionUrl).getRawQuery())
                .replaceQueryParam("session_code").replaceQueryParam("execution").build().toString();

        LoginResponse passwordForm = submit(actionUrl, Map.of("cancel", "true"));
        formAction(passwordForm.body(), "kc-form-login");

        LoginResponse restarted = request(new HttpGet(restartUrl));
        assertEquals(200, restarted.status());
        formAction(restarted.body(), "kc-x509-login-info");
    }

    private LoginResponse openLogin() throws IOException {
        String url = KeycloakUriBuilder.fromUri(realm.getBaseUrl() + "/protocol/openid-connect/auth")
                .queryParam("client_id", "certificate-client").queryParam("redirect_uri", CALLBACK)
                .queryParam("response_type", "code").queryParam("scope", "openid").build().toString();
        LoginResponse response = request(new HttpGet(url));
        assertEquals(200, response.status());
        return response;
    }

    private LoginResponse submit(String url, Map<String, String> fields) throws IOException {
        HttpPost post = new HttpPost(url);
        List<BasicNameValuePair> parameters = fields.entrySet().stream()
                .map(entry -> new BasicNameValuePair(entry.getKey(), entry.getValue())).toList();
        post.setEntity(new UrlEncodedFormEntity(parameters, StandardCharsets.UTF_8));
        return request(post);
    }

    private LoginResponse request(HttpUriRequest request) throws IOException {
        for (int redirects = 0; redirects < 10; redirects++) {
            LoginResponse response = httpClient.execute(request, result -> {
                Header location = result.getFirstHeader("Location");
                String body = result.getEntity() == null ? "" : EntityUtils.toString(result.getEntity());
                return new LoginResponse(result.getStatusLine().getStatusCode(), body, location == null ? null : location.getValue());
            }, httpContext);
            if (response.location() == null || response.location().startsWith(CALLBACK)) {
                return response;
            }
            assertEquals(302, response.status());
            request = new HttpGet(request.getURI().resolve(response.location()));
        }
        throw new IllegalStateException("Too many login redirects");
    }

    private String formAction(String html, String formId) {
        Matcher form = Pattern.compile("<form\\b[^>]*\\bid=\"" + Pattern.quote(formId) + "\"[^>]*>").matcher(html);
        assertTrue(form.find(), "Missing form " + formId);
        Matcher action = Pattern.compile("action=\"([^\"]+)\"").matcher(form.group());
        assertTrue(action.find(), "Missing action for form " + formId);
        return action.group(1).replace("&amp;", "&");
    }

    private record LoginResponse(int status, String body, String location) {
    }

    public static class ClientCertificatesConfig implements CertificatesConfig {
        @Override
        public CertificatesConfigBuilder configure(CertificatesConfigBuilder config) {
            return config.mTlsEnabled(true);
        }
    }

    public static class CertificateRealmConfig implements RealmConfig {
        @Override
        public RealmConfigBuilder configure(RealmConfigBuilder realm) {
            realm.addUser("myclient").name("Certificate", "User").email("certificate@example.org");
            realm.addUser("password-user").password("password").name("Password", "User").email("password@example.org");
            return realm.client(ClientConfigBuilder.create().clientId("certificate-client").publicClient(true).redirectUris(CALLBACK).build());
        }
    }
}
