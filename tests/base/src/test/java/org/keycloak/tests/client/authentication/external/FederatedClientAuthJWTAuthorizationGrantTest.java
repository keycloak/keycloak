package org.keycloak.tests.client.authentication.external;

import java.util.UUID;

import org.keycloak.authentication.authenticators.client.FederatedJWTClientAuthenticator;
import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantIdentityProviderFactory;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.common.util.Time;
import org.keycloak.events.EventType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.OAuthIdentityProvider;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthIdentityProvider;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest
public class FederatedClientAuthJWTAuthorizationGrantTest {

    private static final String ISSUER = "http://127.0.0.1:8500";
    private static final String IDP_ALIAS = "jwt-grant-idp";
    private static final String CLIENT_ID = "myclient";
    private static final String EXTERNAL_CLIENT_ID = "external1";

    @InjectOAuthIdentityProvider
    OAuthIdentityProvider identityProvider;

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oAuthClient;

    @InjectEvents
    Events events;

    @Test
    public void testClientAssertionsDisabledByDefault() {
        createIdp(false, false);
        createClient();

        AccessTokenResponse response = oAuthClient.clientCredentialsGrantRequest().clientJwt(createDefaultToken()).send();
        Assertions.assertFalse(response.isSuccess());
        Assertions.assertEquals("Invalid client or Invalid client credentials", response.getErrorDescription());
    }

    @Test
    public void testClientAssertionsEnabled() {
        createIdp(true, false);
        createClient();

        AccessTokenResponse response = oAuthClient.clientCredentialsGrantRequest().clientJwt(createDefaultToken()).send();
        Assertions.assertTrue(response.isSuccess());
        EventAssertion.assertSuccess(events.poll()).type(EventType.CLIENT_LOGIN).clientId(CLIENT_ID);
    }

    @Test
    public void testToggleClientAssertions() {
        IdentityProviderRepresentation idp = createIdp(true, false);
        createClient();

        AccessTokenResponse response = oAuthClient.clientCredentialsGrantRequest().clientJwt(createDefaultToken()).send();
        Assertions.assertTrue(response.isSuccess());

        idp.getConfig().put(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS, "false");
        realm.admin().identityProviders().get(IDP_ALIAS).update(idp);

        response = oAuthClient.clientCredentialsGrantRequest().clientJwt(createDefaultToken()).send();
        Assertions.assertFalse(response.isSuccess());
        Assertions.assertEquals("Invalid client or Invalid client credentials", response.getErrorDescription());
    }

    @Test
    public void testClientAssertionReuse() {
        IdentityProviderRepresentation idp = createIdp(true, false);
        createClient();

        String token = createDefaultToken();
        Assertions.assertTrue(oAuthClient.clientCredentialsGrantRequest().clientJwt(token).send().isSuccess());
        Assertions.assertFalse(oAuthClient.clientCredentialsGrantRequest().clientJwt(token).send().isSuccess());

        idp.getConfig().put(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTION_REUSE, "true");
        realm.admin().identityProviders().get(IDP_ALIAS).update(idp);

        token = createDefaultToken();
        Assertions.assertTrue(oAuthClient.clientCredentialsGrantRequest().clientJwt(token).send().isSuccess());
        Assertions.assertTrue(oAuthClient.clientCredentialsGrantRequest().clientJwt(token).send().isSuccess());
    }

    private String createDefaultToken() {
        JsonWebToken token = new JsonWebToken();
        token.id(UUID.randomUUID().toString());
        token.issuer(ISSUER);
        token.audience(oAuthClient.getEndpoints().getIssuer());
        token.exp((long) (Time.currentTime() + 300));
        token.subject(EXTERNAL_CLIENT_ID);
        return identityProvider.encodeToken(token);
    }

    private IdentityProviderRepresentation createIdp(boolean supportsClientAssertions, boolean supportsClientAssertionReuse) {
        IdentityProviderRepresentation rep = IdentityProviderBuilder.create()
                .providerId(JWTAuthorizationGrantIdentityProviderFactory.PROVIDER_ID)
                .alias(IDP_ALIAS)
                .attribute(IdentityProviderModel.ISSUER, ISSUER)
                .attribute(OIDCIdentityProviderConfig.USE_JWKS_URL, "true")
                .attribute(OIDCIdentityProviderConfig.JWKS_URL, ISSUER + "/idp/jwks")
                .attribute(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS, String.valueOf(supportsClientAssertions))
                .attribute(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTION_REUSE, String.valueOf(supportsClientAssertionReuse))
                .build();
        rep.setInternalId(ApiUtil.getCreatedId(realm.admin().identityProviders().create(rep)));
        return rep;
    }

    private ClientRepresentation createClient() {
        ClientRepresentation rep = ClientBuilder.create().clientId(CLIENT_ID)
                .serviceAccountsEnabled(true)
                .authenticatorType(FederatedJWTClientAuthenticator.PROVIDER_ID)
                .attribute(FederatedJWTClientAuthenticator.JWT_CREDENTIAL_ISSUER_KEY, IDP_ALIAS)
                .attribute(FederatedJWTClientAuthenticator.JWT_CREDENTIAL_SUBJECT_KEY, EXTERNAL_CLIENT_ID)
                .build();
        rep.setId(ApiUtil.getCreatedId(realm.admin().clients().create(rep)));
        return rep;
    }

}
