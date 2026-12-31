package org.keycloak.tests.admin.partialimport;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.IdentityProviderResource;
import org.keycloak.broker.saml.SAMLIdentityProviderConfig;
import org.keycloak.broker.saml.SAMLIdentityProviderFactory;
import org.keycloak.partialimport.PartialImportResult;
import org.keycloak.partialimport.PartialImportResults;
import org.keycloak.partialimport.ResourceType;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.IdentityProviderMapperRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = AbstractPartialImportTest.PartialImportServerConfig.class)
public class PartialImportProvidersTest extends AbstractPartialImportTest {

    @Test
    public void testAddProvidersWithoutSignatureSettingsKeepsThemAbsent() {
        setFail();

        IdentityProviderRepresentation saml = new IdentityProviderRepresentation();
        saml.setAlias("saml-without-signature-settings");
        saml.setProviderId(SAMLIdentityProviderFactory.PROVIDER_ID);
        saml.setEnabled(true);
        Map<String, String> samlConfig = new HashMap<>();
        samlConfig.put(SAMLIdentityProviderConfig.SINGLE_SIGN_ON_SERVICE_URL, "https://localhost/saml");
        saml.setConfig(samlConfig);

        piRep.setIdentityProviders(List.of(saml));

        PartialImportResults results = doImport();
        assertEquals(1, results.getAdded(), results.getErrorMessage());

        Map<String, String> storedSaml = managedRealm.admin().identityProviders().get(saml.getAlias()).toRepresentation().getConfig();

        assertFalse(storedSaml.containsKey(SAMLIdentityProviderConfig.VALIDATE_SIGNATURE));
        assertFalse(storedSaml.containsKey(SAMLIdentityProviderConfig.WANT_ASSERTIONS_SIGNED));
    }

    @Test
    @DatabaseTest
    public void testAddProviders() {
        setFail();
        addProviders();

        PartialImportResults results = doImport();
        assertEquals(IDP_ALIASES.length, results.getAdded());

        for (PartialImportResult result : results.getResults()) {
            String id = result.getId();
            IdentityProviderResource idpRsc = managedRealm.admin().identityProviders().get(id);
            IdentityProviderRepresentation idp = idpRsc.toRepresentation();
            Map<String, String> config = idp.getConfig();
            assertTrue(Arrays.asList(IDP_ALIASES).contains(config.get("clientId")));
        }
    }

    @Test
    @DatabaseTest
    public void testAddProviderMappers() {
        setFail();
        addProviderMappers();

        PartialImportResults results = doImport();
        assertEquals(IDP_ALIASES.length*2, results.getAdded());

        for (PartialImportResult result : results.getResults()) {
            if (ResourceType.IDP.equals(result.getResourceType())) {
                String id = result.getId();
                IdentityProviderResource idpRsc = managedRealm.admin().identityProviders().get(id);
                IdentityProviderMapperRepresentation idpMap = idpRsc.getMappers().get(0);
                String alias = idpMap.getIdentityProviderAlias();
                assertTrue(Arrays.asList(IDP_ALIASES).contains(alias));
                assertEquals(alias + "_mapper", idpMap.getName());
                assertEquals("keycloak-oidc-role-to-role-idp-mapper", idpMap.getIdentityProviderMapper());
                assertEquals("IDP.TEST_ROLE", idpMap.getConfig().get("external.role"));
                assertEquals("FORCE", idpMap.getConfig().get("syncMode"));
                assertEquals("TEST_ROLE", idpMap.getConfig().get("role"));
            }
        }
    }

    @Test
    public void testAddProvidersFail() {
        addProviders();
        testFail();
    }

    @Test
    public void testAddProviderMappersFail() {
        addProviderMappers();
        testFail();
    }

    @Test
    public void testAddProvidersSkip() {
        addProviders();
        testSkip();
    }

    @Test
    public void testAddProviderMappersSkip() {
        addProviderMappers();
        testSkip(NUM_ENTITIES*2);
    }

    @Test
    public void testAddProvidersOverwrite() {
        addProviders();
        testOverwrite();
    }

    @Test
    public void testAddProviderMappersOverwrite() {
        addProviderMappers();
        testOverwrite(NUM_ENTITIES*2);
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    public void testAddProviderWithExistingDisplayNameIsRejected() {
        createProvider("corp-a", "Corporate SSO");

        setFail();
        piRep.setIdentityProviders(List.of(provider("partner", "Partner SSO"), provider("corp-b", " corporate sso ")));

        assertConflict("Display name 'corporate sso' already exists.");
        // the whole import is rolled back, also the provider that came before the conflict
        assertEquals(List.of("corp-a"), aliases());
    }

    @Test
    public void testAddProvidersWithTheSameDisplayNameIsRejected() {
        setFail();
        piRep.setIdentityProviders(List.of(provider("corp-a", "Corporate SSO"), provider("corp-b", "CORPORATE SSO")));

        assertConflict("Display name 'CORPORATE SSO' already exists.");
        assertEquals(List.of(), aliases());
    }

    @Test
    public void testOverwriteProviderKeepingItsDisplayName() {
        createProvider("corp-a", "Corporate SSO");

        setOverwrite();
        piRep.setIdentityProviders(List.of(provider("corp-a", " Corporate SSO ")));

        PartialImportResults results = doImport();
        assertEquals(1, results.getOverwritten(), results.getErrorMessage());
        assertEquals(" Corporate SSO ", managedRealm.admin().identityProviders().get("corp-a").toRepresentation().getDisplayName());
    }

    @Test
    public void testOverwriteProviderWithAnotherProvidersDisplayNameIsRejected() {
        createProvider("corp-a", "Corporate SSO");
        createProvider("corp-b", "Partner SSO");

        setOverwrite();
        piRep.setIdentityProviders(List.of(provider("corp-b", "corporate sso")));

        assertConflict("Display name 'corporate sso' already exists.");
        // overwriting removes and recreates the provider, and the rollback restores it as it was
        assertEquals("Partner SSO", managedRealm.admin().identityProviders().get("corp-b").toRepresentation().getDisplayName());
        assertEquals(List.of("corp-a", "corp-b"), aliases());
    }

    private void createProvider(String alias, String displayName) {
        try (Response response = managedRealm.admin().identityProviders().create(provider(alias, displayName))) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    private void assertConflict(String message) {
        try (Response response = managedRealm.admin().partialImport(piRep)) {
            assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
            assertEquals(message, response.readEntity(ErrorRepresentation.class).getErrorMessage());
        }
    }

    private List<String> aliases() {
        return managedRealm.admin().identityProviders().findAll().stream().map(IdentityProviderRepresentation::getAlias).sorted().toList();
    }

    private static IdentityProviderRepresentation provider(String alias, String displayName) {
        IdentityProviderRepresentation rep = new IdentityProviderRepresentation();
        rep.setAlias(alias);
        rep.setDisplayName(displayName);
        rep.setProviderId("oidc");
        rep.setEnabled(true);
        Map<String, String> config = new HashMap<>();
        config.put("clientId", alias);
        config.put("clientSecret", "secret");
        config.put("authorizationUrl", "https://" + alias + ".example.org/auth");
        config.put("tokenUrl", "https://" + alias + ".example.org/token");
        rep.setConfig(config);
        return rep;
    }
}
