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

package org.keycloak.crypto;

import org.keycloak.Config;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.utils.FeatureHelper;

public interface MLDSAEnvironmentDependentProviderFactory extends EnvironmentDependentProviderFactory {

    String getId();

    @Override
    default boolean isSupported(Config.Scope config) {
        return FeatureHelper.isMlDsaOAuthEnabled() && isAlgorithmSupported(getId());
    }

    static boolean isAlgorithmSupported(String algorithm) {
        try {
            CryptoIntegration.getProvider().getKeyPairGen(algorithm);
            CryptoIntegration.getProvider().getKeyFactory(algorithm);
            CryptoIntegration.getProvider().getSignature(algorithm);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
