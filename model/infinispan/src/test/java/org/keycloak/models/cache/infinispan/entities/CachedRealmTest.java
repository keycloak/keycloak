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

package org.keycloak.models.cache.infinispan.entities;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticationFlowModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class CachedRealmTest {

    @Test
    public void skipsSubFlowExecutionWhoseReferencedFlowIsMissingFromSnapshot() {
        AuthenticationFlowModel parentFlow = new AuthenticationFlowModel();
        parentFlow.setId("parent-id");
        parentFlow.setAlias("parent");
        parentFlow.setProviderId("basic-flow");

        AuthenticationFlowModel existingChildFlow = new AuthenticationFlowModel();
        existingChildFlow.setId("child-existing-id");
        existingChildFlow.setAlias("child-existing");
        existingChildFlow.setProviderId("basic-flow");

        // Execution referencing a sub-flow that is present later in authenticationFlowList
        AuthenticationExecutionModel validSubFlowExec = new AuthenticationExecutionModel();
        validSubFlowExec.setId("exec-valid-subflow");
        validSubFlowExec.setParentFlow(parentFlow.getId());
        validSubFlowExec.setFlowId(existingChildFlow.getId());
        validSubFlowExec.setAuthenticatorFlow(true);

        // Execution referencing a sub-flow committed concurrently after getAuthenticationFlowsStream()
        AuthenticationExecutionModel missingSubFlowExec = new AuthenticationExecutionModel();
        missingSubFlowExec.setId("exec-missing-subflow");
        missingSubFlowExec.setParentFlow(parentFlow.getId());
        missingSubFlowExec.setFlowId("child-concurrent-id");
        missingSubFlowExec.setAuthenticatorFlow(true);

        // Non-flow authenticator execution
        AuthenticationExecutionModel regularExec = new AuthenticationExecutionModel();
        regularExec.setId("exec-regular");
        regularExec.setParentFlow(parentFlow.getId());
        regularExec.setAuthenticator("auth-cookie");
        regularExec.setAuthenticatorFlow(false);

        RealmModel realmModel = createRealmProxy(
                List.of(parentFlow, existingChildFlow),
                Map.of(parentFlow.getId(), List.of(validSubFlowExec, missingSubFlowExec, regularExec)));

        CachedRealm cached = new CachedRealm(1L, realmModel);

        List<AuthenticationExecutionModel> parentExecutions = cached.getAuthenticationExecutions().get(parentFlow.getId());
        assertNotNull(parentExecutions);
        assertEquals(2, parentExecutions.size());
        assertEquals("exec-valid-subflow", parentExecutions.get(0).getId());
        assertEquals("exec-regular", parentExecutions.get(1).getId());

        assertNotNull(cached.getExecutionsById().get("exec-valid-subflow"));
        assertNotNull(cached.getExecutionsById().get("exec-regular"));
        assertNull(cached.getExecutionsById().get("exec-missing-subflow"));
        assertNotNull(cached.getAuthenticationExecutionByFlowId(existingChildFlow.getId()));
        assertNull(cached.getAuthenticationExecutionByFlowId("child-concurrent-id"));
    }

    private static RealmModel createRealmProxy(
            List<AuthenticationFlowModel> flows,
            Map<String, List<AuthenticationExecutionModel>> executionsByParent) {
        RoleModel defaultRole = (RoleModel) Proxy.newProxyInstance(
                RoleModel.class.getClassLoader(),
                new Class<?>[]{RoleModel.class},
                (proxy, method, args) -> "getId".equals(method.getName()) ? "default-role-id" : defaultValue(method.getReturnType()));
        return (RealmModel) Proxy.newProxyInstance(
                RealmModel.class.getClassLoader(),
                new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getId":
                        case "getName":
                            return "test-realm";
                        case "getDefaultRole":
                            return defaultRole;
                        case "getAuthenticationFlowsStream":
                            return flows.stream();
                        case "getAuthenticationExecutionsStream":
                            return executionsByParent.getOrDefault((String) args[0], Collections.emptyList()).stream();
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == Stream.class) {
            return Stream.empty();
        }
        if (returnType == Map.class) {
            return Collections.emptyMap();
        }
        if (returnType == Set.class) {
            return Collections.emptySet();
        }
        if (returnType == List.class) {
            return Collections.emptyList();
        }
        return null;
    }
}
