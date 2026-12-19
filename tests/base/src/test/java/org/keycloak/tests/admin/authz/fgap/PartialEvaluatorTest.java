package org.keycloak.tests.admin.authz.fgap;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationContext;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider.Outcome;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationStorageProvider;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluator;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.jpa.JpaRealmProviderFactory;
import org.keycloak.models.jpa.entities.GroupEntity;
import org.keycloak.models.jpa.entities.UserEntity;
import org.keycloak.representations.idm.authorization.AggregatePolicyRepresentation;
import org.keycloak.representations.idm.authorization.DecisionStrategy;
import org.keycloak.representations.idm.authorization.ResourceType;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest(config = PartialEvaluatorServerConfig.class)
public class PartialEvaluatorTest {

    @InjectRealm
    ManagedRealm realm;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    @ParameterizedTest
    @ValueSource(strings = { AdminRoles.QUERY_GROUPS, AdminRoles.VIEW_EVENTS })
    public void crossRealmQueryWithoutViewAccessDeniesAllGroups(String delegatedRole) {
        realm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        String realmName = realm.getName();
        runOnServer.run(session -> {
            session.getTransactionManager().setRollbackOnly();
            RealmModel target = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(target);
            String groupId = target.createGroup("test-group").getId();
            RealmModel master = target.getMasterAdminClient().getRealm();
            session.getContext().setRealm(master);
            UserModel admin = session.users().addUser(master, "partial-evaluation-query-admin");
            admin.grantRole(target.getMasterAdminClient().getRole(delegatedRole));
            AdminPermissionsSchema.setAdminUser(session, admin);
            session.getContext().setRealm(target);

            KeycloakSession checkedSession = (KeycloakSession) Proxy.newProxyInstance(KeycloakSession.class.getClassLoader(),
                    new Class<?>[] { KeycloakSession.class }, (proxy, method, args) -> {
                        if (args != null && args.length > 0 && args[0] == PolicyProvider.class) {
                            fail("Cross-realm queries must not look up policy providers");
                        }
                        return method.invoke(session, args);
                    });
            EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
            CriteriaBuilder builder = em.getCriteriaBuilder();
            CriteriaQuery<Long> query = builder.createQuery(Long.class);
            Root<GroupEntity> group = query.from(GroupEntity.class);
            List<Predicate> filters = AdminPermissionsSchema.SCHEMA.applyAuthorizationFilters(checkedSession, AdminPermissionsSchema.GROUPS,
                    target, builder, query, group);
            query.select(builder.count(group)).where(builder.equal(group.get("id"), groupId), builder.and(filters.toArray(Predicate[]::new)));
            assertEquals(0L, em.createQuery(query).getSingleResult());
        });
    }

