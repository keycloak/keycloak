/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.tests.script;

import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
@KeycloakIntegrationTest(config = DeployedScriptsServerConfig.class)
public class DeployedScriptMapperTest {

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectUser(config = TestUserConfig.class)
    ManagedUser user;

    @Test
    public void testTokenScriptMapping() {
        ProtocolMapperRepresentation mapper = ProtocolMapperBuilder.create()
                .name("test-script-mapper1")
                .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL)
                .protocolMapper("script-mapper-a.js")
                .config(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "computed-via-script")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "String")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true")
                .build();
        ApiUtil.getCreatedId(oauth.clientResource().getProtocolMappers().createMapper(mapper));

        AuthorizationEndpointResponse authzEndpointResponse = oauth.doLogin(user.getUsername(), user.getPassword());
        AccessTokenResponse response = oauth.doAccessTokenRequest(authzEndpointResponse.getCode());
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());

        assertEquals("hello_" + user.getUsername(), accessToken.getOtherClaims().get("computed-via-script"));
    }

    private static class TestUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("test-user@localhost").email("test-user@localhost").name("Tom", "Brady").password("password");
        }
    }
}
