package org.keycloak.services.error;

import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class AllowedMethodsTest {

    @Test
    void collectionIncludesHeadForGet() {
        Set<String> methods = AllowedMethods.forPath("/admin/api/master/clients/v2");

        assertTrue(methods.containsAll(Set.of("GET", "HEAD", "POST")), methods.toString());
    }

    @Test
    void resourceIncludesHeadForGet() {
        Set<String> methods = AllowedMethods.forPath("/admin/api/master/clients/v2/my-client");

        assertTrue(methods.containsAll(Set.of("GET", "HEAD", "PUT", "PATCH", "DELETE")), methods.toString());
    }

    @Test
    void encodedSlashInClientIdIsOneSegment() {
        Set<String> methods = AllowedMethods.forPath("/admin/api/master/clients/v2/a%2Fb");

        assertTrue(methods.containsAll(Set.of("GET", "HEAD", "PUT", "PATCH", "DELETE")), methods.toString());
    }

    @Test
    void decodedSlashInClientIdDoesNotMatchResource() {
        Set<String> methods = AllowedMethods.forPath("/admin/api/master/clients/v2/a/b");

        assertEquals(Set.of("OPTIONS"), methods);
    }
}
