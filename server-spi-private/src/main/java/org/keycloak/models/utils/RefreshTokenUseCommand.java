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

package org.keycloak.models.utils;

import java.util.Map;
import java.util.Objects;

import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.RefreshTokenReuseException;

/**
 * One refresh attempt against the rotation state of a client session.
 * The attempt ID makes reapplying the latest committed command idempotent.
 */
public record RefreshTokenUseCommand(String reuseId, String presentedTokenId, long presentedIssuedAt,
                                     String issuedTokenId, long issuedAt, int maxReuse, String attemptId) {

    private static final String LAST_ATTEMPT_PREFIX = "refreshTokenLastAttemptPrefix";
    static final String TOKEN_PREFIX = "refreshTokenPrefix";
    static final String USE_PREFIX = "refreshTokenUsePrefix";
    private static final String LAST_REFRESH_PREFIX = "refreshTokenLastRefreshPrefix";
    private static final String LATEST_GENERATED_PREFIX = "refreshTokenLatestGeneratedPrefix";

    public RefreshTokenUseCommand {
        Objects.requireNonNull(reuseId);
        Objects.requireNonNull(presentedTokenId);
        Objects.requireNonNull(attemptId);
        if (maxReuse < 0) {
            throw new IllegalArgumentException("maxReuse must not be negative");
        }
    }

    /**
     * Makes a preliminary, read-only decision from the current client-session view.
     * The store must still confirm the command when it commits.
     */
    public static void validate(AuthenticatedClientSessionModel clientSession, String reuseId,
                                String presentedTokenId, long presentedIssuedAt, int maxReuse) {
        new RefreshTokenUseCommand(reuseId, presentedTokenId, presentedIssuedAt, null, 0, maxReuse, "validation")
                .validate(clientSession.getNotes());
    }

    public void validate(Map<String, String> notes) {
        synchronized (notes) {
            validateLocked(notes);
        }
    }

    private void validateLocked(Map<String, String> notes) {
        String acceptedTokenId = notes.get(TOKEN_PREFIX + reuseId);
        String latestGeneratedTokenId = notes.get(LATEST_GENERATED_PREFIX + reuseId);
        String lastRefreshNote = notes.get(LAST_REFRESH_PREFIX + reuseId);
        long lastRefresh = lastRefreshNote == null ? 0 : Long.parseLong(lastRefreshNote);

        if (acceptedTokenId != null && !presentedTokenId.equals(acceptedTokenId)) {
            if (latestGeneratedTokenId != null) {
                if (!presentedTokenId.equals(latestGeneratedTokenId) && presentedIssuedAt <= lastRefresh) {
                    throw new RefreshTokenReuseException();
                }
            } else if (presentedIssuedAt < lastRefresh) {
                // Pre-upgrade sessions have no latest-generated token ID.
                throw new RefreshTokenReuseException();
            }
        }

        String countNote = notes.get(USE_PREFIX + reuseId);
        int count = presentedTokenId.equals(acceptedTokenId) && countNote != null ? Integer.parseInt(countNote) : 0;
        if (count > maxReuse || count == Integer.MAX_VALUE) {
            throw new RefreshTokenReuseException();
        }
    }

    public void apply(Map<String, String> notes) {
        // Embedded cache entries can currently be shared mutable objects. Keep the check and writes atomic.
        synchronized (notes) {
            if (attemptId.equals(notes.get(LAST_ATTEMPT_PREFIX + reuseId))) {
                return;
            }
            validateLocked(notes);

            String acceptedTokenId = notes.get(TOKEN_PREFIX + reuseId);
            String countNote = notes.get(USE_PREFIX + reuseId);
            int count = presentedTokenId.equals(acceptedTokenId) && countNote != null ? Integer.parseInt(countNote) : 0;
            notes.put(TOKEN_PREFIX + reuseId, presentedTokenId);
            notes.put(USE_PREFIX + reuseId, Integer.toString(count + 1));
            if (issuedTokenId != null) {
                notes.put(LATEST_GENERATED_PREFIX + reuseId, issuedTokenId);
                notes.put(LAST_REFRESH_PREFIX + reuseId, Long.toString(issuedAt));
            }
            notes.put(LAST_ATTEMPT_PREFIX + reuseId, attemptId);
        }
    }
}
