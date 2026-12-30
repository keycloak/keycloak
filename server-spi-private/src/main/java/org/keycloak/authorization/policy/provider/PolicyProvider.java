/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2016 Red Hat, Inc., and individual contributors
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
package org.keycloak.authorization.policy.provider;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.provider.Provider;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
public interface PolicyProvider extends Provider {

    void evaluate(Evaluation evaluation);

    /**
     * Whether this provider can evaluate its policies using only the policy configuration and request context.
     * During partial evaluation there is no target resource or requested scope, and the result is reused across targets.
     */
    default boolean supportsResourceIndependentEvaluation() {
        return false;
    }

    /**
     * Checks configuration without evaluating a subject or request. Partial evaluation uses this
     * check even when the provider does not support partial evaluation of its policy conditions.
     *
     * @param policy the policy to validate
     * @param authorization the authorization provider
     * @return {@code false} if invalid configuration prevents evaluation
     */
    default boolean isValid(Policy policy, AuthorizationProvider authorization) {
        return true;
    }
}
