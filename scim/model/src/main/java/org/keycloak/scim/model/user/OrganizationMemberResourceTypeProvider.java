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
        organization.addMember(session.users().getUserById(session.getContext().getRealm(), created.getId()));
        return created;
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
