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

package org.keycloak.singleobject.jpa;

import java.util.Map;
import java.util.Objects;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import org.keycloak.common.util.Time;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.util.JpaUtils;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.SingleUseObjectProvider;

/**
 * JPA-based {@link SingleUseObjectProvider} that stores single-use objects in a relational database.
 * <p>
 * Expired entries are not removed on access; a periodic {@link org.keycloak.expiration.jpa.ExpirationTask} handles
 * cleanup. Read operations filter out expired rows via query predicates.
 */
public class JpaSingleUseObjectProvider implements SingleUseObjectProvider {

    /** The length of the ID column of the single-use table, in characters, that is in Unicode code points. */
    static final int MAX_KEY_LENGTH = 255;

    private final KeycloakSession session;

    public JpaSingleUseObjectProvider(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public void put(String key, long lifespanSeconds, Map<String, String> notes) {
        Objects.requireNonNull(key);
        if (lifespanSeconds <= 0) {
            throw new IllegalArgumentException("lifespanSeconds must be positive");
        }
        getEntityManager().createNamedQuery("insertOrOverwriteSingleUseObject")
                .setParameter("id", key)
                .setParameter("notes", SingleUseObjectSerialization.notesToString(key, notes))
                .setParameter("expire", Time.currentTimeSeconds() + lifespanSeconds)
                .executeUpdate();
    }

    @Override
    public Map<String, String> get(String key) {
        Objects.requireNonNull(key);
        var notes = getEntityManager().createNamedQuery("findSingleUseObjectNotes", String.class)
                .setParameter("id", key)
                .setParameter("currentTime", Time.currentTimeSeconds())
                .getSingleResultOrNull();
        if (notes == null) {
            return null;
        }
        return SingleUseObjectSerialization.parseNotes(key, notes);
    }

    @Override
    public Map<String, String> remove(String key) {
        Objects.requireNonNull(key);
        var em = getEntityManager();
        var entity = em.find(SingleUseObjectEntity.class, key, LockModeType.PESSIMISTIC_WRITE);
        if (entity == null) {
            return null;
        }
        em.remove(entity);
        if (isExpired(entity.getExpire())) {
            return null;
        }
        return SingleUseObjectSerialization.getNotes(entity);
    }

    @Override
    public boolean replace(String key, Map<String, String> notes) {
        Objects.requireNonNull(key);
        var rows = getEntityManager().createNamedQuery("updateIfNotExpiredSingleUseObject")
                .setParameter("id", key)
                .setParameter("notes", SingleUseObjectSerialization.notesToString(key, notes))
                .setParameter("currentTime", Time.currentTimeSeconds())
                .executeUpdate();
        return rows == 1;
    }

    @Override
    public boolean putIfAbsent(String key, long lifespanInSeconds) {
        Objects.requireNonNull(key);
        // Not String.length(), which counts the UTF-16 code units: a supplementary character is one character of the column
        int keyLength = key.codePointCount(0, key.length());
        if (keyLength > MAX_KEY_LENGTH) {
            // Rejected here as how a database reports a value that is too long differs, and it is not a database failure
            throw new ModelValidationException("The key does not fit in the single-use table: " + keyLength + " > " + MAX_KEY_LENGTH + " characters");
        }
        if (lifespanInSeconds <= 0) {
            throw new IllegalArgumentException("lifespanInSeconds must be positive");
        }
        var currentTime = Time.currentTimeSeconds();
        var em = getEntityManager();
        int rows;
        if (JpaUtils.isUpsertRowCountUnreliable(em)) {
            String table = JpaUtils.getTableNameForNativeQuery("SINGLE_USE_OBJECT", em);
            em.createNativeQuery("DELETE FROM " + table + " WHERE ID = ?1 AND EXPIRE <= ?2")
                    .setParameter(1, key)
                    .setParameter(2, currentTime)
                    .executeUpdate();
            rows = em.createNativeQuery("INSERT IGNORE INTO " + table + " (ID, NOTES, EXPIRE) VALUES (?1, ?2, ?3)")
                    .setParameter(1, key)
                    .setParameter(2, SingleUseObjectSerialization.notesToString(key, Map.of()))
                    .setParameter(3, currentTime + lifespanInSeconds)
                    .executeUpdate();
        } else if (JpaUtils.isConflictUpdateRacy(em)) {
            em.createNamedQuery("deleteExpiredSingleUseObject")
                    .setParameter("id", key)
                    .setParameter("currentTime", currentTime)
                    .executeUpdate();
            rows = em.createNamedQuery("insertIfAbsentSingleUseObject")
                    .setParameter("id", key)
                    .setParameter("notes", SingleUseObjectSerialization.notesToString(key, Map.of()))
                    .setParameter("expire", currentTime + lifespanInSeconds)
                    .executeUpdate();
        } else {
            rows = em.createNamedQuery("insertIfAbsentOrExpiredSingleUseObject")
                    .setParameter("id", key)
                    .setParameter("notes", SingleUseObjectSerialization.notesToString(key, Map.of()))
                    .setParameter("expire", currentTime + lifespanInSeconds)
                    .setParameter("currentTime", currentTime)
                    .executeUpdate();
        }
        return rows == 1;
    }

    @Override
    public boolean contains(String key) {
        Objects.requireNonNull(key);
        var expireTime = getEntityManager().createNamedQuery("findSingleUseObjectExpireTime", Long.class)
                .setParameter("id", key)
                .getSingleResultOrNull();
        return expireTime != null && !isExpired(expireTime);
    }

    @Override
    public void close() {

    }

    private EntityManager getEntityManager() {
        return session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    private static boolean isExpired(long expire) {
        return expire <= Time.currentTimeSeconds();
    }
}
