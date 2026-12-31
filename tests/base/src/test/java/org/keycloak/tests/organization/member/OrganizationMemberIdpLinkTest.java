package org.keycloak.tests.organization.member;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.representations.account.LinkedAccountRepresentation;
import org.keycloak.representations.idm.FederatedIdentityLinkRepresentation;
import org.keycloak.representations.idm.FederatedIdentityRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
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
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.Test;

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

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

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
        String userId;
        try (Response response = consumerRealm.admin().users().create(user)) {
            userId = ApiUtil.getCreatedId(response);
        }
        consumerRealm.cleanup().add(r -> r.users().get(userId).remove());
        consumerRealm.admin().users().get(userId).resetPassword(CredentialBuilder.password(password).build());
        return userId;
    }

    private void createOrganizationWithDummyIdp(String orgName, String idpAlias) {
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
                    "tokenUrl", "http://localhost/dummy/token",
                    "validateSignature", "false"));
            consumerRealm.admin().identityProviders().create(secondIdp).close();
            consumerRealm.cleanup().add(r -> {
                try {
                    r.identityProviders().get(SECOND_IDP_ALIAS).remove();
                } catch (Exception ignored) {}
            });
        }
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
