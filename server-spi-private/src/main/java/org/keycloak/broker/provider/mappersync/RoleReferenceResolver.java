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

package org.keycloak.broker.provider.mappersync;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.keycloak.models.ClientModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;

import static org.keycloak.models.utils.KeycloakModelUtils.CLIENT_ROLE_SEPARATOR;
import static org.keycloak.models.utils.KeycloakModelUtils.MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE;

/**
 * Determines which roles a role reference like {@code clientId.roleName} can refer to.
 * <p>
 * Client IDs and role names can both contain dots, so a reference can be ambiguous: {@code target.sub.admin} can be
 * the realm role {@code target.sub.admin}, the role {@code sub.admin} of the client {@code target} or the role
 * {@code admin} of the client {@code target.sub}. Without a cache the client with the longest matching ID wins, but the
 * lookup cache used at login is local to each node and is not invalidated when a client or a role is renamed, so it can
 * still return another one of these roles. A comparison of strings is therefore not sufficient to tell whether a mapper
 * still grants the same role after a rename. Instead, {@link #candidates(String)} is evaluated for a reference before
 * and after the rename, so that the rename can be rejected if the reference could be resolved to another role
 * afterwards.
 * <p>
 * The synchronizers are called after the rename has been applied to the model. The factory methods create resolvers
 * for the state before and after the rename, in which the renamed client or role is pinned under its previous or new
 * name, so that the result does not depend on the caching of the realm and client providers within the transaction.
 * <p>
 * Lookups are memoized, including the ones that find nothing (which are not cached by the realm cache), so an instance
 * is meant to be used for the handling of a single event only.
 */
final class RoleReferenceResolver {

    /**
     * Stands for the renamed role in the resolvers created by {@link #beforeRoleNameChange} and
     * {@link #afterRoleNameChange}, as the event of a role name change does not provide the role itself.
     */
    static final String RENAMED_ROLE_ID = "renamed-role";

    /**
     * @param roleId     the ID of the role
     * @param clientUuid the internal ID of the client that owns the role, {@code null} for a realm role
     */
    record RoleCandidate(String roleId, String clientUuid) {
    }

    private record RoleName(String clientId, String name) {
    }

    private final RealmModel realm;
    private final Map<String, Optional<ClientModel>> clientsByClientId = new HashMap<>();
    private final Map<RoleName, Optional<String>> roleIds = new HashMap<>();

    private RoleReferenceResolver(RealmModel realm) {
        this.realm = realm;
    }

    /**
     * Creates a resolver for the state before the ID of the client changed.
     */
    static RoleReferenceResolver beforeClientIdChange(RealmModel realm, ClientModel client, String previousClientId,
            String newClientId) {
        RoleReferenceResolver resolver = new RoleReferenceResolver(realm);
        resolver.clientsByClientId.put(previousClientId, Optional.of(client));
        resolver.clientsByClientId.put(newClientId, Optional.empty());
        return resolver;
    }

    /**
     * Creates a resolver for the state after the ID of the client changed.
     */
    static RoleReferenceResolver afterClientIdChange(RealmModel realm, ClientModel client, String previousClientId,
            String newClientId) {
        RoleReferenceResolver resolver = new RoleReferenceResolver(realm);
        resolver.clientsByClientId.put(previousClientId, Optional.empty());
        resolver.clientsByClientId.put(newClientId, Optional.of(client));
        return resolver;
    }

    /**
     * Creates a resolver for the state before the role was renamed.
     *
     * @param clientId the client ID of the client of the role, {@code null} for a realm role
     */
    static RoleReferenceResolver beforeRoleNameChange(RealmModel realm, String clientId, String previousName,
            String newName) {
        RoleReferenceResolver resolver = new RoleReferenceResolver(realm);
        resolver.roleIds.put(new RoleName(clientId, previousName), Optional.of(RENAMED_ROLE_ID));
        resolver.roleIds.put(new RoleName(clientId, newName), Optional.empty());
        return resolver;
    }

    /**
     * Creates a resolver for the state after the role was renamed.
     *
     * @param clientId the client ID of the client of the role, {@code null} for a realm role
     */
    static RoleReferenceResolver afterRoleNameChange(RealmModel realm, String clientId, String previousName,
            String newName) {
        RoleReferenceResolver resolver = new RoleReferenceResolver(realm);
        resolver.roleIds.put(new RoleName(clientId, previousName), Optional.empty());
        resolver.roleIds.put(new RoleName(clientId, newName), Optional.of(RENAMED_ROLE_ID));
        return resolver;
    }

    ClientModel getClient(String clientId) {
        return clientsByClientId.computeIfAbsent(clientId, id -> Optional.ofNullable(realm.getClientByClientId(id)))
                .orElse(null);
    }

    /**
     * Decides whether a change of the referenced role or client is safe for a mapper reference that is affected by it.
     * <p>
     * A reference that can refer to more than one role is ambiguous: which role a login grants depends on the content
     * of the lookup cache of the node that handles it. Such a reference is only safe if the change does not affect the
     * roles it can refer to. Otherwise the change could make a login grant another role than before, so it is not safe.
     * A reference that can refer to one role at most is safe if the change does not add a role to it, which includes a
     * dangling reference that becomes active. A reference that is adjusted to the change must refer to the same roles
     * afterwards. A dangling reference that stays dangling is safe.
     */
    static boolean isSafe(Set<RoleCandidate> before, Set<RoleCandidate> after, boolean rewritten) {
        if (before.equals(after)) {
            return true;
        }
        return !rewritten && before.size() <= 1 && before.containsAll(after);
    }

    /**
     * Collects all existing roles the reference can be resolved to, regardless of the lookup cache: the realm role
     * with that name and the role of every client whose ID is a prefix of the reference. The same limit of lookups as
     * at login applies.
     *
     * @return the roles, empty if the reference does not refer to any existing role
     */
    Set<RoleCandidate> candidates(String roleValue) {
        Set<RoleCandidate> candidates = new HashSet<>();
        findRoleId(null, roleValue).ifPresent(roleId -> candidates.add(new RoleCandidate(roleId, null)));

        int lookups = 0;
        int separatorIndex = roleValue.lastIndexOf(CLIENT_ROLE_SEPARATOR);
        while (separatorIndex >= 0 && lookups < MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE) {
            lookups++;
            // the prefix is used as the client ID, as the renamed client has a different ID in the model than in the
            // state before the rename
            String clientId = roleValue.substring(0, separatorIndex);
            ClientModel client = getClient(clientId);
            if (client != null) {
                findRoleId(clientId, roleValue.substring(separatorIndex + 1))
                        .ifPresent(roleId -> candidates.add(new RoleCandidate(roleId, client.getId())));
            }
            separatorIndex = roleValue.lastIndexOf(CLIENT_ROLE_SEPARATOR, separatorIndex - 1);
        }
        return candidates;
    }

    /**
     * @param clientId the ID of the client of the role, {@code null} for a realm role
     */
    private Optional<String> findRoleId(String clientId, String roleName) {
        return roleIds.computeIfAbsent(new RoleName(clientId, roleName), r -> {
            RoleModel role = clientId == null ? realm.getRole(roleName) : getClient(clientId).getRole(roleName);
            return Optional.ofNullable(role).map(RoleModel::getId);
        });
    }
}
