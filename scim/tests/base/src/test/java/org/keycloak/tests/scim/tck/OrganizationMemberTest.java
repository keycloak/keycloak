package org.keycloak.tests.scim.tck;

import java.util.List;
import java.util.Set;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.scim.client.ScimClient;
import org.keycloak.scim.protocol.request.PatchRequest;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.resourcetype.ResourceType;
import org.keycloak.scim.resource.schema.Schema;
import org.keycloak.scim.resource.user.User;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.scim.client.annotations.InjectScimClient;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class OrganizationMemberTest extends AbstractOrganizationScimTest {

    @InjectScimClient(clientId = "scim-org-view", attachTo = "scim-org-view")
    ScimClient viewClient;

    @Test
    public void testViewPermissionAllowsReadsOnly() {
        OrganizationRepresentation orgC = createOrganization(KeycloakModelUtils.generateId());
        grantOrganization(createScimClient("scim-org-view"), orgC, Set.of(AdminPermissionsSchema.VIEW));
        String memberId = createRealmUser();
        organization(orgC).members().addMember(memberId).close();
        ScimClient viewOrganizationC = viewClient.organization(orgC.getAlias());

        assertEquals(List.of(memberId), viewOrganizationC.users().getAll().getResources().stream().map(User::getId).toList());
        assertFalse(viewOrganizationC.resourceTypes().getAll().getResources().isEmpty());

        User changed = viewOrganizationC.users().get(memberId);
        changed.setEmail(changed.getUserName() + "@changed.org");
        assertStatus(Status.FORBIDDEN, () -> viewOrganizationC.users().create(newUser()));
        assertStatus(Status.FORBIDDEN, () -> viewOrganizationC.users().update(memberId, changed));
        assertStatus(Status.FORBIDDEN, () -> viewOrganizationC.users().patch(memberId, PatchRequest.create().replace("name.givenName", "changed").build()));
        assertStatus(Status.FORBIDDEN, () -> viewOrganizationC.users().delete(memberId));

        UserRepresentation unchanged = realm.admin().users().get(memberId).toRepresentation();
        assertNull(unchanged.getEmail());
        assertNull(unchanged.getFirstName());
        assertTrue(isMember(orgC, memberId));
    }

    @Test
    public void testCreatedUserBecomesManagedMember() {
        User created = organizationA().users().create(newUser());

        assertTrue(isMember(orgA, created.getId()));
        assertEquals(MembershipType.MANAGED, organization(orgA).members().member(created.getId()).toRepresentation().getMembershipType());
        assertFalse(isMember(orgB, created.getId()));
        assertNotNull(realm.admin().users().get(created.getId()).toRepresentation());
        assertTrue(created.getMeta().getLocation().contains("/scim/organizations/" + orgA.getAlias() + "/v2/Users/" + created.getId()));
    }

    @Test
    public void testOnlyMembersAreVisible() {
        User member = organizationA().users().create(newUser());
        User memberOfB = organizationB().users().create(newUser());
        String realmUserId = createRealmUser();

        ListResponse<User> all = organizationA().users().getAll();
        assertEquals(1, all.getTotalResults());
        assertEquals(List.of(member.getId()), all.getResources().stream().map(User::getId).toList());

        ListResponse<User> filtered = organizationA().users().search("userName eq \"" + member.getUserName() + "\"");
        assertEquals(1, filtered.getTotalResults());

        assertEquals(0, organizationA().users().search("userName eq \"" + memberOfB.getUserName() + "\"").getTotalResults());
        assertEquals(0, organizationA().users().search("userName pr").getResources().stream()
                .filter(user -> user.getId().equals(realmUserId) || user.getId().equals(memberOfB.getId())).count());
    }

    @Test
    public void testUsersOutsideOrganizationAreNotFound() {
        User memberOfB = organizationB().users().create(newUser());
        String realmUserId = createRealmUser();
        ScimClient organizationA = organizationA();

        for (String id : List.of(memberOfB.getId(), realmUserId)) {
            assertNull(organizationA.users().get(id));
            assertStatus(Status.NOT_FOUND, () -> organizationA.users().update(id, newUser()));
            assertStatus(Status.NOT_FOUND, () -> organizationA.users().patch(id, PatchRequest.create().replace("name.givenName", "changed").build()));
            assertStatus(Status.NOT_FOUND, () -> organizationA.users().delete(id));
        }

        assertNotNull(realm.admin().users().get(memberOfB.getId()).toRepresentation());
        assertTrue(isMember(orgB, memberOfB.getId()));
    }

    @Test
    public void testOtherOrganizationAndRealmEndpointAreForbidden() {
        assertStatus(Status.FORBIDDEN, () -> clientA.organization(orgB.getAlias()).users().getAll());
        assertStatus(Status.FORBIDDEN, () -> clientA.organization(orgB.getAlias()).users().create(newUser()));
        assertStatus(Status.FORBIDDEN, () -> clientA.users().getAll());
        assertStatus(Status.FORBIDDEN, () -> clientA.users().create(newUser()));
    }

    @Test
    public void testRealmUserManagerNeedsOrganizationPermission() {
        assertStatus(Status.FORBIDDEN, () -> client.organization(orgA.getAlias()).users().getAll());
        assertStatus(Status.FORBIDDEN, () -> client.organization(orgA.getAlias()).users().create(newUser()));
    }

    @Test
    public void testUpdateAndPatchMember() {
        ScimClient organizationA = organizationA();
        User member = organizationA.users().create(newUser());

        member.setEmail(member.getUserName() + "@org-a.org");
        organizationA.users().update(member.getId(), member);
        assertEquals(member.getEmail(), realm.admin().users().get(member.getId()).toRepresentation().getEmail());

        organizationA.users().patch(member.getId(), PatchRequest.create().replace("name.givenName", "Patched").build());
        assertEquals("Patched", realm.admin().users().get(member.getId()).toRepresentation().getFirstName());
    }

    @Test
    public void testDeleteRemovesUser() {
        User member = organizationA().users().create(newUser());

        organizationA().users().delete(member.getId());

        assertTrue(realm.admin().users().search(member.getUserName(), true).isEmpty());
    }

    @Test
    public void testDeleteMemberOfAnotherOrganizationOnlyRemovesMembership() {
        User member = organizationA().users().create(newUser());
        organization(orgB).members().addMember(member.getId()).close();

        organizationA().users().delete(member.getId());

        assertFalse(isMember(orgA, member.getId()));
        assertTrue(isMember(orgB, member.getId()));
        assertNotNull(realm.admin().users().get(member.getId()).toRepresentation());
    }

    @Test
    public void testOnlyOwningOrganizationChangesSharedMember() {
        User active = newUser();
        active.setActive(true);
        User member = organizationA().users().create(active);
        organization(orgB).members().addMember(member.getId()).close();
        User changed = organizationB().users().get(member.getId());
        changed.setEmail(changed.getUserName() + "@changed.org");

        assertStatus(Status.FORBIDDEN, () -> organizationB().users().update(member.getId(), changed));
        assertStatus(Status.FORBIDDEN, () -> organizationB().users().patch(member.getId(), PatchRequest.create().replace("active", "false").build()));
        UserRepresentation unchanged = realm.admin().users().get(member.getId()).toRepresentation();
        assertTrue(unchanged.isEnabled());
        assertNull(unchanged.getEmail());

        organizationA().users().patch(member.getId(), PatchRequest.create().replace("active", "false").build());
        assertFalse(realm.admin().users().get(member.getId()).toRepresentation().isEnabled());

        organizationB().users().delete(member.getId());
        assertFalse(isMember(orgB, member.getId()));
        assertTrue(isMember(orgA, member.getId()));
    }

    @Test
    public void testUnmanagedMemberOfSeveralOrganizationsCannotBeChanged() {
        String memberId = createRealmUser();
        organization(orgA).members().addMember(memberId).close();
        organization(orgB).members().addMember(memberId).close();

        assertStatus(Status.FORBIDDEN, () -> organizationA().users().patch(memberId, PatchRequest.create().replace("active", "false").build()));
        assertTrue(realm.admin().users().get(memberId).toRepresentation().isEnabled());

        organizationA().users().delete(memberId);
        assertFalse(isMember(orgA, memberId));
        assertTrue(isMember(orgB, memberId));
    }

    @Test
    public void testUnmanagedMemberOfOneOrganizationCanBeChanged() {
        String memberId = createRealmUser();
        organization(orgA).members().addMember(memberId).close();

        organizationA().users().patch(memberId, PatchRequest.create().replace("active", "false").build());

        assertFalse(realm.admin().users().get(memberId).toRepresentation().isEnabled());
    }

    @Test
    public void testMemberWithAdminRoleCannotBeChanged() {
        String adminId = createMemberOfB();
        realm.admin().users().get(adminId).roles().clientLevel(realmManagementId()).add(List.of(manageUsersRole()));

        assertAdminMemberProtected(adminId);
    }

    @Test
    public void testMemberWithAdminRoleFromRealmGroupCannotBeChanged() {
        String adminId = createMemberOfB();
        GroupRepresentation group = new GroupRepresentation();
        group.setName(KeycloakModelUtils.generateId());
        String groupId;
        try (Response response = realm.admin().groups().add(group)) {
            groupId = ApiUtil.getCreatedId(response);
        }
        realm.admin().groups().group(groupId).roles().clientLevel(realmManagementId()).add(List.of(manageUsersRole()));
        realm.admin().users().get(adminId).joinGroup(groupId);

        assertAdminMemberProtected(adminId);
    }

    private String createMemberOfB() {
        String memberId = createRealmUser();
        organization(orgB).members().addMember(memberId).close();
        return memberId;
    }

    private void assertAdminMemberProtected(String adminId) {
        User changed = organizationB().users().get(adminId);
        changed.setEmail(changed.getUserName() + "@changed.org");

        assertNull(changed.getActive());
        assertStatus(Status.FORBIDDEN, () -> organizationB().users().patch(adminId, PatchRequest.create().replace("active", "false").build()));
        assertStatus(Status.FORBIDDEN, () -> organizationB().users().update(adminId, changed));
        assertStatus(Status.FORBIDDEN, () -> organizationB().users().delete(adminId));

        UserRepresentation unchanged = realm.admin().users().get(adminId).toRepresentation();
        assertTrue(unchanged.isEnabled());
        assertNull(unchanged.getEmail());
        assertTrue(isMember(orgB, adminId));
    }

    private String realmManagementId() {
        return realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
    }

    private RoleRepresentation manageUsersRole() {
        return realm.admin().clients().get(realmManagementId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
    }

    @Test
    public void testServiceAccountMembersAreNotListed() {
        User member = organizationA().users().create(newUser());
        ClientRepresentation serviceClient = createScimClient(KeycloakModelUtils.generateId());
        String serviceAccountId = realm.admin().clients().get(serviceClient.getId()).toRepresentation().getServiceAccountUserId();
        organization(orgA).members().addMember(serviceAccountId).close();

        ListResponse<User> all = organizationA().users().getAll();

        assertEquals(1, all.getTotalResults());
        assertEquals(List.of(member.getId()), all.getResources().stream().map(User::getId).toList());
    }

    @Test
    public void testPaginationCountsOnlyMembers() {
        User first = organizationA().users().create(newUser());
        User second = organizationA().users().create(newUser());
        organizationB().users().create(newUser());
        createRealmUser();
        ClientRepresentation serviceClient = createScimClient(KeycloakModelUtils.generateId());
        String serviceAccountId = realm.admin().clients().get(serviceClient.getId()).toRepresentation().getServiceAccountUserId();
        organization(orgA).members().addMember(serviceAccountId).close();

        ListResponse<User> firstPage = organizationA().users().search(null, 1, 1);
        ListResponse<User> secondPage = organizationA().users().search(null, 2, 1);
        ListResponse<User> filteredPage = organizationA().users().search("userName pr", 1, 1);

        assertEquals(2, firstPage.getTotalResults());
        assertEquals(1, firstPage.getResources().size());
        assertEquals(2, secondPage.getTotalResults());
        assertEquals(1, secondPage.getResources().size());
        assertEquals(Set.of(first.getId(), second.getId()), Set.of(firstPage.getResources().get(0).getId(), secondPage.getResources().get(0).getId()));
        assertEquals(2, filteredPage.getTotalResults());
        assertEquals(1, filteredPage.getResources().size());
    }

    @Test
    public void testOrganizationAliasIsEncoded() {
        OrganizationRepresentation special = createOrganization("org?with#special&chars=1%41");
        grantOrganization(realm.admin().clients().findByClientId("scim-org-a").get(0), special);

        User member = clientA.organization(special.getAlias()).users().create(newUser());

        assertTrue(isMember(special, member.getId()));
    }

    @Test
    public void testDotSegmentAliasesAreRejectedByClient() {
        assertThrows(IllegalArgumentException.class, () -> clientA.organization("."));
        assertThrows(IllegalArgumentException.class, () -> clientA.organization(".."));
    }

    @Test
    public void testOrganizationClientCanBeScopedAgain() {
        User member = organizationA().users().create(newUser());

        ListResponse<User> members = clientA.organization(orgB.getAlias()).organization(orgA.getAlias()).users().getAll();

        assertEquals(List.of(member.getId()), members.getResources().stream().map(User::getId).toList());
    }

    @Test
    public void testUnknownOrganizationAndUnsupportedResourceTypeAreNotFound() {
        assertStatus(Status.NOT_FOUND, () -> clientA.organization("unknown").users().getAll());
        assertStatus(Status.NOT_FOUND, () -> organizationA().get("Unknown"));
        assertStatus(Status.NOT_FOUND, () -> organizationA().groups().getAll("displayName pr"));
    }

    @Test
    public void testDiscoveryEndpoints() {
        ScimClient organizationA = organizationA();

        assertNotNull(organizationA.config().get());
        assertEquals(List.of("User"), organizationA.resourceTypes().getAll().getResources().stream().map(ResourceType::getName).toList());
        List<String> schemas = organizationA.schemas().getAll().getResources().stream().map(Schema::getId).toList();
        assertTrue(schemas.contains(Scim.USER_CORE_SCHEMA));
        assertFalse(schemas.contains(Scim.GROUP_CORE_SCHEMA));
    }
}
