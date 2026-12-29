package org.keycloak.services.util;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.keycloak.jose.jws.crypto.HashUtils;
import org.keycloak.models.SingleUseObjectProvider;

import org.keycloak.common.VerificationException;
import org.keycloak.http.HttpRequest;
import org.keycloak.services.resteasy.HttpRequestImpl;
import org.keycloak.utils.AbstractUtilSessionTest;

import org.jboss.resteasy.mock.MockHttpRequest;
import org.junit.jupiter.api.Test;

import org.apache.commons.codec.binary.Hex;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DPoPUtilTests extends AbstractUtilSessionTest {
    private static final String URL = "http://localhost/test";
    private static final long IAT = 1_000_000_000L;

    @Test
    public void testRejectsUnsupportedJwkKeyType() {
        String jwkJson = "{\"kty\":\"foo\",\"kid\":\"invalid-kid\",\"alg\":\"RS256\"}";
        String headerJson = "{\"typ\":\"dpop+jwt\",\"alg\":\"RS256\",\"jwk\":" + jwkJson + "}";
        String payloadJson = "{\"jti\":\"test-jti\",\"htm\":\"GET\",\"htu\":\"http://localhost/test\",\"iat\":" + IAT + "}";

        String header = encode(headerJson);
        String payload = encode(payloadJson);
        String dpop = header + "." + payload + "." + "sig";

        createHttpRequest("GET", dpop);

        DPoPUtil.Validator validator = new DPoPUtil.Validator(session)
                .request(session.getContext().getHttpRequest())
                .uriInfo(session.getContext().getUri());

        VerificationException thrown = assertThrows(VerificationException.class, validator::validate);
        assertThat(thrown.getMessage(), containsString("Unsupported key type"));
    }

    private static void createHttpRequest(String httpMethod, String dpop) {
        MockHttpRequest mockRequest = MockHttpRequest.create(httpMethod, URI.create(URL), URI.create(URL));
        mockRequest.header("DPoP", dpop);
        HttpRequest httpRequest = new HttpRequestImpl(mockRequest);
        session.getContext().setHttpRequest(httpRequest);
    }

    private static String encode(String data) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(data.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void testReplayCheckFirstUseSucceedsAndReuseIsRejected() {
        InMemorySingleUseObjectProvider singleUseCache = new InMemorySingleUseObjectProvider();

        assertTrue(DPoPUtil.recordProofUse(singleUseCache, "test-jti", URL, 300));
        assertFalse(DPoPUtil.recordProofUse(singleUseCache, "test-jti", URL, 300));
    }

    @Test
    public void testReplayCheckUsesSha256Key() {
        InMemorySingleUseObjectProvider singleUseCache = new InMemorySingleUseObjectProvider();

        assertTrue(DPoPUtil.recordProofUse(singleUseCache, "test-jti", URL, 300));

        String hashKey = "test-jti" + "\n" + URL;
        String sha256Key = Hex.encodeHexString(HashUtils.hash("SHA-256", hashKey.getBytes(StandardCharsets.UTF_8)));
        String sha1Key = Hex.encodeHexString(HashUtils.hash("SHA1", hashKey.getBytes(StandardCharsets.UTF_8)));
        assertTrue(singleUseCache.contains(sha256Key));
        assertFalse(singleUseCache.contains(sha1Key));
    }

    @Test
    public void testReplayCheckRejectsProofRecordedBeforeUpgrade() {
        InMemorySingleUseObjectProvider singleUseCache = new InMemorySingleUseObjectProvider();

        // Entry written by the previous code, keyed by the legacy SHA-1 hash
        String hashKey = "test-jti" + "\n" + URL;
        String legacyKey = Hex.encodeHexString(HashUtils.hash("SHA1", hashKey.getBytes(StandardCharsets.UTF_8)));
        singleUseCache.put(legacyKey, 300, Map.of());

        assertFalse(DPoPUtil.recordProofUse(singleUseCache, "test-jti", URL, 300));
    }

    private static class InMemorySingleUseObjectProvider implements SingleUseObjectProvider {

        private final Map<String, Map<String, String>> store = new HashMap<>();

        @Override
        public void put(String key, long lifespanSeconds, Map<String, String> notes) {
            store.put(key, notes);
        }

        @Override
        public Map<String, String> get(String key) {
            return store.get(key);
        }

        @Override
        public Map<String, String> remove(String key) {
            return store.remove(key);
        }

        @Override
        public boolean replace(String key, Map<String, String> notes) {
            if (!store.containsKey(key)) {
                return false;
            }
            store.put(key, notes);
            return true;
        }

        @Override
        public boolean putIfAbsent(String key, long lifespanInSeconds) {
            return store.putIfAbsent(key, Map.of()) == null;
        }

        @Override
        public boolean contains(String key) {
            return store.containsKey(key);
        }

        @Override
        public void close() {
        }
    }
}
