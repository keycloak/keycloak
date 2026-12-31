/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.sdjwt.vp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.common.VerificationException;
import org.keycloak.common.util.Base64Url;
import org.keycloak.crypto.JavaAlgorithm;
import org.keycloak.crypto.SignatureSignerContext;
import org.keycloak.crypto.SignatureVerifierContext;
import org.keycloak.sdjwt.IssuerSignedJWT;
import org.keycloak.sdjwt.IssuerSignedJwtVerificationOpts;
import org.keycloak.sdjwt.SdJwtUtils;
import org.keycloak.sdjwt.SdJwtVerificationContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.keycloak.OID4VCConstants.CLAIM_NAME_SD_HASH_ALGORITHM;
import static org.keycloak.OID4VCConstants.CLAIM_NAME_SD_UNDISCLOSED_ARRAY;
import static org.keycloak.OID4VCConstants.SDJWT_DELIMITER;
import static org.keycloak.OID4VCConstants.SD_HASH;

/**
 * @author <a href="mailto:francis.pouatcha@adorsys.com">Francis Pouatcha</a>
 */
public class SdJwtVP {
    private final String sdJwtVpString;
    private final IssuerSignedJWT issuerSignedJWT;

    private final Map<String, ArrayNode> claims;
    private final Map<String, String> disclosures;
    private final Map<String, String> recursiveDigests;
    private final List<String> ghostDigests;
    private final String hashAlgorithm;

    private final Optional<KeyBindingJWT> keyBindingJWT;
    private final SdJwtVerificationContext sdJwtVerificationContext;

    public Map<String, ArrayNode> getClaims() {
        return claims;
    }

    public IssuerSignedJWT getIssuerSignedJWT() {
        return issuerSignedJWT;
    }

    public Map<String, String> getDisclosures() {
        return disclosures;
    }

    public Collection<String> getDisclosuresString() {
        return disclosures.values();
    }

    public Map<String, String> getRecursiveDigests() {
        return recursiveDigests;
    }

    public Collection<String> getGhostDigests() {
        return ghostDigests;
    }

    public String getHashAlgorithm() {
        return hashAlgorithm;
    }

    public Optional<KeyBindingJWT> getKeyBindingJWT() {
        return keyBindingJWT;
    }

    private SdJwtVP(String sdJwtVpString, String hashAlgorithm, IssuerSignedJWT issuerSignedJWT,
            Map<String, ArrayNode> claims, Map<String, String> disclosures, Map<String, String> recursiveDigests,
            List<String> ghostDigests, Optional<KeyBindingJWT> keyBindingJWT) {
        this.sdJwtVpString = sdJwtVpString;
        this.hashAlgorithm = hashAlgorithm;
        this.issuerSignedJWT = issuerSignedJWT;
        this.claims = Collections.unmodifiableMap(claims);
        this.disclosures = Collections.unmodifiableMap(disclosures);
        this.recursiveDigests = Collections.unmodifiableMap(recursiveDigests);
        this.ghostDigests = Collections.unmodifiableList(ghostDigests);
        this.keyBindingJWT = keyBindingJWT;

        // Instantiate context for verification
        this.sdJwtVerificationContext = new SdJwtVerificationContext(
                this.sdJwtVpString,
                this.issuerSignedJWT,
                this.disclosures,
                this.keyBindingJWT.orElse(null)
        );
    }

