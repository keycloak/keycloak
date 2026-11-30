package org.keycloak.tests.client;


import java.util.Collections;
import java.util.List;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.client.registration.Auth;
import org.keycloak.client.registration.ClientRegistration;
import org.keycloak.client.registration.ClientRegistrationException;
import org.keycloak.client.registration.HttpErrorException;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.ProtocolMapperUtils;
import org.keycloak.protocol.oidc.mappers.UserAttributeMapper;
import org.keycloak.protocol.oidc.mappers.UserPropertyMapper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientInitialAccessCreatePresentation;
import org.keycloak.representations.idm.ClientInitialAccessPresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.authorization.PolicyEnforcementMode;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.representations.oidc.OIDCClientRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserConfigBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.models.Constants.REALM_MANAGEMENT_CLIENT_ID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class ClientRegistrationPermissionsTest extends AbstractClientRegistrationTest {

    @InjectUser(config = UserWithoutRoles.class)
    ManagedUser userWithoutRoles;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @BeforeEach
    public void allowProtocolMappersInDCR() {
        // Protocol mapper types must be allowed both in the realm attribute for client admins and in the DCR policy
        managedRealm.updateWithCleanup(r -> r.attribute(Constants.ALLOWED_PROTOCOL_MAPPER_TYPES_FOR_CLIENT_ADMINISTRATORS,
                String.join(",", UserPropertyMapper.PROVIDER_ID, UserAttributeMapper.PROVIDER_ID)));
    }

    @ParameterizedTest
    @ValueSource(strings = {Constants.ADMIN_PERMISSIONS_CLIENT_ID, REALM_MANAGEMENT_CLIENT_ID})
    public void testInternalClientUpdateAndDeleteDenied(String clientId) throws Exception {
        managedRealm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        ClientRepresentation client = managedRealm.admin().clients().findByClientId(clientId).get(0);
        ClientResource resource = managedRealm.admin().clients().get(client.getId());
        String description = client.getDescription();
        var authorization = managedRealm.admin().clients()
                .get(managedRealm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0).getId())
                .authorization();
        var enforcementMode = authorization.getSettings().getPolicyEnforcementMode();
        client.setDescription("Updated description");

        authManageClients();
        assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.update(client)));
        assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.delete(clientId)));
        OIDCClientRepresentation oidcClient = new OIDCClientRepresentation();
        oidcClient.setClientId(clientId);
        assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.oidc().update(oidcClient)));
        assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.oidc().delete(clientId)));

        assertThat(resource.toRepresentation().getDescription(), is(description));
        assertThat(authorization.getSettings().getPolicyEnforcementMode(), is(enforcementMode));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testAdminPermissionsUpdateAndDeleteWithRegistrationTokenDenied(boolean includeAuthorizationSettings) throws Exception {
        managedRealm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        ClientRepresentation client = managedRealm.admin().clients().findByClientId(Constants.ADMIN_PERMISSIONS_CLIENT_ID).get(0);
        ClientResource resource = managedRealm.admin().clients().get(client.getId());
        ResourceServerRepresentation settings = resource.authorization().getSettings();
        String originalToken = runOnServer.fetch(session -> session.getContext().getRealm().getAdminPermissionsClient().getRegistrationToken(), String.class);
        try {
            String token = resource.regenerateRegistrationAccessToken().getRegistrationAccessToken();
            String storedToken = runOnServer.fetch(session -> session.getContext().getRealm().getAdminPermissionsClient().getRegistrationToken(), String.class);

            ClientRepresentation update = new ClientRepresentation();
            update.setClientId(client.getClientId());
            update.setDescription("Updated description");
            if (includeAuthorizationSettings) {
                ResourceServerRepresentation updatedSettings = new ResourceServerRepresentation();
                updatedSettings.setPolicyEnforcementMode(settings.getPolicyEnforcementMode() == PolicyEnforcementMode.DISABLED
                        ? PolicyEnforcementMode.ENFORCING : PolicyEnforcementMode.DISABLED);
                update.setAuthorizationSettings(updatedSettings);
            }

            try (SimpleHttpResponse response = simpleHttp.doPut(managedRealm.getBaseUrl()
                    + "/clients-registrations/default/" + client.getClientId()).auth(token).json(update).asResponse()) {
                assertThat(response.getStatus(), is(403));
            }

            reg.auth(Auth.token(token));
            OIDCClientRepresentation oidcUpdate = new OIDCClientRepresentation();
            oidcUpdate.setClientId(client.getClientId());
            oidcUpdate.setClientName("Updated name");
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.oidc().update(oidcUpdate)));
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.delete(client.getClientId())));
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> reg.oidc().delete(client.getClientId())));

            ClientRepresentation unchanged = resource.toRepresentation();
            assertThat(unchanged.getName(), is(client.getName()));
            assertThat(unchanged.getDescription(), is(client.getDescription()));
            assertThat(unchanged.isServiceAccountsEnabled(), is(client.isServiceAccountsEnabled()));
            ResourceServerRepresentation unchangedSettings = resource.authorization().getSettings();
            assertThat(unchangedSettings.getPolicyEnforcementMode(), is(settings.getPolicyEnforcementMode()));
            assertThat(unchangedSettings.getDecisionStrategy(), is(settings.getDecisionStrategy()));
            assertThat(unchangedSettings.isAllowRemoteResourceManagement(), is(settings.isAllowRemoteResourceManagement()));
            assertThat(runOnServer.fetch(session -> session.getContext().getRealm().getAdminPermissionsClient().getRegistrationToken(), String.class), is(storedToken));

            assertThat(reg.get(client.getClientId()).getId(), is(client.getId()));
        } finally {
            runOnServer.run(session -> session.getContext().getRealm().getAdminPermissionsClient().setRegistrationToken(originalToken));
        }
    }

    @ParameterizedTest
    @CsvSource({"default,manage-clients", "default,view-clients", "openid-connect,manage-clients",
            "openid-connect,view-clients", "install,manage-clients", "install,view-clients"})
    public void testInternalClientViewDenied(String provider, String user) throws Exception {
        managedRealm.updateWithCleanup(r -> r.adminPermissionsEnabled(true));
        String token = getToken(user, "password");
        for (String clientId : List.of(Constants.ADMIN_PERMISSIONS_CLIENT_ID, REALM_MANAGEMENT_CLIENT_ID)) {
            try (SimpleHttpResponse response = simpleHttp.doGet(managedRealm.getBaseUrl()
                    + "/clients-registrations/" + provider + "/" + clientId).auth(token).asResponse()) {
                assertThat(response.getStatus(), is(403));
            }
        }
    }

    @Test
    public void testMasterInternalClientsDenied() throws Exception {
        var masterReg = ClientRegistration.create().httpClient(closeableHttpClient).url(oauth.getBaseUrl(), masterRealm.getName()).build();
        masterReg.auth(Auth.token(adminClient.tokenManager().getAccessTokenString()));
        for (String realmName : List.of(masterRealm.getName(), managedRealm.getName())) {
            String clientId = realmName + AdminRoles.APP_SUFFIX;
            ClientRepresentation client = masterRealm.admin().clients().findByClientId(clientId).get(0);
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> masterReg.get(clientId)));
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> masterReg.update(client)));
            assertForbidden(assertThrows(ClientRegistrationException.class, () -> masterReg.delete(clientId)));
        }
    }

    @Test
    public void testRealmManagementInMasterRealmCanBeManaged() throws ClientRegistrationException {
        ClientRepresentation client = new ClientRepresentation();
        client.setClientId(REALM_MANAGEMENT_CLIENT_ID);
        String realmName = masterRealm.getName();
        String id;
        try (var response = masterRealm.admin().clients().create(client)) {
            id = ApiUtil.getCreatedId(response);
        }
        try {
            ClientRepresentation created = masterRealm.admin().clients().get(id).toRepresentation();
            assertThat(created.getAccess().get("manage"), is(true));

            var masterReg = ClientRegistration.create().httpClient(closeableHttpClient).url(oauth.getBaseUrl(), realmName).build();
            masterReg.auth(Auth.token(adminClient.tokenManager().getAccessTokenString()));
            ClientRepresentation registered = masterReg.get(REALM_MANAGEMENT_CLIENT_ID);
            assertThat(registered.getId(), is(id));
            registered.setDescription("Updated description");
            masterReg.update(registered);
            assertThat(masterRealm.admin().clients().get(id).toRepresentation().getDescription(), is("Updated description"));
        } finally {
            runOnServer.run(session -> session.realms().getRealmByName(realmName).removeClient(id));
        }
    }

    private void assertForbidden(ClientRegistrationException exception) {
        assertThat(((HttpErrorException) exception.getCause()).getStatusLine().getStatusCode(), is(403));
    }

    // Test for scenario when userPropertyMapper is added with admin roles being added to the token, but UserModel does not have any admin roles
    @Test
    public void testUserPropertyMapper_rolesUnavailableOnUser() throws Exception {
        List<ProtocolMapperRepresentation> protocolMappers = List.of(
                createUserPropertyRolesMapperRep("OIDC firstName to role mapper", "firstName"),
                createUserPropertyRolesMapperRep("OIDC lastName to role mapper", "lastName"));
        testMapper_rolesUnavailableOnUser(protocolMappers);
    }


    // Test for scenario when userAttributeMapper is added with admin roles being added to the token, but UserModel does not have any admin roles
    @Test
    public void testUserAttributeMapper_rolesUnavailableOnUser() throws Exception {
        List<ProtocolMapperRepresentation> protocolMappers = List.of(
                createUserAttributeRolesMapperRep("OIDC firstName to role mapper", "firstName"),
                createUserAttributeRolesMapperRep("OIDC lastName to role mapper", "lastName"));
        testMapper_rolesUnavailableOnUser(protocolMappers);
    }

    // Test for scenario when userPropertyMapper is added with admin roles being added to the token, and UserModel has admin roles
    @Test
    public void testUserPropertyMapper_rolesAvailableOnUser() throws Exception {
        List<ProtocolMapperRepresentation> protocolMappers = List.of(
                createUserPropertyRolesMapperRep("OIDC firstName to role mapper", "firstName"),
                createUserPropertyRolesMapperRep("OIDC lastName to role mapper", "lastName"));
        testMapper_rolesAvailableOnUser(protocolMappers);
    }


    // Test for scenario when userAttributeMapper is added with admin roles being added to the token, and UserModel has admin roles
    @Test
    public void testUserAttributeMapper_rolesAvailableOnUser() throws Exception {
        List<ProtocolMapperRepresentation> protocolMappers = List.of(
                createUserAttributeRolesMapperRep("OIDC firstName to role mapper", "firstName"),
                createUserAttributeRolesMapperRep("OIDC lastName to role mapper", "lastName"));
        testMapper_rolesAvailableOnUser(protocolMappers);
    }

    private void testMapper_rolesUnavailableOnUser(List<ProtocolMapperRepresentation> protocolMappers) throws Exception {
        ClientInitialAccessPresentation token = managedRealm.admin().clientInitialAccess().create(new ClientInitialAccessCreatePresentation(0, 10));
        reg.auth(Auth.token(token));

        // Try to add client with mappers
        ClientRepresentation clientRep = buildClient();
        clientRep.setDirectAccessGrantsEnabled(true);
        clientRep.setProtocolMappers(protocolMappers);

        ClientRepresentation registeredClient = reg.create(clientRep);
        assertNotNull(registeredClient.getRegistrationAccessToken());
        managedRealm.cleanup().add(r -> r.clients().get(registeredClient.getId()).remove());

        // Authenticate user to the client and then use as access-token for DCR
        oauth.client(CLIENT_ID, CLIENT_SECRET);
        AccessTokenResponse tokenResponse = oauth.doPasswordGrantRequest("perm-test-user", "password");
        AccessToken accessToken = oauth.verifyToken(tokenResponse.getAccessToken(), AccessToken.class);
        assertTrue(accessToken.getResourceAccess(REALM_MANAGEMENT_CLIENT_ID).getRoles().isEmpty());

        reg.auth(Auth.token(tokenResponse.getAccessToken()));
        try {
            reg.get(CLIENT_ID);
            fail("Expected 403");
        } catch (ClientRegistrationException e) {
            assertEquals(403, ((HttpErrorException) e.getCause()).getStatusLine().getStatusCode());
        }
    }

    private void testMapper_rolesAvailableOnUser(List<ProtocolMapperRepresentation> protocolMappers) throws Exception {
        ClientInitialAccessPresentation token = managedRealm.admin().clientInitialAccess().create(new ClientInitialAccessCreatePresentation(0, 10));
        reg.auth(Auth.token(token));

        // Try to add client with mappers
        ClientRepresentation clientRep = buildClient();
        clientRep.setDirectAccessGrantsEnabled(true);
        clientRep.setProtocolMappers(protocolMappers);

        ClientRepresentation registeredClient = reg.create(clientRep);
        assertNotNull(registeredClient.getRegistrationAccessToken());
        managedRealm.cleanup().add(r -> r.clients().get(registeredClient.getId()).remove());

        // Add roles to the user
        String realmMgmtClientUUID = managedRealm.admin().clients().findByClientId(REALM_MANAGEMENT_CLIENT_ID).get(0).getId();
        List<RoleRepresentation> manageClientsRole = Collections
                .singletonList(managedRealm.admin().clients().get(realmMgmtClientUUID).roles().get(AdminRoles.MANAGE_CLIENTS).toRepresentation());
        userWithoutRoles.admin().roles().clientLevel(realmMgmtClientUUID).add(manageClientsRole);

        // Authenticate user to the client and then use as access-token for DCR. Should be successful as user has "manage-clients" role
        oauth.client(CLIENT_ID, CLIENT_SECRET);
        AccessTokenResponse tokenResponse = oauth.doPasswordGrantRequest("perm-test-user", "password");
        AccessToken accessToken = oauth.verifyToken(tokenResponse.getAccessToken(), AccessToken.class);
        assertTrue(accessToken.getResourceAccess(REALM_MANAGEMENT_CLIENT_ID).getRoles().contains(AdminRoles.MANAGE_CLIENTS));

        reg.auth(Auth.token(tokenResponse.getAccessToken()));
        ClientRepresentation registered = reg.get(CLIENT_ID);
        assertNotNull(registered);

        // Remove roles from the user. Make sure he does not have permissions anymore
        userWithoutRoles.admin().roles().clientLevel(realmMgmtClientUUID).remove(manageClientsRole);

        try {
            reg.get(CLIENT_ID);
            fail("Expected 403");
        } catch (ClientRegistrationException e) {
            assertEquals(403, ((HttpErrorException) e.getCause()).getStatusLine().getStatusCode());
        }
    }


    private ProtocolMapperRepresentation createUserPropertyRolesMapperRep(String mapperName, String attrName) {
        ProtocolMapperRepresentation rep = ModelToRepresentation.toRepresentation(UserPropertyMapper.createClaimMapper(
                mapperName,
                attrName,
                "resource_access.realm-management.roles",
                String.class.getSimpleName(),
                true,
                true,
                true
        ));
        rep.getConfig().put(ProtocolMapperUtils.MULTIVALUED, "true");
        return rep;
    }

    private ProtocolMapperRepresentation createUserAttributeRolesMapperRep(String mapperName, String attrName) {
        ProtocolMapperRepresentation rep = ModelToRepresentation.toRepresentation(UserAttributeMapper.createClaimMapper(
                mapperName,
                attrName,
                "resource_access.realm-management.roles",
                String.class.getSimpleName(),
                true,
                true,
                true
        ));
        rep.getConfig().put(ProtocolMapperUtils.MULTIVALUED, "true");
        return rep;
    }

    public static class UserWithoutRoles implements UserConfig {

        @Override
        public UserConfigBuilder configure(UserConfigBuilder user) {
            return UserConfigBuilder.create()
                    .username("perm-test-user")
                    .name(AdminRoles.MANAGE_USERS, AdminRoles.MANAGE_CLIENTS) // Strange firstName and lastName to be able to map those claims to roles
                    .password("password")
                    .email("perm-test-user@localhost")
                    .emailVerified(true);
        }
    }
}
