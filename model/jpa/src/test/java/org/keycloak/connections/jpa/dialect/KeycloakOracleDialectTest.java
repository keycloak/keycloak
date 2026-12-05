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

package org.keycloak.connections.jpa.dialect;

import java.util.Locale;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.bytecode.internal.none.BytecodeProviderImpl;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the SQL rendered by {@link KeycloakOracleDialect} without an Oracle database: the statements are captured
 * before they are executed.
 */
public class KeycloakOracleDialectTest {

    private static final String INSERT = "insert into OracleConflictTestEntity (id, payload) values (:id, :payload)";

    private StandardServiceRegistry registry;
    private SessionFactory sessionFactory;

    @Before
    public void createSessionFactory() {
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .applySetting("hibernate.dialect", KeycloakOracleDialect.class.getName())
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .applySetting("hibernate.hbm2ddl.auto", "none")
                // Byte Buddy is not on the classpath; no bytecode enhancement or proxies are needed to render SQL
                .addService(BytecodeProvider.class, new BytecodeProviderImpl())
                .applySetting("hibernate.session_factory.statement_inspector", (StatementInspector) sql -> {
                    throw new CapturedSql(sql);
                })
                .build();
        sessionFactory = new MetadataSources(registry).addAnnotatedClass(ConflictEntity.class)
                .buildMetadata().buildSessionFactory();
    }

    @After
    public void closeSessionFactory() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
        if (registry != null) {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    @Test
    public void doNothingUsesDuplicateIndexHint() {
        String sql = sql(INSERT + " on conflict (id) do nothing");
        assertEquals("insert /*+ ignore_row_on_dupkey_index(oracleconflicttestentity(id)) */ "
                + "into oracleconflicttestentity(id,payload) values (?,?)", sql);
    }

    @Test
    public void doUpdateRemainsMerge() {
        String sql = sql(INSERT + " on conflict (id) do update set payload = excluded.payload");
        assertTrue(sql, sql.startsWith("merge into "));
        assertFalse(sql, sql.contains("ignore_row_on_dupkey_index"));
    }

    @Test
    public void plainInsertHasNoHint() {
        String sql = sql(INSERT);
        assertTrue(sql, sql.startsWith("insert into "));
        assertFalse(sql, sql.contains("ignore_row_on_dupkey_index"));
    }

    private String sql(String hql) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            try {
                CapturedSql captured = assertThrows(CapturedSql.class, () -> session.createMutationQuery(hql)
                        .setParameter("id", 1).setParameter("payload", "first").executeUpdate());
                return captured.sql.toLowerCase(Locale.ROOT);
            } finally {
                session.getTransaction().rollback();
            }
        }
    }

    private static class CapturedSql extends RuntimeException {
        private final String sql;

        private CapturedSql(String sql) {
            this.sql = sql;
        }
    }

    @Entity(name = "OracleConflictTestEntity")
    public static class ConflictEntity {
        @Id
        private int id;
        private String payload;
    }
}
