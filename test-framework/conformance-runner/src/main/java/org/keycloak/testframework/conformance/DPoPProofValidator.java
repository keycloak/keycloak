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
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.keycloak.common.VerificationException;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.Base64Url;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.AsymmetricSignatureVerifierContext;
import org.keycloak.crypto.ECDSASignatureVerifierContext;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.SignatureVerifierContext;
import org.keycloak.crypto.def.DefaultCryptoProvider;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.OKPPublicJWK;
import org.keycloak.jose.jws.JWSHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.representations.dpop.DPoP;
import org.keycloak.util.JWKSUtils;

/**
 * Validates the DPoP proof of a request to a protected resource as a FAPI 2.0 resource server does (RFC 9449,
 * section 4.3). As FAPI 2.0 requires, it only accepts proofs signed with PS256, ES256 or EdDSA.
 */
final class DPoPProofValidator {

    private static final String DPOP_JWT_TYPE = "dpop+jwt";

    // The signature algorithms FAPI 2.0 permits (FAPI 2.0 Security Profile, section 5.4.1)
    private static final Set<String> FAPI2_ALGORITHMS = Set.of(Algorithm.PS256, Algorithm.ES256, Algorithm.EdDSA);

    // The JWK parameters holding private or symmetric key material (RFC 7518, section 6)
    private static final Set<String> PRIVATE_KEY_PARAMETERS = Set.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");

    // How long a proof is accepted after it was issued, and the tolerated clock difference, as Keycloak's defaults
    private static final Duration LIFETIME = Duration.ofSeconds(10);
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(15);

    private final Clock clock;
    // The jti of the accepted proofs, with the time from which the proof is rejected as too old anyway
    private final Map<String, Instant> usedJtis = new ConcurrentHashMap<>();

    DPoPProofValidator(Clock clock) {
        // Parsing the public key of a proof needs the crypto provider
        if (!CryptoIntegration.isInitialised()) {
            CryptoIntegration.setProvider(new DefaultCryptoProvider());
        }
        this.clock = clock;
    }

    /**
     * Validates the proof sent with the access token in a request.
     *
     * @param method the HTTP method of the request
     * @param uri the URI of the request
     * @return the SHA-256 thumbprint of the key which signed the proof (RFC 7638), which the access token must be
     *         bound to
     */
    String validate(String proof, String method, URI uri, String accessToken) throws VerificationException {
        JWSInput jws;
        JWSHeader header;
        DPoP claims;
        try {
            jws = new JWSInput(proof);
            header = jws.getHeader();
            claims = jws.readJsonContent(DPoP.class);
        } catch (Exception e) {
            throw new VerificationException("Malformed DPoP proof", e);
        }
        // The JSON text null is read as no header or no claims
        if (header == null || claims == null) {
            throw new VerificationException("Malformed DPoP proof");
        }
        if (!DPOP_JWT_TYPE.equals(header.getType())) {
            throw new VerificationException("Invalid or missing type of the DPoP proof");
        }
        String algorithm = header.getRawAlgorithm();
        if (algorithm == null || !FAPI2_ALGORITHMS.contains(algorithm)) {
            throw new VerificationException("DPoP proof signature algorithm not permitted by FAPI 2.0");
        }
        JWK jwk = header.getKey();
        verifySignature(jws, algorithm, jwk);

        if (isBlank(claims.getId()) || isBlank(claims.getHttpMethod()) || isBlank(claims.getHttpUri())
                || claims.getIat() == null) {
            throw new VerificationException("DPoP proof without jti, htm, htu or iat");
        }
        if (!method.equals(claims.getHttpMethod())) {
            throw new VerificationException("DPoP proof for another HTTP method");
        }
        if (!sameUri(claims.getHttpUri(), uri)) {
            throw new VerificationException("DPoP proof for another HTTP URI");
        }
        Instant now = clock.instant();
        Instant issuedAt;
        Instant expiry;
        try {
            issuedAt = Instant.ofEpochSecond(claims.getIat());
            expiry = issuedAt.plus(LIFETIME).plus(CLOCK_SKEW);
        } catch (DateTimeException | ArithmeticException e) {
            // iat is any number the sender of the proof chose, so not necessarily a time
            throw new VerificationException("DPoP proof not issued at a valid time", e);
        }
        if (issuedAt.isAfter(now.plus(CLOCK_SKEW)) || expiry.isBefore(now)) {
            throw new VerificationException("DPoP proof not issued within the acceptable time");
        }
        if (claims.getAccessTokenHash() == null || !MessageDigest.isEqual(
                Base64Url.encode(sha256(accessToken.getBytes(StandardCharsets.US_ASCII))).getBytes(StandardCharsets.US_ASCII),
                claims.getAccessTokenHash().getBytes(StandardCharsets.US_ASCII))) {
            throw new VerificationException("DPoP proof for another access token");
        }
        usedJtis.values().removeIf(now::isAfter);
        if (usedJtis.putIfAbsent(claims.getId(), expiry) != null) {
            throw new VerificationException("DPoP proof used before");
        }
        return JWKSUtils.computeThumbprint(jwk);
    }

    private static void verifySignature(JWSInput jws, String algorithm, JWK jwk) throws VerificationException {
        if (jwk == null) {
            throw new VerificationException("DPoP proof without the public key");
        }
        if (!Collections.disjoint(jwk.getOtherClaims().keySet(), PRIVATE_KEY_PARAMETERS)) {
            throw new VerificationException("DPoP proof with private key material");
        }
        // FAPI 2.0 only permits the Ed25519 variant of EdDSA
        if (Algorithm.EdDSA.equals(algorithm)
                && !Algorithm.Ed25519.equals(jwk.getOtherClaim(OKPPublicJWK.CRV, String.class))) {
            throw new VerificationException("DPoP proof not signed with an Ed25519 key");
        }
        boolean valid;
        try {
            KeyWrapper key = JWKSUtils.getKeyWrapper(jwk);
            if (key == null || key.getPublicKey() == null) {
                throw new VerificationException("DPoP proof with an unsupported public key");
            }
            key.setAlgorithm(algorithm);
            SignatureVerifierContext verifier = Algorithm.ES256.equals(algorithm)
                    ? new ECDSASignatureVerifierContext(key)
                    : new AsymmetricSignatureVerifierContext(key);
            valid = verifier.verify(jws.getEncodedSignatureInput().getBytes(StandardCharsets.UTF_8), jws.getSignature());
        } catch (RuntimeException e) {
            throw new VerificationException("DPoP proof with a malformed public key", e);
        }
        if (!valid) {
            throw new VerificationException("Invalid signature of the DPoP proof");
        }
    }

    // Compares the URIs without their query and fragment, the scheme and host case-insensitively and the port by
    // the default of the scheme (RFC 9449, section 4.3)
    private static boolean sameUri(String htu, URI expected) {
        URI actual;
        try {
            actual = new URI(htu).normalize();
        } catch (URISyntaxException e) {
            return false;
        }
        return actual.getScheme() != null && actual.getScheme().equalsIgnoreCase(expected.getScheme())
                && actual.getHost() != null && actual.getHost().equalsIgnoreCase(expected.getHost())
                && port(actual) == port(expected)
                && path(actual).equals(path(expected));
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String path(URI uri) {
        return uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
