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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.KeycloakRunner;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.StopServer.Mode;
import org.keycloak.it.junit5.extension.WithEnvVars;

import io.quarkus.test.junit.main.Launch;
import io.quarkus.test.junit.main.LaunchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIf;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks the key exchange groups accepted by the HTTPS listener and the management interface.
 * <p>
 * The client offers a single group in each handshake, so the handshake succeeds only if the server has that group enabled.
 */
@DistributionTest(stopServer = Mode.MANUAL,
        enableTls = true,
        defaultOptions = {"--db=dev-file", "--health-enabled=true"})
@RawDistOnly(reason = "We do not test TLS in containers")
public class TlsHybridKeyExchangeDistTest {

    private static final String FEATURE = "--features=tls-hybrid-key-exchange";
    private static final String HYBRID_GROUP = "X25519MLKEM768";

    /**
     * The groups the feature enables.
     */
    private static final List<String> FEATURE_GROUPS = List.of(HYBRID_GROUP, "SecP256r1MLKEM768", "SecP384r1MLKEM1024",
            "x25519", "secp256r1", "x448", "secp384r1", "secp521r1");

    /**
     * Enabled by default in the Java runtime, but not by the feature.
     */
    private static final List<String> JDK_ONLY_GROUPS = List.of("ffdhe2048", "ffdhe3072");

    /**
     * Enabled by the feature, but not by default in the Java runtime.
     */
    private static final List<String> FEATURE_ONLY_GROUPS = List.of("SecP256r1MLKEM768", "SecP384r1MLKEM1024");

    private static final int[] PORTS = {8443, 9000};

    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @Launch({"start-dev", FEATURE})
    void featureGroupsEnabled(LaunchResult result) {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertMessage("Hybrid key exchange is preferred for TLS connections. Enabled groups: " + String.join(", ", FEATURE_GROUPS));
        cliResult.assertStartedDevMode();

        for (int port : PORTS) {
            assertAccepted(port, FEATURE_GROUPS);
            assertRefused(port, JDK_ONLY_GROUPS);
        }
    }

    /**
     * Makes sure the groups are changed by the feature, and the assertions of the other tests can therefore fail.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @Launch({"start-dev"})
    void defaultGroupsWhenFeatureDisabled(LaunchResult result) {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertStartedDevMode();

        for (int port : PORTS) {
            assertAccepted(port, JDK_ONLY_GROUPS);
            assertRefused(port, FEATURE_ONLY_GROUPS);
        }
    }

    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @WithEnvVars({"JAVA_OPTS_APPEND", "-Djdk.tls.namedGroups=secp256r1," + HYBRID_GROUP})
    @Launch({"start-dev", FEATURE})
    void userDefinedGroupsUsed(LaunchResult result) {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertMessage("Hybrid key exchange is preferred for TLS connections. Enabled groups: secp256r1, " + HYBRID_GROUP);
        cliResult.assertStartedDevMode();

        for (int port : PORTS) {
            assertAccepted(port, List.of("secp256r1", HYBRID_GROUP));
            assertRefused(port, List.of("x25519", "SecP256r1MLKEM768", "ffdhe2048"));
        }
    }

    /**
     * Disabling TLS 1.3 for the clients does not affect the incoming connections, so the server has to start.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @WithEnvVars({"JAVA_OPTS_APPEND", "-Djdk.tls.client.protocols=TLSv1.2"})
    @Launch({"start-dev", FEATURE})
    void warnsWhenTls13DisabledForOutgoingConnections(LaunchResult result) {
        assertAvailableForIncomingConnectionsOnly((CLIResult) result);
    }

    /**
     * The same as above, with TLS 1.3 disabled for the clients by not allowing any of its cipher suites.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @WithEnvVars({"JAVA_OPTS_APPEND", "-Djdk.tls.client.cipherSuites=TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"})
    @Launch({"start-dev", FEATURE})
    void warnsWhenTls13CipherSuitesDisabledForOutgoingConnections(LaunchResult result) {
        assertAvailableForIncomingConnectionsOnly((CLIResult) result);
    }

    private static void assertAvailableForIncomingConnectionsOnly(CLIResult cliResult) {
        cliResult.assertMessage("Hybrid key exchange is preferred for TLS connections. Enabled groups: " + String.join(", ", FEATURE_GROUPS));
        cliResult.assertMessage("Hybrid key exchange of the 'tls-hybrid-key-exchange' feature is not available for outgoing TLS connections");
        cliResult.assertStartedDevMode();

        for (int port : PORTS) {
            assertAccepted(port, FEATURE_GROUPS);
        }
    }

    /**
     * The Java runtime keeps reporting the groups disabled by its algorithm constraints as enabled.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    void failsWhenHybridGroupsDisabled(KeycloakRunner runner) throws Exception {
        Path securityProperties = Files.createTempFile("kc-disabled-hybrid", ".properties");
        try {
            Files.writeString(securityProperties, "jdk.tls.disabledAlgorithms=" + Security.getProperty("jdk.tls.disabledAlgorithms")
                    + ", X25519MLKEM768, SecP256r1MLKEM768, SecP384r1MLKEM1024\n");
            runner.setEnvVar("JAVA_OPTS_APPEND", "-Djava.security.properties=" + securityProperties.toUri());

            CLIResult cliResult = runner.run("start-dev", FEATURE);

            cliResult.assertError("The 'tls-hybrid-key-exchange' feature is enabled, but none of the hybrid TLS key exchange groups");
            cliResult.assertError("Available groups: [x25519, secp256r1, x448, secp384r1, secp521r1]");
        } finally {
            Files.deleteIfExists(securityProperties);
        }
    }

    @Test
    @DisabledIf("isHybridKeyExchangeSupported")
    @Launch({"start-dev", FEATURE})
    void failsWhenHybridKeyExchangeNotSupported(LaunchResult result) {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertError("The 'tls-hybrid-key-exchange' feature is enabled, but none of the hybrid TLS key exchange groups");
    }

    private static void assertAccepted(int port, List<String> groups) {
        for (String group : groups) {
            assertDoesNotThrow(() -> handshake(port, group), "The '" + group + "' group was refused on port " + port);
        }
    }

    private static void assertRefused(int port, List<String> groups) {
        for (String group : groups) {
            assertThrows(SSLException.class, () -> handshake(port, group), "The '" + group + "' group was accepted on port " + port);
        }
    }

    static boolean isHybridKeyExchangeSupported() {
        try {
            String[] groups = SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups();
            return groups != null && Arrays.asList(groups).contains(HYBRID_GROUP);
        } catch (Exception e) {
            return false;
        }
    }

    private static void handshake(int port, String group) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new TrustAllManager()}, new SecureRandom());

        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", port)) {
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setProtocols(new String[] {"TLSv1.3"});
            parameters.setNamedGroups(new String[] {group});
            socket.setSSLParameters(parameters);

            socket.startHandshake();

            assertEquals("TLSv1.3", socket.getSession().getProtocol());
        }
    }

    private static class TrustAllManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
