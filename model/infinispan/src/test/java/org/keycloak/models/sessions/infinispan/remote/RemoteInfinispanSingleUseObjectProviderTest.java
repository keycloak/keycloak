/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.models.sessions.infinispan.remote;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.keycloak.common.util.Time;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.models.sessions.infinispan.remote.transaction.SingleUseObjectTransaction;

import org.infinispan.client.hotrod.MetadataValue;
import org.infinispan.client.hotrod.RemoteCache;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteInfinispanSingleUseObjectProviderTest {

    @Test
    public void staleContenderCannotClaimDuringVersionedRemoveRetry() throws Exception {
        Map<String, String> notes = Map.of("code", "value");
        RetryCache cache = new RetryCache(new SingleUseObjectValueEntity(notes));
        RemoteInfinispanSingleUseObjectProvider first = provider(cache.proxy());
        RemoteInfinispanSingleUseObjectProvider second = provider(cache.proxy());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Map<String, String>> firstResult = executor.submit(() -> first.remove("key"));
            Future<Map<String, String>> secondResult = executor.submit(() -> second.remove("key"));
            Map<String, String> a = firstResult.get(10, TimeUnit.SECONDS);
            Map<String, String> b = secondResult.get(10, TimeUnit.SECONDS);
            assertTrue("Exactly one contender must claim the value", (a == null) != (b == null));
            assertEquals(notes, a == null ? b : a);
            assertTrue(cache.value.isTombstone());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void putIfAbsentRetriesWhenTombstoneExpiresBeforeMetadataLookup() {
        RetryInsertCache cache = new RetryInsertCache(Transition.EXPIRE_BEFORE_METADATA);
        assertTrue(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(2, cache.attempts.get());
    }

    @Test
    public void putIfAbsentRetriesWhenTombstoneExpiresBeforeVersionedReplacement() {
        RetryInsertCache cache = new RetryInsertCache(Transition.EXPIRE_BEFORE_REPLACE);
        assertTrue(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(2, cache.attempts.get());
    }

    @Test
    public void putIfAbsentDoesNotReplaceCompetingLiveValue() {
        RetryInsertCache cache = new RetryInsertCache(Transition.COMPETING_LIVE);
        assertFalse(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(1, cache.attempts.get());
        assertEquals(cache.competingValue, cache.value.get());
    }

    @Test
    public void replacePassesRemainingLifespanInsteadOfCacheDefault() {
        long created = Time.currentTimeMillis() - 20_000L;
        LifespanRecordingCache cache = new LifespanRecordingCache(created, 60, -1);
        assertTrue(provider(cache.proxy()).replace("key", Map.of("denied", "true")));
        assertTrue("remaining lifespan must be positive and must not be the HotRod default of 0", cache.lifespan.get() > 1L);
        assertTrue("remaining lifespan must not restart the original 60s", cache.lifespan.get() <= 40_000L);
        assertEquals(TimeUnit.MILLISECONDS, cache.lifespanUnit);
        assertEquals(-1L, cache.maxIdle.get());
        assertEquals(TimeUnit.SECONDS, cache.maxIdleUnit);
    }

    @Test
    public void putIfAbsentFailsClosedAfterRepeatedTombstoneChanges() {
        RetryInsertCache cache = new RetryInsertCache(Transition.ALWAYS_CHANGE);
        assertFalse(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(5, cache.attempts.get());
    }

    private enum Transition {
        EXPIRE_BEFORE_METADATA,
        EXPIRE_BEFORE_REPLACE,
        COMPETING_LIVE,
        ALWAYS_CHANGE
    }

    private static final class RetryInsertCache implements InvocationHandler {
        private final AtomicInteger attempts = new AtomicInteger();
        private final AtomicReference<SingleUseObjectValueEntity> value = new AtomicReference<>(SingleUseObjectValueEntity.tombstone());
        private final SingleUseObjectValueEntity competingValue = new SingleUseObjectValueEntity(Map.of("other", "value"));
        private final Transition transition;
        private final RemoteCache<String, SingleUseObjectValueEntity> proxy;

        @SuppressWarnings("unchecked")
        private RetryInsertCache(Transition transition) {
            this.transition = transition;
            proxy = (RemoteCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    RemoteCache.class.getClassLoader(), new Class<?>[] { RemoteCache.class }, this);
        }

        private RemoteCache<String, SingleUseObjectValueEntity> proxy() {
            return proxy;
        }

        @Override
        public Object invoke(Object ignored, Method method, Object[] args) {
            return switch (method.getName()) {
                case "withFlags" -> proxy;
                case "getName" -> "retry-insert-test";
                case "putIfAbsent" -> {
                    if (transition == Transition.ALWAYS_CHANGE) {
                        attempts.incrementAndGet();
                        yield value.get();
                    }
                    if (attempts.incrementAndGet() == 1) {
                        var tombstone = value.get();
                        if (transition == Transition.EXPIRE_BEFORE_METADATA) {
                            value.set(null);
                        } else if (transition == Transition.COMPETING_LIVE) {
                            value.set(competingValue);
                        }
                        yield tombstone;
                    }
                    var existing = value.get();
                    if (existing == null) {
                        value.set((SingleUseObjectValueEntity) args[1]);
                    }
                    yield existing;
                }
                case "getWithMetadata" -> {
                    var current = value.get();
                    if (current == null) {
                        yield null;
                    }
                    var metadata = RetryCache.metadata(current, 1);
                    if (transition == Transition.EXPIRE_BEFORE_REPLACE) {
                        value.set(null);
                    }
                    yield metadata;
                }
                case "replaceWithVersion" -> false;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class LifespanRecordingCache implements InvocationHandler {
        private final long created;
        private final int lifespanSeconds;
        private final int maxIdleSeconds;
        private final AtomicLong lifespan = new AtomicLong();
        private final AtomicLong maxIdle = new AtomicLong();
        private TimeUnit lifespanUnit;
        private TimeUnit maxIdleUnit;
        private final RemoteCache<String, SingleUseObjectValueEntity> proxy;

        @SuppressWarnings("unchecked")
        private LifespanRecordingCache(long created, int lifespanSeconds, int maxIdleSeconds) {
            this.created = created;
            this.lifespanSeconds = lifespanSeconds;
            this.maxIdleSeconds = maxIdleSeconds;
            proxy = (RemoteCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    RemoteCache.class.getClassLoader(), new Class<?>[] { RemoteCache.class }, this);
        }

        private RemoteCache<String, SingleUseObjectValueEntity> proxy() {
            return proxy;
        }

        @Override
        public Object invoke(Object ignored, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getWithMetadata" -> RetryCache.metadata(new SingleUseObjectValueEntity(Map.of("code", "value")), 1, created, lifespanSeconds, maxIdleSeconds);
                case "replaceWithVersion" -> {
                    lifespan.set((Long) args[3]);
                    lifespanUnit = (TimeUnit) args[4];
                    maxIdle.set((Long) args[5]);
                    maxIdleUnit = (TimeUnit) args[6];
                    yield true;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static RemoteInfinispanSingleUseObjectProvider provider(RemoteCache<String, SingleUseObjectValueEntity> cache) {
        return new RemoteInfinispanSingleUseObjectProvider(new SingleUseObjectTransaction(cache), (key, lifespan) -> {});
    }

    private static final class RetryCache implements InvocationHandler {
        private final CountDownLatch bothRead = new CountDownLatch(2);
        private final RemoteCache<String, SingleUseObjectValueEntity> proxy;
        private SingleUseObjectValueEntity value;
        private long version = 1;

        @SuppressWarnings("unchecked")
        private RetryCache(SingleUseObjectValueEntity value) {
            this.value = value;
            this.proxy = (RemoteCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    RemoteCache.class.getClassLoader(), new Class<?>[] { RemoteCache.class }, this);
        }

        private RemoteCache<String, SingleUseObjectValueEntity> proxy() {
            return proxy;
        }

        @Override
        public Object invoke(Object ignored, Method method, Object[] args) throws Exception {
            switch (method.getName()) {
                case "getWithMetadata":
                    MetadataValue<SingleUseObjectValueEntity> snapshot = metadata(value, version);
                    bothRead.countDown();
                    if (!bothRead.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Both contenders did not read the value");
                    }
                    return snapshot;
                case "replaceWithVersion":
                    synchronized (this) {
                        if (value == null || version != (Long) args[2]) {
                            return false;
                        }
                        value = (SingleUseObjectValueEntity) args[1];
                        version++;
                        return true;
                    }
                case "removeWithVersion":
                    synchronized (this) {
                        if (value == null) {
                            // Model the false success of the server's conditional remove on an absent retry.
                            return true;
                        }
                        if (version != (Long) args[1]) {
                            return false;
                        }
                        value = null;
                        version++;
                        return true;
                    }
                case "get":
                    return value;
                case "withFlags":
                    return proxy;
                case "getName":
                    return "retry-test";
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        }

        private static MetadataValue<SingleUseObjectValueEntity> metadata(SingleUseObjectValueEntity value, long version) {
            return metadata(value, version, -1L, -1, -1);
        }

        @SuppressWarnings("unchecked")
        private static MetadataValue<SingleUseObjectValueEntity> metadata(SingleUseObjectValueEntity value, long version,
                long created, int lifespanSeconds, int maxIdleSeconds) {
            return (MetadataValue<SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    MetadataValue.class.getClassLoader(), new Class<?>[] { MetadataValue.class },
                    (ignored, method, args) -> switch (method.getName()) {
                        case "getValue" -> value;
                        case "getVersion" -> version;
                        case "getCreated" -> created;
                        case "getLifespan" -> lifespanSeconds;
                        case "getMaxIdle" -> maxIdleSeconds;
                        case "getLastUsed" -> created;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
