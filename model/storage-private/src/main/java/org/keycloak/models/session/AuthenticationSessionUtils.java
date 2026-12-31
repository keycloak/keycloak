package org.keycloak.models.session;

import java.util.Set;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;
import org.keycloak.models.light.LightweightUserAdapter;
import org.keycloak.sessions.AuthenticationSessionModel;

import static org.keycloak.models.Constants.SESSION_NOTE_LIGHTWEIGHT_USER;

public final class AuthenticationSessionUtils {

    private AuthenticationSessionUtils() {
    }

    public static void validateUserChange(String selectedUserId, UserModel user) {
        String requestedUserId = user == null ? null : user.getId();
        boolean selectedUserChanges = selectedUserId != null && !selectedUserId.equals(requestedUserId);
        if (selectedUserChanges) {
            throw new IllegalStateException("The selected authentication session user cannot change without resetting authentication");
        }
    }

    public static void clearAuthenticationProgress(KeycloakSession session, AuthenticationSessionModel authSession) {
        session.removeAttribute(getUserCacheKey(authSession.getParentSession().getId(), authSession.getTabId()));
        authSession.clearExecutionStatus();
        authSession.clearAuthNotes();
        authSession.clearUserSessionNotes();
        for (String requiredAction : Set.copyOf(authSession.getRequiredActions())) {
            authSession.removeRequiredAction(requiredAction);
        }
    }

    public static String getUserCacheKey(String rootSessionId, String tabId) {
        return "authSession.user." + rootSessionId + "." + tabId;
    }

    public static void cacheLightweightUser(KeycloakSession session, AuthenticationSessionModel authSession, LightweightUserAdapter user) {
        String userCacheKey = getUserCacheKey(authSession.getParentSession().getId(), authSession.getTabId());
        session.setAttribute(userCacheKey, user);
        user.setUpdateHandler(updatedUser -> {
            // Ensure there is no conflicting user model, only the latest lightweight user can be used.
            boolean isCurrentUser = session.getAttribute(userCacheKey) == updatedUser;
            if (isCurrentUser) {
                authSession.setUserSessionNote(SESSION_NOTE_LIGHTWEIGHT_USER, updatedUser.serialize());
            }
        });
    }
}
