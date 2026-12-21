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

package org.keycloak.models.jpa.entities;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class IdentityProviderEntityDisplayNameKeyTest {

    @Test
    public void testBlankNamesHaveNoKey() {
        assertNull(IdentityProviderEntity.toDisplayNameKey(null));
        assertNull(IdentityProviderEntity.toDisplayNameKey(""));
        assertNull(IdentityProviderEntity.toDisplayNameKey(" \t\n"));
        assertNull(IdentityProviderEntity.toDisplayNameKey("\u2003"));
        assertNull(IdentityProviderEntity.toDisplayNameKey("\u00a0\u0001\u3000"));
    }

    @Test
    public void testKeyIgnoresSurroundingWhitespaceAndCase() {
        assertEquals("corporate sso", IdentityProviderEntity.toDisplayNameKey("\tCorporate SSO\n"));
        assertEquals("corporate  sso", IdentityProviderEntity.toDisplayNameKey(" CORPORATE  SSO "));
        // Unicode spaces at the ends, such as a pasted no-break space, are trimmed too; inside the name they are kept
        assertEquals("corporate sso", IdentityProviderEntity.toDisplayNameKey("\u00a0Corporate SSO\u2003"));
        assertEquals("corporate\u00a0sso", IdentityProviderEntity.toDisplayNameKey("Corporate\u00a0SSO"));
        assertEquals("Corporate SSO", IdentityProviderEntity.trimDisplayName("\u00a0\u0001 Corporate SSO\u202f\t"));
    }

    @Test
    public void testKeyIsNeverLongerThanTheName() {
        // DISPLAY_NAME_KEY has the size of PROVIDER_DISPLAY_NAME, also where lengths count UTF-8 bytes, such as Oracle.
        for (int c = Character.MIN_CODE_POINT; c <= Character.MAX_CODE_POINT; c++) {
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) {
                continue;
            }
            String name = "a" + Character.toString(c);
            String key = IdentityProviderEntity.toDisplayNameKey(name);
            if (key == null) {
                continue;
            }
            assertTrue("U+" + Integer.toHexString(c), key.length() <= name.length());
            assertTrue("U+" + Integer.toHexString(c), utf8Length(key) <= utf8Length(name));
        }
        assertEquals("\u023a\u023e", IdentityProviderEntity.toDisplayNameKey("\u2c65\u2c66"));
    }

    @Test
    public void testDifferentNamesHaveDifferentKeys() {
        // Every character must share its key only with characters that equalsIgnoreCase treats as equal.
        Map<String, Integer> firstWithKey = new HashMap<>();
        for (int c = Character.MIN_CODE_POINT; c <= Character.MAX_CODE_POINT; c++) {
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) {
                continue;
            }
            // surrounded by letters, so that trimming does not remove it
            String name = "a" + Character.toString(c) + "a";
            Integer first = firstWithKey.putIfAbsent(IdentityProviderEntity.toDisplayNameKey(name), c);
            if (first != null) {
                assertTrue("U+" + Integer.toHexString(first) + " and U+" + Integer.toHexString(c), name.equalsIgnoreCase("a" + Character.toString(first) + "a"));
            }
        }
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    public void testKeysAreEqualExactlyWhenNamesAreEqualIgnoringCase() {
        // The rename check and the duplicate lookup must agree, so the key must follow String.equalsIgnoreCase.
        for (int c = Character.MIN_CODE_POINT; c <= Character.MAX_CODE_POINT; c++) {
            if (Character.isSurrogate((char) c) && c <= Character.MAX_VALUE) {
                continue;
            }
            String name = "a" + Character.toString(c);
            for (int variant : new int[] {Character.toUpperCase(c), Character.toLowerCase(c), Character.toTitleCase(c), 'i', 'I', 's', 'k'}) {
                String other = "a" + Character.toString(variant);
                boolean equalIgnoringCase = name.equalsIgnoreCase(other);
                boolean equalKeys = IdentityProviderEntity.toDisplayNameKey(name).equals(IdentityProviderEntity.toDisplayNameKey(other));
                assertEquals("U+" + Integer.toHexString(c) + " and U+" + Integer.toHexString(variant), equalIgnoringCase, equalKeys);
            }
        }
    }
}
