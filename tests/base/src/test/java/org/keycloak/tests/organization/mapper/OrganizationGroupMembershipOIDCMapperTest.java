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

package org.keycloak.tests.organization.mapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.TokenVerifier;
import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.organization.protocol.mappers.oidc.OrganizationGroupMembershipMapper;
import org.keycloak.organization.protocol.mappers.oidc.OrganizationMembershipMapper;
import org.keycloak.protocol.ProtocolMapperUtils;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.LoginUsernamePage;
import org.keycloak.testframework.ui.page.SelectOrganizationPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.startsWith;

@KeycloakIntegrationTest
public class OrganizationGroupMembershipOIDCMapperTest extends AbstractOrganizationTest {

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    LoginUsernamePage loginUsernamePage;

    @InjectPage
    SelectOrganizationPage selectOrganizationPage;

    @BeforeEach
    public void addGroupMapper() {
        for (OrganizationRepresentation org : realm.admin().organizations().list(null, null)) {
            realm.admin().organizations().get(org.getId()).delete().close();
        }
        realm.admin().identityProviders().findAll().forEach(idp -> realm.admin().identityProviders().get(idp.getAlias()).remove());
        realm.admin().users().list().stream()
                .filter(u -> !"admin".equals(u.getUsername()))
                .forEach(u -> realm.admin().users().get(u.getId()).remove());
        createTestClients();
        // Reset to defaults
        setMapperConfig(ProtocolMapperUtils.MULTIVALUED, null);
        setMapperConfig(OIDCAttributeMapperHelper.JSON_TYPE, null);
        setMapperConfig(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, null);
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ATTRIBUTES, null);
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, null);

        // Add the organization group membership mapper to the organization scope
        ClientScopeRepresentation orgScope = realm.admin().clientScopes().findAll().stream()
                .filter(s -> OIDCLoginProtocolFactory.ORGANIZATION.equals(s.getName()))
                .findAny()
                .orElseThrow();
        List<ProtocolMapperRepresentation> protocolMappers = orgScope.getProtocolMappers();

        if (protocolMappers.stream().anyMatch(m -> "organization-groups".equals(m.getName()))) {
            setGroupMapperConfig(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true");
            setGroupMapperConfig(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "true");
            setGroupMapperConfig(OIDCAttributeMapperHelper.INCLUDE_IN_INTROSPECTION, "true");
            setGroupMapperConfig(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, OAuth2Constants.ORGANIZATION);
            return;
        }

        ClientScopeResource orgScopeResource = realm.admin().clientScopes().get(orgScope.getId());

        ProtocolMapperRepresentation groupMapper = new ProtocolMapperRepresentation();
        groupMapper.setName("organization-groups");
        groupMapper.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        groupMapper.setProtocolMapper(OrganizationGroupMembershipMapper.PROVIDER_ID);

        Map<String, String> config = new HashMap<>();
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true");
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "true");
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_INTROSPECTION, "true");
        config.put(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, OAuth2Constants.ORGANIZATION);
        groupMapper.setConfig(config);

        orgScopeResource.getProtocolMappers().createMapper(groupMapper).close();
    }

    private void setGroupMapperConfig(String key, String value) {
        ClientScopeRepresentation orgScope = realm.admin().clientScopes().findAll().stream()
                .filter(s -> OIDCLoginProtocolFactory.ORGANIZATION.equals(s.getName()))
                .findAny()
                .orElseThrow();
        ClientScopeResource orgScopeResource = realm.admin().clientScopes().get(orgScope.getId());

        ProtocolMapperRepresentation groupMapper = orgScopeResource.getProtocolMappers().getMappers().stream()
                .filter(m -> "organization-groups".equals(m.getName()))
                .findAny()
                .orElseThrow();

        Map<String, String> config = groupMapper.getConfig();
        if (value == null) {
            config.remove(key);
        } else {
            config.put(key, value);
        }

        orgScopeResource.getProtocolMappers().update(groupMapper.getId(), groupMapper);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testNestedGroupsWithRelativePaths() throws Exception {
        // Create organization
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());

        // Add member
        MemberRepresentation member = addMember(org);

        // Create nested groups: engineering -> backend
        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = org.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }

        GroupRepresentation backend = new GroupRepresentation();
        backend.setName("backend");
        String backendId;
        try (Response response = org.groups().group(engineeringId).addSubGroup(backend)) {
            backendId = response.readEntity(GroupRepresentation.class).getId();
        }

        // Add member to both engineering and backend groups
        org.groups().group(engineeringId).addMember(member.getId());
        org.groups().group(backendId).addMember(member.getId());

        // Test single String scenario: MULTIVALUED=false causes OrganizationMembershipMapper to output "acme" instead of ["acme"]
        setMapperConfig(ProtocolMapperUtils.MULTIVALUED, Boolean.FALSE.toString());

        // Authenticate
        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        // Verify nested paths are relative (no org UUID prefix)
        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");
        List<String> groups = (List<String>) acmeData.get("groups");

        assertThat(groups, hasSize(2));
        assertThat(groups, containsInAnyOrder("/engineering", "/engineering/backend"));

        // Verify paths don't contain organization UUID
        groups.forEach(path -> {
            assertThat(path, startsWith("/"));
            assertThat("Path should not contain UUID", path, not(containsString(orgRep.getId())));
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testEmptyGroupsWhenUserHasNoGroups() throws Exception {
        // Create organization
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());

        // Add member (but don't add to any groups)
        addMember(org);

        // Authenticate
        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        // Verify groups array is empty
        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");
        List<String> groups = (List<String>) acmeData.get("groups");

        assertThat(groups, notNullValue());
        assertThat(groups, empty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCompositionWithAttributesAndId() throws Exception {
        // Test that groups are added alongside attributes and ID from OrganizationMembershipMapper
        OrganizationRepresentation orgA = createOrganization("org-a");
        OrganizationRepresentation orgB = createOrganization("org-b");

        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());

        // Add member to both orgs
        MemberRepresentation member = addMember(orgAResource);
        orgBResource.members().addMember(member.getId()).close();

        // Create groups in both orgs
        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = orgAResource.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        orgAResource.groups().group(engineeringId).addMember(member.getId());

        GroupRepresentation sales = new GroupRepresentation();
        sales.setName("sales");
        String salesId;
        try (Response response = orgBResource.groups().addTopLevelGroup(sales)) {
            salesId = ApiUtil.getCreatedId(response);
        }
        orgBResource.groups().group(salesId).addMember(member.getId());

        // Enable organization attributes and ID in the OrganizationMembershipMapper
        setMapperConfig(ProtocolMapperUtils.MULTIVALUED, Boolean.TRUE.toString());
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ATTRIBUTES, Boolean.TRUE.toString());
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, Boolean.TRUE.toString());

        // Authenticate with organization:* scope
        oauth.client("direct-grant", "password");
        oauth.scope("openid organization:*");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        // Verify both orgs have their groups alongside attributes and id
        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);

        // Verify org-a has groups, attributes and id
        Map<String, Object> orgAData = (Map<String, Object>) orgClaims.get("org-a");
        assertThat(orgAData.keySet(), containsInAnyOrder("id", "key", "groups"));
        assertThat(orgAData.values(), everyItem(notNullValue()));
        List<String> orgAGroups = (List<String>) orgAData.get("groups");
        assertThat(orgAGroups, hasSize(1));
        assertThat(orgAGroups, hasItem("/engineering"));

        // Verify org-b has groups, attributes and id
        Map<String, Object> orgBData = (Map<String, Object>) orgClaims.get("org-b");
        assertThat(orgBData.keySet(), containsInAnyOrder("id", "key", "groups"));
        assertThat(orgBData.values(), everyItem(notNullValue()));
        List<String> orgBGroups = (List<String>) orgBData.get("groups");
        assertThat(orgBGroups, hasSize(1));
        assertThat(orgBGroups, hasItem("/sales"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCompositionWithStringTypeOrgMapper() throws Exception {
        // OrganizationMembershipMapper outputs organizations: ["org-a", "org-b", "org-c"] to the token
        // OrganizationGroupMembershipMapper must preserve all 3 orgs while adding groups
        OrganizationRepresentation orgA = createOrganization("org-a");
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationRepresentation orgC = createOrganization("org-c");

        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        OrganizationResource orgCResource = realm.admin().organizations().get(orgC.getId());

        // Add member to all THREE orgs
        MemberRepresentation member = addMember(orgAResource);
        orgBResource.members().addMember(member.getId()).close();
        orgCResource.members().addMember(member.getId()).close();

        // Create group ONLY in org-a
        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = orgAResource.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        orgAResource.groups().group(engineeringId).addMember(member.getId());

        // Make sure OrganizationMembershipMapper uses String type
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ATTRIBUTES, null);
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, null);

        // Authenticate with organization:* to get all orgs
        oauth.client("direct-grant", "password");
        oauth.scope("openid organization:*");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        // Verify all 3 orgs are in the token
        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaimsMap = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);

        assertThat(orgClaimsMap.keySet(), containsInAnyOrder("org-a", "org-b", "org-c"));

        // org-a has groups
        Map<String, Object> orgAData = (Map<String, Object>) orgClaimsMap.get("org-a");
        assertThat(orgAData, hasKey("groups"));
        List<String> orgAGroups = (List<String>) orgAData.get("groups");
        assertThat(orgAGroups, hasSize(1));
        assertThat(orgAGroups, hasItem("/engineering"));

        // org-b has no groups
        Map<String, Object> orgBData = (Map<String, Object>) orgClaimsMap.get("org-b");
        assertThat(orgBData, hasKey("groups"));
        List<String> orgBGroups = (List<String>) orgBData.get("groups");
        assertThat(orgBGroups, empty());

        // org-c has no groups
        Map<String, Object> orgCData = (Map<String, Object>) orgClaimsMap.get("org-c");
        assertThat(orgCData, hasKey("groups"));
        List<String> orgCGroups = (List<String>) orgCData.get("groups");
        assertThat(orgCGroups, empty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCustomClaimName() throws Exception {
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());
        MemberRepresentation member = addMember(org);

        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = org.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        org.groups().group(engineeringId).addMember(member.getId());

        setMapperConfig(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "my_orgs");

        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();

        assertThat(token.getOtherClaims(), not(hasKey(OAuth2Constants.ORGANIZATION)));
        assertThat(token.getOtherClaims(), hasKey("my_orgs"));

        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get("my_orgs");
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");
        assertThat(acmeData, notNullValue());
        List<String> groups = (List<String>) acmeData.get("groups");
        assertThat(groups, hasSize(1));
        assertThat(groups, hasItem("/engineering"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDottedClaimName() throws Exception {
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());
        MemberRepresentation member = addMember(org);

        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = org.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        org.groups().group(engineeringId).addMember(member.getId());

        setMapperConfig(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "custom.org");

        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();

        assertThat(token.getOtherClaims(), not(hasKey(OAuth2Constants.ORGANIZATION)));
        assertThat(token.getOtherClaims(), not(hasKey("custom.org")));
        assertThat(token.getOtherClaims(), hasKey("custom"));

        Map<String, Object> customClaims = (Map<String, Object>) token.getOtherClaims().get("custom");
        assertThat(customClaims, hasKey("org"));

        Map<String, Object> orgClaims = (Map<String, Object>) customClaims.get("org");
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");
        assertThat(acmeData, notNullValue());
        List<String> groups = (List<String>) acmeData.get("groups");
        assertThat(groups, hasSize(1));
        assertThat(groups, hasItem("/engineering"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testNoNpeWhenOrganizationScopeNotRequested() throws Exception {
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());
        addMember(org);

        // Authenticate WITHOUT organization scope - should not throw NPE
        oauth.client("direct-grant", "password");
        oauth.scope("openid email profile");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        // Token exchange must succeed (no HTTP 500 / NPE)
        assertThat(response.getAccessToken(), notNullValue());

        // Organization claims should not be present since org scope was not requested
        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        assertThat(token.getOtherClaims(), not(hasKey(OAuth2Constants.ORGANIZATION)));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGroupRoleMappingsInToken() throws Exception {
        // Enable addGroupRoleMappings on the group membership mapper
        enableGroupRoleMappings();

        // Create organization
        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());

        // Add member
        MemberRepresentation member = addMember(org);

        // Create org group
        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = org.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }

        // Create a realm role and assign to the group
        RoleRepresentation realmRole = new RoleRepresentation("org-token-test-role", "", false);
        realm.admin().roles().create(realmRole);
        RoleRepresentation createdRealmRole = realm.admin().roles().get("org-token-test-role").toRepresentation();
        org.groups().group(engineeringId).roles().realmLevel().add(List.of(createdRealmRole));

        // Create a client with a role and assign to the group
        ClientRepresentation clientRep = new ClientRepresentation();
        clientRep.setClientId("org-token-test-client");
        clientRep.setEnabled(true);
        String clientUuid;
        try (Response response = realm.admin().clients().create(clientRep)) {
            clientUuid = ApiUtil.getCreatedId(response);
        }
        RoleRepresentation clientRole = new RoleRepresentation("org-token-client-role", "", false);
        realm.admin().clients().get(clientUuid).roles().create(clientRole);
        RoleRepresentation createdClientRole = realm.admin().clients().get(clientUuid).roles().get("org-token-client-role").toRepresentation();
        org.groups().group(engineeringId).roles().clientLevel(clientUuid).add(List.of(createdClientRole));

        // Add member to group
        org.groups().group(engineeringId).addMember(member.getId());

        // Authenticate
        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");

        // Verify groups
        List<String> groups = (List<String>) acmeData.get("groups");
        assertThat(groups, hasSize(1));
        assertThat(groups, hasItem("/engineering"));

        // Verify realm roles inside the organization claim
        Map<String, Object> realmAccess = (Map<String, Object>) acmeData.get("realm_access");
        assertThat(realmAccess, notNullValue());
        List<String> roles = (List<String>) realmAccess.get("roles");
        assertThat(roles, notNullValue());
        assertThat(roles, hasItem("org-token-test-role"));

        // Verify client roles inside the organization claim
        Map<String, Object> resourceAccess = (Map<String, Object>) acmeData.get("resource_access");
        assertThat(resourceAccess, notNullValue());
        assertThat(resourceAccess, hasKey("org-token-test-client"));
        Map<String, Object> clientAccess = (Map<String, Object>) resourceAccess.get("org-token-test-client");
        List<String> clientRoles = (List<String>) clientAccess.get("roles");
        assertThat(clientRoles, hasItem("org-token-client-role"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGroupRoleMappingsNotIncludedByDefault() throws Exception {
        // Don't enable addGroupRoleMappings — default is off

        OrganizationRepresentation orgRep = createOrganization("acme");
        OrganizationResource org = realm.admin().organizations().get(orgRep.getId());
        MemberRepresentation member = addMember(org);

        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = org.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }

        // Create and assign a realm role
        RoleRepresentation realmRole = new RoleRepresentation("default-off-role", "", false);
        realm.admin().roles().create(realmRole);
        RoleRepresentation createdRole = realm.admin().roles().get("default-off-role").toRepresentation();
        org.groups().group(engineeringId).roles().realmLevel().add(List.of(createdRole));

        org.groups().group(engineeringId).addMember(member.getId());

        oauth.client("direct-grant", "password");
        oauth.scope("openid organization");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);

        AccessToken token = TokenVerifier.create(response.getAccessToken(), AccessToken.class).getToken();
        Map<String, Object> orgClaims = (Map<String, Object>) token.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        Map<String, Object> acmeData = (Map<String, Object>) orgClaims.get("acme");

        // Groups should be present
        assertThat((List<String>) acmeData.get("groups"), hasSize(1));

        // But realm_access and resource_access should NOT be present in the org claim
        assertThat(acmeData.containsKey("realm_access"), is(false));
        assertThat(acmeData.containsKey("resource_access"), is(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testMultipleTabsGroupsCorrectAfterRefresh() {
        OrganizationRepresentation orgA = createOrganization("orga", true);
        OrganizationRepresentation orgB = createOrganization("orgb", true);

        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());

        MemberRepresentation member = addMember(orgAResource, "member@" + orgA.getDomains().iterator().next().getName());
        orgBResource.members().addMember(member.getId()).close();

        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = orgAResource.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        orgAResource.groups().group(engineeringId).addMember(member.getId());

        GroupRepresentation sales = new GroupRepresentation();
        sales.setName("sales");
        String salesId;
        try (Response response = orgBResource.groups().addTopLevelGroup(sales)) {
            salesId = ApiUtil.getCreatedId(response);
        }
        orgBResource.groups().group(salesId).addMember(member.getId());

        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, Boolean.TRUE.toString());

        oauth.client("broker-app", "broker-app-secret");
        oauth.scope("organization");

        var tabUtil = driver.tabs();

        // Tab 1: select orgA
        oauth.realm(realm.getName());
        oauth.openLoginForm();
        loginUsernamePage.fillLoginWithUsernameOnly(member.getEmail());
        loginUsernamePage.submit();
        selectOrganizationPage.selectOrganization(orgA.getAlias());
        loginPage.fillPassword(memberPassword);
        loginPage.submit();
        AccessTokenResponse response = assertSuccessfulCodeGrant();
        String tab1RefreshToken = response.getRefreshToken();

        // Tab 2: select orgB (reuses same user session, overwrites kc.org note)
        tabUtil.newTab(oauth.loginForm().build());
        selectOrganizationPage.assertCurrent();
        selectOrganizationPage.selectOrganization(orgB.getAlias());
        response = assertSuccessfulCodeGrant();
        String tab2RefreshToken = response.getRefreshToken();

        // Refresh tab 1 — must have orgA's groups only
        tabUtil.switchToTab(0);
        response = oauth.doRefreshTokenRequest(tab1RefreshToken);
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        Map<String, Object> orgClaims = (Map<String, Object>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(orgClaims, hasKey("orga"));
        assertThat(orgClaims, not(hasKey("orgb")));
        Map<String, Object> orgAData = (Map<String, Object>) orgClaims.get("orga");
        List<String> groups = (List<String>) orgAData.get("groups");
        assertThat(groups, hasSize(1));
        assertThat(groups, hasItem("/engineering"));

        // Refresh tab 2 — must have orgB's groups only
        tabUtil.switchToTab(1);
        response = oauth.doRefreshTokenRequest(tab2RefreshToken);
        accessToken = oauth.verifyToken(response.getAccessToken());
        orgClaims = (Map<String, Object>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(orgClaims, hasKey("orgb"));
        assertThat(orgClaims, not(hasKey("orga")));
        Map<String, Object> orgBData = (Map<String, Object>) orgClaims.get("orgb");
        groups = (List<String>) orgBData.get("groups");
        assertThat(groups, hasSize(1));
        assertThat(groups, hasItem("/sales"));
    }

    @Test
    public void testGroupsReflectNewOrganizationOnRefreshWithAllOrganizationsScope() throws Exception {
        OrganizationRepresentation orgA = createOrganization("org-a");
        OrganizationRepresentation orgB = createOrganization("org-b");
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());
        MemberRepresentation member = addMember(orgAResource);

        GroupRepresentation engineering = new GroupRepresentation();
        engineering.setName("engineering");
        String engineeringId;
        try (Response response = orgAResource.groups().addTopLevelGroup(engineering)) {
            engineeringId = ApiUtil.getCreatedId(response);
        }
        orgAResource.groups().group(engineeringId).addMember(member.getId());

        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, Boolean.TRUE.toString());

        oauth.client("direct-grant", "password");
        oauth.scope("openid organization:*");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        Map<String, Object> orgClaims = (Map<String, Object>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(orgClaims.keySet(), containsInAnyOrder("org-a"));

        orgBResource.members().addMember(member.getId()).close();
        GroupRepresentation sales = new GroupRepresentation();
        sales.setName("sales");
        String salesId;
        try (Response groupResponse = orgBResource.groups().addTopLevelGroup(sales)) {
            salesId = ApiUtil.getCreatedId(groupResponse);
        }
        orgBResource.groups().group(salesId).addMember(member.getId());

        response = oauth.doRefreshTokenRequest(response.getRefreshToken());
        accessToken = oauth.verifyToken(response.getAccessToken());
        orgClaims = (Map<String, Object>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(orgClaims.keySet(), containsInAnyOrder("org-a", "org-b"));
        assertThat((List<String>) ((Map<String, Object>) orgClaims.get("org-a")).get("groups"), containsInAnyOrder("/engineering"));
        assertThat((List<String>) ((Map<String, Object>) orgClaims.get("org-b")).get("groups"), containsInAnyOrder("/sales"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGroupsReflectMultipleOrganizationsOnRefreshWithAllOrganizationsScope() {
        OrganizationResource orgA = realm.admin().organizations().get(createOrganization("org-a").getId());
        OrganizationResource orgB = realm.admin().organizations().get(createOrganization("org-b").getId());
        OrganizationResource orgC = realm.admin().organizations().get(createOrganization("org-c").getId());
        MemberRepresentation member = addMember(orgA);
        orgB.members().addMember(member.getId()).close();
        setMapperConfig(OrganizationMembershipMapper.ADD_ORGANIZATION_ID, Boolean.TRUE.toString());

        oauth.client("direct-grant", "password");
        oauth.scope("openid organization:*");
        AccessTokenResponse response = oauth.doPasswordGrantRequest(memberEmail, memberPassword);
        assertThat(response.getStatusCode(), is(Status.OK.getStatusCode()));
        orgC.members().addMember(member.getId()).close();

        response = oauth.doRefreshTokenRequest(response.getRefreshToken());
        assertThat(response.getStatusCode(), is(Status.OK.getStatusCode()));
        AccessToken accessToken = oauth.verifyToken(response.getAccessToken());
        Map<String, Object> orgClaims = (Map<String, Object>) accessToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);
        assertThat(orgClaims.keySet(), containsInAnyOrder("org-a", "org-b", "org-c"));
        assertThat((Map<String, Object>) orgClaims.get("org-a"), hasKey("groups"));
        assertThat((Map<String, Object>) orgClaims.get("org-b"), hasKey("groups"));
        assertThat((Map<String, Object>) orgClaims.get("org-c"), hasKey("groups"));
    }

    private AccessTokenResponse assertSuccessfulCodeGrant() {
        String code = oauth.parseLoginResponse().getCode();
        AccessTokenResponse response = oauth.doAccessTokenRequest(code);
        assertThat(Status.OK, is(Status.fromStatusCode(response.getStatusCode())));
        return response;
    }

    private void enableGroupRoleMappings() {
        ClientScopeRepresentation orgScope = realm.admin().clientScopes().findAll().stream()
                .filter(s -> OIDCLoginProtocolFactory.ORGANIZATION.equals(s.getName()))
                .findAny()
                .orElseThrow();
        ClientScopeResource orgScopeResource = realm.admin().clientScopes().get(orgScope.getId());

        ProtocolMapperRepresentation groupMapper = orgScopeResource.getProtocolMappers().getMappers().stream()
                .filter(m -> OrganizationGroupMembershipMapper.PROVIDER_ID.equals(m.getProtocolMapper()))
                .findAny()
                .orElseThrow();

        groupMapper.getConfig().put(OrganizationGroupMembershipMapper.ADD_GROUP_ROLE_MAPPINGS, Boolean.TRUE.toString());
        orgScopeResource.getProtocolMappers().update(groupMapper.getId(), groupMapper);
    }
}
