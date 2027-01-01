/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.keys.infinispan;

import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.PublicKeysWrapper;
import org.keycloak.keys.PublicKeyLoader;

import org.infinispan.Cache;
import org.infinispan.configuration.cache.Configuration;
import org.infinispan.configuration.cache.ConfigurationBuilder;
import org.infinispan.configuration.global.GlobalConfigurationBuilder;
import org.infinispan.eviction.EvictionStrategy;
import org.infinispan.manager.DefaultCacheManager;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class InfinispanKeyStorageProviderTest {

    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    // one cache manager for the class: a second one cannot enable the same JMX domain
    static final Cache<String, PublicKeysEntry> keys = getKeysCache();
    Map<String, FutureTask<PublicKeysEntry>> tasksInProgress = new ConcurrentHashMap<>();
    int minTimeBetweenRequests = 10;
    int maxCacheTime = 600;

    @Before
    public void before() {
        Time.setOffset(0);
    }

    @After
    public void after() {
        Time.setOffset(0);
    }

    @Test
    public void testConcurrency() throws Exception {
        // Just one thread will execute the task
        List<Thread> threads = new LinkedList<>();
        for (int i=0 ; i<10 ; i++) {
            Thread t = new Thread(new SampleWorker("model1"));
            threads.add(t);
        }
        startAndJoinAll(threads);
        Assert.assertEquals(counters.get("model1").get(), 1);
        threads.clear();

        // model1 won't be executed due to lastRequestTime. model2 will be executed just with one thread
        for (int i=0 ; i<10 ; i++) {
            Thread t = new Thread(new SampleWorker("model1"));
            threads.add(t);
        }
        for (int i=0 ; i<10 ; i++) {
            Thread t = new Thread(new SampleWorker("model2"));
            threads.add(t);
        }
        startAndJoinAll(threads);
        Assert.assertEquals(counters.get("model1").get(), 1);
        Assert.assertEquals(counters.get("model2").get(), 1);
        threads.clear();

        // Increase time offset
        Time.setOffset(20);

        // Time updated. So another thread should successfully run loader for both model1 and model2
        for (int i=0 ; i<10 ; i++) {
            Thread t = new Thread(new SampleWorker("model1"));
            threads.add(t);
        }
        for (int i=0 ; i<10 ; i++) {
            Thread t = new Thread(new SampleWorker("model2"));
            threads.add(t);
        }
        startAndJoinAll(threads);
        Assert.assertEquals(counters.get("model1").get(), 2);
        Assert.assertEquals(counters.get("model2").get(), 2);
        threads.clear();
    }


    @Test
    public void testExpiredEntryIsNotUsedWhenReloadIsThrottled() {
        // the peer publishes its keys as valid for 5 seconds, less than minTimeBetweenRequests
        ExpiringLoader loader = new ExpiringLoader(5000);
        InfinispanPublicKeyStorageProvider provider = provider();

        Assert.assertNotNull(provider.getPublicKey("expiring", "kid1", null, loader));
        Assert.assertEquals(1, loader.counter.get());

        // the validity has passed, but the reload is still throttled
        Time.setOffset(6);
        Assert.assertEquals(Collections.emptyList(), provider.getKeys("expiring", loader));
        Assert.assertNull(provider.getPublicKey("expiring", "kid1", null, loader));
        Assert.assertNull(provider.getFirstPublicKey("expiring", kid("kid1"), loader));
        Assert.assertEquals("the reload is throttled, so nothing was fetched", 1, loader.counter.get());
    }

    @Test
    public void testEntryIsExpiredAtTheExactDeadline() {
        ExpiringLoader loader = new ExpiringLoader(5000);
        InfinispanPublicKeyStorageProvider provider = provider();

        Assert.assertNotNull(provider.getPublicKey("deadline", "kid1", null, loader));

        // the deadline is reached within the same second it was set to, and the reload is still throttled
        Time.setOffset(5);
        Assert.assertEquals(Collections.emptyList(), provider.getKeys("deadline", loader));
        Assert.assertNull(provider.getPublicKey("deadline", "kid1", null, loader));
        Assert.assertNull(provider.getFirstPublicKey("deadline", kid("kid1"), loader));
        Assert.assertEquals(1, loader.counter.get());
    }

    @Test
    public void testCacheLifespanIsTheRemainingValidity() {
        InfinispanPublicKeyStorageProvider provider = provider();

        // validity longer than the minimum time between requests: cached for the remaining validity, not the absolute timestamp
        provider.getPublicKey("lifespan-long", "kid1", null, new ExpiringLoader(60000));
        long lifespan = keys.getAdvancedCache().getCacheEntry("lifespan-long").getLifespan();
        Assert.assertTrue("lifespan " + lifespan, lifespan > 50000 && lifespan <= 60000);

        // shorter validity or already expired: cached at least for the minimum time between requests
        provider.getPublicKey("lifespan-short", "kid1", null, new ExpiringLoader(2000));
        Assert.assertEquals(minTimeBetweenRequests * 1000L, keys.getAdvancedCache().getCacheEntry("lifespan-short").getLifespan());
        provider.getPublicKey("lifespan-expired", "kid1", null, new ExpiringLoader(-5000));
        Assert.assertEquals(minTimeBetweenRequests * 1000L, keys.getAdvancedCache().getCacheEntry("lifespan-expired").getLifespan());
    }

    @Test
    public void testEntryExpiredOnArrivalIsNotUsed() {
        // the peer keeps serving a document whose validity has already passed
        ExpiringLoader loader = new ExpiringLoader(-5000);
        InfinispanPublicKeyStorageProvider provider = provider();

        Assert.assertNull(provider.getPublicKey("expired", "kid1", null, loader));

        Time.setOffset(20);
        Assert.assertNull(provider.getFirstPublicKey("expired", kid("kid1"), loader));

        Time.setOffset(40);
        Assert.assertEquals(Collections.emptyList(), provider.getKeys("expired", loader));

        Assert.assertEquals("every lookup reloaded, none of them was throttled", 3, loader.counter.get());
    }

    private InfinispanPublicKeyStorageProvider provider() {
        return new InfinispanPublicKeyStorageProvider(null, keys, tasksInProgress, minTimeBetweenRequests, maxCacheTime);
    }

    private static Predicate<KeyWrapper> kid(String kid) {
        return k -> kid.equals(k.getKid());
    }

    // loader of a single key that the peer publishes as valid until now plus the given amount of milliseconds
    private static class ExpiringLoader implements PublicKeyLoader {

        private final long validityMillis;
        private final AtomicInteger counter = new AtomicInteger(0);

        private ExpiringLoader(long validityMillis) {
            this.validityMillis = validityMillis;
        }

        @Override
        public PublicKeysWrapper loadKeys() {
            counter.incrementAndGet();
            KeyWrapper key = new KeyWrapper();
            key.setKid("kid1");
            key.setAlgorithm("RS256");
            return new PublicKeysWrapper(Collections.singletonList(key), Time.currentTimeMillis() + validityMillis);
        }
    }

    private void startAndJoinAll(List<Thread> threads) throws Exception {
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
    }


    private class SampleWorker implements Runnable {


        private final String modelKey;

        private SampleWorker(String modelKey) {
            this.modelKey = modelKey;
        }

        @Override
        public void run() {
            InfinispanPublicKeyStorageProvider provider = new InfinispanPublicKeyStorageProvider(null, keys, tasksInProgress, minTimeBetweenRequests, maxCacheTime);
            provider.getPublicKey(modelKey, "kid1", null, new SampleLoader(modelKey));
        }

    }


    private class SampleLoader implements PublicKeyLoader {

        private final String modelKey;

        private SampleLoader(String modelKey) {
            this.modelKey = modelKey;
        }

        @Override
        public PublicKeysWrapper loadKeys() throws Exception {
            counters.putIfAbsent(modelKey, new AtomicInteger(0));
            AtomicInteger currentCounter = counters.get(modelKey);

            currentCounter.incrementAndGet();
            return PublicKeysWrapper.EMPTY;
        }
    }


    protected static Cache<String, PublicKeysEntry> getKeysCache() {
        GlobalConfigurationBuilder gcb = new GlobalConfigurationBuilder();
        gcb.jmx().domain(InfinispanConnectionProvider.JMX_DOMAIN).enable();
        DefaultCacheManager cacheManager = new DefaultCacheManager(gcb.build());

        ConfigurationBuilder cb = new ConfigurationBuilder();
        cb.memory()
                .whenFull(EvictionStrategy.REMOVE)
                .maxCount(InfinispanConnectionProvider.KEYS_CACHE_DEFAULT_MAX);
        cb.statistics().enabled(true);
        Configuration cfg = cb.build();
        cacheManager.defineConfiguration(InfinispanConnectionProvider.KEYS_CACHE_NAME, cfg);

        return cacheManager.getCache(InfinispanConnectionProvider.KEYS_CACHE_NAME);
    }
}
