package org.keycloak.tests.admin.user;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.common.Profile;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.userprofile.LoginActivityAttributeRegistrar;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the native "last successful authentication" tracking added for
 * https://github.com/keycloak/keycloak/issues/52319 (experimental, behind
 * {@link Profile.Feature#USER_LAST_SUCCESSFUL_AUTHENTICATION}): a durable per-user timestamp plus a
 * per-client "last login" attribute compatible with the one previously written by the community
 * keycloak-auditor plugin.
 */
@DatabaseTest
@KeycloakIntegrationTest(config = LastSuccessfulAuthenticationTest.ServerConfig.class)
public class LastSuccessfulAuthenticationTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    // METHOD lifecycle so each test gets a fresh, never-logged-in user - otherwise the password-grant
    // test would leave the user's lastSuccessfulAuthentication set for whichever test runs next.
    @InjectUser(lifecycle = LifeCycle.METHOD, config = LastSuccessfulAuthenticationUserConfig.class)
    ManagedUser user;

    @InjectClient(ref = "last-login-service-account", config = ServiceAccountClientConfig.class)
    ManagedClient serviceAccountClient;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void userHasNoLastSuccessfulAuthenticationBeforeFirstLogin() {
        UserRepresentation rep = realm.admin().users().get(user.getId()).toRepresentation();

        assertNull(rep.getLastSuccessfulAuthentication());
    }

    @Test
    public void directGrantLoginRecordsLastSuccessfulAuthenticationAndPerClientAttribute() {
        long before = System.currentTimeMillis();

        AccessTokenResponse response = oauth.doPasswordGrantRequest(user.getUsername(), "password");
        assertEquals(200, response.getStatusCode());
        assertNotNull(response.getAccessToken());

        long after = System.currentTimeMillis();

        UserRepresentation rep = realm.admin().users().get(user.getId()).toRepresentation();

        Long lastSuccessfulAuthentication = rep.getLastSuccessfulAuthentication();
        assertNotNull(lastSuccessfulAuthentication);
        assertTrue(lastSuccessfulAuthentication >= before && lastSuccessfulAuthentication <= after,
                "lastSuccessfulAuthentication should fall within the request's time window");

        Map<String, List<String>> attributes = rep.getAttributes();
        assertNotNull(attributes);
        String perClientAttribute = "aud_usr_last-login_" + oauth.getClientId();
        assertTrue(attributes.containsKey(perClientAttribute),
                "Expected per-client last-login attribute '" + perClientAttribute + "' to be set");

        // ISO-8601 OffsetDateTime string, matching the format/key the community keycloak-auditor plugin
        // uses, so existing plugin deployments can switch to this native implementation without losing data.
        String loginTimeValue = attributes.get(perClientAttribute).get(0);
        assertNotNull(OffsetDateTime.parse(loginTimeValue, DateTimeFormatter.ISO_DATE_TIME));

        // Registered in the user profile after the login transaction completed.
        assertTrue(realm.admin().users().userProfile().getConfiguration().getAttribute(perClientAttribute) != null,
                "Expected '" + perClientAttribute + "' to be registered in the user profile configuration");
    }

    @Test
    public void clientCredentialsGrantRecordsClientLastLoginAttribute() {
        assertNull(serviceAccountClient.admin().toRepresentation().getAttributes().get(LoginActivityAttributeRegistrar.CLIENT_LAST_LOGIN_ATTRIBUTE));

        AccessTokenResponse response = oauth.client(serviceAccountClient.getClientId(), serviceAccountClient.getSecret())
                .doClientCredentialsGrantAccessTokenRequest();
        assertEquals(200, response.getStatusCode());

        String lastLogin = serviceAccountClient.admin().toRepresentation().getAttributes().get(LoginActivityAttributeRegistrar.CLIENT_LAST_LOGIN_ATTRIBUTE);
        assertNotNull(lastLogin);
        assertNotNull(OffsetDateTime.parse(lastLogin, DateTimeFormatter.ISO_DATE_TIME));
    }

    @Test
    public void prefixSearchAppliesLastSuccessfulAuthenticationBounds() throws Exception {
        // The user never logged in, so any bound excludes it, also for the "id:" lookup that bypasses the query.
        String query = "?search=" + URLEncoder.encode("id:" + user.getId(), StandardCharsets.UTF_8) + "&lastSuccessfulAuthenticationAfter=0";

        // UsersResource#search has no overload taking "search" together with the bounds, so the list goes over HTTP.
        assertEquals(0, JsonSerialization.readValue(adminGet("/users" + query), List.class).size());
        assertEquals(0, realm.admin().users().count("id:" + user.getId(), null, null, null, null, null, null, null, null, null, null,
                null, null, "0", null));
    }

    @Test
    public void adminClientFiltersByLastSuccessfulAuthentication() {
        String loginStart = String.valueOf(System.currentTimeMillis());
        assertEquals(200, oauth.doPasswordGrantRequest(user.getUsername(), "password").getStatusCode());
        String username = user.getUsername();

        assertEquals(1, realm.admin().users().search(username, null, null, null, null, null, null, null, null, null, true,
                null, null, loginStart, null).size());
        assertEquals(0, realm.admin().users().search(username, null, null, null, null, null, null, null, null, null, true,
                null, null, null, "0").size());
        assertEquals(1, realm.admin().users().count(null, null, null, null, null, username, null, null, null, null, null,
                null, null, loginStart, null));
        assertEquals(0, realm.admin().users().count(null, null, null, null, null, username, null, null, null, null, null,
                null, null, null, "0"));
    }

    @Test
    public void olderLoginNeverRegressesStoredTimestamp() {
        // Each call commits in its own transaction, so the second one is an older login committing after a newer one.
        setLastSuccessfulAuthentication(user.getId(), 2000L);
        setLastSuccessfulAuthentication(user.getId(), 1000L);
        assertEquals(2000L, realm.admin().users().get(user.getId()).toRepresentation().getLastSuccessfulAuthentication());

        // An equal timestamp is a no-op too, and a genuinely newer one still advances it.
        setLastSuccessfulAuthentication(user.getId(), 2000L);
        assertEquals(2000L, realm.admin().users().get(user.getId()).toRepresentation().getLastSuccessfulAuthentication());
        setLastSuccessfulAuthentication(user.getId(), 3000L);
        assertEquals(3000L, realm.admin().users().get(user.getId()).toRepresentation().getLastSuccessfulAuthentication());
    }

    @Test
    public void migrationContinuesAcrossPagesAndMigratesEveryUser() throws Exception {
        List<String> ids = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                String id = createUser("legacy-page-" + i);
                setLegacyLastLogin(id, "2020-01-01T00:00:00Z");
                ids.add(id);
            }

            // max=1 forces a continuation after every user; the realm holds at least these three plus others.
            int migrated = 0;
            int first = 0;
            int calls = 0;
            while (first != -1) {
                Map<?, ?> result = migrate(first, 1);
                migrated += (Integer) result.get("migratedUsers");
                int next = (Integer) result.get("nextFirstResult");
                assertTrue(next == -1 || next == first + 1, "a full page must continue at first + max");
                first = next;
                calls++;
            }

            assertTrue(calls >= 3, "should have needed one page per user at least");
            assertEquals(3, migrated);
            for (String id : ids) {
                assertEquals(1577836800000L, realm.admin().users().get(id).toRepresentation().getLastSuccessfulAuthentication());
            }
        } finally {
            ids.forEach(id -> realm.admin().users().delete(id).close());
        }
    }

    @Test
    public void migrationPreservesExistingNativeTimestamp() throws Exception {
        String id = createUser("legacy-native");
        try {
            setLegacyLastLogin(id, "2020-01-01T00:00:00Z");
            setLastSuccessfulAuthentication(id, 5000L);

            migrateAll();

            assertEquals(5000L, realm.admin().users().get(id).toRepresentation().getLastSuccessfulAuthentication());
        } finally {
            realm.admin().users().delete(id).close();
        }
    }

    @Test
    public void migrationSkipsMalformedLegacyValues() throws Exception {
        String malformed = createUser("legacy-malformed");
        String outOfRange = createUser("legacy-out-of-range");
        String valid = createUser("legacy-valid");
        try {
            setLegacyLastLogin(malformed, "not-a-date");
            // Parses as an ISO date-time, but can't be expressed in epoch milliseconds.
            setLegacyLastLogin(outOfRange, "+999999999-12-31T00:00:00Z");
            setLegacyLastLogin(valid, "2020-01-01T00:00:00Z");

            int[] totals = migrateAll();

            assertEquals(1, totals[0], "only the well-formed value is migrated");
            assertEquals(2, totals[1], "the malformed and the out-of-range values are counted as skipped");
            assertNull(realm.admin().users().get(malformed).toRepresentation().getLastSuccessfulAuthentication());
            assertNull(realm.admin().users().get(outOfRange).toRepresentation().getLastSuccessfulAuthentication());
            assertEquals(1577836800000L, realm.admin().users().get(valid).toRepresentation().getLastSuccessfulAuthentication());
        } finally {
            realm.admin().users().delete(malformed).close();
            realm.admin().users().delete(outOfRange).close();
            realm.admin().users().delete(valid).close();
        }
    }

    private String createUser(String username) {
        UserRepresentation rep = new UserRepresentation();
        rep.setUsername(username);
        rep.setEnabled(true);
        try (Response response = realm.admin().users().create(rep)) {
            assertEquals(201, response.getStatus());
            return ApiUtil.getCreatedId(response);
        }
    }

    // Written through the model so the test doesn't depend on the legacy attribute being declared in the user profile.
    private void setLegacyLastLogin(String userId, String value) {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel r = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(r);
            session.users().getUserById(r, userId).setSingleAttribute(LoginActivityAttributeRegistrar.LEGACY_GLOBAL_LAST_LOGIN_ATTRIBUTE, value);
        });
    }

    private void setLastSuccessfulAuthentication(String userId, long timestamp) {
        String realmName = realm.getName();
        runOnServer.run(session -> {
            RealmModel r = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(r);
            UserModel u = session.users().getUserById(r, userId);
            u.setLastSuccessfulAuthentication(timestamp);
        });
    }

    private Map<?, ?> migrate(int first, int max) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(keycloakUrls.getBase() + "/admin/realms/" + realm.getName()
                        + "/users/migrate-last-login?first=" + first + "&max=" + max))
                .header("Authorization", "Bearer " + adminClient.tokenManager().getAccessTokenString())
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return JsonSerialization.readValue(response.body(), Map.class);
    }

    /** Runs the migration to completion and returns {migrated, skipped}. */
    private int[] migrateAll() throws Exception {
        int migrated = 0;
        int skipped = 0;
        int first = 0;
        while (first != -1) {
            Map<?, ?> result = migrate(first, 100);
            migrated += (Integer) result.get("migratedUsers");
            skipped += (Integer) result.get("skippedUsers");
            first = (Integer) result.get("nextFirstResult");
        }
        return new int[] { migrated, skipped };
    }

    @Test
    public void countMatchesListingWhenLastSuccessfulAuthenticationBoundsAreSet() throws Exception {
        // Never logged in: excluded by both, for the non-prefix query paths too.
        String bounded = "lastSuccessfulAuthenticationAfter=0";
        assertEquals(0, JsonSerialization.readValue(adminGet("/users?search=last-login&" + bounded), List.class).size());
        assertEquals("0", adminGet("/users/count?search=last-login&" + bounded));
        assertEquals("0", adminGet("/users/count?username=last-login-user&" + bounded));

        assertEquals(200, oauth.doPasswordGrantRequest(user.getUsername(), "password").getStatusCode());

        assertEquals(1, JsonSerialization.readValue(adminGet("/users?search=last-login&" + bounded), List.class).size());
        assertEquals("1", adminGet("/users/count?search=last-login&" + bounded));
        assertEquals("1", adminGet("/users/count?username=last-login-user&" + bounded));
        // And a window the login is outside of excludes it again.
        assertEquals("0", adminGet("/users/count?search=last-login&lastSuccessfulAuthenticationBefore=0"));
    }

    private String adminGet(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(keycloakUrls.getBase() + "/admin/realms/" + realm.getName() + path))
                .header("Authorization", "Bearer " + adminClient.tokenManager().getAccessTokenString())
                .GET().build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.body();
    }

    public static class ServiceAccountClientConfig implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("last-login-service-account")
                    .secret("last-login-secret")
                    .serviceAccountsEnabled(true);
        }
    }

    public static class LastSuccessfulAuthenticationUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("last-login-user")
                    .password("password")
                    .email("last-login-user@localhost")
                    .name("Last", "Login")
                    .emailVerified(true);
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.USER_LAST_SUCCESSFUL_AUTHENTICATION);
        }
    }
}
