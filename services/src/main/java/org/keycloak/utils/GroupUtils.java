package org.keycloak.utils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.Permissions;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.GroupPermissionEvaluator;



public class GroupUtils {

    /**
     * Functional interface for converting a GroupModel to GroupRepresentation.
     */
    @FunctionalInterface
    private interface GroupToRepresentationMapper {
        GroupRepresentation apply(GroupModel group);
    }

    /**
     * Functional interface for filtering groups based on permissions or other criteria.
     */
    @FunctionalInterface
    private interface GroupFilter {
        boolean shouldInclude(GroupModel group);
    }

    /**
     * Core implementation for building group hierarchy from subgroups.
     * This private method contains the shared logic used by both public variants.
     *
     * @param session The active keycloak session
     * @param realm The realm to operate on
     * @param groups The groups that we want to populate the hierarchy for
     * @param mapper Function to convert GroupModel to GroupRepresentation
     * @param filter Function to determine if a group should be included based on permissions
     * @param subGroupsCount Whether to populate subgroup counts
     * @return A stream of groups that contain all relevant groups from the root down with no extra siblings
     */
    private static Stream<GroupRepresentation> buildGroupHierarchy(
            KeycloakSession session,
            RealmModel realm,
            Stream<GroupModel> groups,
            GroupToRepresentationMapper mapper,
            GroupFilter filter,
            boolean subGroupsCount) {
        return buildGroupHierarchy(session, realm, groups, mapper, filter, subGroupsCount, null);
    }

    private static Stream<GroupRepresentation> buildGroupHierarchy(
            KeycloakSession session,
            RealmModel realm,
            Stream<GroupModel> groups,
            GroupToRepresentationMapper mapper,
            GroupFilter filter,
            boolean subGroupsCount,
            String stopAtParentId) {

        Map<String, GroupRepresentation> groupIdToGroups = new HashMap<>();
        Map<String, Boolean> canViewCache = new HashMap<>();
        boolean isV2 = AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(realm);

        groups.forEach(group -> {
            if (isV2) {
                // Under V2, leaf groups are already filtered at the SQL level by partial evaluation
                canViewCache.put(group.getId(), true);
            } else if (!canViewCache.computeIfAbsent(group.getId(), id -> filter.shouldInclude(group))) {
                return;
            }

            GroupRepresentation currGroup = mapper.apply(group);

            if (subGroupsCount) {
                populateSubGroupCount(group, currGroup);
            }

            groupIdToGroups.putIfAbsent(currGroup.getId(), currGroup);

            while (currGroup.getParentId() != null && !currGroup.getParentId().equals(stopAtParentId)) {
                GroupModel parentModel = session.groups().getGroupById(realm, currGroup.getParentId());

                boolean canViewParent = canViewCache.computeIfAbsent(parentModel.getId(), id -> filter.shouldInclude(parentModel));

                if (!canViewParent) {
                    if (!isV2) {
                        groupIdToGroups.remove(currGroup.getId());
                        break;
                    }
                }

                GroupRepresentation parent = groupIdToGroups.computeIfAbsent(
                    currGroup.getParentId(),
                    id -> canViewParent ?
                            mapper.apply(parentModel) :
                            ModelToRepresentation.groupToBriefRepresentation(parentModel)
                );

                if (subGroupsCount && canViewParent) {
                    populateSubGroupCount(parentModel, parent);
                }

                GroupRepresentation finalCurrGroup = currGroup;

                // Check the parent for existing subgroups that match the group we're currently operating on and merge them if needed
                Optional<GroupRepresentation> duplicateGroup = parent.getSubGroups() == null ?
                    Optional.empty() :
                    parent.getSubGroups().stream()
                        .filter(g -> g.equals(finalCurrGroup))
                        .findFirst();

                if (duplicateGroup.isPresent()) {
                    duplicateGroup.get().merge(currGroup);
                } else {
                    parent.getSubGroups().add(currGroup);
                }

                groupIdToGroups.remove(currGroup.getId());
                currGroup = parent;
            }
        });

        if (subGroupsCount) {
            groupIdToGroups.values().forEach(GroupUtils::deriveSubGroupCountFromChildren);
        }

        return groupIdToGroups.values().stream()
            .sorted(Comparator.comparing(GroupRepresentation::getName));
    }

