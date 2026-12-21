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

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.keycloak.models.cache.infinispan.entities.AbstractRevisioned;
import org.keycloak.models.cache.infinispan.entities.Revisioned;
import org.keycloak.models.cache.infinispan.events.InvalidationEvent;

import org.infinispan.Cache;
import org.infinispan.cache.impl.AbstractDelegatingCache;
import org.infinispan.configuration.cache.ConfigurationBuilder;
import org.infinispan.manager.DefaultCacheManager;
import org.infinispan.manager.EmbeddedCacheManager;
import org.infinispan.transaction.LockingMode;
import org.infinispan.transaction.TransactionMode;
import org.infinispan.transaction.lookup.EmbeddedTransactionManagerLookup;
import org.jboss.logging.Logger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

/**
 * Tests that {@link CacheManager} does not cache stale entries that were loaded before an invalidation or a clear.
 * The {@link UpdateCounter} is the only notion of time, so the interleavings can be driven deterministically.
 */
public class CacheManagerTest {

    private static final String ID = "id";

    private EmbeddedCacheManager ecm;
    private Cache<String, Revisioned> cache;
    private Cache<String, Long> revisions;

    @Before
    public void setUp() {
        ecm = new DefaultCacheManager();
        ConfigurationBuilder data = new ConfigurationBuilder();
        ecm.defineConfiguration("data", data.build());
        ConfigurationBuilder rev = new ConfigurationBuilder();
        rev.invocationBatching().enable().transaction().transactionMode(TransactionMode.TRANSACTIONAL)
                .transactionManagerLookup(new EmbeddedTransactionManagerLookup())
                .lockingMode(LockingMode.PESSIMISTIC);
        ecm.defineConfiguration("revisions", rev.build());
        cache = ecm.getCache("data");
        revisions = ecm.getCache("revisions");
    }

    @After
    public void tearDown() {
        ecm.stop();
    }

    @Test
    public void addRevisionedCachesWhenNothingHappened() {
        TestCacheManager manager = new TestCacheManager(cache, revisions);
        long startup = manager.getCurrentCounter();
        long loaded = manager.getCurrentRevision(ID);

        manager.addRevisioned(new Item(loaded, ID, 1), startup);

        Assert.assertNotNull(manager.get(ID, Item.class));
    }

    @Test
    public void clearFencesInFlightInsert() {
        TestCacheManager manager = new TestCacheManager(cache, revisions);
        long startup = manager.getCurrentCounter();
        long loaded = manager.getCurrentRevision(ID);

        manager.clear();
        manager.addRevisioned(new Item(loaded, ID, 1), startup);

        Assert.assertNull(manager.get(ID, Item.class));
    }

    @Test
    public void clearFencesInFlightInsertWithExistingRevision() {
        TestCacheManager manager = new TestCacheManager(cache, revisions);
        manager.invalidateObject(ID);
        long startup = manager.getCurrentCounter();
        long loaded = manager.getCurrentRevision(ID);

        manager.clear();
        manager.addRevisioned(new Item(loaded, ID, 1), startup);

        Assert.assertNull(manager.get(ID, Item.class));
    }

    @Test
    public void clearIssuedDuringAddRevisionedWaitsAndFencesInsert() throws Exception {
        // a clear() is issued while addRevisioned() is between reading the counter and writing the revision
        TestCacheManager[] holder = new TestCacheManager[1];
        Thread[] clearer = new Thread[1];
        Cache<String, Long> hooked = new HookedRevisions(revisions, () -> {
            clearer[0] = new Thread(() -> holder[0].clear());
            clearer[0].start();
            awaitWaiting(clearer[0]);
            Assert.assertTrue("clear() must wait for the in-flight insert", clearer[0].isAlive());
        });
        TestCacheManager manager = holder[0] = new TestCacheManager(cache, hooked);

        long startup = manager.getCurrentCounter();
        long loaded = manager.getCurrentRevision(ID);
        manager.addRevisioned(new Item(loaded, ID, 1), startup);
        clearer[0].join(10_000);
        Assert.assertFalse(clearer[0].isAlive());

        // the insert completed before the clear, which then wiped it
        Assert.assertNull(manager.get(ID, Item.class));

        // a second in-flight load from before the clear is fenced
        manager.addRevisioned(new Item(loaded, ID, 1), startup);
        Assert.assertNull(manager.get(ID, Item.class));

        // a load started after the clear is cached
        long newStartup = manager.getCurrentCounter();
        manager.addRevisioned(new Item(manager.getCurrentRevision(ID), ID, 2), newStartup);
        Assert.assertNotNull(manager.get(ID, Item.class));
    }

    @Test
    public void invalidationBetweenCounterReadAndRevisionWriteFencesInsert() {
        TestCacheManager[] holder = new TestCacheManager[1];
        Cache<String, Long> hooked = new HookedRevisions(revisions, () -> holder[0].invalidateObject(ID));
        TestCacheManager manager = holder[0] = new TestCacheManager(cache, hooked);

        long startup = manager.getCurrentCounter();
        long loaded = manager.getCurrentRevision(ID);
        manager.addRevisioned(new Item(loaded, ID, 1), startup);

        Assert.assertNull(manager.get(ID, Item.class));
    }

