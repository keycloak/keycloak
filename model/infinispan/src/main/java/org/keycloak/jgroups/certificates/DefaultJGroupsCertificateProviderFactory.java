/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.jgroups.certificates;

import java.io.File;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.keycloak.Config;
import org.keycloak.config.CachingOptions;
import org.keycloak.config.Option;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.Provider;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.spi.infinispan.JGroupsCertificateProvider;
import org.keycloak.spi.infinispan.JGroupsCertificateProviderFactory;
import org.keycloak.storage.configuration.ServerConfigStorageProvider;

/**
 * The default implementation for {@link JGroupsCertificateProvider}.
 * <p>
 * This implementation will return different implementation based on the current configuration.
 *
 * @see DatabaseJGroupsCertificateProvider
 * @see FileJGroupsCertificateProvider
 */
public class DefaultJGroupsCertificateProviderFactory implements JGroupsCertificateProviderFactory {

    public static final String PROVIDER_ID = "default";

    // for metadata compatibility
    public static final String ENABLED = "enabled";

    // config
    public static final String ACTIVATED = "activated";
    private static final String ROTATION = "rotation";
    private static final String ALGORITHM = "algorithm";
    private static final String KEY_SIZE = "keySize";
    private static final String CURVE = "curve";
    private static final String KEYSTORE_PATH = "keystoreFile";
    private static final String KEYSTORE_PASSWORD = "keystorePassword";
    private static final String TRUSTSTORE_PATH = "truststoreFile";
    private static final String TRUSTSTORE_PASSWORD = "truststorePassword";

    // shared state
    private volatile JGroupsCertificateProvider provider;
    private volatile Config.Scope configuration;

    @Override
    public JGroupsCertificateProvider create(KeycloakSession session) {
        if (provider == null) {
            postInit(session.getKeycloakSessionFactory());
        }
        return provider;
    }

    @Override
    public void init(Config.Scope config) {
        this.configuration = config;
    }

    @Override
    public synchronized void postInit(KeycloakSessionFactory factory) {
        if (provider != null) {
            return;
        }
        provider = createProvider(factory);
    }

    @Override
    public void close() {
        if (provider != null) {
            provider.close();
        }
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<Class<? extends Provider>> dependsOn() {
        return Set.of(ServerConfigStorageProvider.class);
    }

    private JGroupsCertificateProvider createProvider(KeycloakSessionFactory factory) {
        if (!configuration.getBoolean(ACTIVATED, Boolean.FALSE)) {
            return JGroupsCertificateProvider.DISABLED;
        }
        if (isKeystoreOrTruststoreConfigured()) {
            return FileJGroupsCertificateProvider.create(
                  requireConfigurationAndFile(KEYSTORE_PATH, CachingOptions.CACHE_EMBEDDED_MTLS_KEYSTORE),
                  requireConfiguration(KEYSTORE_PASSWORD, CachingOptions.CACHE_EMBEDDED_MTLS_KEYSTORE_PASSWORD),
                  requireConfigurationAndFile(TRUSTSTORE_PATH, CachingOptions.CACHE_EMBEDDED_MTLS_TRUSTSTORE),
                  requireConfiguration(TRUSTSTORE_PASSWORD, CachingOptions.CACHE_EMBEDDED_MTLS_TRUSTSTORE_PASSWORD)
            );
        }
        return DatabaseJGroupsCertificateProvider.create(factory, Duration.ofDays(requireRotationInDays()), keySpec());
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                    .name(ALGORITHM)
                    .type("string")
                    .helpText("The key algorithm of the automatically generated certificate. Use the same value on all nodes. A stored certificate with a different algorithm is regenerated on startup. Supported values: RSA, ECDSA.")
                    .options("RSA", "ECDSA")
                    .defaultValue("RSA")
                    .add()
                .property()
                    .name(KEY_SIZE)
                    .type("int")
                    .helpText("The RSA key size in bits of the automatically generated certificate, between 2048 and 16384. Use the same value on all nodes. A stored certificate with a different key size is regenerated on startup. Ignored if the algorithm is not RSA.")
                    .defaultValue(KeySpec.Rsa.DEFAULT_KEY_SIZE)
                    .add()
                .property()
                    .name(CURVE)
                    .type("string")
                    .helpText("The named curve of the automatically generated ECDSA certificate. Use the same value on all nodes. A stored certificate with a different curve is regenerated on startup. Ignored if the algorithm is not ECDSA.")
                    .options("secp256r1", "secp384r1", "secp521r1")
                    .defaultValue(KeySpec.Ecdsa.DEFAULT_CURVE)
                    .add()
                .build();
    }

    private KeySpec keySpec() {
        try {
            return KeySpec.of(configuration.get(ALGORITHM, "RSA"), configuration.getInt(KEY_SIZE), configuration.get(CURVE));
        } catch (IllegalArgumentException e) {
            throw new RuntimeException("Invalid certificate key configuration: " + e.getMessage(), e);
        }
    }

    private boolean isKeystoreOrTruststoreConfigured() {
        return configuration.get(KEYSTORE_PATH) != null || configuration.get(TRUSTSTORE_PATH) != null;
    }

    private long requireRotationInDays() {
        var value = configuration.getLong(ROTATION);
        if (value == null) {
            throw new RuntimeException("Property '%s' required but not specified.".formatted(CachingOptions.CACHE_EMBEDDED_MTLS_ROTATION.getKey()));
        }
        return value;
    }

    private String requireConfigurationAndFile(String key, Option<?> option) {
        var value = requireConfiguration(key, option);
        if (!new File(value).exists()) {
            throw new RuntimeException("Property '%s' file '%s' does not exist.".formatted(key, value));
        }
        return value;
    }

    private String requireConfiguration(String key, Option<?> option) {
        var value = configuration.get(key);
        if (value == null) {
            throw new RuntimeException("Property '%s' required but not specified".formatted(option.getKey()));
        }
        return value;
    }

}
