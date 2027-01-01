package org.keycloak.tests.organization.mapper;

import java.util.List;

import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.common.Profile;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.testframework.annotations.InjectOrganization;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientScopeBuilder;
import org.keycloak.testframework.realm.ManagedOrganization;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.oauth.ParameterizedScopeBuilder;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

@KeycloakIntegrationTest(config = OrganizationOIDCProtocolMapperWithParameterizedScopesTest.ServerConfig.class)
public class OrganizationOIDCProtocolMapperWithParameterizedScopesTest extends AbstractOrganizationTest {

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectPage
    LoginPage loginPage;

    @InjectOrganization(ref = "org-a")
    ManagedOrganization orga;

    @InjectOrganization(ref = "org-b")
    ManagedOrganization orgb;

    private MemberRepresentation member;

    @BeforeEach
    public void onBefore() {
        // a member of multiple organizations only gets the organization claim pinned through the scope
        member = addMember(orga.admin());
        orgb.admin().members().addMember(member.getId()).close();
    }

    @Test
    public void testSpecificOrganizationScope() {
        String orgaAlias = orga.admin().toRepresentation().getAlias();
        assertScopeAndClaims("organization:" + orgaAlias, orgaAlias);
    }

    @Test
    public void testSpecificOrganizationScopeWithAuthorizationCodeFlow() {
        String orgaAlias = orga.admin().toRepresentation().getAlias();
        String orgScope = "organization:" + orgaAlias;
        oauth.scope("openid " + orgScope);
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getUsername());
        loginUsernamePage.submit();
        loginPage.fillPassword(memberPassword);
        loginPage.submit();

