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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.keycloak.authorization.Decision.Effect;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.provider.PolicyProvider;

import static org.keycloak.authorization.fgap.evaluation.GroupMemberDecision.EXPLICIT_DENY;
import static org.keycloak.authorization.fgap.evaluation.GroupMemberDecision.GRANT;
import static org.keycloak.authorization.fgap.evaluation.GroupMemberDecision.NO_GRANT;

/** Per-request votes for user operations inherited from membership in a group. */
final class GroupMemberPermissions {
    private final List<List<String>> memberships = new ArrayList<>();
    private final Map<String, Map<String, GroupMemberDecision>> votesByPermission = new HashMap<>();
    // Permission IDs indexed by scope and group. Descendants inherit only the extending permissions.
    private final Map<String, Map<String, Set<String>>> directScopes = new HashMap<>();
    private final Map<String, Map<String, Set<String>>> extendScopes = new HashMap<>();
    private final Map<String, Resolution> resolved = new HashMap<>();

    record Resolution(GroupMemberDecision decision, boolean specificDenial) {}

    void addMembership(List<String> path) {
        memberships.add(path);
    }

    GroupMemberDecision onDecision(Evaluation evaluation) {
        Policy permission = evaluation.getParentPolicy();
        if (permission == null || permission.equals(evaluation.getPolicy())
                || !AdminPermissionsSchema.USERS_RESOURCE_TYPE.equals(evaluation.getPermission().getResourceType())
                || !AdminPermissionsSchema.GROUPS_RESOURCE_TYPE.equals(permission.getResourceType())) {
            return null;
        }
        Policy policy = evaluation.getPolicy();
        GroupMemberDecision vote = vote(evaluation, policy);
        // A provider can report several effects. As in Result.PolicyResult, its last effect is the decision.
        register(permission).put(policy.getId(), vote);
        return vote;
    }

    private GroupMemberDecision vote(Evaluation evaluation, Policy policy) {
        PolicyProvider provider = evaluation.getAuthorizationProvider().getProvider(policy.getType());

        if (provider instanceof PartialEvaluationPolicyProvider partial) {
            return partial.getMemberDecision(evaluation);
        }

        Effect effect = evaluation.getEffect();
        if (effect == Effect.DENY && provider != null) {
            // A context condition (time, client, script, regex) gates the whole permission rather than selecting an
            // admin, so its denial hides members outright instead of merely failing to grant.
            return EXPLICIT_DENY;
        }

        return GroupMemberDecision.of(evaluation.getPermission(), policy, effect);
    }

    Map<String, GroupMemberDecision> register(Policy permission) {
        return votesByPermission.computeIfAbsent(permission.getId(), id -> {
            boolean extend = AdminPermissionsSchema.SCHEMA.isExtendChildren(permission);
            for (var scope : permission.getScopes()) {
                var direct = directScopes.computeIfAbsent(scope.getName(), ignored -> new HashMap<>());
                var extendGroups = extend ? extendScopes.computeIfAbsent(scope.getName(), ignored -> new HashMap<>()) : null;
                permission.getResources().forEach(group -> {
                    direct.computeIfAbsent(group.getName(), ignored -> new HashSet<>()).add(id);
                    if (extendGroups != null) {
                        extendGroups.computeIfAbsent(group.getName(), ignored -> new HashSet<>()).add(id);
                    }
                });
            }
            return new HashMap<>();
        });
    }

    GroupMemberDecision getDecision(Policy permission) {
        return getDecision(permission.getId());
    }

    private GroupMemberDecision getDecision(String permissionId) {
        Map<String, GroupMemberDecision> votes = votesByPermission.get(permissionId);
        return votes == null ? null : votes.values().stream().reduce(GroupMemberDecision::and).orElse(NO_GRANT);
    }

    Resolution resolve(String scope) {
        return resolved.computeIfAbsent(scope, this::resolveMemberships);
    }

    /** Collapses the per-permission votes on each group into a single decision using denial-then-grant-then-miss precedence. */
    private Map<String, GroupMemberDecision> collapse(Map<String, Set<String>> perGroup) {
        Map<String, GroupMemberDecision> result = new HashMap<>();
        perGroup.forEach((group, ids) -> ids.forEach(id -> result.merge(group, getDecision(id), GroupMemberDecision::merge)));
        return result;
    }

    private Resolution resolveMemberships(String scope) {
        Map<String, GroupMemberDecision> direct = collapse(directScopes.getOrDefault(scope, Map.of()));
        Map<String, GroupMemberDecision> extend = collapse(extendScopes.getOrDefault(scope, Map.of()));
        GroupMemberDecision typeVote = direct.getOrDefault(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, NO_GRANT);
        GroupMemberDecision result = NO_GRANT;
        for (List<String> path : memberships) {
            GroupMemberDecision specific = resolveMembership(direct, extend, path);
            if (specific.blocksOtherGrants()) {
                return new Resolution(specific, true);
            }
            // Keep looking for a specific denial even when another membership already fell back to a denial.
            result = result.merge(specific == NO_GRANT ? typeVote : specific);
        }
        return new Resolution(result, false);
    }

    /**
     * Resolves a single membership path by the closest decisive vote: the direct group's own permissions, then the
     * extending permissions of each ancestor, from nearest to farthest. A grant or an effective denial is decisive; an
     * implicit miss keeps the walk going. The caller handles the all-groups fallback separately.
     */
    private GroupMemberDecision resolveMembership(Map<String, GroupMemberDecision> direct, Map<String, GroupMemberDecision> extend, List<String> path) {
        for (int i = 0; i < path.size(); i++) {
            GroupMemberDecision vote = i == 0 ? direct.get(path.get(i)) : extend.get(path.get(i));
            if (vote == GRANT || vote != null && vote.blocksOtherGrants()) {
                return vote;
            }
        }
        return NO_GRANT;
    }
}
