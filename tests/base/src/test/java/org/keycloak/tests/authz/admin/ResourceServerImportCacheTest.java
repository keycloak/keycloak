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
package org.keycloak.tests.authz.admin;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.admin.client.resource.AuthorizationResource;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.representations.idm.authorization.ScopeRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Importing authorization settings that change an existing resource must invalidate the cached resource.
 *
 * @see <a href="https://github.com/keycloak/keycloak/issues/55769">#55769</a>
 */
@KeycloakIntegrationTest
public class ResourceServerImportCacheTest {

    private static final String RESOURCE_NAME = "claim";

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectClient(config = ResourceServerConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedClient resourceServer;

    @Test
    public void testImportAddingScopeToExistingResourceUpdatesCachedResource() {
        AuthorizationResource authorization = resourceServer.admin().authorization();

        authorization.importSettings(settings("view"));

        String resourceId = authorization.resources().findByName(RESOURCE_NAME).get(0).getId();

        // load the resource into the cache
        assertEquals(Set.of("view"), scopeNames(authorization.resources().resource(resourceId).toRepresentation()));

        authorization.importSettings(settings("view", "amend"));

        assertEquals(Set.of("view", "amend"), scopeNames(authorization.resources().resource(resourceId).toRepresentation()));
        assertEquals(Set.of("view", "amend"), scopeNames(authorization.exportSettings().getResources().stream()
                .filter(resource -> RESOURCE_NAME.equals(resource.getName()))
                .findFirst()
                .orElseThrow()));
    }

    private static ResourceServerRepresentation settings(String... scopes) {
        ResourceServerRepresentation settings = new ResourceServerRepresentation();

        settings.setScopes(Arrays.stream(scopes).map(ScopeRepresentation::new).toList());
        settings.setResources(List.of(new ResourceRepresentation(RESOURCE_NAME, scopes)));

        return settings;
    }

    private static Set<String> scopeNames(ResourceRepresentation resource) {
        return resource.getScopes().stream().map(ScopeRepresentation::getName).collect(Collectors.toSet());
    }

    public static class ResourceServerConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("resource-server")
                    .secret("secret")
                    .authorizationServicesEnabled(true);
        }
    }
}
