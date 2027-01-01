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
package org.keycloak.tests.broker.saml;

import java.net.URI;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;

import org.keycloak.common.util.KeyUtils;
import org.keycloak.common.util.PemUtils;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyStatus;
import org.keycloak.crypto.KeyUse;
import org.keycloak.representations.idm.KeysMetadataRepresentation.KeyMetadataRepresentation;
import org.keycloak.saml.SAML2LoginResponseBuilder;
import org.keycloak.saml.common.constants.JBossSAMLConstants;
import org.keycloak.saml.common.constants.JBossSAMLURIConstants;
import org.keycloak.saml.processing.api.saml.v2.response.SAML2Response;
import org.keycloak.saml.processing.core.util.XMLEncryptionUtil;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.tests.broker.AbstractKcSamlBrokerTest;
import org.keycloak.tests.saml.SamlClient;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.apache.xml.security.encryption.XMLCipher;
import org.apache.xml.security.utils.EncryptionConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression tests for CVE-2026-144907 (keycloak#55813): the SAML broker endpoint decrypts an encrypted assertion
 * before the signature inside it can be verified, so it must not reveal the outcome of the decryption (for example
 * an invalid CBC padding) to the caller. Every rejection of an encrypted assertion has to look the same, whether
 * the ciphertext could not be decrypted or the decrypted content failed a later check.
 */
@KeycloakIntegrationTest
public class KcSamlBrokerEncryptedAssertionOracleTest extends AbstractKcSamlBrokerTest {

    private static final String SSO_URL_NAME = "sales-post";

    @InjectHttpClient(followRedirects = false)
    CloseableHttpClient httpClient;

    private PublicKey encryptionKey;

    @BeforeEach
    void findEncryptionKey() {
        KeyMetadataRepresentation key = consumerRealm.admin().keys().getKeyMetadata().getKeys().stream()
                .filter(k -> KeyUse.ENC.equals(k.getUse()) && Algorithm.RSA_OAEP.equals(k.getAlgorithm())
                        && KeyStatus.ACTIVE.name().equals(k.getStatus()))
                .findFirst().orElseThrow();
        encryptionKey = PemUtils.decodePublicKey(key.getPublicKey());
    }

    @Test
    void testValidEncryptedAssertionIsAccepted() throws Exception {
        try (CloseableHttpResponse response = post(encrypted(encryptionKey, doc -> {}, ciphertext -> ciphertext))) {
            assertEquals(302, response.getStatusLine().getStatusCode());
        }
    }

    @Test
    void testRejectionOfEncryptedAssertionDoesNotRevealDecryptionOutcome() throws Exception {
        // the decrypted assertion is well-formed but its signature is invalid: rejected by a check after the decryption
        Rejection afterDecryption = rejection(encrypted(encryptionKey,
                doc -> doc.getElementsByTagNameNS(JBossSAMLURIConstants.ASSERTION_NSURI.get(), JBossSAMLConstants.NAMEID.get())
                        .item(0).setTextContent("tampered"),
                ciphertext -> ciphertext));
        assertEquals(400, afterDecryption.status());

        // the ciphertext is not a whole number of cipher blocks, so the cipher fails to decrypt it
        assertSameRejection(afterDecryption, rejection(encrypted(encryptionKey, doc -> {},
                ciphertext -> Arrays.copyOf(ciphertext, ciphertext.length - 1))));

        // the last ciphertext block is corrupted, so the padding is not valid
        assertSameRejection(afterDecryption, rejection(encrypted(encryptionKey, doc -> {}, ciphertext -> {
            byte[] corrupted = ciphertext.clone();
            corrupted[corrupted.length - 1] ^= 0x7f;
            return corrupted;
        })));

        // the content key is wrapped with a key of another recipient
        assertSameRejection(afterDecryption, rejection(encrypted(KeyUtils.generateRsaKeyPair(2048).getPublic(), doc -> {},
                ciphertext -> ciphertext)));
    }

    private record Rejection(int status, String contentType, String body) {
    }

    private void assertSameRejection(Rejection expected, Rejection actual) {
        assertEquals(expected.status(), actual.status());
        assertEquals(expected.contentType(), actual.contentType());
        assertEquals(expected.body(), actual.body());
    }

    private Rejection rejection(Document encryptedResponse) throws Exception {
        try (CloseableHttpResponse response = post(encryptedResponse)) {
            String contentType = response.getEntity() == null || response.getEntity().getContentType() == null
                    ? null : response.getEntity().getContentType().getValue();
            // the error page embeds identifiers of the authentication session created for each request
            String body = response.getEntity() == null ? null
                    : EntityUtils.toString(response.getEntity())
                            .replaceAll("checkAuthSession\\(\\s*\"[^\"]*\"", "checkAuthSession(\"\"")
                            .replaceAll("tab_id=[^&\"]*", "tab_id=");
            return new Rejection(response.getStatusLine().getStatusCode(), contentType, body);
        }
    }

    private CloseableHttpResponse post(Document samlResponse) throws Exception {
        URI brokerEndpoint = URI.create(consumerRealm.getBaseUrl() + "/broker/" + getIdpAlias() + "/endpoint/clients/" + SSO_URL_NAME);
        return httpClient.execute(SamlClient.Binding.POST.createSamlUnsignedResponse(brokerEndpoint, null, samlResponse));
    }

    /**
     * Builds an IdP-initiated response whose signed assertion is encrypted for the given key.
     *
     * @param tamperAssertion modifies the assertion after it was signed
     * @param tamperCiphertext modifies the encrypted assertion content
     */
    private Document encrypted(PublicKey recipientKey, Consumer<Document> tamperAssertion, UnaryOperator<byte[]> tamperCiphertext) throws Exception {
        String endpoint = consumerRealm.getBaseUrl() + "/broker/" + getIdpAlias() + "/endpoint/clients/" + SSO_URL_NAME;
        Document document = signSamlResponse(SAML2Response.convert(new SAML2LoginResponseBuilder()
                .issuer(providerRealm.getBaseUrl())
                .destination(endpoint)
                .nameIdentifier(JBossSAMLURIConstants.NAMEID_FORMAT_EMAIL.get(), USER_EMAIL)
                .sessionIndex("session-" + UUID.randomUUID())
                .requestIssuer(consumerRealm.getBaseUrl())
                .assertionExpiration(3600)
                .subjectExpiration(3600)
                .buildModel()));
        tamperAssertion.accept(document);

        Element assertion = (Element) document.getElementsByTagNameNS(JBossSAMLURIConstants.ASSERTION_NSURI.get(),
                JBossSAMLConstants.ASSERTION.get()).item(0);
        String prefix = assertion.getPrefix();
        // the decrypted assertion is detached from the response, so it has to declare its own namespace
        assertion.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:" + prefix, JBossSAMLURIConstants.ASSERTION_NSURI.get());

        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        SecretKey secretKey = new SecretKeySpec(secret, "AES");
        XMLEncryptionUtil.encryptElement(new QName(JBossSAMLURIConstants.ASSERTION_NSURI.get(), JBossSAMLConstants.ASSERTION.get(), prefix),
                document, recipientKey, secretKey, 128,
                new QName(JBossSAMLURIConstants.ASSERTION_NSURI.get(), JBossSAMLConstants.ENCRYPTED_ASSERTION.get(), prefix),
                true, XMLCipher.RSA_OAEP, null, null);

        // the first CipherValue that is not part of the wrapped key is the encrypted assertion
        NodeList cipherValues = document.getElementsByTagNameNS(EncryptionConstants.EncryptionSpecNS, EncryptionConstants._TAG_CIPHERVALUE);
        for (int i = 0; i < cipherValues.getLength(); i++) {
            Node cipherValue = cipherValues.item(i);
            Node owner = cipherValue.getParentNode().getParentNode();
            if (EncryptionConstants._TAG_ENCRYPTEDDATA.equals(owner.getLocalName())) {
                byte[] ciphertext = Base64.getMimeDecoder().decode(cipherValue.getTextContent());
                cipherValue.setTextContent(Base64.getEncoder().encodeToString(tamperCiphertext.apply(ciphertext)));
                return document;
            }
        }
        throw new IllegalStateException("No encrypted assertion found");
    }
}