    public static SdJwtVP of(String sdJwtString) {
        int disclosureStart = sdJwtString.indexOf(SDJWT_DELIMITER);
        int disclosureEnd = sdJwtString.lastIndexOf(SDJWT_DELIMITER);

        if (disclosureStart == -1) {
            throw new IllegalArgumentException("SD-JWT is malformed, expected to contain a '" + SDJWT_DELIMITER + "'");
        }

        String issuerSignedJWTString = sdJwtString.substring(0, disclosureStart);
        String disclosuresString = "";

        if (disclosureEnd > disclosureStart) {
            disclosuresString = sdJwtString.substring(disclosureStart + 1, disclosureEnd);
        }

        IssuerSignedJWT issuerSignedJWT = new IssuerSignedJWT(issuerSignedJWTString);

        ObjectNode issuerPayload = issuerSignedJWT.getPayload();
        String hashAlgorithm = Optional.ofNullable(issuerPayload.get(CLAIM_NAME_SD_HASH_ALGORITHM))
                                       .map(JsonNode::asText)
                                       .orElse(JavaAlgorithm.SHA256.toLowerCase());

        Map<String, ArrayNode> claims = new HashMap<>();
        Map<String, String> disclosures = new HashMap<>();

        List<String> split = Arrays.stream(disclosuresString.split(SDJWT_DELIMITER))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());

        for (String disclosure : split) {
            String disclosureDigest = SdJwtUtils.hashAndBase64EncodeNoPad(disclosure.getBytes(), hashAlgorithm);
            if (disclosures.containsKey(disclosureDigest)) {
                throw new IllegalArgumentException("Duplicate disclosure digest");
            }
            disclosures.put(disclosureDigest, disclosure);
            ArrayNode disclosureData;
            try {
                disclosureData = (ArrayNode) SdJwtUtils.mapper.readTree(Base64Url.decode(disclosure));
                claims.put(disclosureDigest, disclosureData);
            } catch (IOException e) {
                throw new IllegalArgumentException("Invalid disclosure data");
            }
        }
        Set<String> allDigests = claims.keySet();
        Set<String> issuerDigests = new HashSet<>();
        collectDigestValues(issuerPayload, allDigests, issuerDigests);

        Map<String, String> nestedDigestParents = new HashMap<>();
        claims.forEach((parentDigest, claim) -> collectNestedDigests(claim, allDigests, parentDigest, nestedDigestParents));

        Map<String, String> recursiveDigests = new HashMap<>();
        List<String> ghostDigests = new ArrayList<>();
        for (String disclosureDigest : allDigests) {
            if (issuerDigests.contains(disclosureDigest)) {
                continue;
            }
            String parentDigest = nestedDigestParents.get(disclosureDigest);
            if (parentDigest != null) {
                recursiveDigests.put(disclosureDigest, parentDigest);
            } else {
                ghostDigests.add(disclosureDigest);
            }
        }

        Optional<KeyBindingJWT> keyBindingJWT = Optional.empty();
        if (sdJwtString.length() > disclosureEnd + 1) {
            String keyBindingJWTString = sdJwtString.substring(disclosureEnd + 1);
            keyBindingJWT = Optional.of(new KeyBindingJWT(keyBindingJWTString));
        }

        // Drop the key binding String if any. As it is held by the keyBindingJwtObject
        String sdJWtVPString = sdJwtString.substring(0, disclosureEnd + 1);

