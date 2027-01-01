package org.keycloak.tests.scim.tck;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.AccessTokenResponse;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.scim.client.ScimClient;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.protocol.request.PatchRequest;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.group.Group;
import org.keycloak.scim.resource.user.GroupMembership;
import org.keycloak.scim.resource.user.User;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.scim.client.annotations.InjectScimClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.userprofile.config.UPConfigUtils;

import org.apache.http.HttpHeaders;
import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.scim.model.user.AbstractUserModelSchema.ANNOTATION_SCIM_SCHEMA_ATTRIBUTE;
import static org.keycloak.scim.model.user.UserExtensionModelSchema.KEYCLOAK_USER_SCHEMA;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class AuthorizationTest extends AbstractScimTest {

    @InjectRealm(config = ScimRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectScimClient(clientId = "scim-client-restricted", clientSecret = "secret", attachTo = "scim-client-restricted")
    ScimClient noAccessClient;

    @InjectUser
    ManagedUser managedUser;

    @InjectHttpClient
    HttpClient httpClient;

    @BeforeEach
    public void onBefore() {
        createScimClient("scim-client-restricted");
    }

    @Test
    public void testUsersAccessDeniedIfRolesNotGranted() {
        User user = new User();
        user.setUserName("test");
        assertAccessDenied(() -> noAccessClient.users().create(user));
        user.setId(managedUser.getId());
        assertAccessDenied(() -> noAccessClient.users().update(managedUser.getId(), user));
        assertAccessDenied(() -> noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                .add("name.givenName", "new given name")
                .build()));
        assertAccessDenied(() -> noAccessClient.users().get(managedUser.getId()));
        assertAccessDenied(() -> noAccessClient.users().search(""));
        assertAccessDenied(() -> noAccessClient.users().getAll());
        assertAccessDenied(() -> noAccessClient.users().delete(managedUser.getId()));
    }

    @Test
    public void testMissingResourceDoesNotLeakExistence() {
        String missingId = KeycloakModelUtils.generateId();
        User user = new User();
        user.setId(missingId);
        user.setUserName("missing");
        // A caller without any access must receive 403 (not 404) even for a missing
        // resource, so the response code cannot be used to probe whether a given
        // resource id exists.
        assertAccessDenied(() -> noAccessClient.users().get(missingId));
        assertAccessDenied(() -> noAccessClient.users().update(missingId, user));
        assertAccessDenied(() -> noAccessClient.users().patch(missingId, PatchRequest.create()
                .add("name.displayName", "new display name")
                .build()));
        assertAccessDenied(() -> noAccessClient.users().delete(missingId));

        assertAccessDenied(() -> noAccessClient.groups().get(missingId));
        Group resource = new Group();
        resource.setId(missingId);
        resource.setDisplayName("display name");
        assertAccessDenied(() -> noAccessClient.groups().update(missingId, resource));
        assertAccessDenied(() -> noAccessClient.groups().patch(missingId, PatchRequest.create()
                .add("displayName", "new display name")
                .build()));
        assertAccessDenied(() -> noAccessClient.groups().delete(missingId));
    }

    @Test
    public void testUsersQueryRoleAloneReturnsNoResources() {
        // query-users admits the caller to the listing endpoint, but every resource still requires view
        // permission. Without view-users the listing is empty, consistent with the Admin REST API.
        grantAdminRole(AdminRoles.QUERY_USERS);
        ListResponse<User> response = noAccessClient.users().search("");
        assertNotNull(response.getResources(), "Resources array should not be null");
        assertEquals(0, response.getResources().size(), "No user resource may be returned without view permission");
        assertEquals(0, response.getItemsPerPage(), "itemsPerPage should match resources size");
        // Without any fine-grained admin permissions in effect, access is all-or-nothing: the caller cannot view
        // any user, on any page, so totalResults must be zero rather than the unfiltered DB count.
        assertEquals(0, response.getTotalResults(), "totalResults must be zero when the caller cannot view any resource");
    }

    @Test
    public void testUsersQueryRoleAloneDoesNotLeakPersonalData() {
        createUser("leak-probe");
        grantAdminRole(AdminRoles.QUERY_USERS);

        // every way of reaching the listing must be covered, not just GET /Users
        assertNoUsersVisible(noAccessClient.users().getAll());
        assertNoUsersVisible(noAccessClient.users().search(""));
        assertNoUsersVisible(noAccessClient.users().search("userName eq \"leak-probe\""));
        assertNoUsersVisible(noAccessClient.users().getAll("userName sw \"leak\""));
        assertNoUsersVisible(noAccessClient.users().getAll("emails.value eq \"leak-probe@keycloak.org\""));

        // an attribute projection must not be usable to get around the check either
        assertNoUsersVisible(noAccessClient.users().getAll(List.of("userName"), null));
        assertNoUsersVisible(noAccessClient.users().getAll(null, List.of("name", "emails")));
    }

    @Test
    public void testGroupsQueryRoleAloneDoesNotLeakGroups() {
        createGroup("leak-probe-group");
        grantAdminRole(AdminRoles.QUERY_GROUPS);

        assertNoGroupsVisible(noAccessClient.groups().getAll(""));
        assertNoGroupsVisible(noAccessClient.groups().getAll("displayName eq \"leak-probe-group\""));
        assertNoGroupsVisible(noAccessClient.groups().search("displayName sw \"leak\"", null, null));
    }

    @Test
    public void testTotalResultsIsZeroAcrossPagesWhenAccessFullyDenied() {
        // Without fine-grained admin permissions in effect, the per-resource view check evaluates the same way
        // for every resource of this type, so a caller lacking it cannot view any resource, on any page. The
        // listing and the count must agree on that: totalResults is zero regardless of which page is requested,
        // not an unfiltered DB count. See the SCIM pagination documentation.
        createUser("pagination-probe");
        grantAdminRole(AdminRoles.QUERY_USERS);

        ListResponse<User> firstPage = noAccessClient.users().search("", 1, 1);
        assertEquals(0, firstPage.getResources().size(), "no resource may be returned regardless of the page");
        assertEquals(0, firstPage.getTotalResults(), "totalResults must be zero when the caller cannot view any resource");

        ListResponse<User> secondPage = noAccessClient.users().search("", 2, 1);
        assertEquals(0, secondPage.getResources().size(), "no resource may be returned regardless of the page");
        assertEquals(0, secondPage.getTotalResults(), "totalResults must not change from one page to the next");
    }

    @Test
    public void testUsersVisibleToQueryRoleOnceViewUsersGranted() {
        // guards against over-filtering: the per-resource check must not hide resources from callers that
        // legitimately hold a realm-wide view permission
        createUser("visible-probe");
        grantAdminRole(AdminRoles.QUERY_USERS);
        assertEquals(0, noAccessClient.users().getAll().getResources().size());

        grantAdminRole(AdminRoles.VIEW_USERS);

        ListResponse<User> response = noAccessClient.users().getAll();
        assertEquals(2, response.getTotalResults());
        User probe = response.getResources().stream()
                .filter(u -> "visible-probe".equals(u.getUserName()))
                .findAny()
                .orElseThrow(() -> new AssertionError("visible-probe should be returned to a view-users caller"));
        assertNotNull(probe.getEmails(), "a view-users caller must still receive the full representation");
    }

    @Test
    public void testUsersAccessIfViewUsersRoleGranted() {
        grantAdminRole(AdminRoles.VIEW_USERS);
        User user = noAccessClient.users().get(managedUser.getId());
        assertNotNull(user);
        ListResponse<User> users = noAccessClient.users().getAll();
        assertNotNull(users);
        assertEquals(1, users.getTotalResults());
        assertAccessDenied(() -> noAccessClient.users().create(new User()));
        assertAccessDenied(() -> noAccessClient.users().update(user.getId(), user));
        assertAccessDenied(() -> noAccessClient.users().patch(user.getId(), PatchRequest.create()
                .add("name.givenName", "new given name")
                .build()));
        assertAccessDenied(() -> noAccessClient.users().delete(user.getId()));
    }

    @Test
    public void testUsersAccessIfManageUsersRoleGranted() {
        grantAdminRole(AdminRoles.MANAGE_USERS);
        User user = noAccessClient.users().get(managedUser.getId());
        assertNotNull(user);
        ListResponse<User> users = noAccessClient.users().getAll();
        assertNotNull(users);
        assertEquals(1, users.getTotalResults());
        User newUser = new User();
        newUser.setUserName("newuser");
        newUser.setFirstName("new user");
        newUser.setLastName("new user");
        newUser.setEmail("newuser@keycloak.org");
        newUser = noAccessClient.users().create(newUser);
        assertNotNull(newUser);
        noAccessClient.users().update(newUser.getId(), newUser);
        noAccessClient.users().patch(newUser.getId(), PatchRequest.create()
                .add("name.givenName", "new given name")
                .build());
        noAccessClient.users().delete(newUser.getId());
    }

    @Test
    public void testGroupsAccessDeniedIfRolesNotGranted() {
        Group group = new Group();
        group.setDisplayName("test");
        assertAccessDenied(() -> noAccessClient.groups().create(group));
        group.setId(createGroup().getId());
        assertAccessDenied(() -> noAccessClient.groups().update(group.getId(), group));
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("displayName", "new display name")
                .build()));
        assertAccessDenied(() -> noAccessClient.groups().get(group.getId()));
        assertAccessDenied(() -> noAccessClient.groups().getAll(""));
        assertAccessDenied(() -> noAccessClient.groups().delete(group.getId()));
    }

    @Test
    public void testGroupsAccessIfViewUsersRoleGranted() {
        grantAdminRole(AdminRoles.VIEW_USERS);
        Group group = noAccessClient.groups().get(createGroup().getId());
        assertNotNull(group);
        ListResponse<Group> groups = noAccessClient.groups().getAll("");
        assertNotNull(groups);
        assertEquals(1, groups.getTotalResults());
        assertAccessDenied(() -> noAccessClient.groups().create(new Group()));
        assertAccessDenied(() -> noAccessClient.groups().update(group.getId(), group));
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("displayName", "new name")
                .build()));
        assertAccessDenied(() -> noAccessClient.groups().delete(group.getId()));
    }

    @Test
    public void testGroupsAccessIfManageUsersRoleGranted() {
        grantAdminRole(AdminRoles.MANAGE_USERS);
        Group group = noAccessClient.groups().get(createGroup().getId());
        assertNotNull(group);
        ListResponse<Group> groups = noAccessClient.groups().getAll("");
        assertNotNull(groups);
        assertEquals(1, groups.getTotalResults());
        Group newGroup = new Group();
        newGroup.setDisplayName("newgroup");
        newGroup = noAccessClient.groups().create(newGroup);
        assertNotNull(newGroup);
        noAccessClient.groups().update(newGroup.getId(), newGroup);
        noAccessClient.groups().patch(newGroup.getId(), PatchRequest.create()
                .add("displayName", "new name")
                .build());
        noAccessClient.groups().delete(newGroup.getId());
    }

    @Test
    public void testDiscoveryEndpointsDeniedIfRolesNotGranted() {
        assertAccessDenied(() -> noAccessClient.config().get());
        assertAccessDenied(() -> noAccessClient.schemas().getAll());
        assertAccessDenied(() -> noAccessClient.schemas().get(Scim.USER_CORE_SCHEMA));
        assertAccessDenied(() -> noAccessClient.resourceTypes().getAll());
    }

    @Test
    public void testDiscoveryEndpointsAccessIfGrantedAnySupportedAdminRole() {
        for (String role : List.of(AdminRoles.QUERY_USERS, AdminRoles.VIEW_USERS, AdminRoles.MANAGE_USERS, AdminRoles.QUERY_GROUPS)) {
            grantAdminRole(role);
            assertNotNull(noAccessClient.config().get());
            assertNotNull(noAccessClient.schemas().getAll());
            assertNotNull(noAccessClient.resourceTypes().getAll());
            revokeAdminRole(role);
        }
    }

    @Test
    public void testSchemaByIdAccessIfQueryUsersRoleGranted() {
        grantAdminRole(AdminRoles.QUERY_USERS);
        assertNotNull(noAccessClient.schemas().get(Scim.USER_CORE_SCHEMA));
    }

    @Test
    public void testGroupsQueryRoleAloneReturnsNoResources() {
        // query-groups admits the caller to the listing endpoint, but every resource still requires view
        // permission. Without view-users the listing is empty, consistent with the Admin REST API.
        createGroup();
        grantAdminRole(AdminRoles.QUERY_GROUPS);
        ListResponse<Group> response = noAccessClient.groups().getAll("");
        assertNotNull(response.getResources(), "Resources array should not be null");
        assertEquals(0, response.getResources().size(), "No group resource may be returned without view permission");
        assertEquals(0, response.getItemsPerPage(), "itemsPerPage should match resources size");
        // Without any fine-grained admin permissions in effect, access is all-or-nothing: the caller cannot view
        // any group, on any page, so totalResults must be zero rather than the unfiltered DB count.
        assertEquals(0, response.getTotalResults(), "totalResults must be zero when the caller cannot view any resource");
    }

    @Test
    public void testUsersCanQueryIfFGAPViewScopeGranted() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        assertAccessDenied(() -> noAccessClient.users().getAll());

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                null,
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        ListResponse<User> users = noAccessClient.users().getAll();
        assertNotNull(users);
        assertEquals(1, users.getTotalResults());
    }

    @Test
    public void testGroupsCanQueryIfFGAPViewScopeGranted() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        createGroup();
        assertAccessDenied(() -> noAccessClient.groups().getAll(""));

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                null,
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        ListResponse<Group> groups = noAccessClient.groups().getAll("");
        assertNotNull(groups);
        assertEquals(1, groups.getTotalResults());
    }

    @Test
    public void testAllowUsersFromGroupFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);
        grantAdminRole(AdminRoles.QUERY_USERS);

        ListResponse<User> users = noAccessClient.users().getAll();
        assertEquals(0, users.getTotalResults());

        GroupRepresentation group = createGroup();
        managedUser.admin().joinGroup(group.getId());
        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName("Allow SCIM access to users in group");
        permission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        permission.setResources(Set.of(group.getId()));
        permission.setScopes(Set.of(AdminPermissionsSchema.VIEW_MEMBERS, AdminPermissionsSchema.MANAGE_MEMBERS));
        permission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(permission).close();
        users = noAccessClient.users().getAll();
        assertEquals(1, users.getTotalResults());
    }

    @Test
    public void testAllowGroupsFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);
        grantAdminRole(AdminRoles.QUERY_GROUPS);

        GroupRepresentation group = createGroup();
        createGroup("hidden-group");
        ListResponse<Group> groups = noAccessClient.groups().getAll("");
        assertEquals(0, groups.getTotalResults());

        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName("Allow SCIM access to a group");
        permission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        permission.setResources(Set.of(group.getId()));
        permission.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        permission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(permission).close();
        groups = noAccessClient.groups().getAll("");
        assertEquals(1, groups.getTotalResults());
        assertEquals(group.getId(), groups.getResources().get(0).getId());
    }

    @Test
    public void testGroupMembersReadRequiresViewMembersFGAP() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation group = createGroup();
        managedUser.admin().joinGroup(group.getId());

        ClientResource permissionClient = getAdminPermissionsClient();
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        ScopePermissionRepresentation permission = createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(group.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        Group fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertNull(fetched.getMembers());

        grantAdminRole(AdminRoles.VIEW_USERS);
        fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(1, fetched.getMembers().size());
        assertEquals(managedUser.getId(), fetched.getMembers().get(0).getValue());

        revokeAdminRole(AdminRoles.VIEW_USERS);
        permission = permissionClient.authorization().permissions().scope().findByName(permission.getName());
        permission.addScope(AdminPermissionsSchema.VIEW);
        permission.addScope(AdminPermissionsSchema.VIEW_MEMBERS);
        permissionClient.authorization().permissions().scope().findById(permission.getId()).update(permission);
        fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(1, fetched.getMembers().size());
        assertEquals(managedUser.getId(), fetched.getMembers().get(0).getValue());
    }

    @Test
    public void testUserGroupMembershipReadFiltersByPerGroupViewFGAP() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        // Create two groups and add managedUser to both
        GroupRepresentation groupA = new GroupRepresentation();
        groupA.setName("group-a");
        try (Response response = realm.admin().groups().add(groupA)) {
            groupA.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation groupB = new GroupRepresentation();
        groupB.setName("group-b");
        try (Response response = realm.admin().groups().add(groupB)) {
            groupB.setId(ApiUtil.getCreatedId(response));
        }

        managedUser.admin().joinGroup(groupA.getId());
        managedUser.admin().joinGroup(groupB.getId());

        // Set up a user policy referencing the restricted SCIM client's service account
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());

        // Grant users:view on the managed user so the SCIM client can fetch it
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        // Grant groups:view on groupA ONLY — groupB is intentionally not accessible
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(groupA.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        User fetched = noAccessClient.users().get(managedUser.getId(), List.of("groups"));
        assertNotNull(fetched.getGroups());
        List<String> returnedGroupIds = fetched.getGroups().stream()
                .map(GroupMembership::getValue)
                .toList();
        assertEquals(1, returnedGroupIds.size());
        assertTrue(returnedGroupIds.contains(groupA.getId()));

        grantAdminRole(AdminRoles.VIEW_USERS);
        fetched = noAccessClient.users().get(managedUser.getId(), List.of("groups"));
        assertNotNull(fetched.getGroups());
        returnedGroupIds = fetched.getGroups().stream()
                .map(GroupMembership::getValue)
                .toList();
        assertEquals(2, returnedGroupIds.size());
        assertTrue(returnedGroupIds.contains(groupA.getId()));
        assertTrue(returnedGroupIds.contains(groupB.getId()));

    }

    @Test
    public void testUserGroupMembershipAddDeniedWithoutGroupViewFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());

        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP),
                policy.getName());

        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(group.getId()),
                Set.of(AdminPermissionsSchema.MANAGE_MEMBERSHIP),
                policy.getName());

        ScimClientException exception = null;
        try {
            noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                    .add("groups", group.getId())
                    .build());
        } catch (ScimClientException sce) {
            exception = sce;
        }

        assertNotNull(exception);
        assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getError().getStatusInt());
    }

    @Test
    public void testGroupMembersAddDeniedWithoutUserViewFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        ClientResource permissionClient = getAdminPermissionsClient();
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());

        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(group.getId()),
                Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_MEMBERSHIP),
                policy.getName());

        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP),
                policy.getName());

        ScimClientException exception = null;
        try {
            noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                    .add("members", managedUser.getId())
                    .build());
        } catch (ScimClientException sce) {
            exception = sce;
        }

        assertNotNull(exception);
        assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getError().getStatusInt());
    }

    @Test
    public void testGroupMembershipDeniedWithoutManageGroupMembershipFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM user management");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage on users (but NOT manage-group-membership)
        ScopePermissionRepresentation userPermission = new ScopePermissionRepresentation();
        userPermission.setName("Allow SCIM manage users");
        userPermission.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        userPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW));
        userPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(userPermission).close();

        // Grant view on groups (so the SCIM client can resolve group IDs)
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM view groups");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Verify the client can manage users (e.g., update name)
        User user = noAccessClient.users().get(managedUser.getId());
        assertNotNull(user);
        noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                .add("name.givenName", "updated name")
                .build());

        // Verify the client CANNOT add group membership via PATCH
        assertAccessDenied(() -> noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                .add("groups", group.getId())
                .build()));

        // unfiltered replace is the same permission, including when the target matches the current groups
        assertAccessDenied(() -> noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                .replace("groups", "[{\"value\":\"" + group.getId() + "\"}]")
                .build()));
        User unchanged = noAccessClient.users().get(managedUser.getId(), List.of("groups"));
        assertTrue(unchanged.getGroups() == null || unchanged.getGroups().isEmpty());

        // Verify the client CANNOT set group membership via PUT
        user = noAccessClient.users().get(managedUser.getId());
        user.addGroup(group.getId());
        User finalUser = user;
        assertAccessDenied(() -> noAccessClient.users().update(finalUser.getId(), finalUser));
    }

    @Test
    public void testGroupMembersAddDeniedWithoutManageUsersRole() {
        // Grant view-users (enough to see groups, but not to manage)
        grantAdminRole(AdminRoles.VIEW_USERS);
        GroupRepresentation group = createGroup();

        // PATCH add member on group should be denied (no manage permission on groups)
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build()));

        // PATCH replace of the whole member list is denied the same way and changes nothing
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[{\"value\":\"" + managedUser.getId() + "\"}]")
                .build()));
        List<GroupRepresentation> groups = managedUser.admin().groups();
        assertTrue(groups == null || groups.stream().noneMatch(g -> group.getId().equals(g.getId())));
    }

    @Test
    public void testGroupMembersRemoveDeniedWithoutManageUsersRole() {
        // Grant view-users (enough to see groups, but not to manage)
        grantAdminRole(AdminRoles.VIEW_USERS);
        GroupRepresentation group = createGroup();

        // Add the user to the group via admin API so we have something to remove
        managedUser.admin().joinGroup(group.getId());

        // PATCH remove member on group should be denied (no manage permission on groups)
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + managedUser.getId() + "\"]")
                .build()));
    }

    @Test
    public void testGroupMembersAccessWithManageUsersRole() {
        grantAdminRole(AdminRoles.MANAGE_USERS);
        GroupRepresentation group = createGroup();

        // PATCH add member should succeed with manage-users role
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build());

        // Verify member was added
        Group fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(1, fetched.getMembers().size());

        // PATCH remove member should succeed with manage-users role
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + managedUser.getId() + "\"]")
                .build());

        // Verify member was removed
        fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());
    }

    @Test
    public void testGroupMembersAddDeniedWithoutManageMembershipFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage on the group (allows PATCH on non-member attributes)
        // but NOT manage-membership (required to manage group members)
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM manage group");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setResources(Set.of(group.getId()));
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Verify the client CAN patch non-member attributes (e.g., displayName)
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("displayName", "updated name")
                .build());

        // Verify the client CANNOT add members without manage-membership scope
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build()));

        // a no-op replace still requires manage-membership, even when the caller can manage the group itself
        managedUser.admin().joinGroup(group.getId());
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[{\"value\":\"" + managedUser.getId() + "\"}]")
                .build()));
        assertTrue(managedUser.admin().groups().stream().anyMatch(g -> group.getId().equals(g.getId())));
    }

    @Test
    public void testPatchReplaceGroupsIgnoresUnmanageableParent() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation parent = createGroup("restricted-parent");
        GroupRepresentation child = new GroupRepresentation();
        child.setName("managed-child");
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(child)) {
            child.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.groups().group(child.getId()).remove());

        // The caller can view the parent but cannot manage its membership. The user is only a direct member of the child.
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(parent.getId()),
                Set.of(AdminPermissionsSchema.VIEW), policy.getName());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(child.getId()),
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.MANAGE_MEMBERSHIP),
                policy.getName());
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE, null,
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP),
                policy.getName());

        managedUser.admin().joinGroup(child.getId());

        noAccessClient.users().patch(managedUser.getId(), PatchRequest.create()
                .replace("groups", "[{\"value\":\"" + child.getId() + "\"}]")
                .build());

        User fetched = noAccessClient.users().get(managedUser.getId(), List.of("groups"));
        assertNotNull(fetched.getGroups());
        assertTrue(fetched.getGroups().stream().anyMatch(g -> child.getId().equals(g.getValue()) && "direct".equals(g.getType())));
        assertTrue(fetched.getGroups().stream().anyMatch(g -> parent.getId().equals(g.getValue()) && "indirect".equals(g.getType())));
        assertTrue(managedUser.admin().groups().stream().anyMatch(g -> child.getId().equals(g.getId())));
    }

    @Test
    public void testGroupMembersRemoveDeniedWithoutManageMembershipFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        // Add the user to the group via admin API
        managedUser.admin().joinGroup(group.getId());

        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage on the group but NOT manage-membership
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM manage group");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setResources(Set.of(group.getId()));
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Verify the client CANNOT remove members without manage-membership scope
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + managedUser.getId() + "\"]")
                .build()));
    }

    @Test
    public void testGroupMembersRemoveDeniedWithoutManageGroupMembershipOnUserFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        // Add the user to the group via admin API
        managedUser.admin().joinGroup(group.getId());

        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage + manage-membership on the group
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM manage group with membership");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setResources(Set.of(group.getId()));
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_MEMBERSHIP));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Grant view on users but NOT manage-group-membership
        ScopePermissionRepresentation userPermission = new ScopePermissionRepresentation();
        userPermission.setName("Allow SCIM view users");
        userPermission.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        userPermission.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        userPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(userPermission).close();

        // Verify the client CANNOT remove members without manage-group-membership scope on the user
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + managedUser.getId() + "\"]")
                .build()));
    }

    @Test
    public void testGroupMembersAllowedWithAllFGAPScopes() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage + manage-membership on the group
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM full group access");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setResources(Set.of(group.getId()));
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW,
                AdminPermissionsSchema.MANAGE_MEMBERSHIP, AdminPermissionsSchema.VIEW_MEMBERS));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Grant manage-group-membership on users
        ScopePermissionRepresentation userPermission = new ScopePermissionRepresentation();
        userPermission.setName("Allow SCIM manage user group membership");
        userPermission.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        userPermission.setScopes(Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP));
        userPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(userPermission).close();

        // PATCH add member should succeed with all required FGAP scopes
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build());

        // Verify member was added
        Group fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(1, fetched.getMembers().size());

        // unfiltered replace must see the current member through the id query and remove them
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[]")
                .build());
        fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());

        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build());

        // PATCH remove member should succeed with all required FGAP scopes
        noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + managedUser.getId() + "\"]")
                .build());

        // Verify member was removed
        fetched = noAccessClient.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());
    }

    @ParameterizedTest(name = "service account in a hidden subgroup: {0}")
    @ValueSource(booleans = {false, true})
    public void testRemovingAllGroupMembersIsRejectedWhenServiceAccountIsHidden(boolean inSubgroup) {
        realm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        String groupId = createGroup("group-with-service-account").getId();
        String serviceAccountGroupId = inSubgroup
                ? ApiUtil.getCreatedId(realm.admin().groups().group(groupId).subGroup(GroupBuilder.create("hidden-subgroup").build()))
                : groupId;
        String clientId = ApiUtil.getCreatedId(realm.admin().clients().create(ClientBuilder.create("group-member-client")
                .serviceAccountsEnabled(true).enabled(true).build()));
        String serviceAccountId = realm.admin().clients().get(clientId).toRepresentation().getServiceAccountUserId();
        realm.admin().users().get(serviceAccountId).joinGroup(serviceAccountGroupId);
        managedUser.admin().joinGroup(groupId);

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(groupId),
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.MANAGE_MEMBERSHIP),
                policy.getName());
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP), policy.getName());

        if (inSubgroup) {
            assertAccessDenied(() -> noAccessClient.groups().get(serviceAccountGroupId));
        }

        ScimClientException error = assertThrows(ScimClientException.class, () -> noAccessClient.groups().patch(groupId,
                PatchRequest.create().remove("members").build()));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), error.getError().getStatusInt());
        assertEquals("Invalid group", error.getError().getDetail());

        Set<String> expectedMembers = inSubgroup ? Set.of(managedUser.getId()) : Set.of(managedUser.getId(), serviceAccountId);
        assertEquals(expectedMembers, realm.admin().groups().group(groupId).members().stream()
                .map(UserRepresentation::getId).collect(Collectors.toSet()));
        if (inSubgroup) {
            assertEquals(List.of(serviceAccountId), realm.admin().groups().group(serviceAccountGroupId).members().stream()
                    .map(UserRepresentation::getId).toList());
        }
    }

    @Test
    public void testGroupMembersAddDeniedWithoutManageGroupMembershipOnUserFGAP() {
        RealmRepresentation realmRep = this.realm.admin().toRepresentation();
        realmRep.setAdminPermissionsEnabled(true);
        realm.admin().update(realmRep);

        GroupRepresentation group = createGroup();
        ClientRepresentation client = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();

        // Create policy for the SCIM service account
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName("Allow SCIM access");
        policy.addUser(serviceAccountUserId);
        ClientResource permissionClient = realm.admin().clients().get(
                realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId());
        permissionClient.authorization().policies().user().create(policy).close();

        // Grant manage + manage-membership on the group
        ScopePermissionRepresentation groupPermission = new ScopePermissionRepresentation();
        groupPermission.setName("Allow SCIM manage group with membership");
        groupPermission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        groupPermission.setResources(Set.of(group.getId()));
        groupPermission.setScopes(Set.of(AdminPermissionsSchema.MANAGE, AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE_MEMBERSHIP));
        groupPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(groupPermission).close();

        // Grant view on users but NOT manage-group-membership
        ScopePermissionRepresentation userPermission = new ScopePermissionRepresentation();
        userPermission.setName("Allow SCIM view users");
        userPermission.setResourceType(AdminPermissionsSchema.USERS_RESOURCE_TYPE);
        userPermission.setScopes(Set.of(AdminPermissionsSchema.VIEW));
        userPermission.addPolicy(policy.getName());
        permissionClient.authorization().permissions().scope().create(userPermission).close();

        // Verify the client CANNOT add members without manage-group-membership scope on the user
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .add("members", managedUser.getId())
                .build()));

        // a replace that keeps a member the caller cannot manage is rejected the same way, and the membership stays
        managedUser.admin().joinGroup(group.getId());
        assertAccessDenied(() -> noAccessClient.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[{\"value\":\"" + managedUser.getId() + "\"}]")
                .build()));
        assertTrue(managedUser.admin().groups().stream().anyMatch(g -> group.getId().equals(g.getId())));
    }

    @Test
    public void testFGAPPerUserViewAllowsGetByIdButNotList() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        User fetched = noAccessClient.users().get(managedUser.getId());
        assertNotNull(fetched);
        assertEquals(managedUser.getId(), fetched.getId());

        assertAccessDenied(() -> noAccessClient.users().getAll());

        grantAdminRole(AdminRoles.QUERY_USERS);
        ListResponse<User> users = noAccessClient.users().getAll();
        assertNotNull(users);
        assertEquals(1, users.getTotalResults());
    }

    @Test
    public void testFGAPPerGroupViewAllowsGetByIdButNotList() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation group = createGroup();
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(group.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        Group fetched = noAccessClient.groups().get(group.getId());
        assertNotNull(fetched);
        assertEquals(group.getId(), fetched.getId());

        assertAccessDenied(() -> noAccessClient.groups().getAll(""));

        grantAdminRole(AdminRoles.QUERY_GROUPS);
        ListResponse<Group> groups = noAccessClient.groups().getAll("");
        assertNotNull(groups);
        assertEquals(1, groups.getTotalResults());
    }

    @Test
    public void testUsersFilterByHiddenGroupMembershipDeniedUnderFGAP() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation visibleGroup = createGroup("visible-group");
        GroupRepresentation hiddenGroup = createGroup("hidden-group");
        GroupRepresentation emptyHiddenGroup = createGroup("empty-hidden-group");
        managedUser.admin().joinGroup(visibleGroup.getId());
        managedUser.admin().joinGroup(hiddenGroup.getId());

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(visibleGroup.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        User fetched = noAccessClient.users().get(managedUser.getId(), List.of("groups"));
        assertNotNull(fetched.getGroups());
        List<String> returnedGroupIds = fetched.getGroups().stream()
                .map(GroupMembership::getValue)
                .toList();
        assertEquals(1, returnedGroupIds.size());
        assertTrue(returnedGroupIds.contains(visibleGroup.getId()));

        grantAdminRole(AdminRoles.QUERY_USERS);

        ListResponse<User> hiddenGroupMembers = noAccessClient.users()
                .getAll("groups.value eq \"" + hiddenGroup.getId() + "\"");
        assertEquals(0, hiddenGroupMembers.getTotalResults());

        ListResponse<User> emptyHiddenGroupMembers = noAccessClient.users()
                .getAll("groups.value eq \"" + emptyHiddenGroup.getId() + "\"");
        assertEquals(0, emptyHiddenGroupMembers.getTotalResults());

        ListResponse<User> visibleGroupMembers = noAccessClient.users()
                .getAll("groups.value eq \"" + visibleGroup.getId() + "\"");
        assertEquals(1, visibleGroupMembers.getTotalResults());
        assertEquals(managedUser.getId(), visibleGroupMembers.getResources().get(0).getId());

        // case-insensitive path variants must also be blocked
        ListResponse<User> caseBypass = noAccessClient.users()
                .getAll("GROUPS.VALUE eq \"" + hiddenGroup.getId() + "\"");
        assertEquals(0, caseBypass.getTotalResults());

        caseBypass = noAccessClient.users()
                .getAll("Groups.Value eq \"" + hiddenGroup.getId() + "\"");
        assertEquals(0, caseBypass.getTotalResults());

        // ne operator must not leak hidden group membership
        ListResponse<User> neBypass = noAccessClient.users()
                .getAll("groups.value ne \"" + visibleGroup.getId() + "\"");
        assertEquals(0, neBypass.getTotalResults());

        // pr operator must not leak group membership existence
        ListResponse<User> prBypass = noAccessClient.users()
                .getAll("groups.value pr");
        assertEquals(0, prBypass.getTotalResults());

        // parent path without .value must also be blocked
        ListResponse<User> parentPathBypass = noAccessClient.users()
                .getAll("groups eq \"" + hiddenGroup.getId() + "\"");
        assertEquals(0, parentPathBypass.getTotalResults());

        parentPathBypass = noAccessClient.users()
                .getAll("groups pr");
        assertEquals(0, parentPathBypass.getTotalResults());

        // range operators must not leak hidden group membership
        ListResponse<User> rangeBypass = noAccessClient.users()
                .getAll("groups.value gt \"" + visibleGroup.getId() + "\"");
        assertEquals(0, rangeBypass.getTotalResults());

        // not(eq) must not invert an authorized predicate into a membership oracle
        ListResponse<User> notBypass = noAccessClient.users()
                .getAll("not (groups.value eq \"" + visibleGroup.getId() + "\")");
        assertEquals(0, notBypass.getTotalResults());
    }

    @Test
    public void testGroupsFilterByHiddenUserMembershipDeniedUnderFGAP() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation memberGroup = createGroup("member-group");
        GroupRepresentation emptyGroup = createGroup("empty-member-group");
        managedUser.admin().joinGroup(memberGroup.getId());

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE,
                Set.of(memberGroup.getId(), emptyGroup.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        Group fetched = noAccessClient.groups().get(memberGroup.getId(), List.of("members"));
        assertNull(fetched.getMembers());

        grantAdminRole(AdminRoles.QUERY_GROUPS);

        ListResponse<Group> hiddenUserGroups = noAccessClient.groups()
                .getAll("members.value eq \"" + managedUser.getId() + "\"");
        assertEquals(0, hiddenUserGroups.getTotalResults());

        ListResponse<Group> nonexistentUserGroups = noAccessClient.groups()
                .getAll("members.value eq \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(0, nonexistentUserGroups.getTotalResults());

        // case-insensitive path variants must also be blocked
        ListResponse<Group> caseBypass = noAccessClient.groups()
                .getAll("MEMBERS.VALUE eq \"" + managedUser.getId() + "\"");
        assertEquals(0, caseBypass.getTotalResults());

        caseBypass = noAccessClient.groups()
                .getAll("Members.Value eq \"" + managedUser.getId() + "\"");
        assertEquals(0, caseBypass.getTotalResults());

        // ne operator must not leak hidden user membership
        ListResponse<Group> neBypass = noAccessClient.groups()
                .getAll("members.value ne \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(0, neBypass.getTotalResults());

        // pr operator must not leak membership existence
        ListResponse<Group> prBypass = noAccessClient.groups()
                .getAll("members.value pr");
        assertEquals(0, prBypass.getTotalResults());

        // parent path without .value must also be blocked
        ListResponse<Group> parentPathBypass = noAccessClient.groups()
                .getAll("members eq \"" + managedUser.getId() + "\"");
        assertEquals(0, parentPathBypass.getTotalResults());

        parentPathBypass = noAccessClient.groups()
                .getAll("members pr");
        assertEquals(0, parentPathBypass.getTotalResults());

        // range operators must not leak hidden user membership
        ListResponse<Group> rangeBypass = noAccessClient.groups()
                .getAll("members.value gt \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(0, rangeBypass.getTotalResults());

        // not(eq) must not invert an authorized predicate into a membership oracle
        ListResponse<Group> notBypass = noAccessClient.groups()
                .getAll("not (members.value eq \"" + KeycloakModelUtils.generateId() + "\")");
        assertEquals(0, notBypass.getTotalResults());

        createPermission(AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                Set.of(managedUser.getId()),
                Set.of(AdminPermissionsSchema.VIEW),
                policy.getName());

        ListResponse<Group> visibleUserGroups = noAccessClient.groups()
                .getAll("members.value eq \"" + managedUser.getId() + "\"");
        assertEquals(1, visibleUserGroups.getTotalResults());
        assertEquals(memberGroup.getId(), visibleUserGroups.getResources().get(0).getId());
    }

    @Test
    public void testMembershipFiltersWorkWithFGAPDisabled() {
        GroupRepresentation group = createGroup("fgap-off-group");
        managedUser.admin().joinGroup(group.getId());

        grantAdminRole(AdminRoles.VIEW_USERS);
        grantAdminRole(AdminRoles.QUERY_GROUPS);

        ListResponse<User> users = noAccessClient.users()
                .getAll("groups.value eq \"" + group.getId() + "\"");
        assertEquals(1, users.getTotalResults());
        assertEquals(managedUser.getId(), users.getResources().get(0).getId());

        ListResponse<Group> groups = noAccessClient.groups()
                .getAll("members.value eq \"" + managedUser.getId() + "\"");
        assertEquals(1, groups.getTotalResults());
        assertEquals(group.getId(), groups.getResources().get(0).getId());
    }

    @Test
    public void testIdTokenAccessDenied() {
        ClientBuilder clientBuilder = ClientBuilder.create()
                .clientId("scim-idtoken-client")
                .secret("secret")
                .directAccessGrantsEnabled()
                .fullScopeEnabled(false)
                .protocolMappers(createScimAudienceMapper())
                .enabled(true);
        String idTokenClientDbId;
        try (Response response = realm.admin().clients().create(clientBuilder.build())) {
            idTokenClientDbId = ApiUtil.getCreatedId(response);
        }
        UserRepresentation user = UserBuilder.create()
                .username("idtoken-user")
                .firstName("f")
                .lastName("l")
                .email("idtoken@keycloak.org")
                .enabled(true)
                .password("password")
                .build();
        try (Response response = realm.admin().users().create(user)) {
            user.setId(ApiUtil.getCreatedId(response));
        }
        grantAdminRole(AdminRoles.MANAGE_USERS, user, idTokenClientDbId);

        String tokenEndpoint = keycloakUrls.getToken(realm.getName());
        ScimClient idTokenScimClient = ScimClient.create(httpClient)
                .withBaseUrl(keycloakUrls.getBase() + "/realms/" + realm.getName())
                .withAuthorization((http, request) -> {
                    try {
                        AccessTokenResponse response = http.doPost(tokenEndpoint)
                                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.PASSWORD)
                                .param(OAuth2Constants.CLIENT_ID, "scim-idtoken-client")
                                .param(OAuth2Constants.CLIENT_SECRET, "secret")
                                .param(OAuth2Constants.USERNAME, user.getUsername())
                                .param(OAuth2Constants.PASSWORD, "password")
                                .asJson(AccessTokenResponse.class);
                        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + response.getIdToken());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                })
                .build();

        assertAccessUnauthorized(() -> idTokenScimClient.users().getAll());
    }

    @Test
    public void testAccessDeniedWithoutAudienceMapping() {
        ClientRepresentation noAudienceClient = ClientBuilder.create()
                .clientId("scim-no-audience-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .fullScopeEnabled(false)
                .enabled(true)
                .build();

        String clientDbId;
        try (Response response = realm.admin().clients().create(noAudienceClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }

        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation manageUsersRole = realm.admin().clients().get(realmMgmt.getId()).roles()
                .get(AdminRoles.MANAGE_USERS).toRepresentation();
        realm.admin().users().get(serviceAccountUserId).roles()
                .clientLevel(realmMgmt.getId()).add(List.of(manageUsersRole));
        realm.admin().clients().get(clientDbId).getScopeMappings()
                .clientLevel(realmMgmt.getId()).add(List.of(manageUsersRole));

        String tokenEndpoint = keycloakUrls.getToken(realm.getName());
        ScimClient noAudienceScimClient = ScimClient.create(httpClient)
                .withBaseUrl(keycloakUrls.getBase() + "/realms/" + realm.getName())
                .withAuthorization((http, request) -> {
                    try {
                        AccessTokenResponse response = http.doPost(tokenEndpoint)
                                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.CLIENT_CREDENTIALS)
                                .param(OAuth2Constants.CLIENT_ID, "scim-no-audience-client")
                                .param(OAuth2Constants.CLIENT_SECRET, "secret")
                                .asJson(AccessTokenResponse.class);
                        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + response.getToken());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                })
                .build();

        assertAccessUnauthorized(() -> noAudienceScimClient.users().getAll());
    }

    @Test
    public void testPublicClientAccessDenied() {
        ClientRepresentation publicClient = ClientBuilder.create()
                .clientId("public-scim-client")
                .publicClient()
                .directAccessGrantsEnabled()
                .fullScopeEnabled(false)
                .enabled(true)
                .build();
        String publicClientDbId;
        try (Response response = realm.admin().clients().create(publicClient)) {
            publicClientDbId = ApiUtil.getCreatedId(response);
        }
        UserRepresentation user = UserBuilder.create()
                .username("public-client-user")
                .firstName("f")
                .lastName("l")
                .email("user@keycloak.org")
                .enabled(true)
                .password("password")
                .build();
        try (Response response = realm.admin().users().create(user)) {
            user.setId(ApiUtil.getCreatedId(response));
        }
        grantAdminRole(AdminRoles.MANAGE_REALM, user, publicClientDbId);
        grantAdminRole(AdminRoles.MANAGE_USERS, user, publicClientDbId);

        String tokenEndpoint = keycloakUrls.getToken(realm.getName());
        ScimClient publicScimClient = ScimClient.create(httpClient)
                .withBaseUrl(keycloakUrls.getBase() + "/realms/" + realm.getName())
                .withAuthorization((http, request) -> {
                    try {
                        AccessTokenResponse response = http.doPost(tokenEndpoint)
                                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.PASSWORD)
                                .param(OAuth2Constants.CLIENT_ID, publicClient.getClientId())
                                .param(OAuth2Constants.USERNAME, user.getUsername())
                                .param(OAuth2Constants.PASSWORD, "password")
                                .asJson(AccessTokenResponse.class);
                        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + response.getToken());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                })
                .build();

        assertAccessDenied(() -> publicScimClient.users().getAll());
        assertAccessDenied(() -> publicScimClient.groups().getAll(""));
        assertAccessDenied(() -> publicScimClient.resourceTypes().getAll());
        assertAccessDenied(() -> publicScimClient.schemas().getAll());
    }

    @Test
    public void testSubRealmAdminTreatedAsAdminInMasterRealm() {
        RealmRepresentation masterRep = adminClient.realm("master").toRepresentation();
        boolean wasScimEnabled = Boolean.TRUE.equals(masterRep.isScimApiEnabled());
        if (!wasScimEnabled) {
            masterRep.setScimApiEnabled(true);
            adminClient.realm("master").update(masterRep);
        }

        try {
            ClientRepresentation scimMasterClient = createScimClient("master", "scim-master-client");

            try {
                ClientRepresentation masterRealmMgmt = adminClient.realm("master").clients()
                        .findByClientId("master-realm").get(0);
                String scimServiceAccountUserId = adminClient.realm("master").clients()
                        .get(scimMasterClient.getId()).toRepresentation().getServiceAccountUserId();
                RoleRepresentation manageUsersRole = adminClient.realm("master").clients()
                        .get(masterRealmMgmt.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
                adminClient.realm("master").users().get(scimServiceAccountUserId)
                        .roles().clientLevel(masterRealmMgmt.getId()).add(List.of(manageUsersRole));
                adminClient.realm("master").clients().get(scimMasterClient.getId())
                        .getScopeMappings().clientLevel(masterRealmMgmt.getId()).add(List.of(manageUsersRole));

                UserRepresentation subRealmAdmin = UserBuilder.create()
                        .username("sub-realm-admin-user")
                        .firstName("Sub")
                        .lastName("Admin")
                        .email("sub-realm-admin@keycloak.org")
                        .enabled(true)
                        .build();
                try (Response response = adminClient.realm("master").users().create(subRealmAdmin)) {
                    subRealmAdmin.setId(ApiUtil.getCreatedId(response));
                }

                try {
                    String subRealmAdminClientId = realm.getName() + AdminRoles.APP_SUFFIX;
                    List<ClientRepresentation> subRealmClients = adminClient.realm("master").clients()
                            .findByClientId(subRealmAdminClientId);
                    assertEquals(1, subRealmClients.size(),
                            "Expected " + subRealmAdminClientId + " client in master realm");
                    ClientRepresentation subRealmClient = subRealmClients.get(0);

                    RoleRepresentation subRealmManageUsers = adminClient.realm("master").clients()
                            .get(subRealmClient.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
                    adminClient.realm("master").users().get(subRealmAdmin.getId())
                            .roles().clientLevel(subRealmClient.getId()).add(List.of(subRealmManageUsers));

                    String tokenEndpoint = keycloakUrls.getToken("master");
                    ScimClient masterScimClient = ScimClient.create(httpClient)
                            .withBaseUrl(keycloakUrls.getBase() + "/realms/master")
                            .withAuthorization((http, request) -> {
                                try {
                                    AccessTokenResponse tokenResponse = http.doPost(tokenEndpoint)
                                            .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.CLIENT_CREDENTIALS)
                                            .param(OAuth2Constants.CLIENT_ID, "scim-master-client")
                                            .param(OAuth2Constants.CLIENT_SECRET, "secret")
                                            .asJson(AccessTokenResponse.class);
                                    request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenResponse.getToken());
                                } catch (IOException e) {
                                    throw new RuntimeException(e);
                                }
                            })
                            .build();

                    User scimUser = masterScimClient.users().get(subRealmAdmin.getId());
                    assertNotNull(scimUser);
                    assertEquals(subRealmAdmin.getUsername(), scimUser.getUserName());
                    assertNull(scimUser.getFirstName());
                    assertNull(scimUser.getActive());
                } finally {
                    adminClient.realm("master").users().get(subRealmAdmin.getId()).remove();
                }
            } finally {
                adminClient.realm("master").clients().get(scimMasterClient.getId()).remove();
            }
        } finally {
            if (!wasScimEnabled) {
                masterRep.setScimApiEnabled(false);
                adminClient.realm("master").update(masterRep);
            }
        }
    }

    @Test
    public void testUserProfileViewPermissionEnforcedForScimReadAndFilter() {
        String hiddenAttributeName = "scim.hiddenProfileAttribute";
        String hiddenScimPath = KEYCLOAK_USER_SCHEMA + ":hiddenProfileAttribute";
        String secretValue = "hidden-profile-value";

        String visibleAttributeName = "scim.visibleProfileAttribute";
        String visibleScimPath = KEYCLOAK_USER_SCHEMA + ":visibleProfileAttribute";
        String visibleValue = "visible-profile-value";

        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPConfig originalConfig = upConfig.clone();
        realm.cleanup().add(realm -> realm.users().userProfile().update(originalConfig));

        // start with permissive permissions so we can set the values via Admin API
        UPAttribute hiddenAttribute = new UPAttribute(hiddenAttributeName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, hiddenScimPath));
        hiddenAttribute.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_ADMIN),
                        Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(hiddenAttribute);

        UPAttribute visibleAttribute = new UPAttribute(visibleAttributeName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, visibleScimPath));
        visibleAttribute.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_ADMIN),
                        Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(visibleAttribute);

        realm.admin().users().userProfile().update(upConfig);

        UserRepresentation user = managedUser.admin().toRepresentation();
        user.setAttributes(Map.of(
                hiddenAttributeName, List.of(secretValue),
                visibleAttributeName, List.of(visibleValue)));
        managedUser.admin().update(user);

        // now tighten hidden attribute to user-only - should NOT be visible via SCIM (SCIM is an admin context)
        hiddenAttribute.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_USER),
                        Set.of(UPConfigUtils.ROLE_USER)));
        upConfig.addOrReplaceAttribute(hiddenAttribute);
        realm.admin().users().userProfile().update(upConfig);

        // verify user-only attribute is NOT returned in SCIM reads
        grantAdminRole(AdminRoles.VIEW_USERS);
        User fetched = noAccessClient.users().get(managedUser.getId(), List.of(hiddenScimPath));
        Map<String, Object> extensions = fetched.getExtensions();
        if (extensions != null && extensions.get(KEYCLOAK_USER_SCHEMA) != null) {
            Object schemaValue = extensions.get(KEYCLOAK_USER_SCHEMA);
            assertInstanceOf(Map.class, schemaValue);
            assertNull(((Map<?, ?>) schemaValue).get("hiddenProfileAttribute"),
                    "User-only attribute should not be visible via SCIM");
        }

        // verify user-visible attribute IS returned in SCIM reads
        fetched = noAccessClient.users().get(managedUser.getId(), List.of(visibleScimPath));
        extensions = fetched.getExtensions();
        assertNotNull(extensions);
        Object schemaValue = extensions.get(KEYCLOAK_USER_SCHEMA);
        assertInstanceOf(Map.class, schemaValue);
        assertEquals(visibleValue, ((Map<?, ?>) schemaValue).get("visibleProfileAttribute"));

        // verify user-only attribute cannot be used to filter users via SCIM
        grantAdminRole(AdminRoles.QUERY_USERS);
        ListResponse<User> matchingUsers = noAccessClient.users()
                .getAll(hiddenScimPath + " eq \"" + secretValue + "\"");
        assertEquals(0, matchingUsers.getTotalResults(),
                "Filter on user-only attribute should not match any resources via SCIM");

        // verify user-visible attribute CAN be used to filter users
        ListResponse<User> visibleMatch = noAccessClient.users()
                .getAll(visibleScimPath + " eq \"" + visibleValue + "\"");
        assertEquals(1, visibleMatch.getTotalResults());
        assertEquals(managedUser.getId(), visibleMatch.getResources().get(0).getId());

        // verify edit implies view: view={user}, edit={admin} should be readable via SCIM
        // because admin edit permission grants implicit view access
        String editImpliesViewName = "scim.editImpliesView";
        String editImpliesViewScimPath = KEYCLOAK_USER_SCHEMA + ":editImpliesView";
        String editImpliesViewValue = "edit-grants-view";

        // verify empty view falls back to edit: view={}, edit={user} should NOT be readable via SCIM
        String noViewName = "scim.noViewFallback";
        String noViewScimPath = KEYCLOAK_USER_SCHEMA + ":noViewFallback";
        String noViewValue = "should-be-hidden";

        // set values with permissive permissions first, then tighten
        UPAttribute editImpliesViewAttr = new UPAttribute(editImpliesViewName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, editImpliesViewScimPath));
        editImpliesViewAttr.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_ADMIN),
                        Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(editImpliesViewAttr);

        UPAttribute noViewAttr = new UPAttribute(noViewName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, noViewScimPath));
        noViewAttr.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_ADMIN),
                        Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(noViewAttr);

        realm.admin().users().userProfile().update(upConfig);

        user = managedUser.admin().toRepresentation();
        user.singleAttribute(editImpliesViewName, editImpliesViewValue);
        user.singleAttribute(noViewName, noViewValue);
        managedUser.admin().update(user);

        // now tighten permissions to the edge-case configurations
        editImpliesViewAttr.setPermissions(
                new UPAttributePermissions(
                        Set.of(UPConfigUtils.ROLE_USER),
                        Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(editImpliesViewAttr);

        noViewAttr.setPermissions(
                new UPAttributePermissions(
                        Set.of(),
                        Set.of(UPConfigUtils.ROLE_USER)));
        upConfig.addOrReplaceAttribute(noViewAttr);

        realm.admin().users().userProfile().update(upConfig);

        // edit implies view: attribute with view={user}, edit={admin} should be readable via SCIM
        // even though admin doesn't match the view role, admin edit permission grants implicit view
        fetched = noAccessClient.users().get(managedUser.getId(), List.of(editImpliesViewScimPath));
        extensions = fetched.getExtensions();
        assertNotNull(extensions, "Edit permission should grant view access");
        schemaValue = extensions.get(KEYCLOAK_USER_SCHEMA);
        assertInstanceOf(Map.class, schemaValue);
        assertEquals(editImpliesViewValue, ((Map<?, ?>) schemaValue).get("editImpliesView"),
                "Attribute with edit={admin} should be readable via SCIM even if view={user}");

        // empty view falls back to edit: attribute with view={}, edit={user} should NOT be readable via SCIM
        fetched = noAccessClient.users().get(managedUser.getId(), List.of(noViewScimPath));
        extensions = fetched.getExtensions();
        if (extensions != null && extensions.get(KEYCLOAK_USER_SCHEMA) != null) {
            schemaValue = extensions.get(KEYCLOAK_USER_SCHEMA);
            assertInstanceOf(Map.class, schemaValue);
            assertNull(((Map<?, ?>) schemaValue).get("noViewFallback"),
                    "Attribute with view={}, edit={user} should not be visible via SCIM");
        }
    }

    @Test
    public void testDeletingGroupRemovesAllDescendants() {
        realm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        String parentId = ApiUtil.getCreatedId(realm.admin().groups().add(GroupBuilder.create("cascade-parent").build()));
        String childId = ApiUtil.getCreatedId(realm.admin().groups().group(parentId).subGroup(GroupBuilder.create("cascade-child").build()));

        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(parentId),
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE), policy.getName());

        noAccessClient.groups().delete(parentId);

        assertThrows(NotFoundException.class, () -> realm.admin().groups().group(parentId).toRepresentation());
        assertThrows(NotFoundException.class, () -> realm.admin().groups().group(childId).toRepresentation());
    }

    @Test
    public void testDeletingRegularParentGroupIsRejectedWhenSubgroupIsAdminGroup() {
        realm.updateWithCleanup(realm -> realm.adminPermissionsEnabled(true));

        GroupRepresentation regularParent = createGroup("regular-parent-cascade");
        GroupRepresentation adminChild = new GroupRepresentation();
        adminChild.setName("admin-child-cascade");
        try (Response response = realm.admin().groups().group(regularParent.getId()).subGroup(adminChild)) {
            adminChild.setId(ApiUtil.getCreatedId(response));
        }

        // Make the child an admin-protected group
        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation manageUsersRole = realm.admin().clients().get(realmMgmt.getId()).roles().get(AdminRoles.MANAGE_USERS).toRepresentation();
        realm.admin().groups().group(adminChild.getId()).roles().clientLevel(realmMgmt.getId()).add(List.of(manageUsersRole));

        // Grant access to the parent so the request reaches the descendant check.
        UserPolicyRepresentation policy = createUserPolicy(getServiceAccount().getId());
        createPermission(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(regularParent.getId()),
                Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE), policy.getName());

        // Deleting the parent should be rejected because it has an admin child
        assertAccessDenied(() -> noAccessClient.groups().delete(regularParent.getId()));

        // Verify both groups still exist
        assertNotNull(realm.admin().groups().group(regularParent.getId()).toRepresentation());
        assertNotNull(realm.admin().groups().group(adminChild.getId()).toRepresentation());
    }

    private ClientRepresentation getScimClient() {
        return realm.admin().clients().findByClientId("scim-client-restricted").get(0);
    }

    private GroupRepresentation createGroup() {
        return createGroup("test-group");
    }

    private GroupRepresentation createGroup(String name) {
        GroupRepresentation group = new GroupRepresentation();
        group.setName(name);
        try (Response response = realm.admin().groups().add(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.groups().group(group.getId()).remove());
        return group;
    }

    private UserRepresentation createUser(String username) {
        UserRepresentation user = UserBuilder.create()
                .username(username)
                .firstName("First")
                .lastName("Last")
                .email(username + "@keycloak.org")
                .enabled(true)
                .build();
        try (Response response = realm.admin().users().create(user)) {
            user.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.users().get(user.getId()).remove());
        return user;
    }

    private void assertNoUsersVisible(ListResponse<User> response) {
        assertNotNull(response.getResources(), "Resources array should not be null");
        assertEquals(0, response.getResources().size(), "No user resource may be returned without view permission");
        assertEquals(0, response.getItemsPerPage(), "itemsPerPage should match resources size");
        assertEquals(0, response.getTotalResults(), "totalResults must be zero when the caller cannot view any resource");
    }

    private void assertNoGroupsVisible(ListResponse<Group> response) {
        assertNotNull(response.getResources(), "Resources array should not be null");
        assertEquals(0, response.getResources().size(), "No group resource may be returned without view permission");
        assertEquals(0, response.getItemsPerPage(), "itemsPerPage should match resources size");
        assertEquals(0, response.getTotalResults(), "totalResults must be zero when the caller cannot view any resource");
    }

    private ClientResource getAdminPermissionsClient() {
        String permissionsClientId = realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId();
        return realm.admin().clients().get(permissionsClientId);
    }

    private UserPolicyRepresentation createUserPolicy(String userId) {
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName(KeycloakModelUtils.generateId());
        policy.addUser(userId);
        getAdminPermissionsClient().authorization().policies().user().create(policy).close();

        return policy;
    }

    private UserRepresentation getServiceAccount() {
        String saUserId = realm.admin().clients().get(getScimClient().getId()).toRepresentation().getServiceAccountUserId();
        return realm.admin().users().get(saUserId).toRepresentation();
    }

    private ScopePermissionRepresentation createPermission(String resourceType, Set<String> resources, Set<String> scopes, String policyName) {
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName(KeycloakModelUtils.generateId());
        permission.setResourceType(resourceType);
        if (resources != null && !resources.isEmpty()) {
            permission.setResources(resources);
        }
        permission.setScopes(scopes);
        permission.addPolicy(policyName);
        getAdminPermissionsClient().authorization().permissions().scope().create(permission).close();
        return permission;
    }

    private void assertAccessDenied(Runnable action) {
        try {
            action.run();
            fail("Expected access denied");
        } catch (ScimClientException sce) {
            assertEquals(Status.FORBIDDEN.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    private void assertAccessUnauthorized(Runnable action) {
        try {
            action.run();
            fail("Expected unauthorized");
        } catch (ScimClientException sce) {
            assertEquals(Status.UNAUTHORIZED.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    private void grantAdminRole(String role) {
        ClientRepresentation clientRep = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(clientRep.getId()).toRepresentation().getServiceAccountUserId();
        UserRepresentation serviceAccountUser = realm.admin().users().get(serviceAccountUserId).toRepresentation();
        grantAdminRole(role, serviceAccountUser, clientRep.getId());
    }

    private void grantAdminRole(String role, UserRepresentation serviceAccountUser, String clientDbId) {
        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation viewUserRole = realm.admin().clients().get(realmMgmt.getId()).roles().get(role).toRepresentation();
        realm.admin().users().get(serviceAccountUser.getId()).roles().clientLevel(realmMgmt.getId()).add(List.of(viewUserRole));
        realm.admin().clients().get(clientDbId).getScopeMappings().clientLevel(realmMgmt.getId()).add(List.of(viewUserRole));
    }

    @Test
    public void testGroupsValueFilterDoesNotLeakMembershipWhenCallerCannotViewGroups() {
        // FGAP is disabled on the test realm — this exercises the legacy code path
        GroupRepresentation secretGroup = createGroup("secret-group");
        managedUser.admin().joinGroup(secretGroup.getId());

        // Grant only query-users — no view-groups, no query-groups
        grantAdminRole(AdminRoles.QUERY_USERS);

        // A query-only client filtering by groups.value must not see users from a group it cannot view
        ListResponse<User> response = noAccessClient.users().search("groups.value eq \"" + secretGroup.getId() + "\"");
        assertEquals(0, response.getTotalResults(),
                "query-users client must not infer group membership via groups.value filter when it lacks view-groups");

        // non-eq operators must not bypass the group-view check either (legacy code path)
        ListResponse<User> neResponse = noAccessClient.users().search("groups.value ne \"" + secretGroup.getId() + "\"");
        assertEquals(0, neResponse.getTotalResults(),
                "query-users client must not infer group membership via groups.value ne filter when it lacks view-groups");

        ListResponse<User> prResponse = noAccessClient.users().search("groups.value pr");
        assertEquals(0, prResponse.getTotalResults(),
                "query-users client must not infer group membership via groups.value pr filter when it lacks view-groups");
    }

    @Test
    public void testGroupsValueNonEqFilterAllowedForCallerWithGroupViewPermissionLegacy() {
        // FGAP is disabled on the test realm — this exercises the legacy code path
        GroupRepresentation group = createGroup("visible-group-legacy");
        managedUser.admin().joinGroup(group.getId());

        // view-users grants both the users query endpoint and group-view permission in legacy mode
        // (GroupPermissions.canView() only accepts manage-users/view-users, not query-groups),
        // so non-eq operators must still work for this caller
        grantAdminRole(AdminRoles.VIEW_USERS);

        ListResponse<User> neResponse = noAccessClient.users()
                .search("groups.value ne \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(1, neResponse.getTotalResults());
        assertEquals(managedUser.getId(), neResponse.getResources().get(0).getId());

        ListResponse<User> prResponse = noAccessClient.users().search("groups.value pr");
        assertEquals(1, prResponse.getTotalResults());
        assertEquals(managedUser.getId(), prResponse.getResources().get(0).getId());
    }

    @Test
    public void testMembersValueFilterDoesNotLeakUserMembershipWhenCallerCannotViewUsers() {
        GroupRepresentation group = createGroup("member-filter-group");
        managedUser.admin().joinGroup(group.getId());

        // Grant only query-groups — no view-users, no manage-users
        grantAdminRole(AdminRoles.QUERY_GROUPS);

        ListResponse<Group> response = noAccessClient.groups().getAll(
                "members.value eq \"" + managedUser.getId() + "\"");
        assertEquals(0, response.getTotalResults(),
                "query-groups client must not infer user membership via members.value filter when it lacks view-users");

        // non-eq operators must not bypass the user-view check either (legacy code path)
        ListResponse<Group> neResponse = noAccessClient.groups().getAll(
                "members.value ne \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(0, neResponse.getTotalResults(),
                "query-groups client must not infer user membership via members.value ne filter when it lacks view-users");

        ListResponse<Group> prResponse = noAccessClient.groups().getAll("members.value pr");
        assertEquals(0, prResponse.getTotalResults(),
                "query-groups client must not infer user membership via members.value pr filter when it lacks view-users");
    }

    @Test
    public void testMembersValueNonEqFilterAllowedForCallerWithUserViewPermissionLegacy() {
        // FGAP is disabled on the test realm — this covers the regression where non-eq member
        // filters were rejected outright even for callers with legitimate user-view permission
        GroupRepresentation group = createGroup("member-filter-group-legacy");
        managedUser.admin().joinGroup(group.getId());

        // view-users grants both the groups list endpoint and user-view permission in legacy mode
        // (UserPermissions.canView() only accepts manage-users/view-users, not query-users)
        grantAdminRole(AdminRoles.VIEW_USERS);

        ListResponse<Group> neResponse = noAccessClient.groups().getAll(
                "members.value ne \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(1, neResponse.getTotalResults());
        assertEquals(group.getId(), neResponse.getResources().get(0).getId());

        ListResponse<Group> prResponse = noAccessClient.groups().getAll("members.value pr");
        assertEquals(1, prResponse.getTotalResults());
        assertEquals(group.getId(), prResponse.getResources().get(0).getId());
    }

    @Test
    public void testGroupsValueNonEqFilterDoesNotLeakOrganizationGroupMembership() {
        // FGAP is disabled on the test realm — this exercises the legacy code path.
        // Organization group memberships are never exposed via the groups/groups.value paths
        // (see AbstractUserModelSchema#getAttributeValue), so a user whose only membership is
        // organizational must not match ne/pr filters, even for a fully authorized caller.
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(r -> r.organizations().get(orgRep.getId()).delete().close());

        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());

        // organization membership is itself a membership in the organization's internal group
        try (Response response = orgResource.members().addMember(managedUser.getId())) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        // grant full view-users permission — the caller is otherwise fully authorized to view groups
        grantAdminRole(AdminRoles.VIEW_USERS);

        ListResponse<User> prResponse = noAccessClient.users().search("groups.value pr");
        assertEquals(0, prResponse.getTotalResults(),
                "a user whose only membership is an organization group must not match groups.value pr");

        ListResponse<User> neResponse = noAccessClient.users()
                .search("groups.value ne \"" + KeycloakModelUtils.generateId() + "\"");
        assertEquals(0, neResponse.getTotalResults(),
                "a user whose only membership is an organization group must not match groups.value ne");
    }

    private void revokeAdminRole(String name) {
        ClientRepresentation realmMgmt = realm.admin().clients().findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        RoleRepresentation role = realm.admin().clients().get(realmMgmt.getId()).roles().get(name).toRepresentation();
        ClientRepresentation clientRep = getScimClient();
        String serviceAccountUserId = realm.admin().clients().get(clientRep.getId()).toRepresentation().getServiceAccountUserId();
        realm.admin().users().get(serviceAccountUserId).roles().clientLevel(realmMgmt.getId()).remove(List.of(role));
    }
}
