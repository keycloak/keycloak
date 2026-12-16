/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.organization.authz;


import java.util.List;

import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.OrganizationModel;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class OrganizationAdminRolesPermissionsTest extends AbstractOrganizationTest {

    @InjectRealm(config = OrganizationAdminPermissionsRealmConfig.class)
    ManagedRealm realm;

    @InjectMailServer
    MailServer mailServer;

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @Test
    public void testManageRealmRole() {
        try (
                Keycloak manageRealmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build();
                Keycloak userAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("test-user").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build();
        ) {
            RealmResource realmAdminResource = manageRealmAdminClient.realm(realm.getName());
            RealmResource realmUserResource = userAdminClient.realm(realm.getName());

            /* Org */
            //create org
            OrganizationRepresentation orgRep = createRepresentation("testOrg", "testOrg.org");
            String orgId;
            try (
                    Response userResponse = realmUserResource.organizations().create(orgRep);
                    Response adminResponse = realmAdminResource.organizations().create(orgRep)
            ) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
                assertThat(adminResponse.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(adminResponse);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            //search for org
            try {
                realmUserResource.organizations().search("testOrg.org");
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            assertThat(realmAdminResource.organizations().search("testOrg.org"), Matchers.notNullValue());

            //get org
            try {
                realmUserResource.organizations().get(orgId).toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            assertThat(realmAdminResource.organizations().get(orgId).toRepresentation(), Matchers.notNullValue());

            //update org
            try (Response userResponse = realmUserResource.organizations().get(orgId).update(orgRep)) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }

            //delete org
            try (Response userResponse = realmUserResource.organizations().get(orgId).delete()) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }

            /* IdP */
            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("dummy");
            idpRep.setProviderId("oidc");
            realmAdminResource.identityProviders().create(idpRep).close();

            //create IdP
            try (
                    Response userResponse = realmUserResource.organizations().get(orgId).identityProviders().addIdentityProvider(idpRep.getAlias());
                    Response adminResponse = realmAdminResource.organizations().get(orgId).identityProviders().addIdentityProvider(idpRep.getAlias())
            ) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
                assertThat(adminResponse.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
                realm.cleanup().add(r -> r.organizations().get(orgId).identityProviders().get(idpRep.getAlias()).delete().close());
            }

            //get IdP
            try {
                //we should get 403, not 400 or 404 etc.
                realmUserResource.organizations().get("non-existing").identityProviders().get(idpRep.getAlias()).toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            try {
                realmUserResource.organizations().get(orgId).identityProviders().get(idpRep.getAlias()).toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            assertThat(realmAdminResource.organizations().get(orgId).identityProviders().get(idpRep.getAlias()).toRepresentation(), Matchers.notNullValue());

            //delete IdP
            try (Response userResponse = realmUserResource.organizations().get(orgId).identityProviders().get(idpRep.getAlias()).delete()) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }

            /* Members */
            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testOrg.org")
                    .email("user@testOrg.org")
                    .build();

            try (Response response = realmAdminResource.users().create(userRep)) {
                userRep.setId(ApiUtil.getCreatedId(response));
            }

            String userId;

            //create member
            try (
                    Response userResponse = realmUserResource.organizations().get(orgId).members().addMember(userRep.getId());
                    Response adminResponse = realmAdminResource.organizations().get(orgId).members().addMember(userRep.getId())
            ) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
                assertThat(adminResponse.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                userId = ApiUtil.getCreatedId(adminResponse);
                assertThat(userId, Matchers.notNullValue());
                realm.cleanup().add(r -> r.organizations().get(orgId).members().member(userId).delete().close());
            }

            //get members
            try {
                //we should get 403, not 400 or 404 etc.
                realmUserResource.organizations().get("non-existing").members().list(-1, -1);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            try {
                realmUserResource.organizations().get(orgId).members().list(-1, -1);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            assertThat(realmAdminResource.organizations().get(orgId).members().list(-1, -1), Matchers.notNullValue());

            //get member
            try {
                realmUserResource.organizations().get(orgId).members().member(userId).toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
            assertThat(realmAdminResource.organizations().get(orgId).members().member(userId).toRepresentation(), Matchers.notNullValue());

            //delete member
            try (Response userResponse = realmUserResource.organizations().get(orgId).members().member(userId).delete()) {
                assertThat(userResponse.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }
    }

    @Test
    public void testManageOrganizationsRole() {
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            // create org
            OrganizationRepresentation orgRep = createRepresentation("testManageOrg", "testManageOrg.org");
            String orgId;
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            // search org
            assertThat(manageOrgsResource.organizations().search("testManageOrg"), Matchers.notNullValue());

            // get org
            assertThat(manageOrgsResource.organizations().get(orgId).toRepresentation(), Matchers.notNullValue());

            // update org
            try (Response response = manageOrgsResource.organizations().get(orgId).update(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }

            // add member
            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testManageOrg.org")
                    .email("user@testManageOrg.org")
                    .build();
            try (Response response = manageOrgsResource.users().create(userRep)) {
                userRep.setId(ApiUtil.getCreatedId(response));
            }
            try (Response response = manageOrgsResource.organizations().get(orgId).members().addMember(userRep.getId())) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }

            // get members
            assertThat(manageOrgsResource.organizations().get(orgId).members().list(-1, -1), Matchers.notNullValue());

            // delete member
            try (Response response = manageOrgsResource.organizations().get(orgId).members().member(userRep.getId()).delete()) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }

            // delete org
            try (Response response = manageOrgsResource.organizations().get(orgId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }
    }

    @Test
    public void testViewOrganizationsRole() {
        // first create an org and a member with the realmAdmin
        OrganizationRepresentation orgRep = createRepresentation("testViewOrg", "testViewOrg.org");
        String orgId;
        String userId;
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());
            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testViewOrg.org")
                    .email("user@testViewOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }
        }

        try (
                Keycloak viewOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsResource = viewOrgsClient.realm(realm.getName());

            // org-level read operations should succeed
            assertThat(viewOrgsResource.organizations().search("testViewOrg"), Matchers.notNullValue());
            assertThat(viewOrgsResource.organizations().get(orgId).toRepresentation(), Matchers.notNullValue());

            // member listing should fail - view-organizations alone is not enough, requires user query permission
            try {
                viewOrgsResource.organizations().get(orgId).members().list(-1, -1);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            // getOrganizations for a member should fail - requires view-users
            try {
                viewOrgsResource.organizations().members().getOrganizations(userId, true);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            // write operations should fail
            try (Response response = viewOrgsResource.organizations().create(createRepresentation("anotherOrg", "anotherOrg.org"))) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
            try (Response response = viewOrgsResource.organizations().get(orgId).update(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
            try (Response response = viewOrgsResource.organizations().get(orgId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }
    }

    @Test
    public void testViewRealmRoleBackwardCompat() {
        // first create an org with the realmAdmin
        OrganizationRepresentation orgRep = createRepresentation("testViewRealmOrg", "testViewRealmOrg.org");
        String orgId;
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            try (Response response = realmAdminClient.realm(realm.getName()).organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }
        }
    }

    @Test
    public void testViewOrganizationsWithViewUsersRole() {
        // first create an org and add a member with the realmAdmin
        OrganizationRepresentation orgRep = createRepresentation("testViewOrgsUsersOrg", "testViewOrgsUsersOrg.org");
        String orgId;
        String userId;
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());
            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testViewOrgsUsersOrg.org")
                    .email("user@testViewOrgsUsersOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }
        }

        // view-orgs-and-users-admin has view-organizations + view-users
        try (
                Keycloak viewOrgsAndUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-and-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsAndUsersResource = viewOrgsAndUsersClient.realm(realm.getName());

            // org-level reads should succeed
            assertThat(viewOrgsAndUsersResource.organizations().search("testViewOrgsUsersOrg"), Matchers.notNullValue());
            assertThat(viewOrgsAndUsersResource.organizations().get(orgId).toRepresentation(), Matchers.notNullValue());

            // member listing should succeed - has both view-organizations and view-users (which implies query-users)
            assertThat(viewOrgsAndUsersResource.organizations().get(orgId).members().list(-1, -1), Matchers.not(Matchers.empty()));

            // get specific member should succeed
            assertThat(viewOrgsAndUsersResource.organizations().get(orgId).members().member(userId).toRepresentation(), Matchers.notNullValue());

            // member count should succeed
            assertThat(viewOrgsAndUsersResource.organizations().get(orgId).members().count(), equalTo(1L));

            // getOrganizations for a member should succeed — both top-level and per-org paths
            assertThat(viewOrgsAndUsersResource.organizations().members().getOrganizations(userId, true), Matchers.not(Matchers.empty()));
            assertThat(viewOrgsAndUsersResource.organizations().get(orgId).members().member(userId).getOrganizations(), Matchers.not(Matchers.empty()));

            // write operations should fail
            try (Response response = viewOrgsAndUsersResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
            try (Response response = viewOrgsAndUsersResource.organizations().get(orgId).members().member(userId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }
    }

    @Test
    public void testMemberGroupsFilterRolesTheCallerCannotView() {
        String orgId;
        String userId;
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());
            try (Response response = realmAdminResource.organizations().create(createRepresentation("memberGroupsRolesOrg", "memberGroupsRolesOrg.org"))) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            try (Response response = realmAdminResource.users().create(UserBuilder.create()
                    .username("user@memberGroupsRolesOrg.org").email("user@memberGroupsRolesOrg.org").build())) {
                userId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.users().delete(userId).close());
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }

            ClientRepresentation client = new ClientRepresentation();
            client.setClientId("member-groups-roles-client");
            String clientUuid;
            try (Response response = realmAdminResource.clients().create(client)) {
                clientUuid = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.clients().get(clientUuid).remove());
            }
            realmAdminResource.clients().get(clientUuid).roles().create(new RoleRepresentation("member-groups-client-role", null, false));
            RoleRepresentation clientRole = realmAdminResource.clients().get(clientUuid).roles().get("member-groups-client-role").toRepresentation();

            GroupRepresentation group = new GroupRepresentation();
            group.setName("member-groups-roles-group");
            String groupId;
            try (Response response = realmAdminResource.organizations().get(orgId).groups().addTopLevelGroup(group)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                groupId = ApiUtil.getCreatedId(response);
            }
            realmAdminResource.organizations().get(orgId).groups().group(groupId).roles().clientLevel(clientUuid).add(List.of(clientRole));
            realmAdminResource.organizations().get(orgId).groups().group(groupId).addMember(userId);

            // the realm admin can view the client, so the role mapping is returned
            List<GroupRepresentation> groups = realmAdminResource.organizations().get(orgId).members().member(userId).groups(null, null, false);
            assertThat(groups.size(), equalTo(1));
            assertThat(groups.get(0).getClientRoles().get("member-groups-roles-client"), equalTo(List.of("member-groups-client-role")));
        }

        // view-orgs-and-users-admin can view the organization and its members but not the client
        try (
                Keycloak viewOrgsAndUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-and-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            List<GroupRepresentation> groups = viewOrgsAndUsersClient.realm(realm.getName()).organizations().get(orgId)
                    .members().member(userId).groups(null, null, false);
            assertThat(groups.size(), equalTo(1));
            assertTrue(groups.get(0).getClientRoles() == null || !groups.get(0).getClientRoles().containsKey("member-groups-roles-client"));
        }
    }

    @Test
    public void testOrgGroupMembersRequiresQueryUsers() {
        OrganizationRepresentation orgRep = createRepresentation("testGroupMembersOrg", "testGroupMembersOrg.org");
        String orgId;
        String userId;
        String groupId;

        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());

            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            GroupRepresentation groupRep = new GroupRepresentation();
            groupRep.setName("test-group");
            try (Response response = realmAdminResource.organizations().get(orgId).groups().addTopLevelGroup(groupRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                groupId = ApiUtil.getCreatedId(response);
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testGroupMembersOrg.org")
                    .email("user@testGroupMembersOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }
            realmAdminResource.organizations().get(orgId).groups().group(groupId).addMember(userId);
        }

        // view-orgs-admin has view-organizations but NOT query-users — should get 403
        try (
                Keycloak viewOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            try {
                viewOrgsClient.realm(realm.getName()).organizations().get(orgId).groups().group(groupId).getMembers(null, null, null);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
        }

        // view-orgs-and-users-admin has view-organizations + view-users — should succeed
        try (
                Keycloak viewOrgsAndUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-and-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            assertThat(viewOrgsAndUsersClient.realm(realm.getName()).organizations().get(orgId).groups().group(groupId).getMembers(null, null, null),
                    Matchers.not(Matchers.empty()));
        }
    }

    @Test
    public void testIdpLinkingRequiresManageIdentityProviders() {
        // manage-orgs-only-admin has manage-organizations but NOT manage-identity-providers
        // manage-orgs-admin has both manage-organizations AND manage-identity-providers

        String orgId;
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            // create org
            OrganizationRepresentation orgRep = createRepresentation("testIdpOrg", "testIdpOrg.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            // create IdP at realm level (requires manage-identity-providers)
            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("testIdpLink");
            idpRep.setProviderId("oidc");
            manageOrgsResource.identityProviders().create(idpRep).close();
            realm.cleanup().add(r -> r.identityProviders().get(idpRep.getAlias()).remove());

            // manage-orgs-admin (has both roles) can link IdP
            try (Response response = manageOrgsResource.organizations().get(orgId).identityProviders().addIdentityProvider(idpRep.getAlias())) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }

            // unlink so we can test the other user
            manageOrgsResource.organizations().get(orgId).identityProviders().get(idpRep.getAlias()).delete().close();
        }

        // manage-orgs-only-admin (only manage-organizations, no manage-identity-providers) cannot link IdP
        try (
                Keycloak manageOrgsOnlyClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-only-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsOnlyResource = manageOrgsOnlyClient.realm(realm.getName());

            try (Response response = manageOrgsOnlyResource.organizations().get(orgId).identityProviders().addIdentityProvider("testIdpLink")) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // re-link the IdP so we can test unlink
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            try (Response response = manageOrgsClient.realm(realm.getName()).organizations().get(orgId).identityProviders().addIdentityProvider("testIdpLink")) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }

        // manage-orgs-only-admin cannot unlink IdP either (no manage-identity-providers)
        try (
                Keycloak manageOrgsOnlyClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-only-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsOnlyResource = manageOrgsOnlyClient.realm(realm.getName());

            try (Response response = manageOrgsOnlyResource.organizations().get(orgId).identityProviders().get("testIdpLink").delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }
    }

    @Test
    public void testIdpUnlinkingRequiresManageOrganizations() {
        String orgId;

        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("testIdpUnlinkOrg", "testIdpUnlinkOrg.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("testIdpUnlink");
            idpRep.setProviderId("oidc");
            manageOrgsResource.identityProviders().create(idpRep).close();
            realm.cleanup().add(r -> r.identityProviders().get(idpRep.getAlias()).remove());

            try (Response response = manageOrgsResource.organizations().get(orgId).identityProviders().addIdentityProvider(idpRep.getAlias())) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }

        // view-orgs-manage-idps-admin has view-organizations + manage-identity-providers but NOT manage-organizations
        try (
                Keycloak viewOrgsManageIdpsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-idps-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageIdpsResource = viewOrgsManageIdpsClient.realm(realm.getName());

            try (Response response = viewOrgsManageIdpsResource.organizations().get(orgId).identityProviders().get("testIdpUnlink").delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // manage-orgs-admin can unlink
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            try (Response response = manageOrgsResource.organizations().get(orgId).identityProviders().get("testIdpUnlink").delete()) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }
    }

    @Test
    public void testIdpViewRequiresViewIdentityProviders() {
        String orgId;

        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("testIdpViewOrg", "testIdpViewOrg.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("testIdpView");
            idpRep.setProviderId("oidc");
            manageOrgsResource.identityProviders().create(idpRep).close();
            realm.cleanup().add(r -> r.identityProviders().get(idpRep.getAlias()).remove());

            try (Response response = manageOrgsResource.organizations().get(orgId).identityProviders().addIdentityProvider(idpRep.getAlias())) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }

        // view-orgs-admin has view-organizations but NOT view-identity-providers — cannot list or get org IdPs
        try (
                Keycloak viewOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsResource = viewOrgsClient.realm(realm.getName());

            try {
                viewOrgsResource.organizations().get(orgId).identityProviders().getIdentityProviders();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            try {
                viewOrgsResource.organizations().get(orgId).identityProviders().get("testIdpView").toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
        }

        // view-orgs-manage-idps-admin has view-organizations + manage-identity-providers — can list and get org IdPs
        try (
                Keycloak viewOrgsManageIdpsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-idps-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageIdpsResource = viewOrgsManageIdpsClient.realm(realm.getName());

            assertThat(viewOrgsManageIdpsResource.organizations().get(orgId).identityProviders().getIdentityProviders(), Matchers.not(Matchers.empty()));
            assertThat(viewOrgsManageIdpsResource.organizations().get(orgId).identityProviders().get("testIdpView").toRepresentation(), Matchers.notNullValue());
        }
    }

    @Test
    public void testQueryOrganizationsRole() {
        // first create an org and a member with the realm-admin
        OrganizationRepresentation orgRep = createRepresentation("testQueryOrg", "testQueryOrg.org");
        String orgId;
        String userId;
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());
            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testQueryOrg.org")
                    .email("user@testQueryOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }
        }

        // query-orgs-admin has only query-organizations
        try (
                Keycloak queryOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("query-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource queryOrgsResource = queryOrgsClient.realm(realm.getName());

            // search should return empty list - query-organizations without view-organizations
            assertThat(queryOrgsResource.organizations().search("testQueryOrg"), Matchers.empty());

            // count should return 0
            assertThat(queryOrgsResource.organizations().count("testQueryOrg"), equalTo(0L));

            // getOrganizations for a member should fail - requires user view permission
            try {
                queryOrgsResource.organizations().members().getOrganizations(userId);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            // get specific org should fail - requires view-organizations
            try {
                queryOrgsResource.organizations().get(orgId).toRepresentation();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            // write operations should fail
            try (Response response = queryOrgsResource.organizations().create(createRepresentation("anotherOrg", "anotherOrg.org"))) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
            try (Response response = queryOrgsResource.organizations().get(orgId).update(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
            try (Response response = queryOrgsResource.organizations().get(orgId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }
    }

    @Test
    public void testMemberManagementRequiresManageUsers() {
        // manage-orgs-only-admin has manage-organizations but NOT manage-users
        // manage-orgs-admin has both manage-organizations AND manage-users

        String orgId;
        String userId;

        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            // create org
            OrganizationRepresentation orgRep = createRepresentation("testMemberOrg", "testMemberOrg.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            // create a user
            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testMemberOrg.org")
                    .email("user@testMemberOrg.org")
                    .build();
            try (Response response = manageOrgsResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
        }

        // manage-orgs-only-admin (only manage-organizations, no manage-users) cannot add/remove members
        try (
                Keycloak manageOrgsOnlyClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-only-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsOnlyResource = manageOrgsOnlyClient.realm(realm.getName());

            // adding member should fail - requires manage-users
            try (Response response = manageOrgsOnlyResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // manage-orgs-admin (has both roles) can add and remove members
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            try (Response response = manageOrgsResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }

            try (Response response = manageOrgsResource.organizations().get(orgId).members().member(userId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }
    }

    @Test
    public void testInvitationRequiresManageOrganizations() {
        String orgId;
        String userId;

        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("testInviteOrg", "testInviteOrg.org");
            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testInviteOrg.org")
                    .email("user@testInviteOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
        }

        // view-orgs-manage-users-admin has view-organizations + manage-users but NOT manage-organizations
        try (
                Keycloak viewOrgsManageUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageUsersResource = viewOrgsManageUsersClient.realm(realm.getName());

            // inviteUser should fail
            try (Response response = viewOrgsManageUsersResource.organizations().get(orgId).members().inviteUser("newinvite@testInviteOrg.org", "New", "User")) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }

            // inviteExistingUser should fail
            try (Response response = viewOrgsManageUsersResource.organizations().get(orgId).members().inviteExistingUser(userId)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // manage-orgs-admin has manage-organizations + manage-users — can invite
        String invitationId;
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            try (Response response = manageOrgsResource.organizations().get(orgId).members().inviteUser("newinvite@testInviteOrg.org", "New", "User")) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }

            invitationId = manageOrgsResource.organizations().get(orgId).invitations().list().get(0).getId();
            assertThat(manageOrgsResource.organizations().get(orgId).invitations().get(invitationId), Matchers.notNullValue());
        }

        // view-orgs-admin (view-organizations only) cannot list or get invitations
        try (
                Keycloak viewOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsResource = viewOrgsClient.realm(realm.getName());

            try {
                viewOrgsResource.organizations().get(orgId).invitations().list();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            try {
                viewOrgsResource.organizations().get(orgId).invitations().get(invitationId);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}
        }

        // view-orgs-manage-users-admin cannot list, get, delete, or resend invitations
        try (
                Keycloak viewOrgsManageUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageUsersResource = viewOrgsManageUsersClient.realm(realm.getName());

            try {
                viewOrgsManageUsersResource.organizations().get(orgId).invitations().list();
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            try {
                viewOrgsManageUsersResource.organizations().get(orgId).invitations().get(invitationId);
                fail("Expected ForbiddenException");
            } catch (ForbiddenException expected) {}

            try (Response response = viewOrgsManageUsersResource.organizations().get(orgId).invitations().delete(invitationId)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }

            try (Response response = viewOrgsManageUsersResource.organizations().get(orgId).invitations().resend(invitationId)) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // manage-orgs-admin can delete invitations
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            try (Response response = manageOrgsResource.organizations().get(orgId).invitations().delete(invitationId)) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }
    }

    @Test
    public void testRemoveMemberRequiresManageOrganizations() {
        String orgId;
        String userId;

        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource realmAdminResource = realmAdminClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("testRemoveMemberOrg", "testRemoveMemberOrg.org");
            try (Response response = realmAdminResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            UserRepresentation userRep = UserBuilder.create()
                    .username("user@testRemoveMemberOrg.org")
                    .email("user@testRemoveMemberOrg.org")
                    .build();
            try (Response response = realmAdminResource.users().create(userRep)) {
                userId = ApiUtil.getCreatedId(response);
            }
            try (Response response = realmAdminResource.organizations().get(orgId).members().addMember(userId)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
            }
        }

        // view-orgs-manage-users-admin has view-organizations + manage-users but NOT manage-organizations
        try (
                Keycloak viewOrgsManageUsersClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-users-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageUsersResource = viewOrgsManageUsersClient.realm(realm.getName());

            try (Response response = viewOrgsManageUsersResource.organizations().get(orgId).members().member(userId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.FORBIDDEN.getStatusCode()));
            }
        }

        // manage-orgs-admin has manage-organizations + manage-users — can remove members
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            try (Response response = manageOrgsResource.organizations().get(orgId).members().member(userId).delete()) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }
    }

    @Test
    public void testGenericIdpEndpointCannotBindOrganization() {
        String orgId;
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("genericIdpBindOrg", "genericidpbind.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }
        }

        // view-orgs-manage-idps-admin has view-organizations + manage-identity-providers but NOT manage-organizations
        try (
                Keycloak viewOrgsManageIdpsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-orgs-manage-idps-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewOrgsManageIdpsResource = viewOrgsManageIdpsClient.realm(realm.getName());

            // create IdP via generic endpoint with organizationId set — binding should be stripped
            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("genericOrgBoundIdp");
            idpRep.setProviderId("oidc");
            idpRep.setOrganizationLinks(List.of(new OrganizationIdentityProviderLinkRepresentation(orgId)));

            try (Response response = viewOrgsManageIdpsResource.identityProviders().create(idpRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                realm.cleanup().add(r -> r.identityProviders().get("genericOrgBoundIdp").remove());
            }

            IdentityProviderRepresentation created = viewOrgsManageIdpsResource
                    .identityProviders().get("genericOrgBoundIdp").toRepresentation();
            assertTrue(created.getOrganizationLinks() == null || created.getOrganizationLinks().isEmpty(),
                    "Generic IdP create should not bind the IdP to an organization");

            // update the IdP via generic endpoint with organizationLinks set — binding should still be stripped
            created.setOrganizationLinks(List.of(new OrganizationIdentityProviderLinkRepresentation(orgId)));
            created.getConfig().put(OrganizationModel.ORGANIZATION_ATTRIBUTE, orgId);
            viewOrgsManageIdpsResource.identityProviders().get("genericOrgBoundIdp").update(created);

            IdentityProviderRepresentation updated = viewOrgsManageIdpsResource
                    .identityProviders().get("genericOrgBoundIdp").toRepresentation();
            assertTrue(updated.getOrganizationLinks() == null || updated.getOrganizationLinks().isEmpty(),
                    "Generic IdP update should not bind the IdP to an organization");
        }

        // verify the org has no linked IdPs
        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());
            assertThat(manageOrgsResource.organizations().get(orgId).identityProviders().getIdentityProviders(),
                    Matchers.empty());
        }
    }

    @Test
    public void testGenericIdpEndpointStripsOrgLinksWithoutOrgPermission() {
        String orgId;

        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            OrganizationRepresentation orgRep = createRepresentation("testLinkLeakOrg", "testLinkLeak.org");
            try (Response response = manageOrgsResource.organizations().create(orgRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgId).delete().close());
            }

            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("leakTestIdp");
            idpRep.setProviderId("oidc");
            manageOrgsResource.identityProviders().create(idpRep).close();
            realm.cleanup().add(r -> r.identityProviders().get("leakTestIdp").remove());

            try (Response response = manageOrgsResource.organizations().get(orgId).identityProviders().addIdentityProvider("leakTestIdp")) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
        }

        // view-idps-only-admin has view-identity-providers but NO view-organizations
        try (
                Keycloak viewIdpsOnlyClient = adminClientFactory.create()
                        .realm(realm.getName()).username("view-idps-only-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource viewIdpsResource = viewIdpsOnlyClient.realm(realm.getName());

            // GET via generic endpoint — org links should be stripped
            IdentityProviderRepresentation rep = viewIdpsResource.identityProviders().get("leakTestIdp").toRepresentation();
            assertThat(rep, Matchers.notNullValue());
            assertTrue(rep.getOrganizationLinks() == null || rep.getOrganizationLinks().isEmpty(),
                    "Generic IdP GET should not expose organization links to admin without view-organizations permission");

            // list via generic endpoint (non-brief) — org links should also be stripped
            List<IdentityProviderRepresentation> idps = viewIdpsResource.identityProviders().find("leakTestIdp", false, null, null);
            assertThat(idps, Matchers.not(Matchers.empty()));
            for (IdentityProviderRepresentation listed : idps) {
                assertTrue(listed.getOrganizationLinks() == null || listed.getOrganizationLinks().isEmpty(),
                        "Generic IdP list should not expose organization links to admin without view-organizations permission");
            }
        }

        // realm-admin (with manage-realm which implies view-organizations) SHOULD see the links
        try (
                Keycloak realmAdminClient = adminClientFactory.create()
                        .realm(realm.getName()).username("realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            IdentityProviderRepresentation rep = realmAdminClient.realm(realm.getName()).identityProviders().get("leakTestIdp").toRepresentation();
            assertThat(rep.getOrganizationLinks(), Matchers.not(Matchers.empty()));
        }
    }

    @Test
    public void testOrgScopedIdpEndpointReturnsOnlyAuthorizedOrgLink() {
        String orgAId;
        String orgBId;

        try (
                Keycloak manageOrgsClient = adminClientFactory.create()
                        .realm(realm.getName()).username("manage-orgs-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()
        ) {
            RealmResource manageOrgsResource = manageOrgsClient.realm(realm.getName());

            OrganizationRepresentation orgARep = createRepresentation("testScopedOrgA", "testScopedOrgA.org");
            try (Response response = manageOrgsResource.organizations().create(orgARep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgAId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgAId).delete().close());
            }

            OrganizationRepresentation orgBRep = createRepresentation("testScopedOrgB", "testScopedOrgB.org");
            try (Response response = manageOrgsResource.organizations().create(orgBRep)) {
                assertThat(response.getStatus(), equalTo(Status.CREATED.getStatusCode()));
                orgBId = ApiUtil.getCreatedId(response);
                realm.cleanup().add(r -> r.organizations().get(orgBId).delete().close());
            }

            // create IdP and link to both orgs
            IdentityProviderRepresentation idpRep = new IdentityProviderRepresentation();
            idpRep.setAlias("sharedIdp");
            idpRep.setProviderId("oidc");
            manageOrgsResource.identityProviders().create(idpRep).close();
            realm.cleanup().add(r -> r.identityProviders().get("sharedIdp").remove());

            try (Response response = manageOrgsResource.organizations().get(orgAId).identityProviders().addIdentityProvider("sharedIdp")) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }
            try (Response response = manageOrgsResource.organizations().get(orgBId).identityProviders().addIdentityProvider("sharedIdp")) {
                assertThat(response.getStatus(), equalTo(Status.NO_CONTENT.getStatusCode()));
            }

            // verify through Org A's endpoint — should see ONLY Org A's link
            IdentityProviderRepresentation repViaOrgA = manageOrgsResource.organizations().get(orgAId)
                    .identityProviders().get("sharedIdp").toRepresentation();
            assertThat(repViaOrgA.getOrganizationLinks(), Matchers.hasSize(1));
            assertThat(repViaOrgA.getOrganizationLinks().get(0).getOrganizationId(), equalTo(orgAId));

            // verify through Org B's endpoint — should see ONLY Org B's link
            IdentityProviderRepresentation repViaOrgB = manageOrgsResource.organizations().get(orgBId)
                    .identityProviders().get("sharedIdp").toRepresentation();
            assertThat(repViaOrgB.getOrganizationLinks(), Matchers.hasSize(1));
            assertThat(repViaOrgB.getOrganizationLinks().get(0).getOrganizationId(), equalTo(orgBId));
        }
    }

    /**
     * Realm configuration with organizations enabled and test users
     */
    public static class OrganizationAdminPermissionsRealmConfig extends OrganizationRealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            super.configure(realm);
            realm.users(UserBuilder.create("realm-admin")
                    .password("password")
                    .name("realm", "admin")
                    .email("admin-user@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.MANAGE_REALM,
                            AdminRoles.MANAGE_IDENTITY_PROVIDERS,
                            AdminRoles.MANAGE_USERS));
            realm.users(UserBuilder.create("manage-orgs-admin")
                    .password("password")
                    .name("manage", "orgs")
                    .email("manage-orgs-admin@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.MANAGE_ORGANIZATIONS,
                            AdminRoles.MANAGE_IDENTITY_PROVIDERS,
                            AdminRoles.MANAGE_USERS));
            realm.users(UserBuilder.create("view-orgs-admin")
                    .password("password")
                    .name("view", "orgs")
                    .email("view-orgs-admin@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_ORGANIZATIONS));
            realm.users(UserBuilder.create("view-realm-admin")
                    .password("password")
                    .name("view", "realm")
                    .email("view-realm-admin@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_REALM));
            realm.users(UserBuilder.create("manage-orgs-only-admin")
                    .password("password")
                    .name("manage-only", "orgs")
                    .email("manage-orgs-only-admin@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.MANAGE_ORGANIZATIONS));
            realm.users(UserBuilder.create("view-orgs-and-users-admin")
                    .password("password")
                    .name("view", "orgs-and-users")
                    .email("view-orgs-and-users@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_ORGANIZATIONS,
                            AdminRoles.VIEW_USERS));
            realm.users(UserBuilder.create("query-orgs-admin")
                    .password("password")
                    .name("query", "orgs")
                    .email("query-orgs@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.QUERY_ORGANIZATIONS));
            realm.users(UserBuilder.create("view-orgs-manage-users-admin")
                    .password("password")
                    .name("view-orgs", "manage-users")
                    .email("view-orgs-manage-users@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_ORGANIZATIONS,
                            AdminRoles.MANAGE_USERS));
            realm.users(UserBuilder.create("view-orgs-manage-idps-admin")
                    .password("password")
                    .name("view-orgs", "manage-idps")
                    .email("view-orgs-manage-idps@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_ORGANIZATIONS,
                            AdminRoles.MANAGE_IDENTITY_PROVIDERS));
            realm.users(UserBuilder.create("view-idps-only-admin")
                    .password("password")
                    .name("view-idps", "only")
                    .email("view-idps-only@localhost")
                    .emailVerified(true)
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID,
                            AdminRoles.VIEW_IDENTITY_PROVIDERS));
            realm.users(UserBuilder.create("test-user")
                    .password("password")
                    .name("test", "user")
                    .email("test-user@localhost")
                    .emailVerified(true));
            return realm;
        }
    }
}
