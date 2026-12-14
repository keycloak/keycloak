package org.keycloak.tests.oauth;

import org.keycloak.OAuthErrorException;
import org.keycloak.events.EventType;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.client.DatabaseFailureClientAuthenticator;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A failure of the database while the client is authenticated at the token endpoint is a server error that the client
 * can retry, not a failed authentication.
 */
@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class ClientAuthDatabaseFailureTest {

    private static final String CLIENT_ID = "database-failure-client";

    @InjectRealm(config = DatabaseFailureRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectEvents
    Events events;

    @Test
    public void databaseFailureDuringClientAuthenticationIsServerError() {
        events.clear();

        AccessTokenResponse response = oauth.client(CLIENT_ID, "secret").doPasswordGrantRequest("any-user", "password");

        assertEquals(500, response.getStatusCode());
        assertEquals(OAuthErrorException.SERVER_ERROR, response.getError());
        assertNull(response.getAccessToken());

        EventAssertion.assertError(events.poll())
                .type(EventType.LOGIN_ERROR)
                .error(OAuthErrorException.SERVER_ERROR);
    }

    public static class DatabaseFailureRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.eventsEnabled(true)
                    .clients(ClientBuilder.create(CLIENT_ID)
                            .secret("secret")
                            .directAccessGrantsEnabled()
                            .authenticatorType(DatabaseFailureClientAuthenticator.PROVIDER_ID));
        }
    }
}
