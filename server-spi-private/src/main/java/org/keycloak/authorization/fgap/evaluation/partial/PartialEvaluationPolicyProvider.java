/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2025 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.authorization.fgap.evaluation.partial;

import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.keycloak.authorization.fgap.evaluation.GroupMemberDecision;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ResourceType;

/**
 * {@link PolicyProvider} types can implement this interface if they support to partially evaluate the permissions
 * that should apply to a given subject, a {@link UserModel}, when calculating the realm resources they have access in the context of the
 * {@link org.keycloak.common.Profile.Feature#ADMIN_FINE_GRAINED_AUTHZ} feature.
 */
public interface PartialEvaluationPolicyProvider {

    enum Outcome {

        /**
         * The evaluation resulted in a GRANT
         */
        GRANT,

        /**
         * The evaluation resulted in a DENY
         */
        DENY,

        /** A failed aggregate with an effective negative child, before applying its own logic. */
        EXPLICIT_DENY,

        /**
         * The evaluation should be skipped and the next policy should be evaluated. It is up
         * to the caller to interpret a {@code SKIP} as a {@code SKIP}, a {@code GRANT}, a {@code DENY}, or
         * just ignore the policy evaluation.
         */
        SKIP,

        /**
         * The policy could not be evaluated because and should be unconditionally denied without applying logic inversion.
         */
        FORCE_DENY,

        /**
         * Invalid configuration prevents evaluation. Aggregated policies propagate this outcome
         * unchanged, regardless of their logic or decision strategy.
         */
        INVALID
    }

    /**
     * Returns a list of {@link Policy} instances representing the permissions that apply to a given {@code subject} when
     * partially evaluating the realm resources that can be accessed.
     *
     * @param session           the session
     * @param resourceType      the type of the resource
     * @param groupResourceType
     * @param subject           the subject
     * @return the permissions that apply to the given {@code subject}
     */
    Stream<Policy> getPermissions(KeycloakSession session, ResourceType resourceType, ResourceType groupResourceType, UserModel subject);

    /**
     * If partial evaluation is supported for the given {@code policy}.
     *
     * @param policy the policy
     * @return {@code true} if supported. Otherwise, returns {@code false}
     */
    boolean supports(Policy policy);

    /** Whether a failed policy consists entirely of positive subject selectors that missed this administrator. */
    static boolean isUnmatchedAllowlist(Policy policy, Predicate<Policy> selectorMissed) {
        if (policy.getLogic() != Logic.POSITIVE) {
            return false;
        }
        return switch (policy.getType()) {
            case "user", "group", "role" -> selectorMissed.test(policy);
            case "aggregate" -> {
                Set<Policy> children = policy.getAssociatedPolicies();
                yield !children.isEmpty() && children.stream().allMatch(child -> isUnmatchedAllowlist(child, selectorMissed));
            }
            default -> false;
        };
    }

    /**
     * Evaluate if the given {@code policy} grants access to the given {@code subject}.
     *
     * @param session the session
     * @param policy the policy
     * @param subject the subject
     * @return {@code true} if access is granted. Otherwise, returns {@code false}
     */
    boolean evaluate(KeycloakSession session, Policy policy, UserModel subject);

    /** Classifies the completed direct evaluation of this policy for a group member scope. */
    default GroupMemberDecision getMemberDecision(Evaluation evaluation) {
        return GroupMemberDecision.of(evaluation.getPermission(), evaluation.getPolicy(), evaluation.getEffect());
    }

    default Outcome evaluateMemberOutcome(KeycloakSession session, Policy policy, UserModel subject) {
        return evaluateOutcome(session, policy, subject);
    }

    /**
     * Whether this {@code policy} identifies the {@code subject}, that is, whether its underlying membership test matches
     * the subject before applying the policy logic. A subject selector (user, group, role) identifies the subject when it
     * selects them regardless of being positive or negative; a context condition (time, client, script, regex) never
     * identifies a subject. Used in member scope to decide whether an aggregated policy targets the admin: it does when at
     * least one of its subject selectors identifies the admin, or when it has no subject selectors at all.
     *
     * @param session the session
     * @param policy the policy
     * @param subject the subject
     * @return {@code true} if the policy identifies the subject
     */
    default boolean identifies(KeycloakSession session, Policy policy, UserModel subject) {
        return Outcome.GRANT.equals(evaluateOutcome(session, policy, subject));
    }

    default Outcome evaluateOutcome(KeycloakSession session, Policy policy, UserModel subject) {
        return evaluate(session, policy, subject) ? Outcome.GRANT : Outcome.DENY;
    }
}
