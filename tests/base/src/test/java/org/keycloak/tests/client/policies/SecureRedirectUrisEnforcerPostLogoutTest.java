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
package org.keycloak.tests.client.policies;

import java.util.Collections;

import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.SecureRedirectUrisEnforcerExecutorFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;

import org.junit.jupiter.api.Test;

import static org.keycloak.tests.utils.ClientPoliciesUtil.createAnyClientConditionConfig;
import static org.keycloak.tests.utils.ClientPoliciesUtil.createSecureRedirectUrisEnforcerExecutorConfig;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Regression test for #52578: the SecureRedirectUrisEnforcer policy must reject a post-logout
 * redirect URI on an actual RP-initiated logout request, not only on client CRUD operations.
 * The URI is registered on the client before the policy is enabled, so it passes the client's
 * registered post-logout list at logout time and would escape enforcement without the dedicated
 * POST_LOGOUT_REDIRECT_URI client-policy event.
 */
@KeycloakIntegrationTest
public class SecureRedirectUrisEnforcerPostLogoutTest extends AbstractClientPoliciesTest {

    private static final String HTTP_DISALLOWED_POST_LOGOUT = "http://insecure.example.com/post-logout";
    private static final String HTTPS_CALLBACK = "https://app.example.com/callback";

    @InjectRealm
    protected ManagedRealm realm;

    @InjectOAuthClient
    protected OAuthClient oauth;

    @Test
    public void testLogoutIsRejectedForPolicyViolatingPostLogoutRedirectUri() throws Exception {
        String clientId = generateSuffixedName("post-logout-http");
        createClientByAdmin(realm, clientId, OIDCLoginProtocol.LOGIN_PROTOCOL, rep -> {
            rep.setStandardFlowEnabled(Boolean.TRUE);
            rep.setRedirectUris(Collections.singletonList(HTTPS_CALLBACK));
            rep.getAttributes().put(OIDCConfigAttributes.POST_LOGOUT_REDIRECT_URIS, HTTP_DISALLOWED_POST_LOGOUT);
        });

        setupSecureRedirectPolicy();

        oauth.client(clientId);
        oauth.logoutForm().withClientId().postLogoutRedirectUri(HTTP_DISALLOWED_POST_LOGOUT).open();

        assertFalse(oauth.getDriver().getCurrentUrl().startsWith(HTTP_DISALLOWED_POST_LOGOUT));
    }

    private void setupSecureRedirectPolicy() throws Exception {
        setupPolicy(
                realm,
                SecureRedirectUrisEnforcerExecutorFactory.PROVIDER_ID,
                createSecureRedirectUrisEnforcerExecutorConfig(cfg -> {}),
                AnyClientConditionFactory.PROVIDER_ID,
                createAnyClientConditionConfig());
    }
}
