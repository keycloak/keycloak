package org.keycloak.tests.broker;

import java.io.IOException;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionContextResult;
import org.keycloak.authorization.model.Policy;
import org.keycloak.broker.provider.IdpLinkAction;
import org.keycloak.common.Profile;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.authorization.ClientPolicyRepresentation;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.services.resources.admin.fgap.AdminPermissionManagement;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.common.BasicRealmWithUserConfig;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.keycloak.broker.oidc.OAuth2IdentityProviderConfig.TOKEN_ENDPOINT_URL;
import static org.keycloak.tests.broker.AbstractBrokerTest.CONSUMER_BROKER_APP_CLIENT_ID;
import static org.keycloak.tests.broker.AbstractKcOidcBrokerTest.IDP_OIDC_ALIAS;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@KeycloakIntegrationTest(config = BrokerAccountLinkingTest.TokenExchangeServerConfig.class)
public class BrokerAccountLinkingTest {

    @InjectRealm(config = LinkingRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient(config = BrokerAppClientConfig.class)
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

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

    @Test
    public void testInternalExternalTokenExchangeWithoutLink() throws IOException {
        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            IdentityProviderModel idp = session.identityProviders().getByAlias(IDP_OIDC_ALIAS);
            ClientModel client = realm.getClientByClientId(CONSUMER_BROKER_APP_CLIENT_ID);
            AdminPermissionManagement management = AdminPermissions.management(session, realm);
            management.idps().setPermissionsEnabled(idp, true);
            ClientPolicyRepresentation policy = new ClientPolicyRepresentation();
            policy.setName("toIdp");
            policy.addClient(client.getId());
            Policy clientPolicy = management.authz().getStoreFactory().getPolicyStore().create(management.realmResourceServer(), policy);
            management.idps().exchangeToPermission(idp).addAssociatedPolicy(clientPolicy);
        });

        String token = oauth.doPasswordGrantRequest(BasicRealmWithUserConfig.USERNAME, BasicRealmWithUserConfig.PASSWORD).getAccessToken();
        assertNotNull(token);

        // The OAuth test client discards additional fields in error responses.
        try (SimpleHttpResponse response = simpleHttp.doPost(oauth.getEndpoints().getToken())
                .authBasic(oauth.getClientId(), oauth.config().getClientSecret())
                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.TOKEN_EXCHANGE_GRANT_TYPE)
                .param(OAuth2Constants.SUBJECT_TOKEN, token)
                .param(OAuth2Constants.SUBJECT_TOKEN_TYPE, OAuth2Constants.ACCESS_TOKEN_TYPE)
                .param(OAuth2Constants.REQUESTED_ISSUER, IDP_OIDC_ALIAS)
                .asResponse()) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            JsonNode error = response.asJson();
            assertEquals("not_linked", error.path("error").asText());
            assertFalse(error.has("account-link-url"));
        }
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

    public static class TokenExchangeServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.TOKEN_EXCHANGE, Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ);
        }
    }
}
