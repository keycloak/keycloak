package org.keycloak.tests.scim.tck;

import java.util.Set;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.scim.client.ScimClient;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.resource.user.User;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.scim.client.annotations.InjectScimClient;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Two organizations, each with a SCIM client that may only view and manage its own organization.
 */
public abstract class AbstractOrganizationScimTest extends AbstractScimTest {

    @InjectRealm(config = OrganizationScimRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectScimClient(clientId = "scim-org-a", attachTo = "scim-org-a")
    ScimClient clientA;

    @InjectScimClient(clientId = "scim-org-b", attachTo = "scim-org-b")
    ScimClient clientB;

    protected OrganizationRepresentation orgA;
    protected OrganizationRepresentation orgB;

    @BeforeEach
    public void onBeforeOrganizations() {
        orgA = createOrganization();
        orgB = createOrganization();
        grantOrganization(createScimClient("scim-org-a"), orgA);
        grantOrganization(createScimClient("scim-org-b"), orgB);
    }

    protected ScimClient organizationA() {
        return clientA.organization(orgA.getAlias());
    }

    protected ScimClient organizationB() {
        return clientB.organization(orgB.getAlias());
    }

    protected User newUser() {
        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        return user;
    }

    protected String createRealmUser() {
        UserRepresentation user = UserBuilder.create().username(KeycloakModelUtils.generateId()).enabled(true).build();

        try (Response response = realm.admin().users().create(user)) {
            return ApiUtil.getCreatedId(response);
        }
    }

    protected OrganizationResource organization(OrganizationRepresentation organization) {
        return realm.admin().organizations().get(organization.getId());
    }

    protected boolean isMember(OrganizationRepresentation organization, String userId) {
        return organization(organization).members().list(-1, -1).stream().anyMatch(member -> member.getId().equals(userId));
    }

    protected void assertStatus(Status expected, Runnable action) {
        try {
            action.run();
            fail("Expected " + expected);
        } catch (ScimClientException sce) {
            assertEquals(expected.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    private OrganizationRepresentation createOrganization() {
        return createOrganization(KeycloakModelUtils.generateId());
    }

    protected OrganizationRepresentation createOrganization(String alias) {
        String name = KeycloakModelUtils.generateId();
        OrganizationRepresentation organization = new OrganizationRepresentation();
        organization.setName(name);
        organization.setAlias(alias);
        organization.addDomain(new OrganizationDomainRepresentation(name + ".org"));

        try (Response response = realm.admin().organizations().create(organization)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            organization.setId(ApiUtil.getCreatedId(response));
        }

        return organization;
    }

    protected void grantOrganization(ClientRepresentation client, OrganizationRepresentation organization) {
        grantOrganization(client, organization, Set.of(AdminPermissionsSchema.VIEW, AdminPermissionsSchema.MANAGE));
    }

    protected void grantOrganization(ClientRepresentation client, OrganizationRepresentation organization, Set<String> scopes) {
        String serviceAccountId = realm.admin().clients().get(client.getId()).toRepresentation().getServiceAccountUserId();
        UserPolicyRepresentation policy = new UserPolicyRepresentation();
        policy.setName(KeycloakModelUtils.generateId());
        policy.addUser(serviceAccountId);
        getAdminPermissionsClient().authorization().policies().user().create(policy).close();

        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName(KeycloakModelUtils.generateId());
        permission.setResourceType(AdminPermissionsSchema.ORGANIZATIONS_RESOURCE_TYPE);
        permission.setResources(Set.of(organization.getId()));
        permission.setScopes(scopes);
        permission.addPolicy(policy.getName());
        getAdminPermissionsClient().authorization().permissions().scope().create(permission).close();
    }

    private ClientResource getAdminPermissionsClient() {
        String id = realm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId();
        return realm.admin().clients().get(id);
    }

    public static class OrganizationScimRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.scimEnabled(true).organizationsEnabled(true).adminPermissionsEnabled(true);
        }
    }
}
