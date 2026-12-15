package org.keycloak.tests.oauth;

import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.AuthenticationFlow;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.representations.idm.AuthenticationExecutionRepresentation;
import org.keycloak.representations.idm.AuthenticationFlowRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.AuthenticationExecutionBuilder;
import org.keycloak.testframework.realm.AuthenticationFlowBuilder;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.client.DatabaseFailureClientAuthenticator;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.BeforeEach;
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

    @BeforeEach
    void bindFailingAuthenticatorToClientAuthenticationFlow() {
        // The client's authenticator type only selects which authenticator of the flow has to authenticate it, so the
        // failing authenticator also has to be an execution of the realm's client authentication flow to be invoked.
        AuthenticationFlowRepresentation clientFlow = AuthenticationFlowBuilder.create()
                .alias("database-failure-client-flow")
                .description("Client authentication that fails like the database")
                .providerId(AuthenticationFlow.CLIENT_FLOW)
                .topLevel(true)
                .builtIn(false)
                .build();
        realm.admin().flows().createFlow(clientFlow);

        var realmRepresentation = realm.admin().toRepresentation();
        realmRepresentation.setClientAuthenticationFlow(clientFlow.getAlias());
        realm.admin().update(realmRepresentation);

        clientFlow = realm.admin().flows().getFlows().stream()
                .filter(f -> "database-failure-client-flow".equals(f.getAlias()))
                .findFirst().orElseThrow();

        AuthenticationExecutionRepresentation execution = AuthenticationExecutionBuilder.create()
                .parentFlow(clientFlow.getId())
                .requirement(AuthenticationExecutionModel.Requirement.REQUIRED.toString())
                .authenticator(DatabaseFailureClientAuthenticator.PROVIDER_ID)
                .priority(10)
                .authenticatorFlow(false)
                .build();
        realm.admin().flows().addExecution(execution);
    }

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
