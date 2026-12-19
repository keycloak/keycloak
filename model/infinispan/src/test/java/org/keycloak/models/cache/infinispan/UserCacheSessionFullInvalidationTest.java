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

package org.keycloak.models.cache.infinispan;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.infinispan.events.UserFullInvalidationEvent;
import org.keycloak.storage.DatastoreProvider;
import org.keycloak.storage.StoreManagers;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Verifies that a full user invalidation stays consistent when the identity-federation flag of the
 * realm changes between the reads performed inside {@link UserCacheSession#fullyInvalidateUser}.
 *
 * <p>
 * {@code realm.isIdentityFederationEnabled()} is not stable within a request: the Infinispan
 * identity-provider storage queries the database when its cached count is missing or invalidated,
 * so an identity provider committed by another transaction can flip the answer from {@code false}
 * to {@code true} between two reads inside the same method. When the stale {@code false} decides
 * the captured federated-identities map while the fresh {@code true} reaches
 * {@link UserCacheManager#fullUserInvalidation}, the null map is dereferenced and the caller fails
 * with a {@code NullPointerException} (HTTP 500 on {@code POST /admin/realms/{realm}/clients} with
 * {@code serviceAccountsEnabled: true}).
 */
public class UserCacheSessionFullInvalidationTest {

    @Test
    public void shouldTolerateFederationFlagFlippingBetweenReads() {
        // Emulates an identity provider committed by another transaction between the second and the
        // third read of the flag inside fullyInvalidateUser
        Deque<Boolean> federationFlag = new ArrayDeque<>(Arrays.asList(false, false, true));

        RealmModel realm = stub(RealmModel.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "isIdentityFederationEnabled":
                    return federationFlag.pop();
                case "getId":
                    return "realm-under-test";
                default:
                    throw new IllegalStateException("Unexpected call: " + method.getName());
            }
        });

        UserModel user = stub(UserModel.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getId":
                    return "user-under-test";
                case "getUsername":
                    return "user-under-test";
                case "getEmail":
                    return null;
                default:
                    throw new IllegalStateException("Unexpected call: " + method.getName());
            }
        });

        KeycloakSession kcSession = stub(KeycloakSession.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getProvider":
                    return Proxy.newProxyInstance(UserCacheSessionFullInvalidationTest.class.getClassLoader(),
                            new Class<?>[] {DatastoreProvider.class, StoreManagers.class},
                            (p, m, a) -> {
                                throw new IllegalStateException("Unexpected call: " + m.getName());
                            });
                case "getTransactionManager":
                    return stub(KeycloakTransactionManager.class, (p, m, a) -> {
                        switch (m.getName()) {
                            case "enlistAfterCompletion":
                                return null;
                            default:
                                throw new IllegalStateException("Unexpected call: " + m.getName());
                        }
                    });
                default:
                    throw new IllegalStateException("Unexpected call: " + method.getName());
            }
        });

        UserCacheSession userCacheSession = new UserCacheSession(new UserCacheManager(null, null), kcSession);

        // must not fail even though the flag flips to true on what used to be the third read
        userCacheSession.fullyInvalidateUser(realm, user);

        assertEquals(1, userCacheSession.invalidationEvents.size());
        assertNull("the captured reading of the flag must stay authoritative for the whole invalidation",
                ((UserFullInvalidationEvent) userCacheSession.invalidationEvents.iterator().next()).getFederatedIdentities());
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
