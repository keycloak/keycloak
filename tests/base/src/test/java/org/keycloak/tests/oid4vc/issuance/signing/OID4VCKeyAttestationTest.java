package org.keycloak.tests.oid4vc.issuance.signing;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import jakarta.ws.rs.core.Response;

import org.keycloak.OID4VCConstants.KeyAttestationResistanceLevels;
import org.keycloak.VCFormat;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.broker.provider.X509TrustMaterial;
import org.keycloak.broker.trust.DefaultTrustIdentityProviderConfig;
import org.keycloak.broker.trust.DefaultTrustIdentityProviderFactory;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.Base64;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.CertificateUtils;
import org.keycloak.common.util.PemUtils;
import org.keycloak.common.util.Time;
import org.keycloak.config.TruststoreOptions;
import org.keycloak.crypto.ECDSASignatureSignerContext;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.def.DefaultCryptoProvider;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jwk.JWKParser;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.oid4vci.CredentialScopeModel;
import org.keycloak.protocol.oid4vc.issuance.OID4VCIssuerWellKnownProvider;
import org.keycloak.protocol.oid4vc.issuance.TimeProvider;
import org.keycloak.protocol.oid4vc.issuance.VCIssuanceContext;
import org.keycloak.protocol.oid4vc.issuance.VCIssuerException;
import org.keycloak.protocol.oid4vc.issuance.keybinding.AttestationKeyResolver;
import org.keycloak.protocol.oid4vc.issuance.keybinding.AttestationProofValidator;
import org.keycloak.protocol.oid4vc.issuance.keybinding.AttestationProofValidatorFactory;
import org.keycloak.protocol.oid4vc.issuance.keybinding.AttestationValidatorUtil;
import org.keycloak.protocol.oid4vc.issuance.keybinding.JwtProofValidator;
import org.keycloak.protocol.oid4vc.issuance.keybinding.JwtProofValidatorFactory;
import org.keycloak.protocol.oid4vc.issuance.keybinding.StaticAttestationKeyResolver;
import org.keycloak.protocol.oid4vc.issuance.keybinding.TrustedAttestationKeyResolver;
import org.keycloak.protocol.oid4vc.model.CredentialRequest;
import org.keycloak.protocol.oid4vc.model.CredentialResponse;
import org.keycloak.protocol.oid4vc.model.ErrorType;
import org.keycloak.protocol.oid4vc.model.KeyAttestationJwtBody;
import org.keycloak.protocol.oid4vc.model.KeyAttestationsRequired;
import org.keycloak.protocol.oid4vc.model.ProofTypesSupported;
import org.keycloak.protocol.oid4vc.model.Proofs;
import org.keycloak.protocol.oid4vc.model.SupportedCredentialConfiguration;
import org.keycloak.protocol.oid4vc.model.SupportedProofTypeData;
import org.keycloak.protocol.oid4vc.utils.CredentialScopeUtils;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.oid4vc.UserVerifiableCredentialRepresentation;
import org.keycloak.sdjwt.vp.SdJwtVP;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.oid4vc.OID4VCIssuerTestBase;
import org.keycloak.tests.oid4vc.OID4VCProofTestUtils;
import org.keycloak.tests.oid4vc.OID4VCTestContext;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.PkceGenerator;
import org.keycloak.testsuite.util.oauth.oid4vc.Oid4vcCredentialResponse;
import org.keycloak.util.JsonSerialization;

import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.OID4VCConstants.CLAIM_NAME_CNF;
import static org.keycloak.OID4VCConstants.CLAIM_NAME_JWK;
import static org.keycloak.constants.OID4VCIConstants.BATCH_CREDENTIAL_ISSUANCE_BATCH_SIZE;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_KEY_ATTESTATION_PROOF_KEY_INDEX;
import static org.keycloak.protocol.oid4vc.model.ProofType.ATTESTATION;
import static org.keycloak.protocol.oid4vc.model.ProofType.JWT;
import static org.keycloak.protocol.oidc.utils.JWKSServerUtils.toJwk;
import static org.keycloak.tests.oid4vc.OID4VCProofTestUtils.toJwks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Migrated OID4VCKeyAttestationTest to the new test framework.
 */
@KeycloakIntegrationTest(config = OID4VCKeyAttestationTest.ServerConfig.class)
public class OID4VCKeyAttestationTest extends OID4VCIssuerTestBase {

    private static final Logger LOGGER = Logger.getLogger(OID4VCKeyAttestationTest.class);

