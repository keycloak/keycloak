package org.keycloak;

import java.nio.charset.StandardCharsets;

import org.keycloak.common.VerificationException;
import org.keycloak.common.util.Base64Url;
import org.keycloak.representations.AccessToken;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class TokenVerifierTest {

    @Test
    public void tokenWithoutAlgorithmIsRejectedOnEveryCall() {
        assertRejectedOnEveryCall("{\"typ\":\"JWT\"}", "{}");
    }

    @Test
    public void tokenWithNullPayloadIsRejectedOnEveryCall() {
        assertRejectedOnEveryCall("{\"alg\":\"RS256\"}", "null");
    }

    private void assertRejectedOnEveryCall(String header, String payload) {
        TokenVerifier<AccessToken> verifier = TokenVerifier.create(encode(header) + "." + encode(payload) + ".ZmFrZQ", AccessToken.class);

        assertThrows(VerificationException.class, verifier::getToken);
        assertThrows(VerificationException.class, verifier::getHeader);
    }

    private String encode(String json) {
        return Base64Url.encode(json.getBytes(StandardCharsets.UTF_8));
    }

}
