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

package org.keycloak.models.sessions.infinispan;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.keycloak.marshalling.KeycloakModelSchema;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;

import org.infinispan.commons.api.BasicCache;
import org.infinispan.protostream.ProtobufUtil;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class InfinispanSingleUseObjectProviderTest {

    @Test
    public void staleContenderCannotClaimDuringConditionalRemoveRetry() throws Exception {
        Map<String, String> notes = Map.of("code", "value");
        BasicCache<String, SingleUseObjectValueEntity> retryingCache = retryingCache(new SingleUseObjectValueEntity(notes));
        InfinispanSingleUseObjectProvider first = provider(retryingCache);
        InfinispanSingleUseObjectProvider second = provider(retryingCache);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Map<String, String>> firstResult = executor.submit(() -> first.remove("key"));
            Future<Map<String, String>> secondResult = executor.submit(() -> second.remove("key"));
            Map<String, String> a = firstResult.get(10, TimeUnit.SECONDS);
            Map<String, String> b = secondResult.get(10, TimeUnit.SECONDS);
            assertTrue("Exactly one contender must claim the value", (a == null) != (b == null));
            assertEquals(notes, a == null ? b : a);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void successfulClaimDoesNotWaitForCleanup() {
        CompletableFuture<Boolean> cleanup = new CompletableFuture<>();
        Map<String, String> notes = Map.of("code", "value");
        BasicCache<String, SingleUseObjectValueEntity> cache = cleanupCache(notes, cleanup, false);

        assertEquals(notes, provider(cache).remove("key"));
        assertFalse(cleanup.isDone());
        cleanup.completeExceptionally(new IllegalStateException("topology changed"));
    }

    @Test
    public void successfulClaimSurvivesCleanupSchedulingFailure() {
        Map<String, String> notes = Map.of("code", "value");
        BasicCache<String, SingleUseObjectValueEntity> cache = cleanupCache(notes, null, true);

        assertEquals(notes, provider(cache).remove("key"));
    }

    @Test
    public void equalNotesDoNotMakeDistinctValuesEqual() {
        Map<String, String> notes = Map.of("code", "value");
        assertNotEquals(new SingleUseObjectValueEntity(notes), new SingleUseObjectValueEntity(notes));
        assertNotEquals(SingleUseObjectValueEntity.tombstone(), SingleUseObjectValueEntity.tombstone());
    }

    @Test
    public void tombstoneUuidSurvivesMarshalling() throws Exception {
        var context = ProtobufUtil.newSerializationContext();
        KeycloakModelSchema.INSTANCE.registerSchema(context);
        KeycloakModelSchema.INSTANCE.registerMarshallers(context);
        var tombstone = SingleUseObjectValueEntity.tombstone();
        byte[] bytes = ProtobufUtil.toByteArray(context, tombstone);
        var restored = ProtobufUtil.fromByteArray(context, bytes, SingleUseObjectValueEntity.class);
        assertEquals(tombstone, restored);
        assertTrue(restored.isTombstone());
        assertTrue(restored.toString().contains(tombstone.getId()));
    }

    @Test
    public void putIfAbsentRetriesWhenTombstoneDisappears() {
        RetryInsertCache cache = new RetryInsertCache(null);
        assertTrue(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(2, cache.attempts.get());
        assertTrue(provider(cache.proxy()).contains("key"));
    }

    @Test
    public void putIfAbsentDoesNotReplaceCompetingLiveValue() {
        var competingValue = new SingleUseObjectValueEntity(Map.of("other", "value"));
        RetryInsertCache cache = new RetryInsertCache(competingValue);
        assertFalse(provider(cache.proxy()).putIfAbsent("key", 60));
        assertEquals(2, cache.attempts.get());
        assertEquals(competingValue, cache.value.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void putIfAbsentFailsClosedAfterRepeatedTombstoneChanges() {
        AtomicInteger attempts = new AtomicInteger();
        var tombstone = SingleUseObjectValueEntity.tombstone();
        BasicCache<String, SingleUseObjectValueEntity> cache = (BasicCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                BasicCache.class.getClassLoader(), new Class<?>[] { BasicCache.class }, (ignored, method, args) -> {
                    if (method.getName().equals("putIfAbsent")) {
                        attempts.incrementAndGet();
                        return tombstone;
                    }
                    if (method.getName().equals("replace")) {
                        return false;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        assertFalse(provider(cache).putIfAbsent("key", 60));
        assertEquals(5, attempts.get());
    }

    private static InfinispanSingleUseObjectProvider provider(BasicCache<String, SingleUseObjectValueEntity> cache) {
        return new InfinispanSingleUseObjectProvider(null, cache, false, new InfinispanKeycloakTransaction(), 1234);
    }

    @SuppressWarnings("unchecked")
    private static BasicCache<String, SingleUseObjectValueEntity> retryingCache(
            SingleUseObjectValueEntity initialValue) {
        AtomicReference<SingleUseObjectValueEntity> value = new AtomicReference<>(initialValue);
        CountDownLatch bothRead = new CountDownLatch(2);
        return (BasicCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                BasicCache.class.getClassLoader(), new Class<?>[] { BasicCache.class }, (proxy, method, args) -> {
                    if (method.getName().equals("get") && args.length == 1) {
                        var read = value.get();
                        bothRead.countDown();
                        if (!bothRead.await(10, TimeUnit.SECONDS)) {
                            throw new AssertionError("Both contenders did not read the value");
                        }
                        return read;
                    }
                    if (method.getName().equals("replace") && args.length == 5) {
                        assertEquals(1234L, args[3]);
                        assertEquals(TimeUnit.MILLISECONDS, args[4]);
                        return value.compareAndSet((SingleUseObjectValueEntity) args[1],
                                (SingleUseObjectValueEntity) args[2]);
                    }
                    if (method.getName().equals("removeAsync") && args.length == 2) {
                        // Model the false success of a conditional remove retried after another caller removed the entry.
                        return CompletableFuture.completedFuture(value.get() == null
                                || value.compareAndSet((SingleUseObjectValueEntity) args[1], null));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @SuppressWarnings("unchecked")
    private static BasicCache<String, SingleUseObjectValueEntity> cleanupCache(Map<String, String> notes,
            CompletableFuture<Boolean> cleanup, boolean failToSchedule) {
        var value = new SingleUseObjectValueEntity(notes);
        return (BasicCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                BasicCache.class.getClassLoader(), new Class<?>[] { BasicCache.class }, (ignored, method, args) -> {
                    if (method.getName().equals("get")) {
                        return value;
                    }
                    if (method.getName().equals("replace")) {
                        return true;
                    }
                    if (method.getName().equals("removeAsync")) {
                        if (failToSchedule) {
                            throw new IllegalStateException("topology changed");
                        }
                        return cleanup;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class RetryInsertCache {
        private final AtomicInteger attempts = new AtomicInteger();
        private final AtomicReference<SingleUseObjectValueEntity> value = new AtomicReference<>(SingleUseObjectValueEntity.tombstone());
        private final SingleUseObjectValueEntity afterTombstone;
        private final BasicCache<String, SingleUseObjectValueEntity> proxy;

        @SuppressWarnings("unchecked")
        private RetryInsertCache(SingleUseObjectValueEntity afterTombstone) {
            this.afterTombstone = afterTombstone;
            proxy = (BasicCache<String, SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    BasicCache.class.getClassLoader(), new Class<?>[] { BasicCache.class }, (ignored, method, args) -> {
                        if (method.getName().equals("putIfAbsent")) {
                            if (attempts.incrementAndGet() == 1) {
                                var tombstone = value.getAndSet(this.afterTombstone);
                                return tombstone;
                            }
                            var existing = value.get();
                            if (existing == null) {
                                value.set((SingleUseObjectValueEntity) args[1]);
                            }
                            return existing;
                        }
                        if (method.getName().equals("replace")) {
                            return false;
                        }
                        if (method.getName().equals("get")) {
                            return value.get();
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }

        private BasicCache<String, SingleUseObjectValueEntity> proxy() {
            return proxy;
        }
    }

}