    private static final String TEST_ATTESTATION_EKU = "1.3.6.1.4.1.55555.1.1";
    private static final String DISALLOWED_ATTESTATION_EKU = "1.3.6.1.4.1.55555.1.2";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final TimeProvider TIME_PROVIDER = new OID4VCIssuerTestBase.StaticTimeProvider(1000);
    private static final X5cTestCertificateChain X5C_TEST_CERTIFICATE_CHAIN = X5cTestCertificateChain.create();

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    public static class ServerConfig extends OID4VCIssuerTestBase.VCTestServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return super.configure(config)
                    .option(TruststoreOptions.TRUSTSTORE_PATHS.getKey(), X5C_TEST_CERTIFICATE_CHAIN.caCertificatePath());
        }
    }

    private record X5cTestCertificateChain(String caCertificatePem, String leafCertificatePem,
                                           String leafPrivateKeyPem, String leafWithoutEkuCertificatePem,
                                           String leafWithoutEkuPrivateKeyPem, String caSignerCertificatePem,
                                           String caSignerPrivateKeyPem, String unrelatedCaCertificatePem,
                                           String sameSubjectAttackerCaCertificatePem,
                                           String sameSubjectAttackerLeafCertificatePem,
                                           String sameSubjectAttackerLeafPrivateKeyPem,
                                           String caCertificatePath) {

        private static X5cTestCertificateChain create() {
            try {
                if (!CryptoIntegration.isInitialised()) {
                    CryptoIntegration.setProvider(new DefaultCryptoProvider());
                }

                KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
                keyGen.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair caKeyPair = keyGen.generateKeyPair();
                KeyPair leafKeyPair = keyGen.generateKeyPair();
                KeyPair leafWithoutEkuKeyPair = keyGen.generateKeyPair();
                KeyPair caSignerKeyPair = keyGen.generateKeyPair();
                KeyPair unrelatedCaKeyPair = keyGen.generateKeyPair();
                KeyPair sameSubjectAttackerCaKeyPair = keyGen.generateKeyPair();
                KeyPair sameSubjectAttackerLeafKeyPair = keyGen.generateKeyPair();

                X509Certificate caCertificate = generateCaCertificate(caKeyPair, "OID4VC Test CA");
                X509Certificate unrelatedCaCertificate = generateCaCertificate(
                        unrelatedCaKeyPair, "OID4VC Unrelated Test CA");
                X509Certificate sameSubjectAttackerCaCertificate = generateCaCertificate(
                        sameSubjectAttackerCaKeyPair, "OID4VC Test CA");
                X509Certificate leafCertificate = generateLeafCertificate(leafKeyPair, caKeyPair, caCertificate,
                        true, false);
                X509Certificate leafWithoutEkuCertificate = generateLeafCertificate(leafWithoutEkuKeyPair,
                        caKeyPair, caCertificate, false, false);
                X509Certificate caSignerCertificate = generateLeafCertificate(caSignerKeyPair, caKeyPair,
                        caCertificate, true, true);
                X509Certificate sameSubjectAttackerLeafCertificate = generateLeafCertificate(
                        sameSubjectAttackerLeafKeyPair, sameSubjectAttackerCaKeyPair,
                        sameSubjectAttackerCaCertificate, true, false);

                String caCertificatePem = PemUtils.addCertificateBeginEnd(PemUtils.encodeCertificate(caCertificate));
                String leafCertificatePem = PemUtils.addCertificateBeginEnd(PemUtils.encodeCertificate(leafCertificate));
                String leafPrivateKeyPem = Base64.encodeBytes(leafKeyPair.getPrivate().getEncoded());
                String leafWithoutEkuCertificatePem = PemUtils.addCertificateBeginEnd(
                        PemUtils.encodeCertificate(leafWithoutEkuCertificate));
                String leafWithoutEkuPrivateKeyPem = Base64.encodeBytes(leafWithoutEkuKeyPair.getPrivate().getEncoded());
                String caSignerCertificatePem = PemUtils.addCertificateBeginEnd(
                        PemUtils.encodeCertificate(caSignerCertificate));
                String caSignerPrivateKeyPem = Base64.encodeBytes(caSignerKeyPair.getPrivate().getEncoded());
                String unrelatedCaCertificatePem = PemUtils.addCertificateBeginEnd(
                        PemUtils.encodeCertificate(unrelatedCaCertificate));
                String sameSubjectAttackerCaCertificatePem = PemUtils.addCertificateBeginEnd(
                        PemUtils.encodeCertificate(sameSubjectAttackerCaCertificate));
                String sameSubjectAttackerLeafCertificatePem = PemUtils.addCertificateBeginEnd(
                        PemUtils.encodeCertificate(sameSubjectAttackerLeafCertificate));
                String sameSubjectAttackerLeafPrivateKeyPem = Base64.encodeBytes(
                        sameSubjectAttackerLeafKeyPair.getPrivate().getEncoded());
                Path caCertificatePath = Files.createTempFile("oid4vc-x5c-test-ca", ".pem");
                Files.writeString(caCertificatePath, caCertificatePem, StandardCharsets.UTF_8);
                caCertificatePath.toFile().deleteOnExit();

                return new X5cTestCertificateChain(caCertificatePem, leafCertificatePem, leafPrivateKeyPem,
                        leafWithoutEkuCertificatePem, leafWithoutEkuPrivateKeyPem, caSignerCertificatePem,
                        caSignerPrivateKeyPem, unrelatedCaCertificatePem, sameSubjectAttackerCaCertificatePem,
                        sameSubjectAttackerLeafCertificatePem, sameSubjectAttackerLeafPrivateKeyPem,
                        caCertificatePath.toString());
            } catch (Exception e) {
                throw new RuntimeException("Failed to create x5c test certificate chain", e);
            }
        }

        private static X509Certificate generateCaCertificate(KeyPair caKeyPair, String commonName) throws Exception {
            X500Name caName = new X500Name("CN=" + commonName);
            X509v3CertificateBuilder builder = certificateBuilder(caName, caName, caKeyPair);
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            return sign(builder, caKeyPair);
        }

        private static X509Certificate generateLeafCertificate(KeyPair leafKeyPair, KeyPair caKeyPair,
                                                               X509Certificate caCertificate, boolean includeExtendedKeyUsage, boolean caCapable) throws Exception {
            X500Name issuer = new X500Name(caCertificate.getSubjectX500Principal().getName());
            X500Name subject = new X500Name(caCapable ? "CN=OID4VC Test Intermediate" : "CN=OID4VC Test Leaf");
            X509v3CertificateBuilder builder = certificateBuilder(issuer, subject, leafKeyPair);
            builder.addExtension(Extension.basicConstraints, true,
                    caCapable ? new BasicConstraints(0) : new BasicConstraints(false));
            int keyUsage = KeyUsage.digitalSignature | (caCapable ? KeyUsage.keyCertSign | KeyUsage.cRLSign : 0);
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(keyUsage));
            if (includeExtendedKeyUsage) {
                KeyPurposeId attestationPurpose = KeyPurposeId.getInstance(
                        new ASN1ObjectIdentifier(TEST_ATTESTATION_EKU));
                builder.addExtension(Extension.extendedKeyUsage, false,
                        new ExtendedKeyUsage(attestationPurpose));
            }
            return sign(builder, caKeyPair);
        }

        private static X509v3CertificateBuilder certificateBuilder(X500Name issuer, X500Name subject,
                                                                   KeyPair subjectKeyPair) {
            Instant now = Instant.now();
            return new X509v3CertificateBuilder(
                    issuer,
                    new BigInteger(160, RANDOM),
                    Date.from(now.minus(1, ChronoUnit.DAYS)),
                    Date.from(now.plus(365, ChronoUnit.DAYS)),
                    subject,
                    SubjectPublicKeyInfo.getInstance(subjectKeyPair.getPublic().getEncoded()));
        }

        private static X509Certificate sign(X509v3CertificateBuilder builder, KeyPair signingKeyPair)
                throws Exception {
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withECDSA")
                    .build(signingKeyPair.getPrivate());
            return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
        }
    }

    private static void setupSessionContext(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName(OID4VCIssuerTestBase.VCTestRealmConfig.TEST_REALM_NAME);
        session.getContext().setRealm(realm);

        ClientModel client = session.clients().getClientByClientId(realm, OID4VCI_PUBLIC_CLIENT_ID);
        session.getContext().setClient(client);
    }

    @AfterEach
    public void cleanup() {
        runOnServer.run(session -> {
            // Remove all trusted keys config
            session.identityProviders().remove(OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS);
        });
    }

    @Test
    public void testValidAttestationProof() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runValidAttestationProofTest(session, cNonce);
        });
    }

    @Test
    public void testInvalidAttestationProof() {
        runOnServer.run(session -> {
            setupSessionContext(session);
            runInvalidAttestationProofTest(session);
        });
    }

    @Test
    public void testValidJwtProofWithKeyAttestation() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runValidJwtProofWithKeyAttestationTest(session, cNonce);
        });
    }

    @Test
    public void testInvalidJwtProofWithKeyAttestation() {
        runOnServer.run(session -> {
            assertThrows(VCIssuerException.class, () -> runInvalidJwtProofWithKeyAttestationTest(session),
                    "Expected VCIssuerException to be thrown");
        });
    }

    @Test
    public void testValidKidJwtProofWithKeyAttestation() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runValidKidJwtProofWithKeyAttestationTest(session, cNonce);
        });
    }

    @Test
    public void testKidIndexJwtProofWithKeyAttestation() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runKidIndexJwtProofWithKeyAttestationTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithKeyAttestationMustContainProofKey() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithKeyAttestationMustContainProofKeyTest(session, cNonce);
        });
    }

    @Test
    public void testProofKeyIndexZeroEnforcesFirstAttestedKey() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runProofKeyIndexZeroEnforcesFirstAttestedKey(session, cNonce);
        });
    }

    @Test
    public void testProofKeyIndexIsParsedFromCredentialScope() {
        runOnServer.run(session -> {
            setupSessionContext(session);
            CredentialScopeModel credentialScope = requireJwtCredentialScope(session);
            try {
                credentialScope.setProofKeyIndex(0);

                SupportedCredentialConfiguration config = SupportedCredentialConfiguration.parse(
                        session, credentialScope, List.of("ES256"));

                assertEquals(Integer.valueOf(0), config.getRequiredProofKeyIndex(),
                        "Configured proof key index should be part of the credential configuration");
            } finally {
                credentialScope.removeAttribute(VC_KEY_ATTESTATION_PROOF_KEY_INDEX);
            }
        });
    }

    @Test
    public void testProofKeyIndexOtherThanZeroIsRejected() {
        runOnServer.run(session -> {
            setupSessionContext(session);
            CredentialScopeModel credentialScope = requireJwtCredentialScope(session);
            try {
                credentialScope.setProofKeyIndex(1);

                IllegalStateException exception = assertThrows(IllegalStateException.class,
                        () -> SupportedCredentialConfiguration.parse(session, credentialScope, List.of("ES256")));

                assertTrue(exception.getMessage().contains(VC_KEY_ATTESTATION_PROOF_KEY_INDEX),
                        "Expected rejection of unsupported proof key index but got: " + exception.getMessage());
            } finally {
                credentialScope.removeAttribute(VC_KEY_ATTESTATION_PROOF_KEY_INDEX);
            }
        });
    }

    @Test
    public void testJwtProofWithJwkAndKidHeadersIsRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithJwkAndKidHeadersIsRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testValidSelfSignedX5cJwtProofWithoutAttestation() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runValidSelfSignedX5cJwtProofWithoutAttestationTest(session, cNonce);
        });
    }

    @Test
    public void testAttestationProofType() {
        runOnServer.run(session -> {
            setupSessionContext(session);

            AttestationProofValidatorFactory factory = new AttestationProofValidatorFactory();
            var validator = factory.create(session);
            assertEquals("attestation", validator.getProofType(),
                    "The proof type should be 'attestation'.");
        });
    }

    @Test
    public void testJwtProofValidatorFactoryProofType() {
        runOnServer.run(session -> {
            setupSessionContext(session);
            JwtProofValidatorFactory factory = new JwtProofValidatorFactory();
            var validator = factory.create(session);
            assertEquals(JWT, validator.getProofType(), "The proof type should be 'jwt'.");
        });
    }

    @Test
    public void testInvalidAttestationSignature() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runInvalidAttestationSignatureTest(session, cNonce);
        });
    }

    @Test
    public void testMissingRequiredAttestationClaims() {
        runOnServer.run(session -> {
            setupSessionContext(session);
            runMissingRequiredAttestationClaimsTest(session);
        });
    }

    @Test
    public void testAttestationWithMultipleAttestedKeys() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithMultipleAttestedKeys(session, cNonce);
        });
    }

    @Test
    public void testAttestationWithSelfSignedX5cCertificateChainIsRejected() {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithSelfSignedX5cCertificateChainIsRejected(session, cNonce, caCertificatePem);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {ATTESTATION, JWT})
    public void testX5cKeyAttestationWithCertificateChain(String proofType) {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, proofType, true, TEST_ATTESTATION_EKU, true);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {ATTESTATION, JWT})
    public void testX5cKeyAttestationWithTrustAnchorOmitted(String proofType) {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithPresentedX5cCertificates(session, cNonce, caCertificatePem,
                    List.of(leafCertificatePem), leafPrivateKeyPem, proofType, true,
                    TEST_ATTESTATION_EKU, true);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {ATTESTATION, JWT})
    public void testX5cKeyAttestationWithMatchingIssuerDnButWrongCaKeyIsRejected(String proofType) {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String attackerCaCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.sameSubjectAttackerCaCertificatePem();
        String attackerLeafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.sameSubjectAttackerLeafCertificatePem();
        String attackerLeafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.sameSubjectAttackerLeafPrivateKeyPem();
        X509Certificate trustedCaCertificate = PemUtils.decodeCertificate(caCertificatePem);
        X509Certificate attackerCaCertificate = PemUtils.decodeCertificate(attackerCaCertificatePem);
        X509Certificate attackerLeafCertificate = PemUtils.decodeCertificate(attackerLeafCertificatePem);
        assertEquals(trustedCaCertificate.getSubjectX500Principal(), attackerCaCertificate.getSubjectX500Principal());
        assertEquals(trustedCaCertificate.getSubjectX500Principal(), attackerLeafCertificate.getIssuerX500Principal());
        assertNotEquals(trustedCaCertificate.getPublicKey(), attackerCaCertificate.getPublicKey());
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithPresentedX5cCertificates(session, cNonce, caCertificatePem,
                    List.of(attackerLeafCertificatePem), attackerLeafPrivateKeyPem, proofType, true,
                    TEST_ATTESTATION_EKU, false);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {ATTESTATION, JWT})
    public void testX5cKeyAttestationWithCertificateChainInSystemTruststoreIsRejected(String proofType) {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, proofType, false, TEST_ATTESTATION_EKU, false);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {ATTESTATION, JWT})
    public void testX5cKeyAttestationWithDisallowedExtendedKeyUsageIsRejected(String proofType) {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, proofType, true, DISALLOWED_ATTESTATION_EKU, false);
        });
    }

    @Test
    public void testAttestationWithoutExtendedKeyUsageIsRejected() {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafWithoutEkuCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafWithoutEkuPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, ATTESTATION, true, TEST_ATTESTATION_EKU, false);
        });
    }

    @Test
    public void testAttestationWithTrustMaterialWithoutExtendedKeyUsageRestriction() {
        // An empty extended key usage list in the trust material imposes no EKU restriction, the
        // anchored chain alone decides trust.
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, ATTESTATION, true, "", true);
        });
    }

    @Test
    public void testAttestationWithCaCertificateAsLeafIsRejected() {
        String cNonce = getCNonce();
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        String leafCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caSignerCertificatePem();
        String leafPrivateKeyPem = X5C_TEST_CERTIFICATE_CHAIN.caSignerPrivateKeyPem();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithX5cCertificateChain(session, cNonce, caCertificatePem, leafCertificatePem,
                    leafPrivateKeyPem, ATTESTATION, true, TEST_ATTESTATION_EKU, false);
        });
    }

    @Test
    public void testX509TrustMaterialRejectsNonRootAnchors() {
        X509Certificate leafCertificate = PemUtils.decodeCertificate(X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem());
        X509Certificate intermediateCertificate = PemUtils.decodeCertificate(
                X5C_TEST_CERTIFICATE_CHAIN.caSignerCertificatePem());

        assertThrows(IllegalArgumentException.class,
                () -> new X509TrustMaterial(Set.of(leafCertificate), List.of(TEST_ATTESTATION_EKU)));
        assertThrows(IllegalArgumentException.class,
                () -> new X509TrustMaterial(Set.of(intermediateCertificate), List.of(TEST_ATTESTATION_EKU)));
    }

    @Test
    public void testX509TrustPoliciesAreNotCombinedAcrossProviders() throws Exception {
        X509Certificate leafCertificate = PemUtils.decodeCertificate(X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem());
        X509Certificate matchingTrustAnchor = PemUtils.decodeCertificate(
                X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem());
        X509Certificate unrelatedTrustAnchor = PemUtils.decodeCertificate(
                X5C_TEST_CERTIFICATE_CHAIN.unrelatedCaCertificatePem());

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(Map.of(), List.of(
                new X509TrustMaterial(Set.of(matchingTrustAnchor), List.of(DISALLOWED_ATTESTATION_EKU)),
                new X509TrustMaterial(Set.of(unrelatedTrustAnchor), List.of(TEST_ATTESTATION_EKU))));
        List<String> x5c = List.of(java.util.Base64.getEncoder().encodeToString(leafCertificate.getEncoded()));

        assertThrows(VCIssuerException.class,
                () -> keyResolver.resolveX5c(x5c, Map.of(JWK.ALGORITHM, "ES256"), Map.of()));
    }

    @Test
    public void testX509TrustMustBeExplicitlyEnabled() {
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        runOnServer.run(session -> {
            DefaultTrustIdentityProviderConfig config = new DefaultTrustIdentityProviderConfig();
            config.setAlias("x509-trust-without-mode");
            config.setProviderId(DefaultTrustIdentityProviderFactory.PROVIDER_ID);
            config.setEnabled(true);
            config.setConfig(Map.of(
                    DefaultTrustIdentityProviderConfig.TRUSTED_CERTIFICATES, caCertificatePem,
                    DefaultTrustIdentityProviderConfig.REQUIRED_EXTENDED_KEY_USAGES, TEST_ATTESTATION_EKU));

            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> config.validate(session.getContext().getRealm()));
            assertTrue(error.getMessage().contains("must be enabled"));
        });
    }

    @Test
    public void testAttestationWithInvalidResistanceLevels() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            VCIssuerException e = assertThrows(VCIssuerException.class,
                    () -> runAttestationWithInvalidResistanceLevels(session, cNonce));
            assertTrue(e.getMessage().contains("key_storage") && e.getMessage().contains("INVALID_LEVEL"),
                    "Expected error about invalid level but got: " + e.getMessage());
        });
    }

    @Test
    public void testAttestationWithMissingAttestedKeys() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithMissingAttestedKeys(session, cNonce);
        });
    }

    @Test
    public void testAttestationWithValidResistanceLevels() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runAttestationWithValidResistanceLevels(session, cNonce);
        });
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {JWT, ATTESTATION})
    public void testCompleteSdJwtIssuanceWithMultipleAttestedKeys(String proofType) {
        KeyWrapper attestationKey = getECKey("trusted-attestation-key");
        String attestationJwks = JsonSerialization.valueAsString(toJwks(attestationKey));

        runOnServer.run(session -> {
            setupSessionContext(session);
            configureTrustIdentityProvider(session.getContext().getRealm(),
                    OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(DefaultTrustIdentityProviderConfig.TRUSTED_JWKS, attestationJwks));
        });

        runCompleteSdJwtIssuance(proofType, attestationKey, null,
                List.of(getECKey("credential-holder-key-1"), getECKey("credential-holder-key-2")));
    }

    @Test
    public void testMultipleJwtProofsWithSameAttestationBindEachKeyOnce() {
        KeyWrapper attestationKey = getECKey("trusted-attestation-key");
        String attestationJwks = JsonSerialization.valueAsString(toJwks(attestationKey));

        runOnServer.run(session -> {
            setupSessionContext(session);
            configureTrustIdentityProvider(session.getContext().getRealm(),
                    OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(DefaultTrustIdentityProviderConfig.TRUSTED_JWKS, attestationJwks));
        });
        testRealm.updateWithCleanup(realm -> realm.attribute(BATCH_CREDENTIAL_ISSUANCE_BATCH_SIZE, "10"));

        List<KeyWrapper> proofKeys = List.of(getECKey("credential-holder-key-1"), getECKey("credential-holder-key-2"));
        runCompleteSdJwtIssuance(JWT, attestationKey, null, proofKeys, proofKeys);
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {JWT, ATTESTATION})
    public void testCompleteSdJwtIssuanceWithKidKeyAttestation(String proofType) {
        KeyWrapper attestationKey = getECKey("trusted-attestation-key");
        String attestationJwks = JsonSerialization.valueAsString(toJwks(attestationKey));

        runOnServer.run(session -> {
            setupSessionContext(session);
            configureTrustIdentityProvider(session.getContext().getRealm(),
                    OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(DefaultTrustIdentityProviderConfig.TRUSTED_JWKS, attestationJwks));
        });

        runCompleteSdJwtIssuance(proofType, attestationKey, null);
    }

    @ParameterizedTest(name = "{0} proof")
    @ValueSource(strings = {JWT, ATTESTATION})
    public void testCompleteSdJwtIssuanceWithX5cKeyAttestation(String proofType) throws Exception {
        String caCertificatePem = X5C_TEST_CERTIFICATE_CHAIN.caCertificatePem();
        X509Certificate caCertificate = PemUtils.decodeCertificate(caCertificatePem);
        X509Certificate leafCertificate = PemUtils.decodeCertificate(
                X5C_TEST_CERTIFICATE_CHAIN.leafCertificatePem());

        KeyWrapper attestationKey = new KeyWrapper();
        attestationKey.setPrivateKey(PemUtils.decodePrivateKey(X5C_TEST_CERTIFICATE_CHAIN.leafPrivateKeyPem()));
        attestationKey.setPublicKey(leafCertificate.getPublicKey());
        attestationKey.setAlgorithm("ES256");
        attestationKey.setType(KeyType.EC);
        attestationKey.setKid(null);

        runOnServer.run(session -> {
            setupSessionContext(session);
            configureTrustIdentityProvider(session.getContext().getRealm(),
                    OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(
                            DefaultTrustIdentityProviderConfig.USE_X509, "true",
                            DefaultTrustIdentityProviderConfig.TRUSTED_CERTIFICATES, caCertificatePem,
                            DefaultTrustIdentityProviderConfig.REQUIRED_EXTENDED_KEY_USAGES,
                            TEST_ATTESTATION_EKU));
        });

        runCompleteSdJwtIssuance(proofType, attestationKey, List.of(leafCertificate, caCertificate));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            AttestationValidatorUtil.ATTESTATION_JWT_TYP,
            AttestationValidatorUtil.LEGACY_ATTESTATION_JWT_TYP
    })
    public void testAttestationProofWithIdPConfiguredTrustedKeys(String typ) {
        String cNonce = getCNonce();

        runOnServer.run(session -> {
            setupSessionContext(session);

            // Configure trusted attestation keys
            KeyWrapper attestationKey = getECKey("attestationKey");
            KeyWrapper attestationKeyAlt1 = getECKey("attestationKeyAlt1");
            KeyWrapper attestationKeyAlt2 = getRSAKey("attestationKeyAlt2");
            String attestationJwks = JsonSerialization.valueAsString(
                    toJwks(attestationKey, attestationKeyAlt1, attestationKeyAlt2));

            RealmModel realm = session.getContext().getRealm();
            configureTrustIdentityProvider(realm, OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(DefaultTrustIdentityProviderConfig.TRUSTED_JWKS, attestationJwks));

            KeyWrapper proofKey = getECKey("proofKey");
            JWK proofKeyJwk = Objects.requireNonNull(toJwk(proofKey));
            String attestationJwt = createValidAttestationJwt(attestationKey, List.of(proofKeyJwk), cNonce, typ);
            List<JWK> attestedKeys = runAttestationProofValidationWithDefaultKeyResolver(session, attestationJwt);

            assertEquals(1, attestedKeys.size());
            assertEquals("proofKey", attestedKeys.get(0).getKeyId());

            // With attestation embedded in Jwt proof
            String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce);
            attestedKeys = runJwtAttestationProofValidationWithDefaultKeyResolver(session, jwtProof);

            assertEquals(1, attestedKeys.size());
            assertEquals("proofKey", attestedKeys.get(0).getKeyId());
        });
    }

    @Test
    public void testAttestationProofWithNonMatchingIdPConfiguredTrustedKeys() {
        String cNonce = getCNonce();

        KeyWrapper attestationKey = getECKey("attestationKey");
        String attestationJwks = JsonSerialization.valueAsString(toJwks(attestationKey));

        KeyWrapper unrelatedAttestationKey = getECKey("unrelatedAttestationKey");
        KeyWrapper proofKey = getECKey("proofKey");
        String attestationJwt = createValidAttestationJwt(unrelatedAttestationKey, toJwk(proofKey), cNonce);

        runOnServer.run(session -> {
            setupSessionContext(session);
            RealmModel realm = session.getContext().getRealm();
            configureTrustIdentityProvider(realm, OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                    DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                    Map.of(DefaultTrustIdentityProviderConfig.TRUSTED_JWKS, attestationJwks));

            VCIssuerException e = assertThrows(VCIssuerException.class,
                    () -> runAttestationProofValidationWithDefaultKeyResolver(session, attestationJwt));

            assertEquals("Key with kid 'unrelatedAttestationKey' not found in trusted key registry", e.getMessage());
        });
    }

    @Test
    public void testJwtProofWithoutKeyAttestationWhenRequiredIsRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithoutKeyAttestationWhenRequiredIsRejected(session, cNonce);
        });
    }

    @Test
    public void testJwtProofMissingIssuerForClientBoundFlowAllowed() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofMissingIssuerForClientBoundFlowAllowedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithWrongIssuerForClientBoundFlowRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithWrongIssuerForClientBoundFlowRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithIssuerInAnonymousFlowRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithIssuerInAnonymousFlowRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithMultipleAudiencesRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithMultipleAudiencesRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithFutureIatRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithFutureIatRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithExpiredExpRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithExpiredExpRejectedTest(session, cNonce);
        });
    }

    @Test
    public void testJwtProofWithFutureNbfRejected() {
        String cNonce = getCNonce();
        runOnServer.run(session -> {
            setupSessionContext(session);
            runJwtProofWithFutureNbfRejectedTest(session, cNonce);
        });
    }

    private String getCNonce() {
        return oauth.oid4vc().nonceRequest().send().getNonce();
    }

    private void runCompleteSdJwtIssuance(String proofType, KeyWrapper attestationKey,
                                          List<X509Certificate> attestationCertificateChain) {
        runCompleteSdJwtIssuance(proofType, attestationKey, attestationCertificateChain,
                List.of(getECKey("credential-holder-key")));
    }

    private void runCompleteSdJwtIssuance(String proofType, KeyWrapper attestationKey,
                                          List<X509Certificate> attestationCertificateChain,
                                          List<KeyWrapper> proofKeys) {
        runCompleteSdJwtIssuance(proofType, attestationKey, attestationCertificateChain, proofKeys,
                List.of(proofKeys.get(0)));
    }

    private void runCompleteSdJwtIssuance(String proofType, KeyWrapper attestationKey,
                                          List<X509Certificate> attestationCertificateChain,
                                          List<KeyWrapper> proofKeys, List<KeyWrapper> proofSigners) {
        ClientResource clientResource = testRealm.admin().clients().get(pubClient.getId());
        String holder = "alice";
        String userId = testRealm.admin().users().search(holder, true).get(0).getId();
        var credentialsResource = testRealm.admin().users().get(userId).verifiableCredentials();

        clientResource.addOptionalClientScope(keyAttestationCredentialScope.getId());
        boolean credentialCreated = false;
        try {
            UserVerifiableCredentialRepresentation credential = new UserVerifiableCredentialRepresentation();
            credential.setCredentialScopeName(keyAttestationCredentialScope.getName());
            credentialsResource.createCredential(credential);
            credentialCreated = true;

            oauth.client(pubClient.getClientId());
            OID4VCTestContext ctx = new OID4VCTestContext(pubClient, keyAttestationCredentialScope);
            ctx.setHolder(holder);

            PkceGenerator pkce = PkceGenerator.s256();
            AuthorizationEndpointResponse authorizationResponse = wallet.authorizationRequest()
                    .scope(ctx.getScope())
                    .codeChallenge(pkce)
                    .send(ctx.getHolder(), TEST_PASSWORD);
            assertNotNull(authorizationResponse.getCode(),
                    "Authorization endpoint must return a code: " + authorizationResponse.getErrorDescription());

            AccessTokenResponse tokenResponse = wallet.accessTokenRequest(ctx, authorizationResponse.getCode())
                    .codeVerifier(pkce)
                    .send();
            String accessToken = wallet.validateHolderAccessToken(ctx, tokenResponse);
            assertNotNull(accessToken, "Token endpoint must return an access token");

            String credentialIdentifier = ctx.getAuthorizedCredentialIdentifier();
            assertNotNull(credentialIdentifier, "Token response must authorize one credential identifier");

            List<JWK> proofJwks = proofKeys.stream()
                    .map(key -> {
                        JWK jwk = JWKBuilder.create().ec(key.getPublicKey());
                        jwk.setKeyId(key.getKid());
                        jwk.setAlgorithm(key.getAlgorithm());
                        return jwk;
                    })
                    .toList();
            String cNonce = getCNonce();
            String attestationJwt = createCompleteFlowAttestationJwt(attestationKey,
                    attestationCertificateChain, proofJwks, cNonce);
            Proofs proofs;
            if (JWT.equals(proofType)) {
                String credentialIssuer = wallet.getIssuerMetadata(ctx).getCredentialIssuer();
                List<String> jwtProofs = proofSigners.stream()
                        .map(proofKey -> generateJwtProofWithKeyAttestation(
                                credentialIssuer, proofKey, attestationJwt, cNonce))
                        .toList();
                proofs = new Proofs().setJwt(jwtProofs);
            } else if (ATTESTATION.equals(proofType)) {
                proofs = new Proofs().setAttestation(List.of(attestationJwt));
            } else {
                throw new IllegalArgumentException("Unsupported proof type: " + proofType);
            }

            Oid4vcCredentialResponse response = wallet.credentialRequest(ctx, accessToken)
                    .credentialIdentifier(credentialIdentifier)
                    .proofs(proofs)
                    .send();
            assertEquals(Response.Status.OK.getStatusCode(), response.getStatusCode(),
                    "Credential endpoint rejected " + proofType + " proof: " + response.getErrorDescription());

            assertSdJwtBoundToProofKeys(response.getCredentialResponse(), proofKeys);
        } finally {
            if (credentialCreated) {
                credentialsResource.revokeCredential(keyAttestationCredentialScope.getName());
            }
            clientResource.removeOptionalClientScope(keyAttestationCredentialScope.getId());
        }
    }

    private static String createCompleteFlowAttestationJwt(KeyWrapper attestationKey,
                                                           List<X509Certificate> certificateChain,
                                                           List<JWK> proofJwks,
                                                           String cNonce) {
        KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
        long now = Time.currentTime();
        payload.setIat(now);
        payload.setExp(now + 3600);
        payload.setNonce(cNonce);
        payload.setAttestedKeys(proofJwks);
        payload.setKeyStorage(List.of(KeyAttestationResistanceLevels.MODERATE));
        payload.setUserAuthentication(List.of(KeyAttestationResistanceLevels.MODERATE));
        payload.setStatus(Map.of("status", "valid"));

        JWSBuilder builder = new JWSBuilder().type(AttestationValidatorUtil.ATTESTATION_JWT_TYP);
        if (certificateChain == null) {
            builder.kid(attestationKey.getKid());
        } else {
            builder.x5c(certificateChain);
        }
        return builder.jsonContent(payload).sign(new ECDSASignatureSignerContext(attestationKey));
    }

    private static void assertSdJwtBoundToProofKeys(CredentialResponse response, List<KeyWrapper> proofKeys) {
        assertNotNull(response, "Credential response body must be present");
        assertNotNull(response.getCredentials(), "Credentials array must be present");
        assertEquals(proofKeys.size(), response.getCredentials().size(),
                "One credential must be issued per attested key");

        for (int i = 0; i < proofKeys.size(); i++) {
            Object credential = response.getCredentials().get(i).getCredential();
            assertNotNull(credential, "Issued credential must be present");
            SdJwtVP sdJwt = SdJwtVP.of(credential.toString());
            var cnf = sdJwt.getIssuerSignedJWT().getPayload().get(CLAIM_NAME_CNF);
            assertNotNull(cnf, "Issued SD-JWT must contain the cnf holder-binding claim");
            var boundJwkNode = cnf.get(CLAIM_NAME_JWK);
            assertNotNull(boundJwkNode, "SD-JWT cnf claim must contain a jwk");

            KeyWrapper proofKey = proofKeys.get(i);
            JWK boundJwk = JsonSerialization.mapper.convertValue(boundJwkNode, JWK.class);
            assertEquals(proofKey.getKid(), boundJwk.getKeyId(),
                    "SD-JWT must retain the attested proof key identifier");
            assertArrayEquals(proofKey.getPublicKey().getEncoded(),
                    JWKParser.create(boundJwk).toPublicKey().getEncoded(),
                    "SD-JWT holder binding must use the exact key from the proof");
        }
    }

    private static KeyWrapper getECKey(String keyId) {
        return OID4VCProofTestUtils.createEcKeyPair(keyId);
    }

    private static KeyWrapper getRSAKey(String keyId) {
        return OID4VCProofTestUtils.createRsaKeyPair(keyId);
    }

    private static VCIssuanceContext createVCIssuanceContext(KeycloakSession session) {
        VCIssuanceContext context = new VCIssuanceContext();
        KeyAttestationsRequired keyAttestationsRequired = new KeyAttestationsRequired();
        keyAttestationsRequired.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH,
                KeyAttestationResistanceLevels.MODERATE));
        ProofTypesSupported proofTypesSupported = ProofTypesSupported.parse(session, keyAttestationsRequired, List.of("ES256"));
        SupportedProofTypeData defaultJwtData = new SupportedProofTypeData(List.of("ES256"), keyAttestationsRequired);
        proofTypesSupported.getSupportedProofTypes().putIfAbsent(JWT, defaultJwtData);
        proofTypesSupported.getSupportedProofTypes().putIfAbsent(ATTESTATION, defaultJwtData);

        SupportedCredentialConfiguration config = new SupportedCredentialConfiguration()
                .setFormat(VCFormat.SD_JWT_VC)
                .setVct("https://credentials.example.com/test-credential")
                .setCryptographicBindingMethodsSupported(List.of("jwk"))
                .setProofTypesSupported(proofTypesSupported);

        context.setCredentialConfig(config)
                .setCredentialRequest(new CredentialRequest());
        return context;
    }

    private static VCIssuanceContext createVCIssuanceContextWithoutAttestation(KeycloakSession session) {
        VCIssuanceContext context = createVCIssuanceContext(session);
        context.getCredentialConfig()
                .getProofTypesSupported()
                .getSupportedProofTypes()
                .get(JWT)
                .setKeyAttestationsRequired(null);
        return context;
    }

    private static String createValidAttestationJwt(KeyWrapper attestationKey,
                                                    JWK proofJwk,
                                                    String cNonce) {
        return createValidAttestationJwt(attestationKey, List.of(proofJwk), cNonce,
                AttestationValidatorUtil.ATTESTATION_JWT_TYP);
    }

    private static String createValidAttestationJwt(KeyWrapper attestationKey,
                                                    List<JWK> proofJwks,
                                                    String cNonce,
                                                    String typ) {
        if (AttestationValidatorUtil.ATTESTATION_JWT_TYP.equals(typ)) {
            return OID4VCProofTestUtils.generateAttestationProof(
                    attestationKey,
                    cNonce,
                    proofJwks,
                    List.of(KeyAttestationResistanceLevels.HIGH),
                    List.of(KeyAttestationResistanceLevels.HIGH),
                    null
            );
        }

        // Keep support for non-default typ variants used by dedicated compatibility tests.
        KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
        long iat = System.currentTimeMillis() / 1000L;
        payload.setIat(iat);
        payload.setExp(iat + 3600);
        payload.setNonce(cNonce);
        payload.setAttestedKeys(proofJwks);
        payload.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH));
        payload.setUserAuthentication(List.of(KeyAttestationResistanceLevels.HIGH));

        return new JWSBuilder()
                .type(typ)
                .kid(attestationKey.getKid())
                .jsonContent(payload)
                .sign(new ECDSASignatureSignerContext(attestationKey));
    }

    private static String generateJwtProofWithKeyAttestation(KeycloakSession session,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        return generateJwtProofWithKeyAttestation(credentialIssuer, proofKey, attestationJwt, cNonce, false);
    }

    private static String generateJwtProofWithKeyAttestation(KeycloakSession session,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce,
                                                             boolean useKidHeader) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        return generateJwtProofWithKeyAttestation(credentialIssuer, proofKey, attestationJwt, cNonce, useKidHeader);
    }

    private static String generateJwtProofWithKeyAttestation(String credentialIssuer,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce) {
        return generateJwtProofWithKeyAttestation(credentialIssuer, proofKey, attestationJwt, cNonce, false);
    }

    private static String generateJwtProofWithKeyAttestation(KeycloakSession session,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce,
                                                             String kidHeader) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        return generateJwtProofWithKeyAttestation(credentialIssuer, proofKey, attestationJwt, cNonce, kidHeader);
    }

    private static String generateJwtProofWithKeyAttestation(String credentialIssuer,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce,
                                                             boolean useKidHeader) {
        return generateJwtProofWithKeyAttestation(credentialIssuer, proofKey, attestationJwt, cNonce,
                useKidHeader ? proofKey.getKid() : null);
    }

    private static String generateJwtProofWithKeyAttestation(String credentialIssuer,
                                                             KeyWrapper proofKey,
                                                             String attestationJwt,
                                                             String cNonce,
                                                             String kidHeader) {
        try {
            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            AccessToken token = new AccessToken();
            token.addAudience(credentialIssuer);
            token.setNonce(cNonce);
            token.issuedNow();

            Map<String, Object> header = new HashMap<>();
            header.put("alg", proofKey.getAlgorithm());
            header.put("typ", JwtProofValidator.PROOF_JWT_TYP);
            if (kidHeader != null) {
                header.put("kid", kidHeader);
            } else {
                header.put("jwk", proofJwk);
            }
            header.put("key_attestation", attestationJwt);

            return new JWSBuilder() {
                @Override
                protected String encodeHeader(String sigAlgName) {
                    try {
                        return Base64Url.encode(JsonSerialization.writeValueAsBytes(header));
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to encode header", e);
                    }
                }
            }.jsonContent(token).sign(new ECDSASignatureSignerContext(proofKey));
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate JWT proof with key attestation", e);
        }
    }

    private static String generateJwtProofWithJwkAndKid(KeycloakSession session, KeyWrapper proofKey, String cNonce) {
        try {
            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            AccessToken token = new AccessToken();
            String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
            token.addAudience(credentialIssuer);
            token.setNonce(cNonce);
            token.issuedNow();

            return new JWSBuilder()
                    .type(JwtProofValidator.PROOF_JWT_TYP)
                    .kid(proofKey.getKid())
                    .jwk(proofJwk)
                    .jsonContent(token)
                    .sign(new ECDSASignatureSignerContext(proofKey));
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate JWT proof with both jwk and kid", e);
        }
    }

    private static String generateJwtProofWithoutKeyAttestation(KeycloakSession session, KeyWrapper proofKey, String cNonce) {
        try {
            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            AccessToken token = new AccessToken();
            String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
            token.addAudience(credentialIssuer);
            token.setNonce(cNonce);
            token.issuedNow();

            // Build header manually to avoid JWSBuilder automatically adding kid from the signer,
            // which would trigger the kid/jwk/x5c mutual exclusivity check before the attestation check.
            Map<String, Object> header = new HashMap<>();
            header.put("alg", proofKey.getAlgorithm());
            header.put("typ", JwtProofValidator.PROOF_JWT_TYP);
            header.put("jwk", proofJwk);

            return new JWSBuilder() {
                @Override
                protected String encodeHeader(String sigAlgName) {
                    try {
                        return Base64Url.encode(JsonSerialization.writeValueAsBytes(header));
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to encode header", e);
                    }
                }
            }.jsonContent(token).sign(new ECDSASignatureSignerContext(proofKey));
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate JWT proof without key attestation", e);
        }
    }

    private static String generateJwtProofWithX5c(KeycloakSession session, KeyWrapper proofKey,
                                                  X509Certificate cert, String cNonce) {
        try {
            AccessToken token = new AccessToken();
            String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
            token.addAudience(credentialIssuer);
            token.setNonce(cNonce);
            token.issuedNow();

            return new JWSBuilder()
                    .type(JwtProofValidator.PROOF_JWT_TYP)
                    .x5c(List.of(cert))
                    .jsonContent(token)
                    .sign(new ECDSASignatureSignerContext(proofKey));
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate JWT proof with x5c", e);
        }
    }

    private static KeyAttestationJwtBody createAttestationPayload(JWK proofJwk, String cNonce) {
        KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
        long iat = TIME_PROVIDER.currentTimeSeconds();
        payload.setIat(iat);
        payload.setExp(iat + 3600);
        payload.setNonce(cNonce);
        payload.setAttestedKeys(List.of(proofJwk));
        payload.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH));
        payload.setUserAuthentication(List.of(KeyAttestationResistanceLevels.HIGH));
        return payload;
    }

    private static void runAttestationWithValidResistanceLevels(KeycloakSession session, String cNonce) throws VCIssuerException {
        try {
            KeyWrapper attestationKey = getECKey("attestationKey");
            KeyWrapper proofKey = getECKey("proofKey");

            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            String attestationJwt = OID4VCProofTestUtils.generateAttestationProof(
                    attestationKey,
                    cNonce,
                    List.of(proofJwk),
                    List.of(
                            KeyAttestationResistanceLevels.HIGH,
                            KeyAttestationResistanceLevels.MODERATE
                    ),
                    List.of(
                            KeyAttestationResistanceLevels.ENHANCED_BASIC,
                            KeyAttestationResistanceLevels.BASIC
                    ),
                    null
            );

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            KeyAttestationsRequired attestationRequirements = new KeyAttestationsRequired();
            attestationRequirements.setKeyStorage(List.of(
                    KeyAttestationResistanceLevels.HIGH,
                    KeyAttestationResistanceLevels.MODERATE,
                    KeyAttestationResistanceLevels.ENHANCED_BASIC
            ));
            attestationRequirements.setUserAuthentication(List.of(
                    KeyAttestationResistanceLevels.BASIC,
                    KeyAttestationResistanceLevels.ENHANCED_BASIC
            ));

            vcIssuanceContext.getCredentialConfig()
                    .getProofTypesSupported()
                    .getSupportedProofTypes()
                    .get(JWT)
                    .setKeyAttestationsRequired(attestationRequirements);

            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));

            AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                    Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
            );

            AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);
            List<JWK> attestedKeys = validator.validateProof(vcIssuanceContext);

            assertNotNull(attestedKeys, "Attested keys should not be null");
            assertEquals(1, attestedKeys.size(), "Should contain exactly one attested key");
            assertEquals(proofKey.getKid(), attestedKeys.get(0).getKeyId(),
                    "Attested key ID should match proof key ID");
        } catch (Exception e) {
            LOGGER.error("Validation failed with valid resistance levels", e);
            fail("Test should not throw exception: " + e.getMessage());
        }
    }

    private static void runValidAttestationProofTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");

        attestationKey.setKid("attestationKey");
        attestationKey.setAlgorithm("ES256");
        proofKey.setKid("proofKey");
        proofKey.setAlgorithm("ES256");

        JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
        proofJwk.setKeyId(proofKey.getKid());
        proofJwk.setAlgorithm(proofKey.getAlgorithm());

        String attestationJwt = createValidAttestationJwt(attestationKey, proofJwk, cNonce);
        String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce);
        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        JWK attestationJwk = JWKBuilder.create().ec(attestationKey.getPublicKey());
        attestationJwk.setKeyId(attestationKey.getKid());

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), attestationJwk)
        );

        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);
        List<JWK> attestedKeys = validator.validateProof(vcIssuanceContext);

        assertNotNull(attestedKeys, "Attested keys should not be null");
        assertEquals(1, attestedKeys.size(), "Should contain exactly one attested key");
        assertEquals(proofKey.getKid(), attestedKeys.get(0).getKeyId(),
                "Attested key ID should match proof key ID");
    }

    private static void runInvalidAttestationProofTest(KeycloakSession session) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        String invalidAttestationJwt = "invalid.jwt.token";

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(invalidAttestationJwt)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey())));
        AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);

        assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext),
                "Expected VCIssuerException to be thrown");
    }

    private static void runValidJwtProofWithKeyAttestationTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");
        JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
        proofJwk.setKeyId(proofKey.getKid());
        proofJwk.setAlgorithm(proofKey.getAlgorithm());

        String attestationJwt = createValidAttestationJwt(attestationKey, proofJwk, cNonce);
        String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce);

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
        );
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        List<JWK> attestedKeys = validator.validateProof(vcIssuanceContext);
        assertNotNull(attestedKeys);
        assertFalse(attestedKeys.isEmpty());
        assertEquals(1, vcIssuanceContext.getVerifiedCNonces().size());
        assertTrue(vcIssuanceContext.getVerifiedCNonces().containsKey(cNonce));
    }

    private static void runInvalidJwtProofWithKeyAttestationTest(KeycloakSession session) throws VCIssuerException {
        KeyWrapper attestationKey = getECKey("attestationKey");
        String invalidJwtProof = "invalid.jwt.token";

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(invalidJwtProof)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey())));
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        validator.validateProof(vcIssuanceContext);
    }

    private static void runValidKidJwtProofWithKeyAttestationTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");

        JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
        proofJwk.setKeyId(proofKey.getKid());
        proofJwk.setAlgorithm(proofKey.getAlgorithm());

        String attestationJwt = createValidAttestationJwt(attestationKey, proofJwk, cNonce);
        String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce, true);

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
        );
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        List<JWK> validatedKeys = validator.validateProof(vcIssuanceContext);
        assertNotNull(validatedKeys);
        assertEquals(1, validatedKeys.size());
        assertEquals(proofKey.getKid(), validatedKeys.get(0).getKeyId());
    }

    private static void runJwtProofWithKeyAttestationMustContainProofKeyTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");
        KeyWrapper differentKey = getECKey("differentKey");

        JWK differentJwk = JWKBuilder.create().ec(differentKey.getPublicKey());
        differentJwk.setKeyId(differentKey.getKid());
        differentJwk.setAlgorithm(differentKey.getAlgorithm());

        String attestationJwt = createValidAttestationJwt(attestationKey, differentJwk, cNonce);
        String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce);

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
        );
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext),
                "Expected proof key mismatch against attested_keys to fail");
    }

    private static void runProofKeyIndexZeroEnforcesFirstAttestedKey(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper firstProofKey = getECKey("firstProofKey");
        KeyWrapper secondProofKey = getECKey("secondProofKey");

        String attestationJwt = createValidAttestationJwt(attestationKey,
                List.of(toJwk(firstProofKey), toJwk(secondProofKey)), cNonce,
                AttestationValidatorUtil.ATTESTATION_JWT_TYP);

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
        );
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        VCIssuerException exception = assertThrows(VCIssuerException.class,
                () -> validator.validateProof(proofContextWithRequiredKeyIndex(session, secondProofKey,
                        attestationJwt, cNonce)));
        assertEquals(ErrorType.INVALID_PROOF, exception.getErrorType());
        assertEquals("JWT proof key is not attested_keys[0], it is at index 1", exception.getMessage());

        List<JWK> validatedKeys = validator.validateProof(
                proofContextWithRequiredKeyIndex(session, firstProofKey, attestationJwt, cNonce));
        assertEquals(2, validatedKeys.size(), "All attested keys should be returned");
        assertEquals(firstProofKey.getKid(), validatedKeys.get(0).getKeyId());
        assertEquals(secondProofKey.getKid(), validatedKeys.get(1).getKeyId());
    }

    private static void runKidIndexJwtProofWithKeyAttestationTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper firstProofKey = getECKey("firstProofKey");
        KeyWrapper secondProofKey = getECKey("secondProofKey");

        String attestationJwt = createValidAttestationJwt(attestationKey,
                List.of(toJwk(firstProofKey), toJwk(secondProofKey)), cNonce,
                AttestationValidatorUtil.ATTESTATION_JWT_TYP);

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey())));
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(
                generateJwtProofWithKeyAttestation(session, firstProofKey, attestationJwt, cNonce, "0"))));

        List<JWK> validatedKeys = validator.validateProof(vcIssuanceContext);
        assertEquals(2, validatedKeys.size());
        assertEquals(firstProofKey.getKid(), validatedKeys.get(0).getKeyId());
        assertEquals(secondProofKey.getKid(), validatedKeys.get(1).getKeyId());

        // The proof is signed by the key at the position given in kid, so the signature also proves the resolution.
        VCIssuanceContext secondPosition = createVCIssuanceContext(session);
        secondPosition.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(
                generateJwtProofWithKeyAttestation(session, secondProofKey, attestationJwt, cNonce, "1"))));

        List<JWK> keysFromSecondPosition = validator.validateProof(secondPosition);
        assertEquals(2, keysFromSecondPosition.size());
        assertEquals(firstProofKey.getKid(), keysFromSecondPosition.get(0).getKeyId());
        assertEquals(secondProofKey.getKid(), keysFromSecondPosition.get(1).getKeyId());

        VCIssuanceContext outOfRange = createVCIssuanceContext(session);
        outOfRange.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(
                generateJwtProofWithKeyAttestation(session, firstProofKey, attestationJwt, cNonce, "2"))));

        VCIssuerException exception = assertThrows(VCIssuerException.class,
                () -> validator.validateProof(outOfRange));
        assertEquals(ErrorType.INVALID_PROOF, exception.getErrorType());
        assertEquals("No attested key found matching kid: 2", exception.getMessage());
    }

    private static VCIssuanceContext proofContextWithRequiredKeyIndex(KeycloakSession session,
                                                                      KeyWrapper proofKey,
                                                                      String attestationJwt,
                                                                      String cNonce) {
        VCIssuanceContext context = createVCIssuanceContext(session);
        context.getCredentialConfig().setRequiredProofKeyIndex(0);
        context.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(
                generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce))));
        return context;
    }

    private static CredentialScopeModel requireJwtCredentialScope(KeycloakSession session) {
        RealmModel realm = session.getContext().getRealm();
        return Optional.ofNullable(CredentialScopeUtils.findCredentialScopeModelByName(
                        realm, realm::getClientScopesStream, jwtTypeCredentialScopeName))
                .orElseThrow(() -> new IllegalStateException(
                        "No such credential scope: " + jwtTypeCredentialScopeName));
    }

    private static void runJwtProofWithJwkAndKidHeadersIsRejectedTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");

        String jwtProof = generateJwtProofWithJwkAndKid(session, proofKey, cNonce);

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
        );
        JwtProofValidator validator = new JwtProofValidator(session, keyResolver);

        VCIssuerException e = assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext));
        assertTrue(e.getMessage().contains("mutually exclusive"),
                "Expected mutual exclusivity validation error but got: " + e.getMessage());
    }

    private static void runValidSelfSignedX5cJwtProofWithoutAttestationTest(KeycloakSession session, String cNonce) {
        try {
            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
            keyGen.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair keyPair = keyGen.generateKeyPair();
            X509Certificate selfSignedCertificate = CertificateUtils.generateV1SelfSignedCertificate(
                    keyPair, "Untrusted JWT Proof");

            KeyWrapper proofKey = new KeyWrapper();
            proofKey.setPrivateKey(keyPair.getPrivate());
            proofKey.setPublicKey(keyPair.getPublic());
            proofKey.setAlgorithm("ES256");
            proofKey.setType(KeyType.EC);
            // Keep kid unset for this test so header contains only x5c (mutual exclusivity with kid/jwk).
            proofKey.setKid(null);

            String jwtProof = generateJwtProofWithX5c(session, proofKey, selfSignedCertificate, cNonce);

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContextWithoutAttestation(session);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

            JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
            List<JWK> validatedKeys = validator.validateProof(vcIssuanceContext);

            assertNotNull(validatedKeys, "Validated keys should not be null");
            assertEquals(1, validatedKeys.size(), "Expected single validated key");
        } catch (Exception e) {
            throw new RuntimeException("x5c JWT proof validation failed", e);
        }
    }

    private static void runJwtProofMissingIssuerForClientBoundFlowAllowedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce, null,
                null, null, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        List<JWK> validatedKeys = validator.validateProof(context);
        assertNotNull(validatedKeys);
        assertEquals(1, validatedKeys.size());
    }

    private static void runJwtProofWithWrongIssuerForClientBoundFlowRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce,
                "wrong-client-id", null, null, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runJwtProofWithIssuerInAnonymousFlowRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce,
                OID4VCIssuerTestBase.OID4VCI_CLIENT_ID, null, null, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(null);

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runJwtProofWithMultipleAudiencesRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(
                List.of(credentialIssuer, "https://unrelated.example"), cNonce, OID4VCIssuerTestBase.OID4VCI_CLIENT_ID,
                null, null, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runJwtProofWithFutureIatRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        long now = System.currentTimeMillis() / 1000L;
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce,
                OID4VCIssuerTestBase.OID4VCI_CLIENT_ID, now + 120, null, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runJwtProofWithExpiredExpRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        long now = System.currentTimeMillis() / 1000L;
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce,
                OID4VCIssuerTestBase.OID4VCI_CLIENT_ID, now, now - 1, null);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runJwtProofWithoutKeyAttestationWhenRequiredIsRejected(KeycloakSession session, String cNonce) {
        try {
            KeyWrapper proofKey = getECKey("proofKey");

            // Create context and add attestation requirements to the JWT proof type
            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            KeyAttestationsRequired requirements = new KeyAttestationsRequired();
            requirements.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH));
            vcIssuanceContext.getCredentialConfig()
                    .getProofTypesSupported()
                    .getSupportedProofTypes()
                    .get(JWT)
                    .setKeyAttestationsRequired(requirements);

            // Generate a valid JWT proof WITHOUT key_attestation header
            String jwtProof = generateJwtProofWithoutKeyAttestation(session, proofKey, cNonce);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

            JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));

            VCIssuerException e = assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext));
            assertTrue(e.getMessage().contains("key_attestation"),
                    "Expected error about missing key_attestation but got: " + e.getMessage());
        } catch (Exception e) {
            throw new RuntimeException("Test for missing key_attestation when required failed", e);
        }
    }

    private static void runJwtProofWithFutureNbfRejectedTest(KeycloakSession session, String cNonce) {
        String credentialIssuer = OID4VCIssuerWellKnownProvider.getIssuer(session.getContext());
        long now = System.currentTimeMillis() / 1000L;
        String jwtProof = OID4VCProofTestUtils.generateJwtProofWithClaims(List.of(credentialIssuer), cNonce,
                OID4VCIssuerTestBase.OID4VCI_CLIENT_ID, now, null, now + 120);

        VCIssuanceContext context = createVCIssuanceContextWithoutAttestation(session);
        context.setCredentialRequest(new CredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof))));
        context.setAuthResult(new AuthenticationManager.AuthResult(null, null,
                new AccessToken().issuedFor(OID4VCIssuerTestBase.OID4VCI_CLIENT_ID), null));

        JwtProofValidator validator = new JwtProofValidator(session, new StaticAttestationKeyResolver(Map.of()));
        assertThrows(VCIssuerException.class, () -> validator.validateProof(context));
    }

    private static void runInvalidAttestationSignatureTest(KeycloakSession session, String cNonce) {
        KeyWrapper attestationKey = getECKey("attestationKey");
        KeyWrapper proofKey = getECKey("proofKey");
        JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());

        KeyWrapper unrelatedKey = getECKey("unrelatedKey");
        String invalidAttestationJwt = new JWSBuilder()
                .type(AttestationValidatorUtil.ATTESTATION_JWT_TYP)
                .jwk(JWKBuilder.create().ec(attestationKey.getPublicKey()))
                .jsonContent(createAttestationPayload(proofJwk, cNonce))
                .sign(new ECDSASignatureSignerContext(unrelatedKey));

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(invalidAttestationJwt)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey())));
        AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);

        assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext),
                "Expected VCIssuerException to be thrown");
    }

    private static void runMissingRequiredAttestationClaimsTest(KeycloakSession session) {
        KeyWrapper attestationKey = getECKey("attestationKey");

        Map<String, Object> incompletePayload = new HashMap<>();
        incompletePayload.put("iat", TIME_PROVIDER.currentTimeSeconds());

        String invalidAttestationJwt = new JWSBuilder()
                .type(AttestationValidatorUtil.ATTESTATION_JWT_TYP)
                .jwk(JWKBuilder.create().ec(attestationKey.getPublicKey()))
                .jsonContent(incompletePayload)
                .sign(new ECDSASignatureSignerContext(attestationKey));

        VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
        vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(invalidAttestationJwt)));

        AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey())));
        AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);

        assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext),
                "Expected VCIssuerException to be thrown");
    }

    private static void runAttestationWithMultipleAttestedKeys(KeycloakSession session, String cNonce) {
        try {
            KeyWrapper attestationKey = getECKey("attestationKey");
            KeyWrapper proofKey1 = getECKey("proofKey1");
            KeyWrapper proofKey2 = getECKey("proofKey2");

            JWK proofJwk1 = JWKBuilder.create().ec(proofKey1.getPublicKey());
            proofJwk1.setKeyId(proofKey1.getKid());
            proofJwk1.setAlgorithm(proofKey1.getAlgorithm());

            JWK proofJwk2 = JWKBuilder.create().ec(proofKey2.getPublicKey());
            proofJwk2.setKeyId(proofKey2.getKid());
            proofJwk2.setAlgorithm(proofKey2.getAlgorithm());

            String attestationJwt = OID4VCProofTestUtils.generateAttestationProof(
                    attestationKey,
                    cNonce,
                    List.of(proofJwk1, proofJwk2),
                    List.of(KeyAttestationResistanceLevels.HIGH),
                    List.of(KeyAttestationResistanceLevels.HIGH),
                    null
            );

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));

            AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                    Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
            );

            AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);
            List<JWK> attestedKeys = validator.validateProof(vcIssuanceContext);

            assertEquals(2, attestedKeys.size());
            assertTrue(attestedKeys.stream().anyMatch(k -> k.getKeyId().equals(proofJwk1.getKeyId())));
            assertTrue(attestedKeys.stream().anyMatch(k -> k.getKeyId().equals(proofJwk2.getKeyId())));
        } catch (Exception e) {
            LOGGER.error("Validation failed with exception: " + e.getMessage(), e);
            fail("Unexpected exception in test: " + e.getMessage());
        }
    }

    private static void runAttestationWithSelfSignedX5cCertificateChainIsRejected(KeycloakSession session,
                                                                                  String cNonce, String caCertificatePem) {
        try {
            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
            keyGen.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair keyPair = keyGen.generateKeyPair();

            X509Certificate cert = CertificateUtils.generateV1SelfSignedCertificate(keyPair, "Test Certificate");

            KeyWrapper signerKey = new KeyWrapper();
            signerKey.setPrivateKey(keyPair.getPrivate());
            signerKey.setPublicKey(keyPair.getPublic());
            signerKey.setAlgorithm("ES256");
            signerKey.setType(KeyType.EC);
            signerKey.setKid("test-cert-key");

            KeyWrapper proofKey = getECKey("proofKey");
            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
            payload.setNonce(cNonce);
            payload.setIat((long) TIME_PROVIDER.currentTimeSeconds());
            payload.setAttestedKeys(List.of(proofJwk));
            payload.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH));
            payload.setUserAuthentication(List.of(KeyAttestationResistanceLevels.HIGH));

            String attestationJwt = new JWSBuilder()
                    .type(AttestationValidatorUtil.ATTESTATION_JWT_TYP)
                    .x5c(List.of(cert))
                    .jsonContent(payload)
                    .sign(new ECDSASignatureSignerContext(signerKey));

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            X509Certificate trustAnchor = PemUtils.decodeCertificate(caCertificatePem);
            AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(Map.of(),
                    List.of(new X509TrustMaterial(Set.of(trustAnchor), List.of(TEST_ATTESTATION_EKU))));
            AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));
            assertThrows(VCIssuerException.class, () -> validator.validateProof(vcIssuanceContext),
                    "Expected self-signed x5c key attestation to be rejected");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void runAttestationWithX5cCertificateChain(KeycloakSession session, String cNonce,
                                                              String caCertificatePem, String leafCertificatePem, String leafPrivateKeyPem,
                                                              String proofType, boolean configureTrustProvider,
                                                              String requiredExtendedKeyUsage, boolean expectSuccess) {
        runAttestationWithPresentedX5cCertificates(session, cNonce, caCertificatePem,
                List.of(leafCertificatePem, caCertificatePem), leafPrivateKeyPem, proofType,
                configureTrustProvider, requiredExtendedKeyUsage, expectSuccess);
    }

    private static void runAttestationWithPresentedX5cCertificates(KeycloakSession session, String cNonce,
                                                                   String trustedCaCertificatePem,
                                                                   List<String> presentedCertificatePems,
                                                                   String leafPrivateKeyPem, String proofType,
                                                                   boolean configureTrustProvider,
                                                                   String requiredExtendedKeyUsage,
                                                                   boolean expectSuccess) {
        try {
            List<X509Certificate> presentedCertificates = presentedCertificatePems.stream()
                    .map(PemUtils::decodeCertificate)
                    .toList();
            X509Certificate leafCert = presentedCertificates.get(0);

            if (configureTrustProvider) {
                configureTrustIdentityProvider(session.getContext().getRealm(), OID4VCI_ATTESTER_DEFAULT_TRUST_IDP_ALIAS,
                        DefaultTrustIdentityProviderFactory.PROVIDER_ID,
                        Map.of(
                                DefaultTrustIdentityProviderConfig.USE_X509, "true",
                                DefaultTrustIdentityProviderConfig.TRUSTED_CERTIFICATES, trustedCaCertificatePem,
                                DefaultTrustIdentityProviderConfig.REQUIRED_EXTENDED_KEY_USAGES,
                                requiredExtendedKeyUsage));
            }

            KeyWrapper signerKey = new KeyWrapper();
            signerKey.setPrivateKey(PemUtils.decodePrivateKey(leafPrivateKeyPem));
            signerKey.setPublicKey(leafCert.getPublicKey());
            signerKey.setAlgorithm("ES256");
            signerKey.setType(KeyType.EC);
            signerKey.setKid(null);

            KeyWrapper proofKey = getECKey("proofKey");
            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
            payload.setNonce(cNonce);
            long iat = Time.currentTime();
            payload.setIat(iat);
            payload.setExp(iat + 3600);
            payload.setAttestedKeys(List.of(proofJwk));
            payload.setKeyStorage(List.of(KeyAttestationResistanceLevels.HIGH));
            payload.setUserAuthentication(List.of(KeyAttestationResistanceLevels.HIGH));

            String attestationJwt = new JWSBuilder()
                    .type(AttestationValidatorUtil.ATTESTATION_JWT_TYP)
                    .x5c(presentedCertificates)
                    .jsonContent(payload)
                    .sign(new ECDSASignatureSignerContext(signerKey));

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            if (!expectSuccess) {
                assertThrows(VCIssuerException.class,
                        () -> validateX5cKeyAttestation(session, vcIssuanceContext, proofKey, attestationJwt,
                                cNonce, proofType),
                        "Attestation certificate policy must fail closed");
                return;
            }

            List<JWK> attestedKeys = validateX5cKeyAttestation(session, vcIssuanceContext, proofKey,
                    attestationJwt, cNonce, proofType);
            assertNotNull(attestedKeys, "Attested keys should not be null");
            assertEquals(1, attestedKeys.size(), "Should contain exactly one attested key");
            assertEquals(proofKey.getKid(), attestedKeys.get(0).getKeyId(),
                    "Attested key ID should match proof key ID");
        } catch (Exception e) {
            throw new RuntimeException("x5c key attestation trusted chain test failed", e);
        }
    }

    private static List<JWK> validateX5cKeyAttestation(KeycloakSession session,
                                                       VCIssuanceContext vcIssuanceContext,
                                                       KeyWrapper proofKey, String attestationJwt,
                                                       String cNonce, String proofType) {
        AttestationKeyResolver keyResolver = new TrustedAttestationKeyResolver(session);
        if (JWT.equals(proofType)) {
            String jwtProof = generateJwtProofWithKeyAttestation(session, proofKey, attestationJwt, cNonce);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));
            return new JwtProofValidator(session, keyResolver).validateProof(vcIssuanceContext);
        }
        if (ATTESTATION.equals(proofType)) {
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));
            return new AttestationProofValidator(session, keyResolver).validateProof(vcIssuanceContext);
        }
        throw new IllegalArgumentException("Unsupported proof type: " + proofType);
    }

    private static void runAttestationWithInvalidResistanceLevels(KeycloakSession session, String cNonce) throws VCIssuerException {
        try {
            KeyWrapper attestationKey = getECKey("attestationKey");
            KeyWrapper proofKey = getECKey("proofKey");

            JWK proofJwk = JWKBuilder.create().ec(proofKey.getPublicKey());
            proofJwk.setKeyId(proofKey.getKid());
            proofJwk.setAlgorithm(proofKey.getAlgorithm());

            String attestationJwt = OID4VCProofTestUtils.generateAttestationProof(
                    attestationKey,
                    cNonce,
                    List.of(proofJwk),
                    List.of("INVALID_LEVEL"),
                    null,
                    null
            );

            VCIssuanceContext vcIssuanceContext = createVCIssuanceContext(session);
            vcIssuanceContext.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));

            AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                    Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
            );

            new AttestationProofValidator(session, keyResolver).validateProof(vcIssuanceContext);
            fail("Expected VCIssuerException for invalid resistance level");
        } catch (VCIssuerException e) {
            throw e;
        } catch (Exception e) {
            fail("Unexpected exception: " + e.getMessage());
        }
    }

    private static void runAttestationWithMissingAttestedKeys(KeycloakSession session, String cNonce) {
        try {
            KeyWrapper attestationKey = getECKey("attestationKey");

            KeyAttestationJwtBody payload = new KeyAttestationJwtBody();
            payload.setIat((long) TIME_PROVIDER.currentTimeSeconds());
            payload.setNonce(cNonce);
            // Intentionally omit attested_keys

            String attestationJwt = new JWSBuilder()
                    .type(AttestationValidatorUtil.ATTESTATION_JWT_TYP)
                    .kid(attestationKey.getKid())
                    .jsonContent(payload)
                    .sign(new ECDSASignatureSignerContext(attestationKey));

            VCIssuanceContext context = createVCIssuanceContext(session);
            context.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));

            AttestationKeyResolver keyResolver = new StaticAttestationKeyResolver(
                    Map.of(attestationKey.getKid(), JWKBuilder.create().ec(attestationKey.getPublicKey()))
            );

            AttestationProofValidator validator = new AttestationProofValidator(session, keyResolver);
            validator.validateProof(context);
            fail("Expected VCIssuerException for missing attested_keys");
        } catch (VCIssuerException e) {
            assertEquals("key_storage is required but was missing.", e.getMessage(),
                    "Expected error about missing keys but got: " + e.getMessage());
        } catch (Exception e) {
            fail("Unexpected exception: " + e.getMessage());
        }
    }

    private static List<JWK> runAttestationProofValidationWithDefaultKeyResolver(
            KeycloakSession session, String attestationJwt) {
        VCIssuanceContext context = createVCIssuanceContext(session);
        context.getCredentialRequest().setProofs(new Proofs().setAttestation(List.of(attestationJwt)));

        AttestationProofValidator validator = new AttestationProofValidatorFactory().create(session);
        return validator.validateProof(context);
    }

    private static List<JWK> runJwtAttestationProofValidationWithDefaultKeyResolver(
            KeycloakSession session, String jwtProof) {
        VCIssuanceContext context = createVCIssuanceContext(session);
        context.getCredentialRequest().setProofs(new Proofs().setJwt(List.of(jwtProof)));

        JwtProofValidator validator = new JwtProofValidatorFactory().create(session);
        return validator.validateProof(context);
    }
}
