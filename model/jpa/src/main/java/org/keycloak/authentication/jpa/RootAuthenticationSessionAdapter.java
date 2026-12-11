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

package org.keycloak.authentication.jpa;

import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.Time;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.SessionExpiration;
import org.keycloak.models.utils.SessionExpirationUtils;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;

/**
 * Adapter for {@link RootAuthenticationSessionEntity}. All mutations are applied directly to the underlying JPA
 * entity. Child {@link AuthenticateSessionAdapter} instances are lazily created and cached on first access.
 */
class RootAuthenticationSessionAdapter implements RootAuthenticationSessionModel {

    private final RootAuthenticationSessionEntity entity;
    private final RealmModel realm;
    private final KeycloakSession session;
    private final int authSessionsLimit;
    private Map<String, AuthenticateSessionAdapter> adapters;

    /**
     * Creates a new {@link RootAuthenticationSessionAdapter} backed by a fresh
     * {@link RootAuthenticationSessionEntity}.
     *
     * @param session           the current Keycloak session.
     * @param realm             the realm this authentication session belongs to.
     * @param id                the unique identifier for the root authentication session.
     * @param timestamp         the creation timestamp.
     * @param authSessionsLimit the maximum number of concurrent authentication sessions.
     * @return a new adapter instance. The underlying entity is not persisted; the caller must persist it.
     * @throws NullPointerException if {@code session}, {@code id}, or {@code realm} is {@code null}.
     */
    public static RootAuthenticationSessionAdapter create(KeycloakSession session, RealmModel realm, String id, long timestamp, int authSessionsLimit) {
        assert session != null;
        assert realm != null;
        assert id != null;

        var entity = new RootAuthenticationSessionEntity();
        entity.setId(Objects.requireNonNull(id));
        entity.setTimestamp(timestamp);
        entity.setCreatedOn(timestamp);
        entity.setTimestampCoarse(computeTimestampCoarse(timestamp, realm, timestamp));
        entity.setAuthenticationSessions(new HashMap<>());
        entity.setRealmId(realm.getId());
        return new RootAuthenticationSessionAdapter(entity, realm, session, authSessionsLimit);
    }

    /**
     * Wraps an existing {@link RootAuthenticationSessionEntity} in an adapter.
     *
     * @param session           the current Keycloak session.
     * @param realm             the realm this authentication session belongs to.
     * @param entity            the JPA entity to wrap.
     * @param authSessionsLimit the maximum number of concurrent authentication sessions.
     * @return a new adapter instance, or {@code null} if the entity's realm does not match {@code realm}.
     * @throws NullPointerException if {@code session}, {@code realm}, or {@code entity} is {@code null}.
     */
    public static RootAuthenticationSessionAdapter wrapEntity(KeycloakSession session, RealmModel realm, RootAuthenticationSessionEntity entity, int authSessionsLimit) {
        assert session != null;
        assert realm != null;
        assert entity != null;

        if (!Objects.equals(realm.getId(), entity.getRealmId())) {
            return null;
        }

        return new RootAuthenticationSessionAdapter(entity, realm, session, authSessionsLimit);
    }

    private RootAuthenticationSessionAdapter(RootAuthenticationSessionEntity entity, RealmModel realm, KeycloakSession session, int authSessionsLimit) {
        this.entity = Objects.requireNonNull(entity);
        this.realm = Objects.requireNonNull(realm);
        this.session = Objects.requireNonNull(session);
        this.authSessionsLimit = authSessionsLimit;
    }

    @Override
    public String getId() {
        return entity.getId();
    }

    @Override
    public RealmModel getRealm() {
        return realm;
    }

    @Override
    public int getTimestamp() {
        return Math.toIntExact(entity.getTimestamp());
    }

    @Override
    public void setTimestamp(int timestamp) {
        entity.setTimestamp(timestamp);
        entity.setTimestampCoarse(computeTimestampCoarse(timestamp, realm, entity.getCreatedOn()));
    }

    @Override
    public Map<String, AuthenticationSessionModel> getAuthenticationSessions() {
        return Collections.unmodifiableMap(adapters());
    }

    @Override
    public AuthenticationSessionModel getAuthenticationSession(ClientModel client, String tabId) {
        if (client == null || tabId == null) {
            return null;
        }
        var adapter = adapters().get(tabId);
        if (adapter == null || !Objects.equals(client, adapter.getClient())) {
            return null;
        }
        session.getContext().setAuthenticationSession(adapter);
        return adapter;
    }

    @Override
    public AuthenticationSessionModel createAuthenticationSession(ClientModel client) {
        var tabId = Base64Url.encode(SecretGenerator.getInstance().randomBytes(8));
        var timestamp = Time.currentTimeSeconds();

        if (entity.getAuthenticationSessions().size() >= authSessionsLimit) {
            entity.getAuthenticationSessions().values().stream()
                    .min(Comparator.comparingLong(AuthenticationSessionEntity::getTimestamp))
                    .map(AuthenticationSessionEntity::getTabId)
                    .ifPresent(this::removeAuthenticationSessionByTabId);
        }

        var adapter = AuthenticateSessionAdapter.create(this, session, tabId, client.getId(), timestamp);
        entity.getAuthenticationSessions().put(tabId, adapter.getEntity());

        if (adapters != null) {
            adapters.put(tabId, adapter);
        }
        session.getContext().setAuthenticationSession(adapter);
        return adapter;
    }

    @Override
    public void removeAuthenticationSessionByTabId(String tabId) {
        var entityManager = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        var authenticationSessions = entity.getAuthenticationSessions();
        if (authenticationSessions.size() == 1 && authenticationSessions.containsKey(tabId) && entityManager.contains(entity)) {
            // Complete any pending child inserts before removing their root with the last tab.
            entityManager.flush();
        }
        var removed = authenticationSessions.remove(tabId);
        if (removed != null) {
            entityManager.remove(removed);
        }
        if (adapters != null) {
            adapters.remove(tabId);
        }
        if (entity.getAuthenticationSessions().isEmpty()) {
            session.getProvider(JpaConnectionProvider.class).getEntityManager().remove(entity);
        }
    }

    @Override
    public void restartSession(RealmModel realm) {
        entity.getAuthenticationSessions().clear();
        long now = Time.currentTimeSeconds();
        entity.setTimestamp(now);
        entity.setTimestampCoarse(computeTimestampCoarse(now, realm, entity.getCreatedOn()));
        if (adapters != null) {
            adapters.clear();
        }
    }

    @Override
    public String toString() {
        return "RootAuthenticationSessionAdapter{" +
                "entity=" + entity +
                '}';
    }

    public RootAuthenticationSessionEntity getEntity() {
        return entity;
    }

    static long computeTimestampCoarse(long timestamp, RealmModel realm, long createdOn) {
        int lifespan = SessionExpiration.getAuthSessionLifespan(realm);
        return SessionExpirationUtils.computeLastSessionRefreshCoarse((int) timestamp, lifespan, (int) createdOn);
    }

    private Map<String, AuthenticateSessionAdapter> adapters() {
        if (adapters == null) {
            adapters = new HashMap<>();
            entity.getAuthenticationSessions().forEach((tabId, authEntity) -> {
                var client = realm.getClientById(authEntity.getClientUUID());
                if (client != null) {
                    adapters.put(tabId, new AuthenticateSessionAdapter(authEntity, this, session));
                }
            });
        }
        return adapters;
    }


}
