package org.keycloak.scim.model.user;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.jpa.entities.UserEntity;
import org.keycloak.models.jpa.entities.UserGroupMembershipEntity;
import org.keycloak.scim.protocol.ForbiddenException;
import org.keycloak.scim.protocol.request.PatchRequest.PatchOperation;
import org.keycloak.scim.resource.ScimOrganizationContext;
import org.keycloak.scim.resource.user.User;

import static org.keycloak.models.jpa.PaginationUtils.paginateQuery;
import static org.keycloak.utils.StreamsUtil.closing;

/**
 * Manages the members of a single organization. Users created through this provider become members of the
 * organization, and users outside the organization are not visible.
 */
public class OrganizationMemberResourceTypeProvider extends UserResourceTypeProvider {

    private final ScimOrganizationContext organization;

    public OrganizationMemberResourceTypeProvider(KeycloakSession session, ScimOrganizationContext organization) {
        super(session);
        this.organization = organization;
    }

    @Override
    public User onCreate(User resource) {
        User created = super.onCreate(resource);
        organization.addManagedMember(session.users().getUserById(session.getContext().getRealm(), created.getId()));
        return created;
    }

    @Override
    public User update(User resource) {
        checkChangeable(getModel(resource.getId()));
        return super.update(resource);
    }

    @Override
    public void patch(User existing, List<PatchOperation> operations) {
        checkChangeable(getModel(existing.getId()));
        super.patch(existing, operations);
    }

    /**
     * Only the organization that manages a user may change it, so that one organization cannot change or deactivate a
     * user that other organizations share. An unmanaged member belongs to no organization and may only be changed while
     * no other organization shares it.
     */
    private void checkChangeable(UserModel user) {
        if (user != null && !organization.isManagedMember(user) && organization.isMemberOfOtherOrganization(user)) {
            throw new ForbiddenException();
        }
    }

    @Override
    protected UserModel getModel(String id) {
        UserModel user = super.getModel(id);
        return user != null && organization.isMember(user) ? user : null;
    }

    @Override
    public boolean onDelete(UserModel user) {
        if (organization.isMemberOfOtherOrganization(user)) {
            return organization.removeMembership(user);
        }

        return super.onDelete(user);
    }

    @Override
    protected Stream<UserModel> getUnfilteredUsers(RealmModel realm, int firstResult, int maxResults) {
        EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<UserEntity> query = cb.createQuery(UserEntity.class);
        Root<UserEntity> root = query.from(UserEntity.class);

        query.where(getMemberPredicates(realm, cb, query, root)).orderBy(cb.asc(root.get("username")));

        return closing(paginateQuery(em.createQuery(query), firstResult, maxResults).getResultStream()
                .map(entity -> session.users().getUserById(realm, entity.getId()))
                .filter(Objects::nonNull));
    }

    @Override
    protected long countUnfilteredUsers(RealmModel realm) {
        EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<UserEntity> root = query.from(UserEntity.class);

        query.select(cb.count(root)).where(getMemberPredicates(realm, cb, query, root));

        return em.createQuery(query).getSingleResult();
    }

    @Override
    protected List<Predicate> getAccessPredicates(CriteriaBuilder cb, CriteriaQuery<?> query, Root<UserEntity> root) {
        Subquery<String> members = query.subquery(String.class);
        Root<UserGroupMembershipEntity> membership = members.from(UserGroupMembershipEntity.class);

        members.select(membership.get("user").get("id"))
                .where(cb.equal(membership.get("groupId"), organization.getOrganizationGroup().getId()));

        return List.of(root.get("id").in(members));
    }

    private Predicate[] getMemberPredicates(RealmModel realm, CriteriaBuilder cb, CriteriaQuery<?> query, Root<UserEntity> root) {
        return Stream.concat(
                Stream.of(cb.equal(root.get("realmId"), realm.getId()), root.get("serviceAccountClientLink").isNull()),
                getAccessPredicates(cb, query, root).stream()).toArray(Predicate[]::new);
    }
}
