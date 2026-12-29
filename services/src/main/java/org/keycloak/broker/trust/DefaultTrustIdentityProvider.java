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

package org.keycloak.broker.trust;

import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.stream.Stream;

import org.keycloak.broker.provider.TrustMaterialIdentityProvider;
import org.keycloak.broker.provider.TrustMaterialRequest;
import org.keycloak.broker.provider.X509TrustMaterial;
import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.keys.PublicKeyLoader;
import org.keycloak.keys.PublicKeyStorageProvider;
import org.keycloak.keys.PublicKeyStorageUtils;
import org.keycloak.keys.loader.HardcodedPublicKeyLoader;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.utils.JWKSServerUtils;
import org.keycloak.util.Strings;
import org.keycloak.utils.StringUtil;

public class DefaultTrustIdentityProvider implements TrustMaterialIdentityProvider<DefaultTrustIdentityProviderConfig> {

    private final KeycloakSession session;
    private final DefaultTrustIdentityProviderConfig config;

    public DefaultTrustIdentityProvider(KeycloakSession session, DefaultTrustIdentityProviderConfig config) {
        this.session = session;
        this.config = config;
    }

    @Override
    public DefaultTrustIdentityProviderConfig getConfig() {
        return config;
    }

    @Override
    public Stream<JWK> resolveKeys(TrustMaterialRequest request) {
        if (config.isUseX509()
                || Strings.isEmpty(config.getTrustedJwks()) && Strings.isEmpty(config.getTrustedJwksUrl())) {
            return Stream.empty();
        }
        PublicKeyLoader loader = getPublicKeyLoader(request);
        PublicKeyStorageProvider keyStorage = session.getProvider(PublicKeyStorageProvider.class);
        String modelKey = PublicKeyStorageUtils.getIdpModelCacheKey(session.getContext().getRealm().getId(), config.getInternalId());
        if (loader instanceof HardcodedPublicKeyLoader hardcodedLoader) {
            if (!hardcodedLoader.isSupportedAlgorithm()) {
                return Stream.empty();
            }
            return TrustKeyUtil.filterKeys(keyStorage.getKeys(modelKey, hardcodedLoader).stream()
                    .map(KeyWrapper::cloneKey)
                    .map(key -> {
                        if (!Strings.isEmpty(request.getKid())) {
                            key.setKid(request.getKid());
                        }
                        key.setAlgorithm(request.getAlgorithm());
                        return key;
                    }).map(JWKSServerUtils::toJwk), request);
        }
        Stream<KeyWrapper> keys = Strings.isEmpty(request.getKid())
                ? keyStorage.getKeys(modelKey, loader).stream()
                : Stream.of(keyStorage.getPublicKey(modelKey, request.getKid(), request.getAlgorithm(), loader))
                .filter(Objects::nonNull);

        return TrustKeyUtil.filterKeys(keys.map(JWKSServerUtils::toJwk), request);
    }

    @Override
    public Stream<X509TrustMaterial> resolveX509Trust(TrustMaterialRequest request) {
        if (!config.isUseX509() || Strings.isEmpty(config.getTrustedCertificates())) {
            return Stream.empty();
        }

        X509Certificate[] certificates = PemUtils.decodeCertificates(config.getTrustedCertificates());
        return Stream.of(new X509TrustMaterial(
                new LinkedHashSet<>(Arrays.asList(certificates)),
                config.getRequiredExtendedKeyUsages()));
    }

    @Override
    public boolean reloadKeys() {
        if (!config.isEnabled() || !config.isUseJwksUrl()
                || StringUtil.isBlank(config.getTrustedJwksUrl())) {
            return false;
        }

        PublicKeyStorageProvider keyStorage = session.getProvider(PublicKeyStorageProvider.class);
        String modelKey = PublicKeyStorageUtils.getIdpModelCacheKey(session.getContext().getRealm().getId(), config.getInternalId());
        return keyStorage.reloadKeys(modelKey, new DefaultTrustMaterialPublicKeyLoader(session, config));
    }

    @Override
    public void close() {
    }

    private PublicKeyLoader getPublicKeyLoader(TrustMaterialRequest request) {
        if (!config.isUseJwksUrl() && StringUtil.isNotBlank(config.getTrustedJwks())
                && !config.getTrustedJwks().trim().startsWith("{")) {
            String kid = config.getTrustedJwksKeyId();
            return new HardcodedPublicKeyLoader(
                    StringUtil.isNotBlank(kid) ? kid.trim() : null,
                    config.getTrustedJwks(),
                    request.getAlgorithm());
        }

        return new DefaultTrustMaterialPublicKeyLoader(session, config);
    }
}
