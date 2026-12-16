/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.admin;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ProtocolMappersResource;
import org.keycloak.admin.client.resource.RoleMappingResource;
import org.keycloak.admin.client.resource.RolesResource;
import org.keycloak.authentication.authenticators.client.ClientIdAndSecretAuthenticator;
import org.keycloak.authentication.authenticators.client.JWTClientSecretAuthenticator;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.AccountRoles;
import org.keycloak.models.CibaConfig;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.SystemClientUtil;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.client.authentication.JWTClientSecretCredentialsProvider;
import org.keycloak.protocol.saml.SamlConfigAttributes;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.representations.adapters.action.GlobalRequestResult;
import org.keycloak.representations.adapters.action.PushNotBeforeAction;
import org.keycloak.representations.adapters.action.TestAvailabilityAction;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.UserSessionRepresentation;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.TestApp;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectTestApp;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.RoleBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.Assert;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.tests.utils.admin.AdminEventPaths;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.RegisterNodeResponse;
import org.keycloak.testsuite.util.oauth.UnregisterNodeResponse;

import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static java.util.Arrays.asList;

import static org.keycloak.models.Constants.OIDC_PROTOCOL;
import static org.keycloak.models.Constants.REALM_MANAGEMENT_CLIENT_ID;
import static org.keycloak.models.Constants.defaultClients;
import static org.keycloak.representations.idm.ComponentRepresentation.SECRET_VALUE;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@KeycloakIntegrationTest
public class ClientTest {

    private static final String TEST_CLIENT_ID = "my-app";
    private static final String TEST_CLIENT_DESCRIPTION = "my-app description";
    private static final String TEST_USER_USERNAME = "test-user@localhost";
    private static final String TEST_USER_PASSWORD = "password";

    @InjectRealm(ref = "default", config = ClientTestRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectRealm(ref = "master", attachTo = "master")
    ManagedRealm managedMasterRealm;

    @InjectOAuthClient(realmRef = "default", kcAdmin = true)
    OAuthClient oauth;

    @InjectTestApp
    TestApp testApp;

    @InjectAdminEvents(realmRef = "default")
    AdminEvents adminEvents;

    @InjectRunOnServer(realmRef = "default")
    RunOnServerClient runOnServer;

    @Test
    public void getClients() {
        Assert.assertNames(managedRealm.admin().clients().findAll(), "account", "account-console", "realm-management", "security-admin-console", "broker", "test-app", Constants.ADMIN_CLI_CLIENT_ID);
    }

    @Test
    public void getRealmClients() {
        assertTrue(managedRealm.admin().clients().findAll().stream().filter(client -> client.getAttributes().get(Constants.REALM_CLIENT).equals("true"))
                .map(ClientRepresentation::getClientId)
                .allMatch(clientId -> clientId.equals(Constants.REALM_MANAGEMENT_CLIENT_ID) || clientId.equals(Constants.BROKER_SERVICE_CLIENT_ID) || clientId.endsWith("-realm")));
    }

    @Test
    public void realmClientAttributeIsNotPersistedOnUpdate() {
        ClientRepresentation client = createClient();
        ClientResource clientResource = managedRealm.admin().clients().get(client.getId());

        ClientRepresentation stored = clientResource.toRepresentation();
        assertThat(stored.getAttributes(), Matchers.hasEntry(Constants.REALM_CLIENT, "false"));

        // write the representation straight back, changing nothing
        clientResource.update(stored);
        adminEvents.poll();

        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName("default");
            ClientModel clientModel = realm.getClientByClientId("my-app");
            Assertions.assertFalse(clientModel.getAttributes().containsKey(Constants.REALM_CLIENT));
        });