        AuthorizationEndpointResponse loginResponse = oauth.parseLoginResponse();
        assertThat(loginResponse.isSuccess(), is(true));
        assertTokens(oauth.doAccessTokenRequest(loginResponse.getCode()), orgScope, orgaAlias);
    }

    @Test
    public void testAllOrganizationsScope() {
        assertScopeAndClaims("organization:*", orga.admin().toRepresentation().getAlias(), orgb.admin().toRepresentation().getAlias());
    }

    @Test
    public void testSpecificOrganizationScopeWhenOrganizationIsDefaultClientScope() {
        setOrganizationAsDefaultClientScope();

        // the default organization scope must not be granted alongside the parameterized one
        String orgaAlias = orga.admin().toRepresentation().getAlias();
        assertScopeAndClaims("organization:" + orgaAlias, orgaAlias);
    }

    @Test
    public void testDefaultOrganizationScopeKeptWhenOtherScopeValueContainsOrganization() {
        assertDefaultOrganizationScopeKept(ParameterizedScopeBuilder.create("resource").parameterizedScopeType("string").build(),
                "resource:organization:acme");
    }

    @Test
    public void testDefaultOrganizationScopeKeptWhenOtherScopeNameStartsWithOrganization() {
        assertDefaultOrganizationScopeKept(ClientScopeBuilder.create().name("organization:reports").protocol(OIDCLoginProtocol.LOGIN_PROTOCOL).build(),
                "organization:reports");
    }

    @Test
    public void testDefaultOrganizationScopeKeptWhenParameterizedScopeNameStartsWithOrganization() {
        assertDefaultOrganizationScopeKept(ParameterizedScopeBuilder.create("organization:resource").parameterizedScopeType("string").build(),
                "organization:resource:acme");
    }

    @Test
    public void testOrganizationValueRejectedByParameterizedScopeNotGranted() {
        // a parameterized scope carrying the organization mapper whose type rejects the organization alias
        ProtocolMapperRepresentation orgMapper = realm.admin().clientScopes().get(getOrganizationClientScopeId()).getProtocolMappers().getMappers().stream()
                .filter(m -> OIDCLoginProtocolFactory.ORGANIZATION.equals(m.getName()))
                .findAny()
                .orElseThrow();
        orgMapper.setId(null);
        String orgaAlias = orga.admin().toRepresentation().getAlias();
        addOptionalClientScope(ParameterizedScopeBuilder.create("org-id").parameterizedScopeType("integer").mappers(orgMapper).build());

        oauth.scope("openid org-id:" + orgaAlias);
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.OK));
        assertThat(response.getScope(), not(containsString("org-id")));
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertThat(accessToken.getOtherClaims().keySet(), not(hasItem(OAuth2Constants.ORGANIZATION)));
    }

    @Test
    public void testOrganizationScopesRejectedWhenOrganizationsDisabled() {
        String orgaAlias = orga.admin().toRepresentation().getAlias();
        realm.updateWithCleanup(r -> r.organizationsEnabled(false));

        for (String scope : List.of("openid organization", "openid organization:*", "openid organization:" + orgaAlias,
                "openid organization email", "openid organization:* email",
                "openid organization:* unknown-scope", "openid organization:* email unknown-scope")) {
            oauth.scope(scope);
            AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
            assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.BAD_REQUEST));
            assertThat(response.getError(), is("invalid_scope"));
        }
    }

    @Test
    public void testDefaultOrganizationScopeIgnoredWhenOrganizationsDisabledAndRefreshSucceeds() {
        setOrganizationAsDefaultClientScope();
        realm.updateWithCleanup(r -> r.organizationsEnabled(false));

        oauth.scope("openid");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.OK));
        assertThat(response.getScope(), not(containsString(OIDCLoginProtocolFactory.ORGANIZATION)));

        response = oauth.doRefreshTokenRequest(response.getRefreshToken());
        assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.OK));
        assertThat(response.getScope(), not(containsString(OIDCLoginProtocolFactory.ORGANIZATION)));

        for (String scope : List.of("openid organization", "openid organization:*")) {
            oauth.scope(scope);
            response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
            assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.BAD_REQUEST));
            assertThat(response.getError(), is("invalid_scope"));
        }
    }

    @SuppressWarnings("unchecked")
    private void assertDefaultOrganizationScopeKept(ClientScopeRepresentation otherScope, String requestedScope) {
        setOrganizationAsDefaultClientScope();
        addOptionalClientScope(otherScope);
        // a single organization so that the default organization scope maps it
        orgb.admin().members().member(member.getId()).delete().close();

        oauth.scope("openid " + requestedScope);
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.OK));
        assertThat(List.of(response.getScope().split(" ")), hasItem(OIDCLoginProtocolFactory.ORGANIZATION));
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        assertThat((List<String>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION), containsInAnyOrder(orga.admin().toRepresentation().getAlias()));
    }

    private String getOrganizationClientScopeId() {
        return realm.admin().clientScopes().findAll().stream()
                .filter(s -> OIDCLoginProtocolFactory.ORGANIZATION.equals(s.getName()))
                .findAny()
                .orElseThrow()
                .getId();
    }

    private void setOrganizationAsDefaultClientScope() {
        ClientResource client = oauth.clientResource();
        String orgScopeId = getOrganizationClientScopeId();
        client.removeOptionalClientScope(orgScopeId);
        realm.cleanup().add(r -> {
            client.removeDefaultClientScope(orgScopeId);
            client.addOptionalClientScope(orgScopeId);
        });
        client.addDefaultClientScope(orgScopeId);
    }

    private void addOptionalClientScope(ClientScopeRepresentation clientScope) {
        String clientScopeId = ApiUtil.getCreatedId(realm.admin().clientScopes().create(clientScope));
        realm.cleanup().add(r -> r.clientScopes().get(clientScopeId).remove());
        oauth.clientResource().addOptionalClientScope(clientScopeId);
    }

    private void assertScopeAndClaims(String orgScope, String... expectedAliases) {
        oauth.scope("openid " + orgScope);
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        assertTokens(response, orgScope, expectedAliases);

        response = oauth.doRefreshTokenRequest(response.getRefreshToken());
        assertTokens(response, orgScope, expectedAliases);
    }

    @SuppressWarnings("unchecked")
    private void assertTokens(AccessTokenResponse response, String orgScope, String... expectedAliases) {
        assertThat(Status.fromStatusCode(response.getStatusCode()), is(Status.OK));
        List<String> responseScopes = List.of(response.getScope().split(" "));
        assertThat(responseScopes, hasItem(orgScope));
        assertThat(responseScopes, not(hasItem(OIDCLoginProtocolFactory.ORGANIZATION)));

        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        List<String> accessTokenScopes = List.of(accessToken.getScope().split(" "));
        assertThat(accessTokenScopes, hasItem(orgScope));
        assertThat(accessTokenScopes, not(hasItem(OIDCLoginProtocolFactory.ORGANIZATION)));
        assertThat((List<String>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION), containsInAnyOrder(expectedAliases));

        IDToken idToken = oauth.verifyIDToken(response.getIdToken());
        assertThat((List<String>) idToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION), containsInAnyOrder(expectedAliases));
    }

    static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES);
        }
    }
}
