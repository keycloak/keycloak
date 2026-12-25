/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models.sessions.infinispan.remote;

import java.lang.invoke.MethodHandles;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.keycloak.common.util.Time;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.models.sessions.infinispan.remote.transaction.SingleUseObjectTransaction;

import org.infinispan.client.hotrod.Flag;
import org.infinispan.client.hotrod.MetadataValue;
import org.infinispan.client.hotrod.RemoteCache;
import org.infinispan.client.hotrod.exceptions.HotRodClientException;
import org.jboss.logging.Logger;

public class RemoteInfinispanSingleUseObjectProvider implements SingleUseObjectProvider {

    private static final long TOMBSTONE_LIFESPAN_SECONDS = 60;
    private static final int MAX_INSERT_ATTEMPTS = 5;

    private final static Logger logger = Logger.getLogger(MethodHandles.lookup().lookupClass());
    public static final SingleUseObjectValueEntity REVOKED_TOKEN_VALUE = new SingleUseObjectValueEntity(Collections.emptyMap());

    private final SingleUseObjectTransaction transaction;
    private final RevokeTokenConsumer revokeTokenConsumer;

    public RemoteInfinispanSingleUseObjectProvider(SingleUseObjectTransaction transaction, RevokeTokenConsumer revokeTokenConsumer) {
        this.transaction = Objects.requireNonNull(transaction);
        this.revokeTokenConsumer = Objects.requireNonNull(revokeTokenConsumer);

    }

    @Override
    public void put(String key, long lifespanSeconds, Map<String, String> notes) {
        Objects.requireNonNull(key);
        if (lifespanSeconds <= 0) {
            throw new IllegalArgumentException("lifespanSeconds must be positive");
        }
        if (key.endsWith(REVOKED_KEY)) {
            revokeToken(key, lifespanSeconds);
            return;
        }
        transaction.put(key, wrap(notes), lifespanSeconds, TimeUnit.SECONDS);
    }

    @Override
    public Map<String, String> get(String key) {
        Objects.requireNonNull(key);
        return unwrap(transaction.get(key));
    }

    @Override
    public Map<String, String> remove(String key) {
        Objects.requireNonNull(key);
        try {
            var data = transaction.getCache().getWithMetadata(key);
            if (data == null || data.getValue().isTombstone()) {
                return null;
            }
            // Hot Rod's removeWithVersion uses a conditional remove internally; a topology retry can report
            // success for another caller's removal. A unique non-null replacement identifies this claim.
            var tombstone = SingleUseObjectValueEntity.tombstone();
            return transaction.getCache().replaceWithVersion(key, tombstone, data.getVersion(),
                    TOMBSTONE_LIFESPAN_SECONDS, TimeUnit.SECONDS, 0, TimeUnit.SECONDS)
                    ? data.getValue().getNotes() : null;
        } catch (HotRodClientException re) {
            // No need to retry. The hotrod (remoteCache) has some retries in itself in case of some random network error happened.
            // In case of lock conflict, we don't want to retry anyway as there was likely an attempt to remove the code from different place.
            logger.debugf(re, "Failed when removing code %s", key);
            return null;
        }
    }

    @Override
    public boolean replace(String key, Map<String, String> notes) {
        Objects.requireNonNull(key);
        var data = transaction.getCache().getWithMetadata(key);
        if (data == null || data.getValue().isTombstone()) {
            return false;
        }
        // HotRod lifespan 0 means the cache default, and a negative lifespan means immortal.
        long maxIdleSeconds = data.getMaxIdle() > 0 ? data.getMaxIdle() : -1L;
        return transaction.getCache().replaceWithVersion(key, wrap(notes), data.getVersion(),
                remainingLifespanMillis(data), TimeUnit.MILLISECONDS, maxIdleSeconds, TimeUnit.SECONDS);
    }

    private static long remainingLifespanMillis(MetadataValue<?> data) {
        int lifespanSeconds = data.getLifespan();
        if (lifespanSeconds < 0) {
            return -1L;
        }
        long remaining = data.getCreated() + TimeUnit.SECONDS.toMillis(lifespanSeconds) - Time.currentTimeMillis();
        return Math.max(remaining, 1L);
    }

    @Override
    public boolean putIfAbsent(String key, long lifespanInSeconds) {
        Objects.requireNonNull(key);
        if (lifespanInSeconds <= 0) {
            throw new IllegalArgumentException("lifespanInSeconds must be positive");
        }
        try {
            var tokenValue = wrap(null);
            boolean result = false;
            for (int attempt = 0; attempt < MAX_INSERT_ATTEMPTS; attempt++) {
                var existing = withReturnValue().putIfAbsent(key, tokenValue, lifespanInSeconds, TimeUnit.SECONDS);
                if (existing == null) {
                    result = true;
                    break;
                }
                if (!existing.isTombstone()) {
                    break;
                }
                var data = transaction.getCache().getWithMetadata(key);
                if (data == null) {
                    continue;
                }
                if (!data.getValue().isTombstone()) {
                    break;
                }
                if (transaction.getCache().replaceWithVersion(key, tokenValue, data.getVersion(),
                        lifespanInSeconds, TimeUnit.SECONDS, 0, TimeUnit.SECONDS)) {
                    result = true;
                    break;
                }
                // The marker changed while replacing it. Retry to distinguish an absent key from a live value.
            }
            if (key.endsWith(REVOKED_KEY)) {
                revokeToken(key, lifespanInSeconds);
            }
            return result;
        } catch (HotRodClientException re) {
            // No need to retry. The hotrod (remoteCache) has some retries in itself in case of some random network error happened.
            // In case of lock conflict, we don't want to retry anyway as there was likely an attempt to use the token from different place.
            logger.debugf(re, "Failed when adding token %s", key);
            return false;
        }
    }

    @Override
    public boolean contains(String key) {
        Objects.requireNonNull(key);
        var data = transaction.getCache().get(key);
        return data != null && !data.isTombstone();
    }

    @Override
    public void close() {

    }

    private RemoteCache<String, SingleUseObjectValueEntity> withReturnValue() {
        return transaction.getCache().withFlags(Flag.FORCE_RETURN_VALUE);
    }

    private void revokeToken(String key, long lifespanSeconds) {
        transaction.put(key, REVOKED_TOKEN_VALUE, lifespanSeconds, TimeUnit.SECONDS);
        var token = key.substring(0, key.length() - REVOKED_KEY.length());
        revokeTokenConsumer.onTokenRevoke(token, lifespanSeconds);
    }

    private static Map<String, String> unwrap(SingleUseObjectValueEntity entity) {
        return entity == null || entity.isTombstone() ? null : entity.getNotes();
    }

    private static SingleUseObjectValueEntity wrap(Map<String, String> notes) {
        return new SingleUseObjectValueEntity(notes);
    }

    public interface RevokeTokenConsumer {
        void onTokenRevoke(String token, long lifespanSeconds);
    }
}
