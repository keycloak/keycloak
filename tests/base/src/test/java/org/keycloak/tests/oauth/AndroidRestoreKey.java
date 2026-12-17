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
package org.keycloak.tests.oauth;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.LinkedHashMap;
import java.util.Map;

import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import com.webauthn4j.converter.AttestationObjectConverter;
import com.webauthn4j.converter.AuthenticatorDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.attestation.AttestationObject;
import com.webauthn4j.data.attestation.authenticator.AAGUID;
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData;
import com.webauthn4j.data.attestation.authenticator.AuthenticatorData;
import com.webauthn4j.data.attestation.authenticator.EC2COSEKey;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement;

/**
 * Stands in for the Android Credential Manager: creates a restore key and produces the registration and
 * authentication response JSON an app would get from it.
 */
class AndroidRestoreKey {

    private static final ObjectConverter CONVERTER = new ObjectConverter();

    KeyPair keyPair;
    private final byte[] credentialId = SecretGenerator.getInstance().randomBytes(32);
    private byte[] userHandle;

    /** Origin Google Play services reports for the app, {@code android:apk-key-hash:<hash>}. */
    String origin;
    boolean userPresent = true;
    /** Signature counter sent on authentication, zero when the authenticator does not count. */
    long signCount;

    AndroidRestoreKey(String origin) {
        this.origin = origin;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            keyPair = generator.generateKeyPair();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    String credentialId() {
        return Base64Url.encode(credentialId);
    }

    /** @param options the response of the registration options endpoint */
    String register(JsonNode options) throws Exception {
        userHandle = Base64Url.decode(options.get("user").get("id").asText());
        byte[] clientDataJSON = clientDataJSON("webauthn.create", options.get("challenge").asText());
        AttestedCredentialData attestedCredentialData = new AttestedCredentialData(AAGUID.ZERO, credentialId,
                EC2COSEKey.create((ECPublicKey) keyPair.getPublic(), COSEAlgorithmIdentifier.ES256));
        byte flags = (byte) (flags() | AuthenticatorData.BIT_AT);
        AttestationObject attestationObject = new AttestationObject(
                new AuthenticatorData<>(rpIdHash(options.get("rp").get("id").asText()), flags, 0, attestedCredentialData),
                new NoneAttestationStatement());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", Base64Url.encode(clientDataJSON));
        response.put("attestationObject", Base64Url.encode(new AttestationObjectConverter(CONVERTER).convertToBytes(attestationObject)));
        return publicKeyCredential(response);
    }

    /** @param options the response of the authentication options endpoint */
    String authenticate(JsonNode options) throws Exception {
        byte[] clientDataJSON = clientDataJSON("webauthn.get", options.get("challenge").asText());
        byte[] authenticatorData = new AuthenticatorDataConverter(CONVERTER)
                .convert(new AuthenticatorData<>(rpIdHash(options.get("rpId").asText()), flags(), signCount));

        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(keyPair.getPrivate());
        signature.update(authenticatorData);
        signature.update(MessageDigest.getInstance("SHA-256").digest(clientDataJSON));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", Base64Url.encode(clientDataJSON));
        response.put("authenticatorData", Base64Url.encode(authenticatorData));
        response.put("signature", Base64Url.encode(signature.sign()));
        response.put("userHandle", Base64Url.encode(userHandle));
        return publicKeyCredential(response);
    }

    // Restore keys are backup eligible and never user verified
    private byte flags() {
        return (byte) (AuthenticatorData.BIT_BE | (userPresent ? AuthenticatorData.BIT_UP : 0));
    }

    private byte[] clientDataJSON(String type, String challenge) throws Exception {
        Map<String, Object> clientData = new LinkedHashMap<>();
        clientData.put("type", type);
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        // Android adds the package name only when the key is created
        if ("webauthn.create".equals(type)) {
            clientData.put("androidPackageName", "org.keycloak.test");
        }
        return JsonSerialization.writeValueAsBytes(clientData);
    }

    private String publicKeyCredential(Map<String, Object> response) throws Exception {
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("id", credentialId());
        credential.put("rawId", credentialId());
        credential.put("type", "public-key");
        credential.put("response", response);
        return JsonSerialization.writeValueAsString(credential);
    }

    private static byte[] rpIdHash(String rpId) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(rpId.getBytes(StandardCharsets.UTF_8));
    }
}
