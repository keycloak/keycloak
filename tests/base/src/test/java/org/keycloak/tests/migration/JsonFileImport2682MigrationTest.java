/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 *  and other contributors as indicated by the @author tags.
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
package org.keycloak.tests.migration;

import java.util.List;

import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
@DatabaseTest
class JsonFileImport2682MigrationTest extends AbstractJsonFileImportMigrationTest {

    @InjectRealm(ref = "versioned", fromJson = "migration-realm-26.8.2-retired-policies.json")
    ManagedRealm versionedRealm;

    @InjectRealm(ref = "unversioned", fromJson = "import-retired-policies-unversioned.json")
    ManagedRealm unversionedRealm;

    @Test
    void testImportDropsRetiredClientRegistrationPolicies() {
        assertRetiredPoliciesSkipped(versionedRealm.admin());
        assertRetiredPoliciesSkipped(unversionedRealm.admin());
    }

    private static void assertRetiredPoliciesSkipped(RealmResource realm) {
        List<ComponentRepresentation> policies = realm.components()
                .query(null, "org.keycloak.services.clientregistration.policy.ClientRegistrationPolicy");

        assertTrue(policies.stream().noneMatch(p -> "default-roles".equals(p.getProviderId())
                || "allowed-protocol-mappers".equals(p.getProviderId())), "Retired policies must not be imported");
        ComponentRepresentation maxClients = policies.stream()
                .filter(p -> "max-clients".equals(p.getProviderId()))
                .findFirst().orElseThrow();
        assertEquals("42", maxClients.getConfig().getFirst("max-clients"));
    }
}
