/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.keys.loader;

import java.util.Collections;

import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.JavaAlgorithm;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.PublicKeysWrapper;
import org.keycloak.keys.PublicKeyLoader;

import org.jboss.logging.Logger;

/**
 *
 * @author hmlnarik
 */
public class HardcodedPublicKeyLoader implements PublicKeyLoader {

    private static final Logger logger = Logger.getLogger(HardcodedPublicKeyLoader.class);

    private final String algorithm;
    private final KeyWrapper keyWrapper;

    public HardcodedPublicKeyLoader(String kid, String encodedKey, String algorithm) {
        this.algorithm = algorithm;
        // Decode before the loader enters the shared key-storage reload task.
        if (encodedKey == null || encodedKey.trim().isEmpty()) {
            keyWrapper = null;
        } else if (!isSupportedAlgorithm()) {
            logger.warnf("Unrecognized or invalid algorithm %s for hardcoded public key", algorithm);
            keyWrapper = null;
        } else {
            KeyWrapper kw = new KeyWrapper();
            kw.setKid(kid);
            kw.setUse(KeyUse.SIG);
            if (JavaAlgorithm.isRSAJavaAlgorithm(algorithm)) {
                kw.setType(KeyType.RSA);
                kw.setPublicKey(PemUtils.decodePublicKey(encodedKey, KeyType.RSA));
            } else if (JavaAlgorithm.isECJavaAlgorithm(algorithm)) {
                kw.setType(KeyType.EC);
                kw.setPublicKey(PemUtils.decodePublicKey(encodedKey, KeyType.EC));
            } else {
                kw.setType(KeyType.OKP);
                kw.setPublicKey(PemUtils.decodePublicKey(encodedKey, Algorithm.EdDSA));
                kw.setCurve(kw.getPublicKey().getAlgorithm());
            }
            keyWrapper = kw;
        }
    }

    @Override
    public PublicKeysWrapper loadKeys() throws Exception {
        return keyWrapper == null
                ? PublicKeysWrapper.EMPTY
                : new PublicKeysWrapper(Collections.singletonList(keyWrapper));
    }

    public boolean isSupportedAlgorithm() {
        if (algorithm == null) {
            return false;
        }

        try {
            return JavaAlgorithm.isRSAJavaAlgorithm(algorithm)
                    || JavaAlgorithm.isECJavaAlgorithm(algorithm)
                    || JavaAlgorithm.isEddsaJavaAlgorithm(algorithm);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
