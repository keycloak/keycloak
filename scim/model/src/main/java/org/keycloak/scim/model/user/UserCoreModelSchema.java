package org.keycloak.scim.model.user;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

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
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.schema.attribute.Attribute;
import org.keycloak.scim.resource.spi.MembershipChange;
import org.keycloak.scim.resource.spi.ScimInvalidValueException;
import org.keycloak.scim.resource.user.Email;
import org.keycloak.scim.resource.user.GroupMembership;
import org.keycloak.scim.resource.user.Name;
import org.keycloak.scim.resource.user.User;
import org.keycloak.utils.GroupUtils;
import org.keycloak.utils.KeycloakSessionUtil;

import static org.keycloak.utils.StringUtil.isBlank;

public final class UserCoreModelSchema extends AbstractUserModelSchema {

    // keys of the message bundle
    static final String PASSWORD_BLANK_MESSAGE = "scimPasswordBlankMessage";
    static final String PASSWORD_REMOVED_MESSAGE = "scimPasswordRemovedMessage";
    static final String PASSWORD_READ_ONLY_MESSAGE = "scimPasswordReadOnlyMessage";

    private final List<MembershipChange> membershipChanges = new ArrayList<>();

    public UserCoreModelSchema(KeycloakSession session) {
        super(session, Scim.getCoreSchema(User.class));
    }

    @Override
    public String getName() {
        return "User";
    }

    @Override
    public String getDescription() {
        return "User Account";
    }

    @Override
    protected boolean hasSchema(String attributeName) {
        String schema = Attribute.getSchema(attributeName);

        return schema == null || getId().equals(schema);
    }

