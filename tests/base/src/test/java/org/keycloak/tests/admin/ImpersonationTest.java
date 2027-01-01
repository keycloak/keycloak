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

package org.keycloak.tests.admin;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.common.Profile;
import org.keycloak.cookie.CookieType;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.ImpersonationSessionNote;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.mappers.HardcodedClaim;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.UserSessionRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.TestApp;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectTestApp;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.CredentialBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.apache.http.HttpResponse;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.methods.RequestBuilder;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Cookie;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

@KeycloakIntegrationTest(config = ImpersonationTest.ImpersonationTestServerConfig.class)
public class ImpersonationTest {

    @InjectRealm(ref = "test", config = ImpersonationTestRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectUser(ref = "test-user", realmRef = "test", config = TestUserConfig.class)
    ManagedUser managedUser;

    @InjectRealm(ref = "master", attachTo = "master")
    ManagedRealm masterRealm;

    @InjectAdminClientFactory
    AdminClientFactory clientFactory;

    @InjectRunOnServer(realmRef = "test")
    RunOnServerClient runOnServer;

    @InjectOAuthClient(realmRef = "test")
    OAuthClient oauth;

    @InjectTestApp
    TestApp testApp;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectEvents(ref = "test-events", realmRef = "test")
    Events events;

    @AfterEach
    public void afterEach() {
        managedRealm.admin().users().get(managedUser.getId()).logout();
    }

    @Test
    public void testImpersonateByMasterAdmin() {
        // test that composite is set up right for impersonation role
        testSuccessfulImpersonation("admin", Config.getAdminRealm());
    }

    @Test
    public void testImpersonateByMasterImpersonator() {
        String userId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("master-impersonator").build())) {
            userId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(userId).close());

        UserResource user = masterRealm.admin().users().get(userId);
        user.resetPassword(CredentialBuilder.password("password").build());

        ClientResource testRealmClient = AdminApiUtil.findClientByClientId(masterRealm.admin(), managedRealm.getName() + "-realm");

