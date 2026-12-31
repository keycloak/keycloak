package org.keycloak.tests.oauth.tokenexchange;

import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.mappers.ParameterizedScopeMapper;
import org.keycloak.protocol.oidc.scope.StringScopeType;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.services.clientpolicy.condition.GrantTypeCondition;
import org.keycloak.services.clientpolicy.condition.GrantTypeConditionFactory;
import org.keycloak.services.clientpolicy.executor.DownscopeAssertionGrantEnforcerExecutorFactory;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientPolicyBuilder;
import org.keycloak.testframework.realm.ClientProfileBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.oauth.ParameterizedScopeBuilder;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A parameterized scope granted through the downscope executor in a standard token exchange keeps its protocol mappers.
 */
@KeycloakIntegrationTest(config = StandardTokenExchangeDownscopeParameterizedScopeTest.ServerConfig.class)
public class StandardTokenExchangeDownscopeParameterizedScopeTest extends AbstractBaseTokenExchangeTest {

    private static final String SCOPE_NAME = "tenant";
    private static final String CLAIM_NAME = "tenant";

    @Test
    public void testDownscopeKeepsParameterizedScopeMappers() {
        ClientScopeRepresentation scope = ParameterizedScopeBuilder.create(SCOPE_NAME)
                .parameterizedScopeType(StringScopeType.TYPE)
                .isRepeatableScope(false)
                .build();
        Response created = realm.admin().clientScopes().create(scope);
        String scopeId = ApiUtil.getCreatedId(created);
        created.close();
        realm.admin().clientScopes().get(scopeId).getProtocolMappers().createMapper(ModelToRepresentation.toRepresentation(
                ParameterizedScopeMapper.create("tenant-mapper", CLAIM_NAME, "String", true, false, true))).close();
        realm.admin().clients().get(subjectClient.getId()).addOptionalClientScope(scopeId);
        realm.admin().clients().get(requesterClient.getId()).addOptionalClientScope(scopeId);
        realm.cleanup().add(r -> {
            r.clients().get(subjectClient.getId()).removeOptionalClientScope(scopeId);
            r.clients().get(requesterClient.getId()).removeOptionalClientScope(scopeId);
            r.clientScopes().get(scopeId).remove();
        });

        realm.updateClientProfile(List.of(
                ClientProfileBuilder.create()
                        .name("MyProfile")
                        .description("Profile")
                        .executor(DownscopeAssertionGrantEnforcerExecutorFactory.PROVIDER_ID, null)
                        .build()
        ));
        GrantTypeCondition.Configuration grantTypeConfig = ClientPolicyBuilder.grantTypeConditionConfiguration(
                false, OAuth2Constants.TOKEN_EXCHANGE_GRANT_TYPE
        );
        realm.updateClientPolicy(List.of(
                ClientPolicyBuilder.create()
                        .name("MyPolicy")
                        .description("Client Scope Policy")
                        .condition(GrantTypeConditionFactory.PROVIDER_ID, grantTypeConfig)
                        .profile("MyProfile")
                        .build()
        ));

        String accessToken = resourceOwnerLogin("john", "password", "subject-client", "secret", "tenant:alpha").getAccessToken();
        AccessToken subjectToken = verifyAccessToken(accessToken);
        assertEquals("alpha", subjectToken.getOtherClaims().get(CLAIM_NAME));

        // exchange downscoped to the parameterized scope only: the claim is kept
        oauth.scope("tenant:alpha");
        AccessTokenResponse response = tokenExchange(accessToken, "requester-client", "secret", null, null);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatusCode());
        AccessToken exchanged = verifyAccessToken(response.getAccessToken());
        assertTrue(List.of(exchanged.getScope().split(" ")).contains("tenant:alpha"));
        assertEquals("alpha", exchanged.getOtherClaims().get(CLAIM_NAME));

        // a value that is not in the subject token is still rejected
        oauth.scope("tenant:beta");
        response = tokenExchange(accessToken, "requester-client", "secret", null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_SCOPE, response.getError());
    }

    public static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES);
        }
    }
}
