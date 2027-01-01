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

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationContext;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluator;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.jpa.entities.GroupEntity;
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
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @ParameterizedTest
    @ValueSource(strings = { AdminRoles.QUERY_USERS, AdminRoles.QUERY_CLIENTS })
    public void crossRealmQueryWithoutMasterAdminClientFailsClosed(String delegatedRole) {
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

            RealmModel unresolvedTarget = (RealmModel) Proxy.newProxyInstance(RealmModel.class.getClassLoader(),
                    new Class<?>[] { RealmModel.class }, (proxy, method, args) -> method.getName().equals("getMasterAdminClient")
                            ? null : method.invoke(target, args));
            KeycloakContext context = (KeycloakContext) Proxy.newProxyInstance(KeycloakContext.class.getClassLoader(),
                    new Class<?>[] { KeycloakContext.class }, (proxy, method, args) -> method.getName().equals("getRealm")
                            ? unresolvedTarget : method.invoke(session.getContext(), args));
            KeycloakSession unresolvedSession = (KeycloakSession) Proxy.newProxyInstance(KeycloakSession.class.getClassLoader(),
                    new Class<?>[] { KeycloakSession.class }, (proxy, method, args) -> method.getName().equals("getContext")
                            ? context : method.invoke(session, args));
            assertNull(unresolvedSession.getContext().getRealm().getMasterAdminClient());

            EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
            CriteriaBuilder builder = em.getCriteriaBuilder();
            CriteriaQuery<Long> query = builder.createQuery(Long.class);
            Root<GroupEntity> group = query.from(GroupEntity.class);
            ResourceType resourceType = AdminRoles.QUERY_USERS.equals(delegatedRole)
                    ? AdminPermissionsSchema.USERS : AdminPermissionsSchema.CLIENTS;
            List<Predicate> filters = AdminPermissionsSchema.SCHEMA.applyAuthorizationFilters(unresolvedSession, resourceType,
                    target, builder, query, group);
            assertFalse(filters.isEmpty());
            query.select(builder.count(group)).where(builder.equal(group.get("id"), groupId), builder.and(filters.toArray(Predicate[]::new)));
            assertEquals(0L, em.createQuery(query).getSingleResult());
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