        // the attribute is still computed for every read
        assertThat(clientResource.toRepresentation().getAttributes(), Matchers.hasEntry(Constants.REALM_CLIENT, "false"));
    }

    private ClientRepresentation createClient() {
        return createClient(null);
    }

    private ClientRepresentation createClient(String protocol) {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId(TEST_CLIENT_ID);
        rep.setDescription(TEST_CLIENT_DESCRIPTION);
        rep.setEnabled(true);
        rep.setPublicClient(true);
        if (protocol != null) {
            rep.setProtocol(protocol);
        }
        Response response = managedRealm.admin().clients().create(rep);
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), TEST_CLIENT_ID).toRepresentation();

        assertEquals(TEST_CLIENT_ID, found.getClientId());
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(id), rep, ResourceType.CLIENT);

        rep.setId(id);

        return rep;
    }

    private ClientRepresentation createClientNonPublic(Consumer<ClientRepresentation> additionalStep) {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId(TEST_CLIENT_ID);
        rep.setDescription(TEST_CLIENT_DESCRIPTION);
        rep.setEnabled(true);
        rep.setPublicClient(false);

        additionalStep.accept(rep);

        Response response = managedRealm.admin().clients().create(rep);
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), TEST_CLIENT_ID).toRepresentation();

        assertEquals(TEST_CLIENT_ID, found.getClientId());
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(id), rep, ResourceType.CLIENT);

        rep.setId(id);

        return rep;
    }

    @Test
    public void createClientVerifyWithSecret() {
        String id = createClientNonPublic((rep) -> {}).getId();

        ClientResource client = managedRealm.admin().clients().get(id);
        assertNotNull(client);
        assertNotNull(client.toRepresentation().getSecret());
        Assert.assertNames(managedRealm.admin().clients().findAll(), "account", "account-console", "realm-management", "security-admin-console", "broker", TEST_CLIENT_ID, "test-app", Constants.ADMIN_CLI_CLIENT_ID);
    }

    // Issue 48868
    @Test
    public void createBearerOnlyClientVerifyWithSecret() {
        String id = createClientNonPublic((rep) -> rep.setBearerOnly(true))
                .getId();

        ClientResource client = managedRealm.admin().clients().get(id);
        assertNotNull(client);
        assertNotNull(client.toRepresentation().getSecret());
        Assert.assertNames(managedRealm.admin().clients().findAll(), "account", "account-console", "realm-management", "security-admin-console", "broker", TEST_CLIENT_ID, "test-app", Constants.ADMIN_CLI_CLIENT_ID);
    }

    @Test
    public void updateBuiltInBrokerPreservesMissingSecret() {
        ClientResource client = AdminApiUtil.findClientByClientId(managedRealm.admin(), Constants.BROKER_SERVICE_CLIENT_ID);
        ClientRepresentation original = client.toRepresentation();
        assertTrue(original.isBearerOnly());
        assertNull(original.getSecret());
        String originalName = original.getName();
        String originalDescription = original.getDescription();

        try {
            ClientRepresentation update = new ClientRepresentation();
            update.setName("Updated broker");
            update.setDescription("Updated broker description");
            client.update(update);

            ClientRepresentation stored = client.toRepresentation();
            assertEquals(update.getName(), stored.getName());
            assertEquals(update.getDescription(), stored.getDescription());
            assertEquals(original.isBearerOnly(), stored.isBearerOnly());
            assertEquals(original.isStandardFlowEnabled(), stored.isStandardFlowEnabled());
            assertNull(stored.getSecret());
            assertNull(client.getSecret().getValue());
        } finally {
            runOnServer.run(session -> {
                ClientModel broker = session.getContext().getRealm().getClientByClientId(Constants.BROKER_SERVICE_CLIENT_ID);
                broker.setName(originalName);
                broker.setDescription(originalDescription);
                broker.setSecret(null);
            });
        }
    }

    @Test
    public void updateBearerOnlyClientPreservesAndReplacesSecret() {
        String id = createClientNonPublic(rep -> rep.setBearerOnly(true)).getId();
        ClientResource client = managedRealm.admin().clients().get(id);
        String originalSecret = client.getSecret().getValue();
        assertNotNull(originalSecret);

        ClientRepresentation update = new ClientRepresentation();
        update.setDescription("Updated description");
        client.update(update);
        assertEquals(originalSecret, client.getSecret().getValue());

        String replacement = UUID.randomUUID().toString();
        update.setSecret(replacement);
        client.update(update);
        assertEquals(replacement, client.getSecret().getValue());

        update.setSecret(null);
        update.setDescription("Another description");
        client.update(update);
        assertEquals(replacement, client.getSecret().getValue());
    }

    @Test
    public void updateSecretlessBearerOnlyClientToConfidentialGeneratesSecret() {
        String id = createClientNonPublic(rep -> rep.setBearerOnly(true)).getId();
        clearClientSecret();
        ClientResource client = managedRealm.admin().clients().get(id);
        assertNull(client.getSecret().getValue());

        ClientRepresentation update = new ClientRepresentation();
        update.setBearerOnly(false);
        update.setStandardFlowEnabled(false);
        client.update(update);

        assertFalse(client.toRepresentation().isBearerOnly());
        assertNotNull(client.getSecret().getValue());
    }

    @Test
    public void updatePublicClientToBearerOnlyGeneratesSecret() {
        String id = createClient().getId();
        ClientResource client = managedRealm.admin().clients().get(id);
        assertNull(client.getSecret().getValue());

        ClientRepresentation update = new ClientRepresentation();
        update.setPublicClient(false);
        update.setBearerOnly(true);
        client.update(update);

        assertTrue(client.toRepresentation().isBearerOnly());
        assertNotNull(client.getSecret().getValue());
    }

    @Test
    public void updateBearerOnlyClientToPublicClearsSecret() {
        String id = createClientNonPublic(rep -> rep.setBearerOnly(true)).getId();
        ClientResource client = managedRealm.admin().clients().get(id);
        assertNotNull(client.getSecret().getValue());

        ClientRepresentation update = new ClientRepresentation();
        update.setBearerOnly(false);
        update.setPublicClient(true);
        client.update(update);

        assertTrue(client.toRepresentation().isPublicClient());
        assertNull(client.getSecret().getValue());
    }

    @Test
    public void updateConfidentialClientWithoutSecretStillGeneratesSecret() {
        String id = createClientNonPublic(rep -> {}).getId();
        clearClientSecret();
        ClientResource client = managedRealm.admin().clients().get(id);
        assertNull(client.getSecret().getValue());

        ClientRepresentation update = new ClientRepresentation();
        update.setDescription("Updated confidential description");
        client.update(update);

        assertNotNull(client.getSecret().getValue());
    }

    private void clearClientSecret() {
        runOnServer.run(session -> session.getContext().getRealm().getClientByClientId(TEST_CLIENT_ID).setSecret(null));
    }

    @Test
    public void createClientVerify() {
        String id = createClient().getId();
        ClientResource client = managedRealm.admin().clients().get(id);
        assertNotNull(client);
        assertNull(client.toRepresentation().getSecret());
        Assert.assertNames(managedRealm.admin().clients().findAll(), "account", "account-console", "realm-management", "security-admin-console", "broker", TEST_CLIENT_ID, "test-app", Constants.ADMIN_CLI_CLIENT_ID);
    }

    @Test
    public void testCreateClientWithBlankClientId() {
        ClientRepresentation rep = ClientBuilder.create()
                .clientId("")
                .description("blank")
                .enabled(true)
                .publicClient(true)
                .build();
        try (Response response = managedRealm.admin().clients().create(rep)) {
            if (response.getStatus() != 400) {
                response.bufferEntity();
                String body = response.readEntity(String.class);
                fail("expect 400 Bad request response code but receive: " + response.getStatus() + "\n" + body);
            }
        }
    }

    @Test
    public void testCreateClientWithControlCharInClientId() {
        ClientRepresentation rep = ClientBuilder.create()
                .clientId("client\u001B")
                .build();
        try (Response response = managedRealm.admin().clients().create(rep)) {
            assertEquals(400, response.getStatus());
        }
    }

    @Test
    public void testCreateClientWithSpecialUrls() {
        // Client with rootUrl set to AUTH_ADMIN_URL_PROP
        ClientRepresentation rep = ClientBuilder.create()
                .clientId("custom1")
                .description("blank")
                .enabled(true)
                .publicClient(true)
                .protocol(OIDC_PROTOCOL)
                .rootUrl(Constants.AUTH_ADMIN_URL_PROP)
                .redirectUris("/foo/*")
                .build();

        try (Response response = managedRealm.admin().clients().create(rep)) {
            String id = ApiUtil.getCreatedId(response);
            managedRealm.cleanup().add(r -> r.clients().get(id).remove());
            ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), "custom1").toRepresentation();
            assertNotNull(found);
        }

        // Client with rootUrl set to AUTH_ADMIN_URL_PROP
        rep = ClientBuilder.create()
                .clientId("custom2")
                .description("blank")
                .enabled(true)
                .publicClient(true)
                .protocol(OIDC_PROTOCOL)
                .rootUrl(Constants.AUTH_BASE_URL_PROP)
                .redirectUris("/foo/*")
                .build();

        try (Response response = managedRealm.admin().clients().create(rep)) {
            String id = ApiUtil.getCreatedId(response);
            managedRealm.cleanup().add(r -> r.clients().get(id).remove());
            ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), "custom2").toRepresentation();
            assertNotNull(found);
        }

        // Client with rootUrl set to AUTH_ADMIN_URL_PROP
        rep = ClientBuilder.create()
                .clientId("custom3")
                .description("blank")
                .enabled(true)
                .publicClient(true)
                .protocol(OIDC_PROTOCOL)
                .rootUrl("https://foo")
                .adminUrl("https://${application.session.host}/bar")
                .redirectUris("/foo/*")
                .build();

        try (Response response = managedRealm.admin().clients().create(rep)) {
            String id = ApiUtil.getCreatedId(response);
            managedRealm.cleanup().add(r -> r.clients().get(id).remove());
            ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), "custom3").toRepresentation();
            assertNotNull(found);
        }

        rep = ClientBuilder.create()
                .clientId("custom4")
                .description("blank")
                .enabled(true)
                .publicClient(true)
                .protocol(OIDC_PROTOCOL)
                .rootUrl("https://foo")
                .adminUrl("https://${application.session.host}/bar")
                .redirectUris("/foo/*")
                .webOrigins("127.0.0.1", "localhost", "127.0.0.1:8080", "localhost:8443")
                .build();

        try (Response response = managedRealm.admin().clients().create(rep)) {
            String id = ApiUtil.getCreatedId(response);
            managedRealm.cleanup().add(r -> r.clients().get(id).remove());
            ClientRepresentation found = AdminApiUtil.findClientByClientId(managedRealm.admin(), "custom4").toRepresentation();
            assertNotNull(found);
        }
    }


    @Test
    public void testInvalidLengthClientIdValidation() {
        ClientRepresentation rep = ClientBuilder.create()
                .id("test-long-invalid-client-id-validation-400-bad-request")
                .clientId("test-long-invalid-client-id-validation-400-bad-request")
                .description("invalid-client-id-app description")
                .enabled(true)
                .publicClient(true)
                .build();
        try (Response response = managedRealm.admin().clients().create(rep)) {
            if (response.getStatus() != 400) {
                response.bufferEntity();
                String body = response.readEntity(String.class);
                fail("expect 400 Bad request response code but receive: " + response.getStatus() + "\n" + body);
            }
        }
    }

    @Test
    public void testInvalidUrlClientValidation() {
        List<String> urlsToValidate = List.of("Root URL", "Base URL", "Sector identifier URI");
        testClientUriValidation(urlsToValidate, " is not a valid URL",
                "invalid", "myapp://some-fake-app");
    }

    @Test
    public void testIllegalSchemeClientValidation() {
        List<String> urlsToValidate = List.of("Root URL", "Base URL", "Backchannel logout URL", "A redirect URI", "A post-logout redirect URI",
                "Admin URL", "JWKS URL", "Logo URL", "Front-channel logout URL", "CIBA notification endpoint", "Valid request URIs",
                "Policy URL", "Terms of service URL", "Sector identifier URI", "A web origin");
        testClientUriValidation(urlsToValidate, " uses an illegal scheme",
                "data:text/html;base64,PHNjcmlwdD5jb25maXJtKGRvY3VtZW50LmRvbWFpbik7PC9zY3JpcHQ+",
                "DaTa:text/html;base64,PHNjcmlwdD5jb25maXJtKGRvY3VtZW50LmRvbWFpbik7PC9zY3JpcHQ+",
                "javascript:confirm(document.domain)/*",
                "jaVaSCript:confirm(document.domain)/*"
        );
    }

    // KEYCLOAK-3421
    @Test
    public void testFragmentProhibitedClientValidation() {
        List<String> urlsToValidate = List.of("Root URL", "A redirect URI", "A post-logout redirect URI");
        testClientUriValidation(urlsToValidate, " must not contain an URL fragment",
                "http://redhat.com/abcd#someFragment"
        );
    }

    @Test
    public void testMalformedWebOriginClientValidation() {
        for (boolean create : List.of(false, true)) {
            ClientRepresentation client = create ? ClientBuilder.create().clientId("invalid-web-origin").build() : createClient();
            for (String origin : List.of("https://localhost/white space", "127.0.0.1:invalid", "[::1", "123.example.com:8080/path", "123@example.com:8080",
                    "${authAdminUrl}.example.org", "${unknownOrigin}", "file://white space")) {
                client.setWebOrigins(List.of(origin));
                createOrUpdateClientExpectingValidationErrors(client, create, "A web origin is not a valid URI");
            }
        }
    }

    @Test
    public void testLegacyWebOriginsOnCreateAndUpdate() {
        for (String origin : List.of(Constants.AUTH_ADMIN_URL_PROP, Constants.AUTH_BASE_URL_PROP, "file://", "FILE://")) {
            ClientRepresentation client = ClientBuilder.create().clientId("legacy-web-origin").build();
            // Match the Account UI linked-accounts fixture, including its relative redirects.
            client.setRootUrl(Constants.AUTH_ADMIN_URL_PROP);
            client.setRedirectUris(List.of("/realms/*"));
            client.setWebOrigins(List.of(origin));
            String id;
            try (Response response = managedRealm.admin().clients().create(client)) {
                id = ApiUtil.getCreatedId(response);
            }
            ClientResource resource = managedRealm.admin().clients().get(id);
            try {
                assertEquals(List.of(origin), resource.toRepresentation().getWebOrigins());
                client.setWebOrigins(List.of(origin, "https://localhost"));
                resource.update(client);
                assertEquals(Set.copyOf(client.getWebOrigins()), Set.copyOf(resource.toRepresentation().getWebOrigins()));
                ClientRepresentation unrelatedUpdate = new ClientRepresentation();
                unrelatedUpdate.setName("Updated without changing web origins");
                resource.update(unrelatedUpdate);
                assertEquals(Set.copyOf(client.getWebOrigins()), Set.copyOf(resource.toRepresentation().getWebOrigins()));
            } finally {
                resource.remove();
            }
        }
    }

    @Test
    public void testUriAttributesAreValidatedRegardlessOfProtocol() {
        ClientRepresentation client = createClient();
        for (String protocol : List.of(OIDCLoginProtocol.LOGIN_PROTOCOL, SamlProtocol.LOGIN_PROTOCOL)) {
            client.setProtocol(protocol);
            client.setWebOrigins(null);
            for (Map.Entry<String, String> field : Map.of(
                    SamlProtocol.SAML_ASSERTION_CONSUMER_URL_POST_ATTRIBUTE, "Assertion Consumer Service POST Binding URL",
                    SamlConfigAttributes.SAML_METADATA_DESCRIPTOR_URL, "Metadata descriptor URL",
                    OIDCConfigAttributes.SECTOR_IDENTIFIER_URI, "Sector identifier URI").entrySet()) {
                client.setAttributes(Map.of(field.getKey(), "javascript:alert(1)"));
                createOrUpdateClientExpectingValidationErrors(client, false, field.getValue() + " uses an illegal scheme");
            }
            client.setAttributes(Map.of());
            client.setWebOrigins(List.of("javascript:alert(1)"));
            createOrUpdateClientExpectingValidationErrors(client, false, "A web origin uses an illegal scheme");
        }
    }

    @Test
    public void testClientUriSpecialValues() {
        ClientRepresentation client = createClient();
        client.setRootUrl("https://localhost");
        client.setBaseUrl("/home");
        client.setAdminUrl("/admin");
        client.setRedirectUris(List.of("/callback", "https://localhost/*"));
        client.setWebOrigins(List.of("+", "*", "null", "127.0.0.1:8080", "123.example.com:8443", "[::1]:8080"));
        client.setAttributes(Map.of(
                OIDCConfigAttributes.LOGO_URI, "data:image/png;base64,aW1hZ2U=",
                OIDCConfigAttributes.POST_LOGOUT_REDIRECT_URIS, "+##-",
                OIDCConfigAttributes.BACKCHANNEL_LOGOUT_URL, "/backchannel-logout",
                OIDCConfigAttributes.FRONT_CHANNEL_LOGOUT_URI, "/frontchannel-logout"));
        ClientResource resource = managedRealm.admin().clients().get(client.getId());
        resource.update(client);
        assertEquals(client.getAttributes().get(OIDCConfigAttributes.LOGO_URI), resource.toRepresentation().getAttributes().get(OIDCConfigAttributes.LOGO_URI));
        assertEquals(Set.copyOf(client.getWebOrigins()), Set.copyOf(resource.toRepresentation().getWebOrigins()));
    }

    @Test
    public void testClearingCibaEndpointPreservesDeliveryModeValidation() {
        ClientRepresentation client = createClient();
        ClientResource resource = managedRealm.admin().clients().get(client.getId());
        client.setAttributes(Map.of(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, "https://localhost/notify"));
        resource.update(client);
        client.setAttributes(Map.of(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, ""));
        resource.update(client);
        assertNull(resource.toRepresentation().getAttributes().get(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT));
        client.setAttributes(Map.of(CibaConfig.CIBA_BACKCHANNEL_TOKEN_DELIVERY_MODE_PER_CLIENT, CibaConfig.CIBA_PING_MODE));
        createOrUpdateClientExpectingValidationErrors(client, false, "CIBA Backchannel Client Notification Endpoint must be set for the CIBA ping mode");
    }

    @Test
    public void testSamlSpecificUrls() {
        testSamlSpecificUrls(true, "javascript:alert('TEST')", "data:text/html;base64,PHNjcmlwdD5jb25maXJtKGRvY3VtZW50LmRvbWFpbik7PC9zY3JpcHQ+");
        testSamlSpecificUrls(false, "javascript:alert('TEST')", "data:text/html;base64,PHNjcmlwdD5jb25maXJtKGRvY3VtZW50LmRvbWFpbik7PC9zY3JpcHQ+");
    }

    private void testSamlSpecificUrls(boolean create, String... testUrls) {
        ClientRepresentation rep;
        if (create) {
            rep = new ClientRepresentation();
            rep.setClientId("my-app2");
            rep.setEnabled(true);
            rep.setProtocol(SamlProtocol.LOGIN_PROTOCOL);
        } else {
            rep = createClient(SamlProtocol.LOGIN_PROTOCOL);
        }
        rep.setAttributes(new HashMap<>());

        Map<String, String> attrs = Map.of(
                SamlProtocol.SAML_ASSERTION_CONSUMER_URL_POST_ATTRIBUTE, "Assertion Consumer Service POST Binding URL",
                SamlProtocol.SAML_ASSERTION_CONSUMER_URL_REDIRECT_ATTRIBUTE, "Assertion Consumer Service Redirect Binding URL",
                SamlProtocol.SAML_ASSERTION_CONSUMER_URL_ARTIFACT_ATTRIBUTE, "Artifact Binding URL",
                SamlProtocol.SAML_SINGLE_LOGOUT_SERVICE_URL_POST_ATTRIBUTE, "Logout Service POST Binding URL",
                SamlProtocol.SAML_SINGLE_LOGOUT_SERVICE_URL_ARTIFACT_ATTRIBUTE, "Logout Service ARTIFACT Binding URL",
                SamlProtocol.SAML_SINGLE_LOGOUT_SERVICE_URL_REDIRECT_ATTRIBUTE, "Logout Service Redirect Binding URL",
                SamlProtocol.SAML_SINGLE_LOGOUT_SERVICE_URL_SOAP_ATTRIBUTE, "Logout Service SOAP Binding URL",
                SamlProtocol.SAML_ARTIFACT_RESOLUTION_SERVICE_URL_ATTRIBUTE, "Artifact Resolution Service");

        for (String testUrl : testUrls) {
            // admin url
            rep.setAdminUrl(testUrl);
            createOrUpdateClientExpectingValidationErrors(rep, create, "Master SAML Processing URL uses an illegal scheme");
            rep.setAdminUrl(null);
            // attributes
            for (Map.Entry<String, String> entry : attrs.entrySet()) {
                rep.getAttributes().put(entry.getKey(), testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, entry.getValue() + " uses an illegal scheme");
                rep.getAttributes().remove(entry.getKey());
            }
        }
    }

    private void testClientUriValidation(List<String> urlsToValidate, String errorSuffix, String... testUrls) {
        testClientUriValidation(false, urlsToValidate, errorSuffix, testUrls);
        testClientUriValidation(true, urlsToValidate, errorSuffix, testUrls);
    }

    private void testClientUriValidation(boolean create, List<String> urlsToValidate, String errorSuffix, String... testUrls) {
        ClientRepresentation rep;
        if (create) {
            rep = new ClientRepresentation();
            rep.setClientId("my-app2");
            rep.setEnabled(true);
        } else {
            rep = createClient();
        }

        for (String testUrl : testUrls) {
            String expectedRootUrlError = urlsToValidate.contains("Root URL") ? "Root URL" + errorSuffix : null;
            if (expectedRootUrlError != null) {
                rep.setRootUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedRootUrlError);
            }
            rep.setRootUrl(null);

            String expectedBaseUrlError = urlsToValidate.contains("Base URL") ? "Base URL" + errorSuffix : null;
            if (expectedBaseUrlError != null) {
                rep.setBaseUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedBaseUrlError);
            }
            rep.setBaseUrl(null);

            String expectedBackchannelLogoutUrlError = urlsToValidate.contains("Backchannel logout URL") ? "Backchannel logout URL" + errorSuffix : null;
            if (expectedBackchannelLogoutUrlError != null) {
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setBackchannelLogoutUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedBackchannelLogoutUrlError);
            }
            OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setBackchannelLogoutUrl(null);

            String expectedRedirectUrisError = urlsToValidate.contains("A redirect URI") ? "A redirect URI" + errorSuffix : null;
            if (expectedRedirectUrisError != null) {
                rep.setRedirectUris(List.of(testUrl));
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedRedirectUrisError);
            }
            rep.setRedirectUris(null);

            String expectedPostLogoutRedirectUrisError = urlsToValidate.contains("A post-logout redirect URI") ? "A post-logout redirect URI" + errorSuffix : null;
            if (expectedPostLogoutRedirectUrisError != null) {
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setPostLogoutRedirectUris(List.of(testUrl));
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedPostLogoutRedirectUrisError);
            }
            OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setPostLogoutRedirectUris(null);

            String expectedAdminUrlError = urlsToValidate.contains("Admin URL") ? "Admin URL" + errorSuffix : null;
            if (expectedAdminUrlError != null) {
                rep.setAdminUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedAdminUrlError);
            }
            rep.setAdminUrl(null);

            String expectedJwksUrlError = urlsToValidate.contains("JWKS URL") ? "JWKS URL" + errorSuffix : null;
            if (expectedJwksUrlError != null) {
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setJwksUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedJwksUrlError);
            }
            OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setJwksUrl(null);

            String expectedFrontChannelLogoutUrl = urlsToValidate.contains("Front-channel logout URL") ? "Front-channel logout URL" + errorSuffix : null;
            if (expectedFrontChannelLogoutUrl != null) {
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setFrontChannelLogoutUrl(testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedFrontChannelLogoutUrl);
            }
            OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setFrontChannelLogoutUrl(null);

            String expectedCibaNotificationEndpointError = urlsToValidate.contains("CIBA notification endpoint") ? "The url [backchannel_client_notification_endpoint] is malformed" : null;
            if (expectedCibaNotificationEndpointError != null) {
                rep.getAttributes().put(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, testUrl);
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedCibaNotificationEndpointError);
            }
            if (rep.getAttributes() != null) {
                rep.getAttributes().remove(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT);
            }

            // Test Logo URL only for "javascript" scheme
            if (testUrl.toLowerCase().startsWith("javascript")) {
                String logoURLError = urlsToValidate.contains("Logo URL") ? "Logo URL" + errorSuffix : null;
                if (logoURLError != null) {
                    OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setLogoUri(testUrl);
                    createOrUpdateClientExpectingValidationErrors(rep, create, logoURLError);
                }
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setLogoUri(null);
            }

            String expectedValidRequestURIsError = urlsToValidate.contains("Valid request URIs") ? "Valid request URIs has a value with illegal scheme" : null;
            if (expectedValidRequestURIsError != null) {
                OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setRequestUris(List.of(testUrl));
                createOrUpdateClientExpectingValidationErrors(rep, create, expectedValidRequestURIsError);
            }
            OIDCAdvancedConfigWrapper.fromClientRepresentation(rep).setRequestUris(null);

            for (Map.Entry<String, String> field : Map.of(
                    OIDCConfigAttributes.POLICY_URI, "Policy URL",
                    OIDCConfigAttributes.TOS_URI, "Terms of service URL",
                    OIDCConfigAttributes.SECTOR_IDENTIFIER_URI, "Sector identifier URI").entrySet()) {
                if (urlsToValidate.contains(field.getValue())) {
                    if (rep.getAttributes() == null) {
                        rep.setAttributes(new HashMap<>());
                    }
                    rep.getAttributes().put(field.getKey(), testUrl);
                    createOrUpdateClientExpectingValidationErrors(rep, create, field.getValue() + errorSuffix);
                    rep.getAttributes().remove(field.getKey());
                }
            }
            if (urlsToValidate.contains("A web origin")) {
                rep.setWebOrigins(List.of(testUrl));
                createOrUpdateClientExpectingValidationErrors(rep, create, "A web origin" + errorSuffix);
                rep.setWebOrigins(null);
            }

            if (expectedRootUrlError != null) {
                rep.setRootUrl(testUrl);
            }
            if (expectedBaseUrlError != null) {
                rep.setBaseUrl(testUrl);
            }
            if (expectedRedirectUrisError != null) {
                rep.setRedirectUris(List.of(testUrl));
            }
            createOrUpdateClientExpectingValidationErrors(rep, create, expectedRootUrlError, expectedBaseUrlError, expectedRedirectUrisError);

            rep.setRootUrl(null);
            rep.setBaseUrl(null);
            rep.setRedirectUris(null);
        }
    }

    private void createOrUpdateClientExpectingValidationErrors(ClientRepresentation rep, boolean create, String... expectedErrors) {
        Response response = null;
        if (create) {
            response = managedRealm.admin().clients().create(rep);
        } else {
            try {
                managedRealm.admin().clients().get(rep.getId()).update(rep);
                fail("Expected exception: " + List.of(expectedErrors));
            } catch (BadRequestException e) {
                response = e.getResponse();
            }
        }

        expectedErrors = Arrays.stream(expectedErrors).filter(Objects::nonNull).toArray(String[]::new);

        assertEquals(400, response.getStatus());
        OAuth2ErrorRepresentation errorRep = response.readEntity(OAuth2ErrorRepresentation.class);
        List<String> actualErrors = asList(errorRep.getErrorDescription().split("; "));
        assertThat(actualErrors, containsInAnyOrder(expectedErrors));
        assertEquals("invalid_input", errorRep.getError());
    }

    @Test
    public void removeClient() {
        Response response = managedRealm.admin().clients().create(ClientBuilder.create().clientId(TEST_CLIENT_ID).build());
        String id = ApiUtil.getCreatedId(response);
        adminEvents.skip();

        assertNotNull(AdminApiUtil.findClientByClientId(managedRealm.admin(), TEST_CLIENT_ID));
        managedRealm.admin().clients().get(id).remove();
        assertNull(AdminApiUtil.findClientResourceById(managedRealm.admin(), TEST_CLIENT_ID));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientResourcePath(id), ResourceType.CLIENT);
    }

    @Test
    public void removeClientWithDependentCompositeRoles() {
        ClientRepresentation clientRep = ClientBuilder.create().clientId(TEST_CLIENT_ID).build();
        String id = ApiUtil.getCreatedId(managedRealm.admin().clients().create(clientRep));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientResourcePath(id), clientRep, ResourceType.CLIENT);
        ClientResource clientRsc = managedRealm.admin().clients().get(id);

        RoleRepresentation roleB = RoleBuilder.create().name("role-b").build();
        clientRsc.roles().create(roleB);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientRoleResourcePath(id, "role-b"), roleB, ResourceType.CLIENT_ROLE);

        RoleRepresentation roleA = RoleBuilder.create().name("role-a").build();
         clientRsc.roles().create(roleA);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientRoleResourcePath(id, "role-a"), roleA, ResourceType.CLIENT_ROLE);

        List<RoleRepresentation> composites = List.of( clientRsc.roles().get("role-b").toRepresentation());
        clientRsc.roles().get("role-a").addComposites(composites);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientRoleResourceCompositesPath(id, "role-a"), composites, ResourceType.CLIENT_ROLE);

        clientRsc.remove();
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientResourcePath(id), ResourceType.CLIENT);
    }

    @Test
    public void removeInternalClientExpectingBadRequestException() {
        Set<String> excluded = Set.of(REALM_MANAGEMENT_CLIENT_ID, Constants.ADMIN_PERMISSIONS_CLIENT_ID, SystemClientUtil.SYSTEM_CLIENT_ID);
        defaultClients.stream().filter(Predicate.not(excluded::contains)).forEach(defaultClient -> {
            final String defaultClientId = AdminApiUtil.findClientByClientId(managedRealm.admin(), defaultClient)
                    .toRepresentation().getId();

            assertThrows(BadRequestException.class,
                    () -> managedRealm.admin().clients().get(defaultClientId).remove());
        });
    }

    @Test
    public void removeRealmManagementClientForbiddenException() {
        assertThrows(ForbiddenException.class,
                () -> {
                    String testRealmClientId = AdminApiUtil.findClientByClientId(managedMasterRealm.admin(), managedRealm.getName() + "-realm")
                            .toRepresentation().getId();
                    managedMasterRealm.admin().clients().get(testRealmClientId).remove();
                });

        assertThrows(ForbiddenException.class,
                () -> {
                    String testRealmClientId = AdminApiUtil.findClientByClientId(managedRealm.admin(), REALM_MANAGEMENT_CLIENT_ID)
                            .toRepresentation().getId();
                    managedRealm.admin().clients().get(testRealmClientId).remove();
                });
    }

    @Test
    public void removeSystemClientExpectingBadRequestException() {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId(SystemClientUtil.SYSTEM_CLIENT_ID);
        rep.setEnabled(true);

        String id;
        try (Response response = managedRealm.admin().clients().create(rep)) {
            id = ApiUtil.getCreatedId(response);
        }

        try {
            BadRequestException ex = assertThrows(BadRequestException.class, () -> managedRealm.admin().clients().get(id).remove());
            OAuth2ErrorRepresentation error = ex.getResponse().readEntity(OAuth2ErrorRepresentation.class);
            assertThat(error.getError(), is("invalid_request"));
            assertThat(error.getErrorDescription(), is("Could not delete client"));
        } finally {
            // rename away from the protected clientId so the test can clean up after itself
            ClientResource clientResource = managedRealm.admin().clients().get(id);
            ClientRepresentation created = clientResource.toRepresentation();
            created.setClientId("system-cleanup-" + id);
            clientResource.update(created);
            clientResource.remove();
        }
    }

    @Test
    public void getClientRepresentation() {
        String id = createClient().getId();

        ClientRepresentation rep = managedRealm.admin().clients().get(id).toRepresentation();
        assertEquals(id, rep.getId());
        assertEquals(TEST_CLIENT_ID, rep.getClientId());
        assertTrue(rep.isEnabled());
    }

    /**
     * See <a href="https://issues.jboss.org/browse/KEYCLOAK-1918">KEYCLOAK-1918</a>
     */
    @Test
    public void getClientDescription() {
        String id = createClient().getId();

        ClientRepresentation rep = managedRealm.admin().clients().get(id).toRepresentation();
        assertEquals(id, rep.getId());
        assertEquals(TEST_CLIENT_DESCRIPTION, rep.getDescription());
    }

    @Test
    public void getClientSessions() {
        AccessTokenResponse response = oauth.doPasswordGrantRequest(TEST_USER_USERNAME, TEST_USER_PASSWORD);
        assertEquals(200, response.getStatusCode());

        AuthorizationEndpointResponse codeResponse = oauth.doLogin(TEST_USER_USERNAME, TEST_USER_PASSWORD);

        AccessTokenResponse response2 = oauth.doAccessTokenRequest(codeResponse.getCode());
        assertEquals(200, response2.getStatusCode());

        ClientResource app = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app");

        assertEquals(2, (long) app.getApplicationSessionCount().get("count"));

        List<UserSessionRepresentation> userSessions = app.getUserSessions(0, 100);
        assertEquals(2, userSessions.size());
        assertEquals(1, userSessions.get(0).getClients().size());
    }

    @Test
    public void getAllClients() {
        List<ClientRepresentation> allClients = managedRealm.admin().clients().findAll();
        assertNotNull(allClients);
        assertFalse(allClients.isEmpty());
    }

    @Test
    public void getAllClientsSearchAndPagination() {
        for (int i = 1; i <= 10; i++) {
            ClientRepresentation c = ClientBuilder.create().clientId("ccx-" + (i < 10 ? "0" + i : i)).build();
            Response response = managedRealm.admin().clients().create(c);
            String id = ApiUtil.getCreatedId(response);
            managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        }

        assertPaginatedClients(1, 10, managedRealm.admin().clients().findAll("ccx-", null, true, 0, 100));
        assertPaginatedClients(1, 5, managedRealm.admin().clients().findAll("ccx-", null, true, 0, 5));
        assertPaginatedClients(6, 10, managedRealm.admin().clients().findAll("ccx-", null, true, 5, 5));
    }

    private void assertPaginatedClients(int start, int end, List<ClientRepresentation> actual) {
        List<String> expected = new LinkedList<>();
        for (int i = start; i <= end; i++) {
            expected.add("ccx-" + (i < 10 ? "0" + i : i));
        }
        List<String> a = actual.stream().map(ClientRepresentation::getClientId).collect(Collectors.toList());
        assertThat(a, is(expected));

    }

    @Test
    public void getClientById() {
        createClient();
        ClientRepresentation rep = AdminApiUtil.findClientByClientId(managedRealm.admin(), TEST_CLIENT_ID).toRepresentation();
        ClientRepresentation gotById = managedRealm.admin().clients().get(rep.getId()).toRepresentation();
        assertClient(rep, gotById);
    }

    @Test
    // KEYCLOAK-1110
    public void deleteDefaultRole() {
        ClientRepresentation rep = createClient();
        String id = rep.getId();

        RoleRepresentation role = new RoleRepresentation("test", "test", false);
        managedRealm.admin().clients().get(id).roles().create(role);

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientRoleResourcePath(id, "test"), role, ResourceType.CLIENT_ROLE);

        role = managedRealm.admin().clients().get(id).roles().get("test").toRepresentation();

        final String DEFAULT_ROLE = Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + managedRealm.getName();
        managedRealm.admin().roles().get(DEFAULT_ROLE).addComposites(List.of(role));

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.roleResourceCompositesPath(DEFAULT_ROLE), List.of(role), ResourceType.REALM_ROLE);

        assertThat(managedRealm.admin().roles().get(DEFAULT_ROLE).getRoleComposites().stream().map(RoleRepresentation::getName).collect(Collectors.toSet()),
                hasItem(role.getName()));

        managedRealm.admin().clients().get(id).roles().deleteRole("test");

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientRoleResourcePath(id, "test"), ResourceType.CLIENT_ROLE);

        assertThat(managedRealm.admin().roles().get(DEFAULT_ROLE).getRoleComposites().stream().map(RoleRepresentation::getName).collect(Collectors.toSet()),
                not(hasItem(role)));
    }

    @Test
    public void testProtocolMappers() {
        String clientDbId = createClient().getId();
        ProtocolMappersResource mappersResource = AdminApiUtil.findClientByClientId(managedRealm.admin(), TEST_CLIENT_ID).getProtocolMappers();

        protocolMappersTest(clientDbId, mappersResource);
    }

    @Test
    public void updateClient() {
        ClientRepresentation client = createClient();

        ClientRepresentation newClient = ClientBuilder.create()
                .id(client.getId())
                .clientId(client.getClientId())
                .baseUrl("http://baseurl")
                .build();

        ClientResource clientRes = managedRealm.admin().clients().get(client.getId());
        clientRes.update(newClient);

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientResourcePath(client.getId()), newClient, ResourceType.CLIENT);

        ClientRepresentation storedClient = clientRes.toRepresentation();

        assertNull(storedClient.getSecret());
        assertNull(clientRes.getSecret().getValue());
        assertClient(client, storedClient);

        client.setPublicClient(false);
        newClient.setPublicClient(client.isPublicClient());
        client.setSecret("new-secret");
        newClient.setSecret(client.getSecret());

        clientRes.update(newClient);

        newClient.setSecret("**********"); // secrets are masked in events

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientResourcePath(client.getId()), newClient, ResourceType.CLIENT);

        storedClient = clientRes.toRepresentation();
        assertClient(client, storedClient);

        storedClient.setSecret(null);
        storedClient.getAttributes().put(OIDCConfigAttributes.BACKCHANNEL_LOGOUT_URL, "");

        clientRes.update(storedClient);
        storedClient = clientRes.toRepresentation();

        assertFalse(storedClient.getAttributes().containsKey(OIDCConfigAttributes.BACKCHANNEL_LOGOUT_URL));
        assertClient(client, storedClient);
    }

    @Test
    public void serviceAccount() {
        Response response = managedRealm.admin().clients().create(ClientBuilder.create().clientId("serviceClient").serviceAccountsEnabled(true).build());
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        String saUserId = managedRealm.admin().clients().get(id).toRepresentation().getServiceAccountUserId();
        UserRepresentation userRep = managedRealm.admin().users().get(saUserId).toRepresentation();
        MatcherAssert.assertThat("service-account-serviceclient", Matchers.equalTo(userRep.getUsername()));
        // KEYCLOAK-11197 service accounts are no longer created with a placeholder e-mail.
        assertNull(userRep.getEmail());
    }

    // GH issue 51241
    @Test
    public void updateClientMaskedPrivateKeys() {
        ClientRepresentation client = createClient();

        ClientResource clientRes = managedRealm.admin().clients().get(client.getId());
        client = clientRes.toRepresentation();
        client.getAttributes().put("jwt.credential.private.key", "example-private-key");
        clientRes.update(client);

        // The "jwt.credential.private.key" is present in the event, but masked
        client.getAttributes().put("jwt.credential.private.key", SECRET_VALUE);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientResourcePath(client.getId()), client, ResourceType.CLIENT);
    }

    @Test
    public void pushRevocation() throws InterruptedException {
        testApp.kcAdmin().clear();

        ClientResource client = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app");
        String id = client.toRepresentation().getId();

        client.pushRevocation();

        PushNotBeforeAction pushNotBefore = testApp.kcAdmin().getAdminPushNotBefore();
        assertEquals(client.toRepresentation().getNotBefore().intValue(), pushNotBefore.getNotBefore());

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.clientPushRevocationPath(id), ResourceType.CLIENT);
    }

    @Test
    public void testAddNodeWithReservedCharacter() {
        testApp.kcAdmin().clear();
        String id = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app").toRepresentation().getId();
        assertThrows(BadRequestException.class,
                () -> managedRealm.admin().clients().get(id).registerNode(Collections.singletonMap("node", "foo#"))
        );
    }

    @Test
    public void nodes() throws MalformedURLException, InterruptedException {
        testApp.kcAdmin().clear();

        String id = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app").toRepresentation().getId();

        String myhost = new URL(managedRealm.getBaseUrl()).getHost();
        managedRealm.admin().clients().get(id).registerNode(Collections.singletonMap("node", myhost));
        managedRealm.admin().clients().get(id).registerNode(Collections.singletonMap("node", "invalid"));

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientNodePath(id, myhost), ResourceType.CLUSTER_NODE);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientNodePath(id, "invalid"), ResourceType.CLUSTER_NODE);

        GlobalRequestResult result = managedRealm.admin().clients().get(id).testNodesAvailable();
        assertEquals(1, result.getSuccessRequests().size());
        assertEquals(1, result.getFailedRequests().size());

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.ACTION, AdminEventPaths.clientTestNodesAvailablePath(id), result, ResourceType.CLUSTER_NODE);

        TestAvailabilityAction testAvailable = testApp.kcAdmin().getTestAvailable();
        assertEquals("test-app", testAvailable.getResource());

        assertEquals(2, managedRealm.admin().clients().get(id).toRepresentation().getRegisteredNodes().size());

        managedRealm.admin().clients().get(id).unregisterNode("invalid");

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientNodePath(id, "invalid"), ResourceType.CLUSTER_NODE);

        assertEquals(1, managedRealm.admin().clients().get(id).toRepresentation().getRegisteredNodes().size());
        managedRealm.admin().clients().get(id).unregisterNode(myhost);
    }

    @Test
    public void nodesUsingClientEndpointAndJwt() throws InterruptedException {
        testApp.kcAdmin().clear();

        ClientResource clientResource = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app");
        ClientRepresentation clientRep = clientResource.toRepresentation();
        clientRep.setClientAuthenticatorType(JWTClientSecretAuthenticator.PROVIDER_ID);
        clientResource.update(clientRep);
        managedRealm.cleanup().add(r -> {
            clientRep.setClientAuthenticatorType(ClientIdAndSecretAuthenticator.PROVIDER_ID);
            r.clients().get(clientRep.getId()).update(clientRep);
        });

        JWTClientSecretCredentialsProvider jwtProvider = new JWTClientSecretCredentialsProvider();
        jwtProvider.setClientSecret(clientRep.getSecret(), Algorithm.HS256);
        String jwt = jwtProvider.createSignedRequestToken("test-app", oauth.getEndpoints().getIssuer(), Algorithm.HS256);

        // register the node
        String myhost = URI.create(managedRealm.getBaseUrl()).getHost();
        RegisterNodeResponse resgiterResponse = oauth.registerNodeRequest().clientClusterHost(myhost).clientJwt(jwt).send();
        Assertions.assertTrue(resgiterResponse.isSuccess());
        jwt = jwtProvider.createSignedRequestToken("test-app", oauth.getEndpoints().getIssuer(), Algorithm.HS256);
        resgiterResponse = oauth.registerNodeRequest().clientClusterHost("invalid").clientJwt(jwt).send();
        Assertions.assertTrue(resgiterResponse.isSuccess());
        GlobalRequestResult result = managedRealm.admin().clients().get(clientRep.getId()).testNodesAvailable();
        assertEquals(1, result.getSuccessRequests().size());
        assertEquals(1, result.getFailedRequests().size());

        // test availability and nodes are registered
        TestAvailabilityAction testAvailable = testApp.kcAdmin().getTestAvailable();
        assertEquals("test-app", testAvailable.getResource());
        assertEquals(2, managedRealm.admin().clients().get(clientRep.getId()).toRepresentation().getRegisteredNodes().size());

        // unregister the invalid node
        jwt = jwtProvider.createSignedRequestToken("test-app", oauth.getEndpoints().getIssuer(), Algorithm.HS256);
        UnregisterNodeResponse unregisterResponse = oauth.unregisterNodeRequest().clientClusterHost("invalid").clientJwt(jwt).send();
        Assertions.assertTrue(unregisterResponse.isSuccess());
        assertEquals(1, managedRealm.admin().clients().get(clientRep.getId()).toRepresentation().getRegisteredNodes().size());

        // unregister the valid node
        jwt = jwtProvider.createSignedRequestToken("test-app", oauth.getEndpoints().getIssuer(), Algorithm.HS256);
        unregisterResponse = oauth.unregisterNodeRequest().clientClusterHost(myhost).clientJwt(jwt).send();
        Assertions.assertTrue(unregisterResponse.isSuccess());
        assertNull(managedRealm.admin().clients().get(clientRep.getId()).toRepresentation().getRegisteredNodes());
    }

    @Test
    public void offlineUserSessions() {
        ClientRepresentation client = AdminApiUtil.findClientByClientId(managedRealm.admin(), "test-app").toRepresentation();
        String id = client.getId();

        Response response = managedRealm.admin().users().create(UserBuilder.create().username("testuser").password("password").email("testuser@localhost").name("test", "user").build());
        String userId = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.users().delete(userId).close());

        Map<String, Long> offlineSessionCount = managedRealm.admin().clients().get(id).getOfflineSessionCount();
        assertEquals(Long.valueOf(0), offlineSessionCount.get("count"));

        List<UserSessionRepresentation> userSessions = managedRealm.admin().users().get(userId).getOfflineSessions(id);
        assertEquals(0, userSessions.size(), "There should be no offline sessions");

        oauth.scope(OAuth2Constants.OFFLINE_ACCESS);
        oauth.doLogin("testuser", "password");
        AccessTokenResponse accessTokenResponse = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        assertEquals(200, accessTokenResponse.getStatusCode());

        offlineSessionCount = managedRealm.admin().clients().get(id).getOfflineSessionCount();
        assertEquals(Long.valueOf(1), offlineSessionCount.get("count"));

        List<UserSessionRepresentation> offlineUserSessions = managedRealm.admin().clients().get(id).getOfflineUserSessions(0, 100);
        assertEquals(1, offlineUserSessions.size());
        assertEquals("testuser", offlineUserSessions.get(0).getUsername());
        org.hamcrest.MatcherAssert.assertThat(offlineUserSessions.get(0).getLastAccess(),
                allOf(greaterThan(Time.currentTimeMillis() - 10000L), lessThan(Time.currentTimeMillis())));

        userSessions = managedRealm.admin().users().get(userId).getOfflineSessions(id);
        assertEquals(1, userSessions.size(), "There should be one offline session");
        assertOfflineSession(offlineUserSessions.get(0), userSessions.get(0));
        //  reset for other tests
        oauth.scope(null);
    }

    private void assertOfflineSession(UserSessionRepresentation expected, UserSessionRepresentation actual) {
        assertEquals(expected.getId(), actual.getId(), "id");
        assertEquals(expected.getUserId(), actual.getUserId(), "userId");
        assertEquals(expected.getUsername(), actual.getUsername(), "userName");
        assertEquals(expected.getClients(), actual.getClients(), "clients");
    }

    @Test
    public void scopes() {
        Response response = managedRealm.admin().clients().create(ClientBuilder.create().clientId("client").fullScopeEnabled(false).build());
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        adminEvents.skip();

        RoleMappingResource scopesResource = managedRealm.admin().clients().get(id).getScopeMappings();

        RoleRepresentation roleRep1 = createRealmRole("realm-composite");
        RoleRepresentation roleRep2 = createRealmRole("realm-child");

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.roleResourcePath("realm-composite"), roleRep1, ResourceType.REALM_ROLE);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.roleResourcePath("realm-child"), roleRep2, ResourceType.REALM_ROLE);

        roleRep1 = managedRealm.admin().roles().get("realm-composite").toRepresentation();
        roleRep2 = managedRealm.admin().roles().get("realm-child").toRepresentation();

        managedRealm.admin().roles().get("realm-composite").addComposites(List.of(roleRep2));

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.roleResourceCompositesPath("realm-composite"), List.of(roleRep2), ResourceType.REALM_ROLE);

        String accountMgmtId = managedRealm.admin().clients().findByClientId(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).get(0).getId();
        RoleRepresentation viewAccountRoleRep = managedRealm.admin().clients().get(accountMgmtId).roles().get(AccountRoles.VIEW_PROFILE).toRepresentation();

        scopesResource.realmLevel().add(List.of(roleRep1));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientScopeMappingsRealmLevelPath(id), List.of(roleRep1), ResourceType.REALM_SCOPE_MAPPING);

        scopesResource.clientLevel(accountMgmtId).add(List.of(viewAccountRoleRep));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientScopeMappingsClientLevelPath(id, accountMgmtId), List.of(viewAccountRoleRep), ResourceType.CLIENT_SCOPE_MAPPING);

        Assert.assertNames(scopesResource.realmLevel().listAll(), "realm-composite");
        Assert.assertNames(scopesResource.realmLevel().listEffective(), "realm-composite", "realm-child");
        Assert.assertNames(scopesResource.realmLevel().listAvailable(), "realm-child", "offline_access",
                Constants.AUTHZ_UMA_AUTHORIZATION, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + managedRealm.getName());

        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listAll(), AccountRoles.VIEW_PROFILE);
        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listEffective(), AccountRoles.VIEW_PROFILE);

        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listAvailable(), AccountRoles.MANAGE_ACCOUNT, AccountRoles.MANAGE_ACCOUNT_LINKS, AccountRoles.VIEW_APPLICATIONS, AccountRoles.VIEW_CONSENT, AccountRoles.MANAGE_CONSENT, AccountRoles.DELETE_ACCOUNT, AccountRoles.VIEW_GROUPS);

        Assert.assertNames(scopesResource.getAll().getRealmMappings(), "realm-composite");
        Assert.assertNames(scopesResource.getAll().getClientMappings().get(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID).getMappings(), AccountRoles.VIEW_PROFILE);

        scopesResource.realmLevel().remove(List.of(roleRep1));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientScopeMappingsRealmLevelPath(id), List.of(roleRep1), ResourceType.REALM_SCOPE_MAPPING);

        scopesResource.clientLevel(accountMgmtId).remove(List.of(viewAccountRoleRep));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientScopeMappingsClientLevelPath(id, accountMgmtId), List.of(viewAccountRoleRep), ResourceType.CLIENT_SCOPE_MAPPING);

        Assert.assertNames(scopesResource.realmLevel().listAll());
        Assert.assertNames(scopesResource.realmLevel().listEffective());
        Assert.assertNames(scopesResource.realmLevel().listAvailable(), "offline_access", Constants.AUTHZ_UMA_AUTHORIZATION, "realm-composite", "realm-child", Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + managedRealm.getName());
        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listAll());

        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listAvailable(), AccountRoles.VIEW_PROFILE, AccountRoles.MANAGE_ACCOUNT, AccountRoles.MANAGE_ACCOUNT_LINKS, AccountRoles.VIEW_APPLICATIONS, AccountRoles.VIEW_CONSENT, AccountRoles.MANAGE_CONSENT, AccountRoles.DELETE_ACCOUNT, AccountRoles.VIEW_GROUPS);

        Assert.assertNames(scopesResource.clientLevel(accountMgmtId).listEffective());
    }

    /**
     * Test for KEYCLOAK-10603.
     */
    @Test
    public void rolesCanBeAddedToScopeEvenWhenTheyAreAlreadyIndirectlyAssigned() {
        Response response =
                managedRealm.admin().clients().create(ClientBuilder.create().clientId("test-client").fullScopeEnabled(false).build());
        String testedClientUuid = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(testedClientUuid).remove());

        createRealmRole("realm-composite");
        createRealmRole("realm-child");
        managedRealm.admin().roles().get("realm-composite")
                .addComposites(List.of(managedRealm.admin().roles().get("realm-child").toRepresentation()));

        response = managedRealm.admin().clients().create(ClientBuilder.create().clientId("role-container-client").build());
        String roleContainerClientUuid = ApiUtil.getCreatedId(response);
        RolesResource roleContainerClientRolesRsc = managedRealm.admin().clients().get(roleContainerClientUuid).roles();
        managedRealm.cleanup().add(r -> r.clients().get(roleContainerClientUuid).remove());

        roleContainerClientRolesRsc.create(RoleBuilder.create().name("client-composite").build());
        roleContainerClientRolesRsc.create(RoleBuilder.create().name("client-child").build());
        roleContainerClientRolesRsc.get("client-composite").addComposites(List.of(
                roleContainerClientRolesRsc.get("client-child").toRepresentation()));

        // Make indirect assignments: assign composite roles
        RoleMappingResource scopesResource = managedRealm.admin().clients().get(testedClientUuid).getScopeMappings();
        scopesResource.realmLevel().add(
                List.of(managedRealm.admin().roles().get("realm-composite").toRepresentation()));
        scopesResource.clientLevel(roleContainerClientUuid).add(
                List.of(roleContainerClientRolesRsc.get("client-composite").toRepresentation()));

        // check state before making the direct assignments
        Assert.assertNames(scopesResource.realmLevel().listAll(), "realm-composite");
        Assert.assertNames(scopesResource.realmLevel().listAvailable(), "realm-child", "offline_access",
                Constants.AUTHZ_UMA_AUTHORIZATION, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + managedRealm.getName());
        Assert.assertNames(scopesResource.realmLevel().listEffective(), "realm-composite", "realm-child");

        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listAll(), "client-composite");
        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listAvailable(), "client-child");
        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listEffective(), "client-composite",
                "client-child");

        // Make direct assignments for roles which are already indirectly assigned
        scopesResource.realmLevel().add(List.of(managedRealm.admin().roles().get("realm-child").toRepresentation()));
        scopesResource.clientLevel(roleContainerClientUuid).add(
                List.of(roleContainerClientRolesRsc.get("client-child").toRepresentation()));

        // List realm roles
        Assert.assertNames(scopesResource.realmLevel().listAll(), "realm-composite", "realm-child");
        Assert.assertNames(scopesResource.realmLevel().listAvailable(), "offline_access",
                Constants.AUTHZ_UMA_AUTHORIZATION, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + managedRealm.getName());
        Assert.assertNames(scopesResource.realmLevel().listEffective(), "realm-composite", "realm-child");

        // List client roles
        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listAll(), "client-composite",
                "client-child");
        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listAvailable());
        Assert.assertNames(scopesResource.clientLevel(roleContainerClientUuid).listEffective(), "client-composite",
                "client-child");
    }

    @Test
    public void scopesRoleRemoval() {
        // clientA to test scope mappings
        Response response = managedRealm.admin().clients().create(ClientBuilder.create().clientId("clientA").fullScopeEnabled(false).build());
        String idA = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(idA).remove());

        // clientB to create a client role for clientA
        response = managedRealm.admin().clients().create(ClientBuilder.create().clientId("clientB").fullScopeEnabled(false).build());
        String idB = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(idB).remove());

        adminEvents.skip(2);

        RoleMappingResource scopesResource = managedRealm.admin().clients().get(idA).getScopeMappings();

        // create a realm role and a role in clientB
        RoleRepresentation realmRoleRep = RoleBuilder.create().name("realm-role").build();
        managedRealm.admin().roles().create(realmRoleRep);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.roleResourcePath(realmRoleRep.getName()), realmRoleRep, ResourceType.REALM_ROLE);
        RoleRepresentation clientBRoleRep = RoleBuilder.create().name("clientB-role").build();
        managedRealm.admin().clients().get(idB).roles().create(clientBRoleRep);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientRoleResourcePath(idB, clientBRoleRep.getName()), clientBRoleRep, ResourceType.CLIENT_ROLE);

        // assing to clientA both roles to the scope mappings
        realmRoleRep = managedRealm.admin().roles().get(realmRoleRep.getName()).toRepresentation();
        clientBRoleRep = managedRealm.admin().clients().get(idB).roles().get(clientBRoleRep.getName()).toRepresentation();
        scopesResource.realmLevel().add(List.of(realmRoleRep));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientScopeMappingsRealmLevelPath(idA), List.of(realmRoleRep), ResourceType.REALM_SCOPE_MAPPING);
        scopesResource.clientLevel(idB).add(List.of(clientBRoleRep));
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientScopeMappingsClientLevelPath(idA, idB), List.of(clientBRoleRep), ResourceType.CLIENT_SCOPE_MAPPING);

        // assert the roles are there
        Assert.assertNames(scopesResource.realmLevel().listAll(), realmRoleRep.getName());
        Assert.assertNames(scopesResource.clientLevel(idB).listAll(), clientBRoleRep.getName());

        // delete realm role and check everything is refreshed ok
        managedRealm.admin().roles().deleteRole(realmRoleRep.getName());
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.roleResourcePath(realmRoleRep.getName()), ResourceType.REALM_ROLE);
        Assert.assertNames(scopesResource.realmLevel().listAll());
        Assert.assertNames(scopesResource.clientLevel(idB).listAll(), clientBRoleRep.getName());

        // delete client role and check everything is refreshed ok
        managedRealm.admin().clients().get(idB).roles().deleteRole(clientBRoleRep.getName());
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientRoleResourcePath(idB, clientBRoleRep.getName()), ResourceType.CLIENT_ROLE);
        Assert.assertNames(scopesResource.realmLevel().listAll());
        Assert.assertNames(scopesResource.clientLevel(idB).listAll());
    }

    public void protocolMappersTest(String clientDbId, ProtocolMappersResource mappersResource) {
        // assert default mappers found
        List<ProtocolMapperRepresentation> protocolMappers = mappersResource.getMappers();

        String emailMapperId = null;
        String usernameMapperId = null;
        String fooMapperId = null;
        for (ProtocolMapperRepresentation mapper : protocolMappers) {
            switch (mapper.getName()) {
                case OIDCLoginProtocolFactory.EMAIL -> emailMapperId = mapper.getId();
                case OIDCLoginProtocolFactory.USERNAME -> usernameMapperId = mapper.getId();
                case "foo" -> fooMapperId = mapper.getId();
            }
        }

        // Builtin mappers are not here
        assertNull(emailMapperId);
        assertNull(usernameMapperId);

        assertNull(fooMapperId);

        // Create foo mapper
        ProtocolMapperRepresentation fooMapper = new ProtocolMapperRepresentation();
        fooMapper.setName("foo");
        fooMapper.setProtocol("openid-connect");
        fooMapper.setProtocolMapper("oidc-hardcoded-claim-mapper");
        Response response = mappersResource.createMapper(fooMapper);
        String location = response.getLocation().toString();
        fooMapperId = location.substring(location.lastIndexOf("/") + 1);
        response.close();

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.CREATE, AdminEventPaths.clientProtocolMapperPath(clientDbId, fooMapperId), fooMapper, ResourceType.PROTOCOL_MAPPER);

        fooMapper = mappersResource.getMapperById(fooMapperId);
        assertEquals("foo", fooMapper.getName());

        // Update foo mapper
        mappersResource.update(fooMapperId, fooMapper);

        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.UPDATE, AdminEventPaths.clientProtocolMapperPath(clientDbId, fooMapperId), fooMapper, ResourceType.PROTOCOL_MAPPER);

        assertNotNull(mappersResource.getMapperById(fooMapperId));

        // Remove foo mapper
        mappersResource.delete(fooMapperId);
        AdminEventAssertion.assertEvent(adminEvents.poll(), OperationType.DELETE, AdminEventPaths.clientProtocolMapperPath(clientDbId, fooMapperId), ResourceType.PROTOCOL_MAPPER);
        String finalFooMapperId = fooMapperId;
        assertThrows(NotFoundException.class, () -> mappersResource.getMapperById(finalFooMapperId), "Not expected to find deleted mapper");
    }

    @Test
    public void updateClientWithProtocolMapper() {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId(TEST_CLIENT_ID);

        ProtocolMapperRepresentation fooMapper = new ProtocolMapperRepresentation();
        fooMapper.setName("foo");
        fooMapper.setProtocol("openid-connect");
        fooMapper.setProtocolMapper("oidc-hardcoded-claim-mapper");
        rep.setProtocolMappers(Collections.singletonList(fooMapper));

        Response response = managedRealm.admin().clients().create(rep);
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());

        ClientResource clientResource = managedRealm.admin().clients().get(id);
        assertNotNull(clientResource);
        ClientRepresentation client = clientResource.toRepresentation();
        List<ProtocolMapperRepresentation> protocolMappers = client.getProtocolMappers();
        assertEquals(1, protocolMappers.size());
        ProtocolMapperRepresentation mapper = protocolMappers.get(0);
        assertEquals("foo", mapper.getName());

        ClientRepresentation newClient = new ClientRepresentation();
        newClient.setId(client.getId());
        newClient.setClientId(client.getClientId());

        ProtocolMapperRepresentation barMapper = new ProtocolMapperRepresentation();
        barMapper.setName("bar");
        barMapper.setProtocol("openid-connect");
        barMapper.setProtocolMapper("oidc-hardcoded-role-mapper");
        protocolMappers.add(barMapper);
        newClient.setProtocolMappers(protocolMappers);

        managedRealm.admin().clients().get(client.getId()).update(newClient);

        ClientRepresentation storedClient = managedRealm.admin().clients().get(client.getId()).toRepresentation();
        assertClient(client, storedClient);

        // try adding a duplicate protocol mapper
        protocolMappers.add(barMapper);
        newClient.setProtocolMappers(protocolMappers);

        createOrUpdateClientExpectingValidationErrors(newClient, false, "Cannot add protocol mapper 'bar'. Protocol mapper name must be unique per protocol");
    }

    public static void assertClient(ClientRepresentation client, ClientRepresentation storedClient) {
        if (client.getClientId() != null) {
            Assert.assertEquals(client.getClientId(), storedClient.getClientId());
        }
        if (client.getName() != null) {
            Assert.assertEquals(client.getName(), storedClient.getName());
        }
        if (client.isEnabled() != null) {
            Assert.assertEquals(client.isEnabled(), storedClient.isEnabled());
        }
        if (client.isAlwaysDisplayInConsole() != null) {
            Assert.assertEquals(client.isAlwaysDisplayInConsole(), storedClient.isAlwaysDisplayInConsole());
        }
        if (client.isBearerOnly() != null) {
            Assert.assertEquals(client.isBearerOnly(), storedClient.isBearerOnly());
        }
        if (client.isPublicClient() != null) {
            Assert.assertEquals(client.isPublicClient(), storedClient.isPublicClient());
        }
        if (client.isFullScopeAllowed() != null) {
            Assert.assertEquals(client.isFullScopeAllowed(), storedClient.isFullScopeAllowed());
        }
        if (client.getRootUrl() != null) {
            Assert.assertEquals(client.getRootUrl(), storedClient.getRootUrl());
        }
        if (client.getAdminUrl() != null) {
            Assert.assertEquals(client.getAdminUrl(), storedClient.getAdminUrl());
        }
        if (client.getBaseUrl() != null) {
            Assert.assertEquals(client.getBaseUrl(), storedClient.getBaseUrl());
        }
        if (client.isSurrogateAuthRequired() != null) {
            Assert.assertEquals(client.isSurrogateAuthRequired(), storedClient.isSurrogateAuthRequired());
        }
        if (client.getClientAuthenticatorType() != null) {
            Assert.assertEquals(client.getClientAuthenticatorType(), storedClient.getClientAuthenticatorType());
        }
        if (client.getSecret() != null) {
            Assert.assertEquals(client.getSecret(), storedClient.getSecret());
        }

        if (client.getNotBefore() != null) {
            Assertions.assertEquals(client.getNotBefore(), storedClient.getNotBefore());
        }
        if (client.getDefaultRoles() != null) {
            Set<String> set = Set.of(client.getDefaultRoles());
            Set<String> storedSet = Set.of(storedClient.getDefaultRoles());

            Assertions.assertEquals(set, storedSet);
        }

        List<String> redirectUris = client.getRedirectUris();
        if (redirectUris != null) {
            Set<String> set = new HashSet<>(client.getRedirectUris());
            Set<String> storedSet = new HashSet<>(storedClient.getRedirectUris());

            Assertions.assertEquals(set, storedSet);
        }

        List<String> webOrigins = client.getWebOrigins();
        if (webOrigins != null) {
            Set<String> set = new HashSet<>(client.getWebOrigins());
            Set<String> storedSet = new HashSet<>(storedClient.getWebOrigins());

            Assertions.assertEquals(set, storedSet);
        }

        List<ProtocolMapperRepresentation> protocolMappers = client.getProtocolMappers();
        if (protocolMappers != null) {
            Set<String> set = protocolMappers.stream()
                    .map(ProtocolMapperRepresentation::getName)
                    .collect(Collectors.toSet());
            Set<String> storedSet = storedClient.getProtocolMappers().stream()
                    .map(ProtocolMapperRepresentation::getName)
                    .collect(Collectors.toSet());

            Assertions.assertEquals(set, storedSet);
        }
    }

    private RoleRepresentation createRealmRole(String roleName) {
        RoleRepresentation role = RoleBuilder.create().name(roleName).build();
        managedRealm.admin().roles().create(role);

        String createdId = managedRealm.admin().roles().get(role.getName()).toRepresentation().getId();
        managedRealm.cleanup().add(r -> r.rolesById().deleteRole(createdId));

        return role;
    }

    private static class ClientTestRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.users(UserBuilder.create(TEST_USER_USERNAME)
                    .enabled(true)
                    .email(TEST_USER_USERNAME)
                    .name("Tom", "Brady")
                    .password(TEST_USER_PASSWORD));
            return realm;
        }
    }

    @Test
    public void testClientSessionTimeoutValidation() {
        ClientRepresentation clientRepresentation = createClient();
        clientRepresentation.setAttributes(new HashMap<>());
        ClientResource clientResource = managedRealm.admin().clients().get(clientRepresentation.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        if (rep.getAttributes() == null) {
            rep.setAttributes(new HashMap<>());
        }

        RealmRepresentation oldRepresentation = managedRealm.admin().toRepresentation();
        managedRealm.cleanup().add(rr -> rr.update(oldRepresentation));

        // Remember-Me Disabled
        RealmRepresentation realm = managedRealm.admin().toRepresentation();
        realm.setRememberMe(false);
        realm.setSsoSessionIdleTimeout(300);
        realm.setSsoSessionMaxLifespan(600);
        managedRealm.admin().update(realm);

        // Happy path
        rep = clientResource.toRepresentation();
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "200");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "500");
        managedRealm.admin().clients().get(rep.getId()).update(rep);

        // Failing due to idle time
        rep = clientResource.toRepresentation();
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "400");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "500");
        createOrUpdateClientExpectingValidationErrors(rep, false,
                "Client session idle timeout cannot exceed realm SSO session idle timeout.");

        // Fix idle, break max lifespan
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "200");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "700");
        createOrUpdateClientExpectingValidationErrors(rep, false,
                "Client session max lifespan cannot exceed realm SSO session max lifespan.");

        // Remember-Me Enabled
        realm = managedRealm.admin().toRepresentation();
        realm.setRememberMe(true);
        realm.setSsoSessionIdleTimeoutRememberMe(500);
        realm.setSsoSessionMaxLifespanRememberMe(900);
        managedRealm.admin().update(realm);

        // Happy path
        rep = clientResource.toRepresentation();
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "400");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "800");
        managedRealm.admin().clients().get(rep.getId()).update(rep);

        // Failing due to idle time
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "550");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "800");
        createOrUpdateClientExpectingValidationErrors(rep, false,
                "Client session idle timeout cannot exceed realm SSO session idle timeout and RememberMe idle timeout.");

        // Failing due to lifetime
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "300");
        rep.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_MAX_LIFESPAN, "950");
        createOrUpdateClientExpectingValidationErrors(rep, false,
                "Client session max lifespan cannot exceed realm SSO session max lifespan and RememberMe Max span.");
    }

    @Test
    @DatabaseTest
    public void createClientWithEmptyRedirectUrisAndWebOrigins() {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId("empty-uris-client");
        rep.setEnabled(true);
        rep.setRedirectUris(Arrays.asList("", "https://example.com", "  "));
        rep.setWebOrigins(Arrays.asList("", "https://example.com", "  "));

        Response response = managedRealm.admin().clients().create(rep);
        assertEquals(201, response.getStatus());
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        adminEvents.poll();

        ClientRepresentation stored = managedRealm.admin().clients().get(id).toRepresentation();
        assertEquals(Set.of("https://example.com"), new HashSet<>(stored.getRedirectUris()));
        assertEquals(Set.of("https://example.com"), new HashSet<>(stored.getWebOrigins()));
    }

    @Test
    @DatabaseTest
    public void updateClientWithEmptyRedirectUrisAndWebOrigins() {
        ClientRepresentation rep = new ClientRepresentation();
        rep.setClientId("update-empty-uris-client");
        rep.setEnabled(true);
        rep.setRedirectUris(List.of("https://example.com"));
        rep.setWebOrigins(List.of("https://example.com"));

        Response response = managedRealm.admin().clients().create(rep);
        assertEquals(201, response.getStatus());
        String id = ApiUtil.getCreatedId(response);
        managedRealm.cleanup().add(r -> r.clients().get(id).remove());
        adminEvents.poll();

        rep.setRedirectUris(Arrays.asList("", "https://updated.com", "  "));
        rep.setWebOrigins(Arrays.asList("", "https://updated.com", "  "));
        managedRealm.admin().clients().get(id).update(rep);
        adminEvents.poll();

        ClientRepresentation stored = managedRealm.admin().clients().get(id).toRepresentation();
        assertEquals(Set.of("https://updated.com"), new HashSet<>(stored.getRedirectUris()));
        assertEquals(Set.of("https://updated.com"), new HashSet<>(stored.getWebOrigins()));
    }
}
