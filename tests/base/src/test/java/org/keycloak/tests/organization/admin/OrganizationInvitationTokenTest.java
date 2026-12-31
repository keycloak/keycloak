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
package org.keycloak.tests.organization.admin;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.authentication.actiontoken.inviteorg.InviteOrgActionToken;
import org.keycloak.common.util.Time;
import org.keycloak.common.util.UriUtils;
import org.keycloak.organization.utils.Organizations;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationInvitationRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.ErrorPage;
import org.keycloak.testframework.ui.page.InfoPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUpdateProfilePage;
import org.keycloak.testframework.ui.page.RegisterPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriverException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class OrganizationInvitationTokenTest extends AbstractOrganizationTest {

    private static final String INVITEE_EMAIL = "invited@example.org";

    @InjectMailServer
    MailServer mailServer;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    InfoPage infoPage;

    @InjectPage
    ErrorPage errorPage;

    @InjectPage
    RegisterPage registerPage;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginUpdateProfilePage updateProfilePage;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectRealm(ref = "provider", config = ProviderRealmConf.class)
    ManagedRealm providerRealm;

    @Test
    public void testInvitationIsConsumedOnlyAfterConfirmation() throws IOException {
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        realm.addUser(UserBuilder.create().username("invitee").email(INVITEE_EMAIL)
                .name("Invited", "User").password("password").emailVerified(true));
        String userId = getUserRepresentation(INVITEE_EMAIL).getId();
        organization.members().inviteExistingUser(userId).close();

        String link = getInvitationLink(mailServer);
        driver.open(link);
        infoPage.assertCurrent();
        assertEquals(0L, organization.members().count());
        assertEquals(1, organization.invitations().list().size());

        driver.findElement(By.cssSelector("a[href*='login-actions/action-token']")).click();
        assertEquals(1L, organization.members().count());
        assertTrue(organization.invitations().list().isEmpty());
        assertInvitationConsumed(link);

        driver.open(link);
        errorPage.assertCurrent();
        assertEquals(1L, organization.members().count());
    }

    @Test
    public void testRegistrationConsumesInvitation() throws IOException {
        OrganizationResource organization = inviteNewUser();
        String link = getInvitationLink(mailServer);
        driver.open(link);
        registerPage.assertCurrent();
        registerPage.register("Invited", "User", INVITEE_EMAIL, "invitee", "password");

        awaitMemberCount(organization, 1L);
        assertTrue(organization.invitations().list().isEmpty());
        assertInvitationConsumed(link);
    }

    @Test
    public void testRegistrationLinkCarriesRedirectUriForClientWithMultipleRedirectUris() throws IOException {
        realm.updateWithCleanup(r -> r.registrationAllowed(true));
        realm.cleanup().add(r -> r.users().searchByEmail(INVITEE_EMAIL, true)
                .forEach(user -> r.users().get(user.getId()).remove()));
        String clientId = "multi-redirect-app";
        try (Response response = realm.admin().clients().create(ClientBuilder.create(clientId)
                .name(clientId)
                .secret("secret")
                .baseUrl("http://localhost:8080/app-one")
                .redirectUris("http://localhost:8080/app-one/*", "http://localhost:8080/app-two/*")
                .build())) {
            String id = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.clients().get(id).remove());
        }
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        organization.members().inviteUser(INVITEE_EMAIL, "Invited", "User", clientId).close();

        String link = getInvitationLink(mailServer);
        var parameters = UriUtils.parseQueryParameters(URI.create(link).getRawQuery(), true);
        assertEquals(clientId, parameters.getFirst("client_id"));
        assertEquals("http://localhost:8080/app-one", parameters.getFirst("redirect_uri"));

        // Without an explicit redirect_uri the registration endpoint rejects the link with "Invalid parameter: redirect_uri"
        driver.open(link);
        registerPage.assertCurrent();
    }

    @Test
    public void testRegistrationLinkOmitsRedirectUriWhenClientBaseUrlIsNotARegisteredRedirectUri() throws IOException {
        realm.updateWithCleanup(r -> r.registrationAllowed(true));
        realm.cleanup().add(r -> r.users().searchByEmail(INVITEE_EMAIL, true)
                .forEach(user -> r.users().get(user.getId()).remove()));
        String clientId = "home-url-app";
        try (Response response = realm.admin().clients().create(ClientBuilder.create(clientId)
                .name(clientId)
                .secret("secret")
                .baseUrl("http://localhost:8080/home")
                .redirectUris("http://localhost:8080/callback/*")
                .build())) {
            String id = ApiUtil.getCreatedId(response);
            realm.cleanup().add(r -> r.clients().get(id).remove());
        }
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        organization.members().inviteUser(INVITEE_EMAIL, "Invited", "User", clientId).close();

        String link = getInvitationLink(mailServer);
        var parameters = UriUtils.parseQueryParameters(URI.create(link).getRawQuery(), true);
        assertEquals(clientId, parameters.getFirst("client_id"));
        // The client base URL is not a registered redirect URI, so it must not be appended; the registration endpoint
        // then falls back to the client's single redirect URI, so the link still resolves to the registration page.
        assertNull(parameters.getFirst("redirect_uri"));

        driver.open(link);
        registerPage.assertCurrent();
    }

    @Test
    public void testUsedInvitationRollsBackRegistration() throws IOException {
        OrganizationResource organization = inviteNewUser();
        String link = getInvitationLink(mailServer);
        driver.open(link);
        registerPage.assertCurrent();
        String tokenString = getInvitationToken(link);

        // Simulate another acceptance while this browser is still on the registration form.
        runOnServer.run(session -> {
            InviteOrgActionToken token = Organizations.parseInvitationToken(session, tokenString);
            assertTrue(session.revokedTokens().put(token.serializeKey(), token.getExp() - Time.currentTimeSeconds() + 1));
        });

        registerPage.register("Invited", "User", INVITEE_EMAIL, "invitee", "password");
        errorPage.assertCurrent();
        assertThat(errorPage.getError(), containsString("The link you clicked is no longer valid"));
        assertTrue(realm.admin().users().searchByEmail(INVITEE_EMAIL, true).isEmpty());
        assertEquals(0L, organization.members().count());
    }

    @Test
    public void testBrokerConsumesInvitation() throws IOException {
        providerRealm.addUser(UserBuilder.create().username("broker-invitee").email(INVITEE_EMAIL)
                .name("Invited", "User").password("password").emailVerified(true));
        IdentityProviderRepresentation broker = createRealOrgBroker("invitation-broker", providerRealm);
        broker.setHideOnLogin(false);
        realm.admin().identityProviders().create(broker).close();
        realm.cleanup().add(r -> r.identityProviders().get(broker.getAlias()).remove());
        OrganizationResource organization = inviteNewUser();

        String link = getInvitationLink(mailServer);
        driver.open(link);
        registerPage.assertCurrent();
        registerPage.clickBackToLogin();
        loginPage.clickSocial(broker.getAlias());
        loginPage.fillLogin("broker-invitee", "password");
        loginPage.submit();

        // The browser may still be navigating, and the page id lookup fails while the document is replaced
        driver.waiting().until(d -> organization.members().count() == 1 || isOnUpdateProfilePage());
        if (isOnUpdateProfilePage()) {
            updateProfilePage.update("Invited", "User", INVITEE_EMAIL);
        }

        awaitMemberCount(organization, 1L);
        assertTrue(organization.invitations().list().isEmpty());
        assertEquals(MembershipType.UNMANAGED, organization.members().list(-1, -1).get(0).getMembershipType());
        assertInvitationConsumed(link);
    }

    @Test
    public void testReinviteAfterInvitationExpired() throws IOException {
        OrganizationResource organization = inviteNewUser();
        String firstLink = getInvitationLink(mailServer);
        var invitations = organization.invitations().list();
        assertEquals(1, invitations.size());
        String expiredInvitationId = invitations.get(0).getId();
        assertEquals(OrganizationInvitationRepresentation.Status.PENDING, invitations.get(0).getStatus());

        // The framework resets the time offset after the test
        timeOffSet.set(Duration.ofDays(2));

        invitations = organization.invitations().list();
        assertEquals(1, invitations.size());
        assertEquals(expiredInvitationId, invitations.get(0).getId());
        assertEquals(OrganizationInvitationRepresentation.Status.EXPIRED, invitations.get(0).getStatus());

        // The expired invitation is replaced by a new one for the same email. This used to fail
        // with a duplicate resource error because the delete of the expired invitation was not
        // flushed before the new invitation was inserted in the same transaction.
        try (Response response = organization.members().inviteUser(INVITEE_EMAIL, "Invited", "User")) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        invitations = organization.invitations().list();
        assertEquals(1, invitations.size());
        assertNotEquals(expiredInvitationId, invitations.get(0).getId());
        assertEquals(INVITEE_EMAIL, invitations.get(0).getEmail());
        assertEquals(OrganizationInvitationRepresentation.Status.PENDING, invitations.get(0).getStatus());

        assertTrue(mailServer.waitForIncomingEmail(10_000, 2), "second invitation email not received");
        String secondLink = getInvitationLink(mailServer);
        assertNotEquals(firstLink, secondLink);

        // Complete the registration with the second link: the invitation's existence is only
        // checked when the registration form is submitted, so loading the page is not enough
        driver.open(secondLink);
        registerPage.assertCurrent();
        registerPage.register("Invited", "User", INVITEE_EMAIL, "invitee", "password");

        awaitMemberCount(organization, 1L);
        assertTrue(organization.invitations().list().isEmpty());
        assertInvitationConsumed(secondLink);
    }

    private boolean isOnUpdateProfilePage() {
        try {
            return updateProfilePage.getExpectedPageId().equals(driver.page().getCurrentPageId());
        } catch (WebDriverException e) {
            return false;
        }
    }

    // The submit returns before the server has processed the request, so wait for the membership instead of reading it once
    private void awaitMemberCount(OrganizationResource organization, long expected) {
        try {
            driver.waiting().until(d -> organization.members().count() == expected);
        } catch (TimeoutException e) {
            assertEquals(expected, organization.members().count());
        }
    }

    private void assertInvitationConsumed(String link) {
        String tokenString = getInvitationToken(link);
        runOnServer.run(session -> {
            InviteOrgActionToken token = Organizations.parseInvitationToken(session, tokenString);
            assertTrue(session.revokedTokens().contains(token.serializeKey()), "Accepted invitation token must be consumed");
        });
    }

    private static String getInvitationToken(String link) {
        var parameters = UriUtils.parseQueryParameters(URI.create(link).getRawQuery(), false);
        String token = parameters.getFirstOrDefault("token", parameters.getFirst("key"));

        assertNotNull(token, "Invitation URL must contain its token");
        return token;
    }

    private OrganizationResource inviteNewUser() {
        realm.updateWithCleanup(r -> r.registrationAllowed(true));
        realm.cleanup().add(r -> r.users().searchByEmail(INVITEE_EMAIL, true)
                .forEach(user -> r.users().get(user.getId()).remove()));
        OrganizationResource organization = realm.admin().organizations().get(createOrganization().getId());
        organization.members().inviteUser(INVITEE_EMAIL, "Invited", "User").close();
        return organization;
    }

}
