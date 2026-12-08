/*
 * Copyright 2016 Red Hat Inc. and/or its affiliates and other contributors
 * as indicated by the @author tags. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package org.keycloak.tests.admin.client;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientAttributeCertificateResource;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.CertificateUtils;
import org.keycloak.common.util.KeyUtils;
import org.keycloak.common.util.KeystoreUtil;
import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.def.DefaultCryptoProvider;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.representations.idm.CertificateRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.InjectCryptoHelper;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.crypto.CryptoHelper;
import org.keycloak.testframework.crypto.KeystoreInfo;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.tests.utils.admin.AdminEventPaths;

import org.jboss.resteasy.plugins.providers.multipart.MultipartFormDataOutput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.keycloak.representations.idm.ComponentRepresentation.SECRET_VALUE;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 *
 * @author Stan Silvert ssilvert@redhat.com (C) 2016 Red Hat Inc.
 */
@KeycloakIntegrationTest
public class CredentialsTest {

    @InjectRealm
    ManagedRealm managedRealm;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectAdminEvents
    AdminEvents adminEvents;

    @InjectCryptoHelper
    CryptoHelper cryptoHelper;

    private ClientResource accountClient;

    @TempDir
    public static File folder;

    @BeforeEach
    public void init() {
        accountClient = AdminApiUtil.findClientByClientId(managedRealm.admin(), "account");
        if(!CryptoIntegration.isInitialised()) {
            CryptoIntegration.setProvider(new DefaultCryptoProvider());
        }
    }

    @Test
    @DatabaseTest
    public void testGetAndRegenerateSecret() {
        CredentialRepresentation oldCredential = accountClient.getSecret();
        CredentialRepresentation newCredential = accountClient.generateNewSecret();

        CredentialRepresentation secretRep = new CredentialRepresentation();
        secretRep.setType(CredentialRepresentation.SECRET);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.clientGenerateSecretPath(accountClient.toRepresentation().getId()), secretRep, ResourceType.CLIENT);

