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

package org.keycloak.authentication.authenticators.util;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.keycloak.models.Constants;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class AcrStoreTest {

    private static final int NOW = 1_000_000;

    /**
     * A flow without level conditions has no max age for the levels of previous authentications, so none of them can be reused. The
     * session is still authenticated at the minimum level the SSO cookie satisfies, and the recorded level must not be NO_LOA.
     */
    @Test
    public void previousLevelsWithoutLevelConditionsKeepTheMinimumLevel() {
        Map<Integer, Integer> levels = new HashMap<>();
        levels.put(1, NOW - 10);
        levels.put(2, NOW - 10);

        assertEquals(Constants.MINIMUM_LOA, AcrStore.getHighestLevelStillValid(levels, Collections.emptyMap(), NOW));
    }

    @Test
    public void previousLevelIsReusedWhileItsMaxAgeHasNotExpired() {
        Map<Integer, Integer> levels = new HashMap<>();
        levels.put(1, NOW - 100);

        assertEquals(1, AcrStore.getHighestLevelStillValid(levels, Map.of(1, 300), NOW));
    }

    @Test
    public void expiredPreviousLevelIsNotReused() {
        Map<Integer, Integer> levels = new HashMap<>();
        levels.put(1, NOW - 400);

        assertEquals(Constants.MINIMUM_LOA, AcrStore.getHighestLevelStillValid(levels, Map.of(1, 300), NOW));
    }

    @Test
    public void highestLevelThatHasNotExpiredWins() {
        Map<Integer, Integer> levels = new HashMap<>();
        levels.put(1, NOW - 100);
        levels.put(2, NOW - 50);

        assertEquals(2, AcrStore.getHighestLevelStillValid(levels, Map.of(1, 300, 2, 300), NOW));
    }

    @Test
    public void levelWithoutAConditionIsNotReused() {
        Map<Integer, Integer> levels = new HashMap<>();
        levels.put(1, NOW - 100);
        levels.put(2, NOW - 50);

        assertEquals(1, AcrStore.getHighestLevelStillValid(levels, Map.of(1, 300), NOW));
    }
}
