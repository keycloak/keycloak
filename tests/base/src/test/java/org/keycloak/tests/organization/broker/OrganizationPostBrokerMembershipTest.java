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

package org.keycloak.tests.organization.broker;

import java.util.List;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.authentication.authenticators.broker.IdpEmailVerificationAuthenticatorFactory;
import org.keycloak.cookie.CookieType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.IdentityProviderMapperSyncMode;
import org.keycloak.models.IdentityProviderSyncMode;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.IdpConfirmLinkPage;
import org.keycloak.testframework.ui.page.IdpLinkEmailPage;
import org.keycloak.testframework.ui.page.InfoPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUpdateProfilePage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.page.ProceedPage;
import org.keycloak.testframework.ui.page.VerifyEmailPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.tests.utils.MailUtils;

import org.junit.jupiter.api.Test;

import static org.keycloak.tests.organization.admin.AbstractOrganizationTest.addHardcodedOrganizationGroupMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests for V4 post-broker membership: domain-gated auto-membership with per-association config.
 *
 * Verifies {@code IdpAddOrganizationMemberAuthenticator} iterates all orgs linked to the
 * authenticating IdP, applies auto-membership (AM) and domain-gate checks, and uses the
 * per-link membership type (MT) configuration.
 *
 * Scenario numbering references discussion #49091.
 */
@KeycloakIntegrationTest
public class OrganizationPostBrokerMembershipTest {

    private static final String IDP_ALIAS = "shared-idp";
    private static final String CLIENT_ID = "broker-app";
    private static final String CLIENT_SECRET = "broker-secret";

    @InjectRealm(ref = "provider", config = AbstractOrganizationTest.ProviderRealmConf.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm providerRealm;

    @InjectRealm(ref = "consumer", config = AbstractOrganizationTest.OrganizationRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm consumerRealm;

    @InjectOAuthClient(ref = "consumer", realmRef = "consumer")
    OAuthClient oAuth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectPage
    LoginUpdateProfilePage updateProfilePage;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectMailServer
    MailServer mail;

    @InjectPage
    VerifyEmailPage verifyEmailPage;

    @InjectPage
    ProceedPage proceedPage;

    @InjectPage
    InfoPage infoPage;

    @InjectPage
    IdpConfirmLinkPage confirmLinkPage;

    @InjectPage
    IdpLinkEmailPage linkEmailPage;

    @Test
    public void testForceSyncPreservesEmailVerifiedInAnotherBrowser() throws Exception {
        OrganizationRepresentation org = setupUnverifiedEmailBroker();
        UserRepresentation user = startForceSyncEmailVerification();

        verifyEmailInAnotherBrowser();
        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertIsNotMember(user.getId(), org.getId());

        retryBrokerLoginAndLinkAccount(user);

        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertTrue(oAuth.parseLoginResponse().isSuccess());
        assertIsMemberWithType(user.getId(), org.getId(), MembershipType.MANAGED);
        assertEquals(2, mail.getReceivedMessages().length, "Retry must not send another verification email");
    }

    @Test
    public void testForceSyncPreservesEmailVerifiedAfterAuthenticationSessionRemoval() throws Exception {
        OrganizationRepresentation org = setupUnverifiedEmailBroker();
        UserRepresentation user = startForceSyncEmailVerification();

        String cookie = driver.driver().manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName()).getValue();
        String realmId = consumerRealm.getId();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealm(realmId);
            session.getContext().setRealm(realm);
            String rootId = new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(cookie);
            RootAuthenticationSessionModel root = session.authenticationSessions().getRootAuthenticationSession(realm, rootId);
            assertNotNull(root);
            session.authenticationSessions().removeRootAuthenticationSession(realm, root);
        });

        verifyEmailInAnotherBrowser();
        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertIsNotMember(user.getId(), org.getId());

