package org.keycloak.scim.model.group;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.common.util.TriConsumer;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.Permissions;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.RoleUtils;
import org.keycloak.scim.protocol.ForbiddenException;
import org.keycloak.scim.resource.group.Group;
import org.keycloak.scim.resource.group.Member;
import org.keycloak.scim.resource.schema.AbstractModelSchema;
import org.keycloak.scim.resource.schema.attribute.Attribute;
import org.keycloak.scim.resource.spi.MembershipChange;
import org.keycloak.utils.KeycloakSessionUtil;

import static org.keycloak.utils.StringUtil.isBlank;

public final class GroupCoreModelSchema extends AbstractModelSchema<GroupModel, Group> {

    private final KeycloakSession session;
    private final List<MembershipChange> membershipChanges = new ArrayList<>();

    public GroupCoreModelSchema(KeycloakSession session) {
        super(Group.SCHEMA);
        this.session = session;
    }

    @Override
    public String getId() {
        return Group.SCHEMA;
    }

    @Override
    public String getName() {
        return "Group";
    }

    @Override
    public String getDescription() {
        return getName();
    }

    @Override
    protected Set<String> getModelAttributeNames() {
        return Set.of("name", "externalId", "members");
    }

    @Override
    protected Object getAttributeValue(GroupModel model, String name) {
        return switch (name) {
            case "name" -> model.getName();
            case "externalId" -> model.getFirstAttribute("externalId");
            case "members" -> {
                KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
                RealmModel realm = session.getContext().getRealm();
                Permissions permissions = session.getContext().getPermissions();
                Stream<UserModel> members = Stream.empty();

                if (permissions.hasPermission(model, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW_MEMBERS)) {
                    members = session.users().getGroupMembersStream(realm, model)
                            .filter(this::canViewUser);
                }

                yield members.toList();
            }
            case "createdTimestamp" -> model.getCreatedTimestamp();
            default -> null;
        };
    }

    @Override
    protected String getAttributeSchemaName(String name) {
        return switch (name) {
            case "name" -> "displayName";
            case "externalId" -> name;
            case "members" -> "members";
            default -> null;
        };
    }

