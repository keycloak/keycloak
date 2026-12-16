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

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;

import org.keycloak.Config;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider.Outcome;
import org.keycloak.authorization.model.Policy;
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

    // the type of the group policies, which skip their evaluation when the admin is not a member of their groups
    private static final String GROUP_POLICY_TYPE = "group";
    private static final String AGGREGATE_POLICY_TYPE = "aggregate";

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

        for (PartialEvaluationPolicyProvider policyProvider : policyProviders) {
            policyProvider.getPermissions(session, resourceType, groupResourceType, adminUser).forEach(permission -> {
                Set<String> ids = permission.getResourceNames();
                Set<Policy> policies = permission.getAssociatedPolicies();

                for (Policy policy : policies) {
                    Boolean granted = evaluatePolicy(session, authorization, policyProviders, policy, adminUser, false, Set.of());

                    if (granted == null) {
                        continue;
                    }

                    if (granted) {
                        allowedResources.addAll(ids);
                    } else {
                        deniedResources.addAll(ids);
                    }
                }
            });
        }

        if (AdminPermissionsSchema.GROUPS.equals(resourceType)) {
            // when evaluating groups to filter users by membership, the member scope is what protects the members
            boolean memberScope = groupResourceType != null;
            String scope = memberScope ? AdminPermissionsSchema.VIEW_MEMBERS : AdminPermissionsSchema.VIEW;

            // the permissions returned by the policy providers only include those whose policies reference the admin, and
            // their outcome ignores skipped group policies, so all permissions are evaluated again. For instance, a
            // permission whose policy denies another admin grants access to the current admin, and a permission that
            // also requires a group the admin is not a member of denies access
            ExtendChildrenPartialEvaluator.Result inherited = extendChildrenEvaluator.evaluate(session, scope, memberScope,
                    permission -> evaluatePermission(session, authorization, policyProviders, permission, adminUser));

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

    /**
     * Evaluates the given {@code permission} for the {@code adminUser}, consistently with the evaluation of the permissions
     * returned by the policy providers.
     *
     * @return {@code false} if any of its policies denies access, {@code true} if all of them grant access, or {@code null}
     * if any of them can not be decided, as admin permissions are unanimous and such a policy might deny access during
     * direct evaluation
     */
    private Boolean evaluatePermission(KeycloakSession session, AuthorizationProvider authorization, List<PartialEvaluationPolicyProvider> policyProviders, Policy permission, UserModel adminUser) {
        boolean granted = false;
        boolean undecided = false;

        for (Policy policy : permission.getAssociatedPolicies()) {
            Boolean outcome = evaluatePolicy(session, authorization, policyProviders, policy, adminUser, true, new HashSet<>());

            if (Boolean.FALSE.equals(outcome)) {
                return false;
            }

            if (outcome == null) {
                undecided = true;
            } else {
                granted = true;
            }
        }

        return granted && !undecided ? Boolean.TRUE : null;
    }

    /**
     * @param resolveSkippedGroupPolicy {@code true} to resolve a group policy skipped because the {@code adminUser} is not a
     *                                  member of its groups as it is during direct evaluation, where the policy does not match
     *                                  the admin and its logic applies, including within aggregated policies
     * @param visitedAggregates the aggregated policies being evaluated, to stop on cycles
     * @return {@code true} if the {@code policy} grants access to the {@code adminUser}, {@code false} if it denies access,
     * or {@code null} if it can not be partially evaluated or should be skipped
     */
    private Boolean evaluatePolicy(KeycloakSession session, AuthorizationProvider authorization, List<PartialEvaluationPolicyProvider> policyProviders, Policy policy, UserModel adminUser, boolean resolveSkippedGroupPolicy, Set<String> visitedAggregates) {
        if (isInvalid(authorization, policy)) {
            return false;
        }

        if (resolveSkippedGroupPolicy && AGGREGATE_POLICY_TYPE.equals(policy.getType())) {
            // the aggregated policy provider ignores skipped group policies, which only lowers the number of grants, so
            // the aggregate is denied, and granted when its logic is negative, while direct evaluation might deny it
            return switch (evaluateAggregate(session, authorization, policyProviders, policy, adminUser, visitedAggregates)) {
                case GRANT -> true;
                case SKIP -> null;
                default -> false;
            };
        }

        PartialEvaluationPolicyProvider provider = getPartialEvaluationPolicyProvider(policy, policyProviders);

        if (provider == null) {
            return null;
        }

        Outcome granted = provider.evaluateOutcome(session, policy, adminUser);

        if (Outcome.SKIP.equals(granted)) {
            if (!resolveSkippedGroupPolicy || !GROUP_POLICY_TYPE.equals(policy.getType())) {
                return null;
            }
            granted = Outcome.DENY;
        }

        if (Outcome.INVALID.equals(granted) || Outcome.FORCE_DENY.equals(granted)) {
            return false;
        }

        if (Logic.NEGATIVE.equals(policy.getLogic())) {
            granted = granted == Outcome.GRANT ? Outcome.DENY : Outcome.GRANT;
        }

        return Outcome.GRANT.equals(granted);
    }

    /**
     * Evaluates an aggregated policy from the outcome of each of its policies, resolving the skipped group policies as
     * {@link #evaluatePolicy} does. The outcome is only decided if the policies that can not be decided can not change it.
     *
     * @return the outcome after applying the logic of the aggregated policy: {@link Outcome#SKIP} if it can not be decided,
     * or {@link Outcome#INVALID} if any of its policies, at any depth, is invalid, which denies access regardless of the
     * logic of the aggregated policies, as with {@code AggregatePolicyProvider}
     */
    private Outcome evaluateAggregate(KeycloakSession session, AuthorizationProvider authorization, List<PartialEvaluationPolicyProvider> policyProviders, Policy aggregate, UserModel adminUser, Set<String> visitedAggregates) {
        Set<Policy> policies = aggregate.getAssociatedPolicies();

        if (policies.isEmpty() || !visitedAggregates.add(aggregate.getId())) {
            return Outcome.SKIP;
        }

        int grants = 0;
        int undecided = 0;

        try {
            for (Policy policy : policies) {
                if (isInvalid(authorization, policy)) {
                    return Outcome.INVALID;
                }

                Boolean outcome;

                if (AGGREGATE_POLICY_TYPE.equals(policy.getType())) {
                    Outcome nested = evaluateAggregate(session, authorization, policyProviders, policy, adminUser, visitedAggregates);

                    if (Outcome.INVALID.equals(nested)) {
                        return Outcome.INVALID;
                    }

                    outcome = Outcome.SKIP.equals(nested) ? null : Outcome.GRANT.equals(nested);
                } else {
                    outcome = evaluatePolicy(session, authorization, policyProviders, policy, adminUser, true, visitedAggregates);
                }

                if (outcome == null) {
                    undecided++;
                } else if (outcome) {
                    grants++;
                }
            }
        } finally {
            visitedAggregates.remove(aggregate.getId());
        }

        // decided only if the outcome is the same whether all the undecided policies deny or grant access
        boolean granted = decide(aggregate, grants, policies.size());

        if (granted != decide(aggregate, grants + undecided, policies.size())) {
            return Outcome.SKIP;
        }

        if (Logic.NEGATIVE.equals(aggregate.getLogic())) {
            granted = !granted;
        }

        return granted ? Outcome.GRANT : Outcome.DENY;
    }

    private boolean isInvalid(AuthorizationProvider authorization, Policy policy) {
        PolicyProvider provider = authorization.getProvider(policy.getType());
        return provider != null && !provider.isValid(policy, authorization);
    }

    private boolean decide(Policy aggregate, int grants, int total) {
        return switch (aggregate.getDecisionStrategy()) {
            case AFFIRMATIVE -> grants > 0;
            case UNANIMOUS -> grants == total;
            case CONSENSUS -> grants > total - grants;
        };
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

        if (groupType != null) {
            // if the resource type has support for groups, evaluate permissions for the group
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
