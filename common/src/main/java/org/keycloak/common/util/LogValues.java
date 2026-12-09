/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.common.util;

/**
 * Produces log-safe representations of values that callers or clients can influence.
 * Every character outside printable ASCII is escaped, so line breaks, terminal escape
 * sequences and bidirectional controls cannot forge or hide log content.
 *
 * <p>The returned {@link CharSequence} is lazy: escaping only happens when its content
 * is accessed, so no work is done when the log level is suppressed.
 */
public final class LogValues {

    public static final int DEFAULT_MAX_LENGTH = 255;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private LogValues() {
    }

    /**
     * Returns a lazy {@link CharSequence} whose {@code toString()} produces a single-quoted,
     * escaped representation of the value, truncated to at most {@link #DEFAULT_MAX_LENGTH}
     * characters.
     */
    public static CharSequence quote(String value) {
        return quote(value, DEFAULT_MAX_LENGTH);
    }

    /**
     * Returns a lazy {@link CharSequence} whose {@code toString()} produces a single-quoted,
     * escaped representation of the value, truncated to at most {@code maxLength} characters
     * of the original value.
     */
    public static CharSequence quote(String value, int maxLength) {
        return new LazyQuoted(value, maxLength);
    }

    static String doQuote(String value, int maxLength) {
        if (value == null) {
            return "null";
        }
        boolean cut = value.length() > maxLength;
        int length = cut ? maxLength : value.length();
        StringBuilder out = new StringBuilder(length + 8).append('\'');
        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (c == '\'') {
                out.append('\\').append(c);
            } else if (c == '\\') {
                out.append('\\').append(c);
            } else if (c >= 0x20 && c < 0x7f) {
                out.append(c);
            } else {
                out.append("\\u").append(HEX[c >> 12 & 0xf]).append(HEX[c >> 8 & 0xf])
                        .append(HEX[c >> 4 & 0xf]).append(HEX[c & 0xf]);
            }
        }
        if (cut) {
            out.append("...'").append(" (").append(value.length()).append(" total)");
        } else {
            out.append('\'');
        }
        return out.toString();
    }

    private static final class LazyQuoted implements CharSequence {

        private final String value;
        private final int maxLength;
        private String result;

        LazyQuoted(String value, int maxLength) {
            this.value = value;
            this.maxLength = maxLength;
        }

        private String materialize() {
            if (result == null) {
                result = doQuote(value, maxLength);
            }
            return result;
        }

        @Override
        public int length() {
            return materialize().length();
        }

        @Override
        public char charAt(int index) {
            return materialize().charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return materialize().subSequence(start, end);
        }

        @Override
        public String toString() {
            return materialize();
        }
    }
}
