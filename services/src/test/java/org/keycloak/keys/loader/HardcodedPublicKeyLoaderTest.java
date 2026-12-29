package org.keycloak.keys.loader;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.common.crypto.PemUtilsProvider;
import org.keycloak.common.util.PemException;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.def.DefaultCryptoProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HardcodedPublicKeyLoaderTest {

    private CryptoProvider originalProvider;

    @BeforeEach
    void setUp() {
        originalProvider = CryptoIntegration.isInitialised() ? CryptoIntegration.getProvider() : null;
        CryptoIntegration.setProvider(new DefaultCryptoProvider() {
            @Override
            public PemUtilsProvider getPemUtils() {
                return new PemUtilsProvider() {
                    @Override
                    public PrivateKey decodePrivateKey(String pem) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    protected String encode(Object object) {
                        throw new UnsupportedOperationException();
                    }
                };
            }
        });
    }

    @AfterEach
    void tearDown() {
        CryptoIntegration.setProvider(originalProvider);
    }

    @Test
    void testDecodesEcKeyWithAlgorithmSpecificDecoder() throws Exception {
        HardcodedPublicKeyLoader loader = new HardcodedPublicKeyLoader("test-kid", createEcPem(), Algorithm.ES256);
        KeyWrapper keyWrapper = loader.loadKeys().getKeys().get(0);
        KeyWrapper cachedKeyWrapper = loader.loadKeys().getKeys().get(0);

        assertEquals(KeyType.EC, keyWrapper.getType());
        assertNull(keyWrapper.getAlgorithm());
        assertSame(keyWrapper, cachedKeyWrapper);
    }

    @Test
    void testRejectsMismatchedKeyFamilyBeforeCacheLoad() throws Exception {
        String pem = createEcPem();

        assertThrows(PemException.class, () -> new HardcodedPublicKeyLoader("test-kid", pem, Algorithm.RS256));
    }

    private static String createEcPem() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        PublicKey publicKey = generator.generateKeyPair().getPublic();
        String encoded = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(publicKey.getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + encoded + "\n-----END PUBLIC KEY-----";
    }
}
