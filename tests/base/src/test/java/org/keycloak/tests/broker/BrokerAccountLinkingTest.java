package org.keycloak.tests.broker;

import jakarta.ws.rs.core.Response;

import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionContextResult;
import org.keycloak.broker.provider.IdpLinkAction;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.common.BasicRealmWithUserConfig;

import org.junit.jupiter.api.Test;

import static org.keycloak.broker.oidc.OAuth2IdentityProviderConfig.TOKEN_ENDPOINT_URL;
import static org.keycloak.tests.broker.AbstractBrokerTest.CONSUMER_BROKER_APP_CLIENT_ID;
import static org.keycloak.tests.broker.AbstractKcOidcBrokerTest.IDP_OIDC_ALIAS;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@KeycloakIntegrationTest
public class BrokerAccountLinkingTest {

    @InjectRealm(config = LinkingRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient(config = BrokerAppClientConfig.class)
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void testAccountLinkingResumedBeforeBrokerResult() {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
            try {
                AuthenticationSessionModel authSession = root.createAuthenticationSession(realm.getClientByClientId(CONSUMER_BROKER_APP_CLIENT_ID));
                authSession.setProtocol(authSession.getClient().getProtocol());
                authSession.setAuthenticatedUser(session.users().getUserByUsername(realm, BasicRealmWithUserConfig.USERNAME));
                authSession.setClientNote(Constants.KC_ACTION_PARAMETER, IDP_OIDC_ALIAS);
                IdpLinkAction action = new IdpLinkAction();
                RequiredActionContextResult context = new RequiredActionContextResult(authSession, realm, new EventBuilder(realm, session),
                        session, session.getContext().getHttpRequest(), authSession.getAuthenticatedUser(), action);

                action.processAction(context);
                assertEquals(RequiredActionContext.Status.CHALLENGE, context.getStatus());
                assertEquals(Response.Status.SEE_OTHER.getStatusCode(), context.getChallenge().getStatus());
                assertEquals("PENDING", authSession.getAuthNote(IdpLinkAction.IDP_LINK_STATUS));
                assertNotNull(authSession.getAuthNote(IdentityBrokerService.LINKING_IDENTITY_PROVIDER));

                // Resume without a broker callback. The action must fail instead of starting a second redirect.
                action.processAction(context);
                assertEquals(RequiredActionContext.Status.FAILURE, context.getStatus());
                assertEquals(Errors.INVALID_REQUEST, context.getErrorMessage());
                assertNull(authSession.getAuthNote(IdpLinkAction.IDP_LINK_STATUS));
                assertNull(authSession.getAuthNote(IdentityBrokerService.LINKING_IDENTITY_PROVIDER));
            } finally {
                session.authenticationSessions().removeRootAuthenticationSession(realm, root);
            }
        });
    }

    public static class LinkingRealmConfig extends BasicRealmWithUserConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return super.configure(realm).identityProviders(AbstractKcOidcBrokerTest.createOidcIdentityProvider()
                    .attribute("authorizationUrl", "https://idp.example.org/auth")
                    .attribute(TOKEN_ENDPOINT_URL, "https://idp.example.org/token")
                    .build());
        }
    }
}
