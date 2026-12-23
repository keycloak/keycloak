/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.admin.client.v2;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;

import org.keycloak.admin.api.ListOptions;
import org.keycloak.admin.api.PatchTypeNames;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.authentication.authenticators.client.ClientIdAndSecretAuthenticator;
import org.keycloak.authentication.authenticators.client.JWTClientAuthenticator;
import org.keycloak.authentication.authenticators.client.JWTClientSecretAuthenticator;
import org.keycloak.common.Profile;
import org.keycloak.common.util.Time;
import org.keycloak.models.ClientModel;
import org.keycloak.provider.ProviderEvent;
import org.keycloak.provider.ProviderEventListener;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;
import org.keycloak.representations.admin.v2.OIDCClientRepresentation;
import org.keycloak.representations.admin.v2.SAMLClientRepresentation;
import org.keycloak.services.client.ClientSortField;
import org.keycloak.services.error.ProblemDetail;
import org.keycloak.services.error.ProblemType;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.admin.client.v2.ClientApiV2Test.ClientProviderEventListener.ClientEvent;
import org.keycloak.tests.admin.client.v2.ClientApiV2Test.ClientProviderEventListener.EventType;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpOptions;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.services.cors.Cors.ACCESS_CONTROL_ALLOW_METHODS;
import static org.keycloak.services.cors.Cors.ORIGIN_HEADER;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = ClientApiV2Test.AdminV2Config.class)
public class ClientApiV2Test extends AbstractClientApiV2Test{

    @InjectHttpClient
    CloseableHttpClient client;

    @InjectRealm(config = NoAccessRealmConfig.class, ref = "testRealm")
    ManagedRealm testRealm;

    @InjectAdminClient(ref = "noAccessClient", realmRef = "testRealm", client = "myclient", mode = InjectAdminClient.Mode.MANAGED_REALM)
    Keycloak noAccessAdminClient;

    @InjectClient(realmRef = "testRealm", config = TestClientConfig.class)
    ManagedClient testClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Override
    public String getRealmName() {
        return testRealm.getName();
    }

    @Test
    public void getClient() {
        var client = getClientApi("account").getClient();
        assertEquals("account", client.getClientId());
    }

    @Test
    public void getClientWithoutProtocol() {
        // master-realm is a built-in client that does not have a protocol
        var client = getClientApi("master", "master-realm").getClient();
        assertEquals("master-realm", client.getClientId());
        assertNull(client.getProtocol());
    }

