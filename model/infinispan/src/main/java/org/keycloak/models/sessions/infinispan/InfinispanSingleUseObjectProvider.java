/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models.sessions.infinispan;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import org.keycloak.common.util.Time;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelException;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.session.RevokedTokenPersisterProvider;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;

import org.infinispan.Cache;
import org.infinispan.container.entries.CacheEntry;
import org.jboss.logging.Logger;

/**
 * TODO: Check if Boolean can be used as single-use cache argument instead of SingleUseObjectValueEntity. With respect to other single-use cache use cases like "Revoke Refresh Token" .
 * Also with respect to the usage of streams iterating over "actionTokens" cache (check there are no ClassCastExceptions when casting values directly to SingleUseObjectValueEntity)
 *
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class InfinispanSingleUseObjectProvider implements SingleUseObjectProvider {

    private static final Logger LOG = Logger.getLogger(InfinispanSingleUseObjectProvider.class);
    private static final int MAX_INSERT_ATTEMPTS = 5;

    private final KeycloakSession session;
    private final Cache<String, SingleUseObjectValueEntity> singleUseObjectCache;
    private final boolean persistRevokedTokens;
    private final InfinispanKeycloakTransaction tx;
    private final long tombstoneLifespanMillis;

    public InfinispanSingleUseObjectProvider(KeycloakSession session, Cache<String, SingleUseObjectValueEntity> singleUseObjectCache, boolean persistRevokedTokens, InfinispanKeycloakTransaction tx, long tombstoneLifespanMillis) {
        this.session = session;
        this.singleUseObjectCache = singleUseObjectCache;
        this.persistRevokedTokens = persistRevokedTokens;
        this.tx = tx;
        this.tombstoneLifespanMillis = tombstoneLifespanMillis;
    }

    @Override
    public void put(String key, long lifespanSeconds, Map<String, String> notes) {
        Objects.requireNonNull(key);
        if (lifespanSeconds <= 0) {
            throw new IllegalArgumentException("lifespanSeconds must be positive");
        }
        SingleUseObjectValueEntity tokenValue = new SingleUseObjectValueEntity(notes);
        tx.put(singleUseObjectCache, key, tokenValue, lifespanSeconds, TimeUnit.SECONDS);
        if (persistRevokedTokens && key.endsWith(REVOKED_KEY)) {
            if (!notes.isEmpty()) {
                throw new ModelException("Notes are not supported for revoked tokens");
            }
            session.getProvider(RevokedTokenPersisterProvider.class).revokeToken(key.substring(0, key.length() - REVOKED_KEY.length()), lifespanSeconds);
        }
    }

    @Override
    public Map<String, String> get(String key) {
        Objects.requireNonNull(key);
        if (persistRevokedTokens && key.endsWith(REVOKED_KEY)) {
            throw new ModelException("Revoked tokens can't be retrieved");
        }

        SingleUseObjectValueEntity singleUseObjectValueEntity = tx.get(singleUseObjectCache, key);
        return singleUseObjectValueEntity != null && !singleUseObjectValueEntity.isTombstone()
                ? singleUseObjectValueEntity.getNotes() : null;
    }

    @Override
    public Map<String, String> remove(String key) {
        Objects.requireNonNull(key);
        if (persistRevokedTokens && key.endsWith(REVOKED_KEY)) {
           throw new ModelException("Revoked tokens can't be removed");
        }

        var data = singleUseObjectCache.get(key);
        if (data == null || data.isTombstone()) {
            return null;
        }
        // The UUID makes this claim distinguishable from another caller's claim on retry.
        // Expiry bounds retention if cleanup is interrupted.
        var tombstone = SingleUseObjectValueEntity.tombstone();
        Map<String, String> result = singleUseObjectCache.replace(key, data, tombstone, tombstoneLifespanMillis, TimeUnit.MILLISECONDS)
                ? data.getNotes() : null;
        if (result != null) {
            // Ownership was decided by replace. Cleanup is best effort; expiry removes any leftover marker.
            CompletionStage<Boolean> cleanup;
            try {
                cleanup = singleUseObjectCache.removeAsync(key, tombstone);
            } catch (RuntimeException error) {
                LOG.warn("Failed to schedule cleanup of single-use object tombstone", error);
                return result;
            }
            cleanup.whenComplete((removed, error) -> {
                if (error != null) {
                    LOG.warn("Failed to clean up single-use object tombstone", error);
                }
            });
        }
        return result;
    }

    @Override
    public boolean replace(String key, Map<String, String> notes) {
        Objects.requireNonNull(key);
        if (persistRevokedTokens && key.endsWith(REVOKED_KEY)) {
            throw new ModelException("Revoked tokens can't be replaced");
        }

        CacheEntry<String, SingleUseObjectValueEntity> entry = singleUseObjectCache.getAdvancedCache().getCacheEntry(key);
        if (entry == null || entry.getValue() == null || entry.getValue().isTombstone()) {
            return false;
        }
        // Infinispan starts a lifespan passed to replace from this write. Pass the time still left
        // so the original deadline is kept. Zero and a negative value mean the cache default.
        long lifespanMillis = remainingLifespanMillis(entry.getLifespan(), entry.getCreated());
        return singleUseObjectCache.replace(key, entry.getValue(), new SingleUseObjectValueEntity(notes), lifespanMillis, TimeUnit.MILLISECONDS);
    }

    private static long remainingLifespanMillis(long lifespanMillis, long createdMillis) {
        if (lifespanMillis < 0) {
            return -1L;
        }
        long remaining = createdMillis + lifespanMillis - Time.currentTimeMillis();
        return Math.max(remaining, 1L);
    }

    @Override
    public boolean putIfAbsent(String key, long lifespanInSeconds) {
        Objects.requireNonNull(key);
        if (lifespanInSeconds <= 0) {
            throw new IllegalArgumentException("lifespanInSeconds must be positive");
        }
        SingleUseObjectValueEntity tokenValue = new SingleUseObjectValueEntity(null);
        boolean inserted = false;
        for (int attempt = 0; attempt < MAX_INSERT_ATTEMPTS; attempt++) {
            SingleUseObjectValueEntity existing = singleUseObjectCache.putIfAbsent(key, tokenValue, lifespanInSeconds, TimeUnit.SECONDS);
            if (existing == null) {
                inserted = true;
                break;
            }
            if (!existing.isTombstone()) {
                break;
            }
            if (singleUseObjectCache.replace(key, existing, tokenValue, lifespanInSeconds, TimeUnit.SECONDS)) {
                inserted = true;
                break;
            }
            // The marker changed while replacing it. Retry to distinguish an absent key from a live value.
        }
        if (persistRevokedTokens && key.endsWith(REVOKED_KEY)) {
            session.getProvider(RevokedTokenPersisterProvider.class).revokeToken(key.substring(0, key.length() - REVOKED_KEY.length()), lifespanInSeconds);
        }
        return inserted;
    }

    @Override
    public boolean contains(String key) {
        Objects.requireNonNull(key);
        var data = singleUseObjectCache.get(key);
        return data != null && !data.isTombstone();
    }

    @Override
    public void close() {

    }
}
