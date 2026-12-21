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
package org.keycloak.it.cli.dist;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.keycloak.it.cli.dist.FakeTlsServer.Handshake;
import org.keycloak.it.cli.dist.FakeTlsServer.Preamble;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.KeycloakRunner;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.StopServer.Mode;
import org.keycloak.it.junit5.extension.WithEnvVars;
import org.keycloak.it.utils.KeycloakDistribution;
import org.keycloak.it.utils.RawKeycloakDistribution;

import io.quarkus.test.junit.main.Launch;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Makes the server connect to a {@link FakeTlsServer} using the clients it has for outgoing TLS connections, and checks
 * each of them prefers the hybrid key exchange groups.
 */
@DistributionTest(stopServer = Mode.MANUAL)
@RawDistOnly(reason = "The server needs to connect to the test")
@EnabledIf("org.keycloak.it.cli.dist.TlsHybridKeyExchangeDistTest#isHybridKeyExchangeSupported")
@WithEnvVars({"KC_BOOTSTRAP_ADMIN_USERNAME", TlsHybridKeyExchangeOutgoingDistTest.ADMIN, "KC_BOOTSTRAP_ADMIN_PASSWORD", TlsHybridKeyExchangeOutgoingDistTest.ADMIN})
public class TlsHybridKeyExchangeOutgoingDistTest {

    static final String ADMIN = "admin";

    private static final String FEATURE = "--features=tls-hybrid-key-exchange";
    private static final String SERVER_URL = "http://localhost:8080";
    private static final String ADMIN_URL = SERVER_URL + "/admin/realms/master";

    /**
     * The groups the feature enables, in the order of preference.
     */
    private static final List<String> FEATURE_GROUPS = List.of("X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024",
            "x25519", "secp256r1", "x448", "secp384r1", "secp521r1");

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    // includes the time needed to build and start the server
    private static final Duration STARTUP_TIMEOUT = Duration.ofMinutes(3);

    // ---- connections made by a running server ----

