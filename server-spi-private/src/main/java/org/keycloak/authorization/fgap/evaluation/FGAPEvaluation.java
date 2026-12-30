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

package org.keycloak.authorization.fgap.evaluation;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.Decision.Effect;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.Resource;
import org.keycloak.authorization.model.Scope;
import org.keycloak.authorization.permission.ResourcePermission;
import org.keycloak.authorization.policy.evaluation.DefaultEvaluation;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.evaluation.EvaluationContext;
import org.keycloak.authorization.policy.evaluation.Realm;
import org.keycloak.authorization.policy.evaluation.Result;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.SCHEMA;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider.isUnmatchedAllowlist;

public final class FGAPEvaluation implements Evaluation {

    private final Evaluation evaluation;
    private final Map<Scope, Set<Resource>> scopesGrantedByResource;

    private final GroupMemberPermissions members;
    private final GroupMemberDecision memberDecision;

    FGAPEvaluation(Evaluation evaluation, Map<Scope, Set<Resource>> scopesGrantedByResource, GroupMemberPermissions members, GroupMemberDecision memberDecision) {
        this.members = members;
        this.memberDecision = memberDecision;
        this.evaluation = evaluation;
        this.scopesGrantedByResource = scopesGrantedByResource;
    }

    /** Returns the permission's recorded member decision before resolving inheritance and other memberships. */
    public GroupMemberDecision getMemberScopeDecision(Policy permission) {
        return members.getDecision(permission);
    }

    @Override
    public boolean isGranted(Policy grantedPolicy, Scope grantedScope) {
        ResourcePermission permission = getPermission();
        String resourceType = permission.getResourceType();

        if (resourceType == null) {
            return false;
        }

        Set<Scope> policyScopes = grantedPolicy.getScopes();

        if (isForResourceType(grantedPolicy, resourceType) && policyScopes.contains(grantedScope)) {
            Set<Resource> grantedResources = scopesGrantedByResource.computeIfAbsent(grantedScope, k -> new HashSet<>());

            grantedResources.addAll(grantedPolicy.getResources());

            if (SCHEMA.isExtendChildren(grantedPolicy) && !grantedPolicy.getResources().contains(permission.getResource())) {
                // permission inherited from an ancestor group, it grants access to the group being evaluated as if it
                // was associated with it so that it takes precedence over permissions for all groups
                grantedResources.add(permission.getResource());
            }

            return true;
        }

        Set<String> aliases = SCHEMA.getScopeAliases(resourceType, grantedScope);

        if (aliases.isEmpty()) {
            return false;
        }

        boolean grantedByResourceGroup = policyScopes.stream().map(Scope::getName).filter(aliases::contains)
                .anyMatch(alias -> members.resolve(alias).decision() == GroupMemberDecision.GRANT);

        if (grantedByResourceGroup) {
            scopesGrantedByResource.computeIfAbsent(grantedScope, k -> new HashSet<>()).addAll(grantedPolicy.getResources());
        }

        return grantedByResourceGroup;
    }

    @Override
    public boolean isDenialApplicable(Result.PolicyResult permission, Scope scope) {
        Policy policy = permission.getPolicy();
        if (!VIEW.equals(scope.getName()) || !USERS_RESOURCE_TYPE.equals(getPermission().getResourceType()) || !USERS_RESOURCE_TYPE.equals(policy.getResourceType())
                || !policy.getResourceNames().equals(Set.of(USERS_RESOURCE_TYPE))) {
            return true;
        }

        // Only view follows the same allowlist rules as user search. Other scopes still require every grant.
        var children = permission.getAssociatedPolicies();
        var cache = ((DefaultEvaluation) evaluation).getDecisionCache();
        return children.isEmpty() || children.size() != policy.getAssociatedPolicies().size()
                || children.stream().anyMatch(child -> child.getEffect() != Effect.DENY || !isUnmatchedAllowlist(child.getPolicy(),
                        selector -> cache.getOrDefault(selector, Map.of()).get(getPermission()) == Effect.DENY));
    }

    @Override
    public boolean isDenied(Policy deniedPolicy, Scope deniedScope) {
        ResourcePermission permission = getPermission();
        String resourceType = permission.getResourceType();

        if (resourceType == null) {
            return false;
        }

        Set<Scope> deniedScopes = deniedPolicy.getScopes();
        boolean isPermissionDeniedForSpecificResource = isForSpecificResource(deniedPolicy);

        if (isPermissionDeniedForSpecificResource && deniedScopes.contains(deniedScope)) {
            // scope denied for a specific resource of the same resource type
            if (resourceType.equals(deniedPolicy.getResourceType())) {
                return true;
            }
        }

        if (isForResourceType(deniedPolicy, resourceType) && deniedScopes.contains(deniedScope)) {
            // checks if the scope was not granted by a permission that maps to all resources
            return !isGranted(permission.getResource(), deniedScope);
        }

        Set<String> aliases = SCHEMA.getScopeAliases(resourceType, deniedScope);

        if (aliases.isEmpty()) {
            return false;
        }

        for (Scope scope : deniedScopes) {
            if (aliases.contains(scope.getName())) {
                var resolution = members.resolve(scope.getName());
                // A direct user grant overrides an all-groups fallback, but never a specific group denial.
                return resolution.decision().blocksOtherGrants()
                        && (resolution.specificDenial() || !isGranted(permission.getResource(), deniedScope));
            }
        }

        return false;
    }

    @Override
    public ResourcePermission getPermission() {
        return evaluation.getPermission();
    }

    @Override
    public EvaluationContext getContext() {
        return evaluation.getContext();
    }

    @Override
    public Policy getPolicy() {
        return evaluation.getPolicy();
    }

    @Override
    public Realm getRealm() {
        return evaluation.getRealm();
    }

    @Override
    public AuthorizationProvider getAuthorizationProvider() {
        return evaluation.getAuthorizationProvider();
    }

    @Override
    public void grant() {
        evaluation.grant();
    }

    @Override
    public void deny() {
        evaluation.deny();
    }

    @Override
    public void denyIfNoEffect() {
        evaluation.denyIfNoEffect();
    }

    @Override
    public Policy getParentPolicy() {
        return evaluation.getParentPolicy();
    }

    @Override
    public Effect getEffect() {
        if (memberDecision == null) {
            return evaluation.getEffect();
        }
        // The permission collector applies the strategy to these effects before resolving membership precedence.
        return switch (memberDecision) {
            case GRANT -> Effect.PERMIT;
            case EXPLICIT_DENY, NO_GRANT -> Effect.DENY;
            case INDETERMINATE -> Effect.INVALID;
        };
    }

    @Override
    public void setEffect(Effect effect) {
        evaluation.setEffect(effect);
    }

    private boolean isForResourceType(Policy policy, String resourceType) {
        return policy.getResourceType().equals(resourceType);
    }

    private boolean isForSpecificResource(Policy policy) {
        return !policy.getResources().contains(getResourceTypeResource(policy, policy.getResourceType()));
    }

    private boolean isGranted(Resource resource, Scope scope) {
        return scopesGrantedByResource.getOrDefault(scope, Set.of()).stream().anyMatch(resource::equals);
    }

    private Resource getResourceTypeResource(Policy policy, String resourceType) {
        return SCHEMA.getResourceTypeResource(getAuthorizationProvider().getKeycloakSession(), policy.getResourceServer(), resourceType);
    }
}
