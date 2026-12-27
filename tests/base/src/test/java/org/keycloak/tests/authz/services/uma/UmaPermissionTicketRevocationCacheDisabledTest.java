/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package org.keycloak.tests.authz.services.uma;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.authorization.client.AuthorizationDeniedException;
import org.keycloak.authorization.client.AuthzClient;
import org.keycloak.authorization.client.Configuration;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.authorization.AuthorizationRequest;
import org.keycloak.representations.idm.authorization.Permission;
import org.keycloak.representations.idm.authorization.PermissionTicketRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.representations.idm.authorization.ScopeRepresentation;
import org.keycloak.representations.idm.authorization.UmaPermissionRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;

import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = UmaPermissionTicketRevocationCacheDisabledTest.AuthorizationCacheDisabledServerConfig.class)
public class UmaPermissionTicketRevocationCacheDisabledTest {

    private static final String RESOURCE_SERVER_ID = "resource-server";

    @InjectRealm(config = TestRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectClient(config = TestResourceServerConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedClient resourceServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectHttpClient
    HttpClient httpClient;

    private AuthzClient authzClient;

    @BeforeEach
    public void enableRemoteResourceManagement() {
        RoleRepresentation umaProtectionRole = resourceServer.admin().roles().get("uma_protection").toRepresentation();
        for (String username : List.of("alice", "marta")) {
            String userId = realm.admin().users().search(username).get(0).getId();
            realm.admin().users().get(userId).roles().clientLevel(resourceServer.getId()).add(List.of(umaProtectionRole));
        }

        ResourceServerRepresentation settings = resourceServer.admin().authorization().getSettings();
        settings.setAllowRemoteResourceManagement(true);
        resourceServer.admin().authorization().update(settings);

        authzClient = AuthzClient.create(new Configuration(keycloakUrls.getBase(), realm.getName(), resourceServer.getClientId(),
                Map.of("secret", resourceServer.getSecret()), httpClient));
    }

    @Test
    public void testRevokingTicketUpdatesBackingPolicyAndPermissionsWhenCacheDisabled() {
        ResourceRepresentation resource = new ResourceRepresentation("alice-doc", "view", "delete");
        resource.setOwnerManagedAccess(true);
        resource = authzClient.protection("alice", "password").resource().create(resource);

        PermissionTicketRepresentation viewTicket = new PermissionTicketRepresentation();
        viewTicket.setResource(resource.getId());
        viewTicket.setScopeName("view");
        viewTicket.setRequesterName("marta");
        viewTicket.setGranted(true);
        viewTicket = authzClient.protection("alice", "password").permission().create(viewTicket);

        PermissionTicketRepresentation deleteTicket = new PermissionTicketRepresentation();
        deleteTicket.setResource(resource.getId());
        deleteTicket.setScopeName("delete");
        deleteTicket.setRequesterName("marta");
        deleteTicket.setGranted(true);
        deleteTicket = authzClient.protection("alice", "password").permission().create(deleteTicket);

        List<UmaPermissionRepresentation> policies = authzClient.protection("alice", "password").policy(resource.getId()).find(null, null, null, null);
        assertEquals(1, policies.size());
        assertEquals(Set.of("view", "delete"), policies.get(0).getScopes());

        String martaToken = authzClient.obtainAccessToken("marta", "password").getToken();

        AuthorizationRequest request = new AuthorizationRequest();
        request.addPermission(resource.getId(), "view", "delete");

        List<Permission> permissions = authzClient.authorization(martaToken).getPermissions(request);
        assertEquals(1, permissions.size());
        assertTrue(permissions.get(0).getScopes().containsAll(Set.of("view", "delete")));

        authzClient.protection("alice", "password").permission().delete(deleteTicket.getId());

        policies = authzClient.protection("alice", "password").policy(resource.getId()).find(null, null, null, null);
        assertEquals(1, policies.size());
        assertEquals(Set.of("view"), policies.get(0).getScopes());

        permissions = authzClient.authorization(martaToken).getPermissions(request);
        assertEquals(1, permissions.size());
        assertEquals(Set.of("view"), permissions.get(0).getScopes());
        assertFalse(permissions.get(0).getScopes().contains("delete"));

        authzClient.protection("alice", "password").permission().delete(viewTicket.getId());

        policies = authzClient.protection("alice", "password").policy(resource.getId()).find(null, null, null, null);
        assertTrue(policies.isEmpty(), "backing policy must be deleted when all tickets are revoked");

        assertThrows(AuthorizationDeniedException.class,
                () -> authzClient.authorization(martaToken).getPermissions(request));
    }

    @Test
    public void testScopeRemovalDeletesTicketsOfRemovedScopeOnlyWhenCacheDisabled() {
        ResourceRepresentation aliceResource = createResourceWithScopes("alice", "alice-doc");
        ResourceRepresentation aliceOtherResource = createResourceWithScopes("alice", "alice-other-doc");
        ResourceRepresentation martaResource = createResourceWithScopes("marta", "marta-doc");

        for (String scope : List.of("view", "delete")) {
            grantTicket("alice", aliceResource, scope, "marta");
            grantTicket("alice", aliceOtherResource, scope, "marta");
            grantTicket("marta", martaResource, scope, "alice");
        }
        // a pending ticket of another requester for the scope that is going to be removed
        createTicket("alice", aliceResource, "delete", "bob", false);

        aliceResource.setScopes(Set.of(new ScopeRepresentation("view")));
        authzClient.protection("alice", "password").resource().update(aliceResource);

        // only the tickets of the removed scope on the updated resource are gone, both granted and pending ones
        assertEquals(Set.of("view"), ticketScopes("alice", aliceResource));
        assertEquals(1, authzClient.protection("alice", "password").permission().findByResource(aliceResource.getId()).size());
        // tickets for the same scope on another resource of the same owner are untouched
        assertEquals(Set.of("view", "delete"), ticketScopes("alice", aliceOtherResource));
        // and the backing policy no longer grants the removed scope
        List<UmaPermissionRepresentation> policies = authzClient.protection("alice", "password").policy(aliceResource.getId()).find(null, null, null, null);
        assertEquals(1, policies.size());
        assertEquals(Set.of("view"), policies.get(0).getScopes());
        // tickets for the same scope on another owner's resource are untouched
        assertEquals(Set.of("view", "delete"), ticketScopes("marta", martaResource));
    }

    @Test
    public void testRemovingAllScopesDeletesTicketsAndBackingPolicyWhenCacheDisabled() {
        ResourceRepresentation aliceResource = createResourceWithScopes("alice", "alice-doc");
        ResourceRepresentation aliceOtherResource = createResourceWithScopes("alice", "alice-other-doc");

        for (String scope : List.of("view", "delete")) {
            grantTicket("alice", aliceResource, scope, "marta");
            grantTicket("alice", aliceOtherResource, scope, "marta");
        }
        createTicket("alice", aliceResource, "delete", "bob", false);

        aliceResource.setScopes(Set.of());
        authzClient.protection("alice", "password").resource().update(aliceResource);

        // the updated resource has neither tickets nor a backing policy left
        assertTrue(authzClient.protection("alice", "password").permission().findByResource(aliceResource.getId()).isEmpty());
        assertTrue(authzClient.protection("alice", "password").policy(aliceResource.getId()).find(null, null, null, null).isEmpty(),
                "backing policy must be deleted when the last grant is removed");
        // the tickets and the backing policy of the other resource of the same owner are untouched
        assertEquals(Set.of("view", "delete"), ticketScopes("alice", aliceOtherResource));
        List<UmaPermissionRepresentation> otherPolicies = authzClient.protection("alice", "password").policy(aliceOtherResource.getId()).find(null, null, null, null);
        assertEquals(1, otherPolicies.size());
        assertEquals(Set.of("view", "delete"), otherPolicies.get(0).getScopes());
    }

    private Set<String> ticketScopes(String owner, ResourceRepresentation resource) {
        Map<String, String> scopeNames = resourceServer.admin().authorization().scopes().scopes().stream()
                .collect(Collectors.toMap(ScopeRepresentation::getId, ScopeRepresentation::getName));

        return authzClient.protection(owner, "password").permission().findByResource(resource.getId()).stream()
                .map(ticket -> scopeNames.get(ticket.getScope()))
                .collect(Collectors.toSet());
    }

    private ResourceRepresentation createResourceWithScopes(String owner, String name) {
        ResourceRepresentation resource = new ResourceRepresentation(name, "view", "delete");
        resource.setOwnerManagedAccess(true);
        return authzClient.protection(owner, "password").resource().create(resource);
    }

    private void grantTicket(String owner, ResourceRepresentation resource, String scope, String requester) {
        createTicket(owner, resource, scope, requester, true);
    }

    private void createTicket(String owner, ResourceRepresentation resource, String scope, String requester, boolean granted) {
        PermissionTicketRepresentation ticket = new PermissionTicketRepresentation();
        ticket.setResource(resource.getId());
        ticket.setScopeName(scope);
        ticket.setRequesterName(requester);
        ticket.setGranted(granted);
        authzClient.protection(owner, "password").permission().create(ticket);
    }

    public static class AuthorizationCacheDisabledServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.dependency("org.keycloak.tests", "keycloak-tests-custom-providers")
                    .option("spi-authorization-cache--default--enabled", "false");
        }
    }

    public static class TestRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm
                    .users(UserBuilder.create("alice").name("Alice", "Test").email("alice@example.org").emailVerified(true).password("password"))
                    .users(UserBuilder.create("marta").name("Marta", "Test").email("marta@example.org").emailVerified(true).password("password"))
                    .users(UserBuilder.create("bob").name("Bob", "Test").email("bob@example.org").emailVerified(true).password("password"));
        }
    }

    public static class TestResourceServerConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId(RESOURCE_SERVER_ID)
                    .secret("secret")
                    .authorizationServicesEnabled(true)
                    .directAccessGrantsEnabled();
        }
    }
}
