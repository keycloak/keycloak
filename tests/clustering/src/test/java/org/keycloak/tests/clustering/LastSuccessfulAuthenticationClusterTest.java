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

package org.keycloak.tests.clustering;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.core.Response;

import org.keycloak.common.Profile;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.testframework.annotations.InjectLoadBalancer;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.clustering.LoadBalancer;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * First logins on every node register their per-client attributes in the shared user profile configuration
 * without losing a concurrent admin change made on another node.
 */
@KeycloakIntegrationTest(config = LastSuccessfulAuthenticationClusterTest.ServerConfig.class)
public class LastSuccessfulAuthenticationClusterTest {

    private static final int CLIENTS_PER_NODE = 4;
    private static final int ADMIN_UPDATES = 4;
    private static final String USERNAME = "cluster-login-user";
    private static final String PASSWORD = "password";
    private static final String SECRET = "secret";

    @InjectRealm
    ManagedRealm realm;

    @InjectLoadBalancer
    LoadBalancer loadBalancer;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    public void resetNode() {
        loadBalancer.node(0);
    }

    @Test
    public void firstLoginsOnAllNodesKeepConcurrentAdminChanges() throws Exception {
        loadBalancer.node(0);
        createUser();
        List<List<String>> clientsByNode = new ArrayList<>();
        for (int node = 0; node < loadBalancer.nodeCount(); node++) {
            List<String> clientIds = new ArrayList<>();
            for (int i = 0; i < CLIENTS_PER_NODE; i++) {
                clientIds.add(createClient("cluster-login-" + node + "-" + i));
            }
            clientsByNode.add(clientIds);
        }

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int node = 0; node < clientsByNode.size(); node++) {
            int target = node;
            clientsByNode.get(node).forEach(clientId -> tasks.add(() -> {
                passwordGrant(target, clientId);
                return null;
            }));
        }
        // Admin updates go through node 0 while the logins run on every node. A single task, as two admins
        // editing the configuration at once overwrite each other by design.
        tasks.add(() -> {
            for (int i = 0; i < ADMIN_UPDATES; i++) {
                UPConfig config = realm.admin().users().userProfile().getConfiguration();
                config.addOrReplaceAttribute(new UPAttribute(adminAttribute(i),
                        new UPAttributePermissions(Set.of("admin"), Set.of("admin"))));
                realm.admin().users().userProfile().update(config);
            }
            return null;
        });
        runConcurrently(tasks);

        // An admin update based on a configuration read before a registration committed removes that registration;
        // the next login for the client registers it again.
        for (int node = 0; node < clientsByNode.size(); node++) {
            for (String clientId : clientsByNode.get(node)) {
                passwordGrant(node, clientId);
            }
        }

        for (int node = 0; node < loadBalancer.nodeCount(); node++) {
            loadBalancer.node(node);
            UPConfig config = realm.admin().users().userProfile().getConfiguration();
            for (int i = 0; i < ADMIN_UPDATES; i++) {
                assertNotNull(config.getAttribute(adminAttribute(i)), "admin change kept, read from node " + node);
            }
            for (List<String> clientIds : clientsByNode) {
                for (String clientId : clientIds) {
                    assertNotNull(config.getAttribute("aud_usr_last-login_" + clientId),
                            "registered " + clientId + ", read from node " + node);
                }
            }
        }
    }

    private static String adminAttribute(int index) {
        return "cluster-admin-attribute-" + index;
    }

    private void passwordGrant(int node, String clientId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(loadBalancer.nodeUrls(node).getToken(realm.getName())))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=password&username=" + USERNAME + "&password=" + PASSWORD
                        + "&client_id=" + clientId + "&client_secret=" + SECRET))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), "node " + node + ": " + response.body());
    }

    private void createUser() {
        UserRepresentation user = new UserRepresentation();
        user.setUsername(USERNAME);
        user.setEmail(USERNAME + "@localhost");
        user.setFirstName("Cluster");
        user.setLastName("Login");
        user.setEmailVerified(true);
        user.setEnabled(true);
        CredentialRepresentation password = new CredentialRepresentation();
        password.setType(CredentialRepresentation.PASSWORD);
        password.setValue(PASSWORD);
        password.setTemporary(false);
        user.setCredentials(List.of(password));
        try (Response response = realm.admin().users().create(user)) {
            assertEquals(201, response.getStatus());
        }
    }

    private String createClient(String clientId) {
        ClientRepresentation client = new ClientRepresentation();
        client.setClientId(clientId);
        client.setSecret(SECRET);
        client.setPublicClient(false);
        client.setDirectAccessGrantsEnabled(true);
        try (Response response = realm.admin().clients().create(client)) {
            assertEquals(201, response.getStatus());
        }
        return clientId;
    }

    private static void runConcurrently(List<Callable<Void>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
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

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.USER_LAST_SUCCESSFUL_AUTHENTICATION);
        }
    }
}
