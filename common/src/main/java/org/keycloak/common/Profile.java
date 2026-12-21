/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.common;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.common.Profile.Feature.Type;
import org.keycloak.common.profile.ProfileConfigResolver;
import org.keycloak.common.profile.ProfileConfigResolver.FeatureConfig;
import org.keycloak.common.profile.ProfileException;
import org.keycloak.common.util.KerberosJdkProvider;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class Profile {

    private static final String FEATURES_ENABLED = "{0} features enabled: {1}";

    private static volatile Map<String, TreeSet<Feature>> FEATURES;
    
    public static enum Enablement {
        VERSIONED,
        UNVERSIONED,
        DEFAULT
    }

    public enum Feature {
        AUTHORIZATION("Authorization Service", Type.DEFAULT),

        AUTHZEN("OpenID AuthZen Authorization", Type.EXPERIMENTAL),

        ACCOUNT_API("Account Management REST API", Type.DEFAULT),

        ACCOUNT_V4("Account Console version 4", Type.DEFAULT, 4, Feature.ACCOUNT_API),

        ADMIN_FINE_GRAINED_AUTHZ("Fine-Grained Admin Permissions", Type.DEPRECATED, 1),

        ADMIN_FINE_GRAINED_AUTHZ_V2("Fine-Grained Admin Permissions version 2", Type.DEFAULT, 2, Feature.AUTHORIZATION),

        ADMIN_API("Admin API", Type.DEFAULT),

        CLIENT_ADMIN_API_V2("Client Admin API v2", Type.PREVIEW, 2, Feature.ADMIN_API),

        ADMIN_V3("New Admin Console version 3", Type.DEFAULT, 3, Feature.ADMIN_API),

        LOGIN_V3("Login Theme version 3", Type.DEFAULT, 3, FeatureUpdatePolicy.ROLLING_NO_UPGRADE),

        QUICK_THEME("WYSIWYG theme configuration tool", Type.EXPERIMENTAL, 1),

        DOCKER("Docker Registry protocol", Type.DISABLED_BY_DEFAULT),

        IMPERSONATION("Ability for admins to impersonate users", Type.DEFAULT),

        SCRIPTS("Write custom authenticators using JavaScript", Type.PREVIEW),

        PARAMETERIZED_SCOPES("Parameterized OAuth 2.0 client scopes", Type.PREVIEW),

        TOKEN_EXCHANGE_STANDARD_V2("Standard Token Exchange version 2", Type.DEFAULT, 2),
        TOKEN_EXCHANGE_DELEGATION("Token Exchange Delegation", Type.PREVIEW, Feature.PARAMETERIZED_SCOPES, Feature.TOKEN_EXCHANGE_STANDARD_V2),

        JWT_AUTHORIZATION_GRANT("JWT Profile for Oauth 2.0 Authorization Grant", Type.DEFAULT),

        WEB_AUTHN("W3C Web Authentication (WebAuthn)", Type.DEFAULT),
        WEBAUTHN_ML_DSA("WebAuthn ML-DSA signature algorithms", Type.EXPERIMENTAL, Feature.WEB_AUTHN),

        CLIENT_POLICIES("Client configuration policies", Type.DEFAULT),

        CIBA("OpenID Connect Client Initiated Backchannel Authentication (CIBA)", Type.DEFAULT),

        PAR("OAuth 2.0 Pushed Authorization Requests (PAR)", Type.DEFAULT),

        CLIENT_SECRET_ROTATION("Client Secret Rotation", Type.DEFAULT),

        STEP_UP_AUTHENTICATION("Step-up Authentication", Type.DEFAULT),
        STEP_UP_AUTHENTICATION_SAML("Step-up Authentication Saml", Type.DEFAULT, Feature.STEP_UP_AUTHENTICATION),

        CLIENT_AUTH_FEDERATED("Authenticates client based on assertions issued by identity provider", Type.DEFAULT),
        CLIENT_AUTH_ABCA("Attestation-Based Client Authentication", Type.EXPERIMENTAL),

        SPIFFE("SPIFFE trust relationship provider", Type.PREVIEW),

        KUBERNETES_SERVICE_ACCOUNTS("Kubernetes service accounts trust relationship provider", Type.DEFAULT),

        OAUTH_ML_DSA("ML-DSA support for OAuth 2.0 and OpenID Connect", Type.EXPERIMENTAL),

        // Check if kerberos is available in underlying JVM and auto-detect if feature should be enabled or disabled by default based on that
        KERBEROS("Kerberos", Type.DEFAULT, 1, () -> KerberosJdkProvider.getProvider().isKerberosAvailable()),

        RECOVERY_CODES("Recovery codes", Type.DEFAULT),

        UPDATE_EMAIL("Update Email Action", Type.DEFAULT),

        FIPS("FIPS 140-2 mode", Type.DISABLED_BY_DEFAULT),

        DPOP("OAuth 2.0 Demonstrating Proof-of-Possession at the Application Layer", Type.DEFAULT),

        DEVICE_FLOW("OAuth 2.0 Device Authorization Grant", Type.DEFAULT),

        TRANSIENT_USERS("Transient users for brokering", Type.EXPERIMENTAL),

        LOGIN_FAILURES_V2("Persistent login failures", Type.DEFAULT, 2, FeatureUpdatePolicy.SHUTDOWN),

        STATELESS("Stateless (stores authentication sessions, action tokens and login failure data in the database, allowing multiple clusters to be connected with just the database)", Type.DISABLED_BY_DEFAULT, FeatureUpdatePolicy.SHUTDOWN),

        CLUSTERLESS("Store all session data, work cache and login failure data in an external Infinispan cluster.", Type.EXPERIMENTAL, FeatureUpdatePolicy.SHUTDOWN),

        CLIENT_TYPES("Client Types", Type.EXPERIMENTAL),

        HOSTNAME_V2("Hostname Options V2", Type.DEFAULT, 2),

        PERSISTENT_USER_SESSIONS("Persistent online user sessions across restarts and upgrades", Type.DEFAULT, FeatureUpdatePolicy.SHUTDOWN),

        OID4VC_VCI("Support for the OID4VCI protocol as part of OID4VC.", Type.PREVIEW),
        OID4VC_VCI_PREAUTH_CODE("Support for credential offers with `pre-authorized_code` grant.", Type.EXPERIMENTAL, OID4VC_VCI),
        OID4VC_VCI_REST_CREDENTIAL_OFFER("Support for the REST endpoint to create credential offers.", Type.EXPERIMENTAL, OID4VC_VCI),
        OID4VC_MDOC("Support for OID4VC `mso_mdoc` credential type.", Type.EXPERIMENTAL), // Dependent on either VCI or VP, does nothing if neither is active
        OID4VC_VP("Support for the OID4VP protocol as part of OID4VC.", Type.EXPERIMENTAL),

        OPENTELEMETRY("OpenTelemetry support", Type.DEFAULT),
        OPENTELEMETRY_LOGS("OpenTelemetry Logs support", Type.PREVIEW, OPENTELEMETRY),
        OPENTELEMETRY_METRICS("Micrometer to OpenTelemetry bridge support for metrics", Type.EXPERIMENTAL, OPENTELEMETRY),

        DECLARATIVE_UI("declarative ui spi", Type.EXPERIMENTAL),

        ORGANIZATION("Organization support within realms", Type.DEFAULT),

        PASSKEYS("Passkeys", Type.DEFAULT, Feature.WEB_AUTHN),

        USER_EVENT_METRICS("Collect metrics based on user events", Type.DEFAULT),
        LDAP_METRICS("Collect metrics based on LDAP interactions", Type.EXPERIMENTAL),

        IPA_TUURA_FEDERATION("IPA-Tuura user federation provider", Type.EXPERIMENTAL),

        LOGOUT_ALL_SESSIONS_V1("Logout all sessions logs out only regular sessions", Type.DEPRECATED, 1),

        ROLLING_UPDATES_V1("Rolling Updates", Type.DEPRECATED, 1),
        ROLLING_UPDATES_V2("Rolling Updates for patch releases", Type.DEFAULT, 2),

        WORKFLOWS("Workflows", Type.DEFAULT),

        LOG_MDC("Mapped Diagnostic Context (MDC) information in logs", Type.DEFAULT),

        DB_TIDB("TiDB database type", Type.EXPERIMENTAL),

        SSF("Shared Signals Framework", Type.EXPERIMENTAL),

        HTTP_CLIENT("Apache-based outbound HTTP client", Type.DEFAULT, 1),
        HTTP_CLIENT_V2("Vert.x-based outbound HTTP client", Type.EXPERIMENTAL, 2),

        HTTP_OPTIMIZED_SERIALIZERS("Optimized JSON serializers for better performance of the HTTP layer", Type.PREVIEW),

        OPENAPI("OpenAPI specification served at runtime", Type.EXPERIMENTAL, CLIENT_ADMIN_API_V2),

        CIMD("OAuth Client ID Metadata Document", Type.EXPERIMENTAL),

        IDENTITY_ASSERTION_JWT("Identity Assertion JWT", Type.EXPERIMENTAL),

        /**
         * @see <a href="https://github.com/keycloak/keycloak/issues/37967">Deprecate for removal the Instagram social broker</a>.
         */
        @Deprecated
        INSTAGRAM_BROKER("Instagram Identity Broker", Type.DEPRECATED, 1),


        SCIM_API("Exposes a SCIM API for managing realm resources on a per-realm basis", Type.DEFAULT),

        RESOURCE_INDICATORS("Resource Indicators for OAuth 2.0", Type.EXPERIMENTAL),

        TLS_HYBRID_KEY_EXCHANGE("Post-quantum hybrid key exchange for TLS connections", Type.EXPERIMENTAL),

        IDENTITY_BROKERING_API_V1("Identity Brokering API V1", Type.DEFAULT, 1, true, null, null),
        IDENTITY_BROKERING_API_V2("Identity Brokering API V2", Type.DISABLED_BY_DEFAULT, 2);

        private final Type type;
        private final String label;
        private final String unversionedKey;
        private final String key;
        private final BooleanSupplier isAvailable;
        private final FeatureUpdatePolicy updatePolicy;
        private final Set<Feature> dependencies;
        private final boolean deprecated;
        private final int version;

        Feature(String label, Type type, Feature... dependencies) {
            this(label, type, 1, type == Type.DEPRECATED, null, null, dependencies);
        }

        Feature(String label, Type type, FeatureUpdatePolicy updatePolicy, Feature... dependencies) {
            this(label, type, 1, type == Type.DEPRECATED, null, updatePolicy, dependencies);
        }

        Feature(String label, Type type, int version, FeatureUpdatePolicy updatePolicy, Feature... dependencies) {
            this(label, type, version, type == Type.DEPRECATED, null, updatePolicy, dependencies);
        }

        Feature(String label, Type type, int version, Feature... dependencies) {
            this(label, type, version, type == Type.DEPRECATED, null, null, dependencies);
        }

        Feature(String label, Type type, int version, BooleanSupplier isAvailable, Feature... dependencies) {
            this(label, type, version, type == Type.DEPRECATED, isAvailable, null, dependencies);
        }

        Feature(String label, Type type, int version, boolean deprecated, BooleanSupplier isAvailable, FeatureUpdatePolicy updatePolicy, Feature... dependencies) {
            this.label = label;
            this.type = type;
            this.version = version;
            this.deprecated = type == Type.DEPRECATED || deprecated;
            this.isAvailable = isAvailable;
            this.updatePolicy = updatePolicy == null ? FeatureUpdatePolicy.ROLLING : updatePolicy;
            this.key = name().toLowerCase().replaceAll("_", "-");
            if (this.name().endsWith("_V" + version)) {
                unversionedKey = key.substring(0, key.length() - (String.valueOf(version).length() + 2));
            } else {
                this.unversionedKey = key;
                if (this.version > 1) {
                    throw new IllegalStateException("It is expected that the enum name ends with the version");
                }
            }
            this.dependencies = Arrays.stream(dependencies).collect(Collectors.toSet());
        }

        /**
         * Get the key that uniquely identifies this feature
         * <p>
         * {@link #getVersionedKey()} should instead be shown to users where possible.
         */
        public String getKey() {
            return key;
        }

        /**
         * Return the key without any versioning.  All features of the same type
         * will share this key.
         */
        public String getUnversionedKey() {
            return unversionedKey;
        }

        /**
         * Return the key in the form key:v{version}
         */
        public String getVersionedKey() {
            return getUnversionedKey() + ":v" + version;
        }

        public String getLabel() {
            return label;
        }

        public Type getType() {
            return type;
        }

        public Set<Feature> getDependencies() {
            return dependencies;
        }

        public int getVersion() {
            return version;
        }

        public boolean isDeprecated() {
            return deprecated;
        }

        public boolean isAvailable() {
            return isAvailable == null || isAvailable.getAsBoolean();
        }

        public FeatureUpdatePolicy getUpdatePolicy() {
            return updatePolicy;
        }

        public enum Type {
            // in priority order

            /**
             * Fully supported and enabled by default.
             */
            DEFAULT("Default"),

            /**
             * Fully supported and disabled by default.
             */
            DISABLED_BY_DEFAULT("Disabled by default"),

            /**
             * Fully supported and will be removed in a future major release.
             */
            DEPRECATED("Deprecated"),

            /**
             * Not supported for production yet and not enabled by default.
             * Usually with documentation and feature complete. Soon to be graduated to supported.
             */
            PREVIEW("Preview"),

            /**
             * Preview features, which are not automatically enabled even with enabled preview profile (Needs to be enabled explicitly).
             * This is no longer used and not explained in the current docs.
             *
             * @deprecated forRemoval, since 26.5
             */
            PREVIEW_DISABLED_BY_DEFAULT("Preview disabled by default"),

            EXPERIMENTAL("Experimental");

            private final String label;

            Type(String label) {
                this.label = label;
            }

            public String getLabel() {
                return label;
            }
        }
    }

    private static final Set<String> ESSENTIAL_FEATURES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    Feature.HOSTNAME_V2.getUnversionedKey(),
                    Feature.LOGIN_FAILURES_V2.getUnversionedKey(),
                    Feature.LOGIN_V3.getUnversionedKey(),
                    Feature.ROLLING_UPDATES_V2.getUnversionedKey())));

    private static final Map<String, String> REMOVED_FEATURES = Map.of(
            "multi-site", "Feature 'multi-site' has been removed. Use Multi-Cluster v2 (--features=clusterless) instead. See the migration guide at https://www.keycloak.org/high-availability/multi-cluster-v2-migrate-from-v1-to-v2"
    );

    public static Map<String, String> getRemovedFeatures() {
        return REMOVED_FEATURES;
    }

    private static final Logger logger = Logger.getLogger(Profile.class);

    private static volatile Profile CURRENT;

    private final ProfileName profileName;

    private final Map<Feature, Boolean> features;
    private final Map<Feature, Enablement> enablements;

    public static Profile defaults() {
        return configure();
    }

    public static Profile configure(ProfileConfigResolver... resolvers) {
        ProfileName profile = Arrays.stream(resolvers).map(ProfileConfigResolver::getProfileName).filter(Objects::nonNull).findFirst().orElse(ProfileName.DEFAULT);

        Map<Feature, Boolean> features = new LinkedHashMap<>();

        Map<Feature, Enablement> enablements = new LinkedHashMap<Profile.Feature, Enablement>();

        for (String removedKey : REMOVED_FEATURES.keySet()) {
            ProfileConfigResolver.FeatureConfig removedConfig = getFeatureConfig(removedKey, resolvers);
            if (removedConfig == FeatureConfig.ENABLED) {
                throw new ProfileException(REMOVED_FEATURES.get(removedKey));
            }
        }

        for (Map.Entry<String, TreeSet<Feature>> entry : getOrderedFeatures().entrySet()) {

            // first check by unversioned key - if enabled, choose the highest priority feature
            String unversionedFeature = entry.getKey();
            ProfileConfigResolver.FeatureConfig unversionedConfig = getFeatureConfig(unversionedFeature, resolvers);
            Feature enabledFeature = null;
            if (unversionedConfig == FeatureConfig.ENABLED) {
                enabledFeature = entry.getValue().iterator().next();
                if (!enabledFeature.isAvailable()) {
                    throw new ProfileException(String.format("Feature %s cannot be enabled as it is not available.", unversionedFeature));
                }
            } else if (unversionedConfig == FeatureConfig.DISABLED && ESSENTIAL_FEATURES.contains(unversionedFeature)) {
                throw new ProfileException(String.format("Feature %s cannot be disabled.", unversionedFeature));
            }

            // now check each feature version to ensure consistency and select any features enabled by default
            boolean isExplicitlyEnabledFeature = false;
            for (Feature f : entry.getValue()) {
                ProfileConfigResolver.FeatureConfig configuration = getFeatureConfig(f.getVersionedKey(), resolvers);

                if (configuration != FeatureConfig.UNCONFIGURED && unversionedConfig != FeatureConfig.UNCONFIGURED) {
                    throw new ProfileException("Versioned feature " + f.getVersionedKey() + " is not expected as " + unversionedFeature + " is already " + unversionedConfig.name().toLowerCase());
                }

                switch (configuration) {
                case ENABLED:
                    if (isExplicitlyEnabledFeature) {
                        throw new ProfileException(
                                String.format("Multiple versions of the same feature %s, %s should not be enabled.",
                                        enabledFeature.getVersionedKey(), f.getVersionedKey()));
                    }
                    // even if something else was enabled by default, explicitly enabling a lower priority feature takes precedence
                    if (!f.isAvailable()) {
                        throw new ProfileException(String.format("Feature %s cannot be enabled as it is not available.", f.getVersionedKey()));
                    }
                    enabledFeature = f;
                    isExplicitlyEnabledFeature = true;
                    break;
                case DISABLED:
                    throw new ProfileException("Feature " + f.getVersionedKey() + " should not be disabled using a versioned key.");
                default:
                    if (unversionedConfig == FeatureConfig.UNCONFIGURED && enabledFeature == null
                            && isEnabledByDefault(profile, f) && f.isAvailable()) {
                        enabledFeature = f;
                    }
                    break;
                }
            }
            if (enabledFeature != null) {
                enablements.put(enabledFeature, isExplicitlyEnabledFeature ? Enablement.VERSIONED
                        : unversionedConfig == FeatureConfig.ENABLED ? Enablement.UNVERSIONED : Enablement.DEFAULT);
            }
            for (Feature f : entry.getValue()) {
                features.put(f, f == enabledFeature);
            }
        }

        verifyConfig(features);

        return init(profile, features, enablements);
    }

    private static boolean isEnabledByDefault(ProfileName profile, Feature f) {
        switch (f.getType()) {
        case DEFAULT:
            return true;
        case PREVIEW:
            return profile.equals(ProfileName.PREVIEW);
        default:
            return false;
        }
    }

    private static ProfileConfigResolver.FeatureConfig getFeatureConfig(String feature,
            ProfileConfigResolver... resolvers) {
        ProfileConfigResolver.FeatureConfig configuration = Arrays.stream(resolvers).map(r -> r.getFeatureConfig(feature))
                .filter(r -> !r.equals(ProfileConfigResolver.FeatureConfig.UNCONFIGURED))
                .findFirst()
                .orElse(ProfileConfigResolver.FeatureConfig.UNCONFIGURED);
        return configuration;
    }

    /**
     * Compute a map of unversioned feature keys to ordered sets (highest first) of features.  The priority order for features is:
     * <p>
     * <ul>
     * <li>The highest default supported version
     * <li>The highest non-default supported version
     * <li>The highest deprecated version
     * <li>The highest preview version
     * <li>The highest experimental version
     * <ul>
     * <p>
     * Note the {@link Type} enum is ordered based upon priority.
     */
    private static Map<String, TreeSet<Feature>> getOrderedFeatures() {
        if (FEATURES == null) {
            // "natural" ordering low to high between two features (type has precedence and then reversed version is used)
            Comparator<Feature> comparator = Comparator.comparing(Feature::getType).thenComparing(Comparator.comparingInt(Feature::getVersion).reversed());
            // aggregate the features by unversioned key
            HashMap<String, TreeSet<Feature>> features = new HashMap<>();
            Stream.of(Feature.values()).forEach(f -> features.compute(f.getUnversionedKey(), (k, v) -> {
                if (v == null) {
                    v = new TreeSet<>(comparator);
                }
                v.add(f);
                return v;
            }));
            FEATURES = features;
        }
        return FEATURES;
    }

    public static Set<String> getAllUnversionedFeatureNames() {
        return Collections.unmodifiableSet(getOrderedFeatures().keySet());
    }

    public static Set<String> getDisableableUnversionedFeatureNames() {
        return getOrderedFeatures().keySet().stream().filter(f -> !ESSENTIAL_FEATURES.contains(f)).collect(Collectors.toSet());
    }

    /**
     * Get all of the feature versions for the given feature. They will be ordered by priority.
     * <p>
     * If the feature does not exist an empty collection will be returned.
     */
    public static Set<Feature> getFeatureVersions(String feature) {
        TreeSet<Feature> versions = getOrderedFeatures().get(feature);
        if (versions == null) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(versions);
    }

    public static Profile init(ProfileName profileName, Map<Feature, Boolean> features) {
        return init(profileName, features, Collections.emptyMap());
    }

    public static Profile init(ProfileName profileName, Map<Feature, Boolean> features, Map<Feature, Enablement> enablements) {
        CURRENT = new Profile(profileName, features, enablements);
        return CURRENT;
    }

    private Profile(ProfileName profileName, Map<Feature, Boolean> features, Map<Feature, Enablement> enablements) {
        this.profileName = profileName;
        this.features = Collections.unmodifiableMap(features);
        this.enablements = Collections.unmodifiableMap(enablements);
    }

    public static Profile getInstance() {
        return CURRENT;
    }

    public static void reset() {
        CURRENT = null;
    }

    public static boolean isFeatureEnabled(Feature feature) {
        return getInstance().features.get(feature);
    }

    public static boolean isAnyVersionOfFeatureEnabled(Feature feature) {
        return isFeatureEnabled(feature) ||
                getInstance().getEnabledFeatures()
                .stream()
                .anyMatch(f -> Objects.equals(f.getUnversionedKey(), feature.getUnversionedKey()));
    }

    public ProfileName getName() {
        return profileName;
    }

    public Set<Feature> getAllFeatures() {
        return features.keySet();
    }

    public Set<Feature> getDisabledFeatures() {
        return features.entrySet().stream().filter(e -> !e.getValue()).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    public Set<Feature> getEnabledFeatures() {
        return features.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    /**
     * @return all features of type "preview" or "preview_disabled_by_default"
     */
    public Set<Feature> getPreviewFeatures() {
        return Stream.concat(getFeatures(Feature.Type.PREVIEW).stream(), getFeatures(Feature.Type.PREVIEW_DISABLED_BY_DEFAULT).stream())
                .collect(Collectors.toSet());
    }

    public Set<Feature> getExperimentalFeatures() {
        return getFeatures(Feature.Type.EXPERIMENTAL);
    }

    public Set<Feature> getDeprecatedFeatures() {
        return features.keySet().stream().filter(Feature::isDeprecated).collect(Collectors.toSet());
    }

    public Set<Feature> getFeatures(Feature.Type type) {
        return features.keySet().stream().filter(f -> f.getType().equals(type)).collect(Collectors.toSet());
    }

    public Map<Feature, Boolean> getFeatures() {
        return features;
    }

    public enum ProfileName {
        DEFAULT,
        PREVIEW
    }

    private static void verifyConfig(Map<Feature, Boolean> features) {
        for (Map.Entry<Feature, Boolean> entry : features.entrySet()) {
            Feature f = entry.getKey();
            if (entry.getValue() && f.getDependencies() != null) {
                for (Feature d : f.getDependencies()) {
                    if (!features.get(d)) {
                        throw new ProfileException("Feature " + f.getKey() + " depends on disabled feature " + d.getKey());
                    }
                }
            }
        }
    }

    public void logUnsupportedFeatures() {
        logUnsupportedFeatures(Feature.Type.PREVIEW, getPreviewFeatures(), Logger.Level.INFO);
        logUnsupportedFeatures(Feature.Type.EXPERIMENTAL, getExperimentalFeatures(), Logger.Level.WARN);
        Set<Feature> deprecatedFeatures = getDeprecatedFeatures();
        logUnsupportedFeatures(Feature.Type.DEPRECATED, deprecatedFeatures, Logger.Level.WARN,
                feature -> Enablement.VERSIONED.equals(enablements.get(feature)), FEATURES_ENABLED);
        logUnsupportedFeatures(Feature.Type.DEPRECATED, deprecatedFeatures, Logger.Level.WARN,
                feature -> !Enablement.VERSIONED.equals(enablements.get(feature)),
                "Deprecated features {1} enabled by default. Check the upgrading guide for steps to use later versions if available.");
    }

    private void logUnsupportedFeatures(Feature.Type type, Set<Feature> checkedFeatures, Logger.Level level) {
        logUnsupportedFeatures(type, checkedFeatures, level, ignored -> true, FEATURES_ENABLED);
    }

    private void logUnsupportedFeatures(Feature.Type type, Set<Feature> checkedFeatures, Logger.Level level, Predicate<Feature> predicate, String message) {
        String enabledFeaturesOfType = checkedFeatures.stream()
                .filter(e -> Boolean.TRUE.equals(features.get(e)) && predicate.test(e))
                .map(e -> e.getVersionedKey()).sorted().collect(Collectors.joining(", "));

        if (!enabledFeaturesOfType.isEmpty()) {
            logger.logv(level, message, type.getLabel(), enabledFeaturesOfType);
        }
    }

    public enum FeatureUpdatePolicy {
        // Always allow a rolling update when the Feature is enabled/disabled
        ROLLING,
        // Allow rolling update, but not when going from V1 to V2 or V2 to V1
        ROLLING_NO_UPGRADE,
        // Always require a cluster shutdown when the Feature is enabled/disabled
        SHUTDOWN;
    }

    public Map<Feature, Enablement> getEnablements() {
        return enablements;
    }
}
