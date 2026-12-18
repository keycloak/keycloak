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

package org.keycloak.sessions;

import org.keycloak.common.Profile;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;
import org.keycloak.models.light.LightweightUserAdapter;

import static org.keycloak.models.Constants.SESSION_NOTE_LIGHTWEIGHT_USER;

/**
 * Authentication session adapters store the authenticated user's ID. For a lightweight user,
 * the tab also holds a {@linkplain org.keycloak.models.Constants#SESSION_NOTE_LIGHTWEIGHT_USER serialized snapshot}
 * so later requests can restore the user.
 */
public final class AuthenticationSessionUser {

    private AuthenticationSessionUser() {
    }

    /**
     * Returns the tab's authenticated user, or {@code null} if the tab has no user ID.
     * When transient users are enabled and the tab has a snapshot, lookups reuse the same
     * lightweight user instance within a request. Otherwise, the ID is looked up in the tab's realm.
     */
    public static UserModel resolveAuthenticatedUser(KeycloakSession session, AuthenticationSessionModel tab, String userId) {
        if (userId == null) {
            return null;
        }
        if (Profile.isFeatureEnabled(Profile.Feature.TRANSIENT_USERS)) {
            String snapshot = tab.getUserSessionNotes().get(SESSION_NOTE_LIGHTWEIGHT_USER);
            if (snapshot != null) {
                String key = getTabUserCacheKey(tab);
                LightweightUserAdapter user = session.getAttribute(key, LightweightUserAdapter.class);
                if (user == null) {
                    user = LightweightUserAdapter.fromString(session, tab.getRealm(), snapshot);
                    cacheUserAndTrackChanges(session, tab, key, user);
                }
                return user;
            }
        }
        return session.users().getUserById(tab.getRealm(), userId);
    }

    /**
     * Stores the newly assigned lightweight user's snapshot in the tab. Assigning a stored user
     * or clearing the authenticated user removes both the snapshot and the request-local cache entry.
     */
    public static void storeOrClearLightweightUserSnapshot(KeycloakSession session, AuthenticationSessionModel tab, UserModel user) {
        String key = getTabUserCacheKey(tab);
        if (LightweightUserAdapter.isLightweightUser(user)) {
            LightweightUserAdapter lightweightUser = (LightweightUserAdapter) user;
            cacheUserAndTrackChanges(session, tab, key, lightweightUser);
            tab.setUserSessionNote(SESSION_NOTE_LIGHTWEIGHT_USER, lightweightUser.serialize());
        } else {
            session.removeAttribute(key);
            tab.setUserSessionNote(SESSION_NOTE_LIGHTWEIGHT_USER, null);
        }
    }

    private static String getTabUserCacheKey(AuthenticationSessionModel tab) {
        return "authSession.user." + tab.getParentSession().getId() + "." + tab.getTabId();
    }

    /** Writes changes back to the tab only while this user instance is the one cached for it. */
    private static void cacheUserAndTrackChanges(KeycloakSession session, AuthenticationSessionModel tab, String key, LightweightUserAdapter user) {
        session.setAttribute(key, user);
        user.setUpdateHandler(updated -> {
            if (session.getAttribute(key) == updated) {
                tab.setUserSessionNote(SESSION_NOTE_LIGHTWEIGHT_USER, updated.serialize());
            }
        });
    }
}
