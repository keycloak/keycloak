/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.crypto.def.test;

import java.io.IOException;
import java.net.URI;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.cert.CertPathValidatorException;
import java.security.cert.X509Certificate;
import java.util.Date;

import org.keycloak.common.util.CertificateUtils;
import org.keycloak.common.util.KeyUtils;
import org.keycloak.crypto.def.BCOCSPProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.rule.CryptoInitRule;

import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.ocsp.CertificateID;
import org.bouncycastle.cert.ocsp.OCSPReq;
import org.bouncycastle.cert.ocsp.OCSPResp;
import org.junit.Assert;
import org.junit.ClassRule;
import org.junit.Test;

/**
 * RFC 9919 requires OCSP clients to use SHA-256 for the CertID issuer name and key hashes.
 */
public class BCOCSPProviderTest {

    @ClassRule
    public static CryptoInitRule cryptoInitRule = new CryptoInitRule();

    @Test
    public void testOCSPRequestUsesSha256CertId() throws Exception {
        KeyPair issuerKeyPair = KeyUtils.generateRsaKeyPair(2048);
        X509Certificate issuerCertificate = CertificateUtils.generateV1SelfSignedCertificate(issuerKeyPair, "issuer");
        KeyPair keyPair = KeyUtils.generateRsaKeyPair(2048);
        X509Certificate certificate = CertificateUtils.generateV3Certificate(keyPair, issuerKeyPair.getPrivate(), issuerCertificate, "subject");

        CapturingOCSPProvider provider = new CapturingOCSPProvider();
        try {
            provider.check(null, certificate, issuerCertificate, URI.create("http://localhost/ocsp"), null, new Date());
            Assert.fail("Expected the capturing provider to abort after capturing the request");
        } catch (CertPathValidatorException expected) {
            // The capturing provider throws instead of contacting a responder.
        }

        Assert.assertNotNull(provider.capturedRequest);
        CertificateID certId = provider.capturedRequest.getRequestList()[0].getCertID();
        Assert.assertEquals(NISTObjectIdentifiers.id_sha256, certId.getHashAlgOID());

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        byte[] expectedIssuerNameHash = sha256.digest(new JcaX509CertificateHolder(issuerCertificate).getSubject().getEncoded());
        Assert.assertArrayEquals(expectedIssuerNameHash, certId.getIssuerNameHash());

        byte[] publicKeyBytes = SubjectPublicKeyInfo.getInstance(issuerCertificate.getPublicKey().getEncoded()).getPublicKeyData().getBytes();
        Assert.assertArrayEquals(sha256.digest(publicKeyBytes), certId.getIssuerKeyHash());

        Assert.assertEquals(certificate.getSerialNumber(), certId.getSerialNumber());
    }

    private static class CapturingOCSPProvider extends BCOCSPProvider {

        private OCSPReq capturedRequest;

        @Override
        protected OCSPResp getResponse(KeycloakSession session, OCSPReq ocspReq, URI responderUri) throws IOException {
            capturedRequest = ocspReq;
            throw new IOException("Captured request; no responder contacted");
        }
    }
}
