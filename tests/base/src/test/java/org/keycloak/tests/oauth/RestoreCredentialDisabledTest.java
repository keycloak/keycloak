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
package org.keycloak.tests.oauth;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Restore credentials is an experimental feature, so nothing is exposed by default.
 */
@KeycloakIntegrationTest
public class RestoreCredentialDisabledTest {

    @InjectOAuthClient
    OAuthClient oAuthClient;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @Test
    public void testFeatureDisabledByDefault() throws Exception {
        assertEquals(404, simpleHttp.doPost(oAuthClient.getEndpoints().getIssuer() + "/protocol/openid-connect/ext/restore-credential/authentication/options")
                .param(OAuth2Constants.CLIENT_ID, "test-app").asStatus());
        assertEquals(OAuthErrorException.UNSUPPORTED_GRANT_TYPE, oAuthClient.restoreCredentialGrantRequest("{}").send().getError());
    }
}
