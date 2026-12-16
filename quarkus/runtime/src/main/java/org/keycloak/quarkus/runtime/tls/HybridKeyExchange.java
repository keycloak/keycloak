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

package org.keycloak.quarkus.runtime.tls;

import java.nio.ByteBuffer;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;

import org.keycloak.common.Profile;

import io.vertx.core.net.PqcEnforcementPolicy;
import io.vertx.core.net.impl.SslEngineUtils;
import org.jboss.logging.Logger;

/**
 * Support for post-quantum hybrid key exchange in TLS, controlled by the {@link Profile.Feature#TLS_HYBRID_KEY_EXCHANGE} feature.
 * <p>
 * Both incoming and outgoing connections end up in JSSE, so they are all covered by the JVM-wide
 * {@value #NAMED_GROUPS_PROPERTY} property.
 * <p>
 * The key exchange groups are the ones Vert.x, and therefore Quarkus, defines for preferring hybrid key exchange.
 */
public final class HybridKeyExchange {

    private static final Logger logger = Logger.getLogger(HybridKeyExchange.class);

    /**
     * JVM-wide property defining the enabled TLS named groups in the order of preference.
     */
    public static final String NAMED_GROUPS_PROPERTY = "jdk.tls.namedGroups";

    private static final String DISABLED_ALGORITHMS_PROPERTY = "jdk.tls.disabledAlgorithms";
    private static final String CLIENT_PROTOCOLS_PROPERTY = "jdk.tls.client.protocols";
    private static final String TLS13 = "TLSv1.3";

    private static final int EXTENSION_SUPPORTED_GROUPS = 10;

    /**
     * The names of the groups by their identifiers used in the TLS protocol.
     * <p>
     * The identifiers are the values assigned in the IANA "TLS Supported Groups" registry, see
     * <a href="https://www.iana.org/assignments/tls-parameters/tls-parameters.xhtml#tls-parameters-8">TLS Parameters</a>.
     * The names are the ones the Java runtime uses for the groups, for example in the {@value #NAMED_GROUPS_PROPERTY} property.
     * Only the groups enabled by this feature or by default in the Java runtime are listed.
     */
    private static final Map<Integer, String> GROUP_NAMES = Map.ofEntries(
            Map.entry(0x0017, "secp256r1"), Map.entry(0x0018, "secp384r1"), Map.entry(0x0019, "secp521r1"),
            Map.entry(0x001d, "x25519"), Map.entry(0x001e, "x448"),
            Map.entry(0x0100, "ffdhe2048"), Map.entry(0x0101, "ffdhe3072"), Map.entry(0x0102, "ffdhe4096"),
            Map.entry(0x0103, "ffdhe6144"), Map.entry(0x0104, "ffdhe8192"),
            Map.entry(0x11eb, "SecP256r1MLKEM768"), Map.entry(0x11ec, "X25519MLKEM768"), Map.entry(0x11ed, "SecP384r1MLKEM1024"));

    private HybridKeyExchange() {
    }

    public static boolean isEnabled() {
        return Profile.isFeatureEnabled(Profile.Feature.TLS_HYBRID_KEY_EXCHANGE);
    }

    /**
     * @return the hybrid groups as defined by Vert.x
     */
    public static List<String> getHybridGroups() {
        return SslEngineUtils.resolveKeyExchangeGroups(null, PqcEnforcementPolicy.STRICT);
    }

    /**
     * @return the hybrid groups followed by the classical ones, in the order of preference, as Vert.x defaults to when
     * hybrid key exchange is preferred but not required
     */
    public static List<String> getGroups() {
        return SslEngineUtils.resolveKeyExchangeGroups(null, PqcEnforcementPolicy.CLIENT_NEGOTIATED);
    }

    /**
     * Makes the hybrid groups preferred by all TLS connections using JSSE. Has to be called before JSSE is initialized
     * as the named groups are read only once.
     */
    public static void configure() {
        if (isUserDefined()) {
            logger.infof("The '%s' system property is set to '%s'. It is used instead of the groups of the '%s' feature.",
                    NAMED_GROUPS_PROPERTY, System.getProperty(NAMED_GROUPS_PROPERTY), Profile.Feature.TLS_HYBRID_KEY_EXCHANGE.getKey());
            return;
        }
        System.setProperty(NAMED_GROUPS_PROPERTY, String.join(",", getGroups()));
    }

