/*
 *  Copyright 2016 Red Hat, Inc. and/or its affiliates
 *  and other contributors as indicated by the @author tags.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */
package org.keycloak.authorization.policy.provider.aggregated;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.Decision;
import org.keycloak.authorization.fgap.evaluation.GroupMemberDecision;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationPolicyProvider;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluator;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.permission.ResourcePermission;
import org.keycloak.authorization.policy.evaluation.DecisionResultCollector;
import org.keycloak.authorization.policy.evaluation.DefaultEvaluation;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.evaluation.Result;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.authorization.store.StoreFactory;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.authorization.DecisionStrategy;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ResourceType;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
public class AggregatePolicyProvider implements PolicyProvider, PartialEvaluationPolicyProvider {
    private static final Logger logger = Logger.getLogger(AggregatePolicyProvider.class);

    @Override
    public void evaluate(Evaluation evaluation) {
        logger.debugf("Aggregate policy %s evaluating using parent class", evaluation.getPolicy().getName());
        DecisionResultCollector decision = new DecisionResultCollector() {
            @Override
            protected void onComplete(Result result) {
                Result.PolicyResult aggregate = result.getResults().iterator().next();
                if (isGranted(aggregate)) {
                    evaluation.grant();
                } else {
                    if (aggregate.getPolicy().getLogic() == Logic.POSITIVE && aggregate.getAssociatedPolicies().stream()
                            .anyMatch(child -> result.getPermission().isExplicitDenial(child.getPolicy(), child.getEffect()))) {
                        result.getPermission().setExplicitAggregateDenial(aggregate.getPolicy(), true);
                    }
                    evaluation.deny();
                }
            }
        };
        AuthorizationProvider authorization = evaluation.getAuthorizationProvider();
        Policy policy = evaluation.getPolicy();
        DefaultEvaluation defaultEvaluation = (DefaultEvaluation) evaluation;
        Map<Policy, Map<Object, Decision.Effect>> decisionCache = defaultEvaluation.getDecisionCache();
        ResourcePermission permission = evaluation.getPermission();
        permission.setExplicitAggregateDenial(policy, false);

        for (Policy associatedPolicy : policy.getAssociatedPolicies()) {
            Map<Object, Decision.Effect> decisions = decisionCache.computeIfAbsent(associatedPolicy, p -> new HashMap<>());
            Decision.Effect effect = decisions.get(permission);
            DefaultEvaluation eval = new DefaultEvaluation(evaluation.getPermission(), evaluation.getContext(), policy, associatedPolicy, decision, authorization, decisionCache);

            if (effect == null) {
                PolicyProvider policyProvider = authorization.getProvider(associatedPolicy.getType());

                policyProvider.evaluate(eval);

                eval.denyIfNoEffect();
                decisions.put(permission, eval.getEffect());
            } else {
                eval.setEffect(effect);
            }

            if (eval.getEffect() == Decision.Effect.INVALID) {
                evaluation.setEffect(Decision.Effect.INVALID);
                return;
            }
        }

        decision.onComplete(permission);
    }

    @Override
    public void close() {

    }

    @Override
    public boolean supports(Policy policy) {
        return AggregatePolicyProviderFactory.ID.equals(policy.getType());
    }

    @Override
    public Stream<Policy> getPermissions(KeycloakSession session, ResourceType resourceType, ResourceType groupResourceType, UserModel subject) {
        AuthorizationProvider provider = session.getProvider(AuthorizationProvider.class);
        RealmModel realm = session.getContext().getRealm();
        ClientModel adminPermissionsClient = realm.getAdminPermissionsClient();
        StoreFactory storeFactory = provider.getStoreFactory();
        ResourceServer resourceServer = storeFactory.getResourceServerStore().findByClient(adminPermissionsClient);

        return storeFactory.getPolicyStore().findDependentPolicies(resourceServer, resourceType.getType(), groupResourceType == null ? null : groupResourceType.getType(), AggregatePolicyProviderFactory.ID, null, List.of());
    }

    @Override
    public boolean evaluate(KeycloakSession session, Policy policy, UserModel subject) {
        return Outcome.GRANT.equals(evaluateOutcome(session, policy, subject));
    }

    @Override
    public Outcome evaluateOutcome(KeycloakSession session, Policy policy, UserModel subject) {
        Outcome outcome = PartialEvaluator.evaluateAggregate(session.getProvider(AuthorizationProvider.class), policy, subject);
        // An unresolved aggregate must never become a grant through negative logic.
        return outcome == Outcome.SKIP ? Outcome.FORCE_DENY : outcome;
    }

