package org.keycloak.tests.admin.client;

import java.util.HashMap;
import java.util.Set;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.common.Profile;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.Constants;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.admin.authz.fgap.PermissionTestUtils;
import org.keycloak.tests.oauth.ParameterizedScopeBuilder;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.tests.utils.matchers.Matchers;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.CLIENTS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;

import static org.hamcrest.CoreMatchers.anyOf;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;

@KeycloakIntegrationTest(config = ParameterizedClientScopeTest.ParameterizedClientScopeServerConfig.class)
public class ParameterizedClientScopeTest extends AbstractClientScopeTest {

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @Test
    public void testCreateValidParameterizedScope() {
        String scopeDefId = createClientScopeWithCleanup(parameterizedScopeRep("dynamic-scope-def", "string"));

        // Assert updated attributes
        ClientScopeRepresentation scopeRep = clientScopes().get(scopeDefId).toRepresentation();
        Assertions.assertEquals("dynamic-scope-def", scopeRep.getName());
        Assertions.assertEquals("true", scopeRep.getAttributes().get(ClientScopeModel.IS_PARAMETERIZED_SCOPE));
        Assertions.assertEquals("string", scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE));
    }

    @Test
    public void testCreateNonParameterizedScopeWithFeatureEnabled() {
        ClientScopeRepresentation scopeRep = new ClientScopeRepresentation();
        scopeRep.setName("non-dynamic-scope-def");
        scopeRep.setProtocol("openid-connect");
        scopeRep.setAttributes(new HashMap<String, String>() {{
            put(ClientScopeModel.IS_PARAMETERIZED_SCOPE, "false");
            put(ClientScopeModel.PARAMETERIZED_SCOPE_REGEXP, "");
        }});
        String scopeDefId = createClientScopeWithCleanup(scopeRep);

        // Assert updated attributes
        scopeRep = clientScopes().get(scopeDefId).toRepresentation();
        Assertions.assertEquals("non-dynamic-scope-def", scopeRep.getName());
        Assertions.assertEquals("false", scopeRep.getAttributes().get(ClientScopeModel.IS_PARAMETERIZED_SCOPE));
        assertThat(scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_REGEXP), anyOf(nullValue(), equalTo("")));
    }

    @Test
    public void testCreateParameterizedScopeWithoutTypeIsRejected() {
        handleExpectedCreateFailure(parameterizedScopeRep("dynamic-scope-def4", null, "dynamic-scope-def:*"),
                400, "Parameterized scope must have a parameter type");
    }

    @Test
    public void updateAssignedDefaultClientScopeToParameterizedScope() {
        ClientRepresentation clientRep = new ClientRepresentation();
        clientRep.setClientId("dyn-scope-client-update");
        clientRep.setProtocol("openid-connect");
        final String clientUuid = createClientWithCleanup(clientRep);

        ClientScopeRepresentation scopeRep = new ClientScopeRepresentation();
        scopeRep.setName("dynamic-scope-def-update");
        scopeRep.setProtocol("openid-connect");
        String scopeDefId = createClientScopeWithCleanup(scopeRep);

        managedRealm.admin().clients().get(clientUuid).addDefaultClientScope(scopeDefId);

        scopeRep.setAttributes(new HashMap<>() {{
            put(ClientScopeModel.IS_PARAMETERIZED_SCOPE, "true");
            put(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE, "string");
        }});

        ClientErrorException ex = Assertions.assertThrows(ClientErrorException.class, () -> clientScopes().get(scopeDefId).update(scopeRep),
                "This update should fail");
        assertThat(ex.getResponse(), Matchers.statusCodeIs(Response.Status.BAD_REQUEST));
    }

    @Test
    public void defaultClientScopeCannotBeMadeParameterizedWhenAssignedToHiddenClient() {
        managedRealm.dirty();
        String clientId = createClientWithCleanup(ClientBuilder.create("hidden-client").protocol("openid-connect").build());
        ClientScopeRepresentation scope = new ClientScopeRepresentation();
        scope.setName("default-scope-on-hidden-client");
        scope.setProtocol("openid-connect");
        String scopeId = createClientScopeWithCleanup(scope);
        ClientResource hiddenClient = managedRealm.admin().clients().get(clientId);
        hiddenClient.addDefaultClientScope(scopeId);

        RealmRepresentation update = new RealmRepresentation();
        update.setAdminPermissionsEnabled(true);
        managedRealm.admin().update(update);

        String username = "scope-admin";
        String adminId = ApiUtil.getCreatedId(managedRealm.admin().users().create(UserBuilder.create(username)
                .name("Scope", "Admin").email("scope-admin@example.org").password("password").build()));
        ClientResource permissionsClient = AdminApiUtil.findClientByClientId(managedRealm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation allow = PermissionTestUtils.createUserPolicy(managedRealm, permissionsClient, "Scope admin", adminId);
        PermissionTestUtils.createAllPermission(permissionsClient, CLIENTS_RESOURCE_TYPE, allow, Set.of(VIEW, MANAGE));
        UserPolicyRepresentation deny = PermissionTestUtils.createUserPolicy(Logic.NEGATIVE, managedRealm, permissionsClient,
                "Hide client from scope admin", adminId);
        PermissionTestUtils.createPermission(permissionsClient, clientId, CLIENTS_RESOURCE_TYPE, Set.of(VIEW), deny);

        try (Keycloak admin = adminClientFactory.create().realm(managedRealm.getName()).clientId(Constants.ADMIN_CLI_CLIENT_ID)
                .username(username).password("password").build()) {
            RealmResource realm = admin.realm(managedRealm.getName());
            Assertions.assertTrue(realm.clients().findAll().stream().noneMatch(client -> clientId.equals(client.getId())));

            ClientScopeResource scopeResource = realm.clientScopes().get(scopeId);
            ClientScopeRepresentation parameterized = parameterizedScopeRep(scope.getName(), "string");
            ClientErrorException error = Assertions.assertThrows(ClientErrorException.class, () -> scopeResource.update(parameterized));
            try (Response response = error.getResponse()) {
                assertThat(response, Matchers.statusCodeIs(Response.Status.BAD_REQUEST));
                Assertions.assertEquals("This Client Scope can't be made parameterized as it's assigned to a Client as a Default Scope",
                        response.readEntity(ErrorRepresentation.class).getErrorMessage());
            }

            hiddenClient.removeDefaultClientScope(scopeId);
            scopeResource.update(parameterized);
        }
    }

    @Test
    public void parameterizedClientScopeCannotBeAssignedAsDefaultClientScope() {
        ClientRepresentation clientRep = new ClientRepresentation();
        clientRep.setClientId("dyn-scope-client-default");
        clientRep.setProtocol("openid-connect");
        final String clientUuid = createClientWithCleanup(clientRep);

        String optionalClientScopeId = createClientScopeWithCleanup(parameterizedScopeRep("optional-dynamic-client-scope", "string"));

        ClientErrorException ex = Assertions.assertThrows(ClientErrorException.class, () ->
                        managedRealm.admin().clients().get(clientUuid).addDefaultClientScope(optionalClientScopeId),
                "A Parameterized Scope shouldn't be assigned as a default scope to a client");
        assertThat(ex.getResponse(), Matchers.statusCodeIs(Response.Status.BAD_REQUEST));
    }

    @Test
    public void parameterizedClientScopeCannotBeAssignedAsRealmDefaultClientScope() {
        String parameterizedScopeId = createClientScopeWithCleanup(parameterizedScopeRep("dynamic-scope-for-realm-default", "string"));

        ClientErrorException ex = Assertions.assertThrows(ClientErrorException.class, () -> managedRealm.admin().addDefaultDefaultClientScope(parameterizedScopeId),
                "A Parameterized Scope should not be assigned as a realm default scope");
        assertThat(ex.getResponse(), Matchers.statusCodeIs(Response.Status.BAD_REQUEST));
    }

    @Test
    public void parameterizedClientScopeCanBeAssignedAsRealmOptionalClientScope() {
        String parameterizedScopeId = createClientScope(parameterizedScopeRep("dynamic-scope-for-realm-optional", "string"));

        managedRealm.admin().addDefaultOptionalClientScope(parameterizedScopeId);
        managedRealm.cleanup().add(r -> r.removeDefaultOptionalClientScope(parameterizedScopeId));
        managedRealm.cleanup().add(r -> r.clientScopes().get(parameterizedScopeId).remove());
    }

    @Test
    public void realmDefaultClientScopeCannotBeMadeParameterized() {
        ClientScopeRepresentation scopeRep = new ClientScopeRepresentation();
        scopeRep.setName("scope-for-realm-default-update");
        scopeRep.setProtocol("openid-connect");
        String scopeId = createClientScope(scopeRep);

        managedRealm.admin().addDefaultDefaultClientScope(scopeId);
        managedRealm.cleanup().add(r -> r.removeDefaultDefaultClientScope(scopeId));
        managedRealm.cleanup().add(r -> r.clientScopes().get(scopeId).remove());

        scopeRep.setAttributes(new HashMap<>() {{
            put(ClientScopeModel.IS_PARAMETERIZED_SCOPE, "true");
            put(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE, "string");
        }});

        ClientErrorException ex = Assertions.assertThrows(ClientErrorException.class, () ->
                        clientScopes().get(scopeId).update(scopeRep),
                "A Realm Default Scope should not be made parameterized");
        assertThat(ex.getResponse(), Matchers.statusCodeIs(Response.Status.BAD_REQUEST));
    }

    @Test
    public void testCreateParameterizedScopeWithBuiltInParameterizedType() {
        String scopeId = createClientScopeWithCleanup(parameterizedScopeRep("parameterized-scope-integer", "integer"));

        ClientScopeRepresentation scopeRep = clientScopes().get(scopeId).toRepresentation();
        Assertions.assertEquals("integer", scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE));
    }

    @Test
    public void testCreateParameterizedScopeWithCustomTypeAndValidRegex() {
        String scopeId = createClientScopeWithCleanup(parameterizedScopeRep("parameterized-scope-custom", "custom", "[a-z]+"));

        ClientScopeRepresentation scopeRep = clientScopes().get(scopeId).toRepresentation();
        Assertions.assertEquals("custom", scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE));
        Assertions.assertEquals("[a-z]+", scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_REGEXP));
    }

    @Test
    public void testCreateParameterizedScopeWithCustomTypeAndInvalidRegex() {
        handleExpectedCreateFailure(parameterizedScopeRep("parameterized-scope-custom-invalid", "custom", "([invalid"),
                400, "Invalid regex for the Parameterized Scope regexp ([invalid");
    }

    @Test
    public void testCreateParameterizedScopeWithCustomTypeAndMissingRegex() {
        handleExpectedCreateFailure(parameterizedScopeRep("parameterized-scope-custom-no-regex", "custom"),
                400, "Custom parameterized scope type requires a regex pattern");
    }

    @Test
    public void testCreateParameterizedScopeWithInvalidRegex() {
        handleExpectedCreateFailure(parameterizedScopeRep("parameterized-scope-invalid-regex", "string", "([invalid"),
                400, "Invalid regex for the Parameterized Scope regexp ([invalid");
    }

    @Test
    public void testCreateParameterizedScopeWithInvalidParameterType() {
        handleExpectedCreateFailure(parameterizedScopeRep("parameterized-scope-bad-type", "nonexistent"),
                400, "Invalid parameter type 'nonexistent'");
    }

    @Test
    public void testCreateParameterizedScopeWithBuiltInTypeNoRegexpRequired() {
        String scopeId = createClientScopeWithCleanup(parameterizedScopeRep("parameterized-scope-boolean", "boolean"));

        ClientScopeRepresentation scopeRep = clientScopes().get(scopeId).toRepresentation();
        Assertions.assertEquals("boolean", scopeRep.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE));
    }

    private ClientScopeRepresentation parameterizedScopeRep(String name, String type) {
        return parameterizedScopeRep(name, type, null);
    }

    private ClientScopeRepresentation parameterizedScopeRep(String name, String type, String regexp) {
        ParameterizedScopeBuilder builder = ParameterizedScopeBuilder.create(name);
        if (type != null) {
            builder.parameterizedScopeType(type);
        }
        if (regexp != null) {
            builder.regexp(regexp);
        }
        return builder.build();
    }

    public static class ParameterizedClientScopeServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES);
        }
    }
}
