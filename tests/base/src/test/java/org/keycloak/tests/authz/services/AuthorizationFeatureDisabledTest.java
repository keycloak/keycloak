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
package org.keycloak.tests.authz.services;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The UMA grant type and the UMA discovery document when the authorization feature is disabled.
 */
@KeycloakIntegrationTest(config = AuthorizationFeatureDisabledTest.ServerConfig.class)
public class AuthorizationFeatureDisabledTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectClient(config = ServiceAccountClientConfig.class)
    ManagedClient client;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectSimpleHttp
    SimpleHttp http;

    @Test
    public void testUmaGrantTypeIsUnsupported() {
        AccessTokenResponse response = oauth.client(client.getClientId(), client.getSecret())
                .permissionGrantRequest()
                .send();

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals(OAuthErrorException.UNSUPPORTED_GRANT_TYPE, response.getError());
    }

    @Test
    public void testUmaGrantTypeIsNotAdvertised() {
        assertThat(oauth.doWellKnownRequest().getGrantTypesSupported(), not(hasItem(OAuth2Constants.UMA_GRANT_TYPE)));
    }

    @Test
    public void testUmaConfigurationIsNotFound() throws Exception {
        try (SimpleHttpResponse response = http.doGet(realm.getBaseUrl() + "/.well-known/uma2-configuration").asResponse()) {
            assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
        }
    }

    @Test
    public void testProtectionApiIsNotImplemented() throws Exception {
        try (SimpleHttpResponse response = http.doGet(realm.getBaseUrl() + "/authz/protection/resource_set").asResponse()) {
            assertEquals(Response.Status.NOT_IMPLEMENTED.getStatusCode(), response.getStatus());
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            // admin-fine-grained-authz:v2 depends on the authorization feature
            return config.featuresDisabled(Profile.Feature.AUTHORIZATION, Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ_V2);
        }
    }

    public static class ServiceAccountClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("service-account-client").secret("secret").serviceAccountsEnabled();
        }
    }
}
