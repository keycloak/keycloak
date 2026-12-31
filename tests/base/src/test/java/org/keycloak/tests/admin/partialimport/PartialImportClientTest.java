package org.keycloak.tests.admin.partialimport;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.AuthorizationResource;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.common.constants.ServiceAccountConstants;
import org.keycloak.partialimport.PartialImportResult;
import org.keycloak.partialimport.PartialImportResults;
import org.keycloak.partialimport.ResourceType;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.representations.idm.PartialImportRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.RolesRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.Assert;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = AbstractPartialImportTest.PartialImportServerConfig.class)
public class PartialImportClientTest extends AbstractPartialImportTest {

    @Test
    @DatabaseTest
    public void testAddClients() {
        setFail();
        addClients(false);

        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES, results.getAdded());

        for (PartialImportResult result : results.getResults()) {
            String id = result.getId();
            ClientResource clientRsc = managedRealm.admin().clients().get(id);
            ClientRepresentation client = clientRsc.toRepresentation();
            assertTrue(client.getName().startsWith(CLIENT_PREFIX));
        }
    }

    @Test
    public void testAddClientsWithServiceAccountsAndAuthorization() {
        setFail();
        addClients(true);

        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getAdded());

        for (PartialImportResult result : results.getResults()) {
            if (result.getResourceType().equals(ResourceType.CLIENT)) {
                String id = result.getId();
                ClientResource clientRsc = managedRealm.admin().clients().get(id);
                ClientRepresentation client = clientRsc.toRepresentation();
                assertTrue(client.getName().startsWith(CLIENT_PREFIX));
                Assertions.assertTrue(client.isServiceAccountsEnabled());
                Assertions.assertTrue(client.getAuthorizationServicesEnabled());
                AuthorizationResource authRsc = clientRsc.authorization();
                ResourceServerRepresentation authRep = authRsc.exportSettings();
                Assertions.assertNotNull(authRep);
                Assertions.assertEquals(2, authRep.getResources().size());
                Assertions.assertEquals(3, authRep.getPolicies().size());
            } else {
                UserResource userRsc = managedRealm.admin().users().get(result.getId());
                Assert.assertTrue(userRsc.toRepresentation().getUsername().startsWith(
                        ServiceAccountConstants.SERVICE_ACCOUNT_USER_PREFIX + CLIENT_PREFIX));
            }
        }
    }

    @Test
    public void testAddClientsFail() {
        addClients(false);
        testFail();
    }

    @Test
    public void testAddClientsSkip() {
        addClients(false);
        testSkip();
    }

    @Test
    public void testAddClientsSkipWithServiceAccountsAndAuthorization() {
        addClients(true);
        setSkip();
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getAdded());

        results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getSkipped());
    }

    @Test
    @DatabaseTest
    public void testAddClientsOverwrite() {
        addClients(false);
        testOverwrite();
    }

    @Test
    @DatabaseTest
    public void testAddClientsOverwriteWithServiceAccountsAndAuthorization() {
        addClients(true);
        setOverwrite();
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getAdded());

        results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getOverwritten());
    }

    @Test
    @DatabaseTest
    public void testAddClientsOverwriteServiceAccountsWithNoServiceAccounts() {
        addClients(true);
        setOverwrite();
        PartialImportResults results = doImport();
        assertEquals(NUM_ENTITIES * 2, results.getAdded());
        // check the service accounts are there
        for (int i = 0; i < NUM_ENTITIES; i++) {
            List<UserRepresentation> l = managedRealm.admin().users().search(ServiceAccountConstants.SERVICE_ACCOUNT_USER_PREFIX + CLIENT_PREFIX + i);
            Assertions.assertEquals(1, l.size());
        }
        // re-import without service accounts enabled
        piRep = new PartialImportRepresentation();
        addClients(false);
        setOverwrite();
        results = doImport();
        assertEquals(NUM_ENTITIES, results.getOverwritten());
        // check the service accounts have been removed
        for (int i = 0; i < NUM_ENTITIES; i++) {
            List<UserRepresentation> l = managedRealm.admin().users().search(ServiceAccountConstants.SERVICE_ACCOUNT_USER_PREFIX + CLIENT_PREFIX + i);
            Assertions.assertEquals(0, l.size());
        }
    }

    //KEYCLOAK-3042
    @Test
    public void testOverwriteExistingClientWithRoles() {
        setOverwrite();

        ClientRepresentation client = managedRealm.admin().clients().findByClientId("realm-management").get(0);
        List<RoleRepresentation> clientRoles = managedRealm.admin().clients().get(client.getId()).roles().list();

        Map<String, List<RoleRepresentation>> clients = new HashMap<>();
        clients.put(client.getClientId(), clientRoles);

        RolesRepresentation roles = new RolesRepresentation();
        roles.setClient(clients);

        piRep.setClients(List.of(client));
        piRep.setRoles(roles);

        doImport();
    }

    // KEYCLOAK-6058
    @Test
    public void testOverwriteExistingInternalClient() {
        setOverwrite();
        ClientRepresentation client = masterRealm.admin().clients().findByClientId("security-admin-console").get(0);
        ClientRepresentation client2 = masterRealm.admin().clients().findByClientId("master-realm").get(0);
        piRep.setClients(Arrays.asList(client, client2));

        PartialImportResults result = doImport();
        Assertions.assertEquals(0, result.getOverwritten());
    }

    @Test
    public void testOverwriteExistingClientWithServiceAccount() {
        setOverwrite();
        piRep.setClients(Collections.singletonList(serviceClient.admin().toRepresentation()));

        Assertions.assertEquals(1, doImport().getOverwritten());

        ClientRepresentation client = managedRealm.admin().clients().findByClientId(CLIENT_SERVICE_ACCOUNT).get(0);
        Assertions.assertNotNull(managedRealm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId());
    }

    @Test
    public void testIllegalSchemeBaseUrlPartialImport() {
        setFail();
        ClientRepresentation client = new ClientRepresentation();
        client.setClientId("evil-partial-import-test");
        client.setEnabled(true);
        client.setPublicClient(true);
        client.setRedirectUris(List.of("http://localhost/*"));
        client.setBaseUrl("javascript:confirm(document.domain)/*");
        piRep.setClients(List.of(client));

        try (Response response = managedRealm.admin().partialImport(piRep)) {
            ErrorRepresentation errorRep = response.readEntity(ErrorRepresentation.class);
            assertEquals(400, response.getStatus());
            assertEquals("Failed to import client evil-partial-import-test: Base URL uses an illegal scheme", errorRep.getErrorMessage());
        }

        assertTrue(managedRealm.admin().clients().findByClientId("evil-partial-import-test").isEmpty());
    }

    // https://github.com/keycloak/keycloak/issues/55592
    @Test
    public void testAddClientsWithInvalidAuthorizationResourceUriFails() {
        setFail();

        ClientRepresentation client = new ClientRepresentation();
        client.setClientId("invalid-uri-partial-import-test");
        client.setServiceAccountsEnabled(true);
        client.setBearerOnly(false);
        client.setPublicClient(false);
        client.setAuthorizationServicesEnabled(true);

        ResourceServerRepresentation authzSettings = new ResourceServerRepresentation();
        ResourceRepresentation resource = new ResourceRepresentation("foo");

        resource.setUris(Set.of("/api/*/info"));
        authzSettings.setResources(List.of(resource));
        client.setAuthorizationSettings(authzSettings);

        piRep.setClients(List.of(client));

        try (Response response = managedRealm.admin().partialImport(piRep)) {
            assertEquals(400, response.getStatus());
            OAuth2ErrorRepresentation errorRep = response.readEntity(OAuth2ErrorRepresentation.class);
            Assertions.assertTrue(errorRep.getErrorDescription().contains("is not a valid template"));
        }

        assertTrue(managedRealm.admin().clients().findByClientId("invalid-uri-partial-import-test").isEmpty());
    }
}