    @Test
    @Launch({"start-dev", FEATURE})
    void httpClient() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            importIdentityProviderConfig(server);
            assertHybridPreferred(server.awaitHandshake(CONNECT_TIMEOUT));
        }
    }

    @Test
    @Launch({"start-dev", FEATURE + ",http-client:v2"})
    void httpClientV2() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            importIdentityProviderConfig(server);
            assertHybridPreferred(server.awaitHandshake(CONNECT_TIMEOUT));
        }
    }

    @Test
    @Launch({"start-dev", FEATURE})
    void smtp() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            // the test email is sent to the user making the request
            String adminId = admin().get(ADMIN_URL + "/users?username=" + ADMIN).jsonPath().getString("[0].id");
            admin().body(Map.of("username", ADMIN, "email", "admin@localhost")).put(ADMIN_URL + "/users/" + adminId).then().statusCode(204);

            admin().body(Map.of("host", server.getHost(), "port", String.valueOf(server.getPort()), "ssl", "true", "from", "keycloak@localhost"))
                    .post(ADMIN_URL + "/testSMTPConnection");
            assertHybridPreferred(server.awaitHandshake(CONNECT_TIMEOUT));
        }
    }

    @Test
    @Launch({"start-dev", FEATURE})
    void ldap() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            admin().body(Map.of("action", "testConnection", "connectionUrl", "ldaps://" + server.getHost() + ":" + server.getPort(),
                            "useTruststoreSpi", "always", "authType", "none", "connectionTimeout", "5000"))
                    .post(ADMIN_URL + "/testLDAPConnection");
            assertHybridPreferred(server.awaitHandshake(CONNECT_TIMEOUT));
        }
    }

    @Test
    @Launch({"start-dev", FEATURE})
    void ldapStartTls() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer(Preamble.LDAP_STARTTLS)) {
            admin().body(Map.of("action", "testConnection", "connectionUrl", "ldap://" + server.getHost() + ":" + server.getPort(),
                            "useTruststoreSpi", "always", "authType", "none", "connectionTimeout", "5000", "startTls", "true"))
                    .post(ADMIN_URL + "/testLDAPConnection");
            assertHybridPreferred(server.awaitHandshake(CONNECT_TIMEOUT));
        }
    }

    /**
     * Makes sure the assertions can fail, as the Java runtime can prefer a hybrid group by default.
     */
    @Test
    @Launch({"start-dev"})
    void featureDisabled() throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            importIdentityProviderConfig(server);
            Handshake handshake = server.awaitHandshake(CONNECT_TIMEOUT);
            assertNotNull(handshake, "The server did not connect");
            assertNotEquals(FEATURE_GROUPS, handshake.offeredGroups());
        }
    }

    // ---- connections made when the server starts, which then fails as the peer is not a real one ----

    @Test
    void postgresql(KeycloakDistribution dist) throws Exception {
        assertHybridPreferredOnStartup(dist, Preamble.POSTGRESQL, "postgres", "postgresql");
    }

    @Test
    void mariadb(KeycloakDistribution dist) throws Exception {
        assertHybridPreferredOnStartup(dist, Preamble.MYSQL, "mariadb", "mariadb");
    }

    @Test
    void mysql(KeycloakDistribution dist) throws Exception {
        assertHybridPreferredOnStartup(dist, Preamble.MYSQL, "mysql", "mysql");
    }

    @Test
    void oracle(KeycloakRunner runner) throws Exception {
        // the driver is not part of the distribution
        RawKeycloakDistribution dist = runner.getDistribution(RawKeycloakDistribution.class);
        dist.copyProvider("com.oracle.database.jdbc", "ojdbc17");
        try (FakeTlsServer server = new FakeTlsServer()) {
            assertHybridPreferredOnStartup(dist, server, "start-dev", FEATURE, "--db=oracle",
                    "--db-url=jdbc:oracle:thin:@tcps://" + server.getHost() + ":" + server.getPort() + "/keycloak",
                    "--db-username=keycloak", "--db-password=keycloak", "--db-tls-mode=verify-server");
        }
    }

    @Test
    void openTelemetry(KeycloakDistribution dist) throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            dist.runKc("start-dev", FEATURE, "--tracing-enabled=true", "--tracing-endpoint=https://" + server.getHost() + ":" + server.getPort());

            // the exporter connects once there are spans to export
            Handshake handshake = null;
            long deadline = System.nanoTime() + STARTUP_TIMEOUT.toNanos();
            while (handshake == null && System.nanoTime() < deadline) {
                try {
                    given().get(SERVER_URL + "/realms/master");
                } catch (Exception ignored) {
                    // the server is not started yet
                }
                handshake = server.awaitHandshake(Duration.ofSeconds(2));
            }
            assertHybridPreferred(handshake);
        } finally {
            dist.stop();
        }
    }

    @Test
    void infinispanHotRod(KeycloakDistribution dist) throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            assertHybridPreferredOnStartup(dist, server, "start-dev", FEATURE + ",clusterless",
                    "--cache-remote-host=" + server.getHost(), "--cache-remote-port=" + server.getPort(),
                    "--cache-remote-username=keycloak", "--cache-remote-password=keycloak", "--cache-remote-tls-enabled=true");
        }
    }

    @Test
    void syslog(KeycloakDistribution dist) throws Exception {
        try (FakeTlsServer server = new FakeTlsServer()) {
            assertHybridPreferredOnStartup(dist, server, "start-dev", FEATURE, "--log=console,syslog",
                    "--log-syslog-endpoint=" + server.getHost() + ":" + server.getPort(), "--log-syslog-protocol=ssl-tcp");
        }
    }

    private static void assertHybridPreferredOnStartup(KeycloakDistribution dist, Preamble preamble, String vendor, String jdbcScheme) throws Exception {
        try (FakeTlsServer server = new FakeTlsServer(preamble)) {
            assertHybridPreferredOnStartup(dist, server, "start-dev", FEATURE, "--db=" + vendor,
                    "--db-url=jdbc:" + jdbcScheme + "://" + server.getHost() + ":" + server.getPort() + "/keycloak",
                    "--db-username=keycloak", "--db-password=keycloak", "--db-tls-mode=verify-server");
        }
    }

    private static void assertHybridPreferredOnStartup(KeycloakDistribution dist, FakeTlsServer server, String... arguments) throws Exception {
        try {
            dist.runKc(arguments);
            assertHybridPreferred(server.awaitHandshake(STARTUP_TIMEOUT));
        } finally {
            dist.stop();
        }
    }

    // ---- helpers ----

    private static void assertHybridPreferred(Handshake handshake) {
        assertNotNull(handshake, "The server did not connect");
        assertEquals(FEATURE_GROUPS, handshake.offeredGroups(), "Groups offered by the server");
        assertTrue(FakeTlsServer.HYBRID_GROUPS.contains(handshake.keyShares().get(0)), "The first key share is not for a hybrid group: " + handshake);
        assertTrue(FakeTlsServer.HYBRID_GROUPS.contains(handshake.negotiatedGroup()), "A hybrid group was not negotiated: " + handshake);
    }

    /**
     * Makes the server fetch the configuration of an identity provider from the given peer.
     */
    private static void importIdentityProviderConfig(FakeTlsServer server) {
        admin().body(Map.of("providerId", "oidc", "fromUrl", "https://" + server.getHost() + ":" + server.getPort() + "/.well-known/openid-configuration"))
                .post(ADMIN_URL + "/identity-provider/import-config");
    }

    private static RequestSpecification admin() {
        String token = given().formParam("grant_type", "password").formParam("client_id", "admin-cli")
                .formParam("username", ADMIN).formParam("password", ADMIN)
                .post(SERVER_URL + "/realms/master/protocol/openid-connect/token")
                .then().statusCode(200).extract().jsonPath().getString("access_token");
        return given().auth().oauth2(token).contentType(ContentType.JSON);
    }
}
