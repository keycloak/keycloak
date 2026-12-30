/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.oauth.ciba;

import java.util.HashMap;
import java.util.Map;

import org.keycloak.OAuthErrorException;
import org.keycloak.models.CibaConfig;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.protocol.oidc.grants.ciba.endpoints.request.BackchannelAuthenticationEndpointRequestParser;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.CibaProvider;
import org.keycloak.testframework.oauth.DefaultOAuthClientConfiguration;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectCibaProvider;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testsuite.util.oauth.ciba.AuthenticationRequestAcknowledgement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@KeycloakIntegrationTest(config = CibaSizeGuardsTest.CibaServerConfig.class)
public class CibaSizeGuardsTest {

    private static final String USERNAME = "ciba-size-guard-user";
    private static final String PASSWORD = "password";

    @InjectRealm(config = CibaRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient(config = CibaOAuthClientConfig.class)
    OAuthClient oauth;

    @InjectCibaProvider
    protected CibaProvider ciba;

    @Test
    public void loginHintTooLong_isIgnored_returnsMissingLoginHint() {
        String oversizedLoginHint = "u".repeat(256);
        AuthenticationRequestAcknowledgement response = oauth.ciba()
                .backchannelAuthenticationRequest(oversizedLoginHint)
                .bindingMessage("msg-1")
                .clientNotificationToken("token-1")
                .send();

        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_REQUEST, response.getError());
        assertEquals("missing parameter : login_hint", response.getErrorDescription());
    }

    @Test
    public void scopeTooLong_isIgnored_returnsMissingScope() {
        String oversizedScope = "openid " + "s".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE);
        oauth.scope(oversizedScope);
        try {
            AuthenticationRequestAcknowledgement response = oauth.ciba()
                    .backchannelAuthenticationRequest(USERNAME)
                    .bindingMessage("msg-2")
                    .clientNotificationToken("token-2")
                    .send();

            assertEquals(400, response.getStatusCode());
            assertEquals(OAuthErrorException.INVALID_REQUEST, response.getError());
            assertEquals("missing parameter : scope", response.getErrorDescription());
        } finally {
            oauth.scope(null);
        }
    }

    @Test
    public void bindingMessageTooLong_isRejected_returnsInvalidBindingMessage() {
        AuthenticationRequestAcknowledgement response = oauth.ciba()
                .backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("b".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1))
                .clientNotificationToken("token-binding")
                .send();

        assertEquals(400, response.getStatusCode());
        assertEquals(OAuthErrorException.INVALID_BINDING_MESSAGE, response.getError());
    }

    @Test
    public void additionalParamValueTooLong_isIgnored_notForwarded() {
        Map<String, String> additionalParams = new HashMap<>();
        additionalParams.put("valid_param", "v".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE));
        additionalParams.put("oversized_param", "v".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1));

        AuthenticationRequestAcknowledgement response = oauth.ciba()
                .backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("msg-3")
                .clientNotificationToken("token-3")
                .additionalParams(additionalParams)
                .send();

        assertEquals(200, response.getStatusCode(), "Expected 200 since valid request with optional additional params");
        assertNotNull(response.getAuthReqId());

        CibaProvider.CibaAuthenticationChannelRequest channelReq = ciba.getAuthChannel("msg-3");
        assertNotNull(channelReq);
        Map<String, Object> forwardedParams = channelReq.getRequest().getAdditionalParameters();
        assertNotNull(forwardedParams.get("valid_param"), "Valid additional parameter should be forwarded");
        assertNull(forwardedParams.get("oversized_param"), "Oversized additional parameter should be dropped");
    }

    @Test
    public void additionalParamNameTooLong_isIgnored_notForwarded() {
        Map<String, String> additionalParams = new HashMap<>();
        additionalParams.put("valid_param", "valid_value");
        additionalParams.put("n".repeat(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1), "value");

        AuthenticationRequestAcknowledgement response = oauth.ciba()
                .backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("msg-name-test")
                .clientNotificationToken("token-name-test")
                .additionalParams(additionalParams)
                .send();

        assertEquals(200, response.getStatusCode());
        assertNotNull(response.getAuthReqId());

        CibaProvider.CibaAuthenticationChannelRequest channelReq = ciba.getAuthChannel("msg-name-test");
        assertNotNull(channelReq);
        Map<String, Object> forwardedParams = channelReq.getRequest().getAdditionalParameters();
        assertNotNull(forwardedParams.get("valid_param"));
        assertEquals(1, forwardedParams.size());
    }

    @Test
    public void additionalParamsCountLimit_excessiveParamsIgnored() {
        Map<String, String> additionalParams = new HashMap<>();
        for (int i = 0; i < BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_MUMBER + 3; i++) {
            additionalParams.put("param_" + i, "val_" + i);
        }

        AuthenticationRequestAcknowledgement response = oauth.ciba()
                .backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("msg-4")
                .clientNotificationToken("token-4")
                .additionalParams(additionalParams)
                .send();

        assertEquals(200, response.getStatusCode());
        assertNotNull(response.getAuthReqId());

        CibaProvider.CibaAuthenticationChannelRequest channelReq = ciba.getAuthChannel("msg-4");
        assertNotNull(channelReq);
        Map<String, Object> forwardedParams = channelReq.getRequest().getAdditionalParameters();
        assertEquals(BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_MUMBER, forwardedParams.size(),
                "Only up to " + BackchannelAuthenticationEndpointRequestParser.ADDITIONAL_REQ_PARAMS_MAX_MUMBER + " additional params should be forwarded");
    }

    static class CibaServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.option("spi-ciba-auth-channel-ciba-http-auth-channel-http-authentication-channel-uri",
                    "http://localhost:8500/ciba/request-authentication-channel");
        }
    }

    static class CibaRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.users(
                    UserBuilder.create(USERNAME).password(PASSWORD)
                            .email("test@localhost").firstName("Test").lastName("User"));
        }
    }

    static class CibaOAuthClientConfig extends DefaultOAuthClientConfiguration {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return super.configure(client)
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_TOKEN_DELIVERY_MODE_PER_CLIENT, "ping")
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, "http://localhost:8500/ciba/push-ciba-client-notification")
                    .attribute(CibaConfig.OIDC_CIBA_GRANT_ENABLED, Boolean.TRUE.toString());
        }
    }
}