        assertNotNull(oldCredential);
        assertNotNull(newCredential);
        assertNotEquals(newCredential.getValue(), oldCredential.getValue());
        assertEquals(newCredential.getValue(), accountClient.getSecret().getValue());
    }

    @Test
    @DatabaseTest
    public void testGetAndRegenerateRegistrationAccessToken() {
        ClientRepresentation rep = accountClient.toRepresentation();
        String oldToken = rep.getRegistrationAccessToken();
        String newToken = accountClient.regenerateRegistrationAccessToken().getRegistrationAccessToken();
        assertNull(oldToken); // registration access token not saved in ClientRep
        assertNotNull(newToken); // it's only available via regenerateRegistrationAccessToken()
        assertNotEquals(SECRET_VALUE, newToken); // New token is not masked in the update-response
        assertNull(accountClient.toRepresentation().getRegistrationAccessToken());

        // Test event - registration access token should be masked in the event
        ClientRepresentation testedRep = new ClientRepresentation();
        testedRep.setClientId(rep.getClientId());
        testedRep.setRegistrationAccessToken(SECRET_VALUE);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.clientRegenerateRegistrationAccessTokenPath(accountClient.toRepresentation().getId()), testedRep, ResourceType.CLIENT);
    }

    @Test
    @DatabaseTest
    public void testGetCertificateResource() throws Exception {
        ClientAttributeCertificateResource certRsc = accountClient.getCertficateResource("jwt.credential");

        KeystoreUtil.KeystoreFormat preferredKeystoreType = KeystoreUtil.KeystoreFormat.valueOf(adminClient.serverInfo().getInfo().getCryptoInfo().getSupportedKeystoreTypes().get(0));
        KeystoreInfo generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, preferredKeystoreType, "clientkey", "storepass", "keypass");

        MultipartFormDataOutput form = new MultipartFormDataOutput();
        form.addFormData("keystoreFormat", preferredKeystoreType.toString(), MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("keyAlias", "clientkey", MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("keyPassword", "keypass", MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("storePassword", "storepass", MediaType.TEXT_PLAIN_TYPE);
        FileInputStream fs = new FileInputStream(generatedKeystore.getKeystoreFile());
        form.addFormData("file", fs.readAllBytes(), MediaType.APPLICATION_OCTET_STREAM_TYPE);
        fs.close();

        CertificateRepresentation uploaded = certRsc.uploadJks(form);
        assertNotNull(uploaded.getCertificate(), "uploaded cert not null");

        assertNull(accountClient.toRepresentation().getAttributes().get("jwt.credential.private.key"), "uploaded keystore must not persist its private key");
        CertificateRepresentation fromServer = certRsc.getKeyInfo();
        assertEquals(uploaded.getCertificate(), fromServer.getCertificate(), "getKeyInfo returns uploaded certificate");
    }

    @Test
    @DatabaseTest
    public void testUploadKeyAndCertificate() throws Exception {
        String certificate2 = "MIICnTCCAYUCBgFPPQDGxTANBgkqhkiG9w0BAQsFADASMRAwDgYDVQQDDAdjbGllbnQxMB4XDTE1MDgxNzE4NTAwNVoXDTI1MDgxNzE4NTE0NVowEjEQMA4GA1UEAwwHY2xpZW50MTCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAMMw3PaBffWxgS2PYSDDBp6As+cNvv9kt2C4f/RDAGmvSIHPFev9kuQiKs3Oaws3ZsV4JG3qHEuYgnh9W4vfe3DwNwtD1bjL5FYBhPBFTw0lAQECYxaBHnkjHwUKp957FqdSPPICm3LjmTcEdlH+9dpp9xHCMbbiNiWDzWI1xSxC8Fs2d0hwz1sd+Q4QeTBPIBWcPM+ICZtNG5MN+ORfayu4X+Me5d0tXG2fQO//rAevk1i5IFjKZuOjTwyKB5SJIY4b8QTeg0g/50IU7Ht00Pxw6CK02dHS+FvXHasZlD3ckomqCDjStTBWdhJo5dST0CbOqalkkpLlCCbGA1yEQRsCAwEAATANBgkqhkiG9w0BAQsFAAOCAQEAUIMeJ+EAo8eNpCG/nXImacjrKakbFnZYBGD/gqeTGaZynkX+jgBSructTHR83zSH+yELEhsAy+3BfK4EEihp+PEcRnK2fASVkHste8AQ7rlzC+HGGirlwrVhWCdizNUCGK80DE537IZ7nmZw6LFG9P5/Q2MvCsOCYjRUvMkukq6TdXBXR9tETwZ+0gpSfsOxjj0ZF7ftTRUSzx4rFfcbM9fRNdVizdOuKGc8HJPA5lLOxV6CyaYIvi3y5RlQI1OHeS34lE4w9CNPRFa/vdxXvN7ClyzA0HMFNWxBN7pC/Ht/FbhSvaAagJBHg+vCrcY5C26Oli7lAglf/zZrwUPs0w==";

        ClientAttributeCertificateResource certRsc = accountClient.getCertficateResource("jwt.credential");

        KeystoreUtil.KeystoreFormat preferredKeystoreType = KeystoreUtil.KeystoreFormat.valueOf(adminClient.serverInfo().getInfo().getCryptoInfo().getSupportedKeystoreTypes().get(0));

        // Generate keystore file and upload privateKey and certificate from it as JKS store (or eventually PKCS12 or BCFKS store according to which one is preferred type)
        KeystoreInfo generatedKeystore = cryptoHelper.keystore().generateKeystore(folder, preferredKeystoreType, "clientkey", "storepass", "keypass");
        MultipartFormDataOutput keyCertForm = new MultipartFormDataOutput();

        keyCertForm.addFormData("keystoreFormat", preferredKeystoreType.toString(), MediaType.TEXT_PLAIN_TYPE);
        keyCertForm.addFormData("keyAlias", "clientkey", MediaType.TEXT_PLAIN_TYPE);
        keyCertForm.addFormData("keyPassword", "keypass", MediaType.TEXT_PLAIN_TYPE);
        keyCertForm.addFormData("storePassword", "storepass", MediaType.TEXT_PLAIN_TYPE);

        FileInputStream fs = new FileInputStream(generatedKeystore.getKeystoreFile());
        byte [] content = fs.readAllBytes();
        fs.close();
        keyCertForm.addFormData("file", content, MediaType.APPLICATION_OCTET_STREAM_TYPE);
        CertificateRepresentation cert = certRsc.uploadJks(keyCertForm);

        // Returned cert is not the new state but rather what was extracted from inputs
        assertNotNull(cert, "cert not null");
        assertEquals(generatedKeystore.getCertificateInfo().getCertificate(), cert.getCertificate(), "cert properly extracted");

        // Get the certificate - to make sure cert was properly updated
        cert = certRsc.getKeyInfo();
        assertEquals(generatedKeystore.getCertificateInfo().getCertificate(), cert.getCertificate(), "cert properly set");

        // Upload a different certificate via /upload-certificate, privateKey should be nullified
        MultipartFormDataOutput form = new MultipartFormDataOutput();
        form.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("file", certificate2.getBytes(StandardCharsets.US_ASCII), MediaType.APPLICATION_OCTET_STREAM_TYPE);
        cert = certRsc.uploadJksCertificate(form);
        assertNotNull(cert, "cert not null");
        assertEquals(certificate2, cert.getCertificate(), "cert properly extracted");

        // Get the certificate - to make sure cert was properly updated
        cert = certRsc.getKeyInfo();
        assertEquals(certificate2, cert.getCertificate(), "cert properly set");

        // Re-upload the private key
        certRsc.uploadJks(keyCertForm);

        // Upload certificate as PEM via /upload
        form = new MultipartFormDataOutput();
        form.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("file", certificate2.getBytes(StandardCharsets.US_ASCII), MediaType.APPLICATION_OCTET_STREAM_TYPE);
        cert = certRsc.uploadJks(form);
        assertNotNull(cert, "cert not null");
        assertEquals(certificate2, cert.getCertificate(), "cert properly extracted");

        // Get the certificate again - to make sure cert is set
        cert = certRsc.getKeyInfo();
        assertEquals(certificate2, cert.getCertificate(), "cert properly set");

        // Upload certificate with header - should be stored without header
        form = new MultipartFormDataOutput();
        form.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);

        String certificate2WithHeaders = PemUtils.BEGIN_CERT + "\n" + certificate2 + "\n" + PemUtils.END_CERT;

        form.addFormData("file", certificate2WithHeaders.getBytes(StandardCharsets.US_ASCII), MediaType.APPLICATION_OCTET_STREAM_TYPE);
        cert = certRsc.uploadJks(form);
        assertNotNull(cert, "cert not null");
        assertEquals(certificate2, cert.getCertificate(),"cert properly extracted");

        // Get the certificate again - to make sure cert is set
        cert = certRsc.getKeyInfo();
        assertEquals(certificate2, cert.getCertificate(), "cert properly set");
    }

    @Test
    @DatabaseTest
    public void testSamlUploadWithoutCertificatePreservesExistingCertificate() throws Exception {
        ClientRepresentation representation = new ClientRepresentation();
        representation.setClientId("test-saml-certificate-upload");
        representation.setProtocol(SamlProtocol.LOGIN_PROTOCOL);

        String clientId;
        try (Response response = managedRealm.admin().clients().create(representation)) {
            clientId = ApiUtil.getCreatedId(response);
        }

        ClientResource samlClient = managedRealm.admin().clients().get(clientId);
        ClientAttributeCertificateResource certResource = samlClient.getCertficateResource("saml.signing");
        KeystoreUtil.KeystoreFormat keystoreType = KeystoreUtil.KeystoreFormat.valueOf(
                adminClient.serverInfo().getInfo().getCryptoInfo().getSupportedKeystoreTypes().get(0));
        KeystoreInfo keystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "clientkey", "storepass", "keypass");
        try {
            MultipartFormDataOutput certificateForm = new MultipartFormDataOutput();
            certificateForm.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);
            certificateForm.addFormData("file", keystore.getCertificateInfo().getCertificate().getBytes(StandardCharsets.US_ASCII),
                    MediaType.APPLICATION_OCTET_STREAM_TYPE);
            certResource.uploadJksCertificate(certificateForm);
            String savedCertificate = certResource.getKeyInfo().getCertificate();
            assertNotNull(savedCertificate);

            MultipartFormDataOutput missingCertificateForm = new MultipartFormDataOutput();
            missingCertificateForm.addFormData("keystoreFormat", keystoreType.toString(), MediaType.TEXT_PLAIN_TYPE);
            missingCertificateForm.addFormData("keyAlias", "missing-alias", MediaType.TEXT_PLAIN_TYPE);
            missingCertificateForm.addFormData("storePassword", "storepass", MediaType.TEXT_PLAIN_TYPE);
            missingCertificateForm.addFormData("file", Files.readAllBytes(keystore.getKeystoreFile().toPath()),
                    MediaType.APPLICATION_OCTET_STREAM_TYPE);

            assertThrows(BadRequestException.class, () -> certResource.uploadJksCertificate(missingCertificateForm));
            assertEquals(savedCertificate, certResource.getKeyInfo().getCertificate());
            assertThrows(BadRequestException.class, () -> certResource.uploadJks(missingCertificateForm));
            assertEquals(savedCertificate, certResource.getKeyInfo().getCertificate());

            String publicKey = keystore.getCertificateInfo().getPublicKey();
            assertThrows(BadRequestException.class, () -> certResource.uploadJksCertificate(publicKeyForm(publicKey)));
            assertEquals(savedCertificate, certResource.getKeyInfo().getCertificate());
            assertThrows(BadRequestException.class, () -> certResource.uploadJks(publicKeyForm(publicKey)));
            assertEquals(savedCertificate, certResource.getKeyInfo().getCertificate());

            ClientAttributeCertificateResource customCertResource = samlClient.getCertficateResource("custom");
            CertificateRepresentation uploadedPublicKey = customCertResource.uploadJksCertificate(publicKeyForm(publicKey));
            assertEquals(publicKey, uploadedPublicKey.getPublicKey());
            assertEquals(publicKey, customCertResource.getKeyInfo().getPublicKey());
        } finally {
            samlClient.remove();
            keystore.getKeystoreFile().delete();
        }
    }

    @Test
    @DatabaseTest
    public void testSamlEncryptionRejectsEcCertificateAndPreservesExistingCertificate() throws Exception {
        ClientRepresentation representation = new ClientRepresentation();
        representation.setClientId("test-saml-encryption-ec-certificate");
        representation.setProtocol(SamlProtocol.LOGIN_PROTOCOL);

        String clientId;
        try (Response response = managedRealm.admin().clients().create(representation)) {
            clientId = ApiUtil.getCreatedId(response);
        }

        ClientResource samlClient = managedRealm.admin().clients().get(clientId);
        ClientAttributeCertificateResource certResource = samlClient.getCertficateResource("saml.encryption");
        KeystoreUtil.KeystoreFormat keystoreType = KeystoreUtil.KeystoreFormat.valueOf(
                adminClient.serverInfo().getInfo().getCryptoInfo().getSupportedKeystoreTypes().get(0));
        KeystoreInfo keystore = cryptoHelper.keystore().generateKeystore(folder, keystoreType, "clientkey", "storepass", "keypass");
        try {
            String savedRsaCertificate = keystore.getCertificateInfo().getCertificate();
            MultipartFormDataOutput rsaCertificateForm = new MultipartFormDataOutput();
            rsaCertificateForm.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);
            rsaCertificateForm.addFormData("file", savedRsaCertificate.getBytes(StandardCharsets.US_ASCII),
                    MediaType.APPLICATION_OCTET_STREAM_TYPE);
            certResource.uploadJksCertificate(rsaCertificateForm);

            String ecCertificate = PemUtils.encodeCertificate(CertificateUtils.generateV1SelfSignedCertificate(
                    KeyUtils.generateEcKeyPair("secp256r1"), "test-saml-encryption-ec-certificate"));
            MultipartFormDataOutput ecCertificateForm = new MultipartFormDataOutput();
            ecCertificateForm.addFormData("keystoreFormat", "Certificate PEM", MediaType.TEXT_PLAIN_TYPE);
            ecCertificateForm.addFormData("file", ecCertificate.getBytes(StandardCharsets.US_ASCII),
                    MediaType.APPLICATION_OCTET_STREAM_TYPE);

            assertThrows(BadRequestException.class, () -> certResource.uploadJksCertificate(ecCertificateForm));
            assertEquals(savedRsaCertificate, certResource.getKeyInfo().getCertificate());
        } finally {
            samlClient.remove();
            keystore.getKeystoreFile().delete();
        }
    }

    private MultipartFormDataOutput publicKeyForm(String publicKey) {
        MultipartFormDataOutput form = new MultipartFormDataOutput();
        form.addFormData("keystoreFormat", "Public Key PEM", MediaType.TEXT_PLAIN_TYPE);
        form.addFormData("file", publicKey.getBytes(StandardCharsets.US_ASCII), MediaType.APPLICATION_OCTET_STREAM_TYPE);
        return form;
    }
}
