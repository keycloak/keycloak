/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.broker.provider;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.broker.provider.mappersync.ConfigSyncEventListener;
import org.keycloak.cache.AlternativeLookupProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.GroupModel;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.RoleUtils;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.provider.Provider;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public abstract class AbstractIdentityProviderMapper implements IdentityProviderMapper {

    private static final Logger LOG = Logger.getLogger(AbstractIdentityProviderMapper.class);

    // Context data keys for the ids of the admin roles and of the groups with admin roles that mappers have removed from the
    // user during the current login. Other roles and groups are not recorded, because they can always be granted.
    private static final String REVOKED_ROLES = "MAPPER_REVOKED_ROLES";
    private static final String REMOVED_GROUPS = "MAPPER_REMOVED_GROUPS";

    private static volatile KeycloakSessionFactory keycloakSessionFactory;

    @Override
    public void close() {

    }

    @Override
    public IdentityProviderMapper create(KeycloakSession session) {
        return null;
    }

    @Override
    public void init(org.keycloak.Config.Scope config) {

    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        registerConfigSyncEventListenerOnce(factory);
    }

    private void registerConfigSyncEventListenerOnce(KeycloakSessionFactory factory) {
        /*
         * Make sure that the config sync listener is registered only once for a session factory. It would also be
         * possible to register it only once per VM, but that does not work fine in integration tests.
         */
        if (keycloakSessionFactory != factory) {
            synchronized (AbstractIdentityProviderMapper.class) {
                if (keycloakSessionFactory != factory) {
                    keycloakSessionFactory = factory;

                    LOG.debugf("Registering %s", ConfigSyncEventListener.class);
                    factory.register(new ConfigSyncEventListener());
                }
            }
        }
    }

    @Override
    public void preprocessFederatedIdentity(KeycloakSession session, RealmModel realm, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {

    }

    @Override
    public void importNewUser(KeycloakSession session, RealmModel realm, UserModel user, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {

    }

    @Override
    public void updateBrokeredUser(KeycloakSession session, RealmModel realm, UserModel user, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {

    }

    @Override
    public void updateBrokeredUserLegacy(KeycloakSession session, RealmModel realm, UserModel user, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {
        updateBrokeredUser(session, realm, user, mapperModel, context);
    }

    @Override
    public Set<Class<? extends Provider>> dependsOn() {
        return Set.of(AlternativeLookupProvider.class); //for caching
    }

    protected static boolean isAdminRoleGrantAllowed(KeycloakSession session, RealmModel realm, RoleModel role, IdentityProviderMapperModel mapperModel) {
        if (role == null || !AdminRoles.isAdminRoleOrComposite(role)) {
            return true;
        }
        IdentityProviderModel idp = session.identityProviders().getByAlias(mapperModel.getIdentityProviderAlias());
        if (idp == null) {
            LOG.warnf("Identity provider '%s' referenced by mapper '%s' in realm '%s' could not be resolved; denying admin role mapping.",
                    mapperModel.getIdentityProviderAlias(), mapperModel.getName(), realm.getName());
            return false;
        }
        if (!idp.isAllowAdminRoleMapping()) {
            LOG.warnf("Mapper '%s' on identity provider '%s' in realm '%s' attempted to grant admin role '%s' but '%s' is disabled.",
                    mapperModel.getName(), idp.getAlias(), realm.getName(), role.getName(), IdentityProviderModel.ALLOW_ADMIN_ROLE_MAPPING);
            return false;
        }
        return true;
    }

    protected static boolean isAdminGroupJoinAllowed(KeycloakSession session, RealmModel realm, GroupModel group, IdentityProviderMapperModel mapperModel) {
        if (group == null || !AdminRoles.groupHasAdminRoles(group)) {
            return true;
        }
        IdentityProviderModel idp = session.identityProviders().getByAlias(mapperModel.getIdentityProviderAlias());
        if (idp == null) {
            LOG.warnf("Identity provider '%s' referenced by mapper '%s' in realm '%s' could not be resolved; denying admin group mapping.",
                    mapperModel.getIdentityProviderAlias(), mapperModel.getName(), realm.getName());
            return false;
        }
        if (!idp.isAllowAdminRoleMapping()) {
            LOG.warnf("Mapper '%s' on identity provider '%s' in realm '%s' attempted to add the user to group '%s' which grants admin roles but '%s' is disabled.",
                    mapperModel.getName(), idp.getAlias(), realm.getName(), group.getName(), IdentityProviderModel.ALLOW_ADMIN_ROLE_MAPPING);
            return false;
        }
        return true;
    }

    /**
     * Same as {@link #isAdminRoleGrantAllowed(KeycloakSession, RealmModel, RoleModel, IdentityProviderMapperModel)}, but also
     * allows giving back a role that another mapper has revoked during the current login, as this does not grant anything new.
     */
    protected static boolean isAdminRoleGrantAllowed(KeycloakSession session, RealmModel realm, RoleModel role, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {
        return getRemovedIds(context, REVOKED_ROLES).contains(role.getId()) || isAdminRoleGrantAllowed(session, realm, role, mapperModel);
    }

    /**
     * Same as {@link #isAdminGroupJoinAllowed(KeycloakSession, RealmModel, GroupModel, IdentityProviderMapperModel)}, but also
     * allows giving back a membership that another mapper has removed during the current login, as this does not grant anything new.
     */
    protected static boolean isAdminGroupJoinAllowed(KeycloakSession session, RealmModel realm, GroupModel group, IdentityProviderMapperModel mapperModel, BrokeredIdentityContext context) {
        return getRemovedIds(context, REMOVED_GROUPS).contains(group.getId()) || isAdminGroupJoinAllowed(session, realm, group, mapperModel);
    }

    /**
     * Revokes the role from the user. Another mapper that applies can give it back during the same login.
     */
    protected static void revokeRole(UserModel user, RoleModel role, BrokeredIdentityContext context) {
        if (AdminRoles.isAdminRoleOrComposite(role) && user.hasDirectRole(role)) {
            getRemovedIds(context, REVOKED_ROLES).add(role.getId());
        }
        user.deleteRoleMapping(role);
    }

    /**
     * Removes the user from the group. Another mapper that applies can give the membership back during the same login.
     */
    protected static void leaveGroup(KeycloakSession session, UserModel user, GroupModel group, BrokeredIdentityContext context) {
        if (AdminRoles.groupHasAdminRoles(group) && isDirectMember(session, user, group)) {
            getRemovedIds(context, REMOVED_GROUPS).add(group.getId());
        }
        user.leaveGroup(group);
    }

    private static boolean isDirectMember(KeycloakSession session, UserModel user, GroupModel group) {
        // A cached user does not return organization groups. The lookup with paging parameters always reads the database, while
        // the cached one can be outdated for users of a storage provider that does not import them.
        Stream<GroupModel> groups = group.getType() == GroupModel.Type.ORGANIZATION
                ? session.getProvider(OrganizationProvider.class).getOrganizationGroupsByMember(group.getOrganization(), user, null, null, null)
                : user.getGroupsStream();
        return RoleUtils.isDirectMember(groups, group);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> getRemovedIds(BrokeredIdentityContext context, String key) {
        return (Set<String>) context.getContextData().computeIfAbsent(key, k -> new HashSet<String>());
    }
}
