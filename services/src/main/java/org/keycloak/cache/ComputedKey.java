package org.keycloak.cache;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

import org.keycloak.common.util.Base64Url;
import org.keycloak.crypto.JavaAlgorithm;

class ComputedKey {

    private ComputedKey() {
    }

    public static String computeKey(String realm, String type, String alternativeKey) {
        MessageDigest md = newDigest("issuer", realm, type);
        updateField(md, alternativeKey);
        return Base64Url.encode(md.digest());
    }

    public static String computeKey(String realm, String type, Map<String, String> attributes) {
        MessageDigest md = newDigest("attributes", realm, type);
        attributes.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            updateField(md, e.getKey());
            updateField(md, e.getValue());
        });
        return Base64Url.encode(md.digest());
    }

    private static MessageDigest newDigest(String lookup, String realm, String type) {
        try {
            MessageDigest md = MessageDigest.getInstance(JavaAlgorithm.SHA256);
            updateField(md, lookup);
            updateField(md, realm);
            updateField(md, type);
            return md;
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    private static void updateField(MessageDigest md, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        md.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        md.update(bytes);
    }

}
