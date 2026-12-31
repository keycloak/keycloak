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
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.HttpHeaders;

import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.cookie.CookieType;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.util.JsonSerialization;

import org.apache.http.Header;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.methods.RequestBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

/**
 * Impersonation through a one-time code redeemed on the realm's own host
 * (<a href="https://github.com/keycloak/keycloak/issues/10655">#10655</a>).
 */
@KeycloakIntegrationTest(config = ImpersonationTest.ImpersonationTestServerConfig.class)
public class ImpersonationHandoffTest {

    // RFC 7636 appendix B
    static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    static final String TENANT_URL = "https://tenant.localtest.me:446";

    @InjectRealm(config = HandoffRealmConfig.class)
    ManagedRealm realm;

    @InjectUser
    ManagedUser user;

    @InjectRealm(ref = "tenant", config = TenantRealmConfig.class)
    ManagedRealm tenantRealm;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectAdminClientFactory
    AdminClientFactory clientFactory;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectEvents
    Events events;

    @AutoClose
    CloseableHttpClient http = httpClient();

    @Test
    public void mintCreatesNoSession() throws IOException {
        Map<String, Object> body = JsonSerialization.readValue(send(http, mintRequest(adminClient, CHALLENGE)).body(), Map.class);

        assertThat(body.get("sameRealm"), is(false));
        assertThat(events.poll(), nullValue());
    }

    @Test
    public void mintRejectsMalformedCodeChallenge() throws IOException {
        assertThat(send(http, mintRequest(adminClient, "too-short")).status(), is(400));
    }

    @Test
    public void landingPageOfARealmOnItsOwnHostAlsoTrustsTheMasterAdminConsole() throws IOException {
        String page = send(http, RequestBuilder.get(tenantRealm.getBaseUrl() + "/login-actions/impersonate").build()).body();

        assertThat(page, containsString("\"" + TENANT_URL + "\""));
        assertThat(page, containsString("\"" + keycloakUrls.getBase() + "\""));
    }

    @Test
    public void redeemCreatesTheImpersonatedSession() throws IOException {
        Res res = send(http, redeemRequest(mint(), VERIFIER));

        assertThat(res.status(), is(302));
        assertThat(res.location(), is(realm.getBaseUrl() + "/account"));
        assertThat(res.cookies(), hasItem(CookieType.IDENTITY.getName()));
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.IMPERSONATE)
                .userId(user.getId())
                .hasSessionId()
                .details("impersonator", "service-account-temp-admin")
                .details("impersonator_realm", Config.getAdminRealm());
    }

    @Test
    public void redeemWithWrongVerifierUsesUpTheCode() throws IOException {
        String code = mint();

        assertThat(send(http, redeemRequest(code, "wrong-" + VERIFIER)).status(), is(400));
        EventAssertion.assertError(events.poll()).type(EventType.IMPERSONATE_ERROR).error(Errors.INVALID_CODE_VERIFIER);
        assertThat(send(http, redeemRequest(code, VERIFIER)).status(), is(400));
        EventAssertion.assertError(events.poll()).type(EventType.IMPERSONATE_ERROR).error(Errors.INVALID_CODE);
    }

    @Test
    public void sameRealmImpersonatorIsLoggedOutOnlyWhenTheCodeIsRedeemed() throws IOException {
        String realmAdminId = realm.admin().users().search("realm-admin", true).get(0).getId();
        AdminApiUtil.addAdminApiClientScope(realm.admin(), Constants.ADMIN_CLI_CLIENT_ID);
        try (Keycloak realmAdmin = clientFactory.create().realm(realm.getName()).username("realm-admin").password("password")
                .clientId(Constants.ADMIN_CLI_CLIENT_ID).grantType(OAuth2Constants.PASSWORD).build()) {
            Map<String, Object> body = JsonSerialization.readValue(send(http, mintRequest(realmAdmin, CHALLENGE)).body(), Map.class);
            assertThat(body.get("sameRealm"), is(true));
            assertThat(realm.admin().users().get(realmAdminId).getUserSessions(), hasSize(1));

            assertThat(send(http, redeemRequest((String) body.get("code"), VERIFIER)).status(), is(302));

            assertThat(realm.admin().users().get(realmAdminId).getUserSessions(), empty());
        }
    }

    private String mint() throws IOException {
        Res res = send(http, mintRequest(adminClient, CHALLENGE));
        assertThat(res.status(), is(200));
        return (String) JsonSerialization.readValue(res.body(), Map.class).get("code");
    }

    private HttpUriRequest mintRequest(Keycloak admin, String challenge) {
        return RequestBuilder.post(keycloakUrls.getAdmin() + "/realms/" + realm.getName() + "/users/" + user.getId() + "/impersonation?code_challenge=" + challenge)
                .addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + admin.tokenManager().getAccessTokenString())
                .build();
    }

    private HttpUriRequest redeemRequest(String code, String verifier) {
        return RequestBuilder.post(realm.getBaseUrl() + "/login-actions/impersonate")
                .addParameter(OAuth2Constants.CODE, code)
                .addParameter(OAuth2Constants.CODE_VERIFIER, verifier)
                .addHeader("Origin", keycloakUrls.getBase())
                .build();
    }

    static CloseableHttpClient httpClient() {
        return HttpClientBuilder.create().disableRedirectHandling().disableCookieManagement().build();
    }

    static Res send(CloseableHttpClient http, HttpUriRequest req) throws IOException {
        try (CloseableHttpResponse res = http.execute(req)) {
            Header location = res.getFirstHeader(HttpHeaders.LOCATION);
            List<String> cookies = Arrays.stream(res.getHeaders(HttpHeaders.SET_COOKIE)).map(h -> h.getValue().split("=", 2)[0]).toList();
            return new Res(res.getStatusLine().getStatusCode(), location == null ? null : location.getValue(), cookies,
                    res.getEntity() == null ? "" : EntityUtils.toString(res.getEntity()));
        }
    }

    record Res(int status, String location, List<String> cookies, String body) {
    }

    private static class HandoffRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.users(UserBuilder.create("realm-admin").password("password").name("Realm", "Admin")
                    .email("realm-admin@email.org").emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.REALM_ADMIN));
        }
    }

    static class TenantRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.attribute("frontendUrl", TENANT_URL);
        }
    }
}
