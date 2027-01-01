package org.keycloak.crypto.def.test;

import java.util.Base64;

import org.keycloak.credential.hash.Pbkdf2PasswordHashProvider;
import org.keycloak.credential.hash.Pbkdf2Sha256PasswordHashProviderFactory;
import org.keycloak.credential.hash.Pbkdf2Sha512PasswordHashProviderFactory;
import org.keycloak.credential.hash.Salt;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.rule.CryptoInitRule;

import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Pbkdf2PasswordHashProviderTest {

    @ClassRule
    public static CryptoInitRule cryptoInitRule = new CryptoInitRule();

    private static final String PASSWORD = "password";
    private static final int ITERATIONS = 1000;

    // an algorithm without a key factory fails any attempt to derive a key, so a credential has to be refused before that
    private final Pbkdf2PasswordHashProvider noKeyDerivation = new Pbkdf2PasswordHashProvider("pbkdf2-test", "unknown", ITERATIONS, 0);

    @Test
    public void credentialIsVerified() {
        verifiesOwnCredential(new Pbkdf2PasswordHashProvider(Pbkdf2Sha512PasswordHashProviderFactory.ID,
                Pbkdf2Sha512PasswordHashProviderFactory.PBKDF2_ALGORITHM, ITERATIONS, 0));
        verifiesOwnCredential(new Pbkdf2PasswordHashProvider(Pbkdf2Sha256PasswordHashProviderFactory.ID,
                Pbkdf2Sha256PasswordHashProviderFactory.PBKDF2_ALGORITHM, ITERATIONS, 0, 256));
    }

    @Test
    public void credentialWithConfiguredKeySizeAboveTheLimitIsVerified() {
        verifiesOwnCredential(new Pbkdf2PasswordHashProvider(Pbkdf2Sha512PasswordHashProviderFactory.ID,
                Pbkdf2Sha512PasswordHashProviderFactory.PBKDF2_ALGORITHM, ITERATIONS, 0, 2 * Pbkdf2PasswordHashProvider.MAX_DERIVED_KEY_SIZE));
    }

    @Test
    public void credentialWithIterationsOutsideTheLimitIsNotVerified() {
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(Pbkdf2PasswordHashProvider.MAX_ITERATIONS + 1, 64)));
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(Integer.MAX_VALUE, 64)));
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(0, 64)));
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(-1, 64)));
    }

    @Test
    public void credentialWithKeySizeOutsideTheLimitIsNotVerified() {
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(ITERATIONS, Pbkdf2PasswordHashProvider.MAX_DERIVED_KEY_SIZE / 8 + 1)));
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(ITERATIONS, 1024 * 1024)));
        assertFalse(noKeyDerivation.verify(PASSWORD, credential(ITERATIONS, 0)));
    }

    private static void verifiesOwnCredential(Pbkdf2PasswordHashProvider provider) {
        PasswordCredentialModel credential = provider.encodedCredential(PASSWORD, -1);

        assertTrue(provider.verify(PASSWORD, credential));
        assertFalse(provider.verify("wrong", credential));
    }

    private static PasswordCredentialModel credential(int iterations, int keyBytes) {
        String value = Base64.getEncoder().encodeToString(new byte[keyBytes]);
        return PasswordCredentialModel.createFromValues("pbkdf2-test", Salt.generateSalt(), iterations, value);
    }
}
