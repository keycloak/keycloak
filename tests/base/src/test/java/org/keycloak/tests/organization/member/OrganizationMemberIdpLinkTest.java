package org.keycloak.tests.organization.member;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.broker.provider.IdpLinkAction;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.models.IdentityProviderSyncMode;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.account.LinkedAccountRepresentation;
import org.keycloak.representations.idm.FederatedIdentityLinkRepresentation;
import org.keycloak.representations.idm.FederatedIdentityRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.messages.Messages;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.CredentialBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.ErrorPage;
import org.keycloak.testframework.ui.page.IdpConfirmLinkPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openqa.selenium.By;

import static org.keycloak.tests.organization.admin.AbstractOrganizationTest.IDP_ALIAS;
import static org.keycloak.tests.organization.admin.AbstractOrganizationTest.setUpOrgBroker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class OrganizationMemberIdpLinkTest {

    private static final String SECOND_IDP_ALIAS = "second-identity-provider";
    private static final String ORG_NAME = "testorg";
    private static final String ORG_DOMAIN = "testorg.org";

    @InjectRealm(ref = "provider", config = AbstractOrganizationTest.ProviderRealmConf.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm providerRealm;

    @InjectRealm(ref = "consumer", config = AbstractOrganizationTest.OrganizationRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm consumerRealm;

    @InjectUser(ref = "alice", realmRef = "provider", config = AliceUserConf.class)
    ManagedUser aliceFromProviderRealm;

    @InjectOAuthClient(ref = "consumer", realmRef = "consumer")
    OAuthClient consumerOAuth;

    @InjectEvents(realmRef = "consumer")
    Events consumerEvents;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    IdpConfirmLinkPage idpConfirmLinkPage;

    @InjectPage
    ErrorPage errorPage;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @Test
    public void testAdminCannotAddFederatedIdentityToManagedMember() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();

        verifyManagedMember(org.getId(), managedUserId);

        addSecondIdp();

        FederatedIdentityRepresentation link = new FederatedIdentityRepresentation();
        link.setUserId("external-user-id");
        link.setUserName("external-username");

        try (Response response = consumerRealm.admin().users().get(managedUserId).addFederatedIdentity(SECOND_IDP_ALIAS, link)) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }
    }

    @Test
    public void testAdminCanCreateUserWithLinkBeforeEnrollingAsManagedMember() {
        OrganizationRepresentation org = createOrganization();
        UserRepresentation user = UserBuilder.create(aliceFromProviderRealm.getUsername())
                .email("alice@" + ORG_DOMAIN)
                .emailVerified(true)
                .name("Alice", "Org")
                .federatedLink(IDP_ALIAS, aliceFromProviderRealm.getId(), aliceFromProviderRealm.getUsername())
                .build();

        String userId = createUser(user);
        assertSoleAliceLink(userId);

        addManagedMember(org.getId(), userId);

        verifyManagedMember(org.getId(), userId);
        assertBrokerLoginForUser(userId);
    }

    @Test
    public void testManagedMemberCannotAddIdpThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(org.getId(), managedUserId);
        addSecondIdpForLogin();

        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
        submitAccountLinkAction(SECOND_IDP_ALIAS);

        errorPage.assertCurrent();

        Set<String> linkedIdps = consumerRealm.admin().users().get(managedUserId).getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .collect(Collectors.toSet());
        assertEquals(Set.of(IDP_ALIAS), linkedIdps);
    }

    @Test
    public void testManagedMemberCannotRefreshSoleOrganizationLinkThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
        verifyManagedMember(org.getId(), managedUserId);

        String originalFirstName = consumerRealm.admin().users().get(managedUserId).toRepresentation().getFirstName();
        consumerEvents.skipAll();
        submitExistingLinkRefresh("Updated Alice");

        assertManagedMemberIdpPolicyError();
        EventAssertion.assertError(consumerEvents.poll())
                .type(EventType.FEDERATED_IDENTITY_LINK_ERROR)
                .userId(managedUserId)
                .error(Errors.NOT_ALLOWED)
                .details(Details.REASON, Messages.FEDERATED_IDENTITY_BOUND_ORGANIZATION);
        assertEquals(originalFirstName, consumerRealm.admin().users().get(managedUserId).toRepresentation().getFirstName());
        assertSoleAliceLink(managedUserId);
    }

    @Test
    public void testUnmanagedMemberCanRefreshExistingLinkThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        String userId = loginViaBrokerAndGetUserId();
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
        try (Response response = consumerRealm.admin().organizations().get(org.getId())
                .members().member(userId).updateMembershipType(MembershipType.UNMANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        submitExistingLinkRefresh("Updated Alice");

        AuthorizationEndpointResponse response = consumerOAuth.parseLoginResponse();
        assertTrue(response.isSuccess());
        assertEquals("success", response.getKcActionStatus());
        assertEquals("Updated Alice", consumerRealm.admin().users().get(userId).toRepresentation().getFirstName());
    }

    @Test
    public void testManagedMemberCannotRefreshExistingUnassociatedLinkThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());

        OrganizationResource orgResource = consumerRealm.admin().organizations().get(org.getId());
        try (Response response = orgResource.identityProviders().get(IDP_ALIAS).delete()) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        verifyManagedMember(org.getId(), managedUserId);
        UserResource managedUser = consumerRealm.admin().users().get(managedUserId);
        assertEquals(List.of(IDP_ALIAS), managedUser.getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .toList());
        String originalFirstName = managedUser.toRepresentation().getFirstName();

        consumerEvents.skipAll();
        submitExistingLinkRefresh("Updated Alice");

        assertManagedMemberIdpPolicyError();
        EventAssertion.assertError(consumerEvents.poll())
                .type(EventType.FEDERATED_IDENTITY_LINK_ERROR)
                .userId(managedUserId)
                .error(Errors.NOT_ALLOWED)
                .details(Details.REASON, Messages.FEDERATED_IDENTITY_BOUND_ORGANIZATION);
        assertEquals(originalFirstName, managedUser.toRepresentation().getFirstName());
    }

    @Test
    public void testFreshManagedMemberCanLinkAssociatedIdpThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        String userId = createManagedLocalMemberAndLogin(org.getId());
        assertTrue(consumerRealm.admin().users().get(userId).getFederatedIdentity().isEmpty());

        submitAccountLinkAction(IDP_ALIAS);

        AuthorizationEndpointResponse response = consumerOAuth.parseLoginResponse();
        assertTrue(response.isSuccess());
        assertEquals("success", response.getKcActionStatus());
        assertSoleAliceLink(userId);
    }

    @Test
    public void testFreshManagedMemberCannotLinkUnassociatedIdpThroughAccountLinkAction() {
        OrganizationRepresentation org = createOrganization();
        addSecondIdpForLogin();
        String userId = createManagedLocalMemberAndLogin(org.getId());

        submitAccountLinkAction(SECOND_IDP_ALIAS);

        errorPage.assertCurrent();
        assertTrue(consumerRealm.admin().users().get(userId).getFederatedIdentity().isEmpty());
    }

    @Test
    public void testManagedMemberCannotLinkUnassociatedIdpThroughFirstBrokerLogin() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(org.getId(), managedUserId);

        addSecondIdpForLogin();
        attemptLinkingSecondIdp(managedUserId);

        Set<String> linkedIdps = consumerRealm.admin().users().get(managedUserId).getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .collect(Collectors.toSet());
        assertEquals(Set.of(IDP_ALIAS), linkedIdps,
                "A managed member with an organization-linked identity cannot add another identity provider link");
        assertManagedMemberIdpPolicyError();
    }

    @Test
    public void testFreshManagedMemberCannotLinkUnassociatedIdpThroughFirstBrokerLogin() {
        OrganizationRepresentation org = createOrganization();
        addSecondIdpForLogin();

        String userId = createUser("local-managed-member@testorg.org", "password");
        UserRepresentation user = consumerRealm.admin().users().get(userId).toRepresentation();
        user.setEmail("alice@testorg.org");
        user.setEmailVerified(true);
        consumerRealm.admin().users().get(userId).update(user);

        OrganizationResource orgResource = consumerRealm.admin().organizations().get(org.getId());
        try (Response response = orgResource.members().addMember(userId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        try (Response response = orgResource.members().member(userId).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        attemptLinkingSecondIdp(userId);

        errorPage.assertCurrent();
        assertEquals(Set.of(), consumerRealm.admin().users().get(userId).getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .collect(Collectors.toSet()));
    }

    @Test
    public void testManagedMemberCannotLinkAdditionalIdpThroughFirstBrokerLogin() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(org.getId(), managedUserId);

        addSecondIdpForLogin();
        consumerRealm.admin().organizations().get(org.getId())
                .identityProviders().addIdentityProvider(SECOND_IDP_ALIAS).close();
        attemptLinkingSecondIdp(managedUserId);

        errorPage.assertCurrent();
        Set<String> linkedIdps = consumerRealm.admin().users().get(managedUserId).getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .collect(Collectors.toSet());
        assertEquals(Set.of(IDP_ALIAS), linkedIdps,
                "A managed member with an organization-linked identity cannot add another identity provider link");
    }

    @Test
    public void testManagedMemberCannotAuthenticateThroughExistingUnassociatedIdp() {
        String managedUserId = createManagedMemberWithSecondIdp(createOrganization().getId(), false);

        assertManagedMemberCannotAuthenticateThroughIdp(managedUserId, SECOND_IDP_ALIAS);
        assertManagedMemberCannotAuthenticateThroughIdp(managedUserId, IDP_ALIAS);
    }

    @Test
    public void testManagedMemberCannotAuthenticateThroughMultipleAssociatedIdps() {
        String managedUserId = createManagedMemberWithSecondIdp(createOrganization().getId(), true);

        assertManagedMemberCannotAuthenticateThroughIdp(managedUserId, SECOND_IDP_ALIAS);
        assertManagedMemberCannotAuthenticateThroughIdp(managedUserId, IDP_ALIAS);
    }

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true"})
    public void testManagedMemberWithIneligibleLinksIsNotAutomaticallyRedirected(boolean associateSecondIdp, boolean removeAssociatedLink) {
        String userId = createManagedMemberWithSecondIdp(createOrganization().getId(), associateSecondIdp);
        UserResource user = consumerRealm.admin().users().get(userId);
        if (removeAssociatedLink) {
            user.removeFederatedIdentity(IDP_ALIAS);
        }

        user.logout();
        aliceFromProviderRealm.admin().logout();
        consumerOAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(aliceFromProviderRealm.getEmail());
        loginUsernamePage.submit();

        loginPage.assertCurrent();
        assertTrue(driver.getCurrentUrl().startsWith(consumerRealm.getBaseUrl() + "/login-actions/"),
                "Login should stay in the consumer realm");
    }

    @Test
    public void testAdminUnlinkRestoresManagedMemberBrokerLogin() {
        OrganizationRepresentation org = createOrganization();
        String userId = createManagedMemberWithSecondIdp(org.getId(), true);
        UserResource user = consumerRealm.admin().users().get(userId);

        user.removeFederatedIdentity(SECOND_IDP_ALIAS);

        verifyManagedMember(org.getId(), userId);
        assertSoleAliceLink(userId);
        user.logout();
        aliceFromProviderRealm.admin().logout();
        assertBrokerLoginForUser(userId);
    }

    @Test
    public void testManagedMemberCanAuthenticateThroughSingleOrganizationIdp() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(org.getId(), managedUserId);

        consumerRealm.updateIdentityProvider(IDP_ALIAS, idp ->
                idp.getConfig().put("syncMode", IdentityProviderSyncMode.FORCE.name()));
        aliceFromProviderRealm.updateWithCleanup(user -> user.firstName("Updated Alice"));

        consumerRealm.admin().users().get(managedUserId).logout();
        providerRealm.admin().users().get(aliceFromProviderRealm.getId()).logout();
        loginViaIdentityProvider(IDP_ALIAS);

        assertTrue(consumerOAuth.parseLoginResponse().isSuccess(),
                "A managed member with one organization-linked identity should remain able to authenticate");
        assertEquals("Updated Alice", consumerRealm.admin().users().get(managedUserId).toRepresentation().getFirstName());
    }

    @Test
    public void testManagedMemberMustAuthenticateThroughIdpAssociatedWithNewOrganization() {
        OrganizationRepresentation oldOrg = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(oldOrg.getId(), managedUserId);

        OrganizationRepresentation newOrg = createOrganizationWithDummyIdp("destination-org", SECOND_IDP_ALIAS);
        OrganizationResource oldOrgResource = consumerRealm.admin().organizations().get(oldOrg.getId());
        OrganizationResource newOrgResource = consumerRealm.admin().organizations().get(newOrg.getId());

        try (Response response = oldOrgResource.members().member(managedUserId).updateMembershipType(MembershipType.UNMANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        try (Response response = oldOrgResource.members().member(managedUserId).delete()) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        try (Response response = newOrgResource.members().addMember(managedUserId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        try (Response response = newOrgResource.members().member(managedUserId).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        assertManagedMemberCannotAuthenticateThroughIdp(managedUserId, IDP_ALIAS);

        newOrgResource.identityProviders().addIdentityProvider(IDP_ALIAS).close();
        consumerRealm.admin().users().get(managedUserId).logout();
        providerRealm.admin().users().get(aliceFromProviderRealm.getId()).logout();
        loginViaIdentityProvider(IDP_ALIAS);
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
    }

    @Test
    public void testAccountLinkedAccountsReturnsEmptyForManagedMember() throws Exception {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();

        verifyManagedMember(org.getId(), managedUserId);

        consumerRealm.admin().users().get(managedUserId)
                .resetPassword(CredentialBuilder.password("password").build());

        addSecondIdp();

        AccessTokenResponse tokenResponse = consumerOAuth.doPasswordGrantRequest(
                aliceFromProviderRealm.getUsername(), "password");
        assertNotNull(tokenResponse.getAccessToken());

        String accountUrl = consumerRealm.getBaseUrl() + "/account/linked-accounts?linked=false";
        List<LinkedAccountRepresentation> available = simpleHttp.doGet(accountUrl)
                .auth(tokenResponse.getAccessToken())
                .acceptJson()
                .asJson(new TypeReference<>() {});

        assertTrue(available.isEmpty(),
                "Managed organization member should not see any providers available for linking");
    }

    @Test
    public void testAdminFederatedIdentityLinksReturnsEmptyAvailableForManagedMember() {
        OrganizationRepresentation org = createOrganization();
        String managedUserId = loginViaBrokerAndGetUserId();

        verifyManagedMember(org.getId(), managedUserId);

        addSecondIdp();

        List<FederatedIdentityLinkRepresentation> available = consumerRealm.admin().users().get(managedUserId)
                .getFederatedIdentityLinks(false, null, null, null);

        assertTrue(available.isEmpty(),
                "Managed organization member should not see any providers available for linking via the admin endpoint");
    }

    @Test
    public void testFreshManagedMemberCanOnlyLinkAssociatedIdp() throws Exception {
        OrganizationRepresentation org = createOrganization();
        OrganizationResource orgResource = consumerRealm.admin().organizations().get(org.getId());
        addSecondIdp();

        String userId = createUser("local-managed-member@testorg.org", "password");
        try (Response response = orgResource.members().addMember(userId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        try (Response response = orgResource.members().member(userId).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        AccessTokenResponse tokenResponse = consumerOAuth.doPasswordGrantRequest("local-managed-member@testorg.org", "password");
        assertNotNull(tokenResponse.getAccessToken());
        String accountUrl = consumerRealm.getBaseUrl() + "/account/linked-accounts?linked=false";
        List<LinkedAccountRepresentation> accountAvailable = simpleHttp.doGet(accountUrl)
                .auth(tokenResponse.getAccessToken())
                .acceptJson()
                .asJson(new TypeReference<>() {});
        assertTrue(accountAvailable.isEmpty());

        List<LinkedAccountRepresentation> searchedAccounts = simpleHttp.doGet(accountUrl + "&search=org*provider")
                .auth(tokenResponse.getAccessToken())
                .acceptJson()
                .asJson(new TypeReference<>() {});
        assertTrue(searchedAccounts.isEmpty());

        List<FederatedIdentityLinkRepresentation> adminAvailable = consumerRealm.admin().users().get(userId)
                .getFederatedIdentityLinks(false, null, null, null);
        assertTrue(adminAvailable.isEmpty());

        FederatedIdentityRepresentation link = new FederatedIdentityRepresentation();
        link.setUserId("external-user-id");
        link.setUserName("external-username");
        try (Response response = consumerRealm.admin().users().get(userId).addFederatedIdentity(SECOND_IDP_ALIAS, link)) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }

        link.setUserId(aliceFromProviderRealm.getId());
        link.setUserName(aliceFromProviderRealm.getUsername());
        try (Response response = consumerRealm.admin().users().get(userId).addFederatedIdentity(IDP_ALIAS, link)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        loginViaIdentityProvider(IDP_ALIAS);
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
    }

    @Test
    public void testAdminDoesNotOfferProvidersForManagedMember() {
        OrganizationRepresentation org = createOrganization();
        addSecondIdp();
        try (Response response = consumerRealm.admin().organizations().get(org.getId())
                .identityProviders().addIdentityProvider(SECOND_IDP_ALIAS)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        createOrganizationWithDummyIdp("other-org", "outside-provider");

        String userId = createUser("local-managed-member@testorg.org", "password");
        addManagedMember(org.getId(), userId);
        UserResource user = consumerRealm.admin().users().get(userId);

        assertTrue(user.getFederatedIdentityLinks(false, null, null, null).isEmpty());
        assertTrue(user.getFederatedIdentityLinks(false, null, 0, 1).isEmpty());
        assertTrue(user.getFederatedIdentityLinks(false, "second", 0, 1).isEmpty());
    }

    @Test
    public void testUnmanagedMemberCanLinkAdditionalIdp() {
        OrganizationRepresentation org = createOrganization();
        OrganizationResource orgResource = consumerRealm.admin().organizations().get(org.getId());

        UserRepresentation unmanagedUser = new UserRepresentation();
        unmanagedUser.setUsername("unmanaged@testorg.org");
        unmanagedUser.setEmail("unmanaged@testorg.org");
        unmanagedUser.setEnabled(true);
        String userId;
        try (Response response = consumerRealm.admin().users().create(unmanagedUser)) {
            userId = ApiUtil.getCreatedId(response);
        }
        String finalUserId = userId;
        consumerRealm.cleanup().add(r -> r.users().get(finalUserId).remove());

        try (Response response = orgResource.members().addMember(userId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }

        addSecondIdp();

        // the organization's own broker is never offered for linking, even to an unmanaged member
        List<FederatedIdentityLinkRepresentation> available = consumerRealm.admin().users().get(userId)
                .getFederatedIdentityLinks(false, null, null, null);
        assertTrue(available.stream().anyMatch(idp -> SECOND_IDP_ALIAS.equals(idp.getIdentityProvider())));
        assertTrue(available.stream().noneMatch(idp -> IDP_ALIAS.equals(idp.getIdentityProvider())));

        FederatedIdentityRepresentation link = new FederatedIdentityRepresentation();
        link.setUserId("external-user-id");
        link.setUserName("external-username");

        try (Response response = consumerRealm.admin().users().get(userId).addFederatedIdentity(SECOND_IDP_ALIAS, link)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        // cleanup
        consumerRealm.admin().users().get(userId).removeFederatedIdentity(SECOND_IDP_ALIAS);
    }

    @Test
    public void testAdminAndAccountConsoleReturnSameIdpSets() throws Exception {
        OrganizationRepresentation org = createOrganization();
        addSecondIdp();
        String secondOrgIdpAlias = "second-org-identity-provider";
        createOrganizationWithDummyIdp("testorg2", secondOrgIdpAlias);

        // managed member: linked only to the org's own broker, nothing available
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(org.getId(), managedUserId);
        consumerRealm.admin().users().get(managedUserId)
                .resetPassword(CredentialBuilder.password("password").build());
        assertSameLinkedAndAvailableIdps(managedUserId, aliceFromProviderRealm.getUsername(), "password");

        // unmanaged member: can see and link the non-org idp, but never the org-scoped ones (from either org)
        String unmanagedUserId = createUser("unmanaged-member@testorg.org", "password");
        try (Response response = consumerRealm.admin().organizations().get(org.getId()).members().addMember(unmanagedUserId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        assertSameLinkedAndAvailableIdps(unmanagedUserId, "unmanaged-member@testorg.org", "password");

        FederatedIdentityRepresentation link = new FederatedIdentityRepresentation();
        link.setUserId("external-user-id");
        link.setUserName("external-username");
        consumerRealm.admin().users().get(unmanagedUserId).addFederatedIdentity(SECOND_IDP_ALIAS, link).close();
        assertSameLinkedAndAvailableIdps(unmanagedUserId, "unmanaged-member@testorg.org", "password");

        // plain user, unrelated to any organization: same "available" set as the unmanaged member before linking
        String plainUserId = createUser("plain-user@example.com", "password");
        assertSameLinkedAndAvailableIdps(plainUserId, "plain-user@example.com", "password");
    }

    private void assertSameLinkedAndAvailableIdps(String userId, String username, String password) throws Exception {
        AccessTokenResponse tokenResponse = consumerOAuth.doPasswordGrantRequest(username, password);
        assertNotNull(tokenResponse.getAccessToken(), "Expected a valid access token for " + username);

        for (boolean linked : new boolean[] {true, false}) {
            Set<String> adminAliases = consumerRealm.admin().users().get(userId)
                    .getFederatedIdentityLinks(linked, null, null, null).stream()
                    .map(FederatedIdentityLinkRepresentation::getIdentityProvider)
                    .collect(Collectors.toSet());

            String accountUrl = consumerRealm.getBaseUrl() + "/account/linked-accounts?linked=" + linked;
            List<LinkedAccountRepresentation> accountLinks = simpleHttp.doGet(accountUrl)
                    .auth(tokenResponse.getAccessToken())
                    .acceptJson()
                    .asJson(new TypeReference<>() {});
            Set<String> accountAliases = accountLinks.stream()
                    .map(LinkedAccountRepresentation::getProviderAlias)
                    .collect(Collectors.toSet());

            assertEquals(accountAliases, adminAliases, "Admin and account consoles should agree on the "
                    + (linked ? "linked" : "available") + " IdP set for " + username);
        }
    }

    private String createUser(String username, String password) {
        UserRepresentation user = new UserRepresentation();
        user.setUsername(username);
        user.setEmail(username);
        user.setFirstName(username);
        user.setLastName(username);
        user.setEnabled(true);

        String userId = createUser(user);
        consumerRealm.admin().users().get(userId).resetPassword(CredentialBuilder.password(password).build());
        return userId;
    }

    private String createUser(UserRepresentation user) {
        String userId;
        try (Response response = consumerRealm.admin().users().create(user)) {
            userId = ApiUtil.getCreatedId(response);
        }
        consumerRealm.cleanup().add(r -> r.users().get(userId).remove());
        return userId;
    }

    private String createManagedLocalMemberAndLogin(String orgId) {
        String username = "managed-local-member";
        String password = "password";
        UserRepresentation user = UserBuilder.create(username)
                .email(username + "@" + ORG_DOMAIN)
                .emailVerified(true)
                .name("Managed", "Local")
                .build();
        String userId = createUser(user);
        consumerRealm.admin().users().get(userId).resetPassword(CredentialBuilder.password(password).build());
        addManagedMember(orgId, userId);

        consumerOAuth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(username);
        loginUsernamePage.submit();
        loginPage.assertCurrent();
        loginPage.fillPassword(password);
        loginPage.submit();
        assertTrue(consumerOAuth.parseLoginResponse().isSuccess());
        return userId;
    }

    private void addManagedMember(String orgId, String userId) {
        OrganizationResource org = consumerRealm.admin().organizations().get(orgId);
        try (Response response = org.members().addMember(userId)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        try (Response response = org.members().member(userId).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }

    private OrganizationRepresentation createOrganizationWithDummyIdp(String orgName, String idpAlias) {
        IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
        idp.setAlias(idpAlias);
        idp.setProviderId("oidc");
        idp.setEnabled(true);
        idp.setConfig(Map.of("clientId", "dummy2", "clientSecret", "dummy2",
                "authorizationUrl", "http://localhost/dummy2/auth",
                "tokenUrl", "http://localhost/dummy2/token"));
        consumerRealm.admin().identityProviders().create(idp).close();
        consumerRealm.cleanup().add(r -> {
            try {
                r.identityProviders().get(idpAlias).remove();
            } catch (Exception ignored) {}
        });

        OrganizationRepresentation org = new OrganizationRepresentation();
        org.setName(orgName);
        org.setAlias(orgName);
        String orgId;
        try (Response response = consumerRealm.admin().organizations().create(org)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            orgId = ApiUtil.getCreatedId(response);
        }
        consumerRealm.cleanup().add(r -> {
            try {
                r.organizations().get(orgId).delete().close();
            } catch (Exception ignored) {}
        });

        consumerRealm.admin().organizations().get(orgId).identityProviders().addIdentityProvider(idpAlias).close();
        return consumerRealm.admin().organizations().get(orgId).toRepresentation();
    }

    private OrganizationRepresentation createOrganization() {
        setUpOrgBroker(providerRealm, consumerRealm, ORG_DOMAIN);

        OrganizationRepresentation org = new OrganizationRepresentation();
        org.setName(ORG_NAME);
        org.setAlias(ORG_NAME);
        org.addDomain(new org.keycloak.representations.idm.OrganizationDomainRepresentation());
        org.getDomains().iterator().next().setName(ORG_DOMAIN);

        String orgId;
        try (Response response = consumerRealm.admin().organizations().create(org)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            orgId = ApiUtil.getCreatedId(response);
        }

        String finalOrgId = orgId;
        consumerRealm.cleanup().add(r -> {
            try {
                r.organizations().get(finalOrgId).delete().close();
            } catch (Exception ignored) {}
        });

        consumerRealm.admin().organizations().get(orgId)
                .identityProviders().addIdentityProvider(IDP_ALIAS).close();

        OrganizationIdentityProviderLinkRepresentation link = new OrganizationIdentityProviderLinkRepresentation();
        link.setAutoMembership(true);
        link.setMembershipType("MANAGED");
        consumerRealm.admin().organizations().get(orgId)
                .identityProviders().get(IDP_ALIAS).update(link).close();

        org = consumerRealm.admin().organizations().get(orgId).toRepresentation();
        org.getDomains().stream()
                .filter(d -> d.getName().equals(ORG_DOMAIN))
                .findFirst()
                .ifPresent(d -> {
                    d.setIdentityProviderAlias(IDP_ALIAS);
                    d.setAutoRedirect(true);
                });
        consumerRealm.admin().organizations().get(orgId).update(org).close();

        return consumerRealm.admin().organizations().get(orgId).toRepresentation();
    }

    private String loginViaBrokerAndGetUserId() {
        consumerOAuth.openLoginForm();

        loginUsernamePage.fillLoginWithUsernameOnly("alice@" + ORG_DOMAIN);
        loginUsernamePage.submit();

        driver.waiting().waitForUrlContaining("/realms/" + providerRealm.getName() + "/",
                "Should be on provider realm login page");
        loginPage.assertCurrent();

        loginPage.fillLogin(aliceFromProviderRealm.getUsername(), aliceFromProviderRealm.getPassword());
        loginPage.submit();

        List<UserRepresentation> users = consumerRealm.admin().users()
                .search(aliceFromProviderRealm.getUsername());
        assertEquals(1, users.size(), "Federated user should be created in consumer realm");

        String userId = users.get(0).getId();
        consumerRealm.cleanup().add(r -> {
            try {
                r.users().get(userId).remove();
            } catch (jakarta.ws.rs.NotFoundException ignored) {}
        });
        return userId;
    }

    private void verifyManagedMember(String orgId, String userId) {
        MemberRepresentation member = consumerRealm.admin().organizations().get(orgId)
                .members().member(userId).toRepresentation();
        assertNotNull(member);
        assertEquals(org.keycloak.representations.idm.MembershipType.MANAGED, member.getMembershipType());
    }

    private void addSecondIdp() {
        try {
            consumerRealm.admin().identityProviders().get(SECOND_IDP_ALIAS).toRepresentation();
        } catch (Exception e) {
            IdentityProviderRepresentation secondIdp = new IdentityProviderRepresentation();
            secondIdp.setAlias(SECOND_IDP_ALIAS);
            secondIdp.setProviderId("oidc");
            secondIdp.setEnabled(true);
            secondIdp.setConfig(Map.of("clientId", "dummy", "clientSecret", "dummy",
                    "authorizationUrl", "http://localhost/dummy/auth",
                    "tokenUrl", "http://localhost/dummy/token"));
            consumerRealm.admin().identityProviders().create(secondIdp).close();
            consumerRealm.cleanup().add(r -> {
                try {
                    r.identityProviders().get(SECOND_IDP_ALIAS).remove();
                } catch (Exception ignored) {}
            });
        }
    }

    private void addSecondIdpForLogin() {
        IdentityProviderRepresentation first = consumerRealm.admin().identityProviders().get(IDP_ALIAS).toRepresentation();
        Map<String, String> config = new HashMap<>(first.getConfig());
        config.put("clientSecret", AbstractOrganizationTest.CLIENT_SECRET);

        IdentityProviderRepresentation second = new IdentityProviderRepresentation();
        second.setAlias(SECOND_IDP_ALIAS);
        second.setProviderId(first.getProviderId());
        second.setEnabled(true);
        second.setTrustEmail(true);
        second.setConfig(config);
        try (Response response = consumerRealm.admin().identityProviders().create(second)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        consumerRealm.cleanup().add(r -> {
            try {
                r.identityProviders().get(SECOND_IDP_ALIAS).remove();
            } catch (Exception ignored) {}
        });
    }

    private void submitExistingLinkRefresh(String updatedFirstName) {
        consumerRealm.updateIdentityProvider(IDP_ALIAS, idp ->
                idp.getConfig().put("syncMode", IdentityProviderSyncMode.FORCE.name()));
        aliceFromProviderRealm.updateWithCleanup(user -> user.firstName(updatedFirstName));

        submitAccountLinkAction(IDP_ALIAS);
    }

    private void submitAccountLinkAction(String providerAlias) {
        aliceFromProviderRealm.admin().logout();

        consumerOAuth.loginForm().kcAction(IdpLinkAction.PROVIDER_ID + ":" + providerAlias).open();
        driver.findElement(By.id("kc-continue")).click();
        loginAtProvider();
    }

    private void attemptLinkingSecondIdp(String managedUserId) {
        consumerRealm.admin().users().get(managedUserId)
                .resetPassword(CredentialBuilder.password("password").build());
        consumerRealm.admin().users().get(managedUserId).logout();
        providerRealm.admin().users().get(aliceFromProviderRealm.getId()).logout();

        consumerOAuth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                .param("kc_idp_hint", SECOND_IDP_ALIAS)
                .open();
        loginPage.fillLogin(aliceFromProviderRealm.getUsername(), aliceFromProviderRealm.getPassword());
        loginPage.submit();

        idpConfirmLinkPage.assertCurrent();
        idpConfirmLinkPage.clickLinkAccount();
        loginPage.fillPassword("password");
        loginPage.submit();
    }

    private String createManagedMemberWithSecondIdp(String orgId, boolean associateSecondIdp) {
        OrganizationResource orgResource = consumerRealm.admin().organizations().get(orgId);
        String managedUserId = loginViaBrokerAndGetUserId();
        verifyManagedMember(orgId, managedUserId);
        addSecondIdpForLogin();

        if (associateSecondIdp) {
            orgResource.identityProviders().addIdentityProvider(SECOND_IDP_ALIAS).close();
        }

        FederatedIdentityRepresentation homeBrokerLink = consumerRealm.admin().users().get(managedUserId).getFederatedIdentity().stream()
                .filter(identity -> IDP_ALIAS.equals(identity.getIdentityProvider()))
                .findFirst()
                .orElseThrow();

        try (Response response = orgResource.members().member(managedUserId).updateMembershipType(MembershipType.UNMANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        FederatedIdentityRepresentation secondLink = new FederatedIdentityRepresentation();
        secondLink.setUserId(homeBrokerLink.getUserId());
        secondLink.setUserName(homeBrokerLink.getUserName());
        try (Response response = consumerRealm.admin().users().get(managedUserId).addFederatedIdentity(SECOND_IDP_ALIAS, secondLink)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        try (Response response = orgResource.members().member(managedUserId).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        Set<String> linkedIdps = consumerRealm.admin().users().get(managedUserId).getFederatedIdentity().stream()
                .map(FederatedIdentityRepresentation::getIdentityProvider)
                .collect(Collectors.toSet());
        assertEquals(Set.of(IDP_ALIAS, SECOND_IDP_ALIAS), linkedIdps);

        return managedUserId;
    }

    private void assertManagedMemberCannotAuthenticateThroughIdp(String managedUserId, String idpAlias) {
        consumerRealm.admin().users().get(managedUserId).logout();
        providerRealm.admin().users().get(aliceFromProviderRealm.getId()).logout();

        consumerEvents.skipAll();
        loginViaIdentityProvider(idpAlias);
        assertManagedMemberIdpPolicyError();
        EventAssertion.assertError(consumerEvents.poll())
                .type(EventType.IDENTITY_PROVIDER_LOGIN_ERROR)
                .userId(managedUserId)
                .error(Errors.NOT_ALLOWED)
                .details(Details.IDENTITY_PROVIDER, idpAlias)
                .details(Details.REASON, Messages.FEDERATED_IDENTITY_BOUND_ORGANIZATION);
    }

    private void assertManagedMemberIdpPolicyError() {
        errorPage.assertCurrent();
        assertEquals("Your account does not meet the identity provider linking requirements for your organization. Contact your administrator.",
                errorPage.getError());
    }

    private void loginViaIdentityProvider(String alias) {
        consumerOAuth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                .param("kc_idp_hint", alias)
                .open();
        loginAtProvider();
    }

    private void loginAtProvider() {
        driver.waiting().waitForUrlContaining("/realms/" + providerRealm.getName() + "/",
                "Should be on provider realm login page");
        loginPage.assertCurrent();
        loginPage.fillLogin(aliceFromProviderRealm.getUsername(), aliceFromProviderRealm.getPassword());
        loginPage.submit();
    }

    private void assertSoleAliceLink(String userId) {
        List<FederatedIdentityRepresentation> links = consumerRealm.admin().users().get(userId).getFederatedIdentity();
        assertEquals(1, links.size());
        assertEquals(IDP_ALIAS, links.getFirst().getIdentityProvider());
        assertEquals(aliceFromProviderRealm.getId(), links.getFirst().getUserId());
    }

    private void assertBrokerLoginForUser(String userId) {
        loginViaIdentityProvider(IDP_ALIAS);

        AuthorizationEndpointResponse response = consumerOAuth.parseLoginResponse();
        assertTrue(response.isSuccess());
        AccessTokenResponse tokenResponse = consumerOAuth.doAccessTokenRequest(response.getCode());
        assertEquals(Response.Status.OK.getStatusCode(), tokenResponse.getStatusCode());
        assertEquals(userId, consumerOAuth.verifyToken(tokenResponse.getAccessToken()).getSubject());
    }

    static class AliceUserConf implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder builder) {
            return builder.username("alice")
                    .password("password")
                    .email("alice@testorg.org")
                    .emailVerified(true)
                    .name("Alice", "Org");
        }
    }
}
