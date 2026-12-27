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
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.cache.infinispan.entities.CachedUser;
import org.keycloak.storage.DatastoreProvider;
import org.keycloak.storage.StoreManagers;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link UserCacheSession#setNotBeforeForUser} does not forward a stale update when
 * invalidating a cached user finds it missing from the underlying store (e.g. removed in a
 * separate transaction during LDAP validation), while still propagating real initialization
 * failures and handling null lookups and repeated calls when invalidation is already registered.
 */
public class UserCacheSessionSetNotBeforeTest {

    private static final String REALM_ID = "realm-under-test";
    private static final String USER_ID = "user-under-test";

    @Test
    public void skipsDelegateUpdateWhenCachedUserMissingFromUnderlyingStore() {
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        AtomicBoolean invalidationRegistered = new AtomicBoolean(false);

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(delegateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        session.setNotBeforeForUser(realm, user, 1234);

        assertTrue("user must still be registered for cache invalidation", invalidationRegistered.get());
        assertFalse("must not invoke delegate setNotBeforeForUser when user no longer exists", delegateCalled.get());
    }

    @Test
    public void skipsDelegateUpdateWhenGetUserByIdReturnsNull() {
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        AtomicBoolean invalidationRegistered = new AtomicBoolean(false);

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(delegateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, true);

        session.setNotBeforeForUser(realm, user, 1234);

        assertFalse("must not invoke delegate setNotBeforeForUser when getUserById returns null", delegateCalled.get());
    }

    @Test
    public void skipsDelegateUpdateOnRepeatedCallWhenAlreadyRegisteredForInvalidation() {
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        AtomicBoolean invalidationRegistered = new AtomicBoolean(false);

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(delegateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        // First call registers the user's ID in the real invalidations set.
        session.setNotBeforeForUser(realm, user, 1234);
        assertTrue("user must be registered in invalidations set", session.invalidations.contains(USER_ID));
        assertFalse(delegateCalled.get());

        // Second call takes the isRegisteredForInvalidation branch and must still skip the stale update.
        session.setNotBeforeForUser(realm, user, 2345);
        assertFalse("must not invoke delegate setNotBeforeForUser on repeated call for missing user", delegateCalled.get());
    }

    @Test
    public void forwardsDelegateUpdateWhenCachedUserStillExists() {
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        AtomicInteger recordedNotBefore = new AtomicInteger(-1);
        AtomicBoolean invalidationRegistered = new AtomicBoolean(false);

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(delegateCalled, recordedNotBefore, () -> user);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        session.setNotBeforeForUser(realm, user, 5678);

        assertTrue("user must be registered for cache invalidation", invalidationRegistered.get());
        assertTrue("must forward setNotBeforeForUser when underlying user exists", delegateCalled.get());
        assertEquals(5678, recordedNotBefore.get());
    }

    @Test
    public void propagatesProviderInitializationFailure() {
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        AtomicBoolean invalidationRegistered = new AtomicBoolean(false);

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(delegateCalled, new AtomicInteger(), () -> {
            throw new IllegalStateException("Storage provider init failed");
        });
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        assertThrows(IllegalStateException.class, () -> session.setNotBeforeForUser(realm, user, 1234));
        assertTrue("invalidation must be registered before calling modelSupplier", invalidationRegistered.get());
        assertFalse(delegateCalled.get());
    }

    private static UserCacheSession newSession(UserProvider userDelegate, RealmModel realm, UserModel user,
                                               AtomicBoolean invalidationRegistered, boolean lookupReturnsNull) {
        KeycloakSession kcSession = stub(KeycloakSession.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getProvider":
                    return Proxy.newProxyInstance(UserCacheSessionSetNotBeforeTest.class.getClassLoader(),
                            new Class<?>[] {DatastoreProvider.class, StoreManagers.class},
                            (p, m, a) -> {
                                throw new IllegalStateException("Unexpected call: " + m.getName());
                            });
                case "getTransactionManager":
                    return stub(KeycloakTransactionManager.class, (p, m, a) -> {
                        if ("enlistAfterCompletion".equals(m.getName())) {
                            return null;
                        }
                        throw new IllegalStateException("Unexpected call: " + m.getName());
                    });
                default:
                    throw new IllegalStateException("Unexpected call: " + method.getName());
            }
        });

        CachedUser cached = new CachedUser(0L, realm, user, 0);
        return new UserCacheSession(new UserCacheManager(null, null), kcSession) {
            @Override
            public void registerUserInvalidation(CachedUser cachedUser) {
                invalidations.add(cachedUser.getId());
                invalidationRegistered.set(true);
            }

            @Override
            public UserModel getUserById(RealmModel r, String id) {
                if (lookupReturnsNull) {
                    return null;
                }
                return new UserAdapter(cached, this, kcSession, r);
            }

            @Override
            public UserProvider getDelegate() {
                return userDelegate;
            }
        };
    }

    private static RealmModel stubRealm() {
        return stub(RealmModel.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getId":
                    return REALM_ID;
                case "getGroupsStream":
                case "getRoleMappingsStream":
                    return Stream.empty();
                default:
                    return defaultValue(method.getReturnType());
            }
        });
    }

    private static UserModel stubUser() {
        return stub(UserModel.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getId":
                case "getUsername":
                    return USER_ID;
                case "getAttributes":
                    return Collections.emptyMap();
                case "getRequiredActionsStream":
                case "getGroupsStream":
                case "getRoleMappingsStream":
                case "getRoleMappingsInternal":
                    return Stream.empty();
                default:
                    return defaultValue(method.getReturnType());
            }
        });
    }

    private static Object defaultValue(Class<?> returnType) {
        if (!returnType.isPrimitive()) {
            return null;
        }
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        return null;
    }

    private static UserProvider stubDelegate(AtomicBoolean called, AtomicInteger recordedNotBefore,
                                             Supplier<UserModel> userById) {
        return stub(UserProvider.class, (proxy, method, args) -> {
            if ("setNotBeforeForUser".equals(method.getName())) {
                called.set(true);
                recordedNotBefore.set((Integer) args[2]);
                return null;
            }
            if ("getUserById".equals(method.getName())) {
                return userById.get();
            }
            throw new IllegalStateException("Unexpected call: " + method.getName());
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