    /**
     * This method takes the provided groups and attempts to load their parents all the way to the root group while maintaining the hierarchy data
     * for each GroupRepresentation object. Each resultant GroupRepresentation object in the stream should contain relevant subgroups to the originally
     * provided groups
     * @param session The active keycloak session
     * @param realm The realm to operate on
     * @param groups The groups that we want to populate the hierarchy for
     * @return A stream of groups that contain all relevant groups from the root down with no extra siblings
     */
    public static Stream<GroupRepresentation> populateGroupHierarchyFromSubGroups(KeycloakSession session, RealmModel realm, Stream<GroupModel> groups, boolean full, GroupPermissionEvaluator groupEvaluator, boolean subGroupsCount) {
        return buildGroupHierarchy(
            session,
            realm,
            groups,
            // Mapper with permission-aware representation
            group -> toRepresentation(groupEvaluator, group, full),
            groupEvaluator::canView,
            subGroupsCount
        );
    }

    /**
     * Simplified version of {@link #populateGroupHierarchyFromSubGroups(KeycloakSession, RealmModel, Stream, boolean, GroupPermissionEvaluator, boolean)}
     * that does not perform permission checks. Suitable for organization groups where access control is handled at the organization level.
     *
     * @param stopAtParentId If non-null, the hierarchy walk stops when a group's parentId matches this value,
     *                       preventing the parent from being included. This is used to exclude the internal
     *                       organization root group from the hierarchy.
     */
    public static Stream<GroupRepresentation> populateGroupHierarchyFromSubGroups(KeycloakSession session, RealmModel realm, Stream<GroupModel> groups, boolean full, boolean subGroupsCount, String stopAtParentId) {
        return buildGroupHierarchy(
            session,
            realm,
            groups,
            // Simple mapper without permissions
            group -> full ?
                ModelToRepresentation.toRepresentation(group, true) :
                ModelToRepresentation.groupToBriefRepresentation(group),
            // No filtering - always include all groups
            group -> true,
            subGroupsCount,
            stopAtParentId
        );
    }

    private static void deriveSubGroupCountFromChildren(GroupRepresentation group) {
        if (group.getSubGroups() != null) {
            group.getSubGroups().forEach(GroupUtils::deriveSubGroupCountFromChildren);
            if (group.getSubGroupCount() == null && !group.getSubGroups().isEmpty()) {
                group.setSubGroupCount((long) group.getSubGroups().size());
            }
        }
    }

    /**
     * This method's purpose is to look up the subgroup count of a Group and populate it on the representation. This has been kept separate from
     * {@link #toRepresentation} in order to keep database lookups separate from a function that aims to only convert objects
     * A way of cohesively ensuring that a GroupRepresentation always has a group count should be considered
     *
     * @param group model
     * @param representation group representation
     * @return
     */
    public static GroupRepresentation populateSubGroupCount(GroupModel group, GroupRepresentation representation) {
        representation.setSubGroupCount(group.getSubGroupsCount());
        return representation;
    }

    /**
     * Removes role and client entries from a {@link GroupRepresentation} that the caller
     * is not authorized to view. Recurses into subgroups.
     */
    public static void filterRolesInRepresentation(GroupRepresentation rep, RealmModel realm, KeycloakSession session, AdminPermissionEvaluator auth) {
        if (rep.getClientRoles() != null) {
            rep.getClientRoles().entrySet().removeIf(entry -> {
                ClientModel client = realm.getClientByClientId(entry.getKey());
                // No client-level gate: canView(role) falls back to canMapRole(role),
                // which makes roles visible even without viewing the client. (PR #52754)
                if (client == null) {
                    return true;
                }
                List<String> roles = entry.getValue();
                roles.removeIf(roleName -> {
                    RoleModel role = session.roles().getClientRole(client, roleName);
                    return role == null || !auth.roles().canView(role);
                });
                return roles.isEmpty();
            });
        }

        if (rep.getRealmRoles() != null) {
            rep.getRealmRoles().removeIf(roleName -> {
                RoleModel role = realm.getRole(roleName);
                return role == null || !auth.roles().canView(role);
            });
        }

        if (rep.getSubGroups() != null) {
            rep.getSubGroups().forEach(sub -> filterRolesInRepresentation(sub, realm, session, auth));
        }
    }

    /**
     * Checks that the caller is allowed to map every admin role the group (and its parents) grant.
     * Walks into composite roles to find nested admin roles.
     * Throws {@link jakarta.ws.rs.ForbiddenException} if the group carries admin roles the caller cannot map.
     */
    public static void checkAdminGroupRoles(GroupModel group, AdminPermissionEvaluator auth) {
        if (group == null) {
            return;
        }
        GroupModel current = group;
        Set<String> visitedRoles = new HashSet<>();
        Set<String> visitedGroups = new HashSet<>();
        while (current != null && visitedGroups.add(current.getId())) {
            try (Stream<RoleModel> roleMappingsStream = current.getRoleMappingsStream()) {
                roleMappingsStream.forEach(role -> requireMapRoleRecursive(role, auth, visitedRoles));
            }
            current = current.getParent();
        }
    }

