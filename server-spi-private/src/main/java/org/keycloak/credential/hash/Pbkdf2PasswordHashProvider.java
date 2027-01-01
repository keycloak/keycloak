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

package org.keycloak.credential.hash;

import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.PaddingUtils;
import org.keycloak.models.PasswordPolicy;
import org.keycloak.models.credential.PasswordCredentialModel;

import org.jboss.logging.Logger;

/**
 * Implementation PBKDF2 password hash algorithm.
 *
 * @author <a href="mailto:me@tsudot.com">Kunal Kerkar</a>
 */
public class Pbkdf2PasswordHashProvider implements PasswordHashProvider {

    private static final Logger logger = Logger.getLogger(Pbkdf2PasswordHashProvider.class);

    /**
     * Upper bounds for the iterations and the derived key size (in bits) of a stored credential. A credential is only
     * verified when it is within these bounds or within the values configured for the provider, as they determine the
     * CPU time spent on a single verification.
     */
    public static final int MAX_ITERATIONS = 10_000_000;
    public static final int MAX_DERIVED_KEY_SIZE = 1024;

    private final String providerId;

    private final String pbkdf2Algorithm;
    private final int defaultIterations;

    private final int maxPaddingLength;
    private final int derivedKeySize;
    public static final int DEFAULT_DERIVED_KEY_SIZE = 512;

    public Pbkdf2PasswordHashProvider(String providerId, String pbkdf2Algorithm, int defaultIterations, int minPbkdf2PasswordLengthForPadding) {
        this(providerId, pbkdf2Algorithm, defaultIterations, minPbkdf2PasswordLengthForPadding, DEFAULT_DERIVED_KEY_SIZE);
    }
    public Pbkdf2PasswordHashProvider(String providerId, String pbkdf2Algorithm, int defaultIterations, int maxPaddingLength, int derivedKeySize) {
        this.providerId = providerId;
        this.pbkdf2Algorithm = pbkdf2Algorithm;
        this.defaultIterations = defaultIterations;
        this.maxPaddingLength = maxPaddingLength;
        this.derivedKeySize = derivedKeySize;
    }

    @Override
    public boolean policyCheck(PasswordPolicy policy, PasswordCredentialModel credential) {
        int policyHashIterations = policy != null ? policy.getHashIterations() : -1;
        if (policyHashIterations == -1) {
            policyHashIterations = defaultIterations;
        }

        return credential.getPasswordCredentialData().getHashIterations() == policyHashIterations
                && providerId.equals(credential.getPasswordCredentialData().getAlgorithm())
                && derivedKeySize == keySize(credential);
    }

    @Override
    public PasswordCredentialModel encodedCredential(String rawPassword, int iterations) {
        if (iterations == -1) {
            iterations = defaultIterations;
        }

        byte[] salt = getSalt();
        String encodedPassword = encodedCredential(rawPassword, iterations, salt, derivedKeySize);

        return PasswordCredentialModel.createFromValues(providerId, salt, iterations, encodedPassword);
    }

    @Override
    public boolean verify(String rawPassword, PasswordCredentialModel credential) {
        int iterations = credential.getPasswordCredentialData().getHashIterations();
        int keySize = keySize(credential);

        // The stored iterations and the length of the stored hash determine the CPU time, so they are checked before they are used
        if (!isWithinLimit("number of iterations", iterations, Math.max(defaultIterations, MAX_ITERATIONS)) ||
                !isWithinLimit("key size", keySize, Math.max(derivedKeySize, MAX_DERIVED_KEY_SIZE))) {
            return false;
        }

        return encodedCredential(rawPassword, iterations, credential.getPasswordSecretData().getSalt(), keySize).equals(credential.getPasswordSecretData().getValue());
    }

    private boolean isWithinLimit(String name, int value, int limit) {
        if (value < 1 || value > limit) {
            logger.warnf("Stored %s credential has an unsupported %s (maximum is %d), password not verified", providerId, name, limit);
            return false;
        }
        return true;
    }

    private int keySize(PasswordCredentialModel credential) {
        try {
            byte[] bytes = Base64.getMimeDecoder().decode(credential.getPasswordSecretData().getValue());
            return bytes.length * 8;
        } catch (IllegalArgumentException e) {
            throw new RuntimeException("Credential could not be decoded", e);
        }
    }

    public void close() {
    }

    private String encodedCredential(String rawPassword, int iterations, byte[] salt, int derivedKeySize) {
        String rawPasswordWithPadding = PaddingUtils.padding(rawPassword, maxPaddingLength);
        KeySpec spec = new PBEKeySpec(rawPasswordWithPadding.toCharArray(), salt, iterations, derivedKeySize);

        try {
            byte[] key = getSecretKeyFactory().generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(key);
        } catch (InvalidKeySpecException e) {
            throw new RuntimeException("Credential could not be encoded", e);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private byte[] getSalt() {
        byte[] buffer = new byte[16];
        SecureRandom secureRandom = new SecureRandom();
        secureRandom.nextBytes(buffer);
        return buffer;
    }

    private SecretKeyFactory getSecretKeyFactory() {
        try {
            return CryptoIntegration.getProvider().getSecretKeyFact(pbkdf2Algorithm);
            
        } catch (NoSuchAlgorithmException | NoSuchProviderException e) {
            throw new RuntimeException("PBKDF2 algorithm not found", e);
        }
    }

    public String getPbkdf2Algorithm() {
        return pbkdf2Algorithm;
    }
}
