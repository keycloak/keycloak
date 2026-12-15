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

package org.keycloak.models.sessions.infinispan;

import java.util.concurrent.atomic.AtomicInteger;

import org.keycloak.models.sessions.infinispan.changes.SessionEntityWrapper;
import org.keycloak.models.sessions.infinispan.entities.AuthenticatedClientSessionEntity;
import org.keycloak.models.sessions.infinispan.entities.EmbeddedClientSessionKey;
import org.keycloak.models.sessions.infinispan.entities.UserSessionEntity;
import org.keycloak.models.sessions.infinispan.stream.Mappers;
import org.keycloak.models.sessions.infinispan.stream.SessionWrapperPredicate;
import org.keycloak.models.sessions.infinispan.util.FuturesHelper;

import org.infinispan.Cache;

/**
 * Removal of all the user sessions of a realm, and their client sessions, from the caches of the local node.
 * Shared by the volatile and the persistent user session provider.
 */
final class LocalSessionRemoval {

    private LocalSessionRemoval() {
    }

    /**
     * @return the number of removed user sessions
     */
    static int removeUserSessionsByRealm(String realmId,
                                         Cache<String, SessionEntityWrapper<UserSessionEntity>> sessionsCache,
                                         Cache<EmbeddedClientSessionKey, SessionEntityWrapper<AuthenticatedClientSessionEntity>> clientSessionsCache) {
        FuturesHelper futures = new FuturesHelper();
        AtomicInteger userSessionsSize = new AtomicInteger();

        sessionsCache
                .entrySet()
                .stream()
                .filter(SessionWrapperPredicate.create(realmId))
                .map(Mappers.userSessionEntity())
                .forEach(userSessionEntity -> {
                    userSessionsSize.incrementAndGet();

                    // Remove session from remoteCache too. Use removeAsync for better perf
                    futures.addTask(sessionsCache.removeAsync(userSessionEntity.getId()));
                    userSessionEntity.getClientSessions().forEach(clientUUID ->
                            futures.addTask(clientSessionsCache.removeAsync(new EmbeddedClientSessionKey(userSessionEntity.getId(), clientUUID))));
                });

        futures.waitForAllToFinish();
        return userSessionsSize.get();
    }
}
