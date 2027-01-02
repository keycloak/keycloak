package org.keycloak.services.error;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class KeycloakErrorHandlerTest {

    @Test
    public void extractRealmNameFromRealmScopedPaths() {
        assertEquals("myrealm", KeycloakErrorHandler.extractRealmName("realms/myrealm/protocol/openid-connect/auth"));
        assertEquals("myrealm", KeycloakErrorHandler.extractRealmName("/realms/myrealm/account"));
        assertEquals("myrealm", KeycloakErrorHandler.extractRealmName("admin/realms/myrealm/users"));
        assertEquals("myrealm", KeycloakErrorHandler.extractRealmName("realms/myrealm"));
    }

    @Test
    public void extractRealmNameIgnoresRealmsSegmentOutsideRealmResources() {
        assertNull(KeycloakErrorHandler.extractRealmName("js/realms/foo"));
        assertNull(KeycloakErrorHandler.extractRealmName("/resources/realms/foo/bar.js"));
        assertNull(KeycloakErrorHandler.extractRealmName("wp-login.php"));
        assertNull(KeycloakErrorHandler.extractRealmName("realms"));
    }
}
