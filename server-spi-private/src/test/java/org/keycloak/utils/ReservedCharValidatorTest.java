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
package org.keycloak.utils;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.keycloak.utils.ReservedCharValidator.ReservedCharException;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertThrows;

public class ReservedCharValidatorTest {

    @Test
    public void testValidIdentifier() {
        ReservedCharValidator.validate("my-realm_01");
    }

    @Test
    public void testNullIsAccepted() {
        ReservedCharValidator.validate(null);
    }

    @Test
    public void testReservedCharColon() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("my:realm"));
        assertThat(ex.getMessage(), containsString("':'"));
    }

    @Test
    public void testReservedCharSlash() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("my/realm"));
    }

    @Test
    public void testReservedCharPercent() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("test%realm"));
        assertThat(ex.getMessage(), containsString("'%'"));
    }

    @Test
    public void testReservedCharCaret() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("test^realm"));
        assertThat(ex.getMessage(), containsString("'^'"));
    }

    @Test
    public void testControlCharNull() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("realm\u0000"));
        assertThat(ex.getMessage(), containsString("0x0"));
    }

    @Test
    public void testControlCharTab() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("realm\t"));
        assertThat(ex.getMessage(), containsString("0x9"));
    }

    @Test
    public void testControlCharEscape() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("realm\u001B"));
        assertThat(ex.getMessage(), containsString("0x1b"));
    }

    @Test
    public void testControlCharNewline() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("realm\n"));
    }

    @Test
    public void testControlCharCarriageReturn() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validate("realm\r"));
    }

    @Test
    public void testValidateNoSpaceRejectsSpace() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateNoSpace("my realm"));
        assertThat(ex.getMessage(), containsString("Empty Space"));
    }

    @Test
    public void testValidateNoSpaceRejectsTab() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateNoSpace("realm\t"));
    }

    @Test
    public void testValidateNoSpaceAcceptsValid() {
        ReservedCharValidator.validateNoSpace("my-realm_01");
    }

    @Test
    public void testValidateNoControlCharsAcceptsUrl() {
        ReservedCharValidator.validateNoControlChars("https://example.com/my-app");
    }

    @Test
    public void testValidateNoControlCharsRejectsEscape() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateNoControlChars("my-app\u001B"));
        assertThat(ex.getMessage(), containsString("0x1b"));
    }

    @Test
    public void testValidateNoControlCharsRejectsDel() {
        ReservedCharException ex = assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateNoControlChars("my-app\u007F"));
        assertThat(ex.getMessage(), containsString("0x7f"));
    }

    @Test
    public void testValidateNoControlCharsAcceptsNull() {
        ReservedCharValidator.validateNoControlChars(null);
    }

    @Test
    public void testValidateLocalesRejectsPercent() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateLocales(Arrays.asList("en%US")));
    }

    @Test
    public void testValidateLocalesRejectsCurlyBrace() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateLocales(Arrays.asList("en{US}")));
    }

    @Test
    public void testValidateLocalesRejectsControlChar() {
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateLocales(Arrays.asList("en\u001B")));
    }

    @Test
    public void testValidateLocalesAcceptsValid() {
        ReservedCharValidator.validateLocales(Arrays.asList("en", "de", "pt-BR"));
    }

    @Test
    public void testValidateSecurityHeadersRejectsNewline() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Frame-Options", "DENY\nX-Injected: true");
        assertThrows(ReservedCharException.class,
                () -> ReservedCharValidator.validateSecurityHeaders(headers));
    }

    @Test
    public void testValidateSecurityHeadersAcceptsValid() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Frame-Options", "DENY");
        headers.put("Content-Security-Policy", "frame-src 'self'");
        ReservedCharValidator.validateSecurityHeaders(headers);
    }
}
