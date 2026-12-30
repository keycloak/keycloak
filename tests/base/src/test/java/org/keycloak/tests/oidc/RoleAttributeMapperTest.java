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

package org.keycloak.tests.oidc;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ProtocolMappersResource;
import org.keycloak.admin.client.resource.RoleResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.Constants;
import org.keycloak.protocol.ProtocolMapperUtils;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.AudienceProtocolMapper;
import org.keycloak.protocol.oidc.mappers.HardcodedRole;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.protocol.oidc.mappers.RoleAttributeMapper;
import org.keycloak.protocol.oidc.mappers.RoleNameMapper;
import org.keycloak.protocol.oidc.mappers.UserRealmRoleMappingMapper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientScopeBuilder;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.RoleBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import com.fasterxml.jackson.databind.JsonNode;
import org.hibernate.dialect.OracleDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.keycloak.models.utils.ModelToRepresentation.toRepresentation;

@KeycloakIntegrationTest
public class RoleAttributeMapperTest {

    private static final Map<String, Object> REALM_ROLE_ATTRIBUTES = Map.of(
            "manager", Map.of("department", List.of("sales"), "level", List.of("3")),
            "employee", Map.of("department", List.of("company"), "badge", List.of("blue")),
            "staff", Map.of("department", List.of("sales")));

    private static final Map<String, Object> BILLING_APP_ROLE_ATTRIBUTES = Map.of(
            "approver", Map.of("approval_limit", List.of("10000"), "currency", List.of("EUR", "USD")),
            "manager", Map.of("department", List.of("billing")));