    @Override
    protected Map<String, Attribute<GroupModel, Group>> getAttributeMappers() {
        List<Attribute<GroupModel, Group>> attributes = new ArrayList<>(Attribute.<GroupModel, Group>simple("displayName")
                    .modelAttributeResolver((attribute) -> {
                        if (attribute.getName().equals("displayName")) {
                            return "name";
                        }
                        return null;
                    })
                    .withModelSetter((m, name) -> {
                        if (name != null) {
                            m.setName(name);
                        }
                    })
                    .build());
        attributes.addAll(Attribute.<GroupModel, Group>simple("externalId")
                .caseExact()
                .immutable()
                .string()
                .withModelSetter(GroupModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<GroupModel, Group>simple("meta.created")
                .timestamp()
                .immutable()
                .modelAttributeResolver(attribute -> "createdTimestamp")
                .build());
        attributes.addAll(Attribute.<GroupModel, Group>simple("meta.lastModified")
                .timestamp()
                .modelAttributeResolver(attribute -> "lastModifiedTimestamp")
                .build());
        attributes.addAll(Attribute.<GroupModel, Group>complex("members", Member.class)
                .multivalued()
                .returned(Attribute.RETURNED_REQUEST)
                .modelAttributeResolver(Attribute::getName)
                .withModelSetter((TriConsumer<GroupModel, String, Set<Member>>) (model, name, values) -> {
                    if (!Optional.ofNullable(values).orElse(Set.of()).isEmpty()) {
                        // managing members on updates are not supported, client should use PATCH
                        throw new ModelValidationException("Managing members on updates are not supported");
                    }
                }, (BiConsumer<Group, Collection<UserModel>>) (group, users) -> {
                    for (UserModel user : Optional.ofNullable(users).orElse(List.of())) {
                        if (!canViewUser(user)) {
                            throw new ModelValidationException("User with id " + user.getId() + " not found");
                        }

                        Member member = new Member();
                        member.setValue(user.getId());
                        member.setDisplay(user.getUsername());
                        member.setType("User");
                        group.addMember(member);
                    }
                })
                .withModelRemover((TriConsumer<GroupModel, String, Set<Member>>) this::removeMembers)
                .withModelAdder((TriConsumer<GroupModel, String, Set<Member>>) this::addMembers)
                .withModelReplacer((TriConsumer<GroupModel, String, Set<Member>>) this::replaceMembers)
                .build());
        return attributes.stream().collect(Collectors.toMap(Attribute::getName, Function.identity()));
    }

    @Override
    public void populate(Group resource, GroupModel model) {
        super.populate(resource, model);
        setTimestamps(resource, model);
    }

    @Override
    public void populate(Group resource, GroupModel model, List<String> requestedAttributes, List<String> excludedAttributes) {
        super.populate(resource, model, requestedAttributes, excludedAttributes);
        setTimestamps(resource, model);
    }

    @Override
    public void validate(Group representation) throws ModelValidationException {
        if (isBlank(representation.getDisplayName())) {
            throw new ModelValidationException("Display name is required");
        }
    }

    List<MembershipChange> getMembershipChanges() {
        return membershipChanges;
    }

    void clearMembershipChanges() {
        membershipChanges.clear();
    }

    private void setTimestamps(Group resource, GroupModel model) {
        Long createdTimestamp = model.getCreatedTimestamp();
        if (createdTimestamp != null) {
            resource.setCreatedTimestamp(createdTimestamp);
        }
        Long lastModified = model.getLastModifiedTimestamp();
        if (lastModified != null) {
            resource.setLastModifiedTimestamp(lastModified);
        }
    }

    private void removeMembers(GroupModel model, String name, Set<Member> values) {
        KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
        RealmModel realm = session.getContext().getRealm();
        checkGroupMembershipPermission(session.getContext().getPermissions(), model);

        if (values.isEmpty()) {
            checkGroupHasNoServiceAccounts(realm, model);
        }

        for (Member member : values) {
            UserModel user = requireManageableMember(realm, member);
            if (RoleUtils.isDirectMember(user.getGroupsStream(), model)) {
                user.leaveGroup(model);
                membershipChanges.add(new MembershipChange(model, user, false));
            }
        }
    }

    private void addMembers(GroupModel model, String name, Set<Member> values) {
        KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
        RealmModel realm = session.getContext().getRealm();
        checkGroupMembershipPermission(session.getContext().getPermissions(), model);

        for (Member member : values) {
            UserModel user = requireManageableMember(realm, member);
            if (!RoleUtils.isDirectMember(user.getGroupsStream(), model)) {
                user.joinGroup(model);
                membershipChanges.add(new MembershipChange(model, user, true));
            }
        }
    }

    /**
     * Replaces the SCIM {@code members} attribute with {@code values}. Every id in the payload is authorized, including
     * ids that are already members. Join, leave, and membership events still follow the diff. Ids that are not part of
     * the SCIM attribute and were omitted from the payload stay in the group.
     */
    private void replaceMembers(GroupModel model, String name, Set<Member> values) {
        Set<Member> target = Optional.ofNullable(values).orElse(Set.of());

        KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
        RealmModel realm = session.getContext().getRealm();
        checkGroupMembershipPermission(session.getContext().getPermissions(), model);

        for (Member member : target) {
            requireManageableMember(realm, member);
        }

        Set<String> targetIds = target.stream().map(Member::getValue).collect(Collectors.toSet());
        Set<String> currentIds;

        try (Stream<String> memberIds = session.users().getGroupMemberIdsStream(realm, model)) {
            currentIds = memberIds.collect(Collectors.toSet());
        }

        Set<Member> toAdd = target.stream()
                .filter(member -> !currentIds.contains(member.getValue()))
                .collect(Collectors.toSet());
        Set<Member> toRemove = currentIds.stream()
                .filter(id -> !targetIds.contains(id))
                .filter(id -> shouldRemoveOnReplace(session, realm, id))
                .map(GroupCoreModelSchema::memberWithId)
                .collect(Collectors.toSet());

        if (!toAdd.isEmpty()) {
            addMembers(model, name, toAdd);
        }
        if (!toRemove.isEmpty()) {
            removeMembers(model, name, toRemove);
        }
    }

    /**
     * Same checks as adding a member: the user must exist, be visible to SCIM, and be manageable.
     * Service accounts fail the visibility check, matching add.
     */
    private UserModel requireManageableMember(RealmModel realm, Member member) {
        if (isBlank(member.getValue())) {
            throw new ModelValidationException("Member value is required");
        }
        UserModel user = session.users().getUserById(realm, member.getValue());
        if (user == null || !canViewUser(user)) {
            throw new ModelValidationException("User with id " + member.getValue() + " not found");
        }
        checkRequireManageGroupMembership(session.getContext().getPermissions(), user);
        return user;
    }

    /**
     * Omitted users that SCIM does not list stay in the group. A dangling membership id cannot be loaded, so it is
     * left in place instead of failing the replace.
     */
    private boolean shouldRemoveOnReplace(KeycloakSession session, RealmModel realm, String userId) {
        UserModel user = session.users().getUserById(realm, userId);

        if (user == null) {
            return false;
        }

        return canViewUser(user);
    }

    private static Member memberWithId(String userId) {
        Member member = new Member();
        member.setValue(userId);
        return member;
    }

    private static void checkGroupMembershipPermission(Permissions permissions, GroupModel group) {
        if (GroupModel.Type.ORGANIZATION.equals(group.getType()) && group.getOrganization() != null) {
            throw new ModelValidationException("Invalid group");
        }
        if (permissions.isAdminGroup(group)) {
            throw new ForbiddenException();
        }
        if (!permissions.hasPermission(group, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, AdminPermissionsSchema.MANAGE_MEMBERSHIP)) {
            throw new ForbiddenException();
        }
    }

    private void checkRequireManageGroupMembership(Permissions permissions, UserModel model) {
        if (model.isServiceAccount()) {
            throw new ForbiddenException();
        }
        if (permissions.isAdminUser(model)) {
            throw new ForbiddenException();
        }
        if (!permissions.hasPermission(model, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP)) {
            throw new ForbiddenException();
        }
    }

    private void checkGroupHasNoServiceAccounts(RealmModel realm, GroupModel group) {
        if (AdminPermissionsSchema.runWithoutAuthorization(session, () -> hasServiceAccountMembers(realm, group))) {
            throw new ModelValidationException("Invalid group");
        }
    }

    private boolean hasServiceAccountMembers(RealmModel realm, GroupModel group) {
        if (session.users().getGroupMembersStream(realm, group).anyMatch(UserModel::isServiceAccount)) {
            return true;
        }

        return group.getSubGroupsStream().anyMatch(child -> hasServiceAccountMembers(realm, child));
    }

    private boolean canViewUser(UserModel u) {
        if (u.isServiceAccount()) {
            return false;
        }
        Permissions permissions = session.getContext().getPermissions();
        return permissions.hasPermission(u, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW);
    }
}
