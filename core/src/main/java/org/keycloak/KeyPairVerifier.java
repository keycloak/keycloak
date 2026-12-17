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

package org.keycloak;

import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;

import org.keycloak.common.VerificationException;
import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.AsymmetricSignatureSignerContext;
import org.keycloak.crypto.AsymmetricSignatureVerifierContext;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.jose.jws.JWSInput;

/**
 * @deprecated Do not use, will be removed in the future
 *
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@Deprecated(forRemoval = true)
public class KeyPairVerifier {

    public static void verify(String privateKeyPem, String publicKeyPem) throws VerificationException {
        PrivateKey privateKey;
        try {
            privateKey = PemUtils.decodePrivateKey(privateKeyPem);
        } catch (Exception e) {
            throw new VerificationException("Failed to decode private key", e);
        }

        PublicKey publicKey;
        try {
            publicKey = PemUtils.decodePublicKey(publicKeyPem);
        } catch (Exception e) {
            throw new VerificationException("Failed to decode public key", e);
        }

        try {
            KeyWrapper signingKey = KeyWrapper.create().algorithm(Algorithm.RS256).privateKey(privateKey).build();
            AsymmetricSignatureSignerContext signer = new AsymmetricSignatureSignerContext(signingKey);

            String jws = new JWSBuilder().content("content".getBytes(StandardCharsets.UTF_8)).sign(signer);

            KeyWrapper verifyKey = new KeyWrapper();
            verifyKey.setAlgorithm(Algorithm.RS256);
            verifyKey.setPublicKey(publicKey);
            AsymmetricSignatureVerifierContext verifier = new AsymmetricSignatureVerifierContext(verifyKey);

            JWSInput input = new JWSInput(jws);
            if (!verifier.verify(
                    input.getEncodedSignatureInput().getBytes(StandardCharsets.UTF_8), input.getSignature())) {
                throw new VerificationException("Keys don't match");
            }
        } catch (VerificationException e) {
            throw e;
        } catch (Exception e) {
            throw new VerificationException("Keys don't match");
        }
    }

}
