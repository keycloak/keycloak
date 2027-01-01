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

package org.keycloak.utils;

import java.net.IDN;
import java.util.Map;

import org.keycloak.email.EmailException;
import org.keycloak.email.EmailSenderProvider;
import org.keycloak.models.KeycloakSession;

/**
 * SMTP utility methods.
 *
 * @author rmartinc
 */
public class SMTPUtil {

    private SMTPUtil() {
        // static helper class
    }

    /**
     * Validates the configuration using the email sender provider.
     *
     * @param session The keycloak session to use
     * @param config The configuration to validate
     * @throws EmailException If some error is found in the configuration
     */
    public static void checkSMTPConfiguration(KeycloakSession session, Map<String, String> config) throws EmailException {
        if (config == null || config.isEmpty()) {
            return;
        }

        final EmailSenderProvider sender = session.getProvider(EmailSenderProvider.class);
        if (sender == null) {
            throw new EmailException("Email sender provider is disabled or not configured");
        }
        sender.validate(config);
    }

    /**
     * Converts an email address to its ASCII representation using punycode
     * (IDN.toASCII) for the domain part. The local part is not modified.
     *
     * @param email The email to convert
     * @return The converted email or null (if IDN.toASCII throws an exception)
     */
    public static String convertIDNEmailAddress(String email) {
        final int idx = email == null ? -1 : email.lastIndexOf('@');
        if (idx < 0) {
            return email;
        }
        try {
            String domain = email.substring(idx + 1);
            String asciiDomain = IDN.toASCII(domain);
            // Java's IDNA2003 conversion maps "straße.de" to "strasse.de", although these are distinct domains.
            // The intended A-label is "xn--strae-oqa.de" under non-transitional IDNA processing.
            // Ignore ASCII letter casing when checking the round trip, but keep non-ASCII characters exact.
            // Reject a conversion that does not round-trip instead of delivering mail to the mapped domain.
            // Such an address needs SMTPUTF8 or a non-transitional IDNA converter to preserve its destination.
            if (!domain.chars().allMatch(c -> c < 128) && !equalsIgnoringAsciiCase(IDN.toUnicode(asciiDomain), domain)) {
                return null;
            }
            return email.substring(0, idx) + '@' + asciiDomain;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean equalsIgnoringAsciiCase(String left, String right) {
        if (left.length() != right.length()) {
            return false;
        }
        for (int i = 0; i < left.length(); i++) {
            char leftChar = left.charAt(i);
            char rightChar = right.charAt(i);
            if (leftChar >= 'A' && leftChar <= 'Z') {
                leftChar += 'a' - 'A';
            }
            if (rightChar >= 'A' && rightChar <= 'Z') {
                rightChar += 'a' - 'A';
            }
            if (leftChar != rightChar) {
                return false;
            }
        }
        return true;
    }
}
