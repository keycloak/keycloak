package org.keycloak.tests.model;

import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.models.ClientModel;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Names must be matched case-sensitively, even if the database uses a case-insensitive collation.
 * This is only observable on databases like MySQL, MariaDB or MSSQL, but the test passes on all of them.
 * See {@link CaseInsensitiveLookupOptInTest} for disabling strict name matching.
 */
@KeycloakIntegrationTest
@DatabaseTest
public class CaseSensitiveLookupTest {

    @InjectRealm(attachTo = "master")
    ManagedRealm realm;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @Test
    public void testRealmUrlIsCaseSensitive() throws Exception {
        String base = keycloakUrls.getBaseUrl() + "/realms/%s/.well-known/openid-configuration";
        assertEquals(200, simpleHttp.doGet(String.format(base, "master")).asStatus());
        assertEquals(404, simpleHttp.doGet(String.format(base, "MASTER")).asStatus());
    }

    @TestOnServer
    public void testRealmName(KeycloakSession session) {
        assertNotNull(session.realms().getRealmByName("master"));
        assertNull(session.realms().getRealmByName("MASTER"));
        assertNull(session.realms().getRealmByName("Master"));
    }

    @TestOnServer
    public void testClientIdAndRoleName(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("master");

        ClientModel client = realm.getClientByClientId("admin-cli");
        assertNotNull(client);
        assertNull(realm.getClientByClientId("ADMIN-CLI"));

        assertNotNull(realm.getRole("admin"));
        assertNull(realm.getRole("ADMIN"));
        assertEquals("admin-cli", client.getClientId());
    }

    @TestOnServer
    public void testFederatedIdentity(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("master");
        UserModel user = session.users().addUser(realm, "case-sensitive-federated");
        // identity federation is only effective if the realm has at least one identity provider
        IdentityProviderModel idp = new IdentityProviderModel();
        idp.setAlias("Some-IdP");
        idp.setProviderId("oidc");
        session.identityProviders().create(idp);
        try {
            session.users().addFederatedIdentity(realm, user, new FederatedIdentityModel("Some-IdP", "BrokerUser", "name", null));

            assertNotNull(session.users().getUserByFederatedIdentity(realm, new FederatedIdentityModel("Some-IdP", "BrokerUser", null, null)));
            assertNull(session.users().getUserByFederatedIdentity(realm, new FederatedIdentityModel("Some-IdP", "BROKERUSER", null, null)));
            assertNull(session.users().getUserByFederatedIdentity(realm, new FederatedIdentityModel("SOME-IDP", "BrokerUser", null, null)));
        } finally {
            session.users().removeFederatedIdentity(realm, user, "Some-IdP");
            session.users().removeUser(realm, user);
            session.identityProviders().remove("Some-IdP");
        }
    }
}