    @Override
    protected Map<String, Attribute<UserModel, User>> getAttributeMappers() {
        List<Attribute<UserModel, User>> attributes = new ArrayList<>();

        attributes.addAll(Attribute.<UserModel, User>simple("userName")
                .required()
                .storedLowerCase()
                .serverUnique()
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>complex("emails", Email.class)
                .modelAttributeResolver(this::createModelAttributeResolver)
                .storedLowerCase()
                .globalUnique()
                .multivalued()
                .withModelSetter((TriConsumer<UserModel, String, Set<Email>>) (model, name, values) -> {
                    for (Email value : values) {
                        model.setEmail(value.getValue());
                        break;
                    }
                }, (BiConsumer<User, Collection<String>>) (user, emails) -> {
                    if (emails == null || emails.isEmpty()) {
                        return;
                    }
                    user.setEmail(emails.iterator().next());
                })
                .withModelRemover((TriConsumer<UserModel, String, Set<Email>>) (model, name, values) -> {
                    model.setEmail(null);
                })
                .withModelAdder((TriConsumer<UserModel, String, Set<Email>>) (model, name, values) -> {
                    for (Email value : values) {
                        model.setEmail(value.getValue());
                        break;
                    }
                })
                .build());
        attributes.addAll(Attribute.<UserModel, User>complex("name", Name.class)
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withAttribute("givenName", UserModel::setSingleAttribute)
                .withAttribute("formatted", UserModel::setSingleAttribute)
                .withAttribute("familyName", UserModel::setSingleAttribute)
                .withAttribute("middleName", UserModel::setSingleAttribute)
                .withAttribute("honorificPrefix", UserModel::setSingleAttribute)
                .withAttribute("honorificSuffix", UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("displayName")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("title")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("externalId")
                .caseExact()
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("userType")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("nickName")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("locale")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("timezone")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("preferredLanguage")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("profileUrl")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .withModelSetter(UserModel::setSingleAttribute)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("active")
                .modelAttributeResolver(this::createModelAttributeResolver)
                .bool()
                .withModelSetter(
                        (model, name, value) -> model.setEnabled(Boolean.parseBoolean(Optional.ofNullable(value).orElse("").toString()))
                        , (user, value) -> {
                            if (value == null) {
                                return;
                            }
                            user.setActive(Boolean.parseBoolean(value.toString()));
                        }
                )
                .build());
        // RFC 7643, Section 4.1.1: write-only and never returned. The value is staged and set as a
        // credential when the user is persisted, so it passes the password policy of the realm.
        attributes.addAll(Attribute.<UserModel, User>simple("password")
                .writeOnly()
                .returned(Attribute.RETURNED_NEVER)
                .modelAttributeResolver(Attribute::getName)
                .withModelSetter((TriConsumer<UserModel, String, String>) (model, name, value) -> {
                    if (value == null) {
                        return;
                    }
                    if (!(model instanceof UserModelAttributeRecorder recorder)) {
                        throw new IllegalStateException("password can only be set while the user is persisted");
                    }
                    if (value.isBlank()) {
                        throw new ScimInvalidValueException(PASSWORD_BLANK_MESSAGE);
                    }
                    recorder.setPassword(value);
                }, (BiConsumer<User, Object>) (user, value) -> {
                    // never returned
                })
                // PATCH remove, also as the first half of a PATCH replace; rejected when the user is persisted
                // unless a new password follows
                .withModelRemover((model, name, values) -> {
                    if (model instanceof UserModelAttributeRecorder recorder) {
                        recorder.removePassword();
                    }
                })
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("meta.created")
                .timestamp()
                .immutable()
                .modelAttributeResolver(this::createModelAttributeResolver)
                .build());
        attributes.addAll(Attribute.<UserModel, User>simple("meta.lastModified")
                .timestamp()
                .modelAttributeResolver(attribute -> "lastModifiedTimestamp")
                .build());
        attributes.addAll(Attribute.<UserModel, User>complex("groups", GroupMembership.class)
                .multivalued()
                .returned(Attribute.RETURNED_REQUEST)
                .modelAttributeResolver(Attribute::getName)
                .withModelSetter((TriConsumer<UserModel, String, Set<GroupMembership>>) (model, name, values) -> {
                    KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
                    RealmModel realm = session.getContext().getRealm();
                    checkUserMembershipPermission(session.getContext().getPermissions(), model);
                    List<GroupModel> remove = new ArrayList<>();

                    for (GroupUtils.GroupMembership membership : GroupUtils.getAllMemberships(session, model.getGroupsStream().toList())) {
                        if (values.stream().noneMatch(m -> membership.group().getId().equals(m.getValue()))) {
                            remove.add(membership.group());
                        }
                    }

                    for (GroupMembership membership : values) {
                        if (isBlank(membership.getValue())) {
                            throw new ModelValidationException("Group value is required");
                        }
                        GroupModel group = session.groups().getGroupById(realm, membership.getValue());

                        if (group == null || !canViewGroup(group)) {
                            throw new ModelValidationException("Group with id " + membership.getValue() + " not found");
                        }

                        checkGroupMembershipPermission(session.getContext().getPermissions(), group);
                        if (!RoleUtils.isDirectMember(model.getGroupsStream(), group)) {
                            model.joinGroup(group);
                            membershipChanges.add(new MembershipChange(group, model, true));
                        }
                    }

                    for (GroupModel group : remove) {
                        checkGroupMembershipPermission(session.getContext().getPermissions(), group);
                        if (RoleUtils.isDirectMember(model.getGroupsStream(), group)) {
                            model.leaveGroup(group);
                            membershipChanges.add(new MembershipChange(group, model, false));
                        }
                    }
                }, (BiConsumer<User, Collection<GroupModel>>) (user, groups) -> {
                    KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();

                    for (GroupUtils.GroupMembership membership : GroupUtils.getAllMemberships(session, groups)) {
                        GroupMembership rep = new GroupMembership();

                        rep.setValue(membership.group().getId());
                        rep.setDisplay(membership.group().getName());
                        rep.setType(membership.direct() ? "direct" : "indirect");

                        user.addGroup(rep);
                    }
                })
                .withModelRemover((TriConsumer<UserModel, String, Set<GroupMembership>>) (model, name, values) -> {
                    KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
                    RealmModel realm = session.getContext().getRealm();
                    checkUserMembershipPermission(session.getContext().getPermissions(), model);

                    for (GroupMembership membership : values) {
                        if (isBlank(membership.getValue())) {
                            throw new ModelValidationException("Group value is required");
                        }
                        GroupModel group = session.groups().getGroupById(realm, membership.getValue());

                        if (group == null || !canViewGroup(group)) {
                            throw new ModelValidationException("Group with id " + membership.getValue() + " not found");
                        }

                        checkGroupMembershipPermission(session.getContext().getPermissions(), group);
                        if (RoleUtils.isDirectMember(model.getGroupsStream(), group)) {
                            model.leaveGroup(group);
                            membershipChanges.add(new MembershipChange(group, model, false));
                        }
                    }
                })
                .withModelAdder((TriConsumer<UserModel, String, Set<GroupMembership>>) (model, name, values) -> {
                    KeycloakSession session = KeycloakSessionUtil.getKeycloakSession();
                    RealmModel realm = session.getContext().getRealm();
                    checkUserMembershipPermission(session.getContext().getPermissions(), model);

                    for (GroupMembership membership : values) {
                        if (isBlank(membership.getValue())) {
                            throw new ModelValidationException("Group value is required");
                        }
                        GroupModel group = session.groups().getGroupById(realm, membership.getValue());

                        if (group == null || !canViewGroup(group)) {
                            throw new ModelValidationException("Group with id " + membership.getValue() + " not found");
                        }

                        checkGroupMembershipPermission(session.getContext().getPermissions(), group);
                        if (!RoleUtils.isDirectMember(model.getGroupsStream(), group)) {
                            model.joinGroup(group);
                            membershipChanges.add(new MembershipChange(group, model, true));
                        }
                    }
                })
                .build());

        return attributes.stream().collect(Collectors.toMap(Attribute::getName, Function.identity()));
    }

    @Override
    public void populate(User resource, UserModel model) {
        super.populate(resource, model);
        setTimestamps(resource, model);
    }

    @Override
    public void populate(User resource, UserModel model, List<String> requestedAttributes, List<String> excludedAttributes) {
        super.populate(resource, model, requestedAttributes, excludedAttributes);
        setTimestamps(resource, model);
    }

    List<MembershipChange> getMembershipChanges() {
        return membershipChanges;
    }

    void clearMembershipChanges() {
        membershipChanges.clear();
    }

    private static void checkUserMembershipPermission(Permissions permissions, UserModel user) {
        if (!permissions.hasPermission(user, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.MANAGE_GROUP_MEMBERSHIP)) {
            throw new ForbiddenException();
        }
    }

    private static void checkGroupMembershipPermission(Permissions permissions, GroupModel group) {
        if (isOrganizationGroup(group)) {
            throw new ModelValidationException("Cannot access organization related group via non Organization API.");
        }
        if (permissions.isAdminGroup(group)) {
            throw new ForbiddenException();
        }
        if (!permissions.hasPermission(group, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, AdminPermissionsSchema.MANAGE_MEMBERSHIP)) {
            throw new ForbiddenException();
        }
    }

    private void setTimestamps(User resource, UserModel model) {
        Long createdTimestamp = model.getCreatedTimestamp();
        if (createdTimestamp != null) {
            resource.setCreatedTimestamp(createdTimestamp);
        }
        Long lastModified = model.getLastModifiedTimestamp();
        if (lastModified != null) {
            resource.setLastModifiedTimestamp(lastModified);
        }
    }
}