        List<RoleRepresentation> roles = new LinkedList<>();
        roles.add(AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.VIEW_USERS).toRepresentation());
        roles.add(AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.IMPERSONATION).toRepresentation());

        user.roles().clientLevel(testRealmClient.toRepresentation().getId()).add(roles);

        testSuccessfulImpersonation("master-impersonator", Config.getAdminRealm());
    }

    @Test
    public void testImpersonateByTestImpersonator() {
        testSuccessfulImpersonation("impersonator", managedRealm.getName());
    }

    @Test
    public void testImpersonateByTestAdmin() {
        // test that composite is set up right for impersonation role
        testSuccessfulImpersonation("realm-admin", managedRealm.getName());
    }

    @Test
    public void testImpersonateByTestBadImpersonator() {
        testForbiddenImpersonation("bad-impersonator", managedRealm.getName());
    }

    @Test
    public void testImpersonationFailsForDisabledUser() {
        UserResource impersonatedUserResource = managedRealm.admin().users().get(managedUser.getId());
        UserRepresentation impersonatedUserRepresentation = impersonatedUserResource.toRepresentation();
        impersonatedUserRepresentation.setEnabled(false);
        impersonatedUserResource.update(impersonatedUserRepresentation);
        try {
            testBadRequestImpersonation("impersonator", managedRealm.getName(), managedUser.getId(), managedRealm.getName(), "User is disabled");
        } finally {
            impersonatedUserRepresentation.setEnabled(true);
            impersonatedUserResource.update(impersonatedUserRepresentation);
        }
    }

    @Test
    public void testImpersonateByMasterBadImpersonator() {
        String userId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("master-bad-impersonator").build())) {
            userId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(userId).close());
        masterRealm.admin().users().get(userId).resetPassword(CredentialBuilder.password("password").build());

        testForbiddenImpersonation("master-bad-impersonator", Config.getAdminRealm());
    }


    // KEYCLOAK-5981
    @Test
    public void testImpersonationWorksWhenAuthenticationSessionExists() throws Exception {
        // Open the URL for the client (will redirect to Keycloak server AuthorizationEndpoint and create authenticationSession)
        oauth.openLoginForm();
        loginPage.assertCurrent();

        // Impersonate and get SSO cookie. Setup that cookie for webDriver
        for (Cookie cookie : testSuccessfulImpersonation("realm-admin", managedRealm.getName())) {
            driver.cookies().add(cookie);
        }

        // Open the URL again - should be directly redirected to the app due the SSO login
        oauth.openLoginForm();

        //KEYCLOAK-12783
        assertThat(driver.getCurrentUrl(), containsString(testApp.getRedirectionUri()));
    }

    @Test
    public void testImpersonationTokenContainsActClaim() {
        AccessTokenResponse tokenResponse = impersonateAndGetTokenResponse("realm-admin", managedRealm.getName());
        Map<String, Object> act = assertActClaimInTokens(tokenResponse, "realm-admin");

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent)
                .type(EventType.LOGIN)
                .userId(managedUser.getId())
                .details(Details.IMPERSONATOR, "realm-admin")
                .details(Details.IMPERSONATOR_ID, (String) act.get("sub"));

        EventRepresentation codeToTokenEvent = events.poll();
        EventAssertion.assertSuccess(codeToTokenEvent)
                .type(EventType.CODE_TO_TOKEN)
                .userId(managedUser.getId())
                .details(Details.IMPERSONATOR, "realm-admin")
                .details(Details.IMPERSONATOR_ID, (String) act.get("sub"));
    }

    @Test
    public void testActClaimCannotBeOverriddenByMapper() {
        String mapperId;
        try (Response response = oauth.clientResource().getProtocolMappers().createMapper(
                ModelToRepresentation.toRepresentation(
                        HardcodedClaim.create("act-override-mapper", "act",
                                "{\"sub\": \"fake-id\", \"preferred_username\": \"fake-user\"}", "JSON",
                                true, true, false)))) {
            mapperId = ApiUtil.getCreatedId(response);
        }
        managedRealm.cleanup().add(r -> {
            String clientId = oauth.clientResource().toRepresentation().getId();
            r.clients().get(clientId).getProtocolMappers().delete(mapperId);
        });

        AccessTokenResponse tokenResponse = impersonateAndGetTokenResponse("realm-admin", managedRealm.getName());
        Map<String, Object> act = assertActClaimInTokens(tokenResponse, "realm-admin");
        assertThat((String) act.get("sub"), is(not("fake-id")));
    }

    // KEYCLOAK-17655
    @Test
    public void testImpersonationBySameRealmServiceAccount() throws Exception {
        // Create test client service account
        ClientRepresentation clientApp = ClientBuilder.create()
                .clientId("service-account-cl")
                .secret("password")
                .serviceAccountsEnabled(true)
                .build();
        clientApp.setServiceAccountsEnabled(true);
        String clientId;
        try (Response response = managedRealm.admin().clients().create(clientApp)) {
            clientId = ApiUtil.getCreatedId(response);
        }
        managedRealm.cleanup().add(r -> r.clients().get(clientId).remove());

        String saUserId = AdminApiUtil.findClientByClientId(managedRealm.admin(), "service-account-cl").toRepresentation().getServiceAccountUserId();
        UserRepresentation user = managedRealm.admin().users().get(saUserId).toRepresentation();
        user.setServiceAccountClientId("service-account-cl");

        // add impersonation roles
        AdminApiUtil.assignClientRoles(managedRealm.admin(), user.getId(), Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.IMPERSONATION);

        // Impersonation
        testSuccessfulServiceAccountImpersonation(user, managedRealm.getName());

        // test impersonation over the service account fails
        testBadRequestImpersonation("impersonator", managedRealm.getName(), user.getId(), managedRealm.getName(), "Service accounts cannot be impersonated");
    }

    @Test
    public void testImpersonationByMasterRealmServiceAccount() throws Exception {
        // Create test client service account
        ClientRepresentation clientApp = ClientBuilder.create()
                .clientId("service-account-cl")
                .secret("password")
                .serviceAccountsEnabled(true)
                .build();
        String clientId;
        try (Response response = masterRealm.admin().clients().create(clientApp)) {
            clientId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.clients().get(clientId).remove());

        String saUserId = AdminApiUtil.findClientByClientId(masterRealm.admin(), "service-account-cl").toRepresentation().getServiceAccountUserId();
        UserRepresentation user = masterRealm.admin().users().get(saUserId).toRepresentation();
        user.setServiceAccountClientId("service-account-cl");

        // add impersonation roles
        AdminApiUtil.assignRealmRoles(masterRealm.admin(), user.getId(), "admin");

        // Impersonation
        testSuccessfulServiceAccountImpersonation(user, masterRealm.getName());
    }

    private AccessTokenResponse impersonateAndGetTokenResponse(String admin, String adminRealm) {
        driver.open(keycloakUrls.getBase());
        events.skipAll();

        for (Cookie cookie : testSuccessfulImpersonation(admin, adminRealm)) {
            driver.cookies().add(cookie);
        }

        oauth.openLoginForm();
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse tokenResponse = oauth.doAccessTokenRequest(code);
        Assertions.assertTrue(tokenResponse.isSuccess(), tokenResponse.getError());
        return tokenResponse;
    }

    @Test
    public void testImpersonateRealmAdminDeniedForLowerPrivilegeUser() {
        String realmAdminId = managedRealm.admin().users().search("realm-admin", true).get(0).getId();
        try (Keycloak client = createAdminClient(managedRealm.getName(), "myclient", "impersonator")) {
            client.realms().realm(managedRealm.getName()).users().get(realmAdminId).impersonate();
            Assertions.fail("Impersonation of higher-privileged user should be denied");
        } catch (ClientErrorException e) {
            assertThat(e.getMessage(), containsString("403 Forbidden"));
        }
    }

    @Test
    public void testImpersonateByEqualPrivilegeAdmin() {
        testSuccessfulImpersonation("realm-admin", managedRealm.getName());
    }

    @Test
    public void testImpersonateMasterAdminDeniedForLowerPrivilegeUser() {
        String impersonatorId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("master-escalation-impersonator").build())) {
            impersonatorId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(impersonatorId).close());

        UserResource impersonatorUser = masterRealm.admin().users().get(impersonatorId);
        impersonatorUser.resetPassword(CredentialBuilder.password("password").build());

        ClientResource masterRealmClient = AdminApiUtil.findClientByClientId(masterRealm.admin(), "master-realm");
        List<RoleRepresentation> roles = new LinkedList<>();
        roles.add(AdminApiUtil.findClientRoleByName(masterRealmClient, AdminRoles.IMPERSONATION).toRepresentation());
        roles.add(AdminApiUtil.findClientRoleByName(masterRealmClient, AdminRoles.VIEW_USERS).toRepresentation());
        impersonatorUser.roles().clientLevel(masterRealmClient.toRepresentation().getId()).add(roles);

        String adminId = masterRealm.admin().users().search("admin", true).get(0).getId();
        try (Keycloak client = createAdminClient(Config.getAdminRealm(), Constants.ADMIN_CLI_CLIENT_ID, "master-escalation-impersonator")) {
            client.realm(Config.getAdminRealm()).users().get(adminId).impersonate();
            Assertions.fail("Impersonation of master admin should be denied");
        } catch (ClientErrorException e) {
            assertThat(e.getMessage(), containsString("403 Forbidden"));
        }
    }

    @Test
    public void testCrossRealmImpersonateRealmAdminDeniedForLowerPrivilegeUser() {
        String impersonatorId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("master-cross-realm-impersonator").build())) {
            impersonatorId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(impersonatorId).close());

        UserResource impersonatorUser = masterRealm.admin().users().get(impersonatorId);
        impersonatorUser.resetPassword(CredentialBuilder.password("password").build());

        ClientResource testRealmClient = AdminApiUtil.findClientByClientId(masterRealm.admin(), managedRealm.getName() + "-realm");
        List<RoleRepresentation> roles = new LinkedList<>();
        roles.add(AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.IMPERSONATION).toRepresentation());
        roles.add(AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.VIEW_USERS).toRepresentation());
        impersonatorUser.roles().clientLevel(testRealmClient.toRepresentation().getId()).add(roles);

        String realmAdminId = managedRealm.admin().users().search("realm-admin", true).get(0).getId();
        try (Keycloak client = createAdminClient(Config.getAdminRealm(), Constants.ADMIN_CLI_CLIENT_ID, "master-cross-realm-impersonator")) {
            client.realm(managedRealm.getName()).users().get(realmAdminId).impersonate();
            Assertions.fail("Cross-realm impersonation of higher-privileged user should be denied");
        } catch (ClientErrorException e) {
            assertThat(e.getMessage(), containsString("403 Forbidden"));
        }
    }

    @Test
    public void testImpersonateOtherRealmAdminDeniedForMasterImpersonator() {
        String impersonatorId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("master-only-impersonator").build())) {
            impersonatorId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(impersonatorId).close());

        UserResource impersonatorUser = masterRealm.admin().users().get(impersonatorId);
        impersonatorUser.resetPassword(CredentialBuilder.password("password").build());

        ClientResource masterRealmClient = AdminApiUtil.findClientByClientId(masterRealm.admin(), "master-realm");
        assertThat(masterRealmClient, notNullValue());

        impersonatorUser.roles().clientLevel(masterRealmClient.toRepresentation().getId()).add(List.of(
                AdminApiUtil.findClientRoleByName(masterRealmClient, AdminRoles.IMPERSONATION).toRepresentation(),
                AdminApiUtil.findClientRoleByName(masterRealmClient, AdminRoles.VIEW_USERS).toRepresentation()));

        String adminId;
        try (Response response = masterRealm.admin().users().create(UserBuilder.create().username("other-realm-admin").build())) {
            adminId = ApiUtil.getCreatedId(response);
        }
        masterRealm.cleanup().add(r -> r.users().delete(adminId).close());

        UserResource adminUser = masterRealm.admin().users().get(adminId);
        adminUser.resetPassword(CredentialBuilder.password("password").build());

        ClientResource testRealmClient = AdminApiUtil.findClientByClientId(masterRealm.admin(), managedRealm.getName() + "-realm");
        assertThat(testRealmClient, notNullValue());

        adminUser.roles().clientLevel(testRealmClient.toRepresentation().getId()).add(List.of(
                AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.MANAGE_REALM).toRepresentation(),
                AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.MANAGE_USERS).toRepresentation(),
                AdminApiUtil.findClientRoleByName(testRealmClient, AdminRoles.MANAGE_CLIENTS).toRepresentation()));

        try (Keycloak client = createAdminClient(Config.getAdminRealm(), Constants.ADMIN_CLI_CLIENT_ID, "master-only-impersonator")) {
            client.realm(Config.getAdminRealm()).users().get(adminId).impersonate();
            Assertions.fail("Cross-realm impersonation of higher-privileged user should be denied");
        } catch (ClientErrorException e) {
            assertThat(e.getMessage(), containsString("403 Forbidden"));
        }
    }

    @Test
    public void testCrossRealmImpersonateRealmAdminByMasterAdmin() {
        String realmAdminId = managedRealm.admin().users().search("realm-admin", true).get(0).getId();
        try (Keycloak client = login("admin", Config.getAdminRealm())) {
            impersonate(client, "admin", Config.getAdminRealm(), realmAdminId);
        }
    }

    @Test
    public void testSelfImpersonationTerminatesImpersonatorSession() {
        String realmAdminId = managedRealm.admin().users().search("realm-admin", true).get(0).getId();
        managedRealm.admin().users().get(realmAdminId).logout();
        try (Keycloak client = login("realm-admin", managedRealm.getName())) {
            List<UserSessionRepresentation> sessionsBefore = managedRealm.admin().users().get(realmAdminId).getUserSessions();
            assertThat(sessionsBefore, hasSize(1));
            String impersonatorSessionId = sessionsBefore.get(0).getId();

            impersonate(client, "realm-admin", managedRealm.getName(), realmAdminId);

            List<String> sessionIdsAfter = managedRealm.admin().users().get(realmAdminId).getUserSessions().stream()
                    .map(UserSessionRepresentation::getId)
                    .toList();
            assertThat(sessionIdsAfter, not(hasItem(impersonatorSessionId)));
        }
    }

    @Test
    public void testImpersonationFailsWhenTokenUsedMultipleTimes() throws Exception {
        try (
            Keycloak client = login("admin", Config.getAdminRealm());
            CloseableHttpClient httpClient = HttpClientBuilder.create().build()
        ) {
            String redirect = impersonateAndReturnRedirect(client);

            HttpUriRequest req = RequestBuilder.get()
                    .setUri(redirect)
                    .build();
            HttpResponse res = httpClient.execute(req);
            Assertions.assertEquals(200, res.getStatusLine().getStatusCode());

            EventAssertion.assertSuccess(events.poll())
                    .type(EventType.IMPERSONATE)
                    .userId(managedUser.getId());

            HttpUriRequest secondReq = RequestBuilder.get()
                .setUri(redirect)
                .build();
            HttpResponse secondRes = httpClient.execute(secondReq);
            Assertions.assertEquals(400, secondRes.getStatusLine().getStatusCode());

            // replaying the token must be audited as an IMPERSONATE_ERROR event
            EventAssertion.assertError(events.poll())
                    .type(EventType.IMPERSONATE_ERROR)
                    .error(Errors.EXPIRED_CODE);
        }
    }

    // Return the SSO cookie from the impersonated session
    private Set<Cookie> testSuccessfulImpersonation(String admin, String adminRealm) {
        // Login adminClient
        try (Keycloak client = login(admin, adminRealm)) {
            // Impersonate
            return impersonate(client, admin, adminRealm);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> assertActClaimInTokens(AccessTokenResponse tokenResponse, String expectedUsername) {
        AccessToken accessToken = oauth.verifyToken(tokenResponse.getAccessToken(), AccessToken.class);
        Map<String, Object> act = (Map<String, Object>) accessToken.getOtherClaims().get("act");
        assertThat(act, notNullValue());
        assertThat((String) act.get("preferred_username"), is(expectedUsername));
        assertThat((String) act.get("sub"), notNullValue());

        IDToken idToken = oauth.verifyToken(tokenResponse.getIdToken(), IDToken.class);
        Map<String, Object> idTokenAct = (Map<String, Object>) idToken.getOtherClaims().get("act");
        assertThat(idTokenAct, notNullValue());
        assertThat((String) idTokenAct.get("preferred_username"), is(expectedUsername));
        assertThat((String) idTokenAct.get("sub"), notNullValue());

        return act;
    }

    private Set<Cookie> extractIdentityCookies(BasicCookieStore cookieStore) {
        return cookieStore.getCookies().stream()
                .filter(c -> c.getName().startsWith(CookieType.IDENTITY.getName()))
                .map(c -> new Cookie(c.getName(), c.getValue(), c.getDomain(), c.getPath(), c.getExpiryDate(), c.isSecure(), true))
                .collect(Collectors.toSet());
    }

    private Set<Cookie> impersonate(Keycloak adminClient, String admin, String adminRealm) {
        return impersonate(adminClient, admin, adminRealm, managedUser.getId());
    }

    private Set<Cookie> impersonate(Keycloak adminClient, String admin, String adminRealm, String userId) {
        BasicCookieStore cookieStore = new BasicCookieStore();
        try (CloseableHttpClient httpClient = HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build()) {
            String redirect = impersonateAndReturnRedirect(adminClient, userId);

            HttpUriRequest req = RequestBuilder.get()
                    .setUri(redirect)
                    .build();
            HttpResponse res = httpClient.execute(req);

            EventRepresentation event = events.poll();
            EventAssertion.assertSuccess(event)
                    .type(EventType.IMPERSONATE)
                    .sessionId(event.getSessionId())
                    .userId(userId)
                    .details("impersonator", admin)
                    .details("impersonator_realm", adminRealm);

            String testRealm = managedRealm.getName();
            // Fetch user session notes
            final UserSessionNotesHolder notesHolder = runOnServer.fetch(session -> {
                final RealmModel realm = session.realms().getRealmByName(testRealm);
                final UserModel user = session.users().getUserById(realm, userId);
                final UserSessionModel userSession = session.sessions().getUserSessionsStream(realm, user)
                        .filter(u -> u.getNotes().containsValue(admin))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No user session found with admin: " + admin));
                return new UserSessionNotesHolder(userSession.getNotes());
            }, UserSessionNotesHolder.class);

            // Check impersonation details
            final Map<String, String> notes = notesHolder.getNotes();
            assertThat(notes.get(ImpersonationSessionNote.IMPERSONATOR_ID.toString()), notNullValue());
            assertThat(notes.get(ImpersonationSessionNote.IMPERSONATOR_USERNAME.toString()), is(admin));

            Set<Cookie> cookies = extractIdentityCookies(cookieStore);

            assertThat(cookies, notNullValue());
            assertThat(cookies, not(empty()));

            return cookies;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void testForbiddenImpersonation(String admin, String adminRealm) {
        try (Keycloak client = createAdminClient(adminRealm, establishClientId(adminRealm), admin)) {
            client.realms().realm(managedRealm.getName()).users().get(managedUser.getId()).impersonate();
            Assertions.fail("Expected ClientErrorException wasn't thrown.");
        } catch (ClientErrorException e) {
            assertThat(e.getMessage(), containsString("403 Forbidden"));
        }
    }

    private void testBadRequestImpersonation(String admin, String adminRealm, String impersonatedId,
            String impersonatedRealm, String errorExpected) {
        try (Keycloak client = createAdminClient(adminRealm, establishClientId(adminRealm), admin)) {
            client.realms().realm(impersonatedRealm).users().get(impersonatedId).impersonate();
            Assertions.fail("Expected ClientErrorException wasn't thrown.");
        } catch (ClientErrorException e) {
            assertThat(e.getResponse().getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
            ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
            assertThat(error.getErrorMessage(), is(errorExpected));
        }
    }

    private String impersonateAndReturnRedirect(Keycloak adminClient) {
        return impersonateAndReturnRedirect(adminClient, managedUser.getId());
    }

    private String impersonateAndReturnRedirect(Keycloak adminClient, String userId) {
        Map<String, Object> response = adminClient.realm(managedRealm.getName()).users().get(userId).impersonate();

        Assertions.assertNotNull(response);
        String redirect = (String) response.get("redirect");
        Assertions.assertNotNull(redirect);

        return redirect;
    }

    private String establishClientId(String realm) {
        return realm.equals("master") ? Constants.ADMIN_CLI_CLIENT_ID : "myclient";
    }

    private Keycloak createAdminClient(String realm, String clientId, String username) {
        String password = username.equals("admin") ? "admin" : "password";

        // Ensure the client used to call the Admin REST API carries the kc-admin-api scope so it passes the
        // audience check. The assignment is idempotent.
        AdminApiUtil.addAdminApiClientScope((realm.equals(masterRealm.getName()) ? masterRealm : managedRealm).admin(), clientId);

        return clientFactory.create()
                .realm(realm)
                .username(username)
                .password(password)
                .clientId(clientId)
                .grantType(OAuth2Constants.PASSWORD).build();
    }

    private Keycloak login(String username, String realm) {
        String clientId = establishClientId(realm);
        Keycloak client = createAdminClient(realm, clientId, username);

        client.tokenManager().grantToken();
        // only poll for LOGIN event if realm is not master
        // - since for master testing event listener is not installed
        if (!realm.equals("master")) {
            EventRepresentation e = events.poll();
            EventAssertion.assertSuccess(e).type(EventType.LOGIN).clientId(e.getClientId());
        }
        return client;
    }


    // Return the SSO cookie from the impersonated session
    private Set<Cookie> testSuccessfulServiceAccountImpersonation(UserRepresentation serviceAccount, String serviceAccountRealm) {
        // Login adminClient
        try (Keycloak client = loginServiceAccount(serviceAccount, serviceAccountRealm)) {
            // Impersonate test-user with service account
            return impersonateServiceAccount(client);
        }
    }

    private Keycloak loginServiceAccount(UserRepresentation serviceAccount, String serviceAccountRealm) {
        Keycloak client = createServiceAccountClient(serviceAccountRealm, serviceAccount);
        // get token
        client.tokenManager().getAccessToken();
        return client;
    }

    private Keycloak createServiceAccountClient(String serviceAccountRealm, UserRepresentation serviceAccount) {
        AdminApiUtil.addAdminApiClientScope((serviceAccountRealm.equals(masterRealm.getName()) ? masterRealm : managedRealm).admin(), serviceAccount.getServiceAccountClientId());
        return clientFactory.create().realm(serviceAccountRealm).clientId(serviceAccount.getServiceAccountClientId()).clientSecret("password").grantType(OAuth2Constants.CLIENT_CREDENTIALS).build();
    }

    private Set<Cookie> impersonateServiceAccount(Keycloak adminClient) {
        BasicCookieStore cookieStore = new BasicCookieStore();
        try (CloseableHttpClient httpClient = HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build()) {
            Map<String, Object> response = adminClient.realm("test").users().get(managedUser.getId()).impersonate();

            Assertions.assertNotNull(response);
            String redirect = (String) response.get("redirect");
            Assertions.assertNotNull(redirect);

            HttpUriRequest req = RequestBuilder.get()
                    .setUri(redirect)
                    .build();
            HttpResponse res = httpClient.execute(req);

            Set<Cookie> cookies = extractIdentityCookies(cookieStore);

            assertThat(cookies, notNullValue());
            assertThat(cookies, not(empty()));

            return cookies;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static class UserSessionNotesHolder {
        private Map<String, String> notes = new HashMap<>();

        public UserSessionNotesHolder() {
        }

        public UserSessionNotesHolder(final Map<String, String> notes) {
            this.notes = notes;
        }

        public void setNotes(final Map<String, String> notes) {
            this.notes = notes;
        }

        public Map<String, String> getNotes() {
            return notes;
        }
    }

    public static class ImpersonationTestServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder server) {
            server.features(Profile.Feature.IMPERSONATION);
            return server;
        }
    }

    private static class ImpersonationTestRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder config) {
            config.clients(ClientBuilder.create("myclient").clientId("myclient")
                    .publicClient(true).directAccessGrantsEnabled(true));

            config.users(UserBuilder.create("realm-admin")
                    .password("password").name("My", "Test Admin")
                    .email("my-test-admin@email.org").emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.REALM_ADMIN));
            config.users(UserBuilder.create("impersonator")
                    .password("password").name("My", "Test Impersonator")
                    .email("my-test-impersonator@email.org").emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.IMPERSONATION)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.VIEW_USERS));
            config.users(UserBuilder.create("bad-impersonator")
                    .password("password").name("My", "Test Bad Impersonator")
                    .email("my-test-bad-impersonator@email.org").emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.MANAGE_USERS));

            return config;
        }
    }

    private static class TestUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            user.username("test-user");
            user.password("password");
            user.name("My", "Test");
            user.email("test@email.org");
            user.emailVerified(true);

            return user;
        }
    }
}
