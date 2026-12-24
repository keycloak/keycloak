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

package org.keycloak.cluster.infinispan;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.keycloak.cluster.ClusterEvent;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.connections.infinispan.NodeInfo;
import org.keycloak.models.cache.infinispan.ClearCacheEvent;

import org.infinispan.Cache;
import org.infinispan.configuration.cache.ConfigurationBuilder;
import org.infinispan.manager.DefaultCacheManager;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class InfinispanClusterProviderRetryTest {

    @Test
    public void failedEventDeliveryIsRetried() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (var cacheManager = new DefaultCacheManager()) {
            cacheManager.defineConfiguration(InfinispanConnectionProvider.WORK_CACHE_NAME, new ConfigurationBuilder().build());
            Cache<String, Object> workCache = cacheManager.getCache(InfinispanConnectionProvider.WORK_CACHE_NAME);

            var cp = new InfinispanClusterProvider(0, new NodeInfo("test-node", null, "test-cluster"), workCache, executor, 100);
            workCache.addListener(cp.new CacheEntryListener());

            var calls = new AtomicInteger();
            var delivered = new CountDownLatch(1);
            cp.registerListener("test-key", event -> {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("simulated delivery failure");
                }
                delivered.countDown();
            });

            assertThrows(RuntimeException.class, () -> cp.notify("test-key", ClearCacheEvent.getInstance(), false));

            assertTrue("event should be redelivered", delivered.await(10, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void nonCacheEventFailureIsNotRetried() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (var cacheManager = new DefaultCacheManager()) {
            cacheManager.defineConfiguration(InfinispanConnectionProvider.WORK_CACHE_NAME, new ConfigurationBuilder().build());
            Cache<String, Object> workCache = cacheManager.getCache(InfinispanConnectionProvider.WORK_CACHE_NAME);

            var cp = new InfinispanClusterProvider(0, new NodeInfo("test-node", null, "test-cluster"), workCache, executor, 100);
            workCache.addListener(cp.new CacheEntryListener());

            var calls = new AtomicInteger();
            cp.registerListener("test-key", event -> {
                calls.incrementAndGet();
                throw new IllegalStateException("simulated delivery failure");
            });

            assertThrows(RuntimeException.class, () -> cp.notify("test-key", new ClusterEvent() {
            }, false));
            assertEquals(1, calls.get());
        } finally {
            executor.shutdownNow();
        }
    }
}
