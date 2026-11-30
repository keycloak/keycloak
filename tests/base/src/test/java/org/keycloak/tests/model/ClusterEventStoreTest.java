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

package org.keycloak.tests.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import jakarta.persistence.EntityManager;

import org.keycloak.cluster.StoredClusterEvent;
import org.keycloak.cluster.jpa.ClusterEventEntity;
import org.keycloak.cluster.jpa.JpaClusterEventStoreProvider;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.util.JpaUtils;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import org.hibernate.Session;
import org.junit.jupiter.api.Assertions;

/**
 * Binary event data must survive a round trip on every supported database, including payloads
 * that are larger than what some drivers accept for a plain binary parameter.
 */
@KeycloakIntegrationTest
@DatabaseTest
public class ClusterEventStoreTest {

    private static final String TARGET_CLUSTER = "store-test-target";

    @TestOnServer
    public void testInsertReadAndDeleteEvent(KeycloakSession session) {
        byte[] small = new byte[]{0, 1, 2, (byte) 0xFF, (byte) 0x80};
        byte[] large = new byte[100_000];
        new Random(42).nextBytes(large);

        String smallId = SecretGenerator.getInstance().generateSecureID();
        String largeId = SecretGenerator.getInstance().generateSecureID();

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
                insert(s, smallId, small);
                insert(s, largeId, large);
            });

            List<StoredClusterEvent> events = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(),
                    s -> new JpaClusterEventStoreProvider(s).readEvents(TARGET_CLUSTER, 10));

            Assertions.assertEquals(2, events.size());
            Assertions.assertArrayEquals(small, dataOf(events, smallId));
            Assertions.assertArrayEquals(large, dataOf(events, largeId));
        } finally {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(),
                    s -> new JpaClusterEventStoreProvider(s).deleteEvents(TARGET_CLUSTER, List.of(smallId, largeId)));
        }

        List<StoredClusterEvent> remaining = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(),
                s -> new JpaClusterEventStoreProvider(s).readEvents(TARGET_CLUSTER, 10));
        Assertions.assertTrue(remaining.isEmpty());
    }

    @TestOnServer
    public void testDeleteEventsRemovesLargeObjects(KeycloakSession session) {
        String id = SecretGenerator.getInstance().generateSecureID();
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(),
                s -> insert(s, id, new byte[]{1, 2, 3}, System.currentTimeMillis()));
        List<Long> oids = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(), s -> largeObjectOids(s, List.of(id)));

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(),
                s -> new JpaClusterEventStoreProvider(s).deleteEvents(TARGET_CLUSTER, List.of(id)));

        assertLargeObjectsRemoved(session, oids);
    }

    @TestOnServer
    public void testDeleteStaleEventsRemovesLargeObjects(KeycloakSession session) {
        // more events than fit into one delete batch
        List<String> ids = new ArrayList<>();
        long old = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), s -> {
            for (int i = 0; i < 1100; i++) {
                String id = SecretGenerator.getInstance().generateSecureID();
                ids.add(id);
                insert(s, id, new byte[]{1, 2, 3}, old);
            }
        });
        List<Long> oids = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(), s -> largeObjectOids(s, ids));

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(),
                s -> new JpaClusterEventStoreProvider(s).deleteEventsOlderThan(System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(30)));

        List<StoredClusterEvent> remaining = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(),
                s -> new JpaClusterEventStoreProvider(s).readEvents(TARGET_CLUSTER, 10));
        Assertions.assertTrue(remaining.isEmpty());
        assertLargeObjectsRemoved(session, oids);
    }

    private static boolean isPostgreSQL(EntityManager em) {
        return em.unwrap(Session.class).doReturningWork(c -> c.getMetaData().getDatabaseProductName()).equals("PostgreSQL");
    }

    // empty on other databases, where the column does not reference a large object
    private static List<Long> largeObjectOids(KeycloakSession session, List<String> ids) {
        EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        if (!isPostgreSQL(em)) {
            return List.of();
        }
        String table = JpaUtils.getTableNameForNativeQuery("CLUSTER_EVENT", em);
        List<Long> oids = new ArrayList<>();
        for (String id : ids) {
            oids.add(((Number) em.createNativeQuery("SELECT CAST(EVENT_DATA AS BIGINT) FROM " + table + " WHERE ID = ?1")
                    .setParameter(1, id).getSingleResult()).longValue());
        }
        return oids;
    }

    private static void assertLargeObjectsRemoved(KeycloakSession session, List<Long> oids) {
        long leaked = KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(), s -> {
            EntityManager em = s.getProvider(JpaConnectionProvider.class).getEntityManager();
            long count = 0;
            for (Long oid : oids) {
                count += ((Number) em.createNativeQuery("SELECT COUNT(*) FROM pg_largeobject_metadata WHERE oid = CAST(?1 AS OID)")
                        .setParameter(1, oid).getSingleResult()).longValue();
            }
            return count;
        });
        Assertions.assertEquals(0, leaked);
    }

    private static void insert(KeycloakSession session, String id, byte[] data) {
        insert(session, id, data, System.currentTimeMillis());
    }

    private static void insert(KeycloakSession session, String id, byte[] data, long createdAt) {
        ClusterEventEntity entity = new ClusterEventEntity();
        entity.setId(id);
        entity.setTargetCluster(TARGET_CLUSTER);
        entity.setSenderCluster("store-test-sender");
        entity.setEventData(data);
        entity.setCreatedAt(createdAt);
        session.getProvider(JpaConnectionProvider.class).getEntityManager().persist(entity);
    }

    private static byte[] dataOf(List<StoredClusterEvent> events, String id) {
        return events.stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow().eventData();
    }
}
