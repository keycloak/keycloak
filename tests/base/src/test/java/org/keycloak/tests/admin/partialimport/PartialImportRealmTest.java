package org.keycloak.tests.admin.partialimport;

import java.io.IOException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.partialimport.PartialImportResults;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.suites.DatabaseTest;

import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = AbstractPartialImportTest.PartialImportServerConfig.class)
public class PartialImportRealmTest extends AbstractPartialImportTest {

    private static final int NUM_RESOURCE_TYPES = 6;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @Test
    public void testUnknownIfResourceExists() throws IOException {
        assertBadRequest("{\"ifResourceExists\": \"BOGUS\", \"users\": [{\"username\": \"user\"}]}");
    }

    @Test
    public void testMalformedRequestBody() throws IOException {
        assertBadRequest("{\"users\": [");
        assertBadRequest("{\"users\": \"user\"}");
    }

    @Test
    public void testEverythingFail() {
        setFail();
        importEverything(false);
        PartialImportResults results = doImport(); // second import will fail because not allowed to skip or overwrite
        assertNotNull(results.getErrorMessage());
    }

    @Test
    public void testEverythingSkip() {
        setSkip();
        importEverything(false);
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * NUM_RESOURCE_TYPES, results.getSkipped());
    }

    @Test
    public void testEverythingSkipWithServiceAccounts() {
        setSkip();
        importEverything(true);
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * (NUM_RESOURCE_TYPES + 1), results.getSkipped());
    }

    @Test
    @DatabaseTest
    public void testEverythingOverwrite() {
        setOverwrite();
        importEverything(false);
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * NUM_RESOURCE_TYPES, results.getOverwritten());
    }

    @Test
    public void testEverythingOverwriteWithServiceAccounts() {
        setOverwrite();
        importEverything(true);
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * (NUM_RESOURCE_TYPES + 1), results.getOverwritten());
    }

    private void assertBadRequest(String requestBody) throws IOException {
        String url = keycloakUrls.getBaseUrl() + "/admin/realms/" + managedRealm.getName() + "/partialImport";
        try (SimpleHttpResponse response = simpleHttp.doPost(url)
                .auth(adminClient.tokenManager().getAccessTokenString())
                .entity(new StringEntity(requestBody, ContentType.APPLICATION_JSON))
                .asResponse()) {
            assertEquals(400, response.getStatus());
            assertEquals("Cannot parse the JSON", response.asJson(ErrorRepresentation.class).getErrorMessage());
        }
        assertTrue(managedRealm.admin().users().search("user").isEmpty());
        assertNull(adminEvents.poll());
    }

    private void importEverything(boolean withServiceAccounts) {
        addUsers();
        addGroups();
        addClients(withServiceAccounts);
        addProviders();
        addRealmRoles();
        addClientRoles();

        PartialImportResults results = doImport();
        assertNull(results.getErrorMessage());
        if (withServiceAccounts) {
            assertEquals(NUM_ENTITIES * (NUM_RESOURCE_TYPES + 1), results.getAdded());
        } else {
            assertEquals(NUM_ENTITIES * NUM_RESOURCE_TYPES, results.getAdded());
        }
    }
}
