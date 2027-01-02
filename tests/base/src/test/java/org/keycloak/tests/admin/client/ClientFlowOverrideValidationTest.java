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

package org.keycloak.tests.admin.client;

import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.models.AuthenticationFlowBindings;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.AuthenticationExecutionInfoRepresentation;
import org.keycloak.representations.idm.AuthenticationFlowRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.representations.idm.PartialImportRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class ClientFlowOverrideValidationTest {

    @InjectAdminClient
    Keycloak adminClient;

    @InjectRealm
    ManagedRealm realm;

    @InjectClient(lifecycle = LifeCycle.METHOD)
    ManagedClient client;

    @ParameterizedTest
    @ValueSource(strings = { AuthenticationFlowBindings.BROWSER_BINDING, AuthenticationFlowBindings.DIRECT_GRANT_BINDING })
    public void testUpdateWithClientAuthenticationFlow(String binding) {
        ClientRepresentation rep = client.admin().toRepresentation();
        String previousName = rep.getName();
        rep.setName("Changed name");
        rep.setAuthenticationFlowBindingOverrides(Map.of(binding, flowId(DefaultAuthenticationFlows.CLIENT_AUTHENTICATION_FLOW)));

        BadRequestException exception = assertThrows(BadRequestException.class, () -> client.admin().update(rep));
        assertEquals(expectedError(binding), exception.getResponse().readEntity(OAuth2ErrorRepresentation.class).getErrorDescription());

        // nothing of the rejected update is stored
        ClientRepresentation stored = client.admin().toRepresentation();
        assertEquals(previousName, stored.getName());
        assertEquals(Map.of(), stored.getAuthenticationFlowBindingOverrides());
    }

    @ParameterizedTest
    @ValueSource(strings = { AuthenticationFlowBindings.BROWSER_BINDING, AuthenticationFlowBindings.DIRECT_GRANT_BINDING })
    public void testCreateWithClientAuthenticationFlow(String binding) {
        try (Response response = realm.admin().clients().create(clientWithClientAuthenticationFlow(binding))) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            assertEquals(expectedError(binding), response.readEntity(OAuth2ErrorRepresentation.class).getErrorDescription());
        }

        assertTrue(realm.admin().clients().findByClientId("flow-override").isEmpty());
    }

    @Test
    public void testPartialImportWithClientAuthenticationFlow() {
        PartialImportRepresentation partialImport = new PartialImportRepresentation();
        partialImport.setIfResourceExists(PartialImportRepresentation.Policy.FAIL.toString());
        partialImport.setClients(List.of(clientWithClientAuthenticationFlow(AuthenticationFlowBindings.BROWSER_BINDING)));

        try (Response response = realm.admin().partialImport(partialImport)) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }

        assertTrue(realm.admin().clients().findByClientId("flow-override").isEmpty());
    }

    @Test
    public void testRealmImportWithClientAuthenticationFlow() {
        RealmRepresentation export = realm.admin().partialExport(false, false);
        // the ids are unique across realms
        export.getAuthenticationFlows().forEach(flow -> flow.setId(KeycloakModelUtils.generateId()));
        export.getAuthenticatorConfig().forEach(config -> config.setId(KeycloakModelUtils.generateId()));
        ClientRepresentation importedClient = new ClientRepresentation();
        importedClient.setClientId("flow-override");
        importedClient.setAuthenticationFlowBindingOverrides(Map.of(AuthenticationFlowBindings.BROWSER_BINDING,
                flowId(export.getAuthenticationFlows(), DefaultAuthenticationFlows.CLIENT_AUTHENTICATION_FLOW)));
        RealmRepresentation realmImport = new RealmRepresentation();
        realmImport.setRealm("flow-override-import");
        realmImport.setAuthenticationFlows(export.getAuthenticationFlows());
        realmImport.setAuthenticatorConfig(export.getAuthenticatorConfig());
        realmImport.setClients(List.of(importedClient));

        assertThrows(BadRequestException.class, () -> adminClient.realms().create(realmImport));
        assertThrows(NotFoundException.class, () -> adminClient.realm("flow-override-import").toRepresentation());

        // the same realm can be imported with a suitable flow
        importedClient.setAuthenticationFlowBindingOverrides(Map.of(AuthenticationFlowBindings.BROWSER_BINDING,
                flowId(export.getAuthenticationFlows(), DefaultAuthenticationFlows.BROWSER_FLOW)));
        adminClient.realms().create(realmImport);
        try {
            ClientRepresentation imported = adminClient.realm("flow-override-import").clients().findByClientId("flow-override").get(0);
            assertEquals(Set.of(AuthenticationFlowBindings.BROWSER_BINDING), imported.getAuthenticationFlowBindingOverrides().keySet());
        } finally {
            adminClient.realm("flow-override-import").remove();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { AuthenticationFlowBindings.BROWSER_BINDING, AuthenticationFlowBindings.DIRECT_GRANT_BINDING })
    public void testUpdateWithSubFlow(String binding) {
        String subFlowId = realm.admin().flows().getExecutions(DefaultAuthenticationFlows.BROWSER_FLOW).stream()
                .filter(execution -> "forms".equals(execution.getDisplayName()))
                .map(AuthenticationExecutionInfoRepresentation::getFlowId)
                .findFirst()
                .orElseThrow();
        ClientRepresentation rep = client.admin().toRepresentation();
        rep.setAuthenticationFlowBindingOverrides(Map.of(binding, subFlowId));

        BadRequestException exception = assertThrows(BadRequestException.class, () -> client.admin().update(rep));
        assertEquals("A sub-flow cannot be used as " + binding + " flow override",
                exception.getResponse().readEntity(OAuth2ErrorRepresentation.class).getErrorDescription());
        assertEquals(Map.of(), client.admin().toRepresentation().getAuthenticationFlowBindingOverrides());
    }

    @Test
    public void testValidOverridesCanBeSetUpdatedAndReset() {
        Map<String, String> overrides = Map.of(
                AuthenticationFlowBindings.BROWSER_BINDING, flowId(DefaultAuthenticationFlows.BROWSER_FLOW),
                AuthenticationFlowBindings.DIRECT_GRANT_BINDING, flowId(DefaultAuthenticationFlows.DIRECT_GRANT_FLOW));

        ClientRepresentation rep = client.admin().toRepresentation();
        rep.setAuthenticationFlowBindingOverrides(overrides);
        client.admin().update(rep);
        assertEquals(overrides, client.admin().toRepresentation().getAuthenticationFlowBindingOverrides());

        // an unrelated update keeps the overrides
        rep = client.admin().toRepresentation();
        rep.setName("Changed name");
        client.admin().update(rep);
        assertEquals("Changed name", client.admin().toRepresentation().getName());
        assertEquals(overrides, client.admin().toRepresentation().getAuthenticationFlowBindingOverrides());

        // an empty value resets the override, so that the flow of the realm is used
        rep = client.admin().toRepresentation();
        rep.setAuthenticationFlowBindingOverrides(Map.of(
                AuthenticationFlowBindings.BROWSER_BINDING, "",
                AuthenticationFlowBindings.DIRECT_GRANT_BINDING, ""));
        client.admin().update(rep);
        assertEquals(Map.of(), client.admin().toRepresentation().getAuthenticationFlowBindingOverrides());
    }

    private ClientRepresentation clientWithClientAuthenticationFlow(String binding) {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId("flow-override");
        rep.setAuthenticationFlowBindingOverrides(Map.of(binding, flowId(DefaultAuthenticationFlows.CLIENT_AUTHENTICATION_FLOW)));
        return rep;
    }

    private String flowId(String alias) {
        return flowId(realm.admin().flows().getFlows(), alias);
    }

    private static String flowId(List<AuthenticationFlowRepresentation> flows, String alias) {
        return flows.stream()
                .filter(flow -> alias.equals(flow.getAlias()))
                .map(AuthenticationFlowRepresentation::getId)
                .findFirst()
                .orElseThrow();
    }

    private static String expectedError(String binding) {
        return "A client authentication flow cannot be used as " + binding + " flow override";
    }
}