    @Test
    public void jsonPatchClient() throws Exception {
        HttpPatch request = new HttpPatch(getClientApiUrl(testClient.getClientId()));
        setAuthHeader(request);
        request.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_PATCH_JSON);
        try (var response = client.execute(request)) {
            EntityUtils.consumeQuietly(response.getEntity());
            assertEquals(415, response.getStatusLine().getStatusCode());
        }
    }

    @Test
    public void jsonMergePatchClient() throws JsonProcessingException {
        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription("I'm also a description");
        BaseClientRepresentation baseRep = getClientsApi().client(testClient.getClientId()).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));

        assertEquals("I'm also a description", baseRep.getDescription());
    }

    @Test
    public void jsonMergePatchClientInvalid() throws Exception {
        HttpPatch request = new HttpPatch(getClientApiUrl(getRealmName(), testClient.getClientId()));
        setAuthHeader(request);
        request.setHeader(HttpHeaders.CONTENT_TYPE, PatchTypeNames.JSON_MERGE);

        request.setEntity(null);
        try (var response = client.execute(request)) {
            assertEquals(400, response.getStatusLine().getStatusCode());
            assertThat(EntityUtils.toString(response.getEntity()), Matchers.containsString("Invalid patch"));
        }

        request.setEntity(new StringEntity("patch client invalid"));
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(),is(400));
        }

        request.setEntity(new StringEntity("{\"invalid\":\"nothing\"}"));
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(),is(400));
        }

        request.setEntity(new StringEntity("{}"));
        try (var response = client.execute(request)) {
            EntityUtils.consumeQuietly(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode());
        }

        request.setEntity(new StringEntity("\"a\""));
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(),is(400));
            assertThat(EntityUtils.toString(response.getEntity()), Matchers.containsString("Cannot replace client resource with non-object"));
        }

        request.setEntity(new StringEntity(""));
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(),is(400));
            assertThat(EntityUtils.toString(response.getEntity()), Matchers.containsString("Invalid patch"));
        }

        request.setEntity(new StringEntity("{} {}"));
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(),is(400));
            assertThat(EntityUtils.toString(response.getEntity()), Matchers.containsString("Invalid patch"));
        }

    }

    @Test
    public void putFailsWithDifferentClientId() {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId("other");

        try (var response = getClientApi("account").createOrUpdateClient(rep)) {
            assertEquals(400, response.getStatus());
        }
    }

    public static class ClientProviderEventListener implements ProviderEventListener {

        public enum EventType {
            CREATE,
            UPDATE,
            REMOVED
        }
        
        public record ClientEvent(EventType type, String clientId) {};
        
        public static ClientProviderEventListener INSTANCE = new ClientProviderEventListener();
        
        public ConcurrentLinkedQueue<ClientEvent> events = new ConcurrentLinkedQueue<>();

        @Override
        public void onEvent(ProviderEvent event) {
            if (event instanceof ClientModel.ClientCreationEvent e) {
                this.events.add(new ClientEvent(EventType.CREATE, e.getCreatedClient().getClientId()));
            } else if (event instanceof ClientModel.ClientUpdatedEvent e) {
                this.events.add(new ClientEvent(EventType.UPDATE, e.getUpdatedClient().getClientId()));
            } else if (event instanceof ClientModel.ClientRemovedEvent e) {
                this.events.add(new ClientEvent(EventType.REMOVED, e.getClient().getClientId()));
            }
        }
    }

    @Test
    public void putCreateOrUpdates() {
        var clientId = "other";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("I'm new");

        runOnServer.run(session -> {

            session.getKeycloakSessionFactory().register(ClientProviderEventListener.INSTANCE);

        });

        try {

            try (var response = getClientsApi().client(clientId).createOrUpdateClient(rep)) {
                assertEquals(201, response.getStatus());
                OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
                assertEquals("I'm new", client.getDescription());
                assertClientUuid(client);
            }

            rep.setDescription("I'm updated");
            try (var response = getClientsApi().client(clientId).createOrUpdateClient(rep)) {
                assertEquals(200, response.getStatus());
                OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
                assertEquals("I'm updated", client.getDescription());
                assertClientUuid(client);
            }

            List<ClientEvent> events = List.of(runOnServer.fetch(session -> ClientProviderEventListener.INSTANCE.events, ClientEvent[].class));

            assertEquals(List.of(new ClientEvent(EventType.CREATE, "other"), new ClientEvent(EventType.UPDATE, "other"), new ClientEvent(EventType.UPDATE, "other")), events);

        } finally {
            runOnServer.run(session -> {

                session.getKeycloakSessionFactory().unregister(ClientProviderEventListener.INSTANCE);

            });
        }
    }

    @Test
    public void putCreateOrUpdatesTypedConvenience() {
        var clientId = "typed-upsert-client";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("typed create");

        try (var response = getClientsApi().client(clientId).createOrUpdate(rep)) {
            assertThat(response.getResponse().getStatus(), is(201));
            OIDCClientRepresentation client = response.readEntity();
            assertThat(client.getDescription(), is("typed create"));
            assertClientUuid(client);
        }

        rep.setDescription("typed update");
        try (var response = getClientsApi().client(clientId).createOrUpdate(rep)) {
            assertThat(response.getResponse().getStatus(), is(200));
            OIDCClientRepresentation client = response.readEntity();
            assertThat(client.getDescription(), is("typed update"));
            assertClientUuid(client);
        }
    }

    @Test
    public void createClient() {
        var clientId = "client-123";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("I'm new");

        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), is(201));
            OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
            assertThat(client.getEnabled(), is(true));
            assertThat(client.getClientId(), is("client-123"));
            assertThat(client.getDescription(), is("I'm new"));
        }

        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), is(409));
        }
    }

    @Test
    public void createClientTypedConvenience() {
        var clientId = "typed-client-123";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("I'm typed");

        try (var response = getClientsApi().create(rep)) {
            assertThat(response.getResponse().getStatus(), is(201));
            OIDCClientRepresentation client = response.readEntity();
            assertThat(client.getEnabled(), is(true));
            assertThat(client.getClientId(), is(clientId));
            assertThat(client.getDescription(), is("I'm typed"));
            assertClientUuid(client);
        }

        try (var response = getClientsApi().create(rep)) {
            assertThat(response.getResponse().getStatus(), is(409));
        }
    }

    @Test
    public void clientTimestamps() throws JsonProcessingException {
        var clientId = "timestamp-client";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("Timestamp test client");

        long beforeCreate = runOnServer.fetch(session -> Time.currentTimeMillis(), Long.class);
        OIDCClientRepresentation created;
        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), is(201));
            created = response.readEntity(OIDCClientRepresentation.class);
        }
        long afterCreate = runOnServer.fetch(session -> Time.currentTimeMillis(), Long.class);

        assertThat(created.getCreatedTimestamp(), notNullValue());
        assertThat(created.getUpdatedTimestamp(), notNullValue());
        // During initial create the entity can be persisted and then updated again (e.g. for filling
        // additional fields), which may bump updatedTimestamp slightly above createdTimestamp.
        assertThat(created.getUpdatedTimestamp() >= created.getCreatedTimestamp(), is(true));
        assertThat(created.getCreatedTimestamp() >= beforeCreate, is(true));
        assertThat(created.getCreatedTimestamp() <= afterCreate, is(true));

        try {
            setServerTimeOffset(1);

            OIDCClientRepresentation patch = new OIDCClientRepresentation();
            patch.setDescription("Updated description");
            BaseClientRepresentation updated = getClientsApi().client(clientId)
                    .patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));
            assertThat(updated.getDescription(), is("Updated description"));
            assertThat(updated.getCreatedTimestamp(), is(created.getCreatedTimestamp()));
            assertThat(updated.getUpdatedTimestamp(), notNullValue());
            assertThat(updated.getUpdatedTimestamp() >= updated.getCreatedTimestamp(), is(true));
            assertThat(updated.getUpdatedTimestamp() > created.getUpdatedTimestamp(), is(true));
        } finally {
            setServerTimeOffset(0);
        }
    }

    @Test
    public void clientTimestampsManagement() throws JsonProcessingException {
        var clientId = "server-managed-timestamp-client";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("Server managed timestamp test client");

        OIDCClientRepresentation created;
        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), is(201));
            created = response.readEntity(OIDCClientRepresentation.class);
        }
        
        try {
            setServerTimeOffset(1);

            // PUT with a modified values succeeds - readOnly is just ignored
            OIDCClientRepresentation putRep = new OIDCClientRepresentation();
            putRep.setEnabled(false);
            putRep.setClientId(clientId);
            putRep.setCreatedTimestamp(created.getCreatedTimestamp() + 100000);
            putRep.setUpdatedTimestamp(created.getUpdatedTimestamp() + 100000);
            OIDCClientRepresentation updated = null;
            try (var response = getClientsApi().client(clientId).createOrUpdateClient(putRep)) {
                assertThat(response.getStatus(), is(200));
                updated = response.readEntity(OIDCClientRepresentation.class);
                
                checkTimestamps(clientId, created, putRep, updated);
            }
            
            setServerTimeOffset(2);
            
            // patch with a modified values succeeds - readOnly is just ignored
            OIDCClientRepresentation patchRep = new OIDCClientRepresentation();
            patchRep.setEnabled(true);
            patchRep.setCreatedTimestamp(updated.getCreatedTimestamp() + 100000);
            patchRep.setUpdatedTimestamp(updated.getUpdatedTimestamp() + 100000);

            var patched = getClientsApi().client(clientId).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patchRep)));
            checkTimestamps(clientId, created, patchRep, patched);
        } finally {
            setServerTimeOffset(0);
        }
    }

    private void checkTimestamps(String clientId, OIDCClientRepresentation created, BaseClientRepresentation rep,
            BaseClientRepresentation updated) {
        assertThat(updated.getCreatedTimestamp(), is(created.getCreatedTimestamp()));
        assertTrue(updated.getUpdatedTimestamp() > created.getUpdatedTimestamp());
        assertThat(updated.getUpdatedTimestamp(), is(not(rep.getUpdatedTimestamp())));
        
        try {
            // wait to perform the get to see if updated response timestamps remain consistent
            Thread.sleep(10);    
        } catch (InterruptedException e) {
        }
        
        var current = getClientsApi().client(clientId).getClient();
        assertThat(current.getCreatedTimestamp(), is(updated.getCreatedTimestamp()));
        assertThat(current.getUpdatedTimestamp(), is(updated.getUpdatedTimestamp()));
    }

    @Test
    public void deleteClient() {
        var clientIdToDelete = "to-delete";
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId(clientIdToDelete);
        rep.setEnabled(true);

        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
        }

        var baseClientRepresentation = getClientsApi().client(clientIdToDelete).getClient();
        assertEquals(clientIdToDelete, baseClientRepresentation.getClientId());

        try (var response = getClientsApi().client(clientIdToDelete).deleteClient()) {
            assertEquals(204, response.getStatus());
        }

        NotFoundException exception = assertThrows(
            NotFoundException.class,
            () -> getClientsApi().client(clientIdToDelete).getClient());

        assertTrue(exception.getMessage().contains("HTTP 404 Not Found"));
    }

    @Test
    public void getClientsMixedProtocols() throws JsonProcessingException {
        // Create an OIDC client with OIDC-specific fields
        OIDCClientRepresentation oidcRep = new OIDCClientRepresentation();
        oidcRep.setEnabled(true);
        oidcRep.setClientId("mixed-test-oidc");
        oidcRep.setDescription("OIDC client for mixed protocol test");
        // OIDC-specific fields
        oidcRep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.STANDARD, OIDCClientRepresentation.Flow.DIRECT_GRANT));
        oidcRep.setRedirectUris(Set.of("http://localhost:3000/callback"));
        oidcRep.setWebOrigins(Set.of("http://localhost:3000", "http://localhost:4000"));

        try (var response = getClientsApi().createClient(oidcRep)) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.readEntity(OIDCClientRepresentation.class);
            assertThat(created, notNullValue());
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
        }

        // Create a SAML client with SAML-specific fields
        SAMLClientRepresentation samlRep = new SAMLClientRepresentation();
        samlRep.setEnabled(true);
        samlRep.setClientId("mixed-test-saml");
        samlRep.setDescription("SAML client for mixed protocol test");
        // SAML-specific fields
        samlRep.setNameIdFormat(SAMLClientRepresentation.NameIdFormat.EMAIL);
        samlRep.setSignDocuments(true);
        samlRep.setSignAssertions(true);
        samlRep.setForcePostBinding(true);
        samlRep.setFrontChannelLogout(false);

        try (var response = getClientsApi().createClient(samlRep)) {
            assertEquals(201, response.getStatus());
            SAMLClientRepresentation created = response.readEntity(SAMLClientRepresentation.class);
            assertThat(created, notNullValue());
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
        }

        // Get all clients - this should work with mixed protocols
        try (Stream<BaseClientRepresentation> baseClientRepresentationStream = getClientsApi().getClients()) {
            List<BaseClientRepresentation> clients = baseClientRepresentationStream.toList();

            // Verify OIDC client with protocol-specific fields
            OIDCClientRepresentation foundOidc = clients.stream()
                    .filter(c -> "mixed-test-oidc".equals(c.getClientId()) && c instanceof OIDCClientRepresentation)
                    .map(c -> (OIDCClientRepresentation) c)
                    .findFirst()
                    .orElse(null);

            assertThat("OIDC client should be in the list", foundOidc, is(notNullValue()));
            assertThat(foundOidc.getDescription(), notNullValue());
            assertThat(foundOidc.getLoginFlows(), is(Set.of(OIDCClientRepresentation.Flow.STANDARD, OIDCClientRepresentation.Flow.DIRECT_GRANT)));
            assertThat(foundOidc.getWebOrigins(), is(Set.of("http://localhost:3000", "http://localhost:4000")));

            // Verify SAML client with protocol-specific fields
            SAMLClientRepresentation foundSaml = clients.stream()
                    .filter(c -> "mixed-test-saml".equals(c.getClientId()) && c instanceof SAMLClientRepresentation)
                    .map(c -> (SAMLClientRepresentation) c)
                    .findFirst()
                    .orElse(null);

            assertThat("SAML client should be in the list", foundSaml, is(notNullValue()));
            assertThat(foundSaml.getDescription(), notNullValue());
            assertThat(foundSaml.getNameIdFormat(), is(SAMLClientRepresentation.NameIdFormat.EMAIL));
            assertThat(foundSaml.getSignDocuments(), is(true));
            assertThat(foundSaml.getSignAssertions(), is(true));
            assertThat(foundSaml.getForcePostBinding(), is(true));
            assertThat(foundSaml.getFrontChannelLogout(), is(false));
        }


        // Get individual OIDC client and verify OIDC-specific fields
        OIDCClientRepresentation oidcClient = (OIDCClientRepresentation) getClientsApi().client(oidcRep.getClientId()).getClient();
        assertEquals("mixed-test-oidc", oidcClient.getClientId());
        assertThat(oidcClient.getLoginFlows(), is(Set.of(OIDCClientRepresentation.Flow.STANDARD, OIDCClientRepresentation.Flow.DIRECT_GRANT)));
        assertThat(oidcClient.getWebOrigins(), is(Set.of("http://localhost:3000", "http://localhost:4000")));

        // Get individual SAML client and verify SAML-specific fields
        SAMLClientRepresentation samlClient = (SAMLClientRepresentation) getClientsApi().client(samlRep.getClientId()).getClient();
        assertEquals("mixed-test-saml", samlClient.getClientId());
        assertEquals("SAML client for mixed protocol test", samlClient.getDescription());
        assertThat(samlClient.getNameIdFormat(), is(SAMLClientRepresentation.NameIdFormat.EMAIL));
        assertThat(samlClient.getSignDocuments(), is(true));
        assertThat(samlClient.getSignAssertions(), is(true));
        assertThat(samlClient.getForcePostBinding(), is(true));
        assertThat(samlClient.getFrontChannelLogout(), is(false));
        
        // test projecting only id and protocol
        try (Stream<BaseClientRepresentation> baseClientRepresentationStream = getClientsApi().getClients(new ListOptions().fields(Set.of("clientId", "protocol")))) {
            List<BaseClientRepresentation> clients = baseClientRepresentationStream.toList();
            for (BaseClientRepresentation client : clients) {
                BaseClientRepresentation toCompare = null;
                if (client.getProtocol().equals(OIDCClientRepresentation.PROTOCOL)) {
                    toCompare = new OIDCClientRepresentation();
                } else {
                    toCompare = new SAMLClientRepresentation();
                }
                toCompare.setClientId(client.getClientId());
                assertThat(client, Matchers.samePropertyValuesAs(toCompare));
            }
        }
    }
    
    @Test
    public void invalidFieldProjection() {
        BadRequestException e = assertThrows(BadRequestException.class, () -> getClientsApi().getClients(new ListOptions().fields(Set.of("unknown!"))));
        ProblemDetail problem = e.getResponse().readEntity(ProblemDetail.class);
        assertEquals(ProblemType.VALIDATION_FAILED.getType(), problem.type());
        assertEquals(List.of(new ProblemDetail.Violation("fields", "unknown! is an unknown field")), problem.violations());

        // ensure that multiple fields are interpreted correctly
        e = assertThrows(BadRequestException.class, () -> getClientsApi().getClients(new ListOptions().fields(new LinkedHashSet<>(List.of("clientId","unknown!")))));
        problem = e.getResponse().readEntity(ProblemDetail.class);
        assertEquals(ProblemType.VALIDATION_FAILED.getType(), problem.type());
        assertEquals(List.of(new ProblemDetail.Violation("fields", "unknown! is an unknown field")), problem.violations());
    }

    @Test
    public void getClientsSortByMultipleFields() {
        createSortTestClient("sort-b", "B", "beta");
        createSortTestClient("sort-a", "A", "alpha");
        createSortTestClient("sort-c", "A", "gamma");

        ListOptions listOptions = new ListOptions();
        listOptions.setFields(Set.of("clientId", "displayName"));
        listOptions.setSort(ClientSortField.DISPLAY_NAME.getApiName() + "," + ClientSortField.CLIENT_ID.getApiName());

        try (Stream<BaseClientRepresentation> clients = getClientsApi().getClients(listOptions)) {
            List<String> sortTestClientIds = clients
                    .map(BaseClientRepresentation::getClientId)
                    .filter(id -> id.startsWith("sort-"))
                    .toList();
            assertThat(sortTestClientIds, is(List.of("sort-a", "sort-c", "sort-b")));
        }
    }

    @Test
    public void getClientsSortByCreatedTimestamp() {
        try {
            setServerTimeOffset(0);
            createSortTestClient("sort-created-b", "A", "alpha");
            setServerTimeOffset(1);
            createSortTestClient("sort-created-a", "B", "beta");
            setServerTimeOffset(2);
            createSortTestClient("sort-created-c", "C", "gamma");

            ListOptions listOptions = new ListOptions();
            listOptions.setFields(Set.of("clientId"));
            listOptions.setSort(ClientSortField.CREATED_TIMESTAMP.getApiName());

            try (Stream<BaseClientRepresentation> clients = getClientsApi().getClients(listOptions)) {
                List<String> sortTestClientIds = clients
                        .map(BaseClientRepresentation::getClientId)
                        .filter(id -> id.startsWith("sort-created-"))
                        .toList();
                assertThat(sortTestClientIds, is(List.of("sort-created-b", "sort-created-a", "sort-created-c")));
            }
        } finally {
            setServerTimeOffset(0);
        }
    }

    @Test
    public void getClientsSortByUpdatedTimestamp() throws JsonProcessingException {
        try {
            setServerTimeOffset(0);
            createSortTestClient("sort-updated-a", "A", "alpha");
            setServerTimeOffset(1);
            createSortTestClient("sort-updated-b", "B", "beta");
            setServerTimeOffset(2);
            createSortTestClient("sort-updated-c", "C", "gamma");

            setServerTimeOffset(10);
            patchSortTestClient("sort-updated-c", "gamma updated");
            setServerTimeOffset(11);
            patchSortTestClient("sort-updated-a", "alpha updated");
            setServerTimeOffset(12);
            patchSortTestClient("sort-updated-b", "beta updated");

            ListOptions listOptions = new ListOptions();
            listOptions.setFields(Set.of("clientId"));
            listOptions.addSortField(ClientSortField.UPDATED_TIMESTAMP.getApiName());

            try (Stream<BaseClientRepresentation> clients = getClientsApi().getClients(listOptions)) {
                List<String> sortTestClientIds = clients
                        .map(BaseClientRepresentation::getClientId)
                        .filter(id -> id.startsWith("sort-updated-"))
                        .toList();
                assertThat(sortTestClientIds, is(List.of("sort-updated-c", "sort-updated-a", "sort-updated-b")));
            }
        } finally {
            setServerTimeOffset(0);
        }
    }

    @Test
    public void getClientsSortByMultipleFieldsDesc() {
        createSortTestClient("sort-b", "B", "beta");
        createSortTestClient("sort-a", "A", "alpha");
        createSortTestClient("sort-c", "A", "gamma");

        ListOptions listOptions = new ListOptions();
        listOptions.setFields(Set.of("clientId", "displayName"));
        listOptions.addSortField(ClientSortField.DISPLAY_NAME.getApiName(), false).addSortField(ClientSortField.CLIENT_ID.getApiName(), false);

        try (Stream<BaseClientRepresentation> clients = getClientsApi().getClients(listOptions)) {
            List<String> sortTestClientIds = clients
                    .map(BaseClientRepresentation::getClientId)
                    .filter(id -> id.startsWith("sort-"))
                    .toList();
            assertThat(sortTestClientIds, is(List.of("sort-b", "sort-c", "sort-a")));
        }
    }

    @Test
    public void getClientsSortByInvalidField() throws IOException, URISyntaxException {
        URI uri = new URIBuilder(getClientsApiUrl()).addParameter("fields", "clientId")
                .addParameter("sort", "displayName|desc,unknown").build();
        HttpGet request = new HttpGet(uri);
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            assertEquals(400, response.getStatusLine().getStatusCode());
            assertThat(EntityUtils.toString(response.getEntity()), containsString("unknown is not a sortable field"));
        }
    }

    @Test
    public void getClientsSortByMultipleFieldsViaHttp() throws IOException {
        createSortTestClient("sort-b", "B", "beta");
        createSortTestClient("sort-a", "A", "alpha");
        createSortTestClient("sort-c", "A", "gamma");

        HttpGet request = new HttpGet(getClientsApiUrl() + "?fields=clientId,displayName&sort=displayName,clientId");
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            String responseBody = EntityUtils.toString(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode(), "Response body: " + responseBody);
            List<BaseClientRepresentation> clients = mapper.readValue(
                    responseBody,
                    mapper.getTypeFactory().constructCollectionType(List.class, BaseClientRepresentation.class));
            List<String> sortTestClientIds = clients.stream()
                    .map(BaseClientRepresentation::getClientId)
                    .filter(id -> id.startsWith("sort-"))
                    .toList();
            assertThat(sortTestClientIds, is(List.of("sort-a", "sort-c", "sort-b")));
        }
    }

    @Test
    public void getClientsInvalidSortDirectionReturns400() throws IOException, URISyntaxException {
        URI uri = new URIBuilder(getClientsApiUrl()).addParameter("sort", "clientId|what").build();

        HttpGet request = new HttpGet(uri);
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            assertEquals(400, response.getStatusLine().getStatusCode());
            assertThat(EntityUtils.toString(response.getEntity()), containsString("direction must be asc or desc"));
        }
    }

    private void setServerTimeOffset(int offset) {
        runOnServer.run(session -> Time.setOffset(offset));
    }

    private void createSortTestClient(String clientId, String displayName, String description) {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDisplayName(displayName);
        rep.setDescription(description);
        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
            BaseClientRepresentation created = response.readEntity(BaseClientRepresentation.class);
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
        }
    }

    private void patchSortTestClient(String clientId, String description) throws JsonProcessingException {
        OIDCClientRepresentation patch = new OIDCClientRepresentation();
        patch.setDescription(description);
        getClientsApi().client(clientId).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(patch)));
    }

    @Test
    public void OIDCClientRepresentationValidation() {
        OIDCClientRepresentation oidcRep = new OIDCClientRepresentation();
        oidcRep.setDisplayName("something");
        oidcRep.setAppUrl("notUrl");

        try (var response = getClientsApi().createClient(oidcRep)) {
            assertThat(response, notNullValue());
            assertThat(response.getStatus(), is(400));

            var body = response.readEntity(ProblemDetail.class);
            assertThat(body.type(), is(ProblemType.VALIDATION_FAILED.getType()));
            assertThat(body.detail(), is("Provided data is invalid"));
            var violations = body.violations();
            assertThat(violations, hasItem(new ProblemDetail.Violation("clientId", "must not be blank")));
            assertThat(violations, hasItem(new ProblemDetail.Violation("appUrl", "must be a valid URL")));
        }

        oidcRep = new OIDCClientRepresentation();
        oidcRep.setClientId("some-client");
        oidcRep.setDisplayName("something");
        oidcRep.setAppUrl("notUrl");
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("missing-enabled");
        oidcRep.setAuth(auth);

        try (var response = getClientsApi().createClient(oidcRep)) {
            assertThat(response, notNullValue());
            assertThat(response.getStatus(), is(400));
            var body = response.readEntity(ProblemDetail.class);
            assertThat(body.type(), is(ProblemType.VALIDATION_FAILED.getType()));
            assertThat(body.detail(), is("Provided data is invalid"));
            var violations = body.violations();
            assertThat(violations, hasItem(new ProblemDetail.Violation("appUrl", "must be a valid URL")));
            assertThat(violations.stream().anyMatch(v -> v.field().equals("auth.method") && v.message().contains("valid client authenticator type is required")), is(true));
        }
    }

    @Test
    public void authenticationRequired() throws Exception {
        HttpGet request = new HttpGet(getClientApiUrl(testClient.getClientId()));
        setAuthHeader(request, noAccessAdminClient);
        try (var response = client.execute(request)) {
            assertEquals(403, response.getStatusLine().getStatusCode());
        }
    }

    @Test
    public void createFullClient() {
        OIDCClientRepresentation rep = getTestingFullClientRep();
        try (var response = getClientsApi().createClient(rep);) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation client = response.readEntity(OIDCClientRepresentation.class);
            rep.setUuid(client.getUuid()); // needed for the use of equals()
            assertThat(client, is(rep));
        }
    }

    @Test
    public void createFullClientWrongServiceAccountRoles() {
        OIDCClientRepresentation rep = getTestingFullClientRep();
        rep.setServiceAccountRoles(Set.of("non-existing", "bad-role"));

        try (var response = getClientsApi().createClient(rep);) {
            assertEquals(400, response.getStatus());
            assertThat(response.readEntity(String.class), containsString("Cannot assign role to the service account as it does not exist"));
        }
    }

    @Test
    public void declarativeRoleManagement() {
        // 1. Create a client with initial roles
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId("declarative-role-test");
        rep.setEnabled(true);
        rep.setRoles(Set.of("role1", "role2", "role3"));

        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.readEntity(OIDCClientRepresentation.class);
            assertThat(created.getRoles(), is(Set.of("role1", "role2", "role3")));
        }

        // 2. Update with completely new roles - should remove old ones and add new ones
        rep.setRoles(Set.of("new-role1", "new-role2"));
        try (var response = getClientsApi().client("declarative-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getRoles(), is(Set.of("new-role1", "new-role2")));
        }

        // 3. Update with partial overlap - keep some, add some, remove some
        rep.setRoles(Set.of("new-role1", "add-role3", "add-role4"));
        try (var response = getClientsApi().client("declarative-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getRoles(), is(Set.of("new-role1", "add-role3", "add-role4")));
        }

        // 4. Update with same roles - should be idempotent
        rep.setRoles(Set.of("new-role1", "add-role3", "add-role4"));
        try (var response = getClientsApi().client("declarative-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getRoles(), is(Set.of("new-role1", "add-role3", "add-role4")));
        }

        // 5. Update with empty set - should remove all roles
        rep.setRoles(Set.of());
        try (var response = getClientsApi().client("declarative-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getRoles(), is(Set.of()));
        }
    }

    @Test
    public void declarativeServiceAccountRoleManagement() {
        // 1. Create a client with service account and initial realm roles
        String defaultRealmRoles = "default-roles-%s".formatted(testRealm.getName().toLowerCase());
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId("sa-declarative-test");
        rep.setEnabled(true);

        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-secret");
        auth.setSecret("test-sa-secret");
        rep.setAuth(auth);
        rep.setServiceAccountRoles(Set.of(defaultRealmRoles, "offline_access"));

        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.readEntity(OIDCClientRepresentation.class);
            assertThat(created.getServiceAccountRoles(), is(Set.of(defaultRealmRoles, "offline_access")));
        }

        // 2. Update with completely new roles - should remove old ones and add new ones
        rep.setServiceAccountRoles(Set.of("uma_authorization", "offline_access"));
        try (var response = getClientsApi().client("sa-declarative-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of("uma_authorization", "offline_access")));
        }

        // 3. Update with partial overlap - keep some, add some, remove some
        rep.setServiceAccountRoles(Set.of("offline_access", defaultRealmRoles));
        try (var response = getClientsApi().client("sa-declarative-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of("offline_access", defaultRealmRoles)));
        }

        // 4. Update with same roles - should be idempotent
        rep.setServiceAccountRoles(Set.of("offline_access", defaultRealmRoles));
        try (var response = getClientsApi().client("sa-declarative-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of("offline_access", defaultRealmRoles)));
        }

        // 5. Update with empty set - should remove all roles
        rep.setServiceAccountRoles(Set.of());
        try (var response = getClientsApi().client("sa-declarative-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of()));
        }
    }

    @Test
    public void declarativeServiceAccountClientRoleManagement() {
        String defaultRealmRoles = "default-roles-%s".formatted(testRealm.getName().toLowerCase());
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setClientId("sa-client-role-test");
        rep.setEnabled(true);
        rep.setRoles(Set.of("my-client-role"));
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        rep.setServiceAccountRoles(Set.of(defaultRealmRoles, "offline_access"));

        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(ClientIdAndSecretAuthenticator.PROVIDER_ID);
        rep.setAuth(auth);

        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.readEntity(OIDCClientRepresentation.class);
            assertThat(created.getRoles(), is(Set.of("my-client-role")));
            assertThat(created.getServiceAccountRoles(), is(Set.of(defaultRealmRoles, "offline_access")));
            rep = created;
        }

        rep.setServiceAccountRoles(Set.of(defaultRealmRoles, "offline_access", "my-client-role"));
        try (var response = getClientsApi().client("sa-client-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of(defaultRealmRoles, "offline_access", "my-client-role")));
        }

        rep.setServiceAccountRoles(Set.of(defaultRealmRoles, "offline_access"));
        try (var response = getClientsApi().client("sa-client-role-test").createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getServiceAccountRoles(), is(Set.of(defaultRealmRoles, "offline_access")));
            assertThat(updated.getRoles(), is(Set.of("my-client-role")));
        }
    }
    
    @Test
    public void unknownRealmAccessForbidden() throws Exception {
        HttpGet request = new HttpGet("http://localhost:8080/admin/api/foo/clients/v2");
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(401));
            EntityUtils.consumeQuietly(response.getEntity());
        }
    }

    @Test
    public void versionedClientsApi() throws Exception {
        final var ADMIN_API_URL = "http://localhost:8080/admin/api/master";

        // no version specified - default
        HttpGet request = new HttpGet(ADMIN_API_URL + "/clients");
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(405)); // 405 for now due to the preflight check (needs to be fixed)
        }

        // v2 specified
        request = new HttpGet(ADMIN_API_URL + "/clients/v2");
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(200));
            EntityUtils.consumeQuietly(response.getEntity());
        }

        // invalid version
        request = new HttpGet(ADMIN_API_URL + "/clients/4");
        setAuthHeader(request);
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(405)); // 405 for now due to the preflight check (needs to be fixed)
        }
    }

    @Test
    public void preflight() throws Exception {
        HttpOptions request = new HttpOptions(getClientsApiUrl());
        request.setHeader(ORIGIN_HEADER, "http://localhost:8080");

        // we can improve preflight logic in follow-up issues
        try (var response = client.execute(request)) {
            assertThat(response.getStatusLine().getStatusCode(), is(200));
            var header = response.getFirstHeader(ACCESS_CONTROL_ALLOW_METHODS);
            assertThat(header, notNullValue());
            assertThat(header.getValue(), is("DELETE, POST, GET, PUT"));
        }
    }

    @Test
    public void createClientWithInvalidRedirectUriFragment() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-invalid-fragment");
        rep.setRedirectUris(Set.of("http://localhost:3000#fragment"));
        assertClientCreationFailsWithError(rep, "A redirect URI must not contain an URL fragment");
    }

    @Test
    public void createClientWithInvalidRedirectUriScheme() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-invalid-scheme");
        rep.setRedirectUris(Set.of("javascript:alert(1)"));
        assertClientCreationFailsWithError(rep, "Redirect URI must be an absolute URI (include scheme like https://) when Root URL is not set");
    }

    @Test
    @Disabled("Root URL fragment validation not yet implemented in V2 API")
    public void createClientWithInvalidRootUrl() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-invalid-root-url");
        rep.setAppUrl("http://localhost:3000#fragment");
        assertClientCreationFailsWithError(rep, "Redirect URI must be an absolute URI (include scheme like https://) when Root URL is not set");
    }

    @Test
    public void createSamlClientWithInvalidRedirectUriFragment() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-invalid-fragment");
        rep.setRedirectUris(Set.of("http://localhost:3000#fragment"));
        assertClientCreationFailsWithError(rep, "A redirect URI must not contain an URL fragment");
    }

    @Test
    public void createSamlClientWithInvalidRedirectUriScheme() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-invalid-scheme");
        rep.setRedirectUris(Set.of("javascript:alert(1)"));
        assertClientCreationFailsWithError(rep, "Redirect URI must be an absolute URI (include scheme like https://) when Root URL is not set");
    }

    @Test
    @Disabled("Root URL fragment validation not yet implemented in V2 API")
    public void createSamlClientWithInvalidRootUrl() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-invalid-root-url");
        rep.setAppUrl("http://localhost:3000#fragment");
        assertClientCreationFailsWithError(rep, "Root URL must not contain an URL fragment");
    }

    @Test
    public void updateClientWithInvalidRedirectUriFragment() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-update-invalid-fragment");
        rep.setRedirectUris(Set.of("http://localhost:3000#fragment"));
        assertClientUpdateFailsWithError(rep, "A redirect URI must not contain an URL fragment");
    }

    @Test
    public void updateClientWithInvalidRedirectUriScheme() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-update-invalid-scheme");
        rep.setRedirectUris(Set.of("javascript:alert(1)"));
        assertClientCreationFailsWithError(rep, "Redirect URI must be an absolute URI (include scheme like https://) when Root URL is not set");
    }

    @Test
    @Disabled("Root URL fragment validation not yet implemented in V2 API")
    public void updateClientWithInvalidRootUrl() throws Exception {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("client-update-invalid-root-url");
        rep.setAppUrl("http://localhost:3000#fragment");
        assertClientUpdateFailsWithError(rep, "Root URL must not contain an URL fragment");
    }

    @Test
    public void updateSamlClientWithInvalidRedirectUriFragment() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-update-invalid-fragment");
        rep.setRedirectUris(Set.of("http://localhost:3000#fragment"));
        assertClientCreationFailsWithError(rep, "A redirect URI must not contain an URL fragment");
    }

    @Test
    public void updateSamlClientWithInvalidRedirectUriScheme() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-update-invalid-scheme");
        rep.setRedirectUris(Set.of("javascript:alert(1)"));
        assertClientCreationFailsWithError(rep, "Redirect URI must be an absolute URI (include scheme like https://) when Root URL is not set");
    }

    @Test
    @Disabled("Root URL fragment validation not yet implemented in V2 API")
    public void updateSamlClientWithInvalidRootUrl() throws Exception {
        SAMLClientRepresentation rep = new SAMLClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId("saml-client-update-invalid-root-url");
        rep.setAppUrl("http://localhost:3000#fragment");
        assertClientUpdateFailsWithError(rep, "Root URL must not contain an URL fragment");
    }

    /**
     * Asserts that client secret is generated when the secret field is not set.
     */
    @ParameterizedTest
    @ValueSource(strings = {ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID})
    void createClientWithPostAndGeneratedSecret(String authenticationMethod) {
        String clientId = authenticationMethod + "-generation-post";
        OIDCClientRepresentation client = new OIDCClientRepresentation();
        client.setClientId(clientId);
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret(null);
        client.setAuth(auth);

        try (var response = getClientsApi().createClient(client)) {
            var createdClient = response.readEntity(OIDCClientRepresentation.class);
            assertThat(createdClient.getAuth(), notNullValue());
            assertThat(createdClient.getAuth().getSecret(), Matchers.not(emptyOrNullString()));
        }

        // make sure that the created model was persisted and GET method returns the newly generated secret
        var persistedClient = (OIDCClientRepresentation) getClientsApi().client(clientId).getClient();
        assertEquals(clientId, persistedClient.getClientId());
        assertThat(persistedClient.getAuth().getSecret(), Matchers.not(emptyOrNullString()));
    }

    /**
     * Asserts that the client secret is not generated for authentication methods other than the client secret.
     */
    @Test
    void createJwtClientWithoutSecret() throws IOException {
        String clientId = "jwt-client-generation-post";
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(JWTClientAuthenticator.PROVIDER_ID);
        auth.setSecret(null);

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), nullValue());
    }

    /**
     * Asserts that the client secret is generated when a public client is patched with the client secret method.
     */
    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void patchedOriginallyPublicClientHasSecretGenerated(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-pub-generation-patch";

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(null, clientId);
        assertThat(createdAuth, nullValue());

        OIDCClientRepresentation.Auth authWithoutSecret = new OIDCClientRepresentation.Auth();
        authWithoutSecret.setMethod(authenticationMethod);
        authWithoutSecret.setSecret(null);
        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatch(authWithoutSecret, clientId);
        assertThat(patchedAuth, notNullValue());
        String newlyGeneratedSecret = patchedAuth.getSecret();
        assertThat(newlyGeneratedSecret, not(emptyOrNullString()));
    }

    /**
     * Asserts that the client secret is generated when a client JWT is patched with the client secret method.
     */
    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void patchedOriginallyJwtClientHasSecretGenerated(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-jwt-generation-patch";

        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(JWTClientAuthenticator.PROVIDER_ID);
        auth.setSecret("hush-hush");

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        OIDCClientRepresentation.Auth authWithoutSecret = new OIDCClientRepresentation.Auth();
        authWithoutSecret.setMethod(authenticationMethod);
        authWithoutSecret.setSecret(null);
        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatchRawAuth(clientId,
                "{\"method\":\"" + authenticationMethod + "\",\"secret\":null}");
        assertThat(patchedAuth, notNullValue());
        String newlyGeneratedSecret = patchedAuth.getSecret();
        assertThat(newlyGeneratedSecret, not(is(createdAuth.getSecret())));
    }

    /**
     * Asserts that the client secret is regenerated when a client is patched with the empty secret field.
     */
    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void patchedClientSecretIsRegenerated(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-re-generation-patch";

        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret("shushy");

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatchRawAuth(clientId, "{\"secret\":null}");
        assertThat(patchedAuth, notNullValue());
        String newlyGeneratedSecret = patchedAuth.getSecret();
        assertThat(newlyGeneratedSecret, not(is(createdAuth.getSecret())));
    }

    /**
     * Asserts that the confidential client is turned into public one when we explicitly set auth config field with null.
     */
    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void patchTurnsConfidentialClientIntoPublicOne(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-patch-into-public-cl";

        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret("shushy");

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatch(null, clientId, "auth", null);
        assertThat(patchedAuth, nullValue());
    }

    @Test
    void patchAuthMethodAndAssertExistingSecretDidNotChange() throws IOException {
        String clientId = "patch-auth-method-switch";

        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(ClientIdAndSecretAuthenticator.PROVIDER_ID);
        auth.setSecret("shushy");

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getMethod(), is(auth.getMethod()));
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        // just change auth method and expect that the secret is still same
        OIDCClientRepresentation.Auth authWithoutSecret = new OIDCClientRepresentation.Auth();
        authWithoutSecret.setMethod(JWTClientSecretAuthenticator.PROVIDER_ID);
        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatch(authWithoutSecret, clientId);
        assertThat(patchedAuth, notNullValue());
        assertThat(patchedAuth.getMethod(), is(authWithoutSecret.getMethod()));
        assertThat(patchedAuth.getSecret(), is(createdAuth.getSecret()));
    }

    /**
     * Asserts that the confidential client has still the client secret set if field is left out.
     */
    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void patchedClientWithSecretRetainSecret(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-patched-other-fields";
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret("shushy");

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPost(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        OIDCClientRepresentation.Auth patchedAuth = getResultingAuthConfigPatch(null, clientId);
        assertThat(patchedAuth, notNullValue());
        assertThat(patchedAuth.getSecret(), is(auth.getSecret()));
    }

    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void putUpdateWithNullSecretFails(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-validation-update-put";
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret(clientId);

        OIDCClientRepresentation.Auth createdAuth = getResultingAuthConfigPut(auth, clientId);
        assertThat(createdAuth, notNullValue());
        assertThat(createdAuth.getSecret(), is(auth.getSecret()));

        auth.setSecret(null);
        var assertionError = assertThrows(AssertionError.class, () -> getResultingAuthConfigPut(auth, clientId));
        assertThat(assertionError.getMessage(), Matchers.containsString("was <400>"));
    }

    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void expectValidationFailureForCreatePutWithoutSecret(String authenticationMethod) {
        String clientId = authenticationMethod + "-validation-create-put";
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret(null);

        var assertionError = assertThrows(AssertionError.class, () -> getResultingAuthConfigPut(auth, clientId));
        assertThat(assertionError.getMessage(), Matchers.containsString("was <400>"));
    }

    @ParameterizedTest
    @ValueSource(strings = { ClientIdAndSecretAuthenticator.PROVIDER_ID, JWTClientSecretAuthenticator.PROVIDER_ID })
    void usePutToTurnConfidentialClientToPublicOne(String authenticationMethod) throws IOException {
        String clientId = authenticationMethod + "-put-to-public-cl";
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(authenticationMethod);
        auth.setSecret("top-secret");

        OIDCClientRepresentation.Auth putAuth = getResultingAuthConfigPut(auth, clientId);
        assertThat(putAuth, notNullValue());
        assertThat(putAuth.getSecret(), is(auth.getSecret()));

        // now turn this client to public one
        putAuth = getResultingAuthConfigPut(null, clientId);
        assertThat(putAuth, nullValue());
    }

    @Test
    void putAndPatchWithNullCollectionsClearsCollections() throws IOException {
        String clientId = "null-collections-client";
        Set<OIDCClientRepresentation.Flow> allMappedFlows = Set.of(
                OIDCClientRepresentation.Flow.STANDARD,
                OIDCClientRepresentation.Flow.IMPLICIT,
                OIDCClientRepresentation.Flow.DIRECT_GRANT,
                OIDCClientRepresentation.Flow.SERVICE_ACCOUNT);

        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        rep.setWebOrigins(Set.of("http://localhost"));
        rep.setRoles(Set.of("role1"));
        rep.setLoginFlows(allMappedFlows);
        rep.setServiceAccountRoles(Set.of("offline_access"));
        OIDCClientRepresentation.Auth auth = new OIDCClientRepresentation.Auth();
        auth.setMethod(ClientIdAndSecretAuthenticator.PROVIDER_ID);
        auth.setSecret("top-secret");
        rep.setAuth(auth);

        try (var response = getClientsApi().createClient(rep)) {
            assertEquals(201, response.getStatus());
            OIDCClientRepresentation created = response.readEntity(OIDCClientRepresentation.class);
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
            assertThat(created.getLoginFlows(), is(allMappedFlows));
            assertThat(created.getRedirectUris(), is(Set.of("http://localhost/callback")));
            assertThat(created.getWebOrigins(), is(Set.of("http://localhost")));
            assertThat(created.getRoles(), is(Set.of("role1")));
            assertThat(created.getServiceAccountRoles(), is(Set.of("offline_access")));
        }

        // PATCH with explicit nulls clears all OIDC collections instead of preserving null or throwing NPE
        HttpPatch patchRequest = new HttpPatch(getClientApiUrl(clientId));
        setAuthHeader(patchRequest);
        patchRequest.setHeader(HttpHeaders.CONTENT_TYPE, PatchTypeNames.JSON_MERGE);
        patchRequest.setEntity(new StringEntity(
                "{\"loginFlows\":null,\"redirectUris\":null,\"webOrigins\":null,\"roles\":null,\"serviceAccountRoles\":null}",
                StandardCharsets.UTF_8));
        try (var response = client.execute(patchRequest)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode(), "Response body: " + body);
            OIDCClientRepresentation patched = mapper.readValue(body, OIDCClientRepresentation.class);
            assertThat(patched.getLoginFlows(), empty());
            assertThat(patched.getRedirectUris(), empty());
            assertThat(patched.getWebOrigins(), empty());
            assertThat(patched.getRoles(), empty());
            assertThat(patched.getServiceAccountRoles(), empty());
        }
        OIDCClientRepresentation afterPatch = (OIDCClientRepresentation) getClientsApi().client(clientId).getClient();
        assertThat(afterPatch.getLoginFlows(), empty());
        assertThat(afterPatch.getRedirectUris(), empty());
        assertThat(afterPatch.getWebOrigins(), empty());
        assertThat(afterPatch.getRoles(), empty());
        assertThat(afterPatch.getServiceAccountRoles(), empty());

        // Re-populate all collections before testing PUT with explicit nulls
        try (var response = getClientsApi().client(clientId).createOrUpdateClient(rep)) {
            assertEquals(200, response.getStatus());
            OIDCClientRepresentation updated = response.readEntity(OIDCClientRepresentation.class);
            assertThat(updated.getLoginFlows(), is(allMappedFlows));
            assertThat(updated.getRedirectUris(), is(Set.of("http://localhost/callback")));
            assertThat(updated.getWebOrigins(), is(Set.of("http://localhost")));
            assertThat(updated.getRoles(), is(Set.of("role1")));
            assertThat(updated.getServiceAccountRoles(), is(Set.of("offline_access")));
        }

        // PUT with explicit nulls clears all OIDC collections instead of preserving null or throwing NPE
        HttpPut putRequest = new HttpPut(getClientApiUrl(clientId));
        setAuthHeader(putRequest);
        putRequest.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON);
        String putBody = String.format(Locale.ROOT,
                "{\"protocol\":\"openid-connect\",\"clientId\":\"%s\",\"enabled\":true,"
                        + "\"auth\":{\"method\":\"client-secret\",\"secret\":\"top-secret\"},"
                        + "\"loginFlows\":null,\"redirectUris\":null,\"webOrigins\":null,"
                        + "\"roles\":null,\"serviceAccountRoles\":null}",
                clientId);
        putRequest.setEntity(new StringEntity(putBody, StandardCharsets.UTF_8));
        try (var response = client.execute(putRequest)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode(), "Response body: " + body);
            OIDCClientRepresentation putResult = mapper.readValue(body, OIDCClientRepresentation.class);
            assertThat(putResult.getLoginFlows(), empty());
            assertThat(putResult.getRedirectUris(), empty());
            assertThat(putResult.getWebOrigins(), empty());
            assertThat(putResult.getRoles(), empty());
            assertThat(putResult.getServiceAccountRoles(), empty());
        }
        OIDCClientRepresentation afterPut = (OIDCClientRepresentation) getClientsApi().client(clientId).getClient();
        assertThat(afterPut.getLoginFlows(), empty());
        assertThat(afterPut.getRedirectUris(), empty());
        assertThat(afterPut.getWebOrigins(), empty());
        assertThat(afterPut.getRoles(), empty());
        assertThat(afterPut.getServiceAccountRoles(), empty());

        // POST create with explicit nulls succeeds with empty collections
        String createClientId = "post-null-collections-client";
        HttpPost postRequest = new HttpPost(getClientsApiUrl());
        setAuthHeader(postRequest);
        postRequest.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON);
        String postBody = String.format(Locale.ROOT,
                "{\"protocol\":\"openid-connect\",\"clientId\":\"%s\",\"enabled\":true,"
                        + "\"loginFlows\":null,\"redirectUris\":null,\"webOrigins\":null,"
                        + "\"roles\":null,\"serviceAccountRoles\":null}",
                createClientId);
        postRequest.setEntity(new StringEntity(postBody, StandardCharsets.UTF_8));
        try (var response = client.execute(postRequest)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(201, response.getStatusLine().getStatusCode(), "Response body: " + body);
            OIDCClientRepresentation created = mapper.readValue(body, OIDCClientRepresentation.class);
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
            assertThat(created.getLoginFlows(), empty());
            assertThat(created.getRedirectUris(), empty());
            assertThat(created.getWebOrigins(), empty());
            assertThat(created.getRoles(), empty());
            assertThat(created.getServiceAccountRoles(), empty());
        }

        // SAML PATCH and PUT with explicit null redirectUris and roles clear both collections
        String samlClientId = "saml-null-collections-client";
        SAMLClientRepresentation samlRep = new SAMLClientRepresentation();
        samlRep.setEnabled(true);
        samlRep.setClientId(samlClientId);
        samlRep.setRedirectUris(Set.of("http://localhost/saml/callback"));
        samlRep.setRoles(Set.of("saml-role"));
        try (var response = getClientsApi().createClient(samlRep)) {
            assertEquals(201, response.getStatus());
            SAMLClientRepresentation created = response.readEntity(SAMLClientRepresentation.class);
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
            assertThat(created.getRedirectUris(), is(Set.of("http://localhost/saml/callback")));
            assertThat(created.getRoles(), is(Set.of("saml-role")));
        }

        HttpPatch samlPatch = new HttpPatch(getClientApiUrl(samlClientId));
        setAuthHeader(samlPatch);
        samlPatch.setHeader(HttpHeaders.CONTENT_TYPE, PatchTypeNames.JSON_MERGE);
        samlPatch.setEntity(new StringEntity("{\"redirectUris\":null,\"roles\":null}", StandardCharsets.UTF_8));
        try (var response = client.execute(samlPatch)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode(), "Response body: " + body);
            SAMLClientRepresentation patched = mapper.readValue(body, SAMLClientRepresentation.class);
            assertThat(patched.getRedirectUris(), empty());
            assertThat(patched.getRoles(), empty());
        }
        SAMLClientRepresentation afterSamlPatch = (SAMLClientRepresentation) getClientsApi().client(samlClientId).getClient();
        assertThat(afterSamlPatch.getRedirectUris(), empty());
        assertThat(afterSamlPatch.getRoles(), empty());

        try (var response = getClientsApi().client(samlClientId).createOrUpdateClient(samlRep)) {
            assertEquals(200, response.getStatus());
        }
        HttpPut samlPut = new HttpPut(getClientApiUrl(samlClientId));
        setAuthHeader(samlPut);
        samlPut.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON);
        String samlPutBody = String.format(Locale.ROOT,
                "{\"protocol\":\"saml\",\"clientId\":\"%s\",\"enabled\":true,\"redirectUris\":null,\"roles\":null}",
                samlClientId);
        samlPut.setEntity(new StringEntity(samlPutBody, StandardCharsets.UTF_8));
        try (var response = client.execute(samlPut)) {
            String body = EntityUtils.toString(response.getEntity());
            assertEquals(200, response.getStatusLine().getStatusCode(), "Response body: " + body);
            SAMLClientRepresentation putResult = mapper.readValue(body, SAMLClientRepresentation.class);
            assertThat(putResult.getRedirectUris(), empty());
            assertThat(putResult.getRoles(), empty());
        }
        SAMLClientRepresentation afterSamlPut = (SAMLClientRepresentation) getClientsApi().client(samlClientId).getClient();
        assertThat(afterSamlPut.getRedirectUris(), empty());
        assertThat(afterSamlPut.getRoles(), empty());
    }

    private OIDCClientRepresentation.Auth getResultingAuthConfigPost(OIDCClientRepresentation.Auth auth, String clientId, String... additionalFields) throws IllegalArgumentException {
        var rep = getResultingClientRep(auth, clientId, additionalFields);
        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), Matchers.anyOf(is(201), is(200)));
            OIDCClientRepresentation createdClient = response.readEntity(OIDCClientRepresentation.class);
            return assertClientEnabledIdDescriptionAndAuth(rep, createdClient);
        }
    }

    private OIDCClientRepresentation.Auth getResultingAuthConfigPut(OIDCClientRepresentation.Auth auth, String clientId, String... additionalFields) throws IllegalArgumentException {
        var rep = getResultingClientRep(auth, clientId, additionalFields);
        try (var response = getClientsApi().client(clientId).createOrUpdateClient(rep)) {
            assertThat(response.getStatus(), Matchers.anyOf(is(201), is(200)));
            OIDCClientRepresentation createdClient = response.readEntity(OIDCClientRepresentation.class);
            return assertClientEnabledIdDescriptionAndAuth(rep, createdClient);
        }
    }

    private OIDCClientRepresentation.Auth getResultingAuthConfigPatch(OIDCClientRepresentation.Auth auth, String clientId, String... additionalFields) throws IllegalArgumentException, JsonProcessingException {
        var rep = getResultingClientRep(auth, clientId, additionalFields);
        OIDCClientRepresentation createdClient = (OIDCClientRepresentation) getClientsApi().client(clientId).patchClient(new ByteArrayInputStream(mapper.writeValueAsBytes(rep)));
        return assertClientEnabledIdDescriptionAndAuth(rep, createdClient);
    }

    /**
     * Applies a JSON merge patch with a raw {@code auth} object fragment (must include {@code "secret":null} when rotating secrets).
     */
    private OIDCClientRepresentation.Auth getResultingAuthConfigPatchRawAuth(String clientId, String authObjectJson) throws JsonProcessingException {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("I'm OIDC Client");
        rep.setAuth(mapper.readValue(authObjectJson, OIDCClientRepresentation.Auth.class));
        String body = String.format(Locale.ROOT,
                "{\"enabled\":true,\"clientId\":\"%s\",\"description\":\"I'm OIDC Client\",\"auth\":%s}",
                clientId, authObjectJson);
        OIDCClientRepresentation createdClient = (OIDCClientRepresentation) getClientsApi().client(clientId).patchClient(
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        return assertClientEnabledIdDescriptionAndAuth(rep, createdClient);
    }

    private OIDCClientRepresentation getResultingClientRep(OIDCClientRepresentation.Auth auth, String clientId, String... additionalFields) throws IllegalArgumentException {
        OIDCClientRepresentation rep = new OIDCClientRepresentation();
        rep.setEnabled(true);
        rep.setClientId(clientId);
        rep.setDescription("I'm OIDC Client");
        rep.setRedirectUris(Set.of("http://localhost/callback"));
        rep.setAuth(auth);

        if (additionalFields.length % 2 != 0) {
            throw new IllegalArgumentException("Additional fields must always specify both field name and key");
        }
        for (int i = 0; i < additionalFields.length; i += 2) {
            rep.setAdditionalField(additionalFields[i], additionalFields[i + 1]);
        }

        return rep;
    }

    private OIDCClientRepresentation.Auth assertClientEnabledIdDescriptionAndAuth(OIDCClientRepresentation expected, OIDCClientRepresentation actual){
        assertThat(actual.getEnabled(), is(expected.getEnabled()));
        assertThat(actual.getClientId(), is(expected.getClientId()));
        assertThat(actual.getDescription(), is(expected.getDescription()));
        if (expected.getAuth() != null) {
            assertThat(actual.getAuth(), notNullValue());
            if (expected.getAuth().getMethod() != null) {
                assertThat(actual.getAuth().getMethod(), is(expected.getAuth().getMethod()));
            }
        }
        return actual.getAuth();
    }

    /**
     * Helper method to verify that client creation fails with the expected validation error.
     * This verifies that ValidationUtil.validateClient is called after the full model is populated.
     */
    private void assertClientCreationFailsWithError(BaseClientRepresentation rep, String expectedErrorMessage) throws Exception {
        try (var response = getClientsApi().createClient(rep)) {
            assertThat(response.getStatus(), is(400));
            String body = response.readEntity(String.class);
            assertThat(body, containsString(expectedErrorMessage));
        }
    }

    /**
     * Helper method to verify that client update fails with the expected validation error.
     * First creates a valid client, then attempts to update it with invalid data.
     */
    private void assertClientUpdateFailsWithError(BaseClientRepresentation rep, String expectedErrorMessage) throws Exception {
        String clientId = rep.getClientId();

        // First, create a valid client
        BaseClientRepresentation validRep;
        if (rep instanceof SAMLClientRepresentation) {
            validRep = new SAMLClientRepresentation();
        } else {
            validRep = new OIDCClientRepresentation();
        }
        validRep.setClientId(clientId);
        validRep.setEnabled(true);

        try (var response = getClientsApi().createClient(validRep)) {
            assertThat(response.getStatus(), is(201));
            BaseClientRepresentation created = response.readEntity(BaseClientRepresentation.class);
            assertThat(created, notNullValue());
            testRealm.cleanup().add(realm -> realm.clients().delete(created.getUuid()));
        }

        // Now try to update with invalid data
        try (var response = getClientsApi().client(clientId).createOrUpdateClient(rep)) {
            assertThat(response.getStatus(), is(400));
            String body = response.readEntity(String.class);
            assertThat(body, containsString(expectedErrorMessage));
        }
    }

    private void assertClientUuid(BaseClientRepresentation client) {
        assertThat(client.getUuid(), matchesPattern("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }

    private OIDCClientRepresentation getTestingFullClientRep() {
        var rep = new OIDCClientRepresentation();
        rep.setClientId("my-client");
        rep.setDisplayName("My Client");
        rep.setDescription("This is My Client");
        rep.setEnabled(true);
        rep.setAppUrl("http://localhost:3000");
        rep.setRedirectUris(Set.of("http://localhost:3000", "http://localhost:3001"));
        var auth = new OIDCClientRepresentation.Auth();
        auth.setMethod("client-jwt");
        auth.setSecret("secret-1234");
        // no certificate inside the old rep
        // auth.setCertificate("certificate-5678");
        rep.setAuth(auth);
        rep.setWebOrigins(Set.of("http://localhost:4000", "http://localhost:4001"));
        rep.setRoles(Set.of("view-consent", "manage-account"));
        rep.setLoginFlows(Set.of(OIDCClientRepresentation.Flow.SERVICE_ACCOUNT));
        // TODO when roles are not set and SA is enabled, the default role 'default-roles-master' for the SA is used for the master realm
        rep.setServiceAccountRoles(Set.of("default-roles-%s".formatted(testRealm.getName()).toLowerCase()));
        // not implemented yet
        // rep.setAdditionalFields(Map.of("key1", "val1", "key2", "val2"));
        return rep;
    }

    public static class AdminV2Config implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.CLIENT_ADMIN_API_V2);
        }
    }

    public static class NoAccessRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.clients(ClientBuilder.create("myclient")
                    .secret("mysecret")
                    .serviceAccountsEnabled(true));
            return realm;
        }
    }

    public static class TestClientConfig implements ClientConfig {
        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.redirectUris("http://localhost/callback");
        }
    }
}
