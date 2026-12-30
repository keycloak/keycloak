/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;

import org.keycloak.Config;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.Decision;
import org.keycloak.authorization.Decision.Effect;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.GroupMemberDecision;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider.Outcome;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.permission.ResourcePermission;
import org.keycloak.authorization.policy.evaluation.DefaultEvaluation;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.evaluation.EvaluationContext;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.common.Profile;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ResourceType;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.isSkipEvaluation;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.runWithoutAuthorization;

public final class PartialEvaluator {

    private static final String NO_ID = "none";
    private static final String ID_FIELD = "id";
    private static final String PARTIAL_EVALUATION_CONTEXT_CACHE = "kc.authz.fgap.partial.evaluation.cache";

    private static final String AGGREGATE_POLICY_TYPE = "aggregate";

    // The effect of a context condition is read back from the evaluation itself, so the decision sink is a no-op.
    private static final Decision<Evaluation> NO_OP_DECISION = evaluation -> {};

    private final ExtendChildrenPartialEvaluator extendChildrenEvaluator = new ExtendChildrenPartialEvaluator();

    private enum QueryAccess {
        UNFILTERED, DENIED, EVALUATE_POLICIES
    }

    /**
     * @param adminUser the admin bound to the current management request, or {@code null} if none, in which case no filtering is applied
     */
    public List<Predicate> getPredicates(KeycloakSession session, UserModel adminUser, ResourceType resourceType, PartialEvaluationStorageProvider storage, RealmModel realm, CriteriaBuilder builder, CriteriaQuery<?> queryBuilder, Path<?> path) {
        if (Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ)) {
            // feature not enabled, if a storage evaluator is provided try to resolve any filter from there
            return storage == null ? List.of() : storage.getFilters(new PartialEvaluationContext(session, storage, builder, queryBuilder, path));
        }

        if (adminUser == null || isSkipEvaluation(session)) {
            return List.of();
        }

