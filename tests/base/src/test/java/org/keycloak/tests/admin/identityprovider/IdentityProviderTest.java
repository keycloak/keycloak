package org.keycloak.tests.admin.identityprovider;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.IdentityProviderResource;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderStorageProvider;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.social.google.GoogleIdentityProvider;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.Assert;
import org.keycloak.utils.StringUtil;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

@KeycloakIntegrationTest
public class IdentityProviderTest extends AbstractIdentityProviderTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectAdminClient
    Keycloak adminClient;

    @Test
    @DatabaseTest
    public void testFind() {
        create(createRep("bitbucket", "bitbucket idp","bitbucket", true, Collections.singletonMap("key1", "value1")));
        create(createRep("linkedin-openid-connect", "linkedin-openid-connect"));
        create(createRep("google", "google"));
        create(createRep("github", "github"));
        create(createRep("facebook", "facebook"));

        Assert.assertNames(managedRealm.admin().identityProviders().findAll(), "bitbucket", "facebook", "github", "google", "linkedin-openid-connect");

        Assert.assertNames(managedRealm.admin().identityProviders().find(null, true, 0, 2), "bitbucket", "facebook");
        Assert.assertNames(managedRealm.admin().identityProviders().find(null, true, 2, 2), "github", "google");
        Assert.assertNames(managedRealm.admin().identityProviders().find(null, true, 4, 2), "linkedin-openid-connect");

        Assert.assertNames(managedRealm.admin().identityProviders().find("g", true, 0, 5), "github", "google");

        Assert.assertNames(managedRealm.admin().identityProviders().find("g*", true, 0, 5), "github", "google");
        Assert.assertNames(managedRealm.admin().identityProviders().find("g*", true, 0, 1), "github");
        Assert.assertNames(managedRealm.admin().identityProviders().find("g*", true, 1, 1), "google");

        Assert.assertNames(managedRealm.admin().identityProviders().find("*oo*", true, 0, 5), "google", "facebook");

        //based on display name search
        Assert.assertNames(managedRealm.admin().identityProviders().find("*ucket i*", true, 0, 5), "bitbucket");

        List<IdentityProviderRepresentation> results = managedRealm.admin().identityProviders().find("\"bitbucket\"", true, 0, 5);
        Assert.assertNames(results, "bitbucket");
        Assertions.assertTrue(results.iterator().next().getConfig().isEmpty(), "Result is not in brief representation");
        results = managedRealm.admin().identityProviders().find("\"bitbucket\"", null, 0, 5);
        Assert.assertNames(results, "bitbucket");
        Assertions.assertFalse(results.iterator().next().getConfig().isEmpty(), "Config should be present in full representation");
    }

    @Test
    @DatabaseTest
    public void testFindForLoginPreservesOrderByAlias() {

        create(createRep("bitbucket", "bitbucket"));
        create(createRep("linkedin-openid-connect", "linkedin-openid-connect"));
        create(createRep("google", "google"));
        create(createRep("github", "github"));
        create(createRep("facebook", "facebook"));
        create(createRep("stackoverflow", "stackoverflow"));
        create(createRep("openshift-v4", "openshift-v4"));

        runOnServer.run(session -> {
            // fetch the list of idps available for login (should match all from above list) and ensure they come ordered by alias.
            List<String> aliases = session.identityProviders().getForLogin(IdentityProviderStorageProvider.FetchMode.ALL, null)
                    .map(IdentityProviderModel::getAlias).toList();
            assertThat(aliases, contains("bitbucket", "facebook", "github", "google", "linkedin-openid-connect", "openshift-v4", "stackoverflow"));
        });
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    @DatabaseTest
    public void testDuplicateDisplayNameIgnoresCase() {
        create(createRep("oidc-1", "Corporate SSO", "oidc", true, null));

        // upper case
        try (Response response = managedRealm.admin().identityProviders().create(
                createRep("oidc-2", "CORPORATE SSO", "oidc", true, null))) {
            Assertions.assertEquals(409, response.getStatus(), "Should reject case-insensitive duplicate");
        }

        // lower case
        try (Response response = managedRealm.admin().identityProviders().create(
                createRep("oidc-3", "corporate sso", "oidc", true, null))) {
            Assertions.assertEquals(409, response.getStatus(), "Should reject case-insensitive duplicate");
        }

        // mixed case
        try (Response response = managedRealm.admin().identityProviders().create(
                createRep("oidc-4", "CoRpOrAtE sSo", "oidc", true, null))) {
            Assertions.assertEquals(409, response.getStatus(), "Should reject case-insensitive duplicate");
        }
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    @DatabaseTest
    public void testDuplicateDisplayNameIgnoresSurroundingWhitespace() {
        create(createRep("oidc-1", "Corporate SSO", "oidc", true, null));

        // leading and trailing whitespace, tabs, line breaks and Unicode spaces
        for (String variant : List.of("  Corporate SSO  ", "\tCorporate SSO\n", "\r\nCorporate SSO\t", "\u00a0Corporate SSO\u2003")) {
            try (Response response = managedRealm.admin().identityProviders().create(
                    createRep("oidc-2", variant, "oidc", true, null))) {
                Assertions.assertEquals(409, response.getStatus(), "Should reject duplicate with surrounding whitespace");
            }
        }

        // whitespace inside the name is not normalized
        create(createRep("oidc-3", "Corporate  SSO", "oidc", true, null));
    }

    @Test
    public void testInstalledIdentityProviders() {
        Response response = managedRealm.admin().identityProviders().getIdentityProviders("oidc");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        Map<String, String> body = response.readEntity(Map.class);
        assertProviderInfo(body, "oidc", "OpenID Connect v1.0");

        response = managedRealm.admin().identityProviders().getIdentityProviders("keycloak-oidc");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "keycloak-oidc", "Keycloak OpenID Connect");

        response = managedRealm.admin().identityProviders().getIdentityProviders("saml");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "saml", "SAML v2.0");

        response = managedRealm.admin().identityProviders().getIdentityProviders("google");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "google", "Google");

        response = managedRealm.admin().identityProviders().getIdentityProviders("facebook");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "facebook", "Facebook");

        response = managedRealm.admin().identityProviders().getIdentityProviders("github");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "github", "GitHub");

        response = managedRealm.admin().identityProviders().getIdentityProviders("linkedin-openid-connect");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "linkedin-openid-connect", "LinkedIn");

        response = managedRealm.admin().identityProviders().getIdentityProviders("microsoft");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "microsoft", "Microsoft");

        response = managedRealm.admin().identityProviders().getIdentityProviders("stackoverflow");
        Assertions.assertEquals(200, response.getStatus(), "Status");
        body = response.readEntity(Map.class);
        assertProviderInfo(body, "stackoverflow", "StackOverflow");

        response = managedRealm.admin().identityProviders().getIdentityProviders("nonexistent");
        Assertions.assertEquals(400, response.getStatus(), "Status");
    }

    @Test
    public void testGoogleIDPConfiguration() {
        Response response = managedRealm.admin().identityProviders().create(createRep("google", "google", false, Map.of(OIDCIdentityProviderConfig.ISSUER, "bad-issuer")));
        Assertions.assertEquals(400, response.getStatus(), "Status");

        create(createRep("google", "google"));
        IdentityProviderRepresentation googleIdentityProvider = managedRealm.admin().identityProviders().get("google").toRepresentation();
        Assertions.assertEquals(GoogleIdentityProvider.ISSUER_URL, googleIdentityProvider.getConfig().get(OIDCIdentityProviderConfig.ISSUER));
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    @DatabaseTest
    public void testDisplayNameUniqueness() {
        create(createRep("oidc-1", "Corporate SSO", "oidc", true, null));

        // create with the same display name
        try (Response response = managedRealm.admin().identityProviders().create(
                createRep("oidc-2", " Corporate SSO ", "oidc", true, null))) {
            Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
            ErrorRepresentation error = response.readEntity(ErrorRepresentation.class);
            Assertions.assertEquals("Display name 'Corporate SSO' already exists.", error.getErrorMessage());
        }

        // create with a different provider type
        try (Response response = managedRealm.admin().identityProviders().create(
                createRep("saml-1", "Corporate SSO", "saml", true, null))) {
            Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
        }

        // blank display names may repeat
        create(createRep("oidc-null-1", null, "oidc", true, null));
        create(createRep("oidc-null-2", null, "oidc", true, null));
        create(createRep("oidc-blank-1", "", "oidc", true, null));
        create(createRep("oidc-blank-2", "   ", "oidc", true, null));

        // create with a unique display name
        create(createRep("oidc-3", "Partner SSO", "oidc", true, null));

        // update keeping its own display name
        IdentityProviderResource oidc1Resource = managedRealm.admin().identityProviders().get("oidc-1");
        IdentityProviderRepresentation oidc1 = oidc1Resource.toRepresentation();
        oidc1.setEnabled(false);
        oidc1Resource.update(oidc1);
        Assertions.assertFalse(oidc1Resource.toRepresentation().isEnabled());

        // update to an existing display name
        IdentityProviderResource oidc3Resource = managedRealm.admin().identityProviders().get("oidc-3");
        IdentityProviderRepresentation oidc3 = oidc3Resource.toRepresentation();
        oidc3.setDisplayName(" Corporate SSO ");
        ClientErrorException conflict = Assertions.assertThrows(ClientErrorException.class, () -> oidc3Resource.update(oidc3));
        Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), conflict.getResponse().getStatus());
        ErrorRepresentation updateError = conflict.getResponse().readEntity(ErrorRepresentation.class);
        Assertions.assertEquals("Display name 'Corporate SSO' already exists.", updateError.getErrorMessage());

        // clear the display name, then set a unique one
        oidc3.setDisplayName("");
        oidc3Resource.update(oidc3);
        // Oracle stores an empty string as null
        Assertions.assertTrue(StringUtil.isBlank(oidc3Resource.toRepresentation().getDisplayName()));

        oidc3.setDisplayName("Partner SSO Updated");
        oidc3Resource.update(oidc3);
        Assertions.assertEquals("Partner SSO Updated", oidc3Resource.toRepresentation().getDisplayName());
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    @DatabaseTest
    public void testExistingDuplicateDisplayNames() {
        String legacyRealmName = "legacy-dup-idp-realm";
        RealmRepresentation realmRep = new RealmRepresentation();
        realmRep.setRealm(legacyRealmName);
        realmRep.setEnabled(true);
        realmRep.setIdentityProviders(List.of(
                createRep("legacy-1", " Legacy SSO ", "oidc", true, null),
                createRep("legacy-2", "Legacy SSO", "oidc", true, null),
                createRep("legacy-3", "Other SSO", "oidc", true, null)
        ));

        adminClient.realms().create(realmRep);
        try {
            var idps = adminClient.realm(legacyRealmName).identityProviders();

            // update a duplicate without changing its display name
            IdentityProviderResource legacy2Resource = idps.get("legacy-2");
            IdentityProviderRepresentation legacy2 = legacy2Resource.toRepresentation();
            legacy2.setEnabled(false);
            legacy2Resource.update(legacy2);
            Assertions.assertFalse(legacy2Resource.toRepresentation().isEnabled());

            // update a duplicate, changing only surrounding whitespace
            IdentityProviderResource legacy1Resource = idps.get("legacy-1");
            IdentityProviderRepresentation legacy1 = legacy1Resource.toRepresentation();
            legacy1.setDisplayName("Legacy SSO");
            legacy1.setEnabled(false);
            legacy1Resource.update(legacy1);
            Assertions.assertFalse(legacy1Resource.toRepresentation().isEnabled());

            // create another duplicate
            try (Response response = idps.create(createRep("new-dup", "Legacy SSO", "oidc", true, null))) {
                Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
                ErrorRepresentation error = response.readEntity(ErrorRepresentation.class);
                Assertions.assertEquals("Display name 'Legacy SSO' already exists.", error.getErrorMessage());
            }

            // rename a duplicate to another existing display name
            legacy2.setDisplayName("Other SSO");
            ClientErrorException conflict = Assertions.assertThrows(ClientErrorException.class, () -> legacy2Resource.update(legacy2));
            Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), conflict.getResponse().getStatus());

            // rename a duplicate to a unique display name
            legacy2.setDisplayName("Legacy SSO 2");
            legacy2Resource.update(legacy2);
            Assertions.assertEquals("Legacy SSO 2", legacy2Resource.toRepresentation().getDisplayName());
        } finally {
            adminClient.realms().realm(legacyRealmName).remove();
        }
    }

}
