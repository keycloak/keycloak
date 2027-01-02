package org.keycloak.tests.authz.services.uma;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.client.AuthorizationDeniedException;
import org.keycloak.authorization.client.AuthzClient;
import org.keycloak.authorization.client.Configuration;
import org.keycloak.authorization.client.resource.ProtectionResource;
import org.keycloak.authorization.client.util.HttpResponseException;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.store.ResourceStore;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.authorization.AuthorizationRequest;
import org.keycloak.representations.idm.authorization.Permission;
import org.keycloak.representations.idm.authorization.PermissionRequest;
import org.keycloak.representations.idm.authorization.PermissionTicketRepresentation;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.representations.idm.authorization.ScopeRepresentation;
import org.keycloak.representations.idm.authorization.UmaPermissionRepresentation;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.util.JsonSerialization;

import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class ProtectionApiTest {

    private static final String RESOURCE_SERVER_ID = "resource-server";

    @InjectRealm(config = TestRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectClient(config = TestResourceServerConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedClient resourceServer;

    @InjectAdminEvents
    AdminEvents adminEvents;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    private AuthzClient authzClient;

    private ResourceRepresentation martaResource;

    private ResourceRepresentation aliceOtherResource;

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
    public void testResourceCreationAdminEventIdentifiesDelegatedUser() {
        String userId = realm.admin().users().search("alice", true).get(0).getId();
        adminEvents.skipAll();

        ResourceRepresentation resource = authzClient.protection("alice", "password").resource()
                .create(ownerManagedResource("alice-resource"));

        assertEquals(userId, resource.getOwner().getId());
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.CREATE)
                .resourceType(ResourceType.AUTHORIZATION_RESOURCE)
                .auth(realm.getId(), resourceServer.getId(), userId);
    }

    @Test
    public void cachedInstancesCannotGrantAccessToAnotherOwnersResource() {
        ResourceRepresentation document = ownerManagedResource("alice-document", "read");
        document.setType("instance.document");
        String aliceDocumentId = authzClient.protection("alice", "password").resource().create(document).getId();

        ProtectionResource marta = authzClient.protection("marta", "password");
        ResourceRepresentation instance = ownerManagedResource("marta-document", "read");
        instance.setType("document");
        String martaDocumentId = marta.resource().create(instance).getId();

        UmaPermissionRepresentation permission = new UmaPermissionRepresentation();
        permission.setName("read-marta-document");
        permission.addUser("marta");
        permission.addScope("read");
        marta.policy(martaDocumentId).create(permission);

        AuthorizationRequest instances = new AuthorizationRequest();
        instances.addPermission("resource-type-instance:document", "read");
        authzClient.authorization("marta", "password").authorize(instances);

        AuthorizationRequest target = new AuthorizationRequest();
        target.addPermission(aliceDocumentId, "read");
        assertThrows(AuthorizationDeniedException.class, () -> authzClient.authorization("marta", "password").authorize(target));
    }

    @Test
    public void testRejectsClientSuppliedIdWithoutChangingExistingResource() {
        ProtectionResource alice = authzClient.protection("alice", "password");
        ResourceRepresentation existing = alice.resource().create(new ResourceRepresentation("alice-resource", Set.of()));

        ResourceRepresentation registration = new ResourceRepresentation("overwritten-resource", Set.of());
        registration.setId(existing.getId());

        RuntimeException exception = assertThrows(RuntimeException.class,
                () -> authzClient.protection("marta", "password").resource().create(registration));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), ((HttpResponseException) exception.getCause()).getStatusCode());
        assertEquals("alice-resource", alice.resource().findById(existing.getId()).getName());

        ResourceRepresentation created = authzClient.protection("marta", "password").resource()
                .create(new ResourceRepresentation("marta-resource", Set.of()));
        assertNotNull(created.getId());
    }

    // the Permission API issues signed permission tickets that carry caller-supplied claims evaluated by claim-based
    // policies, so, like the rest of the Protection API, it must only be available to the resource server itself and
    // to holders of the uma_protection role
    @Test
    public void testPermissionApiRejectsUserWithoutProtectionRole() throws IOException {
        ResourceRepresentation resource = createAdminManagedResource("permission-api-resource");

        assertPermissionApiRejected("bob", new PermissionRequest(resource.getId()));

        PermissionRequest withClaims = new PermissionRequest(resource.getId());
        withClaims.setClaim("dept", "engineering");
        assertPermissionApiRejected("bob", withClaims);
    }

    @Test
    public void testPermissionApiAllowsResourceServerAndProtectionRoleHolder() {
        ResourceRepresentation resource = createAdminManagedResource("permission-api-resource");

        PermissionRequest withClaims = new PermissionRequest(resource.getId());
        withClaims.setClaim("dept", "engineering");

        assertNotNull(authzClient.protection().permission().create(withClaims).getTicket());
        assertNotNull(authzClient.protection("alice", "password").permission().create(withClaims).getTicket());
    }

    // unlike the Permission API, the Policy API is intended for regular users: the token represents the consent given
    // to the resource server to manage the permissions of the resources the user owns
    @Test
    public void testPolicyApiDoesNotRequireProtectionRole() {
        ResourceRepresentation resource = ownerManagedResource("bob-resource");
        resource.setOwner(realm.admin().users().search("bob", true).get(0).getId());
        try (Response response = resourceServer.admin().authorization().resources().create(resource)) {
            resource = response.readEntity(ResourceRepresentation.class);
        }

        UmaPermissionRepresentation permission = new UmaPermissionRepresentation();
        permission.setName("share-bob-resource");
        permission.addUser("alice");

        ProtectionResource bob = authzClient.protection("bob", "password");
        UmaPermissionRepresentation created = bob.policy(resource.getId()).create(permission);

        assertNotNull(created.getId());
        assertEquals(created.getId(), bob.policy(resource.getId()).findById(created.getId()).getId());
    }

    // findById(), delete() and update() resolved the target policy by resource ownership alone, with no
    // check on the policy's own type or owner. The delegate backing these endpoints is constructed with a
    // null auth, so every administrative check in PolicyResourceService is skipped, leaving resource
    // ownership as the only gate. An administrator-authored permission governing a user-owned resource -
    // whether a non-uma policy type, or a uma policy an admin created without setting an owner - was
    // therefore readable, rewritable and deletable through the self-service API
    @Test
    public void testByIdEndpointsRejectAdministratorAuthoredPolicyOnOwnedResource() {
        ResourceRepresentation aliceResource = authzClient.protection("alice", "password").resource()
                .create(ownerManagedResource("alice-admin-policy-resource"));

        String noOwnerPolicyId = createAdminAuthoredPolicy(aliceResource.getId(), "uma", null);
        String wrongTypePolicyId = createAdminAuthoredPolicy(aliceResource.getId(), "role", "alice");

        for (String policyId : List.of(noOwnerPolicyId, wrongTypePolicyId)) {
            assertThrows(RuntimeException.class,
                    () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).findById(policyId));

            UmaPermissionRepresentation permission = new UmaPermissionRepresentation();
            permission.setId(policyId);
            assertThrows(RuntimeException.class,
                    () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).update(permission));

            assertThrows(RuntimeException.class,
                    () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).delete(policyId));

            // untouched by the rejected operations, checked through the admin API
            assertNotNull(resourceServer.admin().authorization().policies().policy(policyId).toRepresentation());
        }
    }

    // a policy associated with no resource at all (an admin-managed policy, or one bound to a resource
    // type) has no resource owner to check the caller against, so it must be rejected rather than accepted
    @Test
    public void testDeleteAndFindByIdRejectPolicyWithoutResources() {
        String policyId = KeycloakModelUtils.generateId();
        String realmName = realm.getName();

        runOnServer.run(session -> createPolicyWithoutResources(session, realmName, policyId));

        for (String user : List.of("alice", "marta")) {
            RuntimeException deleteException = assertThrows(RuntimeException.class,
                    () -> authzClient.protection(user, "password").policy(policyId).delete(policyId));
            assertEquals(Status.NOT_FOUND.getStatusCode(), ((HttpResponseException) deleteException.getCause()).getStatusCode());

            RuntimeException findByIdException = assertThrows(RuntimeException.class,
                    () -> authzClient.protection(user, "password").policy(policyId).findById(policyId));
            assertEquals(Status.NOT_FOUND.getStatusCode(), ((HttpResponseException) findByIdException.getCause()).getStatusCode());
        }

        assertNotNull(resourceServer.admin().authorization().policies().policy(policyId).toRepresentation());
    }

    // a uma policy spanning more than one resource is rejected outright, even when the caller owns the
    // policy and one of its resources; checkRequest() only ever validates the first resource returned by
    // iteration order, so without this guard the owner could reach a policy that also governs a resource
    // owned by someone else
    @Test
    public void testByIdEndpointsRejectUmaPolicyWithMultipleResources() {
        ResourceRepresentation aliceResource = authzClient.protection("alice", "password").resource()
                .create(ownerManagedResource("alice-multi-resource-policy-resource"));
        ResourceRepresentation martaResource = authzClient.protection("marta", "password").resource()
                .create(ownerManagedResource("marta-multi-resource-policy-resource"));

        String policyId = createMultiResourceUmaPolicy(List.of(aliceResource.getId(), martaResource.getId()), "alice");

        assertThrows(RuntimeException.class,
                () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).findById(policyId));

        assertThrows(RuntimeException.class,
                () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).delete(policyId));

        UmaPermissionRepresentation permission = new UmaPermissionRepresentation();
        permission.setId(policyId);
        assertThrows(RuntimeException.class,
                () -> authzClient.protection("alice", "password").policy(aliceResource.getId()).update(permission));

        // untouched by the rejected operations, checked through the admin API
        assertNotNull(resourceServer.admin().authorization().policies().policy(policyId).toRepresentation());
    }

    // a user-managed permission is only ever created through the Protection API with a single resource
    // attached; multiple resources on a uma-type policy are only reachable by an administrator wiring one up
    // directly through the full admin API, which is not the expected shape for this policy type
    @Test
    public void testAdminApiRejectsUmaPolicyWithMultipleResources() {
        ResourceRepresentation resourceA = createAdminManagedResource("admin-resource-a");
        ResourceRepresentation resourceB = createAdminManagedResource("admin-resource-b");

        PolicyRepresentation representation = new PolicyRepresentation();
        representation.setName("admin-authored-uma-policy");
        representation.setType("uma");
        representation.setResources(Set.of(resourceA.getId(), resourceB.getId()));

        try (Response response = resourceServer.admin().authorization().policies().create(representation)) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }

        assertNull(resourceServer.admin().authorization().policies().findByName("admin-authored-uma-policy"));
    }

    @Test
    public void testAdminApiRejectsAddingAnotherResourceToExistingUmaPolicy() {
        ResourceRepresentation resourceA = createAdminManagedResource("admin-resource-c");
        ResourceRepresentation resourceB = createAdminManagedResource("admin-resource-d");

        PolicyRepresentation representation = new PolicyRepresentation();
        representation.setName("single-resource-uma-policy");
        representation.setType("uma");
        representation.setResources(Set.of(resourceA.getId()));

        try (Response response = resourceServer.admin().authorization().policies().create(representation)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        PolicyRepresentation created = resourceServer.admin().authorization().policies().findByName("single-resource-uma-policy");
        created.setResources(Set.of(resourceA.getId(), resourceB.getId()));

        assertThrows(WebApplicationException.class,
                () -> resourceServer.admin().authorization().policies().policy(created.getId()).update(created));
    }

    // the stored policy type cannot be changed through the update representation, so the single-resource
    // validation must be enforced against the persisted policy type rather than the submitted one; otherwise
    // omitting the type on the update payload would bypass the check entirely
    @Test
    public void testAdminApiRejectsAddingAnotherResourceWhenTypeIsOmittedFromUpdate() {
        ResourceRepresentation resourceA = createAdminManagedResource("admin-resource-e");
        ResourceRepresentation resourceB = createAdminManagedResource("admin-resource-f");

        PolicyRepresentation representation = new PolicyRepresentation();
        representation.setName("single-resource-uma-policy-omitted-type");
        representation.setType("uma");
        representation.setResources(Set.of(resourceA.getId()));

        try (Response response = resourceServer.admin().authorization().policies().create(representation)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        PolicyRepresentation created = resourceServer.admin().authorization().policies().findByName("single-resource-uma-policy-omitted-type");

        PolicyRepresentation update = new PolicyRepresentation();
        update.setId(created.getId());
        update.setName(created.getName());
        update.setResources(Set.of(resourceA.getId(), resourceB.getId()));

        assertThrows(WebApplicationException.class,
                () -> resourceServer.admin().authorization().policies().policy(created.getId()).update(update));

        PolicyRepresentation stored = resourceServer.admin().authorization().policies().policy(created.getId()).toRepresentation("*");
        assertEquals(1, stored.getResources().size());
    }

    // removing a scope from a resource must only remove the tickets of that resource; tickets for the same
    // scope on resources owned by other users must be left untouched
    @Test
    public void testProtectionApiScopeRemovalKeepsTicketsOfOtherOwnersResources() {
        ResourceRepresentation aliceResource = createSharedResources();

        aliceResource.setScopes(Set.of(new ScopeRepresentation("delete")));
        authzClient.protection("alice", "password").resource().update(aliceResource);

        assertScopeRemovalIsolated(aliceResource);

        aliceResource.setScopes(Set.of());
        authzClient.protection("alice", "password").resource().update(aliceResource);

        assertLastScopeRemovalDeletesPolicy(aliceResource);
    }

    @Test
    public void testAdminApiScopeRemovalKeepsTicketsOfOtherOwnersResources() {
        ResourceRepresentation aliceResource = createSharedResources();

        aliceResource.setScopes(Set.of(new ScopeRepresentation("delete")));
        resourceServer.admin().authorization().resources().resource(aliceResource.getId()).update(aliceResource);

        assertScopeRemovalIsolated(aliceResource);

        aliceResource.setScopes(Set.of());
        resourceServer.admin().authorization().resources().resource(aliceResource.getId()).update(aliceResource);

        assertLastScopeRemovalDeletesPolicy(aliceResource);
    }

    /**
     * Alice owns two resources and marta one, all using the scopes "view" and "delete", and each grants the other
     * access to both scopes of each of their own resources. Alice's first resource also has a pending (not granted)
     * ticket for bob on the "view" scope.
     *
     * @return alice's first resource
     */
    private ResourceRepresentation createSharedResources() {
        ResourceRepresentation aliceResource = createResourceWithScopes("alice", "alice-doc");
        aliceOtherResource = createResourceWithScopes("alice", "alice-other-doc");
        martaResource = createResourceWithScopes("marta", "marta-doc");

        for (String scope : List.of("view", "delete")) {
            grantTicket("alice", aliceResource, scope, "marta");
            grantTicket("alice", aliceOtherResource, scope, "marta");
            grantTicket("marta", martaResource, scope, "alice");
        }
        createTicket("alice", aliceResource, "view", "bob", false);

        // warm the server-side cache of the tickets granted to marta, so the update below has to invalidate it
        assertEquals(Set.of("view", "delete"), grantedScopes("marta", aliceResource));

        return aliceResource;
    }

    private void assertScopeRemovalIsolated(ResourceRepresentation aliceResource) {
        // only the ticket of the removed scope on the updated resource is gone
        // (both the granted ticket of marta and the pending ticket of bob)
        assertEquals(Set.of("delete"), ticketScopes("alice", aliceResource));

        // tickets for the same scope on another resource of the same owner are untouched
        assertEquals(Set.of("view", "delete"), ticketScopes("alice", aliceOtherResource));

        // the backing policy only keeps the remaining grant
        List<UmaPermissionRepresentation> policies = authzClient.protection("alice", "password").policy(aliceResource.getId()).find(null, null, null, null);
        assertEquals(1, policies.size());
        assertEquals(Set.of("delete"), policies.get(0).getScopes());

        // the removed grant must also be gone from the (previously cached) tickets granted to marta
        assertEquals(Set.of("delete"), grantedScopes("marta", aliceResource));

        // tickets for the same scope on another owner's resource are untouched
        assertEquals(Set.of("view", "delete"), ticketScopes("marta", martaResource));

        // and the access they represent still works
        AuthorizationRequest request = new AuthorizationRequest();
        request.addPermission(martaResource.getId(), "view", "delete");
        List<Permission> permissions = authzClient.authorization(authzClient.obtainAccessToken("alice", "password").getToken())
                .getPermissions(request);
        assertEquals(1, permissions.size());
        assertTrue(permissions.get(0).getScopes().containsAll(Set.of("view", "delete")));
    }

    private void assertLastScopeRemovalDeletesPolicy(ResourceRepresentation aliceResource) {
        // the updated resource has neither tickets nor a backing policy left
        assertTrue(ticketScopes("alice", aliceResource).isEmpty());
        assertTrue(grantedScopes("marta", aliceResource).isEmpty());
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

    /**
     * Reads the scopes of the tickets granted to the requester on the resource through the server-side
     * {@code findGranted} lookup, which is cached, in a new server request.
     */
    private Set<String> grantedScopes(String requester, ResourceRepresentation resource) {
        String realmName = realm.getName();
        String resourceId = resource.getId();

        String[] scopes = runOnServer.fetch(session -> grantedScopes(session, realmName, requester, resourceId), String[].class);
        return Set.of(scopes);
    }

    private static String[] grantedScopes(KeycloakSession session, String realmName, String requester, String resourceId) {
        AuthorizationProvider provider = getAuthorizationProvider(session, realmName);
        ResourceServer resourceServer = provider.getStoreFactory().getResourceServerStore().findByClient(getResourceServerClient(session));
        String requesterId = session.users().getUserByUsername(session.getContext().getRealm(), requester).getId();

        return provider.getStoreFactory().getPermissionTicketStore().findGranted(resourceServer, requesterId).stream()
                .filter(ticket -> ticket.getResource().getId().equals(resourceId))
                .map(ticket -> ticket.getScope().getName())
                .toArray(String[]::new);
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

    private ResourceRepresentation createAdminManagedResource(String name) {
        try (Response response = resourceServer.admin().authorization().resources().create(new ResourceRepresentation(name, Set.of()))) {
            return response.readEntity(ResourceRepresentation.class);
        }
    }

    private ResourceRepresentation ownerManagedResource(String name, String... scopes) {
        ResourceRepresentation resource = new ResourceRepresentation(name, scopes);
        resource.setOwnerManagedAccess(true);
        return resource;
    }

    private ResourceRepresentation ownerManagedResource(String name) {
        ResourceRepresentation resource = new ResourceRepresentation(name, Set.of());
        resource.setOwnerManagedAccess(true);
        return resource;
    }

    private void assertPermissionApiRejected(String username, PermissionRequest request) throws IOException {
        RuntimeException exception = assertThrows(RuntimeException.class,
                () -> authzClient.protection(username, "password").permission().create(request));
        HttpResponseException response = assertInstanceOf(HttpResponseException.class, exception.getCause());
        assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatusCode());

        OAuth2ErrorRepresentation error = JsonSerialization.readValue(response.getBytes(), OAuth2ErrorRepresentation.class);
        assertEquals("invalid_scope", error.getError());
        assertEquals("Requires uma_protection scope.", error.getErrorDescription());
    }

    /**
     * Creates a policy of the given type, associated with the given resource, directly through the
     * authorization model rather than through the self-service protection API. This simulates a policy
     * created by an administrator through the Admin API, optionally with no owner set.
     */
    private String createAdminAuthoredPolicy(String resourceId, String type, String owner) {
        String policyId = KeycloakModelUtils.generateId();
        String realmName = realm.getName();

        runOnServer.run(session -> createAdminAuthoredPolicy(session, realmName, resourceId, type, owner, policyId));

        return policyId;
    }

    private static void createAdminAuthoredPolicy(KeycloakSession session, String realmName, String resourceId, String type, String owner, String policyId) {
        AuthorizationProvider provider = getAuthorizationProvider(session, realmName);
        ResourceServer resourceServer = provider.getStoreFactory().getResourceServerStore().findByClient(getResourceServerClient(session));
        ResourceStore resourceStore = provider.getStoreFactory().getResourceStore();

        PolicyRepresentation representation = new PolicyRepresentation();
        representation.setId(policyId);
        representation.setName(policyId);
        representation.setType(type);

        Policy policy = provider.getStoreFactory().getPolicyStore().create(resourceServer, representation);

        if (owner != null) {
            policy.setOwner(session.users().getUserByUsername(session.getContext().getRealm(), owner).getId());
        }

        policy.addResource(resourceStore.findById(resourceServer, resourceId));
    }

    /**
     * Creates a uma-type policy associated with multiple resources directly through the authorization model,
     * simulating a policy an administrator wired up through the full admin API.
     */
    private String createMultiResourceUmaPolicy(List<String> resourceIds, String owner) {
        String policyId = KeycloakModelUtils.generateId();
        String realmName = realm.getName();

        runOnServer.run(session -> createMultiResourceUmaPolicy(session, realmName, resourceIds, owner, policyId));

        return policyId;
    }

    private static void createMultiResourceUmaPolicy(KeycloakSession session, String realmName, List<String> resourceIds, String owner, String policyId) {
        AuthorizationProvider provider = getAuthorizationProvider(session, realmName);
        ResourceServer resourceServer = provider.getStoreFactory().getResourceServerStore().findByClient(getResourceServerClient(session));
        ResourceStore resourceStore = provider.getStoreFactory().getResourceStore();

        PolicyRepresentation representation = new PolicyRepresentation();
        representation.setId(policyId);
        representation.setName(policyId);
        representation.setType("uma");

        Policy policy = provider.getStoreFactory().getPolicyStore().create(resourceServer, representation);
        policy.setOwner(session.users().getUserByUsername(session.getContext().getRealm(), owner).getId());

        for (String resourceId : resourceIds) {
            policy.addResource(resourceStore.findById(resourceServer, resourceId));
        }
    }

    private static void createPolicyWithoutResources(KeycloakSession session, String realmName, String policyId) {
        AuthorizationProvider provider = getAuthorizationProvider(session, realmName);

        Policy policy = provider.getStoreFactory().getPolicyStore().create(
                provider.getStoreFactory().getResourceServerStore().findByClient(getResourceServerClient(session)),
                umaPolicyRepresentation(policyId));
        policy.setOwner(session.users().getUserByUsername(session.getContext().getRealm(), "alice").getId());
    }

    private static AuthorizationProvider getAuthorizationProvider(KeycloakSession session, String realmName) {
        RealmModel realm = session.realms().getRealmByName(realmName);
        session.getContext().setRealm(realm);
        return session.getProvider(AuthorizationProvider.class);
    }

    private static ClientModel getResourceServerClient(KeycloakSession session) {
        return session.getContext().getRealm().getClientByClientId(RESOURCE_SERVER_ID);
    }

    private static UmaPermissionRepresentation umaPolicyRepresentation(String policyId) {
        UmaPermissionRepresentation representation = new UmaPermissionRepresentation();
        representation.setId(policyId);
        representation.setName(policyId);
        return representation;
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
