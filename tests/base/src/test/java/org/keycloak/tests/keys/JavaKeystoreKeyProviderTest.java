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

package org.keycloak.tests.keys;

import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Date;

import jakarta.ws.rs.core.Response;

import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.CertificateUtils;
import org.keycloak.common.util.KeystoreUtil;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyStatus;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jws.AlgorithmType;
import org.keycloak.keys.Attributes;
import org.keycloak.keys.DefaultKeyManager;
import org.keycloak.keys.JavaKeystoreKeyProviderFactory;
import org.keycloak.keys.KeyProvider;
import org.keycloak.models.KeyManager;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.KeysMetadataRepresentation;
import org.keycloak.representations.idm.KeysMetadataRepresentation.KeyMetadataRepresentation;
import org.keycloak.testframework.annotations.InjectCryptoHelper;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.annotations.TestSetup;
import org.keycloak.testframework.crypto.CryptoHelper;
import org.keycloak.testframework.crypto.KeystoreInfo;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.KeyUtils;
import org.keycloak.testsuite.util.saml.SamlConstants;

import org.apache.commons.io.FileUtils;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@KeycloakIntegrationTest(config = JavaKeystoreKeyProviderTest.JavaKeystoreVaultConfig.class)
public class JavaKeystoreKeyProviderTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectCryptoHelper
    CryptoHelper cryptoHelper;

    public static File folder;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectOAuthClient
    OAuthClient oAuthClient;

    protected Logger log = Logger.getLogger(this.getClass());

    private String keyAlgorithm;

    private KeystoreInfo generatedKeystore;

    @TestSetup
    public void configureTestRealm() throws IOException {
        String kcHome = runOnServer.fetchString(session -> System.getProperty("kc.home.dir"));
        Path path = Paths.get(kcHome).normalize().resolve("data").resolve(realm.getName());
        if (!Files.exists(path)) {
            Files.createDirectory(path);
        }
        folder = path.toFile();
    }

    @AfterAll
    public static void afterAll() throws IOException {
        FileUtils.deleteDirectory(folder);
    }

    @Test
    public void createJksRSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.JKS, AlgorithmType.RSA, Algorithm.RS256, false);
    }

    @Test
    public void createPkcs12RSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.RSA, Algorithm.RS256, true);
    }

    @Test
    public void createBcfksRSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.RSA, Algorithm.RS256, false);
    }

    @Test
    public void createJksECDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.JKS, AlgorithmType.ECDSA, Algorithm.ES256, true);
    }

    @Test
    public void createPkcs12ECDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.ECDSA, Algorithm.ES256, false);
    }

    @Test
    public void createBcfksECDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.ECDSA, Algorithm.ES256, true);
    }

    @Test
    public void createJksECDSAECDHES() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.JKS, AlgorithmType.ECDSA, Algorithm.ECDH_ES, true);
    }

    @Test
    public void createPkcs12ECDSAECDHESA192KW() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.ECDSA, Algorithm.ECDH_ES_A192KW, false);
    }

    @Test
    public void createBcfksECDSAECDHESA256KW() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.ECDSA, Algorithm.ECDH_ES_A256KW, true);
    }

    @Test
    public void createBcfksAES() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.AES, Algorithm.AES, false);
    }

    @Test
    public void createHMAC() throws Exception {
        // BC provider fails storing HMAC in BCFKS (although BCFIPS works)
        createSuccess(cryptoHelper.isFips() ? KeystoreUtil.KeystoreFormat.BCFKS : KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.HMAC, Algorithm.HS256, true);
    }

    @Test
    public void testKidDoesNotChangeOnComponentUpdate() throws Exception {
        KeystoreUtil.KeystoreFormat keystoreType = cryptoHelper.isFips() ? KeystoreUtil.KeystoreFormat.BCFKS : KeystoreUtil.KeystoreFormat.PKCS12;
        cryptoHelper.keystore().assumeKeystoreTypeSupported(keystoreType);
        generateKeystore(keystoreType, AlgorithmType.HMAC, Algorithm.HS256);

        // Record the KID assigned at creation time
        ComponentRepresentation rep = createRep(KeycloakModelUtils.generateId(), 100, Algorithm.HS256);
        Response response = realm.admin().components().add(rep);
        rep.setId(ApiUtil.getCreatedId(response));
        String providerId = rep.getId();
        realm.cleanup().add(r -> r.components().component(providerId).remove());
        String expectedKid = getKeyKID(providerId);

        // Update the component (change priority), re-triggers validateConfiguration
        rep = realm.admin().components().component(providerId).toRepresentation();
        rep.getConfig().putSingle("priority", "200");
        realm.admin().components().component(providerId).update(rep);

        // Verify the KID did not change after the update
        assertEquals(expectedKid, getKeyKID(providerId));
    }

    @Test
    public void createJksEdDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.JKS, AlgorithmType.EDDSA, Algorithm.EdDSA, true);
    }

    @Test
    public void createPkcs12EdDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.EDDSA, Algorithm.EdDSA, true);
    }

    @Test
    public void createBcfksEdDSA() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.EDDSA, Algorithm.EdDSA, true);
    }

    @Test
    public void createPkcs12MlDsa44() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.MLDSA, Algorithm.ML_DSA_44, true);
    }

    @Test
    public void createPkcs12MlDsa65() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.MLDSA, Algorithm.ML_DSA_65, true);
    }

    @Test
    public void createJksMlDsa65() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.JKS, AlgorithmType.MLDSA, Algorithm.ML_DSA_65, true);
    }

    @Test
    public void createBcFksMlDsa65() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.BCFKS, AlgorithmType.MLDSA, Algorithm.ML_DSA_65, true);
    }

    @Test
    public void createPkcs12MlDsa87() throws Exception {
        createSuccess(KeystoreUtil.KeystoreFormat.PKCS12, AlgorithmType.MLDSA, Algorithm.ML_DSA_87, true);
    }

    private void createSuccess(KeystoreUtil.KeystoreFormat keystoreType, AlgorithmType algorithmType, String keyAlgorithm, boolean vault) throws Exception {
        if (algorithmType.equals(AlgorithmType.MLDSA)) {
            Assumptions.assumeFalse(cryptoHelper.isFips());
        }

        cryptoHelper.keystore().assumeKeystoreTypeSupported(keystoreType);
        generateKeystore(keystoreType, algorithmType, keyAlgorithm);

        long priority = System.currentTimeMillis();

        ComponentRepresentation rep = createRep("valid", priority, keyAlgorithm, vault? "${vault.keystore_password}" : "password");

        Response response = realm.admin().components().add(rep);
        String id = ApiUtil.getCreatedId(response);
        realm.cleanup().add(r -> r.components().component(id).remove());

        ComponentRepresentation createdRep = realm.admin().components().component(id).toRepresentation();
        assertEquals(6, createdRep.getConfig().size());
        assertEquals(Long.toString(priority), createdRep.getConfig().getFirst("priority"));
        assertEquals(vault? "${vault.keystore_password}" : ComponentRepresentation.SECRET_VALUE, createdRep.getConfig().getFirst("keystorePassword"));
        assertEquals(vault? "${vault.keystore_password}" : ComponentRepresentation.SECRET_VALUE, createdRep.getConfig().getFirst("keyPassword"));

        KeysMetadataRepresentation keys = realm.admin().keys().getKeyMetadata();

        KeysMetadataRepresentation.KeyMetadataRepresentation key = keys.getKeys().get(0);

        assertEquals(id, key.getProviderId());
        switch (algorithmType) {
            case RSA -> {
                assertEquals(algorithmType.name(), key.getType());
                PublicKey exp = PemUtils.decodePublicKey(generatedKeystore.getCertificateInfo().getPublicKey(), KeyType.RSA);
                PublicKey got = PemUtils.decodePublicKey(key.getPublicKey(), KeyType.RSA);
                assertEquals(exp, got);
                assertEquals(generatedKeystore.getCertificateInfo().getCertificate(), key.getCertificate());
            }
            case ECDSA -> {
                assertEquals("EC", key.getType());
                PublicKey exp = PemUtils.decodePublicKey(generatedKeystore.getCertificateInfo().getPublicKey(), KeyType.EC);
                PublicKey got = PemUtils.decodePublicKey(key.getPublicKey(), KeyType.EC);
                assertEquals(exp, got);
                assertEquals(generatedKeystore.getCertificateInfo().getCertificate(), key.getCertificate());
            }
            case AES, HMAC -> {
                assertEquals(KeyType.OCT, key.getType());
                assertEquals(keyAlgorithm, key.getAlgorithm());
            }
            case EDDSA -> {
                assertEquals(KeyType.OKP, key.getType());
                assertEquals(keyAlgorithm, key.getAlgorithm());
            }
            case MLDSA -> {
                assertEquals(KeyType.AKP, key.getType());
                assertEquals(keyAlgorithm, key.getAlgorithm());
                assertNotNull(key.getCertificate());
                final String kid = key.getKid();
                runOnServer.run(s -> {
                    KeyManager keyManager = new DefaultKeyManager(s);
                    KeyWrapper keyWrapper = keyManager.getKey(s.getContext().getRealm(), kid, KeyUse.SIG, keyAlgorithm);
                    Assertions.assertEquals(keyAlgorithm, keyWrapper.getAlgorithm());
                    Assertions.assertEquals(keyAlgorithm, keyWrapper.getPrivateKey().getAlgorithm());
                    Assertions.assertEquals(keyAlgorithm, keyWrapper.getPublicKey().getAlgorithm());
                });
                JWK jwk = Arrays.stream(oAuthClient.keys().getRealmKeys().getKeys()).filter(j -> j.getKeyId().equals(key.getKid())).findFirst().orElseThrow();
                assertEquals(KeyType.AKP, jwk.getKeyType());
                assertEquals(keyAlgorithm, jwk.getAlgorithm());
            }
        }

        assertEquals(priority, key.getProviderPriority());
        assertNotNull(key.getKid());
    }

    @Test
    public void invalidKeystore() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keystore", "nosuchfile");

        Response response = realm.admin().components().add(rep);
        assertError(response, "Failed to load keys. File not found on server.");
    }

    @Test
    public void invalidKeystoreOutsideKeystoreDirectories() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keystore", "/invalid");

        Response response = realm.admin().components().add(rep);
        assertError(response, "is not under the realm directory");
    }

    @Test
    public void invalidKeystoreOutsideKeystoreDirectoriesRelative() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keystore", "../invalid");

        Response response = realm.admin().components().add(rep);
        assertError(response, "is not under the realm directory");
    }

    @Test
    public void invalidKeystorePassword() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keystore", "invalid");

        Response response = realm.admin().components().add(rep);
        assertError(response, "Failed to load keys. File not found on server.");
    }

    @Test
    public void invalidKeyAlias() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keyAlias", "invalid");

        Response response = realm.admin().components().add(rep);
        assertError(response, "Alias invalid does not exists in the keystore.");
    }

    @Test
    public void invalidKeyPassword() throws Exception {
        KeystoreUtil.KeystoreFormat keystoreType = cryptoHelper.keystore().getPreferredKeystoreType();
        if (keystoreType == KeystoreUtil.KeystoreFormat.PKCS12) {
            // only the keyStore password is significant with PKCS12. Hence we need to test with different keystore type
            String[] supportedKsTypes = cryptoHelper.getExpectedSupportedKeyStoreTypes();
            if (supportedKsTypes.length <= 1) {
                Assertions.fail("Only PKCS12 type is supported, but invalidKeyPassword() scenario cannot be tested with it");
            }
            keystoreType = Enum.valueOf(KeystoreUtil.KeystoreFormat.class, supportedKsTypes[1]);
            log.infof("Fallback to keystore type '%s' for the invalidKeyPassword() test", keystoreType);
        }
        generateKeystore(keystoreType, AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);
        rep.getConfig().putSingle("keyPassword", "invalid");

        Response response = realm.admin().components().add(rep);
        Assertions.assertEquals(400, response.getStatus());
        assertError(response, "Failed to load keys. Key in the keystore cannot be recovered.");
    }

    @Test
    public void invalidKeyAlgorithmCreatedECButRegisteredRSA() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.ECDSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), Algorithm.RS256);

        Response response = realm.admin().components().add(rep);
        assertError(response, "Invalid RS256 key for alias keyalias. Algorithm is EC.");
    }

    @Test
    public void invalidKeyUsageForRS256() throws Exception {
        generateKeystore(cryptoHelper.keystore().getPreferredKeystoreType(), AlgorithmType.RSA, Algorithm.RS256);
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), Algorithm.RS256);
        rep.getConfig().putSingle(Attributes.KEY_USE, "enc");

        Response response = realm.admin().components().add(rep);
        assertError(response, "Invalid use enc for algorithm RS256.");
    }

    @Test
    public void invalidKeystoreExpiredCertificate() throws Exception {
        generateRSAExpiredCertificateStore(cryptoHelper.keystore().getPreferredKeystoreType());
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);

        Response response = realm.admin().components().add(rep);
        assertError(response, "Certificate error on server.");
    }

    @Test
    public void createKeystoreWithSingleNonSelfSignedCertificate() throws Exception {
        // A keystore whose only certificate is not self-signed (e.g. a leaf issued by an omitted CA) must be importable.
        generateNonSelfSignedCertificateStore(cryptoHelper.keystore().getPreferredKeystoreType());
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);

        Response response = realm.admin().components().add(rep);
        String id = ApiUtil.getCreatedId(response);
        realm.cleanup().add(r -> r.components().component(id).remove());
    }

    @Test
    public void createKeystoreWithLeafAndNonSelfSignedTrustAnchor() throws Exception {
        // A keystore holding a leaf and a non-self-signed trust anchor (two certificates) must be importable.
        generateLeafWithNonSelfSignedTrustAnchorStore(cryptoHelper.keystore().getPreferredKeystoreType());
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);

        Response response = realm.admin().components().add(rep);
        String id = ApiUtil.getCreatedId(response);
        realm.cleanup().add(r -> r.components().component(id).remove());
    }

    @Test
    public void testExpiredCertificateInOneHour() throws Exception {
        this.keyAlgorithm = Algorithm.RS256;
        generateRSAExpiredInOneHourCertificateStore(cryptoHelper.keystore().getPreferredKeystoreType());
        ComponentRepresentation rep = createRep("valid", System.currentTimeMillis(), keyAlgorithm);

        try (Response response = realm.admin().components().add(rep)) {
            String id = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.components().component(id).remove());
        }

        KeysMetadataRepresentation keys = realm.admin().keys().getKeyMetadata();
        KeysMetadataRepresentation.KeyMetadataRepresentation key = keys.getKeys().get(0);
        assertEquals(AlgorithmType.RSA.name(), key.getType());
        PublicKey exp = PemUtils.decodePublicKey(generatedKeystore.getCertificateInfo().getPublicKey(), KeyType.RSA);
        PublicKey got = PemUtils.decodePublicKey(key.getPublicKey(), KeyType.RSA);
        assertEquals(exp, got);
        assertEquals(generatedKeystore.getCertificateInfo().getCertificate(), key.getCertificate());
        assertEquals(KeyStatus.ACTIVE.name(), key.getStatus());

        timeOffSet.set(3610);

        keys = realm.admin().keys().getKeyMetadata();
        key = keys.getKeys().get(0);
        assertEquals(KeyStatus.PASSIVE.name(), key.getStatus());
    }

    protected void assertError(Response response, String error) {
        if (!response.hasEntity()) {
            fail("No error message set");
        }

        ErrorRepresentation errorRepresentation = response.readEntity(ErrorRepresentation.class);
        MatcherAssert.assertThat(errorRepresentation.getErrorMessage(), Matchers.containsString(error));
        response.close();
    }

    protected ComponentRepresentation createRep(String name, long priority, String algorithm) {
        return createRep(name, priority, algorithm, "password");
    }

    protected ComponentRepresentation createRep(String name, long priority, String algorithm, String password) {
        ComponentRepresentation rep = new ComponentRepresentation();
        rep.setName(name);
        rep.setParentId(realm.admin().toRepresentation().getId());
        rep.setProviderId(JavaKeystoreKeyProviderFactory.ID);
        rep.setProviderType(KeyProvider.class.getName());
        rep.setConfig(new MultivaluedHashMap<>());
        rep.getConfig().putSingle("priority", Long.toString(priority));
        rep.getConfig().putSingle("keystore", generatedKeystore.getKeystoreFile().getAbsolutePath());
        rep.getConfig().putSingle("keystorePassword", password);
        rep.getConfig().putSingle("keyAlias", "keyalias");
        rep.getConfig().putSingle("keyPassword", password);
        rep.getConfig().putSingle("algorithm", algorithm);
        return rep;
    }

    private void generateKeystore(KeystoreUtil.KeystoreFormat keystoreType, AlgorithmType algorithmType, String keyAlgorithm) throws Exception {
        this.keyAlgorithm = keyAlgorithm;
        switch (algorithmType) {
            case RSA -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password");
            }
            case ECDSA -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                        KeyUtils.generateECKey(Algorithm.ES256));
            }
            case AES -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                        KeyUtils.generateSecretKey(Algorithm.AES, 256));
            }
            case HMAC -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                        KeyUtils.generateSecretKey(Algorithm.HS256, 256));
            }
            case EDDSA -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                        KeyUtils.generateEdDSAKey(Algorithm.Ed25519));
            }
            case MLDSA -> {
                this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                        CryptoIntegration.getProvider().getKeyPairGen(keyAlgorithm).generateKeyPair());
            }
        }
    }

    private void generateRSAExpiredCertificateStore(KeystoreUtil.KeystoreFormat keystoreType) throws Exception {
        PrivateKey privKey = PemUtils.decodePrivateKey(SamlConstants.SAML_CLIENT_SALES_POST_SIG_EXPIRED_PRIVATE_KEY);
        X509Certificate cert = PemUtils.decodeCertificate(SamlConstants.SAML_CLIENT_SALES_POST_SIG_EXPIRED_CERTIFICATE);
        this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password", privKey, cert);
    }

    private void generateRSAExpiredInOneHourCertificateStore(KeystoreUtil.KeystoreFormat keystoreType) throws Exception {
        KeyPair keyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        Certificate cert = CertificateUtils.generateV1SelfSignedCertificate(
                keyPair, "test", new BigInteger("1"), Date.from(Instant.now().plus(1, ChronoUnit.HOURS)));
        this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password", keyPair.getPrivate(), cert);
    }

    private void generateNonSelfSignedCertificateStore(KeystoreUtil.KeystoreFormat keystoreType) throws Exception {
        // A leaf certificate issued by a CA that is deliberately not part of the keystore, so the only certificate in
        // the store is not self-signed.
        KeyPair caKeyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        X509Certificate caCert = CertificateUtils.generateV1SelfSignedCertificate(caKeyPair, "test-ca");
        KeyPair leafKeyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        X509Certificate leafCert = CertificateUtils.generateV3Certificate(leafKeyPair, caKeyPair.getPrivate(), caCert, "test-leaf");
        this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                leafKeyPair.getPrivate(), leafCert);
    }

    private void generateLeafWithNonSelfSignedTrustAnchorStore(KeystoreUtil.KeystoreFormat keystoreType) throws Exception {
        // A keystore holding a leaf and a non-self-signed trust anchor (two certificates). The trust anchor is issued
        // by an external root that is deliberately not part of the keystore, so it is not self-signed.
        KeyPair rootKeyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        X509Certificate rootCert = CertificateUtils.generateV1SelfSignedCertificate(rootKeyPair, "test-external-root");
        KeyPair anchorKeyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        X509Certificate anchorCert = CertificateUtils.generateV3Certificate(anchorKeyPair, rootKeyPair.getPrivate(), rootCert, "test-anchor");
        KeyPair leafKeyPair = org.keycloak.common.util.KeyUtils.generateRsaKeyPair(2048);
        X509Certificate leafCert = CertificateUtils.generateV3Certificate(leafKeyPair, anchorKeyPair.getPrivate(), anchorCert, "test-leaf");
        this.generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "keyalias", "password", "password",
                leafKeyPair.getPrivate(), new Certificate[] { leafCert, anchorCert });
    }

    private String getKeyKID(String providerId) {
        KeysMetadataRepresentation metadata = realm.admin().keys().getKeyMetadata();
        KeyMetadataRepresentation key = metadata.getKeys().stream().filter(k -> k.getProviderId().equals(providerId)).findFirst().orElse(null);
        assertNotNull(key);
        return key.getKid();
    }

    public static class JavaKeystoreVaultConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            try {
                URL url = JavaKeystoreKeyProviderTest.class.getResource("vault");
                if (url == null) {
                    throw new RuntimeException("Unable to find the vault folder in the classpath for the default_keystore__password file!");
                }
                return config.features(Profile.Feature.OAUTH_ML_DSA).option("vault", "file").option("vault-dir", Path.of(url.toURI()).toString());
            } catch (URISyntaxException e) {
                throw new RuntimeException(e);
            }
        }
    }

}
