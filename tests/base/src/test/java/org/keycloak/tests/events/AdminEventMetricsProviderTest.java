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
package org.keycloak.tests.events;

import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest(config = AdminEventMetricsProviderTest.AdminEventMetricsServerConfig.class)
public class AdminEventMetricsProviderTest {

    private static final String ROLE_NAME = "admin-event-metrics-role";

    @InjectRealm
    ManagedRealm realm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void shouldCountAdminEvents() {
        String realmName = realm.getName();

        RoleRepresentation role = new RoleRepresentation();
        role.setName(ROLE_NAME);
        realm.admin().roles().create(role);
        realm.cleanup().add(r -> r.roles().deleteRole(ROLE_NAME));

        runOnServer.run(session -> {
            Counter counter = Metrics.globalRegistry.find("keycloak.admin")
                    .tags("operation", "create", "resource", "realm_role", "error", "none", "realm", realmName)
                    .counter();
            Assertions.assertNotNull(counter, "Searching for metrics match in " + Metrics.globalRegistry.find("keycloak.admin").meters());
            Assertions.assertEquals(1, counter.count());
        });
    }

    public static class AdminEventMetricsServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.option("metrics-enabled", "true")
                    .option("event-metrics-admin-enabled", "true");
        }
    }

}
