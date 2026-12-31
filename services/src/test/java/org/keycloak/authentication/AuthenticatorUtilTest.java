package org.keycloak.authentication;

import java.util.Set;

import org.junit.Test;
import org.junit.jupiter.api.Assertions;

public class AuthenticatorUtilTest {

    @Test
    public void currentSessionIdsIncludesIdentityCookieSession() {
        // After UPDATE_EMAIL confirmation the root authentication session id can differ
        // from the current user session id, which is only known via the identity cookie.
        // Both must be preserved when signing out other sessions (issue #56694).
        Set<String> ids = AuthenticatorUtil.currentSessionIds("root-auth-session", "current-user-session");
        Assertions.assertEquals(Set.of("root-auth-session", "current-user-session"), ids);
    }

    @Test
    public void currentSessionIdsWithoutIdentityCookieSession() {
        Assertions.assertEquals(Set.of("root-auth-session"),
                AuthenticatorUtil.currentSessionIds("root-auth-session", null));
    }

    @Test
    public void currentSessionIdsDeduplicatesSameSession() {
        Assertions.assertEquals(Set.of("same-session"),
                AuthenticatorUtil.currentSessionIds("same-session", "same-session"));
    }
}
