package org.keycloak.crypto.hash;

import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.credential.hash.PasswordHashProvider;
import org.keycloak.credential.hash.Salt;
import org.keycloak.models.PasswordPolicy;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.models.credential.dto.PasswordCredentialData;
import org.keycloak.models.credential.dto.PasswordSecretData;
import org.keycloak.tracing.TracingProviderUtil;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.jboss.logging.Logger;

import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.MEMORY_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.PARALLELISM_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.TYPE_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.VERSION_KEY;

public class Argon2PasswordHashProvider implements PasswordHashProvider {

    private static final Logger logger = Logger.getLogger(Argon2PasswordHashProvider.class);
    private final String version;
    private final String type;
    private final int hashLength;
    private final int memory;
    private final int iterations;
    private final int parallelism;
    private final Semaphore cpuCoreSemaphore;
    private final BlockChunkManager blockChunkManager;

    public Argon2PasswordHashProvider(String version, String type, int hashLength, int memory, int iterations, int parallelism, Semaphore cpuCoreSemaphore, BlockChunkManager blockChunkManager) {
        this.version = version;
        this.type = type;
        this.hashLength = hashLength;
        this.memory = memory;
        this.iterations = iterations;
        this.parallelism = parallelism;
        this.cpuCoreSemaphore = cpuCoreSemaphore;
        this.blockChunkManager = blockChunkManager;
    }

    @Override
    public boolean policyCheck(PasswordPolicy policy, PasswordCredentialModel credential) {
        PasswordCredentialData data = credential.getPasswordCredentialData();

        return expectedIterations(policy != null ? policy.getHashIterations() : -1) == data.getHashIterations() &&
                checkCredData(TYPE_KEY, type, data) &&
                checkCredData(VERSION_KEY, version, data) &&
                checkCredData(Argon2PasswordHashProviderFactory.HASH_LENGTH_KEY, hashLength, data) &&
                checkCredData(MEMORY_KEY, memory, data) &&
                checkCredData(PARALLELISM_KEY, parallelism, data);
    }

    /**
     * Password hashing iterations from the password policy are only used if they are 100 or less, otherwise the
     * provider's iterations are used. Larger values are most likely meant for PBKDF2 (default 210K), which is way too
     * large for Argon2.
     */
    @Override
    public PasswordCredentialModel encodedCredential(String rawPassword, int iterations) {
        if (iterations > 100) {
            logger.warn("Iterations for Argon should be less than 100, using default");
        }
        iterations = expectedIterations(iterations);

        byte[] salt = Salt.generateSalt();
        String encoded = encode(rawPassword, salt, version, type, hashLength, parallelism, memory, iterations);

        Map<String, List<String>> additionalParameters = new HashMap<>();
        additionalParameters.put(VERSION_KEY, Collections.singletonList(version));
        additionalParameters.put(TYPE_KEY, Collections.singletonList(type));
        additionalParameters.put(Argon2PasswordHashProviderFactory.HASH_LENGTH_KEY, Collections.singletonList(Integer.toString(hashLength)));
        additionalParameters.put(MEMORY_KEY, Collections.singletonList(Integer.toString(memory)));
        additionalParameters.put(PARALLELISM_KEY, Collections.singletonList(Integer.toString(parallelism)));

        return PasswordCredentialModel.createFromValues(Argon2PasswordHashProviderFactory.ID, salt, iterations, additionalParameters, encoded);
    }