        return new SdJwtVP(sdJWtVPString, hashAlgorithm, issuerSignedJWT, claims, disclosures, recursiveDigests,
                ghostDigests, keyBindingJWT);

    }

    public JsonNode getCnfClaim() {
        return issuerSignedJWT.getCnfClaim().orElse(null);
    }

    /**
     * Create new Sd-JWT presentation from this Sd-JWT
     *
     * @param disclosureDigests Disclosure digests (hashes) of the claims to disclose.
     * @param discloseAllClaims When the parameter is true, then disclosureDigests parameter is ignored and everything is presented. When false, then only claims specified
     *                         by disclosureDigests are presented
     * @param keyBindingClaims Key binding claims. When omitted, created presentation may not contain key-binding
     * @param holdSignatureSignerContext Useful for signing the key-binding JWT
     * @return String with new Sd-JWT presentation with added key-binding and selected disclosed claims
     */
    public String present(List<String> disclosureDigests,
                          boolean discloseAllClaims,
                          ObjectNode keyBindingClaims,
                          SignatureSignerContext holdSignatureSignerContext) {
        StringBuilder sb = new StringBuilder();
        if (discloseAllClaims) {
            // disclose everything
            sb.append(sdJwtVpString);
        } else {
            sb.append(issuerSignedJWT.getJws());
            sb.append(SDJWT_DELIMITER);
            if (disclosureDigests != null) {
                for (String disclosureDigest : disclosureDigests) {
                    sb.append(disclosures.get(disclosureDigest));
                    sb.append(SDJWT_DELIMITER);
                }
            }
        }
        String unboundPresentation = sb.toString();
        if (keyBindingClaims == null || holdSignatureSignerContext == null) {
            return unboundPresentation;
        }
        String sd_hash = SdJwtUtils.hashAndBase64EncodeNoPad(unboundPresentation.getBytes(), getHashAlgorithm());
        keyBindingClaims.put(SD_HASH, sd_hash);
        KeyBindingJWT keyBindingJWT = KeyBindingJWT.builder()
                .withPayload(keyBindingClaims)
                .withSignerContext(holdSignatureSignerContext)
                .build();
        sb.append(keyBindingJWT.getJws());
        return sb.toString();
    }


    /**
     * Create new Sd-JWT presentation from this Sd-JWT. It works same like {@link #present(List, boolean, ObjectNode, SignatureSignerContext)} but it allows
     * to specify the names of the claims to present (EG. given_name, family_name) instead of specifying disclosureDigests
     *
     * @param claimsToDisclose Names of the claims to disclose (EG. given_name, family_name)
     * @param discloseAllClaims Used in case that claimsToDisclose is empty or null. In case this is true, all the claims from this SdJWT will be disclosed.
     *                          If it is false, then only claims specified by claimsToDisclose parameter would be disclosed
     * @param keyBindingClaims Key binding claims. When omitted, created presentation may not contain key-binding
     * @param holdSignatureSignerContext Useful for signing the key-binding JWT
     * @return String with new Sd-JWT presentation with added key-binding and selected disclosed claims
     */
    public String presentWithSpecifiedClaims(List<String> claimsToDisclose,
                                             boolean discloseAllClaims,
                                             ObjectNode keyBindingClaims,
                                             SignatureSignerContext holdSignatureSignerContext) {
        if (discloseAllClaims) {
            return present(null, true, keyBindingClaims, holdSignatureSignerContext);
        } else {
            List<String> digests = getClaims().entrySet().stream()
                    .filter(entry -> {
                        ArrayNode node = entry.getValue();
                        if (node.size() == 3) {
                            // Whole-claim disclosure [salt, name, value]: match by claim name.
                            String claimName = node.get(1).asText();
                            return claimsToDisclose.contains(claimName);
                        } else if (node.size() == 2) {
                            // Array-element disclosure [salt, value]: match by the
                            // containing array claim name from the issuer payload.
                            String containingClaimName = findContainingArrayClaimName(entry.getKey());
                            return containingClaimName != null
                                    && claimsToDisclose.contains(containingClaimName);
                        }
                        return false;
                    })
                    .map(Map.Entry::getKey)
                    .sorted()
                    .collect(Collectors.toList());

            return present(digests, false, keyBindingClaims, holdSignatureSignerContext);
        }
    }

    /**
     * Finds the top-level array claim name in the issuer payload whose visible array
     * contains the given disclosure digest. Returns {@code null} if the digest is not
     * anchored in any top-level array.
     * <p>
     * An undisclosed array element is anchored by an object placeholder
     * {@code {"...":"<digest>"}} (see {@link org.keycloak.sdjwt.UndisclosedArrayElement}),
     * so the digest must be looked up inside each element rather than compared to the
     * element itself.
     */
    private String findContainingArrayClaimName(String disclosureDigest) {
        ObjectNode payload = issuerSignedJWT.getPayload();
        Iterator<Entry<String, JsonNode>> fields = payload.fields();
        while (fields.hasNext()) {
            Entry<String, JsonNode> field = fields.next();
            JsonNode value = field.getValue();
            if (value != null && value.isArray()) {
                for (JsonNode element : value) {
                    if (element.isObject() && element.has(CLAIM_NAME_SD_UNDISCLOSED_ARRAY)
                            && disclosureDigest.equals(element.get(CLAIM_NAME_SD_UNDISCLOSED_ARRAY).asText())) {
                        return field.getKey();
                    }
                }
            }
        }
        return null;
    }

    /**
     * Verifies SD-JWT presentation.
     *
     * @param issuerVerifyingKeys             Verifying keys for validating the Issuer-signed JWT. The caller
     *                                        is responsible for establishing trust in that the keys belong
     *                                        to the intended issuer.
     * @param issuerSignedJwtVerificationOpts Options to parameterize the Issuer-Signed JWT verification.
     * @param keyBindingJwtVerificationOpts   Options to parameterize the Key Binding JWT verification.
     *                                        Must, among others, specify the Verifier's policy whether
     *                                        to check Key Binding.
     * @throws VerificationException if verification failed
     */
    public void verify(List<SignatureVerifierContext> issuerVerifyingKeys,
                       IssuerSignedJwtVerificationOpts issuerSignedJwtVerificationOpts,
                       KeyBindingJwtVerificationOpts keyBindingJwtVerificationOpts)
            throws VerificationException
    {
        sdJwtVerificationContext.verifyPresentation(
                issuerVerifyingKeys,
                issuerSignedJwtVerificationOpts,
                keyBindingJwtVerificationOpts,
                null
        );
    }

    /**
     * Retrieve verification context for advanced scenarios.
     */
    public SdJwtVerificationContext getSdJwtVerificationContext() {
        return sdJwtVerificationContext;
    }

    private static void collectDigestValues(JsonNode node, Set<String> digests, Set<String> matches) {
        if (node == null) {
            return;
        }
        if (node.isValueNode()) {
            String value = node.asText();
            if (digests.contains(value)) {
                matches.add(value);
            }
            return;
        }
        if (node.isArray() || node.isObject()) {
            for (JsonNode child : node) {
                collectDigestValues(child, digests, matches);
            }
        }
    }

    private static void collectNestedDigests(JsonNode node, Set<String> digests, String parentDigest,
            Map<String, String> nestedDigestParents) {
        if (node == null) {
            return;
        }
        if (node.isValueNode()) {
            String value = node.asText();
            if (!parentDigest.equals(value) && digests.contains(value)) {
                nestedDigestParents.putIfAbsent(value, parentDigest);
            }
            return;
        }
        if (node.isArray() || node.isObject()) {
            for (JsonNode child : node) {
                collectNestedDigests(child, digests, parentDigest, nestedDigestParents);
            }
        }
    }

    @Override
    public String toString() {
        return sdJwtVpString;
    }

    public String verbose() {
        StringBuilder sb = new StringBuilder();
        sb.append("Issuer Signed JWT: ");
        sb.append(issuerSignedJWT.getPayload());
        sb.append("\n");
        disclosures.forEach((digest, disclosure) -> {
            sb.append("\n");
            sb.append("Digest: ");
            sb.append(digest);
            sb.append("\n");
            sb.append("Disclosure: ");
            sb.append(disclosure);
            sb.append("\n");
            sb.append("Content: ");
            sb.append(claims.get(digest));
            sb.append("\n");
        });
        sb.append("\n");
        sb.append("Recursive Digests: ");
        sb.append(recursiveDigests);
        sb.append("\n");
        sb.append("\n");
        sb.append("Ghost Digests: ");
        sb.append(ghostDigests);
        sb.append("\n");
        sb.append("\n");
        if (keyBindingJWT.isPresent()) {
            sb.append("Key Binding JWT: ");
            sb.append("\n");
            sb.append(keyBindingJWT.get().getPayload().toString());
            sb.append("\n");
        }
        return sb.toString();
    }
}