    @Test
    public void memberQueryRequiresEveryMembershipToSurviveTheAllGroupsDenial() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            RealmModel realmModel = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realmModel);
            GroupModel allowedGroup = realmModel.createGroup("allowed-group");
            GroupModel otherGroup = realmModel.createGroup("other-group");
            UserModel allowedMember = session.users().addUser(realmModel, "allowed-member");
            UserModel sharedMember = session.users().addUser(realmModel, "shared-member");
            allowedMember.joinGroup(allowedGroup);
            sharedMember.joinGroup(allowedGroup);
            sharedMember.joinGroup(otherGroup);

            EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
            CriteriaBuilder builder = em.getCriteriaBuilder();
            CriteriaQuery<String> query = builder.createQuery(String.class);
            Root<UserEntity> user = query.from(UserEntity.class);
            var storage = (PartialEvaluationStorageProvider) session.getProvider(UserProvider.class, JpaRealmProviderFactory.PROVIDER_ID);
            PartialEvaluationContext context = new PartialEvaluationContext(session, AdminPermissionsSchema.USERS, Set.of(), Set.of(), storage, builder, query, user);
            context.setAllowedGroups(Set.of(allowedGroup.getId()));
            context.setDeniedGroups(Set.of(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE));

            List<Predicate> predicates = new PartialEvaluator().buildPredicates(context);
            query.select(user.get("id")).where(predicates.toArray(Predicate[]::new));
            assertEquals(List.of(allowedMember.getId()), em.createQuery(query).getResultList());
        });
    }

    @Test
    public void allUsersGrantDoesNotOverrideAnUncoveredMembership() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            RealmModel realmModel = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realmModel);
            GroupModel allowedGroup = realmModel.createGroup("grant-group");
            GroupModel otherGroup = realmModel.createGroup("ungranted-group");
            UserModel allowedMember = session.users().addUser(realmModel, "grant-group-member");
            UserModel sharedMember = session.users().addUser(realmModel, "multi-group-member");
            UserModel userWithoutGroups = session.users().addUser(realmModel, "user-without-groups");
            allowedMember.joinGroup(allowedGroup);
            sharedMember.joinGroup(allowedGroup);
            sharedMember.joinGroup(otherGroup);

            EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
            CriteriaBuilder builder = em.getCriteriaBuilder();
            CriteriaQuery<String> query = builder.createQuery(String.class);
            Root<UserEntity> user = query.from(UserEntity.class);
            var storage = (PartialEvaluationStorageProvider) session.getProvider(UserProvider.class, JpaRealmProviderFactory.PROVIDER_ID);
            // An all-users view grant together with an all-groups member denial and one specific-group grant.
            PartialEvaluationContext context = new PartialEvaluationContext(session, AdminPermissionsSchema.USERS, Set.of(AdminPermissionsSchema.USERS_RESOURCE_TYPE), Set.of(), storage, builder, query, user);
            context.setAllowedGroups(Set.of(allowedGroup.getId()));
            context.setDeniedGroups(Set.of(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE));

            List<Predicate> predicates = new PartialEvaluator().buildPredicates(context);
            query.select(user.get("id")).where(predicates.toArray(Predicate[]::new));
            Set<String> visible = Set.copyOf(em.createQuery(query).getResultList());
            // The member of only the granted group stays visible, but the all-groups denial hides the member of a
            // non-granted group even though the all-users grant and the specific-group grant both apply to them.
            assertTrue(visible.contains(allowedMember.getId()), "granted-group member visible");
            assertFalse(visible.contains(sharedMember.getId()), "multi-group member hidden despite the all-users grant");
            assertTrue(visible.contains(userWithoutGroups.getId()), "user without groups visible through the all-users grant");
        });
    }

    @Test
    public void emptyUnanimousAggregateCannotGrantAMemberScope() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            RealmModel realmModel = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realmModel);
            UserModel subject = session.users().addUser(realmModel, "aggregate-subject");
            AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);
            var stores = authorization.getStoreFactory();
            ResourceServer server = stores.getResourceServerStore().create(session.clients().addClient(realmModel, "aggregate-server"));
            AggregatePolicyRepresentation representation = new AggregatePolicyRepresentation();
            representation.setName("Empty unanimous aggregate");
            representation.setDecisionStrategy(DecisionStrategy.UNANIMOUS);
            Policy aggregate = stores.getPolicyStore().create(server, representation);

            var provider = (PartialEvaluationPolicyProvider) authorization.getProvider(aggregate.getType());
            assertNotEquals(Outcome.GRANT, provider.evaluateMemberOutcome(session, aggregate, subject));
        });
    }

    @Test
    public void deniedResourcesUseBindParametersForOrdinaryCollections() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            String sql = executeQuery(session, realmName, Set.of("allowed"), Set.of("denied"));
            assertEquals(2, countParameters(sql));
        });
    }

    @Test
    public void deniedResourcesDoNotUseBindParametersForOversizedCollections() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            // threshold is 5, so 10 denied IDs triggers literals
            String sql = executeQuery(session, realmName, Set.of("allowed"), createIds());
            // only the 1 allowed ID should be a bind parameter
            assertEquals(1, countParameters(sql));
        });
    }

    @Test
    public void allowedResourcesUseBindParametersForOrdinaryCollections() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            String sql = executeQuery(session, realmName, Set.of("allowed"), Set.of());
            assertEquals(1, countParameters(sql));
        });
    }

    @Test
    public void allowedResourcesDoNotUseBindParametersForOversizedCollections() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            // threshold is 5, so 10 allowed IDs triggers literals
            String sql = executeQuery(session, realmName, createIds(), Set.of());
            assertEquals(0, countParameters(sql));
        });
    }

    @Test
    public void parameterCountResetsWhenContextIsReusedForAnotherQuery() {
        String realmName = realm.getName();
        runOnServer.run((RunOnServer) session -> {
            Set<String> allowedIds = Set.of("allowed-1", "allowed-2", "allowed-3");
            List<String> sql = executeQueries(session, realmName, allowedIds, Set.of(), 2);

            int firstQueryParameterCount = countParameters(sql.get(0));
            assertTrue(firstQueryParameterCount > 0);
            assertEquals(firstQueryParameterCount, countParameters(sql.get(1)));
        });
    }

    private static String executeQuery(org.keycloak.models.KeycloakSession keycloakSession, String realmName, Set<String> allowedIds, Set<String> deniedIds) {
        return executeQueries(keycloakSession, realmName, allowedIds, deniedIds, 1).get(0);
    }

    private static List<String> executeQueries(org.keycloak.models.KeycloakSession keycloakSession, String realmName, Set<String> allowedIds, Set<String> deniedIds, int queryCount) {
        RealmModel realmModel = keycloakSession.realms().getRealmByName(realmName);
        keycloakSession.getContext().setRealm(realmModel);
        EntityManager em = keycloakSession.getProvider(JpaConnectionProvider.class).getEntityManager();
        SessionFactory sf = em.getEntityManagerFactory().unwrap(SessionFactory.class);
        AtomicReference<String> lastSql = new AtomicReference<>();
        List<String> statements = new ArrayList<>();

        try (Session hibernateSession = sf.withOptions()
                .statementInspector((UnaryOperator<String>) sql -> {
                    if (sql.startsWith("select")) {
                        lastSql.set(sql);
                    }
                    return sql;
                })
                .openSession()) {

            CriteriaBuilder builder = hibernateSession.getCriteriaBuilder();
            ResourceType resourceType = AdminPermissionsSchema.GROUPS;
            PartialEvaluationContext context = null;

            for (int i = 0; i < queryCount; i++) {
                CriteriaQuery<GroupEntity> query = builder.createQuery(GroupEntity.class);
                Root<GroupEntity> root = query.from(GroupEntity.class);

                if (context == null) {
                    context = new PartialEvaluationContext(keycloakSession, resourceType, allowedIds, deniedIds, null, builder, query, root);
                } else {
                    context.setCriteriaBuilder(builder);
                    context.setCriteriaQuery(query);
                    context.setPath(root);
                }

                List<Predicate> predicates = new PartialEvaluator().buildPredicates(context);

                query.select(root).where(predicates.toArray(Predicate[]::new));
                hibernateSession.createQuery(query).getResultList();
                statements.add(lastSql.getAndSet(null));
            }

            return statements;
        }
    }

    private static Set<String> createIds() {
        Set<String> ids = new LinkedHashSet<>();
        ids.add("group-'quoted");
        for (int i = 1; i < 10; i++) {
            ids.add("group-" + i);
        }
        return ids;
    }

    private static int countParameters(String sql) {
        return (int) sql.chars().filter(c -> c == '?').count();
    }
}
