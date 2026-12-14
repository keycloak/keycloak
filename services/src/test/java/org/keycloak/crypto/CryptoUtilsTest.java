package org.keycloak.crypto;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

import org.keycloak.TokenVerifier;
import org.keycloak.common.Profile;
import org.keycloak.common.VerificationException;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.common.profile.CommaSeparatedListProfileConfigResolver;
import org.keycloak.jose.jwk.AKPUtils;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jwk.JWKParser;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.models.KeycloakSession;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CryptoUtilsTest {

    private static ResteasyKeycloakSessionFactory sessionFactory;
    private static KeycloakSession session;

    @BeforeAll
    public static void beforeAll() {
        Profile.configure(new CommaSeparatedListProfileConfigResolver(Profile.Feature.OAUTH_ML_DSA.getVersionedKey(), null));
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());
        sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        session = new ResteasyKeycloakSession(sessionFactory);
    }

    @AfterAll
    public static void afterAll() {
        try {
            if (sessionFactory != null) {
                sessionFactory.close();
            }
        } finally {
            Profile.defaults();
        }
    }

    @Test
    public void getSignatureProviderReturnsProviderForSupportedAlgorithm() throws VerificationException {
        assertNotNull(CryptoUtils.getSignatureProvider(session, "RS256"));
        assertNotNull(CryptoUtils.getSignatureProvider(session, Algorithm.ML_DSA_44));
        assertNotNull(CryptoUtils.getSignatureProvider(session, Algorithm.ML_DSA_65));
        assertNotNull(CryptoUtils.getSignatureProvider(session, Algorithm.ML_DSA_87));
    }

    @Test
    public void genericJcaMlDsaNameMapsToAkp() {
        assertEquals(KeyType.AKP, JavaAlgorithm.getKeyType("ML-DSA"));
    }

    @Test
    public void mldsaUsesShake256ForTokenHashes() {
        assertEquals(JavaAlgorithm.SHAKE256, JavaAlgorithm.getJavaAlgorithmForHash(Algorithm.ML_DSA_44));
        assertEquals(JavaAlgorithm.SHAKE256, JavaAlgorithm.getJavaAlgorithmForHash(Algorithm.ML_DSA_65));
        assertEquals(JavaAlgorithm.SHAKE256, JavaAlgorithm.getJavaAlgorithmForHash(Algorithm.ML_DSA_87));
    }

    @Test
    public void jwsAlgorithmsCanBeParsedFromWireNames() {
        assertEquals(org.keycloak.jose.jws.Algorithm.ML_DSA_44,
                org.keycloak.jose.jws.Algorithm.fromName(Algorithm.ML_DSA_44));
        assertEquals(org.keycloak.jose.jws.Algorithm.ML_DSA_65,
                org.keycloak.jose.jws.Algorithm.fromName(Algorithm.ML_DSA_65));
        assertEquals(org.keycloak.jose.jws.Algorithm.ML_DSA_87,
                org.keycloak.jose.jws.Algorithm.fromName(Algorithm.ML_DSA_87));
        assertEquals(org.keycloak.jose.jws.Algorithm.none,
                org.keycloak.jose.jws.Algorithm.fromName(org.keycloak.jose.jws.Algorithm.none.getName()));
    }

    @Test
    public void mldsaSignaturesCanBeCreatedAndVerified() throws Exception {
        byte[] data = "ML-DSA signature test".getBytes(StandardCharsets.UTF_8);
        byte[] differentData = "tampered ML-DSA signature test".getBytes(StandardCharsets.UTF_8);

        for (String algorithm : new String[] { Algorithm.ML_DSA_44, Algorithm.ML_DSA_65, Algorithm.ML_DSA_87 }) {
            KeyPair keyPair = CryptoIntegration.getProvider().getKeyPairGen(algorithm).generateKeyPair();
            KeyWrapper key = new KeyWrapper();
            key.setAlgorithm(algorithm);
            key.setType(KeyType.AKP);
            key.setPrivateKey(keyPair.getPrivate());
            key.setPublicKey(keyPair.getPublic());

            SignatureProvider provider = CryptoUtils.getSignatureProvider(session, algorithm);
            assertNotNull(session.getProvider(ClientSignatureVerifierProvider.class, algorithm));
            SignatureSignerContext signer = provider.signer(key);
            byte[] signature = signer.sign(data);

            assertTrue(provider.verifier(key).verify(data, signature), algorithm);
            assertFalse(provider.verifier(key).verify(differentData, signature), algorithm);

            String encoded = new JWSBuilder().content(data).sign(signer);
            JWSInput input = new JWSInput(encoded);
            assertTrue(provider.verifier(key).verify(input.getEncodedSignatureInput().getBytes(StandardCharsets.UTF_8),
                    input.getSignature()), algorithm);
            assertThat(input.getHeader().getRawAlgorithm(), containsString(algorithm));

            JWK clientJwk = JWKBuilder.create().algorithm(algorithm).akp(keyPair.getPublic());
            KeyWrapper clientKey = new KeyWrapper();
            clientKey.setType(clientJwk.getKeyType());
            clientKey.setAlgorithm(clientJwk.getAlgorithm());
            clientKey.setPublicKey(JWKParser.create().parse(JsonSerialization.writeValueAsString(clientJwk)).toPublicKey());
            assertEquals(clientKey, ClientMLDSASignatureVerifierContext.validateKey(clientKey, input));

            clientJwk.setAlgorithm(null);
            String missingAlgorithmJwk = JsonSerialization.writeValueAsString(clientJwk);
            assertThrows(IllegalArgumentException.class,
                    () -> JWKParser.create().parse(missingAlgorithmJwk).toPublicKey());
            clientKey.setAlgorithm(null);
            assertThrows(VerificationException.class,
                    () -> ClientMLDSASignatureVerifierContext.validateKey(clientKey, input));

            clientKey.setAlgorithm(Algorithm.ML_DSA_44.equals(algorithm) ? Algorithm.ML_DSA_65 : Algorithm.ML_DSA_44);
            assertThrows(VerificationException.class,
                    () -> ClientMLDSASignatureVerifierContext.validateKey(clientKey, input));
        }
    }

    @Test
    public void tokenVerifierVerifiesMldsaWithPublicKey() throws Exception {
        for (String algorithm : new String[] { Algorithm.ML_DSA_44, Algorithm.ML_DSA_65, Algorithm.ML_DSA_87 }) {
            KeyPair keyPair = CryptoIntegration.getProvider().getKeyPairGen(algorithm).generateKeyPair();
            KeyWrapper key = new KeyWrapper();
            key.setType(KeyType.AKP);
            key.setAlgorithm(algorithm);
            key.setPrivateKey(keyPair.getPrivate());

            assertEquals(algorithm, AKPUtils.getAlgorithm(keyPair.getPublic()));

            JsonWebToken token = new JsonWebToken().subject("subject");
            String encoded = new JWSBuilder().jsonContent(token).sign(new AsymmetricSignatureSignerContext(key));

            JsonWebToken verified = TokenVerifier.create(encoded, JsonWebToken.class)
                    .publicKey(keyPair.getPublic())
                    .verify()
                    .getToken();
            assertEquals("subject", verified.getSubject());

            String otherAlgorithm = Algorithm.ML_DSA_44.equals(algorithm) ? Algorithm.ML_DSA_65 : Algorithm.ML_DSA_44;
            KeyPair otherKeyPair = CryptoIntegration.getProvider().getKeyPairGen(otherAlgorithm).generateKeyPair();
            VerificationException mismatch = assertThrows(VerificationException.class,
                    () -> TokenVerifier.create(encoded, JsonWebToken.class).publicKey(otherKeyPair.getPublic()).verify());
            assertEquals("ML-DSA public key does not match token algorithm", mismatch.getMessage());
        }
    }

    @Test
    public void getSignatureProviderThrowsForNoneAlgorithm() {
        VerificationException thrown = assertThrows(VerificationException.class,
                () -> CryptoUtils.getSignatureProvider(session, "none"));
        assertThat(thrown.getMessage(), containsString("none"));
    }

    @Test
    public void getSignatureProviderThrowsForUnknownAlgorithm() {
        VerificationException thrown = assertThrows(VerificationException.class,
                () -> CryptoUtils.getSignatureProvider(session, "FAKE256"));
        assertThat(thrown.getMessage(), containsString("FAKE256"));
    }

    @Test
    public void getSignatureProviderThrowsForNullAlgorithm() {
        assertThrows(VerificationException.class,
                () -> CryptoUtils.getSignatureProvider(session, null));
    }

}
