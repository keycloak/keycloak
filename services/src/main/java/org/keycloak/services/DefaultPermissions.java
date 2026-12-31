package org.keycloak.services;

import org.keycloak.Token;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.Model;
import org.keycloak.models.Permissions;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.AdminRoot;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.services.resources.admin.fgap.ClientPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.GroupPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.RealmPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.UserPermissionEvaluator;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.REALMS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.ROLES_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;


public class DefaultPermissions implements Permissions {

    private final KeycloakSession session;
    private final KeycloakContext context;
    private AdminPermissionEvaluator realmAuth;
    private String realmAuthRealmId;

    public DefaultPermissions(KeycloakSession session, KeycloakContext context) {
        this.session = session;
        this.context = context;
    }

    @Override
    public boolean hasPermission(String resourceType, String scope) {
        return hasPermission(null, resourceType, scope);
    }

    @Override
    public boolean hasOneAdminRole(RealmModel realm, String... roles) {
        return context.getBearerToken() instanceof AccessToken token && getEvaluator(realm, token).hasOneAdminRole(roles);
    }

    @Override
    public boolean hasPermission(Model model, String realmResourceType, String scope) {
        return switch (realmResourceType) {
            case USERS_RESOURCE_TYPE -> evaluateUserPermission(model, scope);
            case GROUPS_RESOURCE_TYPE -> evaluateGroupPermission(model, scope);
            case REALMS_RESOURCE_TYPE -> evaluateRealmPermission(scope);
            case CLIENTS_RESOURCE_TYPE -> evaluateClientPermission(model, scope);
            case ROLES_RESOURCE_TYPE -> evaluateRolePermission(model, scope);
            default -> false;
        };
    }

    private boolean evaluateClientPermission(Model model, String scope) {
        Token token = context.getBearerToken();

        if (token instanceof AccessToken accessToken) {
            AdminPermissionEvaluator evaluator = getEvaluator(accessToken);
            ClientPermissionEvaluator clients = evaluator.clients();

            if (AdminPermissionsSchema.VIEW.equals(scope)) {
                return model == null ? clients.canView() : clients.canView((ClientModel) model);
            } else if (AdminPermissionsSchema.MANAGE.equals(scope)) {
                return model == null ? clients.canManage() : clients.canManage((ClientModel) model);
            } else if (AdminPermissionsSchema.QUERY.equals(scope)) {
                return clients.canList();
            }
        }

        return false;
    }

    private boolean evaluateGroupPermission(Model model, String scope) {
        Token token = context.getBearerToken();

        if (token instanceof AccessToken accessToken) {
            AdminPermissionEvaluator evaluator = getEvaluator(accessToken);
            GroupPermissionEvaluator groups = evaluator.groups();

            if (AdminPermissionsSchema.VIEW.equals(scope)) {
                return model == null ? groups.canView() : groups.canView((GroupModel) model);
            } else if (AdminPermissionsSchema.MANAGE.equals(scope)) {
                return model == null ? groups.canManage() : groups.canManage((GroupModel) model);
            } else if (AdminPermissionsSchema.MANAGE_MEMBERSHIP.equals(scope)) {
                return model != null && groups.canManageMembership((GroupModel) model);
            } else if (AdminPermissionsSchema.QUERY.equals(scope)) {
                return groups.canList();
            } else if (AdminPermissionsSchema.VIEW_MEMBERS.equals(scope)) {
                return groups.canViewMembers((GroupModel) model);
            }
        }

        return false;
    }

    private boolean evaluateUserPermission(Model model, String scope) {
        Token token = context.getBearerToken();

        if (token instanceof AccessToken accessToken) {
            AdminPermissionEvaluator evaluator = getEvaluator(accessToken);
            UserPermissionEvaluator users = evaluator.users();

            if (AdminPermissionsSchema.VIEW.equals(scope)) {
                return model == null ? users.canView() : users.canView((UserModel) model);
            } else if (AdminPermissionsSchema.MANAGE.equals(scope)) {
                return model == null ? users.canManage() : users.canManage((UserModel) model);
            } else if (AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP.equals(scope)) {
                return model != null && users.canManageGroupMembership((UserModel) model);
            } else if (AdminPermissionsSchema.QUERY.equals(scope)) {
                return users.canQuery();
            }
        }

        return false;
    }

    private boolean evaluateRealmPermission(String scope) {
        Token token = context.getBearerToken();

        if (token instanceof AccessToken accessToken) {
            AdminPermissionEvaluator evaluator = getEvaluator(accessToken);
            RealmPermissionEvaluator realms = evaluator.realm();

            if (AdminPermissionsSchema.VIEW.equals(scope)) {
                return realms.canViewRealm();
            }
        }

        return false;
    }

    private boolean evaluateRolePermission(Model model, String scope) {
        Token token = context.getBearerToken();

        if (token instanceof AccessToken accessToken) {
            AdminPermissionEvaluator evaluator = getEvaluator(accessToken);

            if (AdminPermissionsSchema.VIEW.equals(scope)) {
                // without a specific role, the caller must be able to view both realm roles and the roles of any client
                return model == null
                        ? evaluator.realm().canViewRealm() && evaluator.clients().canView()
                        : evaluator.roles().canView((RoleModel) model);
            }
        }

        return false;
    }

    @Override
    public boolean isAdminGroup(GroupModel group) {
        return AdminRoles.groupHasAdminRoles(group);
    }

    @Override
    public boolean isAdminUser(UserModel user) {
        // Direct role mappings (with composite resolution)
        if (user.getRoleMappingsStream()
                .anyMatch(AdminRoles::isAdminRoleOrComposite)) {
            return true;
        }
        // Group-inherited roles
        return user.getGroupsStream().anyMatch(AdminRoles::groupHasAdminRoles);
    }

    private AdminPermissionEvaluator getEvaluator(AccessToken accessToken) {
        return getEvaluator(context.getRealm(), accessToken);
    }

    private AdminPermissionEvaluator getEvaluator(RealmModel realm, AccessToken accessToken) {
        if (realmAuth == null || !realm.getId().equals(realmAuthRealmId)) {
            AdminAuth auth = AdminRoot.getRealmAdminAuth(session).orElseGet(() -> new AdminAuth(context.getRealm(), accessToken, context.getUser(), context.getClient()));
            realmAuth = AdminPermissions.evaluator(session, realm, auth);
            realmAuthRealmId = realm.getId();
        }
        return realmAuth;
    }
}