    @Override
    public boolean verify(String rawPassword, PasswordCredentialModel credential) {
        PasswordCredentialData data = credential.getPasswordCredentialData();
        MultivaluedHashMap<String, String> parameters = data.getAdditionalParameters();
        PasswordSecretData secretData = credential.getPasswordSecretData();

        String version = parameters.getFirst(VERSION_KEY);
        String type = parameters.getFirst(TYPE_KEY);
        int hashLength = parseCredData(Argon2PasswordHashProviderFactory.HASH_LENGTH_KEY, data);
        int parallelism = parseCredData(PARALLELISM_KEY, data);
        int memory = parseCredData(MEMORY_KEY, data);
        int iterations = data.getHashIterations();

        // The stored parameters determine the memory and CPU time of the hash, so they are checked before they are used
        if (!Argon2Parameters.listVersions().contains(version) || !Argon2Parameters.listTypes().contains(type)) {
            logger.warn("Stored Argon2 credential has an unknown version or type, password not verified");
            return false;
        }
        if (!isWithinLimit(Argon2PasswordHashProviderFactory.HASH_LENGTH_KEY, hashLength, Math.max(this.hashLength, Argon2Parameters.MAX_HASH_LENGTH)) ||
                !isWithinLimit(PARALLELISM_KEY, parallelism, Math.max(this.parallelism, Argon2Parameters.MAX_PARALLELISM)) ||
                !isWithinLimit(MEMORY_KEY, memory, Math.max(this.memory, Argon2Parameters.MAX_MEMORY)) ||
                !isWithinLimit(Argon2PasswordHashProviderFactory.ITERATIONS_KEY, iterations, Math.max(this.iterations, Argon2Parameters.MAX_ITERATIONS))) {
            return false;
        }

        String encoded = encode(rawPassword, secretData.getSalt(), version, type, hashLength, parallelism, memory, iterations);
        return encoded.equals(secretData.getValue());
    }

    @Override
    public String credentialHashingStrength(PasswordCredentialModel credential) {
        MultivaluedHashMap<String, String> parameters = credential.getPasswordCredentialData().getAdditionalParameters();
        return String.format("Argon2%s-%s[m=%s,t=%d,p=%s]", parameters.getFirst(TYPE_KEY), parameters.getFirst(VERSION_KEY), parameters.getFirst(MEMORY_KEY), credential.getPasswordCredentialData().getHashIterations(), parameters.getFirst(PARALLELISM_KEY));
    }

    private String encode(String rawPassword, byte[] salt, String version, String type, int hashLength, int parallelism, int memory, int iterations) {
        var tracing = TracingProviderUtil.getTracingProvider();
        return tracing.trace(Argon2PasswordHashProvider.class, "encode", span -> {
            try {
                cpuCoreSemaphore.acquire();
                try (BlockChunkManager.LeasedBlockPool pool = blockChunkManager != null ? blockChunkManager.lease() : null) {
                    org.bouncycastle.crypto.params.Argon2Parameters.Builder builder = new org.bouncycastle.crypto.params.Argon2Parameters.Builder(Argon2Parameters.getTypeValue(type))
                            .withVersion(Argon2Parameters.getVersionValue(version))
                            .withSalt(salt)
                            .withParallelism(parallelism)
                            .withMemoryAsKB(memory)
                            .withIterations(iterations);
                    if (pool != null) {
                        builder.withBlockPool(pool);
                    }
                    org.bouncycastle.crypto.params.Argon2Parameters parameters = builder.build();

                    Argon2BytesGenerator generator = new Argon2BytesGenerator();
                    generator.init(parameters);

                    byte[] result = new byte[hashLength];
                    generator.generateBytes(rawPassword.toCharArray(), result);
                    return Base64.getEncoder().encodeToString(result);
                } finally {
                    cpuCoreSemaphore.release();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * The iterations that {@link #encodedCredential(String, int)} uses for the given password policy iterations.
     * {@link #policyCheck(PasswordPolicy, PasswordCredentialModel)} must use the same, otherwise a freshly created hash
     * is considered outdated and re-hashed after every successful login.
     */
    private int expectedIterations(int policyIterations) {
        return policyIterations == -1 || policyIterations > 100 ? this.iterations : policyIterations;
    }

    /**
     * @return the stored value of the parameter, or -1 if it is missing or not a number
     */
    private int parseCredData(String key, PasswordCredentialData data) {
        String s = data.getAdditionalParameters().getFirst(key);
        try {
            return s != null ? Integer.parseInt(s) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private boolean isWithinLimit(String key, int value, int limit) {
        if (value < 1 || value > limit) {
            logger.warnf("Stored Argon2 credential has a missing or unsupported %s (maximum is %d), password not verified", key, limit);
            return false;
        }
        return true;
    }

    private boolean checkCredData(String key, int expectedValue, PasswordCredentialData data) {
        String s = data.getAdditionalParameters().getFirst(key);
        Integer v = s != null ? Integer.parseInt(s) : null;
        return v != null && expectedValue == v;
    }

    private boolean checkCredData(String key, String expectedValue, PasswordCredentialData data) {
        String s = data.getAdditionalParameters().getFirst(key);
        return expectedValue.equals(s);
    }

    @Override
    public void close() {
    }
}
