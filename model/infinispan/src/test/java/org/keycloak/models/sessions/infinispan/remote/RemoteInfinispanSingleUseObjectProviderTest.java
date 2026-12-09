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

import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.models.sessions.infinispan.remote.transaction.SingleUseObjectTransaction;

import org.infinispan.client.hotrod.MetadataValue;
import org.infinispan.client.hotrod.RemoteCache;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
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

        @SuppressWarnings("unchecked")
        private static MetadataValue<SingleUseObjectValueEntity> metadata(SingleUseObjectValueEntity value, long version) {
            return (MetadataValue<SingleUseObjectValueEntity>) Proxy.newProxyInstance(
                    MetadataValue.class.getClassLoader(), new Class<?>[] { MetadataValue.class },
                    (ignored, method, args) -> switch (method.getName()) {
                        case "getValue" -> value;
                        case "getVersion" -> version;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
