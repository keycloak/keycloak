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

public class JpaSingleUseObjectProviderTest {

    @Test
    public void keyThatDoesNotFitInTheColumnIsRejectedAsInvalidBeforeUsingTheDatabase() {
        // No session is needed, as the key is checked before the database is used
        JpaSingleUseObjectProvider provider = new JpaSingleUseObjectProvider(null);

        assertThrows(ModelValidationException.class,
                () -> provider.putIfAbsent("x".repeat(JpaSingleUseObjectProvider.MAX_KEY_LENGTH + 1), 60));
    }
}
