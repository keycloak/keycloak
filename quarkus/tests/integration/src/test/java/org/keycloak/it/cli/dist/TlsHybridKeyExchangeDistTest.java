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

import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.StopServer.Mode;
import org.keycloak.it.junit5.extension.WithEnvVars;

import io.quarkus.test.junit.main.Launch;
import io.quarkus.test.junit.main.LaunchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DistributionTest(stopServer = Mode.MANUAL,
        enableTls = true,
        defaultOptions = {"--db=dev-file", "--health-enabled=true", "--features=tls-hybrid-key-exchange"})
@RawDistOnly(reason = "We do not test TLS in containers")
public class TlsHybridKeyExchangeDistTest {

    private static final String HYBRID_GROUP = "X25519MLKEM768";
    private static final String CLASSICAL_GROUP = "x25519";

    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @Launch({"start-dev"})
    void hybridKeyExchangePreferred(LaunchResult result) throws Exception {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertMessage("Hybrid key exchange is preferred for TLS connections. Enabled groups: " + HYBRID_GROUP);
        cliResult.assertStartedDevMode();

        for (int port : new int[] {8443, 9000}) {
            // the handshake can succeed only if the server accepts the single group offered by the client
            assertHandshake(port, HYBRID_GROUP);
            // not enabled by default in the Java runtime, unlike X25519MLKEM768
            assertHandshake(port, "SecP256r1MLKEM768");
            assertHandshake(port, CLASSICAL_GROUP);
        }
    }

    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    @WithEnvVars({"JAVA_OPTS_APPEND", "-Djdk.tls.namedGroups=secp256r1," + HYBRID_GROUP})
    @Launch({"start-dev"})
    void userDefinedGroupsUsed(LaunchResult result) throws Exception {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertMessage("Hybrid key exchange is preferred for TLS connections. Enabled groups: secp256r1, " + HYBRID_GROUP);
        cliResult.assertStartedDevMode();

        for (int port : new int[] {8443, 9000}) {
            assertHandshake(port, HYBRID_GROUP);
            assertHandshake(port, "secp256r1");
            assertThrows(SSLException.class, () -> assertHandshake(port, CLASSICAL_GROUP));
        }
    }

    @Test
    @DisabledIf("isHybridKeyExchangeSupported")
    @Launch({"start-dev"})
    void failsWhenHybridKeyExchangeNotSupported(LaunchResult result) {
        CLIResult cliResult = (CLIResult) result;
        cliResult.assertError("The 'tls-hybrid-key-exchange' feature is enabled, but none of the hybrid TLS key exchange groups");
    }

    static boolean isHybridKeyExchangeSupported() {
        try {
            SSLParameters parameters = SSLContext.getDefault().getDefaultSSLParameters();
            // SSLParameters.getNamedGroups() is available since Java 20
            String[] groups = (String[]) SSLParameters.class.getMethod("getNamedGroups").invoke(parameters);
            return groups != null && Arrays.asList(groups).contains(HYBRID_GROUP);
        } catch (Exception e) {
            return false;
        }
    }

    private static void assertHandshake(int port, String group) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new TrustAllManager()}, new SecureRandom());

        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", port)) {
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setProtocols(new String[] {"TLSv1.3"});
            SSLParameters.class.getMethod("setNamedGroups", String[].class).invoke(parameters, (Object) new String[] {group});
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
