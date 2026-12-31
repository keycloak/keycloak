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

import java.util.stream.Collectors;

import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.representations.AccessToken;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
@KeycloakIntegrationTest
public class UndeployedScriptMapperNotAvailableTest {

    @InjectOAuthClient(config = ClientWithScriptMapperConfig.class)
    OAuthClient oauth;

    @InjectUser(config = TestUserConfig.class)
    ManagedUser user;

    @Test
    public void testMapperNotRecognizedWhenDisabled() {
        ClientResource cl = oauth.clientResource();
        // The mapper is stored, but its provider is not deployed
        assertTrue(cl.toRepresentation().getProtocolMappers().stream().anyMatch(m -> m.getName().equals("test-script-mapper1")));
        assertTrue(cl.getProtocolMappers().getMappers().stream().filter(m->m.getName().equals("test-script-mapper1")).collect(Collectors.toSet()).isEmpty());
        assertTrue(cl.getProtocolMappers().getMappersPerProtocol(cl.toRepresentation().getProtocol()).stream().filter(m->m.getName().equals("test-script-mapper1")).collect(Collectors.toSet()).isEmpty());

        AuthorizationEndpointResponse authzEndpointResponse = oauth.doLogin(user.getUsername(), user.getPassword());
        AccessTokenResponse response = oauth.doAccessTokenRequest(authzEndpointResponse.getCode());
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertFalse(accessToken.getOtherClaims().containsKey("computed-via-script"));
    }

    private static class ClientWithScriptMapperConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("test-app")
                    .secret("test-secret")
                    .protocolMappers(ProtocolMapperBuilder.create()
                            .name("test-script-mapper1")
                            .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL)
                            .protocolMapper("script-mapper-a.js")
                            .config(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "computed-via-script")
                            .config(OIDCAttributeMapperHelper.JSON_TYPE, "String")
                            .config(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true")
                            .build());
        }
    }

    private static class TestUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("test-user@localhost").email("test-user@localhost").name("Tom", "Brady").password("password");
        }
    }
}