    @Override
    public Outcome evaluateMemberOutcome(KeycloakSession session, Policy policy, UserModel subject) {
        AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);
        if (!containsOnlySelectors(authorization, policy)) {
            return policy.getLogic() == Logic.NEGATIVE ? Outcome.FORCE_DENY : Outcome.SKIP;
        }
        return evaluateMemberChildren(authorization, policy, (child, provider) -> {
            if (!provider.isValid(child, authorization)) {
                return MemberResult.INVALID;
            }
            if (provider instanceof PartialEvaluationPolicyProvider selector) {
                Outcome outcome = selector.evaluateMemberOutcome(session, child, subject);
                return new MemberResult(outcome, true, selector.identifies(session, child, subject));
            }
            return MemberResult.INVALID;
        }).outcome();
    }

    private boolean containsOnlySelectors(AuthorizationProvider authorization, Policy aggregate) {
        for (Policy child : aggregate.getAssociatedPolicies()) {
            PolicyProvider provider = authorization.getProvider(child.getType());
            if (provider instanceof AggregatePolicyProvider) {
                if (!containsOnlySelectors(authorization, child)) {
                    return false;
                }
            } else if (!(provider instanceof PartialEvaluationPolicyProvider)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public GroupMemberDecision getMemberDecision(Evaluation evaluation) {
        Policy aggregate = evaluation.getPolicy();
        DefaultEvaluation direct = (DefaultEvaluation) evaluation;
        // The runtime has already evaluated the children against this permission, identity and request context.
        // Reuse their effects, including those of scripts, when resolving the aggregate's member-scope targeting.
        var cache = direct.getDecisionCache();
        Outcome outcome = evaluateMemberChildren(direct.getAuthorizationProvider(), aggregate, (child, provider) -> {
            Decision.Effect effect = cache.getOrDefault(child, Map.of()).get(direct.getPermission());
            return memberResult(child, effect, provider instanceof PartialEvaluationPolicyProvider);
        }).outcome();
        return GroupMemberDecision.ofMemberOutcome(outcome, aggregate.getLogic() == Logic.NEGATIVE, true);
    }

    @Override
    public boolean identifies(KeycloakSession session, Policy policy, UserModel subject) {
        AuthorizationProvider authorization = session.getProvider(AuthorizationProvider.class);
        for (Policy child : policy.getAssociatedPolicies()) {
            if (authorization.getProvider(child.getType()) instanceof PartialEvaluationPolicyProvider partial
                    && partial.identifies(session, child, subject)) {
                return true;
            }
        }
        return false;
    }

    // The outcome is before applying this policy's own logic. The selector flags also describe nested aggregates.
    private record MemberResult(Outcome outcome, boolean hasSelector, boolean identifiesSubject) {
        private static final MemberResult INVALID = new MemberResult(Outcome.INVALID, false, false);
    }

    private static MemberResult memberResult(Policy policy, Decision.Effect effect, boolean selector) {
        if (effect == null || effect == Decision.Effect.INVALID) {
            return MemberResult.INVALID;
        }
        // An effect includes the policy logic. Recover its underlying condition for subject matching.
        boolean matches = (effect == Decision.Effect.PERMIT) != (policy.getLogic() == Logic.NEGATIVE);
        return new MemberResult(matches ? Outcome.GRANT : Outcome.DENY, selector, selector && matches);
    }

    /**
     * An aggregate targets the admin when at least one of its subject selectors identifies them, or when it has no
     * selectors. Only a targeted aggregate applies its decision strategy and can contribute an explicit denial.
     */
    private MemberResult evaluateMemberChildren(AuthorizationProvider authorization, Policy aggregate, BiFunction<Policy, PolicyProvider, MemberResult> evaluateLeaf) {
        Set<Policy> children = aggregate.getAssociatedPolicies();
        if (children.isEmpty()) {
            return MemberResult.INVALID;
        }

        boolean hasSelector = false;
        boolean identifiesSubject = false;
        int grants = 0;
        for (Policy child : children) {
            PolicyProvider provider = authorization.getProvider(child.getType());
            if (provider == null) {
                return MemberResult.INVALID;
            }
            MemberResult result = provider instanceof AggregatePolicyProvider
                    ? evaluateMemberChildren(authorization, child, evaluateLeaf) : evaluateLeaf.apply(child, provider);
            if (result.outcome() == Outcome.INVALID || result.outcome() == Outcome.FORCE_DENY) {
                return MemberResult.INVALID;
            }
            hasSelector |= result.hasSelector();
            identifiesSubject |= result.identifiesSubject();
            // An untargeted child does not vote even when its policy logic is negative.
            if (result.outcome() != Outcome.SKIP && (result.outcome() == Outcome.GRANT) != (child.getLogic() == Logic.NEGATIVE)) {
                grants++;
            }
        }
        Outcome outcome = Outcome.SKIP;
        if (identifiesSubject || !hasSelector) {
            outcome = isGranted(aggregate.getDecisionStrategy(), grants, children.size()) ? Outcome.GRANT : Outcome.EXPLICIT_DENY;
        }
        return new MemberResult(outcome, hasSelector, identifiesSubject);
    }

    private boolean isGranted(DecisionStrategy strategy, int grants, int total) {
        return switch (strategy) {
            case AFFIRMATIVE -> grants > 0;
            case UNANIMOUS -> grants == total;
            case CONSENSUS -> grants > total - grants;
        };
    }
}
