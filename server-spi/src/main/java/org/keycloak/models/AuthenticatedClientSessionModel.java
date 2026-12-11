/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models;


import java.util.Map;

import org.keycloak.common.util.Time;
import org.keycloak.sessions.CommonClientSessionModel;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public interface AuthenticatedClientSessionModel extends CommonClientSessionModel {

    final String STARTED_AT_NOTE = "startedAt";
    final String USER_SESSION_STARTED_AT_NOTE = "userSessionStartedAt";
    final String USER_SESSION_REMEMBER_ME_NOTE = "userSessionRememberMe";

    String getId();

    default int getStarted() {
        String started = getNote(STARTED_AT_NOTE);
        if (started == null) {
            // Note can be null for offline sessions migrated from old version where "startedAt" note was not yet available
            // Fallback to user session started for offline or 0
            return getUserSession().isOffline() ? getUserSessionStarted() : 0;
        }
        return Integer.parseInt(started);
    }

    default int getUserSessionStarted() {
        String started = getNote(USER_SESSION_STARTED_AT_NOTE);
        return started == null ? getUserSession().getStarted() : Integer.parseInt(started);
    }

    default boolean isUserSessionRememberMe() {
        return Boolean.parseBoolean(getNote(USER_SESSION_REMEMBER_ME_NOTE));
    }

    /**
     * @deprecated for removed, without replacement.
     */
    @Deprecated(since = "26.4", forRemoval = true)
    // This data may not be required as we can check the expiry time in the refresh token. 
    // If so, this method can be removed; otherwise we keep the method and remove the deprecation notice.
    int getTimestamp();

    /**
     * Set the timestamp for the client session.
     * If the timestamp is smaller or equal than the current timestamp, the operation is ignored.
     * @deprecated for removed, without replacement.
     */
    @Deprecated(since = "26.4", forRemoval = true)
    void setTimestamp(int timestamp);

    /**
     * Detaches the client session from its user session.
     */
    void detachFromUserSession();
    UserSessionModel getUserSession();

    /**
     * Stages one refresh-token use for this client session. The store must confirm the use against its current
     * state when the transaction commits; that confirmation may reject a use accepted by the preliminary check.
     * Replaying the same attempt against the store must not consume another use.
     *
     * @param reuseId identifies the refresh-token family within this client session
     * @param presentedTokenId ID of the refresh token presented by the client
     * @param presentedIssuedAt issue time of the presented token, in seconds since the epoch
     * @param issuedTokenId ID of the replacement refresh token, or {@code null} if none was issued
     * @param issuedAt issue time of the replacement token, in seconds since the epoch; ignored when no token was issued
     * @param maxReuse number of additional uses permitted after the first successful use
     * @param attemptId unique ID for this refresh attempt, stable across store retries
     * @throws RefreshTokenReuseException if the store rejects the use as a replay
     */
    default void recordRefreshTokenUse(String reuseId, String presentedTokenId, long presentedIssuedAt,
                                       String issuedTokenId, long issuedAt, int maxReuse, String attemptId) {
        throw new UnsupportedOperationException("Refresh-token use is not supported by this client session");
    }

    String getNote(String name);
    void setNote(String name, String value);
    void removeNote(String name);
    Map<String, String> getNotes();

    default void restartClientSession() {
        setAction(null);
        setRedirectUri(null);
        setTimestamp(Time.currentTime());
        for (String note : getNotes().keySet()) {
            if (!AuthenticatedClientSessionModel.USER_SESSION_STARTED_AT_NOTE.equals(note)
                    && !AuthenticatedClientSessionModel.STARTED_AT_NOTE.equals(note)
                    && !AuthenticatedClientSessionModel.USER_SESSION_REMEMBER_ME_NOTE.equals(note)) {
                removeNote(note);
            }
        }
        setNote(AuthenticatedClientSessionModel.STARTED_AT_NOTE, String.valueOf(getTimestamp()));
    }
}
