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

package org.keycloak.tests.admin;

import java.io.IOException;
import java.util.Map;

import jakarta.ws.rs.core.HttpHeaders;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.common.Profile;
import org.keycloak.cookie.CookieType;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.admin.ImpersonationHandoffTest.Res;
import org.keycloak.tests.admin.ImpersonationHandoffTest.TenantRealmConfig;
import org.keycloak.util.JsonSerialization;

import org.apache.http.client.methods.RequestBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

import static org.keycloak.tests.admin.ImpersonationHandoffTest.CHALLENGE;
import static org.keycloak.tests.admin.ImpersonationHandoffTest.TENANT_URL;
import static org.keycloak.tests.admin.ImpersonationHandoffTest.VERIFIER;
import static org.keycloak.tests.admin.ImpersonationHandoffTest.httpClient;
import static org.keycloak.tests.admin.ImpersonationHandoffTest.send;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * Impersonation handoff when the server, the admin console and the realm each have their own host, the setup of
 * <a href="https://github.com/keycloak/keycloak/issues/10655">#10655</a>.
 */
@KeycloakIntegrationTest(config = ImpersonationHandoffHostnameTest.ServerConfig.class)
public class ImpersonationHandoffHostnameTest {

    private static final String SERVER_URL = "https://localtest.me:444";
    private static final String ADMIN_URL = "https://admin.localtest.me:445";

    @InjectRealm(config = TenantRealmConfig.class)
    ManagedRealm realm;

    @InjectUser
    ManagedUser user;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @AutoClose
    CloseableHttpClient http = httpClient();

    @Test
    public void onlyTheRealmHostRedeemsTheCode() throws IOException {
        Res mint = send(http, RequestBuilder.post(keycloakUrls.getAdmin() + "/realms/" + realm.getName() + "/users/" + user.getId() + "/impersonation?code_challenge=" + CHALLENGE)
                .addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + adminClient.tokenManager().getAccessTokenString()).build());
        Map<String, Object> body = JsonSerialization.readValue(mint.body(), Map.class);
        // the server listens on localhost; the hostnames above only appear in the URLs it generates
        String landingUrl = realm.getBaseUrl() + "/login-actions/impersonate";
        String page = send(http, RequestBuilder.get(landingUrl).build()).body();
        RequestBuilder redeem = RequestBuilder.post(landingUrl)
                .addParameter(OAuth2Constants.CODE, (String) body.get("code"))
                .addParameter(OAuth2Constants.CODE_VERIFIER, VERIFIER);

        assertThat(body.get("landingUrl"), is(TENANT_URL + "/realms/" + realm.getName() + "/login-actions/impersonate"));
        assertThat(page, containsString("\"" + ADMIN_URL + "\""));
        assertThat(page, not(containsString("\"" + SERVER_URL + "\"")));
        assertThat(send(http, redeem.build()).status(), is(403));
        assertThat(send(http, redeem.setHeader("Origin", ADMIN_URL).build()).status(), is(403));
        Res fromRealmHost = send(http, redeem.setHeader("Origin", TENANT_URL).build());
        assertThat(fromRealmHost.status(), is(302));
        assertThat(fromRealmHost.location(), is(TENANT_URL + "/realms/" + realm.getName() + "/account"));
        assertThat(fromRealmHost.cookies(), hasItem(CookieType.IDENTITY.getName()));
    }

    public static class ServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder server) {
            return server.features(Profile.Feature.IMPERSONATION).options(Map.of(
                    "hostname", SERVER_URL,
                    "hostname-admin", ADMIN_URL,
                    "hostname-backchannel-dynamic", "true"));
        }
    }
}
