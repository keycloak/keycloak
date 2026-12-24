package org.keycloak.tests.account;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.common.enums.AccountRestApiVersion;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.services.cors.Cors;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.apache.http.HttpResponse;
import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.HttpOptions;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the CORS preflight handling of the account REST API.
 */
@KeycloakIntegrationTest
public class AccountPreflightCorsTest {

    private static final String ALLOWED_ORIGIN = "http://allowed.example:8080";
    private static final String OTHER_ORIGIN = "http://other.example:8080";
    private static final String REJECTED_ORIGIN = "http://evil.example";

    @InjectRealm
    ManagedRealm realm;

    @InjectHttpClient
    HttpClient client;

    private ClientRepresentation originalAccount;
    private ClientRepresentation originalAccountConsole;

    @BeforeEach
    public void saveClients() {
        originalAccount = clientResource(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).toRepresentation();
        originalAccountConsole = clientResource(Constants.ACCOUNT_CONSOLE_CLIENT_ID).toRepresentation();
    }

    @AfterEach
    public void restoreClients() {
        clientResource(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).update(originalAccount);
        clientResource(Constants.ACCOUNT_CONSOLE_CLIENT_ID).update(originalAccountConsole);
    }

    @Test
    public void testPreflightWithoutConfiguredWebOriginsIsNotRestricted() throws IOException {
        // default configuration: no web origins on account and account-console, the preflight stays permissive
        assertPreflightAllowed(accountUrl(), REJECTED_ORIGIN);
    }

    @Test
    public void testPreflightWithAccountConsoleWebOrigins() throws IOException {
        setWebOrigins(Constants.ACCOUNT_CONSOLE_CLIENT_ID, List.of(ALLOWED_ORIGIN));

        assertPreflightAllowed(accountUrl(), ALLOWED_ORIGIN);
        assertPreflightRejected(accountUrl(), REJECTED_ORIGIN);
        assertPreflightRejected(accountUrl(), OTHER_ORIGIN);
    }

    @Test
    public void testPreflightWithAccountWebOrigins() throws IOException {
        setWebOrigins(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, List.of(ALLOWED_ORIGIN));

        assertPreflightAllowed(accountUrl(), ALLOWED_ORIGIN);
        assertPreflightRejected(accountUrl(), REJECTED_ORIGIN);
    }

    @Test
    public void testPreflightWithWebOriginsOfBothClients() throws IOException {
        setWebOrigins(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, List.of(ALLOWED_ORIGIN));
        setWebOrigins(Constants.ACCOUNT_CONSOLE_CLIENT_ID, List.of(OTHER_ORIGIN));

        assertPreflightAllowed(accountUrl(), ALLOWED_ORIGIN);
        assertPreflightAllowed(accountUrl(), OTHER_ORIGIN);
        assertPreflightRejected(accountUrl(), REJECTED_ORIGIN);
    }

    @Test
    public void testPreflightWithPlusWebOrigin() throws IOException {
        ClientResource accountConsole = clientResource(Constants.ACCOUNT_CONSOLE_CLIENT_ID);
        ClientRepresentation rep = accountConsole.toRepresentation();
        List<String> redirectUris = new ArrayList<>(rep.getRedirectUris());
        redirectUris.add(ALLOWED_ORIGIN + "/*");
        rep.setRedirectUris(redirectUris);
        rep.setWebOrigins(List.of("+"));
        accountConsole.update(rep);

        assertPreflightAllowed(accountUrl(), ALLOWED_ORIGIN);
        assertPreflightRejected(accountUrl(), REJECTED_ORIGIN);
    }

    @Test
    public void testPreflightWithWildcardWebOrigin() throws IOException {
        setWebOrigins(Constants.ACCOUNT_CONSOLE_CLIENT_ID, List.of("*"));

        assertPreflightAllowed(accountUrl(), REJECTED_ORIGIN);
    }

    @Test
    public void testVersionedPreflight() throws IOException {
        setWebOrigins(Constants.ACCOUNT_CONSOLE_CLIENT_ID, List.of(ALLOWED_ORIGIN));

        String versionedUrl = accountUrl() + "/" + AccountRestApiVersion.DEFAULT.getStrVersion();
        assertPreflightAllowed(versionedUrl, ALLOWED_ORIGIN);
        assertPreflightRejected(versionedUrl, REJECTED_ORIGIN);
    }

    @Test
    public void testPreflightWithoutOriginHeader() throws IOException {
        setWebOrigins(Constants.ACCOUNT_CONSOLE_CLIENT_ID, List.of(ALLOWED_ORIGIN));

        HttpResponse response = client.execute(new HttpOptions(accountUrl()));
        EntityUtils.consumeQuietly(response.getEntity());
        assertEquals(200, response.getStatusLine().getStatusCode());
        assertNull(response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    private String accountUrl() {
        return realm.getBaseUrl() + "/account";
    }

    private ClientResource clientResource(String clientId) {
        ClientResource resource = AdminApiUtil.findClientByClientId(realm.admin(), clientId);
        assertNotNull(resource);
        return resource;
    }

    private void setWebOrigins(String clientId, List<String> webOrigins) {
        ClientResource resource = clientResource(clientId);
        ClientRepresentation rep = resource.toRepresentation();
        rep.setWebOrigins(webOrigins);
        resource.update(rep);
    }

    private HttpResponse preflight(String url, String origin) throws IOException {
        HttpOptions options = new HttpOptions(url);
        options.setHeader(Cors.ORIGIN_HEADER, origin);
        options.setHeader("Access-Control-Request-Method", "GET");
        options.setHeader("Access-Control-Request-Headers", "authorization");
        HttpResponse response = client.execute(options);
        EntityUtils.consumeQuietly(response.getEntity());
        return response;
    }

    private void assertPreflightAllowed(String url, String origin) throws IOException {
        HttpResponse response = preflight(url, origin);
        assertEquals(200, response.getStatusLine().getStatusCode());
        assertEquals(origin, response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_ORIGIN).getValue());
        assertEquals("true", response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_CREDENTIALS).getValue());
        assertTrue(response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_HEADERS).getValue().contains("Authorization"));
    }

    private void assertPreflightRejected(String url, String origin) throws IOException {
        HttpResponse response = preflight(url, origin);
        assertEquals(200, response.getStatusLine().getStatusCode());
        assertNull(response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_ORIGIN));
        assertNull(response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_CREDENTIALS));
        assertNull(response.getFirstHeader(Cors.ACCESS_CONTROL_ALLOW_METHODS));
    }

}
