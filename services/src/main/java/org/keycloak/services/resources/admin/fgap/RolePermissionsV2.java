/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.services.resources.admin.fgap;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.keycloak.Config;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.Resource;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleContainerModel;
import org.keycloak.models.RoleModel;
import org.keycloak.services.resources.admin.fgap.ModelRecord.RoleModelRecord;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.ROLES_RESOURCE_TYPE;

class RolePermissionsV2 extends RolePermissions {

    private final FineGrainedAdminPermissionEvaluator eval;

    RolePermissionsV2(KeycloakSession session, RealmModel realm, AuthorizationProvider authz, MgmtPermissions root) {
        super(session, realm, authz, root);
        this.eval = new FineGrainedAdminPermissionEvaluator(session, root, resourceStore, policyStore);
    }

    @Override
    public boolean canMapRole(RoleModel role) {
        if (isRealmAdminRole(role)) {
            return canMapRealmAdminRole(role);
        }

        // a non-admin composite role may still grant admin roles through its children
        if (!canMapCompositeAdminRoles(role, this::canMapRealmAdminRole)) {
            return false;
        }

        if (root.hasOneAdminRole(AdminRoles.MANAGE_USERS)) {
            // user has manage-users, so they can map any non-admin role
            return true;
        }

        if (role.getContainer() instanceof ClientModel clientModel) {
            if (root.clients().canMapRoles(clientModel)) {
                return true;
            }
        }

        return eval.hasPermission(new RoleModelRecord(role), null, AdminPermissionsSchema.MAP_ROLE);
    }

    @Override
    public boolean canMapComposite(RoleModel role) {
        if (isRealmAdminRole(role)) {
            return canMapRealmAdminComposite(role);
        }

        // a non-admin composite role may still grant admin roles through its children
        if (!canMapCompositeAdminRoles(role, this::canMapRealmAdminComposite)) {
            return false;
        }

        if (canManageDefault(role)) {
            // user has manage-realm or manage-client roles, so they can map any non-admin composite role
            return checkAdminRoles(role);
        }

        if (role.getContainer() instanceof ClientModel clientModel) {
            if (root.hasOneAdminRole(AdminRoles.MANAGE_CLIENTS)) {
                return true;
            }
            if (root.clients().canMapCompositeRoles(clientModel)) {
                return true;
            }
        } else {
            if (root.hasOneAdminRole(AdminRoles.MANAGE_REALM)) {
                return true;
            }
        }

        return eval.hasPermission(new RoleModelRecord(role), null, AdminPermissionsSchema.MAP_ROLE_COMPOSITE);
    }

    @Override
    public boolean canMapClientScope(RoleModel role) {
        if (isRealmAdminRole(role)) {
            return canMapRealmAdminClientScope(role);
        }

        // a non-admin composite role may still grant admin roles through its children
        if (!canMapCompositeAdminRoles(role, this::canMapRealmAdminClientScope)) {
            return false;
        }

        if (role.getContainer() instanceof ClientModel clientModel) {
            if (root.hasOneAdminRole(AdminRoles.MANAGE_CLIENTS)) {
                return true;
            }
            if (root.clients().canMapClientScopeRoles(clientModel)) {
                return true;
            }
        } else {
            if (root.hasOneAdminRole(AdminRoles.MANAGE_REALM)) {
                return true;
            }
        }

        return eval.hasPermission(new RoleModelRecord(role), null, AdminPermissionsSchema.MAP_ROLE_CLIENT_SCOPE);
    }

    @Override
    public Set<String> getRoleIdsByScope(String scope) {
        return eval.getIdsByScope(ROLES_RESOURCE_TYPE, scope);
    }

    @Override
    public boolean isPermissionsEnabled(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public void setPermissionsEnabled(RoleModel role, boolean enable) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Map<String, String> getPermissions(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy mapRolePermission(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy mapCompositePermission(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy mapClientScopePermission(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Resource resource(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public ResourceServer resourceServer(RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy manageUsersPolicy(ResourceServer server) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy viewUsersPolicy(ResourceServer server) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    @Override
    public Policy rolePolicy(ResourceServer server, RoleModel role) {
        throw new UnsupportedOperationException("Not supported in V2");
    }

    private boolean canMapRealmAdminRole(RoleModel role) {
        if (realm.isAdminPermissionsEnabled()) {
            // only server or realm admins can map roles if FGAP is enabled
            return root.isRealmAdmin();
        }
        // otherwise, check if the user is granted with manage-users and is granted with the role being granted
        return root.hasOneAdminRole(AdminRoles.MANAGE_USERS) && checkAdminRoles(role);
    }

    private boolean canMapRealmAdminComposite(RoleModel role) {
        if (realm.isAdminPermissionsEnabled()) {
            // only server or realm admins can map roles if FGAP is enabled
            return root.isRealmAdmin();
        }
        // otherwise, check if the user is granted with manage-realm or manage-client roles and is granted with the role being granted
        return canManageDefault(role) && checkAdminRoles(role);
    }

    private boolean canMapRealmAdminClientScope(RoleModel role) {
        if (realm.isAdminPermissionsEnabled()) {
            // only server or realm admins can map roles if FGAP is enabled
            return root.isRealmAdmin();
        }
        // otherwise, check if the user is granted with manage-clients and is granted with the role being granted
        return root.hasOneAdminRole(AdminRoles.MANAGE_CLIENTS) && checkAdminRoles(role);
    }

    private boolean canMapCompositeAdminRoles(RoleModel role, Predicate<RoleModel> check) {
        if (!role.isComposite()) {
            return true;
        }
        if (root.isRealmAdmin()) {
            // Server and realm admins are allowed to map any role, so no traversal is done for them
            return true;
        }
        Set<String> visited = new HashSet<>();
        visited.add(role.getId());
        return compositeAdminRoles(role, visited).allMatch(check);
    }

    private Stream<RoleModel> compositeAdminRoles(RoleModel role, Set<String> visited) {
        return role.getCompositesStream()
                .filter(child -> visited.add(child.getId()))
                .flatMap(child -> {
                    if (isRealmAdminRole(child)) {
                        return Stream.of(child);
                    }
                    return child.isComposite() ? compositeAdminRoles(child, visited) : Stream.empty();
                });
    }

    private boolean isRealmAdminRole(RoleModel role) {
        RoleContainerModel container = role.getContainer();
        boolean isMasterRealmRole = container.equals(root.getMasterRealm());
        boolean isMasterRealmManagementAdminRole = (container instanceof ClientModel c)
                && c.getRealm().getName().equals(Config.getAdminRealm())
                && c.getClientId().endsWith("-realm");
        boolean isRealmManagementAdminRole = container.equals(root.getRealmManagementClient());

        if (isMasterRealmRole|| isRealmManagementAdminRole || isMasterRealmManagementAdminRole) {
            return AdminRoles.ALL_ROLES.contains(role.getName());
        }

        return false;
    }
}
