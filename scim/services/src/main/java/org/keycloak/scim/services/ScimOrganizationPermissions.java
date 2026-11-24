package org.keycloak.scim.services;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.Model;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.Permissions;
import org.keycloak.models.UserModel;
import org.keycloak.scim.resource.ScimOrganizationContext;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.services.resources.admin.fgap.OrganizationPermissionEvaluator;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;

/**
 * Permissions of a SCIM request scoped to an organization: the caller's permission to view or manage the
 * organization grants access to its members, and to nothing outside the organization.
 */
final class ScimOrganizationPermissions implements Permissions {

    private final KeycloakSession session;
    private final OrganizationModel organization;
    private final Permissions realmPermissions;
    private final OrganizationPermissionEvaluator organizationPermissions;

    ScimOrganizationPermissions(KeycloakSession session, OrganizationModel organization, AdminAuth auth) {
        this.session = session;
        this.organization = organization;
        this.realmPermissions = session.getContext().getPermissions();
        this.organizationPermissions = AdminPermissions.evaluator(session, session.getContext().getRealm(), auth).orgs();
    }

    @Override
    public boolean hasPermission(String resourceType, String scope) {
        return hasPermission(null, resourceType, scope);
    }

    @Override
    public boolean hasPermission(Model model, String resourceType, String scope) {
        if (USERS_RESOURCE_TYPE.equals(resourceType)) {
            return (model == null || ScimOrganizationContext.get(session).isMember((UserModel) model)) && hasOrganizationPermission(scope);
        }

        return false;
    }

    @Override
    public boolean isAdminUser(UserModel user) {
        return realmPermissions.isAdminUser(user);
    }

    @Override
    public boolean isAdminGroup(GroupModel group) {
        return realmPermissions.isAdminGroup(group);
    }

    private boolean hasOrganizationPermission(String scope) {
        return switch (scope) {
            case AdminPermissionsSchema.VIEW, AdminPermissionsSchema.QUERY -> organizationPermissions.canView(organization);
            case AdminPermissionsSchema.MANAGE -> organizationPermissions.canManage(organization);
            default -> false;
        };
    }
}
