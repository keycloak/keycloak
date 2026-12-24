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

package org.keycloak.authorization.fgap.evaluation.partial;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.GroupMemberDecision;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.model.Scope;
import org.keycloak.models.ClientModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;

/**
 * Resolves inherited group permissions for group queries and effective member permissions for user queries.
 */
final class ExtendChildrenPartialEvaluator {

    record Result(Set<String> allowed, Set<String> denied) {
        static final Result EMPTY = new Result(Set.of(), Set.of());
    }

    /** A group's own view permissions claim it. Otherwise the closest extended ancestor decides. */
    Result evaluateGroupView(KeycloakSession session, Function<Policy, Boolean> outcome) {
        RealmModel realm = session.getContext().getRealm();

        if (realm == null) {
            return Result.EMPTY;
        }

        ClientModel client = realm.getAdminPermissionsClient();

        if (client == null) {
            return Result.EMPTY;
        }

        AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);
        ResourceServer resourceServer = authorization.getStoreFactory().getResourceServerStore().findByClient(client);

        if (resourceServer == null || !AdminPermissionsSchema.SCHEMA.hasExtendChildrenPermissions(session, resourceServer)) {
            return Result.EMPTY;
        }

        // groups with a permission of their own for the scope, regardless of the admin the permission targets
        Set<String> claimedGroups = new HashSet<>();
        // outcome of the extended permissions for the scope, by group
        Map<String, List<Boolean>> extendedByGroup = new HashMap<>();
        Set<String> visitedPermissions = new HashSet<>();

        authorization.getStoreFactory().getPolicyStore().findByResourceType(resourceServer, GROUPS_RESOURCE_TYPE, permission -> {
            if (!visitedPermissions.add(permission.getId()) || !hasScope(permission, AdminPermissionsSchema.VIEW)) {
                return;
            }

            boolean extended = AdminPermissionsSchema.SCHEMA.isExtendChildren(permission);
            Boolean grants = extended ? outcome.apply(permission) : null;

            for (String groupId : permission.getResourceNames()) {
                if (GROUPS_RESOURCE_TYPE.equals(groupId)) {
                    continue;
                }

                claimedGroups.add(groupId);

                if (extended) {
                    extendedByGroup.computeIfAbsent(groupId, k -> new ArrayList<>()).add(grants);
                }
            }
        });

        if (extendedByGroup.isEmpty()) {
            return Result.EMPTY;
        }

        Set<String> allowed = new HashSet<>();
        Set<String> denied = new HashSet<>();
        // subgroups by group, as the subtrees of extended groups can overlap
        Map<String, List<GroupModel>> subGroups = new HashMap<>();

        for (Map.Entry<String, List<Boolean>> entry : extendedByGroup.entrySet()) {
            List<Boolean> outcomes = entry.getValue();

            if (!outcomes.contains(Boolean.FALSE) && outcomes.contains(null)) {
                // a permission that can not be decided might deny access during direct evaluation, so the descendants
                // are neither allowed nor denied. For group scopes, the walk of other ancestors still stops at this group
                continue;
            }

            GroupModel group = session.groups().getGroupById(realm, entry.getKey());

            if (group == null) {
                continue;
            }

            // all extended permissions on the group must grant, as with any other set of permissions for a resource
            boolean granted = !outcomes.contains(Boolean.FALSE);

            for (String descendant : getInheritingDescendants(group, claimedGroups, extendedByGroup.keySet(), subGroups)) {
                if (granted) {
                    allowed.add(descendant);
                } else {
                    denied.add(descendant);
                }
            }
        }

