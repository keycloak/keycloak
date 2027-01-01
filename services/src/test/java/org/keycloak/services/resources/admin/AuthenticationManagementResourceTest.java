/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.services.resources.admin;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.keycloak.authentication.AuthenticationFlow;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.events.admin.AuthDetails;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticationFlowModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AuthenticationManagementResourceTest {

    @Test
    public void recurseExecutionsSkipsMissingSubFlowWithoutNpe() {
        AuthenticationFlowModel parentFlow = new AuthenticationFlowModel();
        parentFlow.setId("parent-id");
        parentFlow.setAlias("parent");
        parentFlow.setProviderId(AuthenticationFlow.BASIC_FLOW);

        AuthenticationFlowModel childFlow1 = new AuthenticationFlowModel();
        childFlow1.setId("child-1-id");
        childFlow1.setAlias("child-1");
        childFlow1.setProviderId(AuthenticationFlow.BASIC_FLOW);

        AuthenticationFlowModel childFlow2 = new AuthenticationFlowModel();
        childFlow2.setId("child-2-id");
        childFlow2.setAlias("child-2");
        childFlow2.setProviderId(AuthenticationFlow.BASIC_FLOW);

        AuthenticationExecutionModel exec1 = new AuthenticationExecutionModel();
        exec1.setId("exec-1");
        exec1.setParentFlow(parentFlow.getId());
        exec1.setFlowId(childFlow1.getId());
        exec1.setAuthenticatorFlow(true);
        exec1.setRequirement(AuthenticationExecutionModel.Requirement.DISABLED);
        exec1.setPriority(10);

        AuthenticationExecutionModel missingFlowExec = new AuthenticationExecutionModel();
        missingFlowExec.setId("exec-missing");
        missingFlowExec.setParentFlow(parentFlow.getId());
        missingFlowExec.setFlowId("missing-subflow-id");
        missingFlowExec.setAuthenticatorFlow(true);
        missingFlowExec.setRequirement(AuthenticationExecutionModel.Requirement.DISABLED);
        missingFlowExec.setPriority(20);

        AuthenticationExecutionModel exec2 = new AuthenticationExecutionModel();
        exec2.setId("exec-2");
        exec2.setParentFlow(parentFlow.getId());
        exec2.setFlowId(childFlow2.getId());
        exec2.setAuthenticatorFlow(true);
        exec2.setRequirement(AuthenticationExecutionModel.Requirement.DISABLED);
        exec2.setPriority(30);

        Map<String, AuthenticationFlowModel> flowsById = Map.of(
                parentFlow.getId(), parentFlow,
                childFlow1.getId(), childFlow1,
                childFlow2.getId(), childFlow2);
        Map<String, List<AuthenticationExecutionModel>> executionsByParent = Map.of(
                parentFlow.getId(), List.of(exec1, missingFlowExec, exec2));

        RealmModel realm = (RealmModel) Proxy.newProxyInstance(
                RealmModel.class.getClassLoader(),
                new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getAuthenticationExecutionsStream":
                            return executionsByParent.getOrDefault((String) args[0], Collections.emptyList()).stream();
                        case "getAuthenticationFlowById":
                            return flowsById.get((String) args[0]);
                        case "getEventsListenersStream":
                            return Stream.empty();
                        default:
                            if (method.getReturnType() == boolean.class) {
                                return false;
                            }
                            return null;
                    }
                });

        KeycloakContext context = (KeycloakContext) Proxy.newProxyInstance(
                KeycloakContext.class.getClassLoader(),
                new Class<?>[]{KeycloakContext.class},
                (proxy, method, args) -> "getRealm".equals(method.getName()) ? realm : null);

        KeycloakSessionFactory sessionFactory = (KeycloakSessionFactory) Proxy.newProxyInstance(
                KeycloakSessionFactory.class.getClassLoader(),
                new Class<?>[]{KeycloakSessionFactory.class},
                (proxy, method, args) -> "getProviderFactoriesStream".equals(method.getName()) ? Stream.empty() : null);

        KeycloakSession session = (KeycloakSession) Proxy.newProxyInstance(
                KeycloakSession.class.getClassLoader(),
                new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getContext":
                            return context;
                        case "getKeycloakSessionFactory":
                            return sessionFactory;
                        case "getAllProviders":
                            return Collections.emptySet();
                        default:
                            if (method.getReturnType() == boolean.class) {
                                return false;
                            }
                            return null;
                    }
                });

        AdminEvent event = new AdminEvent();
        event.setAuthDetails(new AuthDetails());
        AdminEventBuilder adminEvent = new AdminEventBuilder(realm, null, session, "127.0.0.1", event);
        AuthenticationManagementResource resource = new AuthenticationManagementResource(session, null, adminEvent);

        List<AuthenticationExecutionInfoRepresentation> result = new LinkedList<>();
        resource.recurseExecutions(parentFlow, result, 0);

        assertEquals(2, result.size());
        assertEquals("exec-1", result.get(0).getId());
        assertEquals("child-1", result.get(0).getDisplayName());
        assertEquals(0, result.get(0).getIndex());
        assertEquals("exec-2", result.get(1).getId());
        assertEquals("child-2", result.get(1).getDisplayName());
        assertEquals(1, result.get(1).getIndex());
    }
}