        retryBrokerLoginAndLinkAccount(user);

        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertTrue(oAuth.parseLoginResponse().isSuccess());
        assertIsMemberWithType(user.getId(), org.getId(), MembershipType.MANAGED);
        assertEquals(2, mail.getReceivedMessages().length, "Retry must not send another verification email");
    }

    @Test
    public void testForceSyncRequiresVerificationWhenEmailChangesOnRetry() throws Exception {
        OrganizationRepresentation org = setupUnverifiedEmailBroker();
        UserRepresentation user = startForceSyncEmailVerification();

        verifyEmailInAnotherBrowser();
        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertIsNotMember(user.getId(), org.getId());

        String changedEmail = "changed@acme.com";
        UserRepresentation providerUser = providerRealm.admin().users().searchByUsername(user.getUsername(), true).get(0);
        providerUser.setEmail(changedEmail);
        providerRealm.admin().users().get(providerUser.getId()).update(providerUser);

        retryBrokerLoginAndLinkAccount(user);

        verifyEmailPage.assertCurrent();
        assertFalse(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertIsNotMember(user.getId(), org.getId());
        assertTrue(mail.waitForIncomingEmail(3));
        var message = mail.getLastReceivedMessage();
        assertEquals(changedEmail, MailUtils.getRecipient(message));
        driver.open(MailUtils.getPasswordResetEmailLink(message));

        UserRepresentation verifiedUser = consumerRealm.admin().users().get(user.getId()).toRepresentation();
        assertEquals(changedEmail, verifiedUser.getEmail());
        assertTrue(verifiedUser.isEmailVerified());
        assertTrue(oAuth.parseLoginResponse().isSuccess());
        assertIsMemberWithType(user.getId(), org.getId(), MembershipType.MANAGED);
    }

    @Test
    public void testForceSyncDoesNotSetEmailToUsernameOfAnotherUserWhenLinkingAccount() {
        setupBroker(IDP_ALIAS);
        consumerRealm.updateIdentityProvider(IDP_ALIAS, idp -> idp.getConfig().put("syncMode", IdentityProviderSyncMode.FORCE.name()));
        OrganizationRepresentation org = createOrg("org-a", "acme.com");
        linkIdpToOrg(org.getId(), IDP_ALIAS, true, MembershipType.MANAGED.name());
        requirePasswordToLinkAccount();
        createProviderUser("alice", "bob@acme.com", "password");
        consumerRealm.addUser(UserBuilder.create("bob@acme.com").email("bob@other.com"));
        consumerRealm.addUser(UserBuilder.create("alice").email("alice@acme.com").emailVerified(true).password("password"));

        oAuth.openLoginForm();
        driver.driver().navigate().to(driver.getCurrentUrl() + "&kc_idp_hint=" + IDP_ALIAS);
        loginPage.assertCurrent();
        loginPage.fillLogin("alice", "password");
        loginPage.submit();
        confirmLinkPage.assertCurrent();
        confirmLinkPage.clickLinkAccount();
        loginPage.fillLogin("alice", "password");
        loginPage.submit();

        UserRepresentation linkedUser = consumerRealm.admin().users().searchByUsername("alice", true).get(0);
        assertEquals("alice@acme.com", linkedUser.getEmail());
        assertTrue(oAuth.parseLoginResponse().isSuccess());
        assertIsMemberWithType(linkedUser.getId(), org.getId(), MembershipType.MANAGED);
    }

    @Test
    public void testDomainMembershipRequiresVerificationWithRealmVerifyEmailDisabled() throws Exception {
        OrganizationRepresentation org = setupUnverifiedEmailBroker();

        assertFalse(consumerRealm.admin().toRepresentation().isVerifyEmail());
        assertRequiresEmailVerification(org);
    }

    @Test
    public void testTrustEmailDoesNotOverrideExplicitlyUnverifiedEmail() throws Exception {
        OrganizationRepresentation org = setupUnverifiedEmailBroker();
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(IDP_ALIAS).toRepresentation();
        idp.setTrustEmail(true);
        consumerRealm.admin().identityProviders().get(IDP_ALIAS).update(idp);

        assertRequiresEmailVerification(org);
    }

    @Test
    public void testEmailChangedDuringReviewRequiresVerification() throws Exception {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        UserRepresentation providerUser = providerRealm.admin().users().searchByUsername("alice", true).get(0);
        providerUser.setLastName("");
        providerRealm.admin().users().get(providerUser.getId()).update(providerUser);

        OrganizationRepresentation org = createOrg("org-a", "acme.com");
        linkIdpToOrg(org.getId(), IDP_ALIAS, true, "MANAGED");
        setDomainRouting(org.getId(), "acme.com", IDP_ALIAS);

        oAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("alice@acme.com");
        loginUsernamePage.submit();
        loginPage.fillLogin("alice", "password");
        loginPage.submit();
        updateProfilePage.prepareUpdate().email("CHANGED@ACME.COM").firstName("Alice").lastName("User").submit();

        UserRepresentation user = consumerRealm.admin().users().searchByEmail("changed@acme.com", true).get(0);
        assertFalse(user.isEmailVerified());
        assertIsNotMember(user.getId(), org.getId());
        verifyEmailPage.assertCurrent();

        mail.waitForIncomingEmail(1);
        assertEquals("changed@acme.com", MailUtils.getRecipient(mail.getLastReceivedMessage()));
        driver.open(MailUtils.getPasswordResetEmailLink(mail.getLastReceivedMessage()));

        assertTrue(consumerRealm.admin().users().get(user.getId()).toRepresentation().isEmailVerified());
        assertIsMemberWithType(user.getId(), org.getId(), MembershipType.MANAGED);
        assertTrue(oAuth.parseLoginResponse().isSuccess());
    }

    // ==================== Group 1: SP-Initiated — New User ====================

    /**
     * Scenario 1.1: Single IdP linked to single org with matching domain.
     * AM=true, MT=MANAGED. User's email matches the org domain.
     */
    @Test
    public void testSingleOrgDomainMatchAutoAdded() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");
        setDomainRouting(orgA.getId(), "acme.com", IDP_ALIAS);

        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
    }

    /**
     * Scenario 1.5: Same org with two domains routed to different IdPs, each with a different MT.
     * acme.com → idp-x (MT=MANAGED), partner.com → idp-y (MT=UNMANAGED).
     */
    @Test
    public void testDifferentIdpsSameOrgDifferentMembershipTypes() {
        String idpX = "idp-x";
        String idpY = "idp-y";
        setupBroker(idpX);
        setupBroker(idpY);
        createProviderUser("alice", "alice@acme.com", "password");
        createProviderUser("bob", "bob@partner.com", "password");

        OrganizationRepresentation orgA = createOrg("org-a", "acme.com", "partner.com");
        linkIdpToOrg(orgA.getId(), idpX, true, "MANAGED");
        linkIdpToOrg(orgA.getId(), idpY, true, "UNMANAGED");
        setDomainRouting(orgA.getId(), "acme.com", idpX);
        setDomainRouting(orgA.getId(), "partner.com", idpY);

        String aliceId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");
        assertIsMemberWithType(aliceId, orgA.getId(), MembershipType.MANAGED);

        logoutConsumerUser(aliceId);

        String bobId = loginViaBrokerAndGetUserId("bob@partner.com", "bob", "password");
        assertIsMemberWithType(bobId, orgA.getId(), MembershipType.UNMANAGED);
    }

    /**
     * Scenario 1.9: Same IdP linked to two orgs with different domains.
     * Domain gate blocks cross-org membership.
     */
    @Test
    public void testDomainGateBlocksCrossOrgMembership() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b", "globex.com");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, true, "UNMANAGED");
        setDomainRouting(orgA.getId(), "acme.com", IDP_ALIAS);

        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
        assertIsNotMember(userId, orgB.getId());
    }

    // ==================== Group 2: SP-Initiated — Existing User ====================

    /**
     * Scenario 2.2 (simplified): Same IdP linked to two orgs.
     * Org-A has AM=true, Org-B has AM=false (domain-less so gate would pass).
     * AM=false prevents auto-membership regardless of domain gate.
     */
    @Test
    public void testAutoMembershipFalseSkipsOrg() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "UNMANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, false, "UNMANAGED");
        setDomainRouting(orgA.getId(), "acme.com", IDP_ALIAS);

        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.UNMANAGED);
        assertIsNotMember(userId, orgB.getId());
    }

    /**
     * Scenario 2.3: Existing MANAGED member re-authenticates via shared IdP.
     * Post-broker: Org-A already member → skip. Org-B domain gate blocks → skip.
     * Same domain gate logic as 1.9, but with a pre-existing MANAGED member.
     */
    @Test
    public void testExistingManagedMemberNotAddedToCrossOrg() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b", "globex.com");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, true, "UNMANAGED");
        setDomainRouting(orgA.getId(), "acme.com", IDP_ALIAS);

        // first login — Alice becomes MANAGED in Org-A
        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");
        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
        assertIsNotMember(userId, orgB.getId());

        logoutConsumerUser(userId);

        // second login — re-authenticate via same IdP
        oAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("alice@acme.com");
        loginUsernamePage.submit();
        loginPage.fillLogin("alice", "password");
        loginPage.submit();

        // still MANAGED in Org-A, still not in Org-B
        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
        assertIsNotMember(userId, orgB.getId());
    }

    /**
     * Scenario 2.4: Membership type NOT upgraded when user is already a member.
     * addManagedMember returns false if user is already in the org group — no MT upgrade.
     * Tested via RunOnServer because the org first-broker-login flow uses idp-confirm-link
     * (not auto-link), making browser-based existing-user tests impractical.
     */
    @Test
    public void testMembershipTypeNotUpgradedOnReLogin() {
        setupBroker(IDP_ALIAS);
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");

        UserRepresentation userRep = new UserRepresentation();
        userRep.setEmail("invited@acme.com");
        userRep.setUsername("invited@acme.com");
        userRep.setEnabled(true);
        userRep.setEmailVerified(true);
        String userId;
        try (Response response = consumerRealm.admin().users().create(userRep)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            userId = ApiUtil.getCreatedId(response);
        }
        String finalUserId = userId;
        consumerRealm.cleanup().add(r -> {
            try { r.users().get(finalUserId).remove(); } catch (Exception ignored) {}
        });

        try (Response response = consumerRealm.admin().organizations().get(orgA.getId())
                .members().addMember(userId)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        assertIsMemberWithType(userId, orgA.getId(), MembershipType.UNMANAGED);

        String orgId = orgA.getId();
        String realmName = consumerRealm.getName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realm);
            OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
            org.keycloak.models.OrganizationModel org = provider.getById(orgId);
            UserModel user = session.users().getUserById(realm, finalUserId);

            boolean added = provider.addManagedMember(org, user);
            assertFalse(added, "addManagedMember should return false for existing member");
            assertFalse(provider.isManagedMember(org, user), "Member should still be UNMANAGED");
        });
    }

    // ==================== Group 3: IdP-Initiated (via kc_idp_hint) ====================

    /**
     * Scenario 3.1: IdP-initiated login with a single org linked to the IdP.
     * configureOrganization step 3 (single-org fallback) resolves the org.
     */
    @Test
    public void testIdpInitiatedSingleOrgFallback() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "UNMANAGED");

        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, "alice", "password", "alice@acme.com");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.UNMANAGED);
    }

    /**
     * Scenario 3.2: IdP-initiated login with shared IdP. Email domain disambiguates.
     * configureOrganization step 2 resolves via email domain; domain gate blocks cross-org.
     */
    @Test
    public void testIdpInitiatedSharedIdpDomainDisambiguates() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b", "globex.com");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, true, "UNMANAGED");

        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, "alice", "password", "alice@acme.com");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
        assertIsNotMember(userId, orgB.getId());
    }

    /**
     * Scenario 3.4: IdP-initiated login where user's email domain is not owned by any org.
     * configureOrganization finds no match → no context.
     * Authenticator iterates all orgs, domain gate blocks all → no membership.
     */
    @Test
    public void testIdpInitiatedUnownedDomainNoMembership() {
        setupBroker(IDP_ALIAS);
        createProviderUser("charlie", "charlie@unknown.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b", "globex.com");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "UNMANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, true, "UNMANAGED");

        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, "charlie", "password", "charlie@unknown.com");

        assertIsNotMember(userId, orgA.getId());
        assertIsNotMember(userId, orgB.getId());
    }

    // ==================== Group 7: Edge Cases ====================

    /**
     * Scenario 7.1: Same IdP linked to two orgs with different membership types.
     * Org-A: domain match, MT=MANAGED. Org-B: domain-less, MT=UNMANAGED.
     * SP-initiated via Org-A's domain → resolved-org gate limits membership to Org-A only.
     * Org-B is skipped despite AM=true and no domain gate, because it is not the resolved org.
     */
    @Test
    public void testDifferentMembershipTypesAcrossOrgs() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        OrganizationRepresentation orgB = createOrg("org-b");

        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");
        linkIdpToOrg(orgB.getId(), IDP_ALIAS, true, "UNMANAGED");
        setDomainRouting(orgA.getId(), "acme.com", IDP_ALIAS);

        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
        assertIsNotMember(userId, orgB.getId());
    }

    /**
     * Scenario 7.6a: SP-initiated via a domain-owning org. Domain-less org with AM=true
     * is NOT auto-joined because the resolved-org gate limits processing to the resolved org.
     */
    @Test
    public void testDomainlessOrgSkippedWhenResolvedOrgDiffers() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgRouting = createOrg("org-routing", "acme.com");
        OrganizationRepresentation orgDomainless = createOrg("org-domainless");

        linkIdpToOrg(orgRouting.getId(), IDP_ALIAS, true, "UNMANAGED");
        linkIdpToOrg(orgDomainless.getId(), IDP_ALIAS, true, "UNMANAGED");
        setDomainRouting(orgRouting.getId(), "acme.com", IDP_ALIAS);

        String userId = loginViaBrokerAndGetUserId("alice@acme.com", "alice", "password");

        assertIsMemberWithType(userId, orgRouting.getId(), MembershipType.UNMANAGED);
        assertIsNotMember(userId, orgDomainless.getId());
    }

    /**
     * Scenario 7.6b: IdP-initiated login (kc_idp_hint), no org resolved.
     * Domain-less org with AM=true auto-adds because resolved-org gate is open (null).
     */
    @Test
    public void testDomainlessOrgAutoAddsOnIdpInitiated() {
        setupBroker(IDP_ALIAS);
        createProviderUser("charlie", "charlie@unknown.com", "password");
        OrganizationRepresentation orgDomainless = createOrg("org-domainless");

        linkIdpToOrg(orgDomainless.getId(), IDP_ALIAS, true, "UNMANAGED");

        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, "charlie", "password", "charlie@unknown.com");

        assertIsMemberWithType(userId, orgDomainless.getId(), MembershipType.UNMANAGED);
    }

    // ==================== Domain without IdP routing ====================

    /**
     * Domain exists in the org but has no linked IdP (IDP_ID=null). The IdP IS linked to the
     * org with AM=true. User enters an email matching the domain, manually selects the IdP,
     * and authenticates. The domain gate should still pass (it checks domain ownership, not
     * domain-to-IdP routing), so the user should become an org member.
     */
    @Test
    public void testDomainWithoutIdpRoutingStillGrantsMembership() {
        setupBroker(IDP_ALIAS);
        createProviderUser("alice", "alice@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "UNMANAGED");
        // deliberately NOT calling setDomainRouting — domain.identityProviderAlias stays null

        String userId = loginViaBrokerManualSelection("alice@acme.com", IDP_ALIAS, "alice", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.UNMANAGED);
    }

    /**
     * Same setup as above but with MT=MANAGED. Verifies the membership type from the
     * per-association link is respected even when the domain has no IdP routing.
     */
    @Test
    public void testDomainWithoutIdpRoutingManagedMembership() {
        setupBroker(IDP_ALIAS);
        createProviderUser("bob", "bob@acme.com", "password");
        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "MANAGED");

        String userId = loginViaBrokerManualSelection("bob@acme.com", IDP_ALIAS, "bob", "password");

        assertIsMemberWithType(userId, orgA.getId(), MembershipType.MANAGED);
    }

    /**
     * Domain has no IdP routing. User manually selects the IdP but changes their email on the
     * update profile page to a domain NOT owned by the org. Since the domain has no IdP link,
     * the OrganizationMemberValidator does not enforce email restrictions. The domain gate in
     * IdpAddOrganizationMemberAuthenticator should then FAIL (email doesn't match org domain),
     * so the user should NOT become a member.
     */
    @Test
    public void testDomainWithoutIdpRoutingEmailChangedNoMembership() {
        setupBroker(IDP_ALIAS);
        // create provider user without last name so the first-broker-login flow
        // shows the update profile page (idp-review-profile is in "missing" mode)
        UserRepresentation carol = UserBuilder.create()
                .username("carol")
                .password("password")
                .email("carol@acme.com")
                .emailVerified(true)
                .firstName("Carol")
                .enabled(true)
                .build();
        try (Response response = providerRealm.admin().users().create(carol)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            String carolId = ApiUtil.getCreatedId(response);
            providerRealm.cleanup().add(r -> {
                try { r.users().get(carolId).remove(); } catch (Exception ignored) {}
            });
        }

        OrganizationRepresentation orgA = createOrg("org-a", "acme.com");
        linkIdpToOrg(orgA.getId(), IDP_ALIAS, true, "UNMANAGED");

        oAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly("carol@acme.com");
        loginUsernamePage.submit();

        assertTrue(loginUsernamePage.isSocialButtonPresent(IDP_ALIAS),
                "IdP button should be visible for manual selection");
        loginUsernamePage.clickSocial(IDP_ALIAS);

        loginPage.fillLogin("carol", "password");
        loginPage.submit();

        // on the update profile page, change email to a non-matching domain
        updateProfilePage.prepareUpdate()
                .email("carol@different.org")
                .firstName("Carol")
                .lastName("User")
                .submit();

        String email = "carol@different.org";
        List<UserRepresentation> users = consumerRealm.admin().users().searchByEmail(email, true);
        assertEquals(1, users.size(), "Federated user should be created in consumer realm");

        String userId = users.get(0).getId();
        consumerRealm.cleanup().add(r -> {
            try { r.users().get(userId).remove(); } catch (Exception ignored) {}
        });

        assertIsNotMember(userId, orgA.getId());
    }

    // ==================== Infrastructure helpers ====================

    private UserRepresentation startForceSyncEmailVerification() {
        consumerRealm.updateIdentityProvider(IDP_ALIAS, idp -> {
            idp.setTrustEmail(true);
            idp.getConfig().put("syncMode", IdentityProviderSyncMode.FORCE.name());
        });

        UserRepresentation providerUser = providerRealm.admin().users().searchByUsername("alice", true).get(0);
        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, providerUser.getUsername(), "password", providerUser.getEmail());
        verifyEmailPage.assertCurrent();
        return consumerRealm.admin().users().get(userId).toRepresentation();
    }

    private void requirePasswordToLinkAccount() {
        AuthenticationExecutionInfoRepresentation emailVerification = consumerRealm.admin().flows()
                .getExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW).stream()
                .filter(execution -> IdpEmailVerificationAuthenticatorFactory.PROVIDER_ID.equals(execution.getProviderId()))
                .findFirst().orElseThrow();
        emailVerification.setRequirement(AuthenticationExecutionModel.Requirement.DISABLED.name());
        consumerRealm.admin().flows().updateExecutions(DefaultAuthenticationFlows.FIRST_BROKER_LOGIN_FLOW, emailVerification);
    }

    private void verifyEmailInAnotherBrowser() throws Exception {
        assertTrue(mail.waitForIncomingEmail(1));
        String verificationLink = MailUtils.getPasswordResetEmailLink(mail.getLastReceivedMessage());

        // Open the verification link without the original browser's cookies.
        driver.cookies().deleteAll();
        driver.open(verificationLink);
        proceedPage.assertCurrent();
        proceedPage.clickProceedLink();
        infoPage.assertCurrent();
    }

    private void retryBrokerLoginAndLinkAccount(UserRepresentation user) throws Exception {
        driver.cookies().deleteAll();
        providerRealm.admin().logoutAll();
        loginViaBrokerWithIdpHint(IDP_ALIAS, user.getUsername(), "password", user.getEmail());
        confirmLinkPage.assertCurrent();
        confirmLinkPage.clickLinkAccount();
        linkEmailPage.assertCurrent();
        assertTrue(mail.waitForIncomingEmail(2));
        driver.open(MailUtils.getPasswordResetEmailLink(mail.getLastReceivedMessage()));
    }

    private OrganizationRepresentation setupUnverifiedEmailBroker() {
        setupBroker(IDP_ALIAS);
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(IDP_ALIAS).toRepresentation();
        idp.setTrustEmail(false);
        consumerRealm.admin().identityProviders().get(IDP_ALIAS).update(idp);
        createProviderUser("alice", "alice@acme.com", "password", false);
        OrganizationRepresentation org = createOrg("org-a", "acme.com");
        linkIdpToOrg(org.getId(), IDP_ALIAS, true, MembershipType.MANAGED.name());
        return org;
    }

    private void assertRequiresEmailVerification(OrganizationRepresentation org) throws Exception {
        String groupId = addHardcodedOrganizationGroupMapper(consumerRealm.admin().organizations().get(org.getId()),
                consumerRealm.admin().identityProviders().get(IDP_ALIAS), "employees", IdentityProviderMapperSyncMode.IMPORT);
        String userId = loginViaBrokerWithIdpHint(IDP_ALIAS, "alice", "password", "alice@acme.com");
        assertFalse(consumerRealm.admin().users().get(userId).toRepresentation().isEmailVerified());
        assertIsNotMember(userId, org.getId());
        assertTrue(consumerRealm.admin().users().get(userId).getFederatedIdentity().isEmpty());
        verifyEmailPage.assertCurrent();
        assertTrue(mail.waitForIncomingEmail(1));
        assertTrue(consumerRealm.admin().organizations().get(org.getId()).groups().group(groupId).getMembers(null, null, false).isEmpty());

        verifyEmailPage.clickResendEmail();
        verifyEmailPage.assertCurrent();
        assertIsNotMember(userId, org.getId());
        driver.open(MailUtils.getPasswordResetEmailLink(mail.getLastReceivedMessage()));

        assertTrue(consumerRealm.admin().users().get(userId).toRepresentation().isEmailVerified());
        assertIsMemberWithType(userId, org.getId(), MembershipType.MANAGED);
        assertEquals(List.of(userId), consumerRealm.admin().organizations().get(org.getId()).groups().group(groupId)
                .getMembers(null, null, false).stream().map(UserRepresentation::getId).toList());
        assertTrue(oAuth.parseLoginResponse().isSuccess());
    }

    private void setupBroker(String alias) {
        IdentityProviderRepresentation idp = AbstractOrganizationTest.createRealOrgBroker(alias, providerRealm);
        consumerRealm.admin().identityProviders().create(idp).close();
        consumerRealm.cleanup().add(r -> {
            try {
                r.identityProviders().get(alias).remove();
            } catch (Exception ignored) {}
        });
    }

    private void createProviderUser(String username, String email, String password) {
        createProviderUser(username, email, password, true);
    }

    private void createProviderUser(String username, String email, String password, boolean emailVerified) {
        UserRepresentation user = UserBuilder.create()
                .username(username)
                .password(password)
                .email(email)
                .emailVerified(emailVerified)
                .name(username.substring(0, 1).toUpperCase() + username.substring(1), "User")
                .enabled(true)
                .build();
        String userId;
        try (Response response = providerRealm.admin().users().create(user)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            userId = ApiUtil.getCreatedId(response);
        }
        String finalUserId = userId;
        providerRealm.cleanup().add(r -> {
            try { r.users().get(finalUserId).remove(); } catch (Exception ignored) {}
        });
    }

    private OrganizationRepresentation createOrg(String name, String... domains) {
        OrganizationRepresentation org = new OrganizationRepresentation();
        org.setName(name);
        org.setAlias(name);
        for (String domain : domains) {
            OrganizationDomainRepresentation d = new OrganizationDomainRepresentation();
            d.setName(domain);
            org.addDomain(d);
        }
        String orgId;
        try (Response response = consumerRealm.admin().organizations().create(org)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            orgId = ApiUtil.getCreatedId(response);
        }
        String finalOrgId = orgId;
        consumerRealm.cleanup().add(r -> {
            try {
                r.organizations().get(finalOrgId).delete().close();
            } catch (Exception ignored) {}
        });
        return consumerRealm.admin().organizations().get(orgId).toRepresentation();
    }

    private void linkIdpToOrg(String orgId, String idpAlias, boolean autoMembership, String membershipType) {
        consumerRealm.admin().organizations().get(orgId)
                .identityProviders().addIdentityProvider(idpAlias).close();

        OrganizationIdentityProviderLinkRepresentation link = new OrganizationIdentityProviderLinkRepresentation();
        link.setAutoMembership(autoMembership);
        link.setMembershipType(membershipType);
        try (Response response = consumerRealm.admin().organizations().get(orgId)
                .identityProviders().get(idpAlias).update(link)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }

    private void setDomainRouting(String orgId, String domain, String idpAlias) {
        OrganizationRepresentation org = consumerRealm.admin().organizations().get(orgId).toRepresentation();
        org.getDomains().stream()
                .filter(d -> d.getName().equals(domain))
                .findFirst()
                .ifPresent(d -> {
                    d.setIdentityProviderAlias(idpAlias);
                    d.setAutoRedirect(true);
                });
        consumerRealm.admin().organizations().get(orgId).update(org).close();
    }

    private String loginViaBrokerAndGetUserId(String email, String username, String password) {
        oAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(email);
        loginUsernamePage.submit();

        driver.waiting().waitForUrlContaining("/realms/" + providerRealm.getName() + "/",
                "Should be on provider realm login page");
        loginPage.assertCurrent();

        loginPage.fillLogin(username, password);
        loginPage.submit();

        List<UserRepresentation> users = consumerRealm.admin().users().searchByEmail(email, true);
        assertEquals(1, users.size(), "Federated user should be created in consumer realm");

        String userId = users.get(0).getId();
        consumerRealm.cleanup().add(r -> {
            try {
                r.users().get(userId).remove();
            } catch (Exception ignored) {}
        });
        return userId;
    }

    private String loginViaBrokerWithIdpHint(String idpAlias, String username, String password, String email) {
        oAuth.openLoginForm();
        driver.driver().navigate().to(driver.getCurrentUrl() + "&kc_idp_hint=" + idpAlias);

        driver.waiting().waitForUrlContaining("/realms/" + providerRealm.getName() + "/",
                "Should be on provider realm login page via kc_idp_hint");
        loginPage.assertCurrent();

        loginPage.fillLogin(username, password);
        loginPage.submit();

        List<UserRepresentation> users = consumerRealm.admin().users().searchByEmail(email, true);
        assertEquals(1, users.size(), "Federated user should be created in consumer realm");

        String userId = users.get(0).getId();
        consumerRealm.cleanup().add(r -> {
            try {
                r.users().get(userId).remove();
            } catch (Exception ignored) {}
        });
        return userId;
    }

    private String loginViaBrokerManualSelection(String email, String idpAlias, String username, String password) {
        oAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(email);
        loginUsernamePage.submit();

        assertTrue(loginUsernamePage.isSocialButtonPresent(idpAlias),
                "IdP button should be visible for manual selection (domain has no routing)");
        loginUsernamePage.clickSocial(idpAlias);

        driver.waiting().waitForUrlContaining("/realms/" + providerRealm.getName() + "/",
                "Should be on provider realm login page");
        loginPage.assertCurrent();

        loginPage.fillLogin(username, password);
        loginPage.submit();

        List<UserRepresentation> users = consumerRealm.admin().users().searchByEmail(email, true);
        assertEquals(1, users.size(), "Federated user should be created in consumer realm");

        String userId = users.get(0).getId();
        consumerRealm.cleanup().add(r -> {
            try { r.users().get(userId).remove(); } catch (Exception ignored) {}
        });
        return userId;
    }

    private void logoutConsumerUser(String userId) {
        consumerRealm.admin().users().get(userId).logout();
        List<UserRepresentation> providerUsers = providerRealm.admin().users().search(
                consumerRealm.admin().users().get(userId).toRepresentation().getUsername());
        if (!providerUsers.isEmpty()) {
            providerRealm.admin().users().get(providerUsers.get(0).getId()).logout();
        }
    }

    private void assertIsMemberWithType(String userId, String orgId, MembershipType expectedType) {
        MemberRepresentation member = consumerRealm.admin().organizations().get(orgId)
                .members().member(userId).toRepresentation();
        assertNotNull(member, "User should be a member of org " + orgId);
        assertEquals(expectedType, member.getMembershipType(),
                "Membership type mismatch for org " + orgId);
    }

    private void assertIsNotMember(String userId, String orgId) {
        try {
            consumerRealm.admin().organizations().get(orgId)
                    .members().member(userId).toRepresentation();
            fail("User should not be a member of org " + orgId);
        } catch (NotFoundException expected) {
        }
    }
}
