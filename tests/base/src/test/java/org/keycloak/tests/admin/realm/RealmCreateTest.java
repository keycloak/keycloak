package org.keycloak.tests.admin.realm;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.provider.ProviderEventListener;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.RolesRepresentation;
import org.keycloak.representations.idm.ScopeMappingRepresentation;
import org.keycloak.services.managers.RealmManager;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RoleBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.utils.Assert;
import org.keycloak.util.JsonSerialization;

import com.google.common.collect.ImmutableSet;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class RealmCreateTest extends AbstractRealmTest {

    @Test
    public void getRealms() {
        List<RealmRepresentation> realms = adminClient.realms().findAll();
        Assert.assertNames(realms, "master", managedRealm.getName());
    }

    @Test
    public void getRealmRepresentation() {
        RealmRepresentation rep = managedRealm.admin().toRepresentation();
        Assertions.assertEquals(managedRealm.getName(), rep.getRealm());
        assertTrue(rep.isEnabled());
    }

    @Test
    public void createRealmEmpty() {
        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm("new-realm");

        adminClient.realms().create(rep);

        Assert.assertNames(adminClient.realms().findAll(), "master", managedRealm.getName(), "new-realm");

        List<String> clients = adminClient.realms().realm("new-realm").clients().findAll().stream().map(ClientRepresentation::getClientId).collect(Collectors.toList());
        assertThat(clients, containsInAnyOrder("account", "account-console", "admin-cli", "broker", "realm-management", "security-admin-console"));

        adminClient.realms().realm("new-realm").remove();

        Assert.assertNames(adminClient.realms().findAll(), "master", managedRealm.getName());
    }

    @Test
    public void createRealmWithValidConsoleUris() throws Exception {
        var realmNameWithSpaces = "new realm";

        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm(realmNameWithSpaces);
        rep.setEnabled(Boolean.TRUE);
        rep.setUsers(Collections.singletonList(UserBuilder.create()
                .username("new-realm-admin")
                .name("new-realm-admin", "new-realm-admin")
                .email("new-realm-admin@keycloak.org")
                .emailVerified(true)
                .password("password")
                .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.REALM_ADMIN)
                .build()));

        adminClient.realms().create(rep);

        Assert.assertNames(adminClient.realms().findAll(), "master", managedRealm.getName(), realmNameWithSpaces);

        final var urlPlaceHolders = ImmutableSet.of("${authBaseUrl}", "${authAdminUrl}");

        RealmResource newRealm = adminClient.realms().realm(realmNameWithSpaces);
        List<String> clientUris = newRealm.clients()
                .findAll()
                .stream()
                .flatMap(client -> Stream.concat(Stream.concat(Stream.concat(
                                        client.getRedirectUris().stream(),
                                        Stream.of(client.getBaseUrl())),
                                Stream.of(client.getRootUrl())),
                        Stream.of(client.getAdminUrl())))
                .filter(Objects::nonNull)
                .filter(uri -> !urlPlaceHolders.contains(uri))
                .collect(Collectors.toList());

        assertThat(clientUris, not(empty()));
        assertThat(clientUris, everyItem(containsString("/new%20realm/")));

        try (Keycloak client = adminClientFactory.create().realm(realmNameWithSpaces)
                .username("new-realm-admin").password("password").clientId(Constants.ADMIN_CLI_CLIENT_ID).build()) {
            Assertions.assertNotNull(client.serverInfo().getInfo());
        }

        adminClient.realms().realm(realmNameWithSpaces).remove();

        Assert.assertNames(adminClient.realms().findAll(), "master", managedRealm.getName());
    }

    @Test
    public void createRealmRejectReservedCharOrEmptyName() {
        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm("new-re;alm");
        assertThrows(BadRequestException.class, () -> adminClient.realms().create(rep));
        rep.setRealm("");
        assertThrows(BadRequestException.class, () -> adminClient.realms().create(rep));
        rep.setRealm("new-realm");
        rep.setId("invalid;id");
        assertThrows(BadRequestException.class, () -> adminClient.realms().create(rep));
    }

    @Test
    public void clientCreationListenerCanQueryImportedClient() {
        runOnServer.run(session -> {
            ClientRepresentation client = new ClientRepresentation();
            client.setClientId("listener-client");
            RealmRepresentation rep = new RealmRepresentation();
            rep.setRealm("client-creation-listener");
            rep.setClients(List.of(client));

            AtomicBoolean visible = new AtomicBoolean();
            ProviderEventListener listener = event -> {
                if (event instanceof ClientModel.ClientCreationEvent creation && creation.getKeycloakSession() == session) {
                    ClientModel created = creation.getCreatedClient();
                    if (client.getClientId().equals(created.getClientId())) {
                        ClientModel found = created.getRealm().getClientByClientId(created.getClientId());
                        visible.set(found != null && created.getId().equals(found.getId()));
                    }
                }
            };
            session.getKeycloakSessionFactory().register(listener);
            try {
                new RealmManager(session).importRealm(rep);
                assertTrue(visible.get(), "The imported client must be queryable during ClientCreationEvent");
            } finally {
                session.getKeycloakSessionFactory().unregister(listener);
                session.getTransactionManager().setRollbackOnly();
            }
        });
    }

    @Test
    public void clientValidationDoesNotFlushParentPerBatch() {
        int singleBatch = countParentFlushes(1);
        assertTrue(singleBatch > 0);
        assertEquals(singleBatch, countParentFlushes(201));
    }

    private int countParentFlushes(int clientCount) {
        return runOnServer.fetch(session -> {
            RealmRepresentation rep = realmWithClients("client-validation-" + clientCount, clientCount).build();
            RolesRepresentation roles = new RolesRepresentation();
            roles.setClient(rep.getClients().stream().collect(Collectors.toMap(ClientRepresentation::getClientId, c -> List.of())));
            rep.setRoles(roles);

            ParentFlushCounter counter = new ParentFlushCounter();
            session.getProvider(JpaConnectionProvider.class).getEntityManager().unwrap(Session.class).addEventListeners(counter);
            try {
                new RealmManager(session).importRealm(rep);
                return counter.count;
            } finally {
                session.getTransactionManager().setRollbackOnly();
            }
        }, Integer.class);
    }

    private static class ParentFlushCounter implements SessionEventListener {
        private int count;

        @Override
        public void flushStart() {
            count++;
        }
    }

    @Test
    public void createRealmPreservesClientScopeMappingsAcrossBatches() {
        RealmRepresentation rep = realmWithClients("client-batch-mappings", 101)
                .clientRoles("client-0", RoleBuilder.create("reader").description("Read access"))
                .build();
        ScopeMappingRepresentation mapping = new ScopeMappingRepresentation();
        mapping.setClient("client-100");
        mapping.role("reader");
        rep.setClientScopeMappings(Map.of("client-0", List.of(mapping)));

        adminClient.realms().create(rep);
        RealmResource realm = adminClient.realm(rep.getRealm());
        managedRealm.cleanup().add(r -> realm.remove());

        Map<String, String> clientIds = realm.clients().findAll("client-", null, true, null, null).stream()
                .collect(Collectors.toMap(ClientRepresentation::getClientId, ClientRepresentation::getId));
        Assert.assertNames(clientIds.keySet(), rep.getClients().stream().map(ClientRepresentation::getClientId).toArray(String[]::new));
        List<RoleRepresentation> mappings = realm.clients().get(clientIds.get("client-100"))
                .getScopeMappings().clientLevel(clientIds.get("client-0")).listAll();
        Assert.assertNames(mappings, "reader");
        assertEquals("Read access", mappings.get(0).getDescription());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 100})
    public void createRealmRejectsInvalidClientAcrossBatches(int invalidIndex) {
        RealmRepresentation rep = realmWithClients("invalid-client-batch-" + invalidIndex, 101).build();
        ClientRepresentation invalidClient = rep.getClients().get(invalidIndex);
        invalidClient.setProtocol("invalid-protocol");

        BadRequestException error = assertThrows(BadRequestException.class, () -> {
            adminClient.realms().create(rep);
            managedRealm.cleanup().add(r -> adminClient.realm(rep.getRealm()).remove());
        });
        String message = error.getResponse().readEntity(ErrorRepresentation.class).getErrorMessage();
        assertThat(message, containsString("Invalid client " + invalidClient.getClientId() + ":"));
        assertThat(message, containsString("Invalid protocol: " + invalidClient.getProtocol()));
        assertThrows(NotFoundException.class, () -> adminClient.realm(rep.getRealm()).toRepresentation());
    }

    private static RealmBuilder realmWithClients(String name, int clientCount) {
        return RealmBuilder.create().name(name).clients(IntStream.range(0, clientCount)
                .mapToObj(i -> ClientBuilder.create("client-" + i))
                .toArray(ClientBuilder[]::new));
    }

    @Test
    public void createRealmCheckDefaultPasswordPolicy() {
        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm("new-realm");

        adminClient.realms().create(rep);

        assertNull(adminClient.realm("new-realm").toRepresentation().getPasswordPolicy());

        adminClient.realms().realm("new-realm").remove();

        rep.setPasswordPolicy("length(8)");

        adminClient.realms().create(rep);

        assertEquals("length(8)", adminClient.realm("new-realm").toRepresentation().getPasswordPolicy());

        adminClient.realms().realm("new-realm").remove();
    }

    @Test
    @DatabaseTest
    public void createRealmFromJson() throws IOException {
        RealmRepresentation rep = JsonSerialization.readValue(getClass().getResourceAsStream("testrealm.json"), RealmRepresentation.class);
        adminClient.realms().create(rep);

        RealmRepresentation created = adminClient.realms().realm("admin-test-1").toRepresentation();
        assertRealm(rep, created);

        adminClient.realms().realm("admin-test-1").remove();
    }

    //KEYCLOAK-6146
    @Test
    public void createRealmWithPasswordPolicyFromJsonWithInvalidPasswords() throws IOException {
        RealmRepresentation rep = JsonSerialization.readValue(getClass().getResourceAsStream("testrealm-keycloak-6146-error.json"), RealmRepresentation.class);
        //try to create realm with password policies and users with plain-text passwords what doesn't met the policies
        try {
            adminClient.realms().create(rep);
        } catch (BadRequestException ex) {
            //ensure the realm was not created
            Assertions.assertThrows(NotFoundException.class, () -> {
                adminClient.realms().realm("secure-app").toRepresentation();
            });
        }
    }

    //KEYCLOAK-6146
    @Test
    public void createRealmWithPasswordPolicyFromJsonWithValidPasswords() throws IOException {
        RealmRepresentation rep = JsonSerialization.readValue(RealmCreateTest.class.getResourceAsStream("testrealm-keycloak-6146.json"), RealmRepresentation.class);
        adminClient.realms().create(rep);
        assertRealm(rep, adminClient.realm(rep.getRealm()).toRepresentation());
        adminClient.realms().realm(rep.getRealm()).remove();
    }

    private void assertRealm(RealmRepresentation realm, RealmRepresentation storedRealm) {
        if (realm.getRealm() != null) {
            assertEquals(realm.getRealm(), storedRealm.getRealm());
        }
        if (realm.isEnabled() != null) assertEquals(realm.isEnabled(), storedRealm.isEnabled());
        if (realm.isBruteForceProtected() != null) assertEquals(realm.isBruteForceProtected(), storedRealm.isBruteForceProtected());
        if (realm.getMaxFailureWaitSeconds() != null) assertEquals(realm.getMaxFailureWaitSeconds(), storedRealm.getMaxFailureWaitSeconds());
        if (realm.getMinimumQuickLoginWaitSeconds() != null) assertEquals(realm.getMinimumQuickLoginWaitSeconds(), storedRealm.getMinimumQuickLoginWaitSeconds());
        if (realm.getWaitIncrementSeconds() != null) assertEquals(realm.getWaitIncrementSeconds(), storedRealm.getWaitIncrementSeconds());
        if (realm.getQuickLoginCheckMilliSeconds() != null) assertEquals(realm.getQuickLoginCheckMilliSeconds(), storedRealm.getQuickLoginCheckMilliSeconds());
        if (realm.getMaxDeltaTimeSeconds() != null) assertEquals(realm.getMaxDeltaTimeSeconds(), storedRealm.getMaxDeltaTimeSeconds());
        if (realm.getFailureFactor() != null) assertEquals(realm.getFailureFactor(), storedRealm.getFailureFactor());
        if (realm.isRegistrationAllowed() != null) assertEquals(realm.isRegistrationAllowed(), storedRealm.isRegistrationAllowed());
        if (realm.isRegistrationEmailAsUsername() != null) assertEquals(realm.isRegistrationEmailAsUsername(), storedRealm.isRegistrationEmailAsUsername());
        if (realm.isRememberMe() != null) assertEquals(realm.isRememberMe(), storedRealm.isRememberMe());
        if (realm.isVerifyEmail() != null) assertEquals(realm.isVerifyEmail(), storedRealm.isVerifyEmail());
        if (realm.isLoginWithEmailAllowed() != null) assertEquals(realm.isLoginWithEmailAllowed(), storedRealm.isLoginWithEmailAllowed());
        if (realm.isDuplicateEmailsAllowed() != null) assertEquals(realm.isDuplicateEmailsAllowed(), storedRealm.isDuplicateEmailsAllowed());
        if (realm.isResetPasswordAllowed() != null) assertEquals(realm.isResetPasswordAllowed(), storedRealm.isResetPasswordAllowed());
        if (realm.isEditUsernameAllowed() != null) assertEquals(realm.isEditUsernameAllowed(), storedRealm.isEditUsernameAllowed());
        if (realm.getSslRequired() != null) assertEquals(realm.getSslRequired(), storedRealm.getSslRequired());
        if (realm.getAccessCodeLifespan() != null) assertEquals(realm.getAccessCodeLifespan(), storedRealm.getAccessCodeLifespan());
        if (realm.getAccessCodeLifespanUserAction() != null)
            assertEquals(realm.getAccessCodeLifespanUserAction(), storedRealm.getAccessCodeLifespanUserAction());
        if (realm.getActionTokenGeneratedByAdminLifespan() != null)
            assertEquals(realm.getActionTokenGeneratedByAdminLifespan(), storedRealm.getActionTokenGeneratedByAdminLifespan());
        if (realm.getActionTokenGeneratedByUserLifespan() != null)
            assertEquals(realm.getActionTokenGeneratedByUserLifespan(), storedRealm.getActionTokenGeneratedByUserLifespan());
        else
            assertEquals(realm.getAccessCodeLifespanUserAction(), storedRealm.getActionTokenGeneratedByUserLifespan());
        if (realm.getNotBefore() != null) assertEquals(realm.getNotBefore(), storedRealm.getNotBefore());
        if (realm.getAccessTokenLifespan() != null) assertEquals(realm.getAccessTokenLifespan(), storedRealm.getAccessTokenLifespan());
        if (realm.getAccessTokenLifespanForImplicitFlow() != null) assertEquals(realm.getAccessTokenLifespanForImplicitFlow(), storedRealm.getAccessTokenLifespanForImplicitFlow());
        if (realm.getSsoSessionIdleTimeout() != null) assertEquals(realm.getSsoSessionIdleTimeout(), storedRealm.getSsoSessionIdleTimeout());
        if (realm.getSsoSessionMaxLifespan() != null) assertEquals(realm.getSsoSessionMaxLifespan(), storedRealm.getSsoSessionMaxLifespan());
        if (realm.getSsoSessionIdleTimeoutRememberMe() != null) Assert.assertEquals(realm.getSsoSessionIdleTimeoutRememberMe(), storedRealm.getSsoSessionIdleTimeoutRememberMe());
        if (realm.getSsoSessionMaxLifespanRememberMe() != null) Assert.assertEquals(realm.getSsoSessionMaxLifespanRememberMe(), storedRealm.getSsoSessionMaxLifespanRememberMe());
        if (realm.getClientSessionIdleTimeout() != null)
            Assertions.assertEquals(realm.getClientSessionIdleTimeout(), storedRealm.getClientSessionIdleTimeout());
        if (realm.getClientSessionMaxLifespan() != null)
            Assertions.assertEquals(realm.getClientSessionMaxLifespan(), storedRealm.getClientSessionMaxLifespan());
        if (realm.getClientOfflineSessionIdleTimeout() != null)
            Assertions.assertEquals(realm.getClientOfflineSessionIdleTimeout(), storedRealm.getClientOfflineSessionIdleTimeout());
        if (realm.getClientOfflineSessionMaxLifespan() != null)
            Assertions.assertEquals(realm.getClientOfflineSessionMaxLifespan(), storedRealm.getClientOfflineSessionMaxLifespan());
        if (realm.getRequiredCredentials() != null) {
            assertNotNull(storedRealm.getRequiredCredentials());
            for (String cred : realm.getRequiredCredentials()) {
                assertTrue(storedRealm.getRequiredCredentials().contains(cred));
            }
        }
        if (realm.getLoginTheme() != null) assertEquals(realm.getLoginTheme(), storedRealm.getLoginTheme());
        if (realm.getAccountTheme() != null) assertEquals(realm.getAccountTheme(), storedRealm.getAccountTheme());
        if (realm.getAdminTheme() != null) assertEquals(realm.getAdminTheme(), storedRealm.getAdminTheme());
        if (realm.getEmailTheme() != null) assertEquals(realm.getEmailTheme(), storedRealm.getEmailTheme());

        if (realm.getPasswordPolicy() != null) assertEquals(realm.getPasswordPolicy(), storedRealm.getPasswordPolicy());

        if (realm.getSmtpServer() != null) {
            assertEquals(realm.getSmtpServer(), storedRealm.getSmtpServer());
        }

        if (realm.getBrowserSecurityHeaders() != null) {
            assertEquals(realm.getBrowserSecurityHeaders(), storedRealm.getBrowserSecurityHeaders());
        }

        if (realm.getAttributes() != null) {
            HashMap<String, String> attributes = new HashMap<>();
            attributes.putAll(storedRealm.getAttributes());
            attributes.entrySet().retainAll(realm.getAttributes().entrySet());
            assertEquals(realm.getAttributes(), attributes);
        }

        if (realm.isUserManagedAccessAllowed() != null) assertEquals(realm.isUserManagedAccessAllowed(), storedRealm.isUserManagedAccessAllowed());
    }
}
