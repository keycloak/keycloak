/*
 *  Copyright 2021 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.authorization.policy.provider.clientscope;

import java.util.Set;
import java.util.function.BiFunction;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.Decision.Effect;
import org.keycloak.authorization.attribute.Attributes;
import org.keycloak.authorization.identity.Identity;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.authorization.policy.provider.PolicyProvider;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.authorization.ClientScopePolicyRepresentation;
import org.keycloak.representations.idm.authorization.ClientScopePolicyRepresentation.ClientScopeDefinition;
import org.keycloak.representations.idm.authorization.Logic;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:yoshiyuki.tabata.jy@hitachi.com">Yoshiyuki Tabata</a>
 */
public class ClientScopePolicyProvider implements PolicyProvider {

    private static final Logger logger = Logger.getLogger(ClientScopePolicyProvider.class);
    private final BiFunction<Policy, AuthorizationProvider, ClientScopePolicyRepresentation> representationFunction;

    public ClientScopePolicyProvider(
        BiFunction<Policy, AuthorizationProvider, ClientScopePolicyRepresentation> representationFunction) {
        this.representationFunction = representationFunction;
    }

    @Override
    public void close() {
    }

    @Override
    public boolean isValid(Policy policy, AuthorizationProvider authorization) {
        boolean negative = Logic.NEGATIVE.equals(policy.getLogic());
        boolean hasScope = false;
        for (ClientScopeDefinition scope : representationFunction.apply(policy, authorization).getClientScopes()) {
            if (authorization.getRealm().getClientScopeById(scope.getId()) != null) {
                hasScope = true;
            } else if (scope.isRequired() || negative) {
                return false;
            }
        }
        return hasScope;
    }

    @Override
    public void evaluate(Evaluation evaluation) {
        Policy policy = evaluation.getPolicy();
        Set<ClientScopeDefinition> clientScopeIds = representationFunction
            .apply(policy, evaluation.getAuthorizationProvider()).getClientScopes();
        AuthorizationProvider authorizationProvider = evaluation.getAuthorizationProvider();
        RealmModel realm = authorizationProvider.getKeycloakSession().getContext().getRealm();
        Identity identity = evaluation.getContext().getIdentity();
        boolean negative = Logic.NEGATIVE.equals(policy.getLogic());
        boolean hasScope = false;
        boolean granted = false;
        boolean missingRequiredClientScope = false;

        for (ClientScopeDefinition clientScopeDefinition : clientScopeIds) {
            ClientScopeModel clientScope = realm.getClientScopeById(clientScopeDefinition.getId());

            if (clientScope == null) {
                if (clientScopeDefinition.isRequired() || negative) {
                    evaluation.setEffect(Effect.INVALID);
                    return;
                }
                continue;
            }

            hasScope = true;
            boolean hasClientScope = hasClientScope(identity, clientScope);

            if (hasClientScope) {
                granted = true;
            } else if (clientScopeDefinition.isRequired()) {
                missingRequiredClientScope = true;
            }
        }
        if (!hasScope) {
            evaluation.setEffect(Effect.INVALID);
        } else if (missingRequiredClientScope) {
            evaluation.deny();
        } else if (granted) {
            evaluation.grant();
        }
        logger.debugf("Client Scope Policy %s evaluated to %s", policy.getName(), evaluation.getEffect());
    }

    private boolean hasClientScope(Identity identity, ClientScopeModel clientScope) {
        // Identities not built from a token (e.g. AuthZEN subjects) have no scope attribute, so they have no client scopes
        Attributes.Entry scopeAttribute = identity.getAttributes().getValue("scope");
        if (scopeAttribute == null || scopeAttribute.isEmpty()) {
            return false;
        }
        String clientScopeName = clientScope.getName();
        String[] clientScopes = scopeAttribute.asString(0).split(" ");
        for (String scope : clientScopes) {
            if (clientScopeName.equals(scope))
                return true;
        }
        return false;
    }

}
