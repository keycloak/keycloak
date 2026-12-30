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
package org.keycloak.authorization.authzen;

import java.lang.reflect.Proxy;
import java.util.Map;

import org.keycloak.authorization.identity.Identity;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class AuthZenSubjectPropertiesTest {
    @Test
    public void propertiesDoNotCreateAnIdentityForMissingUsersOrClients() throws Exception {
        for (AuthZen.SubjectType type : AuthZen.SubjectType.values()) {
            assertNull(resolve(type, "missing-subject", null, null));
            assertNull(resolve(type, "missing-subject", Map.of("role", "admin"), null));
        }
    }

    @Test
    public void existingUserKeepsItsIdentityWithProperties() throws Exception {
        UserModel user = user(true);
        assertEquals("user-id", resolve(AuthZen.SubjectType.USER, "alice", Map.of("role", "reader"), user).getId());
    }

    @Test
    public void disabledUserHasNoIdentity() throws Exception {
        UserModel user = user(false);
        assertNull(resolve(AuthZen.SubjectType.USER, "alice", null, user));
        assertNull(resolve(AuthZen.SubjectType.USER, "alice", Map.of("role", "reader"), user));
    }

    private static UserModel user(boolean enabled) {
        return proxy(UserModel.class, (object, method, args) -> switch (method.getName()) {
            case "getId" -> "user-id";
            case "isEnabled" -> enabled;
            default -> null;
        });
    }

    private Identity resolve(AuthZen.SubjectType type, String id, Map<String, Object> properties, UserModel user) throws Exception {
        UserProvider users = proxy(UserProvider.class, (object, method, args) -> user);
        KeycloakSession session = proxy(KeycloakSession.class, (object, method, args) -> users);
        RealmModel realm = proxy(RealmModel.class, (object, method, args) -> {
            if (method.getReturnType() == boolean.class) return false;
            return null;
        });
        AuthZenResource resource = new AuthZenResource(session);
        var method = AuthZenResource.class.getDeclaredMethod("resolveSubjectIdentity", RealmModel.class, AuthZen.EvaluationRequest.class);
        method.setAccessible(true);
        return (Identity) method.invoke(resource, realm,
                new AuthZen.EvaluationRequest(new AuthZen.Subject(type, id, properties), null, null, null));
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