    @Test
    public void clearWaitsForInFlightRevisionPublication() throws Exception {
        // a bump has taken its counter value, a load starts, and a clear is issued before the bump publishes its revision
        TestCacheManager[] holder = new TestCacheManager[1];
        long[] startup = new long[1];
        long[] loaded = new long[1];
        Thread[] clearer = new Thread[1];
        Cache<String, Long> hooked = new HookedRevisions(revisions, null) {
            private boolean fired;

            @Override
            public Long merge(String key, Long value, BiFunction<? super Long, ? super Long, ? extends Long> remapping) {
                if (!fired) {
                    fired = true;
                    startup[0] = holder[0].getCurrentCounter();
                    loaded[0] = holder[0].getCurrentRevision(ID);
                    clearer[0] = new Thread(() -> holder[0].clear());
                    clearer[0].start();
                    awaitWaiting(clearer[0]);
                    Assert.assertTrue("clear() must wait for the in-flight publication", clearer[0].isAlive());
                }
                return super.merge(key, value, remapping);
            }
        };
        TestCacheManager manager = holder[0] = new TestCacheManager(cache, hooked);

        manager.invalidateObject(ID);
        clearer[0].join(10_000);
        Assert.assertFalse(clearer[0].isAlive());

        manager.addRevisioned(new Item(loaded[0], ID, 1), startup[0]);

        Assert.assertNull(manager.get(ID, Item.class));
    }

    private static void awaitWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }

    @Test
    public void bumpNeverLowersRevision() {
        TestCacheManager manager = new TestCacheManager(cache, revisions);
        revisions.put(ID, 100L);

        manager.invalidateObject(ID);

        Assert.assertEquals(100L, manager.getCurrentRevision(ID));
    }

    /**
     * Manual stress test, not run in CI. Writers change a value and invalidate (or clear) while loaders cache the value.
     * Once all threads have finished, no cached entry may differ from the latest value.
     */
    @Ignore("Manual stress test")
    @Test
    public void stressInvalidationsAndClears() throws Exception {
        final int ids = 8;
        final int writers = 4;
        final int loaders = 8;
        final long durationMs = Long.getLong("stress.duration.ms", 30_000);
        TestCacheManager manager = new TestCacheManager(cache, revisions);
        AtomicIntegerArray db = new AtomicIntegerArray(ids);
        AtomicBoolean running = new AtomicBoolean(true);
        ExecutorService executor = Executors.newFixedThreadPool(writers + loaders);
        Throwable[] failure = new Throwable[1];

        Consumer<Runnable> loop = body -> executor.submit(() -> {
            try {
                while (running.get()) {
                    body.run();
                }
            } catch (Throwable t) {
                failure[0] = t;
                running.set(false);
            }
        });

        for (int i = 0; i < writers; i++) {
            loop.accept(() -> {
                int idx = (int) (Math.random() * ids);
                db.incrementAndGet(idx);
                if (Math.random() < 0.05) {
                    manager.clear();
                } else {
                    manager.invalidateObject("id" + idx);
                }
            });
        }
        for (int i = 0; i < loaders; i++) {
            loop.accept(() -> {
                int idx = (int) (Math.random() * ids);
                String id = "id" + idx;
                long startup = manager.getCurrentCounter();
                long loaded = manager.getCurrentRevision(id);
                int value = db.get(idx);
                manager.addRevisioned(new Item(loaded, id, value), startup);
            });
        }

        Thread.sleep(durationMs);
        running.set(false);
        executor.shutdown();
        Assert.assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }

        for (int idx = 0; idx < ids; idx++) {
            Item item = manager.get("id" + idx, Item.class);
            if (item != null) {
                Assert.assertEquals("stale entry for id" + idx, db.get(idx), item.value);
            }
        }
    }

    private static class Item extends AbstractRevisioned {
        private final int value;

        Item(long revision, String id, int value) {
            super(revision, id);
            this.value = value;
        }
    }

    private static class TestCacheManager extends CacheManager {
        private static final Logger logger = Logger.getLogger(TestCacheManager.class);

        TestCacheManager(Cache<String, Revisioned> cache, Cache<String, Long> revisions) {
            super(cache, revisions);
        }

        @Override
        protected Logger getLogger() {
            return logger;
        }

        @Override
        protected void addInvalidationsFromEvent(InvalidationEvent event, Set<String> invalidations) {
        }
    }

    /** Runs a hook once, right before the first {@code putIfAbsent}, to force a specific interleaving. */
    static class HookedRevisions extends AbstractDelegatingCache<String, Long> {
        private final Runnable hook;
        private boolean fired;

        HookedRevisions(Cache<String, Long> delegate, Runnable hook) {
            super(delegate);
            this.hook = hook;
        }

        @Override
        public Long putIfAbsent(String key, Long value) {
            if (hook != null && !fired) {
                fired = true;
                hook.run();
            }
            return super.putIfAbsent(key, value);
        }
    }
}
