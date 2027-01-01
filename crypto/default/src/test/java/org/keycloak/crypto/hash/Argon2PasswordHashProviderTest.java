package org.keycloak.crypto.hash;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.keycloak.credential.hash.Salt;
import org.keycloak.models.credential.PasswordCredentialModel;

import org.junit.Test;

import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.HASH_LENGTH_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.MEMORY_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.PARALLELISM_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.TYPE_KEY;
import static org.keycloak.crypto.hash.Argon2PasswordHashProviderFactory.VERSION_KEY;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Argon2PasswordHashProviderTest {

    private static final String PASSWORD = "password";

    private final Argon2PasswordHashProvider defaultProvider = provider(Argon2Parameters.DEFAULT_HASH_LENGTH,
            Argon2Parameters.DEFAULT_MEMORY, Argon2Parameters.DEFAULT_ITERATIONS, Argon2Parameters.DEFAULT_PARALLELISM);

    @Test
    public void credentialWithDefaultParametersIsVerified() {
        PasswordCredentialModel credential = defaultProvider.encodedCredential(PASSWORD, -1);

        assertTrue(defaultProvider.verify(PASSWORD, credential));
        assertFalse(defaultProvider.verify("wrong", credential));
    }

    @Test
    public void credentialWithParametersAtTheLimitIsVerified() {
        // hashed by a provider with other settings, as after a configuration change or an import
        PasswordCredentialModel credential = provider(Argon2Parameters.MAX_HASH_LENGTH, 8 * Argon2Parameters.MAX_PARALLELISM,
                Argon2Parameters.MAX_ITERATIONS, Argon2Parameters.MAX_PARALLELISM).encodedCredential(PASSWORD, -1);

        assertTrue(defaultProvider.verify(PASSWORD, credential));
    }

    @Test
    public void credentialAboveTheLimitIsNotVerified() {
        // each provider is configured with one parameter just above the limit, so the hashes are valid for the password
        Argon2PasswordHashProvider[] providers = {
                provider(Argon2Parameters.MAX_HASH_LENGTH + 1, 64, 1, 1),
                provider(32, Argon2Parameters.MAX_MEMORY + 1, 1, 1),
                provider(32, 64, Argon2Parameters.MAX_ITERATIONS + 1, 1),
                provider(32, 64, 1, Argon2Parameters.MAX_PARALLELISM + 1)
        };

        for (Argon2PasswordHashProvider provider : providers) {
            PasswordCredentialModel credential = provider.encodedCredential(PASSWORD, -1);

            assertFalse(defaultProvider.verify(PASSWORD, credential));
            // a provider configured with values above the limits still verifies its own hashes
            assertTrue(provider.verify(PASSWORD, credential));
        }
    }

    @Test
    public void credentialWithExcessiveParametersIsNotVerified() {
        String max = Integer.toString(Integer.MAX_VALUE);

        assertFalse(defaultProvider.verify(PASSWORD, credential(max, "7168", 5, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", max, 5, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", Integer.MAX_VALUE, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", 5, max)));
    }

    @Test
    public void credentialWithMalformedParametersIsNotVerified() {
        assertFalse(defaultProvider.verify(PASSWORD, credential("0", "7168", 5, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "-1", 5, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", 0, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", 5, "one")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", null, 5, "1")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", 5, "1", "1.3", "unknown")));
        assertFalse(defaultProvider.verify(PASSWORD, credential("32", "7168", 5, "1", null, "id")));
    }

    private static Argon2PasswordHashProvider provider(int hashLength, int memory, int iterations, int parallelism) {
        return new Argon2PasswordHashProvider(Argon2Parameters.DEFAULT_VERSION, Argon2Parameters.DEFAULT_TYPE, hashLength,
                memory, iterations, parallelism, new Semaphore(1), new BlockChunkManager());
    }

    private static PasswordCredentialModel credential(String hashLength, String memory, int iterations, String parallelism) {
        return credential(hashLength, memory, iterations, parallelism, Argon2Parameters.DEFAULT_VERSION, Argon2Parameters.DEFAULT_TYPE);
    }

    private static PasswordCredentialModel credential(String hashLength, String memory, int iterations, String parallelism, String version, String type) {
        Map<String, List<String>> parameters = new HashMap<>();
        put(parameters, HASH_LENGTH_KEY, hashLength);
        put(parameters, MEMORY_KEY, memory);
        put(parameters, PARALLELISM_KEY, parallelism);
        put(parameters, VERSION_KEY, version);
        put(parameters, TYPE_KEY, type);
        return PasswordCredentialModel.createFromValues(Argon2PasswordHashProviderFactory.ID, Salt.generateSalt(), iterations, parameters, "AAAA");
    }

    private static void put(Map<String, List<String>> parameters, String key, String value) {
        if (value != null) {
            parameters.put(key, List.of(value));
        }
    }
}