    /**
     * Verifies the TLS provider in use can offer at least one hybrid group. Has to be called after {@link #configure()}
     * and after the crypto provider is set, as it initializes JSSE.
     *
     * @throws IllegalStateException if no hybrid group is available
     */
    public static void verify() {
        // what the TLS provider is able to do, regardless of the protocols the clients use by default
        List<String> groups = getOfferedGroups(true);
        if (groups.stream().noneMatch(HybridKeyExchange::isHybridGroup)) {
            throw new IllegalStateException(
                    "The '%s' feature is enabled, but none of the hybrid TLS key exchange groups %s is available. Available groups: %s. Use a Java runtime supporting them, for example OpenJDK 25.0.5 or newer, and make sure they are not excluded by the '%s' system property or disabled by the '%s' security property."
                            .formatted(Profile.Feature.TLS_HYBRID_KEY_EXCHANGE.getKey(), getHybridGroups(), groups,
                                    NAMED_GROUPS_PROPERTY, DISABLED_ALGORITHMS_PROPERTY));
        }
        logger.infof("Hybrid key exchange is preferred for TLS connections. Enabled groups: %s", String.join(", ", groups));

        // what the clients offer by default, which differs if TLS 1.3 is disabled just for them
        List<String> clientGroups = getOfferedGroups(false);
        if (clientGroups.stream().noneMatch(HybridKeyExchange::isHybridGroup)) {
            logger.warnf("Hybrid key exchange of the '%s' feature is not available for outgoing TLS connections, as they do not offer the hybrid groups by default. Make sure TLS 1.3 is not disabled for them, for example by the '%s' system property. Groups offered: %s",
                    Profile.Feature.TLS_HYBRID_KEY_EXCHANGE.getKey(), CLIENT_PROTOCOLS_PROPERTY, clientGroups);
        }
    }

    /**
     * @param id the identifier of a group used in the TLS protocol
     * @return the name of the group, or the identifier in the hexadecimal format if the group is not known
     */
    public static String getGroupName(int id) {
        return GROUP_NAMES.getOrDefault(id, "0x%04x".formatted(id));
    }

    private static boolean isUserDefined() {
        String groups = System.getProperty(NAMED_GROUPS_PROPERTY);
        return groups != null && !groups.isBlank();
    }

    private static boolean isHybridGroup(String group) {
        return getHybridGroups().stream().anyMatch(group::equalsIgnoreCase);
    }

    /**
     * Determines the groups the TLS provider in use really offers to a peer. The provider can ignore some of the
     * configured groups, as it does not support them or they are disabled by its algorithm constraints, and it still
     * reports them in {@code SSLParameters.getNamedGroups()}. The groups are therefore read from the message a client
     * sends to start a handshake.
     *
     * @param tls13 if {@code true}, the protocols and cipher suites enabled for clients by default are not applied and TLS 1.3 is offered.
     * That shows what the provider is able to do, which is what matters for incoming connections as well.
     * @return the offered groups, in the order of preference
     */
    static List<String> getOfferedGroups(boolean tls13) {
        try {
            // Not using the default SSLContext to not initialize it before the system truststore is configured.
            // Unlike the generic context, the TLS 1.3 one does not apply the protocols configured for clients.
            SSLContext context = SSLContext.getInstance(tls13 ? TLS13 : "TLS");
            context.init(null, new TrustManager[0], null);
            SSLEngine engine = context.createSSLEngine();
            engine.setUseClientMode(true);
            if (tls13) {
                // the cipher suites configured for clients are not to be applied either
                engine.setEnabledProtocols(new String[] {TLS13});
                engine.setEnabledCipherSuites(Stream.of(engine.getSupportedCipherSuites())
                        .filter(HybridKeyExchange::isTls13CipherSuite).toArray(String[]::new));
            }
            ByteBuffer clientHello = ByteBuffer.allocate(engine.getSession().getPacketBufferSize());
            engine.beginHandshake();
            engine.wrap(ByteBuffer.allocate(0), clientHello);
            clientHello.flip();
            return readSupportedGroups(clientHello);
        } catch (NoSuchAlgorithmException | SSLException | IllegalArgumentException e) {
            // no handshake can be started, for example as the protocol is not supported or it is disabled
            return List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to determine the available TLS key exchange groups", e);
        }
    }

    /**
     * The names of the cipher suites of the older TLS versions include the key exchange and authentication algorithms.
     */
    public static boolean isTls13CipherSuite(String cipherSuite) {
        return !cipherSuite.contains("_WITH_") && !cipherSuite.endsWith("_SCSV");
    }

    /**
     * @return the content of the {@code supported_groups} extension of the given ClientHello message
     */
    private static List<String> readSupportedGroups(ByteBuffer clientHello) {
        skip(clientHello, 5 /* record header */ + 4 /* handshake header */ + 2 /* version */ + 32 /* random */);
        skip(clientHello, clientHello.get() & 0xff); // session id
        skip(clientHello, clientHello.getShort() & 0xffff); // cipher suites
        skip(clientHello, clientHello.get() & 0xff); // compression methods

        List<String> groups = new ArrayList<>();
        int extensionsEnd = (clientHello.getShort() & 0xffff) + clientHello.position();
        while (clientHello.position() < extensionsEnd) {
            int type = clientHello.getShort() & 0xffff;
            int end = (clientHello.getShort() & 0xffff) + clientHello.position();
            if (type == EXTENSION_SUPPORTED_GROUPS) {
                skip(clientHello, 2); // length of the list
                while (clientHello.position() < end) {
                    int group = clientHello.getShort() & 0xffff;
                    groups.add(getGroupName(group));
                }
            }
            clientHello.position(end);
        }
        return groups;
    }

    private static void skip(ByteBuffer buffer, int length) {
        buffer.position(buffer.position() + length);
    }
}
