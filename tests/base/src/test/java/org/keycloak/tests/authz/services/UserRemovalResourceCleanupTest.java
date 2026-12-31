package org.keycloak.tests.authz.services;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.AuthorizationResource;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.store.StoreFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.PartialImportRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.ResourcePermissionRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.providers.runonserver.FetchOnServer;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * When a user is removed, the resources and the permission tickets of this user are removed as well. This must be limited to
 * the realm of the user.
 */
@KeycloakIntegrationTest
public class UserRemovalResourceCleanupTest {

    private static final String SCOPE = "view";

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectRealm(ref = "other", lifecycle = LifeCycle.METHOD)
    ManagedRealm otherRealm;

    @InjectClient(config = ResourceServerConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedClient resourceServer;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    private String requesterId;

    @BeforeEach
    public void createRequester() {
        requesterId = importUser(realm, KeycloakModelUtils.generateId());
    }

    @Test
    public void userOfSameRealm() {
        String ownerId = importUser(realm, KeycloakModelUtils.generateId());
        createResource("user-resource", ownerId);
        createResource("shared-resource", null);

        deleteUser(realm, ownerId);

        assertEquals(Set.of("shared-resource"), resourceNames());
        assertEquals(Set.of("shared-resource permission"), permissionNames());
        assertEquals(1, permissionTickets());

        deleteUser(realm, requesterId);
        assertEquals(Set.of("shared-resource"), resourceNames());
        assertEquals(0, permissionTickets());
    }

    @Test
    public void userOfOtherRealmWithIdOfResourceServer() {
        createResource("shared-resource", null);

        // the resources of a resource server are owned by the client
        importUser(otherRealm, resourceServer.getId());
        deleteUser(otherRealm, resourceServer.getId());

        assertEquals(Set.of("shared-resource"), resourceNames());
        assertEquals(Set.of("shared-resource permission"), permissionNames());
        assertEquals(1, permissionTickets());
    }

    @Test
    public void userOfOtherRealmWithIdOfRequester() {
        // the ids of stored users are unique in all realms, so use the id of a requester that is not stored
        requesterId = KeycloakModelUtils.generateId();
        createResource("shared-resource", null);

        importUser(otherRealm, requesterId);
        deleteUser(otherRealm, requesterId);

        assertEquals(1, permissionTickets());
    }

    private static String importUser(ManagedRealm realm, String id) {
        UserRepresentation user = UserBuilder.create("user-" + id).build();
        user.setId(id);
        PartialImportRepresentation partialImport = new PartialImportRepresentation();
        partialImport.setIfResourceExists(PartialImportRepresentation.Policy.FAIL.toString());
        partialImport.setUsers(List.of(user));
        realm.admin().partialImport(partialImport).close();
        assertEquals(id, realm.admin().users().get(id).toRepresentation().getId());
        return id;
    }

    private static void deleteUser(ManagedRealm realm, String id) {
        try (Response response = realm.admin().users().delete(id)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }

    /**
     * Creates a resource with a permission and with a permission ticket of the requester
     */
    private void createResource(String name, String ownerId) {
        ResourceRepresentation resource = new ResourceRepresentation(name);
        if (ownerId != null) {
            resource.setOwner(ownerId);
            resource.setOwnerManagedAccess(true);
        }
        resource.addScope(SCOPE);
        String resourceId = Authz.create(resourceServer, resource).getId();

        Authz.create(resourceServer, ResourcePermissionRepresentation.create()
                .name(name + " permission")
                .resources(Set.of(resourceId))
                .build());

        runOnServer.run(PermissionTickets.create(resourceServer.getId(), resourceId, requesterId));
    }

    private Set<String> resourceNames() {
        return authorization().resources().resources().stream().map(ResourceRepresentation::getName).collect(Collectors.toSet());
    }

    private Set<String> permissionNames() {
        return authorization().policies().policies().stream()
                .filter(policy -> "resource".equals(policy.getType()))
                .map(PolicyRepresentation::getName)
                .collect(Collectors.toSet());
    }

    private int permissionTickets() {
        return runOnServer.fetch(PermissionTickets.count(resourceServer.getId()), Integer.class);
    }

    private AuthorizationResource authorization() {
        return resourceServer.admin().authorization();
    }

    public static class ResourceServerConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("resource-server").secret("secret").authorizationServicesEnabled(true);
        }
    }

    /**
     * Separate class, because the test class uses the admin client, which is not available on the server
     */
    private static class PermissionTickets {

        static RunOnServer create(String clientId, String resourceId, String requesterId) {
            return session -> {
                StoreFactory stores = session.getProvider(AuthorizationProvider.class).getStoreFactory();
                ResourceServer server = resourceServer(session, clientId);
                stores.getPermissionTicketStore().create(server, stores.getResourceStore().findById(server, resourceId),
                        stores.getScopeStore().findByName(server, SCOPE), requesterId);
            };
        }

        static FetchOnServer count(String clientId) {
            return session -> session.getProvider(AuthorizationProvider.class).getStoreFactory().getPermissionTicketStore()
                    .find(resourceServer(session, clientId), Map.of(), null, null).size();
        }

        private static ResourceServer resourceServer(KeycloakSession session, String clientId) {
            return session.getProvider(AuthorizationProvider.class).getStoreFactory().getResourceServerStore()
                    .findByClient(session.getContext().getRealm().getClientById(clientId));
        }
    }
}