        return new Result(allowed, denied);
    }

    /**
     * Resolves, for every group that could be a direct membership, whether its members are visible. Each such group is
     * decided by the closest decisive vote: the group's own permissions, then the extending permissions of each
     * ancestor from nearest to farthest, then a permission for all groups. A grant or an effective denial is decisive;
     * an implicit miss is transparent and lets the walk continue. The resulting sets are intersected by the storage
     * layer (a member is visible when it belongs to an allowed group and to no denied group), so cross-membership
     * precedence of denials falls out of that intersection.
     */
    void resolveMemberPermissions(KeycloakSession session, PartialEvaluationContext context, Map<String, GroupMemberDecision> direct, Map<String, GroupMemberDecision> extend) {
        GroupMemberDecision typeVote = direct.get(GROUPS_RESOURCE_TYPE);

        // Extending ancestors whose vote is decisive carry their decision down their subtree.
        Set<String> extendRoots = new HashSet<>();
        extend.forEach((group, vote) -> {
            if (!GROUPS_RESOURCE_TYPE.equals(group) && isDecisive(vote)) {
                extendRoots.add(group);
            }
        });
        Map<String, List<String>> children = loadChildren(session, context.getStorage(), extendRoots);
        Map<String, String> parentOf = invertToParents(children);

        // Every group that could be a direct membership and is reached by some vote.
        Set<String> candidates = new HashSet<>();
        direct.keySet().forEach(group -> {
            if (!GROUPS_RESOURCE_TYPE.equals(group)) {
                candidates.add(group);
            }
        });
        candidates.addAll(parentOf.keySet());
        candidates.addAll(extendRoots);

        Set<String> allowed = new HashSet<>();
        Set<String> denied = new HashSet<>();
        for (String group : candidates) {
            GroupMemberDecision resolution = resolveGroup(group, direct, extend, parentOf);
            if (resolution == GroupMemberDecision.GRANT) {
                allowed.add(group);
            } else if (isBlocking(resolution)) {
                denied.add(group);
            }
        }

        // A permission for all groups applies to every membership that no specific vote decided.
        if (typeVote == GroupMemberDecision.GRANT) {
            allowed.add(GROUPS_RESOURCE_TYPE);
        } else if (isBlocking(typeVote)) {
            denied.add(GROUPS_RESOURCE_TYPE);
        }

        context.setAllowedGroups(allowed);
        context.setDeniedGroups(denied);
        context.setUngrantedGroups(Set.of());
    }

    private GroupMemberDecision resolveGroup(String group, Map<String, GroupMemberDecision> direct, Map<String, GroupMemberDecision> extend, Map<String, String> parentOf) {
        GroupMemberDecision own = direct.get(group);
        if (isDecisive(own)) {
            return own;
        }
        for (String ancestor = parentOf.get(group); ancestor != null; ancestor = parentOf.get(ancestor)) {
            GroupMemberDecision vote = extend.get(ancestor);
            if (isDecisive(vote)) {
                return vote;
            }
        }
        // Only a specific denial belongs in the set of blocked group IDs. Storage applies the fallback separately.
        return GroupMemberDecision.NO_GRANT;
    }

    private static boolean isDecisive(GroupMemberDecision vote) {
        return vote == GroupMemberDecision.GRANT || isBlocking(vote);
    }

    private static boolean isBlocking(GroupMemberDecision vote) {
        return vote == GroupMemberDecision.EXPLICIT_DENY || vote == GroupMemberDecision.INDETERMINATE;
    }

    private Map<String, String> invertToParents(Map<String, List<String>> children) {
        Map<String, String> parentOf = new HashMap<>();
        children.forEach((parent, kids) -> kids.forEach(child -> parentOf.put(child, parent)));
        return parentOf;
    }

    private Map<String, List<String>> loadChildren(KeycloakSession session, PartialEvaluationStorageProvider storage, Set<String> roots) {
        Map<String, List<String>> children = new HashMap<>();
        Set<String> visited = new HashSet<>(roots);
        Set<String> parents = roots;
        while (!parents.isEmpty()) {
            Set<String> next = new HashSet<>();
            BiConsumer<String, String> collect = (parent, child) -> {
                children.computeIfAbsent(parent, key -> new ArrayList<>()).add(child);
                if (visited.add(child)) {
                    next.add(child);
                }
            };
            if (storage == null) {
                forEachChildGroup(session, parents, collect);
            } else {
                storage.forEachChildGroup(session, parents, collect);
            }
            parents = next;
        }
        return children;
    }

    static void forEachChildGroup(KeycloakSession session, Set<String> parentIds, BiConsumer<String, String> consumer) {
        try (var parents = session.groups().getGroupsStream(session.getContext().getRealm(), parentIds.stream())) {
            parents.forEach(parent -> {
                try (var children = parent.getSubGroupsStream()) {
                    children.forEach(child -> consumer.accept(parent.getId(), child.getId()));
                }
            });
        }
    }

    /**
     * Returns the descendants of {@code group} that inherit its extended permissions. Descendants in {@code claimedGroups}
     * are skipped because their own permissions decide, and the walk stops at descendants in {@code stopAt}, whose
     * own extended permissions take over for their subtree.
     */
    private Set<String> getInheritingDescendants(GroupModel group, Set<String> claimedGroups, Set<String> stopAt, Map<String, List<GroupModel>> subGroups) {
        Set<String> result = new HashSet<>();
        Set<String> visited = new HashSet<>();
        Deque<GroupModel> queue = new ArrayDeque<>();

        visited.add(group.getId());
        queue.addAll(getSubGroups(group, subGroups));

        while (!queue.isEmpty()) {
            GroupModel current = queue.poll();

            if (!visited.add(current.getId())) {
                continue;
            }

            if (stopAt.contains(current.getId())) {
                continue;
            }

            if (!claimedGroups.contains(current.getId())) {
                result.add(current.getId());
            }

            queue.addAll(getSubGroups(current, subGroups));
        }

        return result;
    }

    private List<GroupModel> getSubGroups(GroupModel group, Map<String, List<GroupModel>> subGroups) {
        return subGroups.computeIfAbsent(group.getId(), id -> group.getSubGroupsStream().toList());
    }

    private boolean hasScope(Policy permission, String scope) {
        for (Scope s : permission.getScopes()) {
            if (s.getName().equals(scope)) {
                return true;
            }
        }
        return false;
    }
}
