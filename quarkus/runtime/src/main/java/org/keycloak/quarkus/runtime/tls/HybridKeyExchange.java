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

import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;

import org.keycloak.common.Profile;

import io.vertx.core.net.PqcEnforcementPolicy;
import io.vertx.core.net.impl.SslEngineUtils;
import org.jboss.logging.Logger;

/**
 * Support for post-quantum hybrid key exchange in TLS, controlled by the {@link Profile.Feature#TLS_HYBRID_KEY_EXCHANGE} feature.
 * <p>
 * The key exchange groups are the ones Vert.x, and therefore Quarkus, uses for the {@value #PQC_ENFORCEMENT_POLICY} policy,
 * so incoming and outgoing connections use the same groups.
 * <p>
 * Outgoing connections all end up in JSSE, so they are covered by the JVM-wide {@value #NAMED_GROUPS_PROPERTY} property.
 * Incoming connections are configured via the Quarkus TLS registry, see {@link #PQC_ENFORCEMENT_POLICY} and {@link #getEnabledGroups()}.
 */
public final class HybridKeyExchange {

    private static final Logger logger = Logger.getLogger(HybridKeyExchange.class);

    /**
     * JVM-wide property defining the enabled TLS named groups in the order of preference.
     */
    public static final String NAMED_GROUPS_PROPERTY = "jdk.tls.namedGroups";

    /**
     * Quarkus TLS registry policy for incoming connections. Hybrid groups are preferred, but clients not supporting
     * them can still connect using a classical key exchange.
     */
    public static final String PQC_ENFORCEMENT_POLICY = "client-negotiated";

    private static volatile List<String> enabledGroups;

    private HybridKeyExchange() {
    }

    public static boolean isEnabled() {
        return Profile.isFeatureEnabled(Profile.Feature.TLS_HYBRID_KEY_EXCHANGE);
    }

    /**
     * @return the hybrid groups as defined by Vert.x
     */
    public static List<String> getHybridGroups() {
        return SslEngineUtils.getPqCompliantGroups();
    }

    /**
     * @return the hybrid groups followed by the classical ones, in the order of preference, as Vert.x defaults to for
     * the {@value #PQC_ENFORCEMENT_POLICY} policy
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
     * Verifies the TLS provider in use offers at least one hybrid group. Has to be called after {@link #configure()}
     * and after the crypto provider is set, as it initializes JSSE.
     *
     * @throws IllegalStateException if no hybrid group is available
     */
    public static void verify() {
        List<String> groups = getEffectiveDefaultGroups();
        if (groups.stream().noneMatch(HybridKeyExchange::isHybridGroup)) {
            throw new IllegalStateException(
                    "The '%s' feature is enabled, but none of the hybrid TLS key exchange groups %s is available. %s. Use a Java runtime supporting them, for example OpenJDK 25.0.5 or newer, and make sure they are not excluded by the '%s' system property. The feature is not supported in FIPS mode."
                            .formatted(Profile.Feature.TLS_HYBRID_KEY_EXCHANGE.getKey(), getHybridGroups(),
                                    groups.isEmpty() ? "The available groups cannot be determined" : "Available groups: " + groups,
                                    NAMED_GROUPS_PROPERTY));
        }
        setEnabledGroups(groups);
        logger.infof("Hybrid key exchange is preferred for TLS connections. Enabled groups: %s", String.join(", ", groups));
    }

    /**
     * @return the comma-separated named groups enabled for TLS connections, or {@code null} if not verified yet
     */
    public static String getEnabledGroups() {
        List<String> groups = enabledGroups;
        return groups == null ? null : String.join(",", groups);
    }

    /**
     * Set by {@link #verify()}. Public only for testing purposes.
     */
    public static void setEnabledGroups(List<String> groups) {
        enabledGroups = groups == null ? null : List.copyOf(groups);
    }

    private static boolean isUserDefined() {
        String groups = System.getProperty(NAMED_GROUPS_PROPERTY);
        return groups != null && !groups.isBlank();
    }

    private static boolean isHybridGroup(String group) {
        return getHybridGroups().stream().anyMatch(group::equalsIgnoreCase);
    }

    /**
     * @return the named groups enabled by default in the TLS provider in use, or an empty list if they cannot be determined
     */
    private static List<String> getEffectiveDefaultGroups() {
        try {
            // Not using the default SSLContext to not initialize it before the system truststore is configured
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[0], null);
            // SSLParameters.getNamedGroups() is available since Java 20
            String[] groups = (String[]) SSLParameters.class.getMethod("getNamedGroups").invoke(context.getDefaultSSLParameters());
            return groups == null ? List.of() : List.of(groups);
        } catch (NoSuchMethodException e) {
            return List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to determine the available TLS key exchange groups", e);
        }
    }
}
