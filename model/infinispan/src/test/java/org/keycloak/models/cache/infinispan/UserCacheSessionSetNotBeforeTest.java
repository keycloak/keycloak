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
import org.keycloak.models.utils.ReadOnlyUserModelDelegate;
import org.keycloak.storage.DatastoreProvider;
import org.keycloak.storage.StoreManagers;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class UserCacheSessionSetNotBeforeTest {

    private static final String REALM_ID = "realm-under-test";
    private static final String USER_ID = "user-under-test";

    @Test
    public void skipsUpdateWhenCachedUserIsMissingFromStore() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        session.setNotBeforeForUser(realm, user, 1234);

        assertTrue(invalidationRegistered.get());
        assertFalse(updateCalled.get());
    }

    @Test
    public void skipsUpdateWhenUserLookupReturnsNull() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, true);

        session.setNotBeforeForUser(realm, user, 1234);

        assertFalse(updateCalled.get());
    }

    @Test
    public void skipsUpdateWhenAlreadyInvalidatedUserIsMissingFromStore() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        session.setNotBeforeForUser(realm, user, 1234);
        session.setNotBeforeForUser(realm, user, 2345);

        assertFalse(updateCalled.get());
    }

    @Test
    public void skipsUpdateWhenPreviouslyLoadedCachedUserIsMissingFromStore() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();
        AtomicInteger lookupCount = new AtomicInteger();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> lookupCount.incrementAndGet() == 1 ? user : null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);
        UserAdapter adapter = (UserAdapter) session.getUserById(realm, USER_ID);

        adapter.getGroupsCountByNameContaining("");
        session.setNotBeforeForUser(realm, user, 1234);

        assertTrue(invalidationRegistered.get());
        assertFalse(updateCalled.get());
    }

    @Test
    public void skipsUpdateWhenReadOnlyCachedUserIsMissingFromStore() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false, false, true);

        session.setNotBeforeForUser(realm, user, 1234);

        assertTrue(invalidationRegistered.get());
        assertFalse(updateCalled.get());
    }

    @Test
    public void skipsUpdateWhenNonCachedUserIsMissingFromStore() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> null);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false, true, false);

        session.setNotBeforeForUser(realm, user, 1234);

        assertFalse(updateCalled.get());
    }

    @Test
    public void updatesNotBeforeWhenUserExists() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicInteger recordedNotBefore = new AtomicInteger(-1);
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, recordedNotBefore, () -> user);
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        session.setNotBeforeForUser(realm, user, 5678);

        assertTrue(invalidationRegistered.get());
        assertTrue(updateCalled.get());
        assertEquals(5678, recordedNotBefore.get());
    }

    @Test
    public void propagatesStorageInitializationFailure() {
        AtomicBoolean updateCalled = new AtomicBoolean();
        AtomicBoolean invalidationRegistered = new AtomicBoolean();

        RealmModel realm = stubRealm();
        UserModel user = stubUser();
        UserProvider delegate = stubDelegate(updateCalled, new AtomicInteger(), () -> {
            throw new IllegalStateException("Storage provider init failed");
        });
        UserCacheSession session = newSession(delegate, realm, user, invalidationRegistered, false);

        assertThrows(IllegalStateException.class, () -> session.setNotBeforeForUser(realm, user, 1234));
        assertTrue(invalidationRegistered.get());
        assertFalse(updateCalled.get());
    }

    private static UserCacheSession newSession(UserProvider userDelegate, RealmModel realm, UserModel user,
                                               AtomicBoolean invalidationRegistered, boolean lookupReturnsNull) {
        return newSession(userDelegate, realm, user, invalidationRegistered, lookupReturnsNull, false, false);
    }

    private static UserCacheSession newSession(UserProvider userDelegate, RealmModel realm, UserModel user,
                                               AtomicBoolean invalidationRegistered, boolean lookupReturnsNull,
                                               boolean rawLookup, boolean readOnlyLookup) {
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

                UserAdapter adapter = new UserAdapter(cached, this, kcSession, r);
                if (rawLookup) {
                    return user;
                }
                return readOnlyLookup ? new ReadOnlyUserModelDelegate(adapter) : adapter;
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

    private static UserProvider stubDelegate(AtomicBoolean updateCalled, AtomicInteger recordedNotBefore,
                                             Supplier<UserModel> userById) {
        return stub(UserProvider.class, (proxy, method, args) -> {
            if ("setNotBeforeForUser".equals(method.getName())) {
                updateCalled.set(true);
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
