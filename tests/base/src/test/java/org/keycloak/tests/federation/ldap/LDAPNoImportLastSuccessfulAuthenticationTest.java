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

package org.keycloak.tests.federation.ldap;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.common.Profile;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.conditions.DisabledForDatabases;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.testsuite.util.LDAPTestUtils;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.ldap.LDAPEmbeddedServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LDAP users that are not imported keep their last successful authentication in Keycloak's own storage, so it is
 * recorded for the WRITABLE edit mode and skipped only for READ_ONLY.
 */
@DatabaseTest
@KeycloakIntegrationTest(config = LDAPNoImportLastSuccessfulAuthenticationTest.ServerConfig.class)
public class LDAPNoImportLastSuccessfulAuthenticationTest {

    private static final String USERNAME = "johnkeycloak";
    private static final String PASSWORD = "Password1";

    private static LDAPEmbeddedServer ldap;

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient(config = DirectGrantClient.class, lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.federation.ldap", "org.keycloak.testsuite.util"}, lifecycle = LifeCycle.METHOD)
    RunOnServerClient runOnServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @BeforeAll
    static void startLdap() throws Exception {
        Properties properties = new Properties();
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_DSF, LDAPEmbeddedServer.DSF_INMEMORY);
        try (ServerSocket socket = new ServerSocket(0)) {
            properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_PORT, Integer.toString(socket.getLocalPort()));
        }
        ldap = new LDAPEmbeddedServer(properties);
        ldap.init();
        ldap.start();
    }

    @AfterAll
    static void stopLdap() throws Exception {
        if (ldap != null) {
            ldap.stop();
        }
    }

    @Test
    void writableLoginRecordsLastSuccessfulAuthentication() {
        configureLdap(UserStorageProvider.EditMode.WRITABLE);
        long before = System.currentTimeMillis();

        login();

        Long lastSuccessfulAuthentication = ldapUser().getLastSuccessfulAuthentication();
        assertNotNull(lastSuccessfulAuthentication);
        assertTrue(lastSuccessfulAuthentication >= before, "the timestamp of this login is recorded");
    }

    @Test
    void readOnlyLoginSucceedsWithoutRecordingLastSuccessfulAuthentication() {
        configureLdap(UserStorageProvider.EditMode.READ_ONLY);

        login();

        assertNull(ldapUser().getLastSuccessfulAuthentication());
    }

    // H2 (development only) emulates the conflict-safe insert with a MERGE that is not race-free.
    @Test
    @DisabledForDatabases({ "dev-mem", "dev-file" })
    void concurrentFirstLoginsOfSameUserSucceed() throws Exception {
        configureLdap(UserStorageProvider.EditMode.WRITABLE);
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(keycloakUrls.getToken(realm.getName())))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=password&client_id=test-app&client_secret=password&username="
                        + USERNAME + "&password=" + PASSWORD))
                .build();

        // The first logins race to create the user's federated storage entry.
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<HttpResponse<String>>> responses = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                responses.add(executor.submit(() -> {
                    start.await();
                    return http.send(request, HttpResponse.BodyHandlers.ofString());
                }));
            }
            start.countDown();
            for (Future<HttpResponse<String>> response : responses) {
                HttpResponse<String> result = response.get(2, TimeUnit.MINUTES);
                assertEquals(200, result.statusCode(), result.body());
            }
        } finally {
            executor.shutdownNow();
        }

        assertNotNull(ldapUser().getLastSuccessfulAuthentication());
    }

    private void login() {
        AccessTokenResponse response = oauth.doPasswordGrantRequest(USERNAME, PASSWORD);
        assertEquals(200, response.getStatusCode(), response.getErrorDescription());
    }

    private UserRepresentation ldapUser() {
        List<UserRepresentation> users = realm.admin().users().search(USERNAME, true);
        assertEquals(1, users.size());
        return users.get(0);
    }

    private void configureLdap(UserStorageProvider.EditMode editMode) {
        String ldapUrl = UriBuilder.newInstance().scheme("ldap").host(ldap.getBindHost()).port(ldap.getBindPort()).build().toString();
        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName("test-ldap");
        provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(new MultivaluedHashMap<>(Map.of(
                LDAPConstants.CONNECTION_URL, List.of(ldapUrl),
                LDAPConstants.USERS_DN, List.of("ou=People,dc=keycloak,dc=org"),
                LDAPConstants.BIND_DN, List.of("uid=admin,ou=system"),
                LDAPConstants.BIND_CREDENTIAL, List.of("secret"),
                LDAPConstants.EDIT_MODE, List.of(editMode.name()),
                UserStorageProviderModel.IMPORT_ENABLED, List.of("false"),
                UserStorageProviderModel.CACHE_POLICY, List.of(UserStorageProviderModel.CachePolicy.NO_CACHE.name()))));
        ApiUtil.getCreatedId(realm.admin().components().add(provider));
        runOnServer.run(seedLdapUser());
    }

    static RunOnServer seedLdapUser() {
        return session -> {
            RealmModel realm = session.getContext().getRealm();
            ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
            LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
            LDAPTestUtils.removeAllLDAPUsers(provider, realm);
            LDAPObject user = LDAPTestUtils.addLDAPUser(provider, realm, USERNAME, "John", "Doe", "john@email.org", null, "1234");
            LDAPTestUtils.updateLDAPPassword(provider, user, PASSWORD);
        };
    }

    public static class DirectGrantClient implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("test-app").secret("password").directAccessGrantsEnabled(true);
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.USER_LAST_SUCCESSFUL_AUTHENTICATION);
        }
    }
}
