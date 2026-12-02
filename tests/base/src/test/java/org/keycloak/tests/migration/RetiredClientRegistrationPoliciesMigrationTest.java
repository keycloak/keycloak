/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 *  and other contributors as indicated by the @author tags.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */

package org.keycloak.tests.migration;

import java.util.List;

import org.keycloak.component.ComponentModel;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.migration.MigrationModel;
import org.keycloak.migration.migrators.RetiredClientRegistrationPolicies;
import org.keycloak.models.DeploymentStateProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.cache.CacheRealmProvider;
import org.keycloak.models.jpa.entities.ComponentEntity;
import org.keycloak.models.jpa.entities.RealmEntity;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.storage.datastore.DefaultMigrationManager;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Assertions;

/**
 * Runs the real startup migration sequence ({@link DefaultMigrationManager#migrate()}) against the database to verify that
 * the client registration policies retired in 27.0.0 are removed, both when upgrading from a release before 26.8.2 and
 * from a release where the retired components already exist.
 * <p>
 * Each test seeds the legacy state, runs the migration and rolls the transaction back, so the database is left untouched.
 */
@KeycloakIntegrationTest
@DatabaseTest
public class RetiredClientRegistrationPoliciesMigrationTest {

    private static final String POLICY_TYPE = RetiredClientRegistrationPolicies.CLIENT_REGISTRATION_POLICY;

    /**
     * 26.8.1 has neither the 26.8.2 policies nor anything retired; 26.8.2 migration must not install {@code default-roles}
     * (its factory no longer exists) and must still install the authenticated {@code scope} policy.
     */
    @TestOnServer
    public void testUpgradeFromBefore26_8_2(KeycloakSession s) {
        KeycloakModelUtils.runJobInTransaction(s.getKeycloakSessionFactory(), session -> {
            try {
                RealmModel realm = session.realms().getRealmByName("master");
                removePolicies(realm, "scope", "authenticated");
                removePolicies(realm, "default-roles", null);
                removePolicies(realm, "allowed-protocol-mappers", null);

                setStoredVersion(session, "26.8.1");
                new DefaultMigrationManager(session, true).migrate();

                assertNoRetiredPolicies(session, realm);
                assertRetainedPolicies(session, realm);
            } finally {
                session.getTransactionManager().rollback();
            }
        });
    }

    /**
     * 26.8.2 and later releases already installed {@code default-roles} and {@code allowed-protocol-mappers}, including
     * renamed and duplicated entries; the 27.0.0 migration must delete all of them for both subtypes.
     */
    @TestOnServer
    public void testUpgradeFromReleaseWithRetiredPolicies(KeycloakSession s) {
        KeycloakModelUtils.runJobInTransaction(s.getKeycloakSessionFactory(), session -> {
            try {
                RealmModel realm = session.realms().getRealmByName("master");
                String realmId = realm.getId();

                persistPolicy(session, realmId, "Default Roles Disabled", "default-roles", "anonymous");
                persistPolicy(session, realmId, "Default Roles Disabled", "default-roles", "authenticated");
                persistPolicy(session, realmId, "Allowed Protocol Mapper Types", "allowed-protocol-mappers", "anonymous");
                persistPolicy(session, realmId, "Allowed Protocol Mapper Types", "allowed-protocol-mappers", "authenticated");
                persistPolicy(session, realmId, "My renamed policy", "allowed-protocol-mappers", "authenticated");
                persistPolicy(session, realmId, "Duplicate", "default-roles", "anonymous");
                session.getProvider(CacheRealmProvider.class).registerRealmInvalidation(realmId, realm.getName());

                Assertions.assertEquals(6, countRetired(realm), "Retired policies were not seeded");

                setStoredVersion(session, "26.8.3");
                new DefaultMigrationManager(session, true).migrate();

                assertNoRetiredPolicies(session, realm);
                assertRetainedPolicies(session, realm);
            } finally {
                session.getTransactionManager().rollback();
            }
        });
    }

    private static void setStoredVersion(KeycloakSession session, String version) {
        MigrationModel model = session.getProvider(DeploymentStateProvider.class).getMigrationModel();
        model.setStoredVersion(version);
    }

    private static void persistPolicy(KeycloakSession session, String realmId, String name, String providerId, String subType) {
        // The factory of a retired policy no longer exists, so the component can only be created at the database level
        var em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        ComponentEntity entity = new ComponentEntity();
        entity.setId(KeycloakModelUtils.generateId());
        entity.setRealm(em.find(RealmEntity.class, realmId));
        entity.setParentId(realmId);
        entity.setName(name);
        entity.setProviderType(POLICY_TYPE);
        entity.setProviderId(providerId);
        entity.setSubType(subType);
        em.persist(entity);
        em.flush();
    }

    private static void removePolicies(RealmModel realm, String providerId, String subType) {
        List<ComponentModel> toRemove = realm.getComponentsStream(realm.getId(), POLICY_TYPE)
                .filter(c -> providerId.equals(c.getProviderId()) && (subType == null || subType.equals(c.getSubType())))
                .toList();
        toRemove.forEach(realm::removeComponent);
    }

    private static long countRetired(RealmModel realm) {
        return realm.getComponentsStream(realm.getId(), POLICY_TYPE)
                .filter(c -> RetiredClientRegistrationPolicies.isRetired(c.getProviderType(), c.getProviderId()))
                .count();
    }

    private static void assertNoRetiredPolicies(KeycloakSession session, RealmModel realm) {
        // Read the realm again to make sure that the result comes from the database and not from a stale cache
        RealmModel reloaded = session.realms().getRealm(realm.getId());
        Assertions.assertEquals(0, countRetired(reloaded), "Retired client registration policies were not removed");
    }

    private static void assertRetainedPolicies(KeycloakSession session, RealmModel realm) {
        RealmModel reloaded = session.realms().getRealm(realm.getId());
        List<ComponentModel> policies = reloaded.getComponentsStream(reloaded.getId(), POLICY_TYPE).toList();
        Assertions.assertTrue(policies.stream().anyMatch(c -> "scope".equals(c.getProviderId()) && "authenticated".equals(c.getSubType())),
                "Authenticated Full Scope Disabled policy is missing");
        Assertions.assertTrue(policies.stream().anyMatch(c -> "allowed-client-templates".equals(c.getProviderId())),
                "Allowed Client Scopes policy is missing");
        Assertions.assertTrue(policies.stream().anyMatch(c -> "trusted-hosts".equals(c.getProviderId()) && "anonymous".equals(c.getSubType())),
                "Trusted Hosts policy is missing");
    }
}
