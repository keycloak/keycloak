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

package org.keycloak.tests.admin.user;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.common.Profile;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.conditions.DisabledForDatabases;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.userprofile.LoginActivityAttributeRegistrar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrent logins and user profile updates, to check the locking and conflict-safe inserts of the last
 * successful authentication tracking on each database.
 */
@DatabaseTest
@KeycloakIntegrationTest(config = LastSuccessfulAuthenticationConcurrencyTest.ServerConfig.class)
public class LastSuccessfulAuthenticationConcurrencyTest {

    private static final int THREADS = 8;
    private static final String PASSWORD = "password";
    private static final String SECRET = "secret";

    @InjectRealm
    ManagedRealm realm;

    @InjectUser(config = ConcurrencyUserConfig.class)
    ManagedUser user;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    public void concurrentFirstLoginsForDifferentClientsRegisterEveryAttribute() throws Exception {
        List<String> clientIds = createClients("first-login", THREADS, false);

        runConcurrently(clientIds.stream().<Callable<Void>>map(clientId -> () -> {
            passwordGrant(clientId);
            return null;
        }).toList());

        UPConfig config = realm.admin().users().userProfile().getConfiguration();
        Map<String, List<String>> attributes = realm.admin().users().get(user.getId()).toRepresentation().getAttributes();
        for (String clientId : clientIds) {
            String attribute = "aud_usr_last-login_" + clientId;
            assertNotNull(config.getAttribute(attribute), "registered in the user profile: " + attribute);
            assertTrue(attributes.containsKey(attribute), "recorded on the user: " + attribute);
        }
        assertNotNull(realm.admin().users().get(user.getId()).toRepresentation().getLastSuccessfulAuthentication());
    }

    @Test
    public void adminProfileUpdatesDuringFirstLoginsAreKept() throws Exception {
        List<String> clientIds = createClients("admin-race", THREADS, false);
        List<String> adminAttributes = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            adminAttributes.add("admin-race-attribute-" + i);
        }

        List<Callable<Void>> tasks = new ArrayList<>();
        clientIds.forEach(clientId -> tasks.add(() -> {
            passwordGrant(clientId);
            return null;
        }));
        // A single task, as two admins editing the configuration at once overwrite each other by design.
        tasks.add(() -> {
            for (String name : adminAttributes) {
                UPConfig config = realm.admin().users().userProfile().getConfiguration();
                config.addOrReplaceAttribute(adminAttribute(name));
                realm.admin().users().userProfile().update(config);
            }
            return null;
        });
        runConcurrently(tasks);

        // An admin update based on a configuration read before a registration committed removes that registration;
        // the next login for the client registers it again.
        for (String clientId : clientIds) {
            passwordGrant(clientId);
        }

        UPConfig config = realm.admin().users().userProfile().getConfiguration();
        for (String name : adminAttributes) {
            assertNotNull(config.getAttribute(name), "admin change kept: " + name);
        }
        for (String clientId : clientIds) {
            assertNotNull(config.getAttribute("aud_usr_last-login_" + clientId), "registered: " + clientId);
        }
    }

    // H2 (development only) emulates the conflict-safe insert with a MERGE that is not race-free.
    @Test
    @DisabledForDatabases({ "dev-mem", "dev-file" })
    public void concurrentClientCredentialsGrantsRecordOneClientLastLogin() throws Exception {
        String clientId = createClients("service-account", 1, true).get(0);

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(() -> {
                assertEquals(200, tokenRequest(clientId, "grant_type=client_credentials").statusCode());
                return null;
            });
        }
        runConcurrently(tasks);

        ClientRepresentation client = realm.admin().clients().findByClientId(clientId).get(0);
        assertNotNull(client.getAttributes().get(LoginActivityAttributeRegistrar.CLIENT_LAST_LOGIN_ATTRIBUTE));
    }

    private void passwordGrant(String clientId) throws Exception {
        HttpResponse<String> response = tokenRequest(clientId, "grant_type=password&username="
                + URLEncoder.encode(user.getUsername(), StandardCharsets.UTF_8) + "&password=" + PASSWORD);
        assertEquals(200, response.statusCode(), response.body());
    }

    private HttpResponse<String> tokenRequest(String clientId, String form) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(keycloakUrls.getToken(realm.getName())))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form + "&client_id=" + clientId + "&client_secret=" + SECRET))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private List<String> createClients(String prefix, int count, boolean serviceAccount) {
        List<String> clientIds = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ClientRepresentation client = new ClientRepresentation();
            client.setClientId(prefix + "-" + i);
            client.setSecret(SECRET);
            client.setPublicClient(false);
            client.setDirectAccessGrantsEnabled(!serviceAccount);
            client.setServiceAccountsEnabled(serviceAccount);
            try (Response response = realm.admin().clients().create(client)) {
                realm.cleanup().add(r -> r.clients().get(ApiUtil.getCreatedId(response)).remove());
            }
            clientIds.add(client.getClientId());
        }
        return clientIds;
    }

    private static UPAttribute adminAttribute(String name) {
        UPAttribute attribute = new UPAttribute(name);
        attribute.setPermissions(new UPAttributePermissions(Set.of("admin"), Set.of("admin")));
        return attribute;
    }

    /**
     * Starts all tasks at the same time and fails with every task failure.
     */
    private static void runConcurrently(List<Callable<Void>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Void>> futures = tasks.stream().map(task -> executor.submit(() -> {
                start.await();
                return task.call();
            })).collect(Collectors.toList());
            start.countDown();

            List<Throwable> failures = new ArrayList<>();
            for (Future<Void> future : futures) {
                try {
                    future.get(2, TimeUnit.MINUTES);
                } catch (Exception e) {
                    failures.add(e.getCause() != null ? e.getCause() : e);
                }
            }
            if (!failures.isEmpty()) {
                AssertionError error = new AssertionError(failures.size() + " of " + tasks.size() + " concurrent tasks failed");
                failures.forEach(error::addSuppressed);
                throw error;
            }
        } finally {
            executor.shutdownNow();
        }
    }

    public static class ConcurrencyUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("concurrency-user")
                    .password(PASSWORD)
                    .email("concurrency-user@localhost")
                    .name("Concurrent", "Login")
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