    /**
     * Same as {@link #checkAdminGroupRoles(GroupModel, AdminPermissionEvaluator)}, but also checks every descendant of the group.
     * Use it for operations that affect the whole subtree, such as renaming (which changes the path of all descendants) or deleting.
     * Throws {@link jakarta.ws.rs.ForbiddenException} if the group, its parents or any of its descendants carry admin roles the caller cannot map.
     */
    public static void checkAdminGroupRolesInSubtree(KeycloakSession session, GroupModel group, AdminPermissionEvaluator auth) {
        if (group == null) {
            return;
        }
        checkAdminGroupRoles(group, auth);
        // The traversal must see every descendant, not only the ones the caller can view (FGAP partial evaluation filters
        // the subgroup queries when the realm cache is disabled). The role checks below are explicit and stay active.
        List<RoleModel> descendantRoles = AdminPermissionsSchema.runWithoutAuthorization(session, () -> {
            List<RoleModel> roles = new ArrayList<>();
            collectDescendantRoleMappings(group, roles);
            return roles;
        });
        Set<String> visited = new HashSet<>();
        descendantRoles.forEach(role -> requireMapRoleRecursive(role, auth, visited));
    }

    private static void collectDescendantRoleMappings(GroupModel group, List<RoleModel> roles) {
        Deque<GroupModel> queue = new ArrayDeque<>();
        Set<String> visitedGroups = new HashSet<>();
        Set<String> visitedRoles = new HashSet<>();
        try (Stream<GroupModel> subGroupsStream = group.getSubGroupsStream()) {
            subGroupsStream.forEach(g -> {
                if (visitedGroups.add(g.getId())) {
                    queue.add(g);
                }
            });
        }
        while (!queue.isEmpty()) {
            GroupModel current = queue.poll();
            try (Stream<RoleModel> roleMappingsStream = current.getRoleMappingsStream()) {
                roleMappingsStream.forEach(role -> {
                    if (visitedRoles.add(role.getId())) {
                        roles.add(role);
                    }
                });
            }
            try (Stream<GroupModel> subGroupsStream = current.getSubGroupsStream()) {
                subGroupsStream.forEach(g -> {
                    if (visitedGroups.add(g.getId())) {
                        queue.add(g);
                    }
                });
            }
        }
    }

    private static void requireMapRoleRecursive(RoleModel role, AdminPermissionEvaluator auth, Set<String> visited) {
        if (!visited.add(role.getId())) {
            return;
        }
        if (AdminRoles.isAdminRole(role)) {
            auth.roles().requireMapRole(role);
        }
        if (role.isComposite()) {
            try (Stream<RoleModel> compositesStream = role.getCompositesStream()) {
                compositesStream.forEach(child -> requireMapRoleRecursive(child, auth, visited));
            }
        }
    }

    //From org.keycloak.admin.ui.rest.GroupsResource
    // set fine-grained access for each group in the tree
    public static GroupRepresentation toRepresentation(GroupPermissionEvaluator groupsEvaluator, GroupModel groupTree, boolean full) {
        GroupRepresentation rep = ModelToRepresentation.toRepresentation(groupTree, full);
        rep.setAccess(groupsEvaluator.getAccess(groupTree));
        return rep;
    }

    public static Set<GroupMembership> getAllMemberships(KeycloakSession session, Collection<GroupModel> groups) {
        return getAllMemberships(session, groups, true);
    }

    public static Set<GroupMembership> getAllMemberships(KeycloakSession session, Collection<GroupModel> groups, boolean direct) {
        Set<GroupMembership> memberships = new HashSet<>();
        Permissions permissions = session.getContext().getPermissions();

        for (GroupModel group : groups) {
            if (!permissions.hasPermission(group, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW)) {
                continue;
            }

            GroupMembership membership = new GroupMembership(group, direct);

            if (!memberships.add(membership)) {
                continue;
            }

            if (group.getParentId() != null) {
                RealmModel realm = session.getContext().getRealm();
                GroupModel parent = session.groups().getGroupById(realm, group.getParentId());

                if (parent != null) {
                    memberships.addAll(getAllMemberships(session, List.of(parent), false));
                }
            }
        }

        return memberships;
    }

    public record GroupMembership(GroupModel group, boolean direct) {

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof GroupMembership that)) return false;
            return Objects.equals(group, that.group);
        }

        @Override
        public int hashCode() {
            return Objects.hash(group);
        }
    }
}
