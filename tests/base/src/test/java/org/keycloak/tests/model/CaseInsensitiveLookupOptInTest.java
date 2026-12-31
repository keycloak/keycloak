package org.keycloak.tests.model;

import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.conditions.DisabledForDatabases;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.suites.DatabaseTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Disabling strict name matching restores the lookup using the case-insensitive collation of the database.
 * See {@link CaseSensitiveLookupTest} for the default behavior.
 */
@KeycloakIntegrationTest(config = CaseInsensitiveLookupOptInTest.ServerConfig.class)
// Only databases that use a case-insensitive collation by default can match a name using a different case.
@DisabledForDatabases({"dev-file", "dev-mem", "postgres", "edb", "oracle", "tidb", "remote"})
@DatabaseTest
public class CaseInsensitiveLookupOptInTest {

    @InjectRealm(attachTo = "master")
    ManagedRealm realm;

    @TestOnServer
    public void testRealmAndClientMatchWithDifferentCase(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("MASTER");
        assertNotNull(realm);
        assertNotNull(realm.getClientByClientId("ADMIN-CLI"));
    }

    @TestOnServer
    public void testFederatedIdentityMatchesWithDifferentCase(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("master");
        UserModel user = session.users().addUser(realm, "case-insensitive-federated");
        // identity federation is only effective if the realm has at least one identity provider
        IdentityProviderModel idp = new IdentityProviderModel();
        idp.setAlias("Some-IdP");
        idp.setProviderId("oidc");
        session.identityProviders().create(idp);
        try {
            session.users().addFederatedIdentity(realm, user, new FederatedIdentityModel("Some-IdP", "BrokerUser", "name", null));
            assertNotNull(session.users().getUserByFederatedIdentity(realm, new FederatedIdentityModel("SOME-IDP", "BROKERUSER", null, null)));
        } finally {
            session.users().removeFederatedIdentity(realm, user, "Some-IdP");
            session.users().removeUser(realm, user);
            session.identityProviders().remove("Some-IdP");
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.option("spi-realm--jpa--strict-name-matching", "false")
                    .option("spi-client--jpa--strict-name-matching", "false")
                    .option("spi-user--jpa--strict-name-matching", "false");
        }
    }
}
