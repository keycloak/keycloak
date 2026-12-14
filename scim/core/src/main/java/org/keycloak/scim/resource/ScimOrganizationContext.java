package org.keycloak.scim.resource;

import java.util.Set;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.Permissions;
import org.keycloak.models.UserModel;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.representations.idm.MembershipType;

/**
 * Binds a SCIM request to an organization. Once bound, resource type providers manage only the resources of that
 * organization and evaluate access with the permissions bound here instead of the realm-wide permissions.
 *
 * <p>The permission on the organization authorizes access to its members, so the membership queries below run without
 * the fine-grained admin permission filters for users.
 */
public final class ScimOrganizationContext {

    private static final String ATTRIBUTE = ScimOrganizationContext.class.getName();

    private final KeycloakSession session;
    private final OrganizationModel organization;
    private final Permissions permissions;
    private final Set<String> resourceTypes;
    private final OrganizationProvider organizations;

    private ScimOrganizationContext(KeycloakSession session, OrganizationModel organization, Permissions permissions, Set<String> resourceTypes) {
        this.session = session;
        this.organization = organization;
        this.permissions = permissions;
        this.resourceTypes = resourceTypes;
        this.organizations = session.getProvider(OrganizationProvider.class);
    }

    /**
     * @param resourceTypes the ids of the resource type providers available for the organization
     */
    public static void bind(KeycloakSession session, OrganizationModel organization, Permissions permissions, Set<String> resourceTypes) {
        session.setAttribute(ATTRIBUTE, new ScimOrganizationContext(session, organization, permissions, resourceTypes));
    }

    /**
     * @return the context of the organization the request is bound to, or {@code null} for a realm-wide request
     */
    public static ScimOrganizationContext get(KeycloakSession session) {
        return session.getAttribute(ATTRIBUTE, ScimOrganizationContext.class);
    }

    /**
     * @return the permissions bound to the organization, or the realm-wide permissions for a realm-wide request
     */
    public static Permissions getPermissions(KeycloakSession session) {
        ScimOrganizationContext context = get(session);
        return context == null ? session.getContext().getPermissions() : context.permissions;
    }

    /**
     * @return whether the resource type provider with the given id is available for the current request
     */
    public static boolean isAvailable(KeycloakSession session, String resourceType) {
        ScimOrganizationContext context = get(session);
        return context == null || context.resourceTypes.contains(resourceType);
    }

    public OrganizationModel getOrganization() {
        return organization;
    }

    public GroupModel getOrganizationGroup() {
        return organizations.getOrganizationGroup(organization);
    }

    public boolean isMember(UserModel user) {
        return AdminPermissionsSchema.runWithoutAuthorization(session, () -> organizations.isMember(organization, user));
    }

    public boolean isMemberOfOtherOrganization(UserModel user) {
        return AdminPermissionsSchema.runWithoutAuthorization(session,
                () -> organizations.getByMember(user).anyMatch(other -> !other.getId().equals(organization.getId())));
    }

    public boolean isManagedMember(UserModel user) {
        return AdminPermissionsSchema.runWithoutAuthorization(session, () -> organizations.isManagedMember(organization, user));
    }

    public void addManagedMember(UserModel user) {
        AdminPermissionsSchema.runWithoutAuthorization(session, () -> organizations.addManagedMember(organization, user));
    }

    /**
     * Removes only the membership. Removing a managed member would delete the user, so the membership becomes
     * unmanaged first.
     */
    public boolean removeMembership(UserModel user) {
        return AdminPermissionsSchema.runWithoutAuthorization(session, () -> {
            if (organizations.isManagedMember(organization, user)) {
                organizations.updateMembershipType(organization, user, MembershipType.UNMANAGED);
            }

            return organizations.removeMember(organization, user);
        });
    }
}