        // Resolving the admin's roles and policies can itself query groups, for example through LDAP.
        // Those internal lookups must not be filtered by the permissions being evaluated.
        return runWithoutAuthorization(session, () -> switch (getQueryAccess(session, adminUser, resourceType)) {
            case UNFILTERED -> List.of();
            case DENIED -> List.of(builder.disjunction());
            case EVALUATE_POLICIES -> buildPredicates(runEvaluation(session, adminUser, resourceType, null, storage, builder, queryBuilder, path));
        });
    }

    public boolean isActive(KeycloakSession session, UserModel adminUser, ResourceType resourceType) {
        if (adminUser == null || isSkipEvaluation(session)) {
            return false;
        }

        return runWithoutAuthorization(session, () -> getQueryAccess(session, adminUser, resourceType) != QueryAccess.UNFILTERED);
    }

    private PartialEvaluationContext runEvaluation(KeycloakSession session, UserModel adminUser, ResourceType resourceType, ResourceType groupResourceType, PartialEvaluationStorageProvider storage, CriteriaBuilder builder, CriteriaQuery<?> queryBuilder, Path<?> path) {
        Map<String, Map<String, PartialEvaluationContext>> cache = session.getAttributeOrDefault(PARTIAL_EVALUATION_CONTEXT_CACHE, Map.of());

        // the same resource type is evaluated differently when evaluating it as the group of another resource type
        // (e.g.: groups filtering users by membership), so both evaluations are cached separately
        String cacheKey = groupResourceType == null ? resourceType.getType() : resourceType.getType() + ":group";

        if (cache.getOrDefault(adminUser.getId(), Map.of()).containsKey(cacheKey)) {
            PartialEvaluationContext evaluationContext = cache.get(adminUser.getId()).get(cacheKey);
            evaluationContext.setStorage(storage);
            evaluationContext.setCriteriaBuilder(builder);
            evaluationContext.setCriteriaQuery(queryBuilder);
            evaluationContext.setPath(path);
            return evaluationContext;
        }

        Set<String> allowedResources = new HashSet<>();
        Set<String> deniedResources = new HashSet<>();
        List<PartialEvaluationPolicyProvider> policyProviders = getPartialEvaluationPolicyProviders(session);
        AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);

        // A direct user restriction can suppress membership grants even if its policy names a different admin.
        boolean usersType = AdminPermissionsSchema.USERS.equals(resourceType);
        Map<String, Outcome> decisions = new HashMap<>();
        Stream<Policy> permissions = usersType
                ? permissionsForScope(authorization, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW)
                : policyProviders.stream().flatMap(provider -> provider.getPermissions(session, resourceType, groupResourceType, adminUser));
        permissions.forEach(permission -> {
            Set<String> ids = permission.getResourceNames();

            if (usersType) {
                Boolean granted = evaluatePermission(authorization, permission, adminUser, true, decisions);
                if (Boolean.TRUE.equals(granted)) {
                    allowedResources.addAll(ids);
                } else if (!ids.equals(Set.of(resourceType.getType())) || !isUnmatchedUserAllowlist(authorization, permission, adminUser, decisions)) {
                    // A failed or undecidable direct permission must also restrict independent membership grants.
                    deniedResources.addAll(ids);
                }
            } else {
                evaluatePermission(session, authorization, adminUser, permission, policyProviders, ids, allowedResources, deniedResources);
            }
        });

        if (AdminPermissionsSchema.GROUPS.equals(resourceType)) {
            // the permissions returned by the policy providers only include those whose policies reference the admin, and
            // their outcome ignores skipped group policies, so all permissions are evaluated again. For instance, a
            // permission whose policy denies another admin grants access to the current admin, and a permission that
            // also requires a group the admin is not a member of denies access
            ExtendChildrenPartialEvaluator.Result inherited = extendChildrenEvaluator.evaluateGroupView(session,
                    permission -> evaluatePermission(authorization, permission, adminUser, false, decisions));

            allowedResources.addAll(inherited.allowed());
            deniedResources.addAll(inherited.denied());
        }

        allowedResources.removeAll(deniedResources);

        PartialEvaluationContext context = createEvaluationContext(session, resourceType, allowedResources, deniedResources, storage, builder, queryBuilder, path, adminUser);

        if (cache.isEmpty()) {
            cache = new HashMap<>();
        }

        cache.computeIfAbsent(adminUser.getId(), s -> new HashMap<>()).computeIfAbsent(cacheKey, s -> context);

        if (session.getAttribute(PARTIAL_EVALUATION_CONTEXT_CACHE) == null) {
            session.setAttribute(PARTIAL_EVALUATION_CONTEXT_CACHE, cache);
        }

        return cache.get(adminUser.getId()).get(cacheKey);
    }

    private boolean isUnmatchedUserAllowlist(AuthorizationProvider authorization, Policy permission, UserModel admin, Map<String, Outcome> decisions) {
        Set<Policy> policies = permission.getAssociatedPolicies();
        return !policies.isEmpty() && policies.stream().allMatch(policy ->
                PartialEvaluationPolicyProvider.isUnmatchedAllowlist(policy, selector ->
                        evaluatePolicy(authorization, selector, admin, true, decisions) == Outcome.DENY));
    }

    /**
     * Admin permissions are unanimous. A known failure decides the permission even if another condition
     * needs the target resource. An undecided permission cannot grant access.
     */
    private Boolean evaluatePermission(AuthorizationProvider authorization, Policy permission, UserModel admin,
            boolean evaluateConditions, Map<String, Outcome> decisions) {
        Set<Policy> policies = permission.getAssociatedPolicies();
        boolean undecided = policies.isEmpty();

        for (Policy policy : policies) {
            switch (evaluatePolicy(authorization, policy, admin, evaluateConditions, decisions)) {
                case GRANT -> {}
                case SKIP -> undecided = true;
                default -> {
                    return false;
                }
            }
        }
        return undecided ? null : Boolean.TRUE;
    }

    /** Cache each result, including its logic, for one admin, request and resource type. */
    private static Outcome evaluatePolicy(AuthorizationProvider authorization, Policy policy, UserModel admin,
            boolean evaluateConditions, Map<String, Outcome> decisions) {
        Outcome cached = decisions.get(policy.getId());
        if (cached != null) {
            return cached;
        }

        PolicyProvider runtime = authorization.getProvider(policy.getType());
        if (runtime == null || !runtime.isValid(policy, authorization)) {
            return Outcome.INVALID;
        }

        Outcome outcome;
        if (AGGREGATE_POLICY_TYPE.equals(policy.getType())) {
            // A recursive reference to an aggregate still being evaluated is invalid.
            decisions.put(policy.getId(), Outcome.INVALID);
            outcome = evaluateAggregate(authorization, policy, admin, evaluateConditions, decisions);
        } else if (runtime instanceof PartialEvaluationPolicyProvider provider) {
            outcome = provider.evaluateOutcome(authorization.getKeycloakSession(), policy, admin);
        } else {
            if (!evaluateConditions || !runtime.supportsResourceIndependentEvaluation()) {
                return Outcome.SKIP;
            }
            // The runtime has already applied the condition's logic.
            outcome = switch (evaluateResourceIndependentPolicy(authorization, runtime, policy)) {
                case PERMIT -> Outcome.GRANT;
                case DENY -> Outcome.DENY;
                case INVALID -> Outcome.INVALID;
            };
            decisions.put(policy.getId(), outcome);
            return outcome;
        }

        if (policy.getLogic() == Logic.NEGATIVE) {
            outcome = switch (outcome) {
                case GRANT -> Outcome.DENY;
                case DENY, EXPLICIT_DENY -> Outcome.GRANT;
                default -> outcome;
            };
        }
        decisions.put(policy.getId(), outcome);
        return outcome;
    }

    /** Evaluate an aggregate before its own logic, using only policies supported for general resource queries. */
    public static Outcome evaluateAggregate(AuthorizationProvider authorization, Policy aggregate, UserModel admin) {
        return evaluateAggregate(authorization, aggregate, admin, false, new HashMap<>());
    }

    /** Resolve an aggregate only if the unknown children cannot change its decision. */
    private static Outcome evaluateAggregate(AuthorizationProvider authorization, Policy aggregate, UserModel admin,
            boolean evaluateConditions, Map<String, Outcome> decisions) {
        Set<Policy> policies = aggregate.getAssociatedPolicies();
        if (policies.isEmpty()) {
            return Outcome.INVALID;
        }

        int grants = 0;
        int undecided = 0;
        for (Policy policy : policies) {
            switch (evaluatePolicy(authorization, policy, admin, evaluateConditions, decisions)) {
                case GRANT -> grants++;
                case SKIP -> undecided++;
                case INVALID, FORCE_DENY -> {
                    return Outcome.INVALID;
                }
                case DENY, EXPLICIT_DENY -> {}
            }
        }

        boolean granted = decide(aggregate, grants, policies.size());
        if (granted != decide(aggregate, grants + undecided, policies.size())) {
            return Outcome.SKIP;
        }
        return granted ? Outcome.GRANT : Outcome.DENY;
    }

    private static boolean decide(Policy aggregate, int grants, int total) {
        return switch (aggregate.getDecisionStrategy()) {
            case AFFIRMATIVE -> grants > 0;
            case UNANIMOUS -> grants == total;
            case CONSENSUS -> grants > total - grants;
        };
    }

    /**
     * Evaluate a non-Users permission with the original per-policy model: each policy result
     * updates the shared allowed/denied sets independently. This is correct because
     * {@code getPermissions} pre-filters to permissions that reference the current admin.
     */
    private void evaluatePermission(KeycloakSession session, AuthorizationProvider authorization, UserModel adminUser,
            Policy permission, List<PartialEvaluationPolicyProvider> policyProviders,
            Set<String> ids, Set<String> allowedResources, Set<String> deniedResources) {
        for (Policy policy : permission.getAssociatedPolicies()) {
            PolicyProvider runtimeProvider = authorization.getProvider(policy.getType());

            if (runtimeProvider != null && !runtimeProvider.isValid(policy, authorization)) {
                deniedResources.addAll(ids);
                continue;
            }

            PartialEvaluationPolicyProvider provider = getPartialEvaluationPolicyProvider(policy, policyProviders);

            if (provider == null) {
                continue;
            }

            Outcome granted = provider.evaluateOutcome(session, policy, adminUser);

            if (Outcome.SKIP.equals(granted)) {
                continue;
            }

            if (Outcome.INVALID.equals(granted) || Outcome.FORCE_DENY.equals(granted)) {
                deniedResources.addAll(ids);
                continue;
            }

            if (Logic.NEGATIVE.equals(policy.getLogic())) {
                granted = granted == Outcome.GRANT ? Outcome.DENY : Outcome.GRANT;
            }

            if (Outcome.GRANT.equals(granted)) {
                allowedResources.addAll(ids);
            } else {
                deniedResources.addAll(ids);
            }
        }
    }

    public List<Predicate> buildPredicates(PartialEvaluationContext context) {
        List<Predicate> storageFilters = getStorageFilters(context);
        CriteriaBuilder builder = context.getCriteriaBuilder();
        Path<?> path = context.getPath();

        if (isDenied(storageFilters, context)) {
            // do not return any result because there is no filter from the evaluator, and access is denied for the resource type
            return List.of(builder.equal(path.get(ID_FIELD), NO_ID));
        }

        Set<String> deniedIds = context.getDeniedResources();
        ResourceType resourceType = context.getResourceType();

        if (deniedIds.contains(resourceType.getType())) {
            // do not filter by id if access is granted to the resource type
            deniedIds = Set.of();
        }

        List<Predicate> predicates = new ArrayList<>();

        if (!deniedIds.isEmpty()) {
            // add filters to remove denied resources from the result set
            predicates.add(builder.not(context.inPredicate(path.get(ID_FIELD), deniedIds)));
        }

        List<Predicate> storageNegateFilters = getStorageNegateFilters(context);

        // add filters from the storage that deny access to resources
        predicates.addAll(storageNegateFilters);

        Set<String> allowedResourceIds = context.getAllowedResources();

        if (allowedResourceIds.contains(resourceType.getType())) {
            // do not filter by id if access is granted to the resource type
            allowedResourceIds = Set.of();
        }

        if (allowedResourceIds.isEmpty()) {
            // no resources granted, return any predicates created until now
            predicates.addAll(storageFilters);
            return predicates;
        }

        if (storageFilters.isEmpty()) {
            // no filter from the evaluator, filter based on the resources that were granted
            predicates.add(builder.and(context.inPredicate(path.get(ID_FIELD), allowedResourceIds)));
        } else {
            // there are filters from the evaluator, the resources granted will be a returned using a or condition
            List<Predicate> orPredicates = new ArrayList<>(storageFilters);
            orPredicates.add(context.inPredicate(path.get(ID_FIELD), allowedResourceIds));
            predicates.add(builder.or(orPredicates.toArray(new Predicate[0])));
        }

        return predicates;
    }

    private PartialEvaluationContext createEvaluationContext(KeycloakSession session, ResourceType resourceType, Set<String> allowedResources, Set<String> deniedResources, PartialEvaluationStorageProvider storage, CriteriaBuilder builder, CriteriaQuery<?> queryBuilder, Path<?> path, UserModel adminUser) {
        PartialEvaluationContext context = new PartialEvaluationContext(session, resourceType, allowedResources, deniedResources, storage, builder, queryBuilder, path);
        String groupType = resourceType.getGroupType();

        if (AdminPermissionsSchema.GROUPS_RESOURCE_TYPE.equals(groupType)) {
            evaluateMemberPermissions(session, adminUser, context);
        } else if (groupType != null) {
            ResourceType groupResourceType = AdminPermissionsSchema.SCHEMA.getResourceTypes().get(groupType);

            if (groupResourceType == null) {
                return context;
            }

            PartialEvaluationContext evaluateGroups = runEvaluation(session, adminUser, groupResourceType, groupResourceType, storage, builder, queryBuilder, path);
            context.setAllowedGroups(evaluateGroups.getAllowedResources());
            context.setDeniedGroups(evaluateGroups.getDeniedResources());
        }

        return context;
    }

    private void evaluateMemberPermissions(KeycloakSession session, UserModel admin, PartialEvaluationContext context) {
        AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);
        // votes from all permissions on a group, applied to the direct members of that group
        Map<String, GroupMemberDecision> direct = new HashMap<>();
        // votes from the extending permissions on a group, applied to the members of its descendant groups
        Map<String, GroupMemberDecision> extend = new HashMap<>();
        Map<String, GroupMemberDecision> policyDecisions = new HashMap<>();
        permissionsForScope(authorization, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW_MEMBERS).forEach(permission -> {
            Set<Policy> policies = permission.getAssociatedPolicies();
            GroupMemberDecision decision = policies.isEmpty() ? GroupMemberDecision.NO_GRANT : GroupMemberDecision.GRANT;
            for (Policy policy : policies) {
                decision = decision.and(policyDecisions.computeIfAbsent(policy.getId(),
                        id -> evaluateMemberPolicy(session, authorization, admin, policy)));
            }
            boolean extendChildren = AdminPermissionsSchema.SCHEMA.isExtendChildren(permission);
            // The policies within this permission already combined with AND above; separate permissions on the same
            // group merge with denial-then-grant-then-miss precedence.
            for (String group : permission.getResourceNames()) {
                direct.merge(group, decision, GroupMemberDecision::merge);
                if (extendChildren) {
                    extend.merge(group, decision, GroupMemberDecision::merge);
                }
            }
        });
        extendChildrenEvaluator.resolveMemberPermissions(session, context, direct, extend);
    }

    private Stream<Policy> permissionsForScope(AuthorizationProvider authorization, String resourceType, String scopeName) {
        var stores = authorization.getStoreFactory();
        var server = stores.getResourceServerStore().findByClient(authorization.getRealm().getAdminPermissionsClient());
        var scope = stores.getScopeStore().findByName(server, scopeName);
        if (scope == null) {
            return Stream.empty();
        }
        return stores.getPolicyStore().findByScopes(server, List.of(scope)).stream()
                .filter(permission -> resourceType.equals(permission.getResourceType()));
    }

    private GroupMemberDecision evaluateMemberPolicy(KeycloakSession session, AuthorizationProvider authorization, UserModel admin, Policy policy) {
        PolicyProvider provider = authorization.getProvider(policy.getType());
        if (provider == null || !provider.isValid(policy, authorization)) {
            return GroupMemberDecision.INDETERMINATE;
        }
        if (!(provider instanceof PartialEvaluationPolicyProvider partial)) {
            return switch (evaluateResourceIndependentPolicy(authorization, provider, policy)) {
                case PERMIT -> GroupMemberDecision.GRANT;
                case DENY -> GroupMemberDecision.EXPLICIT_DENY;
                case INVALID -> GroupMemberDecision.INDETERMINATE;
            };
        }
        Outcome outcome = partial.evaluateMemberOutcome(session, policy, admin);
        return GroupMemberDecision.ofMemberOutcome(outcome, policy.getLogic() == Logic.NEGATIVE, AGGREGATE_POLICY_TYPE.equals(policy.getType()));
    }

    /**
     * Returns the policy's effect for the bound admin request, including policy logic. If the policy needs a
     * target or the request context is unavailable, the caller must treat the result as undecidable.
     */
    public static Effect evaluateResourceIndependentPolicy(AuthorizationProvider authorization, PolicyProvider provider, Policy policy) {
        EvaluationContext context = AdminPermissionsSchema.getAdminEvaluationContext(authorization.getKeycloakSession());
        if (context == null || !provider.supportsResourceIndependentEvaluation()) {
            return Effect.INVALID;
        }
        ResourcePermission permission = new ResourcePermission(null, List.of(), policy.getResourceServer());
        DefaultEvaluation evaluation = new DefaultEvaluation(permission, context, null, policy, NO_OP_DECISION, authorization, new HashMap<>());
        provider.evaluate(evaluation);
        evaluation.denyIfNoEffect();
        return evaluation.getEffect();
    }

    private List<Predicate> getStorageFilters(PartialEvaluationContext context) {
        PartialEvaluationStorageProvider storage = context.getStorage();
        return storage == null ? List.of() : storage.getFilters(context);
    }

    private List<Predicate> getStorageNegateFilters(PartialEvaluationContext context) {
        PartialEvaluationStorageProvider storage = context.getStorage();
        return storage == null ? List.of() : storage.getNegateFilters(context);
    }

    private boolean isDenied(List<Predicate> storageFilters, PartialEvaluationContext context) {
        return context.getAllowedResources().isEmpty() && storageFilters.isEmpty();
    }

    private List<PartialEvaluationPolicyProvider> getPartialEvaluationPolicyProviders(KeycloakSession session) {
        return session.getAllProviders(PolicyProvider.class).stream()
                .filter(provider -> provider instanceof PartialEvaluationPolicyProvider)
                .map(PartialEvaluationPolicyProvider.class::cast)
                .toList();
    }

    private PartialEvaluationPolicyProvider getPartialEvaluationPolicyProvider(Policy policy, List<PartialEvaluationPolicyProvider> policyProviders) {
        return policyProviders.stream()
                .filter((p) -> p.supports(policy))
                .findAny()
                .orElse(null);
    }

    private QueryAccess getQueryAccess(KeycloakSession session, UserModel user, ResourceType resourceType) {
        RealmModel realm = session.getContext().getRealm();
        boolean sameRealm = AdminPermissionsSchema.isAdminSameRealm(session, realm);
        ClientModel client = !sameRealm || realm.getName().equals(Config.getAdminRealm())
                ? realm.getMasterAdminClient() : realm.getClientByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID);
        if (client == null) {
            return sameRealm ? QueryAccess.UNFILTERED : QueryAccess.DENIED;
        }

        String[] viewRoles = switch (resourceType.getType()) {
            case AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.GROUPS_RESOURCE_TYPE -> new String[] { AdminRoles.VIEW_USERS, AdminRoles.MANAGE_USERS };
            case AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE -> new String[] { AdminRoles.VIEW_CLIENTS, AdminRoles.MANAGE_CLIENTS };
            case AdminPermissionsSchema.ORGANIZATIONS_RESOURCE_TYPE -> sameRealm
                    ? new String[] { AdminRoles.VIEW_ORGANIZATIONS, AdminRoles.MANAGE_ORGANIZATIONS }
                    : new String[] { AdminRoles.VIEW_ORGANIZATIONS, AdminRoles.MANAGE_ORGANIZATIONS, AdminRoles.MANAGE_REALM };
            default -> null;
        };
        if (viewRoles != null) {
            boolean canView = sameRealm ? hasOneRole(user, client, viewRoles) : session.getContext().getPermissions().hasOneAdminRole(realm, viewRoles);
            if (canView || (sameRealm && !hasOneRole(user, client, AdminRoles.QUERY_CLIENTS, AdminRoles.QUERY_GROUPS, AdminRoles.QUERY_USERS, AdminRoles.QUERY_ORGANIZATIONS))) {
                return QueryAccess.UNFILTERED;
            }
        }
        // Fine-grained permissions only apply to admins authenticated in the managed realm.
        return sameRealm ? QueryAccess.EVALUATE_POLICIES : QueryAccess.DENIED;
    }

    private boolean hasOneRole(UserModel user, ClientModel client, String... roleNames) {
        for (String roleName : roleNames) {
            RoleModel role = client.getRole(roleName);
            if (role != null && user.hasRole(role)) {
                return true;
            }
        }

        return false;
    }
}
