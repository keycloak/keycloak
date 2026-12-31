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

package org.keycloak.jose.jws;

import java.nio.charset.StandardCharsets;

import org.keycloak.common.util.Base64Url;

import org.junit.Assert;
import org.junit.Test;

public class JWSInputTest {

    private static final String SIGNING_INPUT = Base64Url.encode("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8))
            + "." + Base64Url.encode("{\"sub\":\"alice\"}".getBytes(StandardCharsets.UTF_8));

    // four octets, so the segment is six characters with four unused bits, and it contains '-' and '_'
    private static final byte[] SIGNATURE = { (byte) 0xfb, (byte) 0xff, (byte) 0xbf, 0x01 };
    private static final String CANONICAL = Base64Url.encode(SIGNATURE);

    @Test
    public void acceptsCanonicalSignature() throws JWSInputException {
        Assert.assertEquals("-_-_AQ", CANONICAL);
        JWSInput input = new JWSInput(SIGNING_INPUT + "." + CANONICAL);
        Assert.assertArrayEquals(SIGNATURE, input.getSignature());
        Assert.assertEquals(CANONICAL, input.getEncodedSignature());
    }

    @Test
    public void acceptsTokenWithoutSignature() throws JWSInputException {
        JWSInput input = new JWSInput(SIGNING_INPUT);
        Assert.assertNull(input.getSignature());
    }

    @Test
    public void rejectsPaddedSignature() {
        assertRejected(CANONICAL + "==");
    }

    @Test
    public void rejectsDataAfterPadding() {
        assertRejected(CANONICAL + "==AAAA");
    }

    @Test
    public void rejectsStandardBase64Alphabet() {
        assertRejected(CANONICAL.replace('-', '+').replace('_', '/'));
    }

    @Test
    public void rejectsNonZeroUnusedBits() {
        // "AQ" ends in 0x01: the 'Q' carries its last two bits and four unused zero bits, 'R' sets one of those
        String variant = CANONICAL.substring(0, CANONICAL.length() - 1) + "R";
        Assert.assertArrayEquals("the variant decodes to the same octets", SIGNATURE, Base64Url.decode(variant));
        assertRejected(variant);
    }

    @Test
    public void rejectsTrailingDots() {
        String token = SIGNING_INPUT + "." + CANONICAL;
        Assert.assertThrows(JWSInputException.class, () -> new JWSInput(token + "."));
        Assert.assertThrows(JWSInputException.class, () -> new JWSInput(token + ".."));
    }

    @Test
    public void acceptsEmptySignature() throws JWSInputException {
        // RFC 7515, appendix A.5: an unsecured JWS ends with the dot before its empty signature
        JWSInput input = new JWSInput(SIGNING_INPUT + ".");
        Assert.assertNull(input.getSignature());
    }

    private static void assertRejected(String encodedSignature) {
        Assert.assertArrayEquals("the variant decodes to the same octets", SIGNATURE, Base64Url.decode(encodedSignature));
        Assert.assertThrows(JWSInputException.class, () -> new JWSInput(SIGNING_INPUT + "." + encodedSignature));
    }
}
