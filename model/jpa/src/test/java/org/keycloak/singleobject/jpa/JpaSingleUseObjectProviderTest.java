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

package org.keycloak.singleobject.jpa;

import org.keycloak.models.ModelValidationException;

import org.junit.Test;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

public class JpaSingleUseObjectProviderTest {

    @Test
    public void keyThatDoesNotFitInTheColumnIsRejectedAsInvalidBeforeUsingTheDatabase() {
        // No session is needed, as the key is checked before the database is used
        JpaSingleUseObjectProvider provider = new JpaSingleUseObjectProvider(null);

        assertThrows(ModelValidationException.class,
                () -> provider.putIfAbsent("x".repeat(JpaSingleUseObjectProvider.MAX_KEY_LENGTH + 1), 60));
    }

    @Test
    public void keyIsMeasuredInCharactersNotInUtf16CodeUnits() {
        JpaSingleUseObjectProvider provider = new JpaSingleUseObjectProvider(null);
        // A supplementary character is 2 UTF-16 code units, but one character of the column
        String supplementary = Character.toString(0x1F600);

        assertKeyPassesTheLengthCheck(provider, supplementary.repeat(JpaSingleUseObjectProvider.MAX_KEY_LENGTH));
        assertThrows(ModelValidationException.class,
                () -> provider.putIfAbsent(supplementary.repeat(JpaSingleUseObjectProvider.MAX_KEY_LENGTH + 1), 60));
    }

    private static void assertKeyPassesTheLengthCheck(JpaSingleUseObjectProvider provider, String key) {
        try {
            provider.putIfAbsent(key, 60);
        } catch (ModelValidationException e) {
            fail("The key fits in the column, but was rejected: " + e.getMessage());
        } catch (NullPointerException e) {
            // The key was accepted, and the database, which this test has no session for, is used next
        }
    }
}
