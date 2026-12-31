package org.keycloak.tests.oauth;

import org.keycloak.common.Profile;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.mappers.ParameterizedScopeMapper;
import org.keycloak.protocol.oidc.scope.StringScopeType;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.annotations.TestSetup;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * A parameterized scope granted through the downscope executor keeps its protocol mappers.
 */
@KeycloakIntegrationTest(config = JWTAuthorizationGrantDownscopeParameterizedScopeTest.ServerConfig.class)
public class JWTAuthorizationGrantDownscopeParameterizedScopeTest extends BaseAbstractJWTAuthorizationGrantTest {

    private static final String SCOPE_NAME = "tenant";
    private static final String CLAIM_NAME = "tenant";

    @InjectRealm(config = JWTAuthorizationGrantDownscopeClientPoliciesTest.JWTAuthorizationGranthRealmConfig.class)
    protected ManagedRealm realm;

    @TestSetup
    public void setup() {
        ClientScopeRepresentation scope = ParameterizedScopeBuilder.create(SCOPE_NAME)
                .parameterizedScopeType(StringScopeType.TYPE)
                .isRepeatableScope(false)
                .build();
        String scopeId = ApiUtil.getCreatedId(realm.admin().clientScopes().create(scope));
        realm.admin().clientScopes().get(scopeId).getProtocolMappers().createMapper(ModelToRepresentation.toRepresentation(
                ParameterizedScopeMapper.create("tenant-mapper", CLAIM_NAME, "String", true, false, true)));
        String clientId = realm.admin().clients().findByClientId("test-app").get(0).getId();
        realm.admin().clients().get(clientId).addOptionalClientScope(scopeId);
    }

    @Test
    public void testDownscopeKeepsParameterizedScopeMappers() throws Exception {
        String jwt = identityProvider.encodeToken(createDefaultAuthorizationGrantToken("email profile tenant:alpha"));
        AccessTokenResponse response = oAuthClient.openid(false).scope("tenant:alpha").jwtAuthorizationGrantRequest(jwt).send();
        AccessToken token = assertSuccess("test-app", response);
        Assertions.assertTrue(token.getScope().contains("tenant:alpha"));
        Assertions.assertEquals("alpha", token.getOtherClaims().get(CLAIM_NAME));

        // a different value than the one granted in the assertion is still rejected
        jwt = identityProvider.encodeToken(createDefaultAuthorizationGrantToken("email profile tenant:alpha"));
        response = oAuthClient.openid(false).scope("tenant:beta").jwtAuthorizationGrantRequest(jwt).send();
        Assertions.assertFalse(response.isSuccess());
        Assertions.assertEquals("invalid_scope", response.getError());
    }

    public static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES);
        }
    }
}
