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

package org.keycloak.testframework.conformance;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.Base64Url;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.AsymmetricSignatureSignerContext;
import org.keycloak.crypto.ECDSASignatureSignerContext;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.def.DefaultCryptoProvider;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.representations.dpop.DPoP;
import org.keycloak.util.JWKSUtils;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConformanceResourceServerTest {

    private static final char[] PASSWORD = "password".toCharArray();
    private static final String REALM = "test-realm";
    private static final String ACCESS_TOKEN = "access-token";

    private static KeyPair serverKey;
    private static X509Certificate serverCertificate;
    private static KeyPair clientKey;
    private static X509Certificate clientCertificate;
    private static KeyPair otherClientKey;
    private static X509Certificate otherClientCertificate;
    private static KeyPair dPoPKey;
    private static KeyPair otherDPoPKey;
    private static HttpClient clientWithoutCertificate;

    private ConformanceResourceServer server;
    private String resourceUrl;
    // What the authorization server answers for the access token
    private JsonNode introspection;
    private String introspectedRealm;

    @BeforeAll
    static void generateKeys() throws Exception {
        if (!CryptoIntegration.isInitialised()) {
            CryptoIntegration.setProvider(new DefaultCryptoProvider());
        }
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        serverKey = rsa.generateKeyPair();
        serverCertificate = certificate(serverKey, "localhost");
        clientKey = rsa.generateKeyPair();
        clientCertificate = certificate(clientKey, "client");
        otherClientKey = rsa.generateKeyPair();
        otherClientCertificate = certificate(otherClientKey, "other-client");

        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        dPoPKey = ec.generateKeyPair();
        otherDPoPKey = ec.generateKeyPair();

        clientWithoutCertificate = HttpClient.newBuilder().sslContext(sslContext(null)).build();
    }

    @AfterAll
    static void closeClient() {
        clientWithoutCertificate.close();
    }

    @BeforeEach
    void start() throws Exception {
        server = new ConformanceResourceServer(keyStore("server", serverKey, serverCertificate), PASSWORD,
                (realm, accessToken) -> {
                    introspectedRealm = realm;
                    return ACCESS_TOKEN.equals(accessToken) ? introspection : json(Map.of("active", false));
                }, 0, null, Clock.systemUTC());
        resourceUrl = "https://localhost:" + server.getPort() + ConformanceResourceServer.CONTEXT + "/" + REALM;
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void servesDPoPBoundAccessTokenWithStandardHeadersOnly() throws Exception {
        introspection = dPoPBoundToken(dPoPKey);

        HttpResponse<String> response = get(null, "DPoP " + ACCESS_TOKEN, proof(dPoPKey, Algorithm.ES256, claims -> {}));

        assertEquals(200, response.statusCode());
        assertEquals(REALM, introspectedRealm);
        assertEquals("john", JsonSerialization.mapper.readTree(response.body()).path("sub").asText());
        // The HTTP server supplies the Date header in the HTTP date format (RFC 9110, section 5.6.7)
        String date = response.headers().firstValue("Date").orElse(null);
        assertNotNull(date);
        assertTrue(date.matches("[A-Z][a-z]{2}, \\d{2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT"), date);
        DateTimeFormatter.RFC_1123_DATE_TIME.parse(date);
        assertFalse(response.headers().firstValue("x-fapi-interaction-id").isPresent());

        // The authentication scheme and the scheme and host of htu are case-insensitive, and the query of htu is ignored
        String htu = resourceUrl.replace("https://localhost", "HTTPS://LOCALHOST") + "?query#fragment";
        assertEquals(200, get(null, "dpop " + ACCESS_TOKEN,
                proof(dPoPKey, Algorithm.ES256, claims -> claims.setHttpUri(htu))).statusCode());
    }

    @Test
    void rejectsDPoPProofSignedWithAlgorithmFapi2DoesNotPermit() throws Exception {
        introspection = dPoPBoundToken(clientKey);

        HttpResponse<String> response = get(null, "DPoP " + ACCESS_TOKEN, proof(clientKey, Algorithm.RS256, claims -> {}));

        assertEquals(401, response.statusCode());
        assertEquals("DPoP error=\"invalid_token\"", response.headers().firstValue("WWW-Authenticate").orElse(null));
        assertEquals(200, get(null, "DPoP " + ACCESS_TOKEN, proof(clientKey, Algorithm.PS256, claims -> {})).statusCode());
    }

    @Test
    void rejectsDPoPProofNotMadeForTheRequest() throws Exception {
        introspection = dPoPBoundToken(dPoPKey);

        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.setHttpMethod("POST")));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.setHttpUri(resourceUrl + "/other")));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.setAccessTokenHash(accessTokenHash("other-token"))));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.setAccessTokenHash(null)));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.iat(Instant.now().getEpochSecond() - 3600)));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.iat(Instant.now().getEpochSecond() + 3600)));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.id(null)));
        String tampered = proof(dPoPKey, Algorithm.ES256, claims -> {});
        assertRejected(tampered.substring(0, tampered.length() - 4) + "AAAA");

        String proof = proof(dPoPKey, Algorithm.ES256, claims -> {});
        assertEquals(200, get(null, "DPoP " + ACCESS_TOKEN, proof).statusCode());
        assertRejected(proof);
    }

    @Test
    void rejectsDPoPProofIssuedAtTimeOutOfRange() throws Exception {
        introspection = dPoPBoundToken(dPoPKey);

        // Not a time at all
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.iat(Long.MAX_VALUE)));
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.iat(Long.MIN_VALUE)));
        // The latest time, to which the lifetime of the proof cannot be added
        assertRejected(proof(dPoPKey, Algorithm.ES256, claims -> claims.iat(Instant.MAX.getEpochSecond())));
    }

    @Test
    void rejectsDPoPProofWithoutHeaderOrClaims() throws Exception {
        introspection = dPoPBoundToken(dPoPKey);

        // The JSON text null, as the header and as the claims of an otherwise valid proof
        String proof = proof(dPoPKey, Algorithm.ES256, claims -> {});
        assertRejected(Base64Url.encode("null".getBytes(StandardCharsets.UTF_8)) + proof.substring(proof.indexOf('.')));
        KeyWrapper wrapper = new KeyWrapper();
        wrapper.setPrivateKey(dPoPKey.getPrivate());
        wrapper.setAlgorithm(Algorithm.ES256);
        assertRejected(new JWSBuilder().type("dpop+jwt").jwk(jwk(dPoPKey))
                .content("null".getBytes(StandardCharsets.UTF_8)).sign(new ECDSASignatureSignerContext(wrapper)));
    }

    @Test
    void rejectsDPoPBoundAccessTokenWithoutProofOfItsKey() throws Exception {
        introspection = dPoPBoundToken(dPoPKey);

        assertRejected(proof(otherDPoPKey, Algorithm.ES256, claims -> {}));
        assertRejected(null);
        HttpResponse<String> response = get(null, "Bearer " + ACCESS_TOKEN, null);
        assertEquals(401, response.statusCode());
        assertEquals("Bearer error=\"invalid_token\"", response.headers().firstValue("WWW-Authenticate").orElse(null));
    }

    @Test
    void servesCertificateBoundAccessTokenOnlyWithItsCertificate() throws Exception {
        introspection = json(Map.of("active", true, "sub", "john", "client_id", "client",
                "cnf", Map.of("x5t#S256", ConformanceResourceServer.thumbprint(clientCertificate))));

        assertEquals(200, get(keyStore("client", clientKey, clientCertificate), "Bearer " + ACCESS_TOKEN, null).statusCode());
        assertEquals(401, get(keyStore("client", otherClientKey, otherClientCertificate), "Bearer " + ACCESS_TOKEN, null).statusCode());
        assertEquals(401, get(null, "Bearer " + ACCESS_TOKEN, null).statusCode());
    }

    @Test
    void rejectsAccessTokenNotActiveOrNotSenderConstrained() throws Exception {
        introspection = json(Map.of("active", true, "sub", "john", "client_id", "client"));
        assertEquals(401, get(keyStore("client", clientKey, clientCertificate), "Bearer " + ACCESS_TOKEN, null).statusCode());

        introspection = dPoPBoundToken(dPoPKey);
        assertEquals(401, get(null, "DPoP other-token", proof(dPoPKey, Algorithm.ES256,
                claims -> claims.setAccessTokenHash(accessTokenHash("other-token")))).statusCode());
        assertEquals(401, get(null, null, null).statusCode());
    }

    @Test
    void onlyOffersTheTlsCipherSuitesFapi2Permits() throws Exception {
        SSLContext sslContext = sslContext(null);

        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket("localhost", server.getPort())) {
            socket.setEnabledProtocols(new String[] {"TLSv1.2"});
            socket.setEnabledCipherSuites(new String[] {"TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"});
            socket.startHandshake();
        }
        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket("localhost", server.getPort())) {
            socket.setEnabledProtocols(new String[] {"TLSv1.2"});
            socket.setEnabledCipherSuites(new String[] {"TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256"});
            assertThrows(SSLException.class, socket::startHandshake);
        }
    }

    private void assertRejected(String proof) throws Exception {
        assertEquals(401, get(null, "DPoP " + ACCESS_TOKEN, proof).statusCode());
    }

    private HttpResponse<String> get(KeyStore clientKeyStore, String authorization, String proof) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(resourceUrl)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (proof != null) {
            request.header("DPoP", proof);
        }
        if (clientKeyStore == null) {
            return clientWithoutCertificate.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
        try (HttpClient client = HttpClient.newBuilder().sslContext(sslContext(clientKeyStore)).build()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private String proof(KeyPair key, String algorithm, Consumer<DPoP> customizer) {
        DPoP claims = new DPoP();
        claims.id(UUID.randomUUID().toString());
        claims.iat(Instant.now().getEpochSecond());
        claims.setHttpMethod("GET");
        claims.setHttpUri(resourceUrl);
        claims.setAccessTokenHash(accessTokenHash(ACCESS_TOKEN));
        customizer.accept(claims);

        KeyWrapper wrapper = new KeyWrapper();
        wrapper.setPrivateKey(key.getPrivate());
        wrapper.setAlgorithm(algorithm);
        return new JWSBuilder().type("dpop+jwt").jwk(jwk(key)).jsonContent(claims)
                .sign(Algorithm.ES256.equals(algorithm) ? new ECDSASignatureSignerContext(wrapper)
                        : new AsymmetricSignatureSignerContext(wrapper));
    }

    private static JsonNode dPoPBoundToken(KeyPair key) {
        return json(Map.of("active", true, "sub", "john", "client_id", "client",
                "cnf", Map.of("jkt", JWKSUtils.computeThumbprint(jwk(key)))));
    }

    private static JWK jwk(KeyPair key) {
        return "EC".equals(key.getPublic().getAlgorithm()) ? JWKBuilder.create().ec(key.getPublic())
                : JWKBuilder.create().rsa(key.getPublic());
    }

    private static String accessTokenHash(String accessToken) {
        return Base64Url.encode(DPoPProofValidator.sha256(accessToken.getBytes(StandardCharsets.US_ASCII)));
    }

    private static JsonNode json(Map<String, Object> value) {
        return JsonSerialization.mapper.valueToTree(value);
    }

    private static X509Certificate certificate(KeyPair key, String subject) throws Exception {
        return CryptoIntegration.getProvider().getCertificateUtils().generateV1SelfSignedCertificate(key, subject);
    }

    private static KeyStore keyStore(String alias, KeyPair key, X509Certificate certificate) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry(alias, key.getPrivate(), PASSWORD, new Certificate[] {certificate});
        return keyStore;
    }

    // Trusts the certificate of the resource server, and presents the client certificate of the keystore, if any
    private static SSLContext sslContext(KeyStore clientKeyStore) throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("server", serverCertificate);
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(trustStore);

        KeyManagerFactory keyManagerFactory = null;
        if (clientKeyStore != null) {
            keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(clientKeyStore, PASSWORD);
        }
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagerFactory != null ? keyManagerFactory.getKeyManagers() : null,
                trustManagerFactory.getTrustManagers(), null);
        return sslContext;
    }
}