    @InjectRealm(config = RoleAttributeRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void attributeOfRealmRolesIsMergedSortedAndDeduplicated() {
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        AccessTokenResponse response = oauth.doAccessTokenRequest(oauth.doLogin("alice", "password").getCode());

        List<String> expected = List.of("company", "sales");
        Assertions.assertEquals(expected, oauth.verifyToken(response.getAccessToken()).getOtherClaims().get("department"));
        Assertions.assertEquals(expected, oauth.verifyIDToken(response.getIdToken()).getOtherClaims().get("department"));
    }

    @Test
    public void attributeOfRequestingClientRolesIsMergedButNotOfOtherClients() {
        grantTestAppReviewerRole(alice());
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        Assertions.assertEquals(List.of("company", "review", "sales"), accessToken().getOtherClaims().get("department"));
    }

    @Test
    public void attributeOfConfiguredClientRolesIsMergedInsteadOfRequestingClient() {
        grantTestAppReviewerRole(alice());
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "billing-app")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("missing_client_department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "missing-client")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        AccessToken token = accessToken();
        Assertions.assertEquals(List.of("billing", "company", "sales"), token.getOtherClaims().get("department"));
        Assertions.assertEquals(List.of("company", "sales"), token.getOtherClaims().get("missing_client_department"));

        managedRealm.updateClientWithCleanup("billing-app", client -> client.enabled(false));

        Assertions.assertEquals(List.of("company", "sales"), accessToken().getOtherClaims().get("department"));
    }

    @Test
    public void attributeOfServiceAccountRolesIsMergedInClientCredentialsGrant() {
        UserResource serviceAccount = managedRealm.admin().users().get(oauth.clientResource().toRepresentation().getServiceAccountUserId());
        grantTestAppReviewerRole(serviceAccount);
        RoleRepresentation staff = managedRealm.admin().roles().get("staff").toRepresentation();
        serviceAccount.roles().realmLevel().add(List.of(staff));
        managedRealm.cleanup().add(r -> serviceAccount.roles().realmLevel().remove(List.of(staff)));
        ClientResource billingApp = AdminApiUtil.findClientByClientId(managedRealm.admin(), "billing-app");
        String billingAppId = billingApp.toRepresentation().getId();
        RoleRepresentation billingManager = billingApp.roles().get("manager").toRepresentation();
        serviceAccount.roles().clientLevel(billingAppId).add(List.of(billingManager));
        managedRealm.cleanup().add(r -> serviceAccount.roles().clientLevel(billingAppId).remove(List.of(billingManager)));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        AccessTokenResponse response = oauth.doClientCredentialsGrantAccessTokenRequest();

        Assertions.assertEquals(200, response.getStatusCode(), response.getErrorDescription());
        Assertions.assertEquals(List.of("review", "sales"), oauth.verifyToken(response.getAccessToken()).getOtherClaims().get("department"));
    }

    @Test
    public void blankSettingsAreIgnored() {
        grantTestAppReviewerRole(alice());
        addMapper(mapper("role_attributes")
                .config(RoleAttributeMapper.ROLE, "  ")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "  "));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE, "  ")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "  ")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("manager_info")
                .config(RoleAttributeMapper.ROLE, "manager")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "  "));

        AccessToken token = accessToken();
        Map<String, Object> testAppRoleAttributes = Map.of("reviewer", Map.of("department", List.of("review")));
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES,
                        "clients", Map.of("billing-app", BILLING_APP_ROLE_ATTRIBUTES, oauth.getClientId(), testAppRoleAttributes)),
                token.getOtherClaims().get("role_attributes"));
        Assertions.assertEquals(List.of("company", "review", "sales"), token.getOtherClaims().get("department"));
        Assertions.assertEquals(REALM_ROLE_ATTRIBUTES.get("manager"), token.getOtherClaims().get("manager_info"));
    }

    @Test
    public void singleValuedAttributeUsesJsonType() {
        addMapper(mapper("level")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "level")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "long"));

        Assertions.assertEquals(3, accessToken().getOtherClaims().get("level"));
    }

    @Test
    public void firstSortedValueIsUsedWhenNotMultivalued() {
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "false"));

        Assertions.assertEquals("company", accessToken().getOtherClaims().get("department"));
    }

    @Test
    public void sameValueOfSeveralRolesIsMappedWhenNotMultivalued() {
        addRealmRoleAttribute("employee", "region", "emea");
        addRealmRoleAttribute("staff", "region", "emea");
        addMapper(mapper("region")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "region")
                .config(ProtocolMapperUtils.MULTIVALUED, "false"));

        Assertions.assertEquals("emea", accessToken().getOtherClaims().get("region"));
    }

    @Test
    public void noClaimForAttributeOfNoRole() {
        addMapper(mapper("unknown")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "unknown")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        Assertions.assertFalse(accessToken().getOtherClaims().containsKey("unknown"));
    }

    @Test
    public void attributeOfClientRole() {
        addMapper(mapper("approval_limit")
                .config(RoleAttributeMapper.ROLE, "billing-app.approver")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "approval_limit")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "long"));

        Assertions.assertEquals(10000, accessToken().getOtherClaims().get("approval_limit"));
    }

    @Test
    public void attributeOfRoleGrantedThroughComposite() {
        addMapper(mapper("badge")
                .config(RoleAttributeMapper.ROLE, "employee")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "badge"));

        Assertions.assertEquals("blue", accessToken().getOtherClaims().get("badge"));
    }

    @Test
    public void noClaimForRoleNotGrantedToUser() {
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE, "auditor")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department"));

        Assertions.assertFalse(accessToken().getOtherClaims().containsKey("department"));
    }

    @Test
    public void noClaimWhenConfiguredRoleIsDeleted() {
        managedRealm.admin().roles().create(RoleBuilder.create("temporary").attribute("department", "temporary").build());
        managedRealm.cleanup().add(r -> r.roles().list("temporary", true).stream()
                .filter(role -> role.getName().equals("temporary"))
                .forEach(role -> r.roles().deleteRole(role.getName())));
        AdminApiUtil.findUserByUsernameId(managedRealm.admin(), "alice").roles().realmLevel()
                .add(List.of(managedRealm.admin().roles().get("temporary").toRepresentation()));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE, "temporary")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department"));

        Assertions.assertEquals("temporary", accessToken().getOtherClaims().get("department"));

        managedRealm.admin().roles().deleteRole("temporary");

        Assertions.assertFalse(accessToken().getOtherClaims().containsKey("department"));
    }

    @Test
    public void allAttributesOfOneRole() {
        addMapper(mapper("manager_info")
                .config(RoleAttributeMapper.ROLE, "manager")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "String"));
        addMapper(mapper("approver_info")
                .config(RoleAttributeMapper.ROLE, "billing-app.approver")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "String"));

        AccessToken token = accessToken();
        Assertions.assertEquals(REALM_ROLE_ATTRIBUTES.get("manager"), token.getOtherClaims().get("manager_info"));
        Assertions.assertEquals(BILLING_APP_ROLE_ATTRIBUTES.get("approver"), token.getOtherClaims().get("approver_info"));
    }

    @Test
    public void allAttributesOfAllRolesAreGroupedByRealmAndClient() {
        addMapper(mapper("role_attributes").config(OIDCAttributeMapperHelper.JSON_TYPE, "long"));

        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES, "clients", Map.of("billing-app", BILLING_APP_ROLE_ATTRIBUTES)),
                accessToken().getOtherClaims().get("role_attributes"));
    }

    @Test
    public void nestedClaimNames() {
        addMapper(mapper("role_meta.department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("role_meta.manager").config(RoleAttributeMapper.ROLE, "manager"));

        Map<String, Object> expected = Map.of(
                "department", List.of("company", "sales"),
                "manager", REALM_ROLE_ATTRIBUTES.get("manager"));
        Assertions.assertEquals(expected, accessToken().getOtherClaims().get("role_meta"));
    }

    @Test
    public void nestedClaimOfOtherMapperDoesNotPreventObjectClaim() {
        addMapper(mapper("role_info").config(RoleAttributeMapper.ROLE, "manager"));
        addMapper(toRepresentation(UserRealmRoleMappingMapper.create(null, "realm roles", "role_info.roles", true, false, false, true)));

        AccessTokenResponse response = oauth.doPasswordGrantRequest("alice", "password");

        Assertions.assertEquals(200, response.getStatusCode(), response.getErrorDescription());
        Assertions.assertInstanceOf(Map.class, oauth.verifyToken(response.getAccessToken()).getOtherClaims().get("role_info"));
    }

    @Test
    public void objectClaimReplacesObjectClaimWithSameNameEvenIfMultivalued() {
        addMapper(mapper("role_info")
                .name("manager_info")
                .config(RoleAttributeMapper.ROLE, "manager")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("role_info")
                .name("employee_info")
                .config(RoleAttributeMapper.ROLE, "employee")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        Object claim = accessToken().getOtherClaims().get("role_info");
        Assertions.assertInstanceOf(Map.class, claim);
        Assertions.assertTrue(List.of(REALM_ROLE_ATTRIBUTES.get("manager"), REALM_ROLE_ATTRIBUTES.get("employee")).contains(claim),
                String.valueOf(claim));
    }

    @Test
    public void roleAttributeCanBeSetOnObjectMapperThroughAdminApi() {
        ProtocolMappersResource mappers = oauth.clientResource().getProtocolMappers();
        String id = addMapper(toRepresentation(RoleAttributeMapper.create(null, null, null, "badge", "badge", true, false, false, false)));

        ProtocolMapperRepresentation mapper = mappers.getMapperById(id);
        mapper.getConfig().put(RoleAttributeMapper.ROLE_ATTRIBUTE, "badge");
        mappers.update(id, mapper);

        Assertions.assertEquals("blue", accessToken().getOtherClaims().get("badge"));
    }

    @Test
    public void hardcodedRoleAndRoleNameMappersAreIgnored() {
        addMapper(toRepresentation(HardcodedRole.create("hardcoded auditor", "auditor")));
        addMapper(toRepresentation(RoleNameMapper.create("renamed manager", "manager", "boss")));
        addMapper(toRepresentation(UserRealmRoleMappingMapper.create(null, "realm roles", "realm_roles", true, false, false, true)));
        addMapper(mapper("role_attributes"));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        AccessToken token = accessToken();
        List<?> realmRoles = (List<?>) token.getOtherClaims().get("realm_roles");
        Assertions.assertTrue(realmRoles.containsAll(List.of("auditor", "boss")), String.valueOf(realmRoles));
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES, "clients", Map.of("billing-app", BILLING_APP_ROLE_ATTRIBUTES)),
                token.getOtherClaims().get("role_attributes"));
        Assertions.assertEquals(List.of("company", "sales"), token.getOtherClaims().get("department"));
    }

    @Test
    public void rolesOutsideOfClientScopeAreIgnored() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), client -> client.fullScopeEnabled(false));
        RoleRepresentation employee = managedRealm.admin().roles().get("employee").toRepresentation();
        oauth.clientResource().getScopeMappings().realmLevel().add(List.of(employee));
        managedRealm.cleanup().add(r -> oauth.clientResource().getScopeMappings().realmLevel().remove(List.of(employee)));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("manager_info").config(RoleAttributeMapper.ROLE, "manager"));

        AccessToken token = accessToken();
        Assertions.assertEquals(List.of("company"), token.getOtherClaims().get("department"));
        Assertions.assertFalse(token.getOtherClaims().containsKey("manager_info"));
    }

    @Test
    public void rolesFromClientScopeRoleMappingsAreUsedWhenScopeIsRequested() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), client -> client.fullScopeEnabled(false));
        String staffScopeId = AdminApiUtil.findClientScopeByName(managedRealm.admin(), "staff-scope").toRepresentation().getId();
        oauth.clientResource().addOptionalClientScope(staffScopeId);
        managedRealm.cleanup().add(r -> oauth.clientResource().removeOptionalClientScope(staffScopeId));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));

        Assertions.assertFalse(accessToken().getOtherClaims().containsKey("department"));

        oauth.scope("staff-scope");
        managedRealm.cleanup().add(r -> oauth.scope(null));
        Assertions.assertEquals(List.of("sales"), accessToken().getOtherClaims().get("department"));
    }

    @Test
    public void rolesOfDisabledClientAreIgnored() {
        managedRealm.updateClientWithCleanup("billing-app", client -> client.enabled(false));
        addMapper(mapper("role_attributes"));
        addMapper(mapper("approver_info").config(RoleAttributeMapper.ROLE, "billing-app.approver"));

        AccessToken token = accessToken();
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES), token.getOtherClaims().get("role_attributes"));
        Assertions.assertFalse(token.getOtherClaims().containsKey("approver_info"));
    }

    @Test
    public void rolesOfClientsOutsideOfRequestedAudienceAreIgnoredInTokenExchange() {
        enableTokenExchangeWithBillingAppAudience();
        addMapper(mapper("role_attributes"));
        addMapper(mapper("approver_info").config(RoleAttributeMapper.ROLE, "billing-app.approver"));
        String subjectToken = oauth.doPasswordGrantRequest("alice", "password").getAccessToken();

        AccessToken testAppToken = exchangeToken(subjectToken, oauth.getClientId());
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES), testAppToken.getOtherClaims().get("role_attributes"));
        Assertions.assertFalse(testAppToken.getOtherClaims().containsKey("approver_info"));
        AccessToken billingAppToken = exchangeToken(subjectToken, "billing-app");
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES, "clients", Map.of("billing-app", BILLING_APP_ROLE_ATTRIBUTES)),
                billingAppToken.getOtherClaims().get("role_attributes"));
        Assertions.assertEquals(BILLING_APP_ROLE_ATTRIBUTES.get("approver"), billingAppToken.getOtherClaims().get("approver_info"));
    }

    @Test
    public void requestingClientRolesAreMergedOnlyWhenInRequestedAudience() {
        grantTestAppReviewerRole(alice());
        enableTokenExchangeWithBillingAppAudience();
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        String subjectToken = oauth.doPasswordGrantRequest("alice", "password").getAccessToken();

        Assertions.assertEquals(List.of("company", "sales"), exchangeToken(subjectToken, "billing-app").getOtherClaims().get("department"));
        Assertions.assertEquals(List.of("company", "review", "sales"),
                exchangeToken(subjectToken, oauth.getClientId()).getOtherClaims().get("department"));
    }

    @Test
    public void refreshedTokensReflectChangedRoleMappings() {
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "billing-app")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("approval_limit")
                .config(RoleAttributeMapper.ROLE, "billing-app.approver")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "approval_limit")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "long"));
        AccessTokenResponse response = oauth.doPasswordGrantRequest("alice", "password");
        Assertions.assertEquals(List.of("billing", "company", "sales"), oauth.verifyToken(response.getAccessToken()).getOtherClaims().get("department"));

        ClientResource billingApp = AdminApiUtil.findClientByClientId(managedRealm.admin(), "billing-app");
        String billingAppId = billingApp.toRepresentation().getId();
        RoleRepresentation billingManager = billingApp.roles().get("manager").toRepresentation();
        managedRealm.cleanup().add(r -> alice().roles().clientLevel(billingAppId).add(List.of(billingManager)));
        alice().roles().clientLevel(billingAppId).remove(List.of(billingManager));

        AccessTokenResponse refreshed = oauth.doRefreshTokenRequest(response.getRefreshToken());

        Assertions.assertEquals(200, refreshed.getStatusCode(), refreshed.getErrorDescription());
        AccessToken accessToken = oauth.verifyToken(refreshed.getAccessToken());
        Assertions.assertEquals(List.of("company", "sales"), accessToken.getOtherClaims().get("department"));
        Assertions.assertEquals(10000, accessToken.getOtherClaims().get("approval_limit"));
        IDToken idToken = oauth.verifyIDToken(refreshed.getIdToken());
        Assertions.assertEquals(List.of("company", "sales"), idToken.getOtherClaims().get("department"));
        Assertions.assertEquals(10000, idToken.getOtherClaims().get("approval_limit"));
    }

    @Test
    public void attributeOfConfiguredClientRolesIsNotMergedOutsideOfRequestedAudience() {
        enableTokenExchangeWithBillingAppAudience();
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "billing-app")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        String subjectToken = oauth.doPasswordGrantRequest("alice", "password").getAccessToken();

        Assertions.assertEquals(List.of("company", "sales"), exchangeToken(subjectToken, oauth.getClientId()).getOtherClaims().get("department"));
        Assertions.assertEquals(List.of("billing", "company", "sales"), exchangeToken(subjectToken, "billing-app").getOtherClaims().get("department"));
    }

    @Test
    public void requestedAudienceIsKeptWhenRefreshingExchangedToken() {
        enableTokenExchangeWithBillingAppAudience();
        addMapper(mapper("role_attributes"));
        addMapper(mapper("department")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "department")
                .config(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, "billing-app")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        String subjectToken = oauth.doPasswordGrantRequest("alice", "password").getAccessToken();
        AccessTokenResponse exchanged = oauth.tokenExchangeRequest(subjectToken)
                .audience(oauth.getClientId())
                .requestedTokenType(OAuth2Constants.REFRESH_TOKEN_TYPE)
                .send();
        Assertions.assertEquals(200, exchanged.getStatusCode(), exchanged.getErrorDescription());

        AccessTokenResponse refreshed = oauth.doRefreshTokenRequest(exchanged.getRefreshToken());

        Assertions.assertEquals(200, refreshed.getStatusCode(), refreshed.getErrorDescription());
        AccessToken token = oauth.verifyToken(refreshed.getAccessToken());
        Assertions.assertEquals(List.of(oauth.getClientId()), List.of(token.getAudience()));
        Assertions.assertEquals(Map.of("realm", REALM_ROLE_ATTRIBUTES), token.getOtherClaims().get("role_attributes"));
        Assertions.assertEquals(List.of("company", "sales"), token.getOtherClaims().get("department"));
    }

    @Test
    public void claimIsAddedOnlyToConfiguredTokens() throws IOException {
        addMapper(mapper("badge")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "badge")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "false")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_USERINFO, "true")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_INTROSPECTION, "false"));

        AccessTokenResponse response = oauth.doPasswordGrantRequest("alice", "password");

        Assertions.assertEquals("blue", oauth.verifyToken(response.getAccessToken()).getOtherClaims().get("badge"));
        Assertions.assertFalse(oauth.verifyIDToken(response.getIdToken()).getOtherClaims().containsKey("badge"));
        Assertions.assertEquals("blue", oauth.doUserInfoRequest(response.getAccessToken()).getUserInfo().getOtherClaims().get("badge"));
        JsonNode introspection = oauth.doIntrospectionAccessTokenRequest(response.getAccessToken()).asJsonNode();
        Assertions.assertTrue(introspection.get("active").asBoolean());
        Assertions.assertFalse(introspection.has("badge"));
    }

    @Test
    public void claimIsAddedToLightweightAccessTokenWhenEnabled() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), client -> client.attribute(Constants.USE_LIGHTWEIGHT_ACCESS_TOKEN_ENABLED, "true"));
        addMapper(mapper("badge")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "badge")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_LIGHTWEIGHT_ACCESS_TOKEN, "true"));
        addMapper(mapper("level").config(RoleAttributeMapper.ROLE_ATTRIBUTE, "level"));

        AccessToken token = accessToken();
        Assertions.assertEquals("blue", token.getOtherClaims().get("badge"));
        Assertions.assertFalse(token.getOtherClaims().containsKey("level"));
    }

    @Test
    public void claimIsAddedToIntrospectionResponseWhenEnabled() throws IOException {
        addMapper(mapper("badge")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "badge")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_INTROSPECTION, "true"));

        String accessToken = oauth.doPasswordGrantRequest("alice", "password").getAccessToken();

        JsonNode introspection = oauth.doIntrospectionAccessTokenRequest(accessToken).asJsonNode();
        Assertions.assertTrue(introspection.get("active").asBoolean());
        Assertions.assertEquals("blue", introspection.get("badge").asText());
    }

    @Test
    public void jsonAttributeValueIsParsed() {
        addRealmRoleAttribute("employee", "preferences", "{\"theme\":\"dark\"}");
        addMapper(mapper("preferences")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "preferences")
                .config(OIDCAttributeMapperHelper.JSON_TYPE, "JSON"));

        Assertions.assertEquals(Map.of("theme", "dark"), accessToken().getOtherClaims().get("preferences"));
    }

    @Test
    @DatabaseTest
    public void emptyAttributeValueIsKeptUnlessDatabaseStoresItAsNull() {
        addRealmRoleAttribute("employee", "team", "");
        addRealmRoleAttribute("staff", "team", "red");
        addMapper(mapper("team")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "team")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("employee_info").config(RoleAttributeMapper.ROLE, "employee"));

        boolean oracle = runOnServer.fetch(session -> session.getProvider(JpaConnectionProvider.class).getEntityManager()
                .getEntityManagerFactory().unwrap(SessionFactoryImplementor.class)
                .getJdbcServices().getDialect() instanceof OracleDialect, Boolean.class);

        AccessToken token = accessToken();
        if (oracle) {
            // Oracle Database stores an empty string as NULL
            Assertions.assertEquals(List.of("red"), token.getOtherClaims().get("team"));
            Assertions.assertEquals(REALM_ROLE_ATTRIBUTES.get("employee"), token.getOtherClaims().get("employee_info"));
        } else {
            Assertions.assertEquals(List.of("", "red"), token.getOtherClaims().get("team"));
            Assertions.assertEquals(Map.of("department", List.of("company"), "badge", List.of("blue"), "team", List.of("")),
                    token.getOtherClaims().get("employee_info"));
        }
    }

    @Test
    public void nullAttributeValueIsIgnored() {
        addRealmRoleAttribute("employee", "team", "unset");
        String employeeId = managedRealm.admin().roles().get("employee").toRepresentation().getId();
        runOnServer.run(session -> session.getProvider(JpaConnectionProvider.class).getEntityManager()
                .createQuery("update RoleAttributeEntity set value = null where name = 'team' and role.id = :roleId")
                .setParameter("roleId", employeeId)
                .executeUpdate());
        addRealmRoleAttribute("staff", "team", "red");
        managedRealm.admin().clearRealmCache();
        addMapper(mapper("team")
                .config(RoleAttributeMapper.ROLE_ATTRIBUTE, "team")
                .config(ProtocolMapperUtils.MULTIVALUED, "true"));
        addMapper(mapper("employee_info").config(RoleAttributeMapper.ROLE, "employee"));
        addMapper(mapper("role_attributes"));

        AccessToken token = accessToken();
        Assertions.assertEquals(List.of("red"), token.getOtherClaims().get("team"));
        Assertions.assertEquals(REALM_ROLE_ATTRIBUTES.get("employee"), token.getOtherClaims().get("employee_info"));
        Map<?, ?> realmRoles = (Map<?, ?>) ((Map<?, ?>) token.getOtherClaims().get("role_attributes")).get("realm");
        Assertions.assertEquals(REALM_ROLE_ATTRIBUTES.get("employee"), realmRoles.get("employee"));
        Assertions.assertEquals(Map.of("department", List.of("sales"), "team", List.of("red")), realmRoles.get("staff"));
    }

    private ProtocolMapperBuilder mapper(String claimName) {
        return ProtocolMapperBuilder.create()
                .name(claimName)
                .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL)
                .protocolMapper(RoleAttributeMapper.PROVIDER_ID)
                .config(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, claimName)
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, "true");
    }

    private String addMapper(ProtocolMapperBuilder mapper) {
        return addMapper(mapper.build());
    }

    private String addMapper(ProtocolMapperRepresentation mapper) {
        ProtocolMappersResource mappers = oauth.clientResource().getProtocolMappers();
        String id = ApiUtil.getCreatedId(mappers.createMapper(mapper));
        // restoring the client with updateClientWithCleanup removes the mapper as well
        managedRealm.cleanup().add(r -> mappers.getMappers().stream()
                .filter(m -> id.equals(m.getId()))
                .forEach(m -> mappers.delete(id)));
        return id;
    }

    private void addRealmRoleAttribute(String roleName, String name, String value) {
        RoleResource role = managedRealm.admin().roles().get(roleName);
        RoleRepresentation original = role.toRepresentation();
        RoleRepresentation updated = role.toRepresentation();
        updated.singleAttribute(name, value);
        role.update(updated);
        managedRealm.cleanup().add(r -> r.roles().get(roleName).update(original));
    }

    private UserResource alice() {
        return AdminApiUtil.findUserByUsernameId(managedRealm.admin(), "alice");
    }

    private void grantTestAppReviewerRole(UserResource user) {
        ClientResource testApp = oauth.clientResource();
        testApp.roles().create(RoleBuilder.create("reviewer").attribute("department", "review").build());
        managedRealm.cleanup().add(r -> testApp.roles().deleteRole("reviewer"));
        user.roles().clientLevel(testApp.toRepresentation().getId())
                .add(List.of(testApp.roles().get("reviewer").toRepresentation()));
    }

    private void enableTokenExchangeWithBillingAppAudience() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), client -> client
                .attribute(OIDCConfigAttributes.STANDARD_TOKEN_EXCHANGE_ENABLED, "true")
                .attribute(OIDCConfigAttributes.STANDARD_TOKEN_EXCHANGE_REFRESH_ENABLED, OIDCAdvancedConfigWrapper.TokenExchangeRefreshTokenEnabled.SAME_SESSION.name()));
        addMapper(ProtocolMapperBuilder.create()
                .name("billing-app-audience")
                .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL)
                .protocolMapper(AudienceProtocolMapper.PROVIDER_ID)
                .config(AudienceProtocolMapper.INCLUDED_CLIENT_AUDIENCE, "billing-app")
                .config(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, "true"));
    }

    private AccessToken exchangeToken(String subjectToken, String audience) {
        AccessTokenResponse response = oauth.tokenExchangeRequest(subjectToken).audience(audience).send();
        Assertions.assertEquals(200, response.getStatusCode(), response.getErrorDescription());
        AccessToken token = oauth.verifyToken(response.getAccessToken());
        Assertions.assertEquals(List.of(audience), List.of(token.getAudience()));
        return token;
    }

    private AccessToken accessToken() {
        return oauth.verifyToken(oauth.doPasswordGrantRequest("alice", "password").getAccessToken());
    }

    public static class RoleAttributeRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm
                    .realmRoles(
                            RoleBuilder.create("manager")
                                    .attribute("department", "sales")
                                    .attribute("level", "3")
                                    .composite(true)
                                    .realmComposite("employee"),
                            RoleBuilder.create("employee")
                                    .attribute("department", "company")
                                    .attribute("badge", "blue"),
                            RoleBuilder.create("staff")
                                    .attribute("department", "sales"),
                            RoleBuilder.create("auditor")
                                    .attribute("department", "audit"))
                    .clients(ClientBuilder.create("billing-app").bearerOnly(true))
                    .clientRoles("billing-app",
                            RoleBuilder.create("approver")
                                    .attribute("approval_limit", "10000")
                                    .attributes(Map.of("currency", List.of("USD", "EUR"))),
                            RoleBuilder.create("manager")
                                    .attribute("department", "billing"))
                    .clientScopes(ClientScopeBuilder.create()
                            .name("staff-scope")
                            .protocol(OIDCLoginProtocol.LOGIN_PROTOCOL))
                    .addClientScopeRealmRoleMapping("staff-scope", "staff")
                    .groups(GroupBuilder.create("staff").realmRoles("staff"))
                    .users(UserBuilder.create("alice")
                            .password("password")
                            .email("alice@localhost")
                            .name("Alice", "Doe")
                            .realmRoles("manager")
                            .clientRoles("billing-app", "approver", "manager")
                            .groups("/staff"));
        }
    }
}
