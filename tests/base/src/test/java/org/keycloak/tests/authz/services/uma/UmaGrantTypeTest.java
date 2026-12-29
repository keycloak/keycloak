package org.keycloak.tests.authz.services.uma;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.authorization.client.AuthzClient;
import org.keycloak.authorization.client.Configuration;
import org.keycloak.authorization.client.util.HttpResponseException;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.AccessToken.Authorization;
import org.keycloak.representations.idm.authorization.AuthorizationRequest;
import org.keycloak.representations.idm.authorization.PermissionRequest;
import org.keycloak.representations.idm.authorization.PermissionTicketRepresentation;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.ResourcePermissionRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.authz.services.Authz;
import org.keycloak.tests.authz.services.Permission;
import org.keycloak.tests.authz.services.config.DefaultAuthzServicesServerConfig;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;
import org.keycloak.tests.common.BasicUserConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.PermissionGrantRequest;

import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UmaGrantTypeTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectUser(config = ResourceOwnerUserConfig.class, ref = "resource-owner")
    ManagedUser resourceOwner;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-foo")
    ManagedClient rs1;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-bar")
    ManagedClient rs2;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "requesting-client")
    ManagedClient requestingClient;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @Test
    public void testOnlyAssociatedOrInheritedScopesCreatePermissionTickets() {
        ResourceRepresentation targetResource = new ResourceRepresentation();
        targetResource.setName("owner-document");
        targetResource.setOwner(resourceOwner.getId());
        targetResource.setOwnerManagedAccess(true);
        targetResource.setType("document");
        targetResource.addScope("read");
        ResourceRepresentation target = Authz.create(rs1, targetResource);

        ResourceRepresentation scopeCatalog = new ResourceRepresentation();
        scopeCatalog.setName("scope-catalog");
        scopeCatalog.setType("document");
        scopeCatalog.addScope("share");
        Authz.create(rs1, scopeCatalog);

        ResourceRepresentation unrelatedScope = new ResourceRepresentation();
        unrelatedScope.setName("unrelated-scope-catalog");
        unrelatedScope.addScope("write");
        Authz.create(rs1, unrelatedScope);

        String ticket = authzClient(rs1).protection().permission()
                .create(new PermissionRequest(target.getId(), "read"))
                .getTicket();

        String requesterToken = oauth.client(requestingClient.getClientId(), requestingClient.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword())
                .getAccessToken();
        assertNotNull(requesterToken);

        AuthorizationRequest authorizationRequest = new AuthorizationRequest(ticket);
        authorizationRequest.setScope("share write");
        authorizationRequest.setSubmitRequest(true);

        RuntimeException exception = assertThrows(RuntimeException.class,
                () -> authzClient(requestingClient).authorization(requesterToken).authorize(authorizationRequest));
        HttpResponseException error = assertInstanceOf(HttpResponseException.class, exception.getCause());
        assertEquals(403, error.getStatusCode());

        var permissionTickets = authzClient(rs1).protection().permission();
        assertTrue(permissionTickets.find(target.getId(), "write", null, user.getId(), false, true, null, null).isEmpty(),
                "an unassociated scope must not create a pending permission ticket");
        assertEquals(1, permissionTickets.find(target.getId(), "share", null, user.getId(), false, true, null, null).size(),
                "a scope inherited from the resource type should create a pending permission ticket");
        assertEquals(1, permissionTickets.find(target.getId(), "read", null, user.getId(), false, true, null, null).size(),
                "a scope associated directly with the resource should create a pending permission ticket");
    }

    /**
     * A resource whose URI uses an extension-suffix wildcard must not capture a request for an unrelated path that
     * merely shares the file extension. The matcher used to compare only the part of the pattern from '*' onward,
     * so "/public/*.json" answered for "/admin/secret.json" and the request was evaluated against the public
     * resource's policies instead of the ones guarding /admin.
     */
    @Test
    public void suffixWildcardResourceDoesNotCaptureUnrelatedUri() {
        createResource("public-json", "/public/*.json");
        createResource("admin-all", "/admin/*");
        grantAccessTo("public-json", "admin-all");

        assertResolvesToResource("admin-all", "public-json", "/admin/secret.json");
        assertResolvesToResource("public-json", "admin-all", "/public/report.json");
    }

    /**
     * Enforcing the prefix is not enough on its own: here the suffix pattern's prefix genuinely matches, it is just
     * an ancestor of the resource that actually guards the path. A suffix resource used to outrank a trailing
     * wildcard one structurally, so the broader resource still answered for the narrower one's path.
     */
    @Test
    public void narrowerResourceWinsOverBroaderSuffixWildcardResource() {
        createResource("public-json", "/public/*.json");
        createResource("public-private", "/public/private/*");
        grantAccessTo("public-json", "public-private");

        assertResolvesToResource("public-private", "public-json", "/public/private/secret.json");
    }

    @Test
    public void templatedSuffixWildcardResourceDoesNotCaptureUnrelatedUri() {
        createResource("user-json", "/users/{id}/*.json");
        createResource("api-admin", "/api/admin/*");
        grantAccessTo("user-json", "api-admin");

        assertResolvesToResource("api-admin", "user-json", "/api/admin/secret.json");
    }

    /**
     * The prefix is compared against the normalized URI, so a mutated path cannot be steered onto an unrelated
     * suffix-wildcard resource.
     */
    @Test
    public void mutatedUriCannotBeSteeredOntoSuffixWildcardResource() {
        createResource("public-json", "/public/*.json");
        createResource("admin-all", "/admin/*");
        grantAccessTo("public-json", "admin-all");

        assertResolvesToResource("admin-all", "public-json", "/public/../admin/secret.json");
        assertResolvesToResource("admin-all", "public-json", "/admin;x=1/secret.json");
        assertResolvesToResource("admin-all", "public-json", "/admin//secret.json");
    }

    private void createResource(String name, String uri) {
        ResourceRepresentation resource = new ResourceRepresentation();

        resource.setName(name);
        resource.setUris(Set.of(uri));

        Authz.create(rs1, resource);
    }

    private void grantAccessTo(String... resourceNames) {
        PolicyRepresentation alwaysGrant = Authz.createAlwaysGrantPolicy(rs1);

        Authz.create(rs1, ResourcePermissionRepresentation.create()
                .name(KeycloakModelUtils.generateId())
                .resources(Set.of(resourceNames))
                .policies(Set.of(alwaysGrant.getId()))
                .build());
    }

    /**
     * Asks for a permission by URI and asserts which resource the server resolved it to. Every resource here is
     * granted by the same always-grant policy, so the assertion is purely about resource identity: a decision-only
     * check could not tell a correct deny from the request failing to resolve at all.
     */
    private void assertResolvesToResource(String expectedResource, String unexpectedResource, String uri) {
        String accessToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword())
                .getAccessToken();
        assertNotNull(accessToken);

        AccessTokenResponse response = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest()
                .bearerToken(accessToken)
                .param("permission", uri)
                .param("permission_resource_format", "uri")
                .param("permission_resource_matching_uri", "true")
                .send();

        assertNotNull(response.getAccessToken(),
                "expected an RPT for [" + uri + "] but got error [" + response.getError() + "]");

        Authorization authorization = oauth.parseToken(response.getAccessToken(), AccessToken.class).getAuthorization();
        assertNotNull(authorization, "RPT for [" + uri + "] carries no authorization claim");

        Set<String> resources = authorization.getPermissions().stream()
                .map(org.keycloak.representations.idm.authorization.Permission::getResourceName)
                .collect(Collectors.toSet());

        assertTrue(resources.contains(expectedResource),
                "[" + uri + "] should have resolved to [" + expectedResource + "] but resolved to " + resources);
        assertFalse(resources.contains(unexpectedResource),
                "[" + uri + "] must not resolve to [" + unexpectedResource + "], resolved to " + resources);
    }

    private AuthzClient authzClient(ManagedClient client) {
        return AuthzClient.create(new Configuration(keycloakUrls.getBase(), managedRealm.getName(), client.getClientId(),
                Map.of("secret", client.getSecret()), httpClient));
    }

    public static class ResourceOwnerUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("resource-owner")
                    .password("password")
                    .email("resource-owner@localhost")
                    .name("Resource", "Owner");
        }
    }

    @Test
    public void testIdTokenClaimIssuedDifferentClient() {
        AccessTokenResponse tokenResponse = oauth.client(rs1.getClientId(), rs1.getSecret()).doPasswordGrantRequest(user.getUsername(), user.getPassword());
        String idToken = tokenResponse.getIdToken();
        assertNotNull(idToken);

        Permission.create(rs2)
                .resource("resource")
                .grant();

        tokenResponse = oauth.client(rs2.getClientId(), rs2.getSecret())
                .permissionGrantRequest()
                .claimToken(idToken)
                .send();
        String accessToken = tokenResponse.getAccessToken();
        assertNull(accessToken);
        assertEquals("invalid_claim_token", tokenResponse.getError());
        assertEquals("Token issued to a different client", tokenResponse.getErrorDescription());
    }

    @Test
    public void testExpiredIdTokenClaim() {
        AccessTokenResponse tokenResponse = oauth.client(rs1.getClientId(), rs1.getSecret()).doPasswordGrantRequest(user.getUsername(), user.getPassword());
        String idToken = tokenResponse.getIdToken();
        assertNotNull(idToken);

        Permission.create(rs1)
                .resource("resource")
                .grant();

        timeOffSet.set(Duration.ofDays(1));
        tokenResponse = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest()
                .claimToken(idToken)
                .send();
        String accessToken = tokenResponse.getAccessToken();
        assertNull(accessToken);
        assertEquals("invalid_claim_token", tokenResponse.getError());
        assertEquals("Expired token", tokenResponse.getErrorDescription());
    }

    @Test
    public void testUnknownResourceDoesNotDependOnPermissionOrder() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("resource").grant();

        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "resource", "unknown-resource")));
        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "unknown-resource", "resource")));

        String accessToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword()).getAccessToken();
        assertNotNull(accessToken);

        for (List<String> resourceNames : List.of(List.of("resource", "unknown-resource"), List.of("unknown-resource", "resource"))) {
            AuthorizationRequest request = new AuthorizationRequest();
            resourceNames.forEach(request::addPermission);
            List<org.keycloak.representations.idm.authorization.Permission> permissions =
                    authzClient(rs1).authorization(accessToken).getPermissions(request);
            assertEquals(List.of("resource"), permissions.stream().map(p -> p.getResourceName()).toList());
        }
    }

    @Test
    public void testResourceOwnedByAnotherUserDoesNotDependOnPermissionOrder() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("resource").grant();

        ResourceRepresentation otherResource = ResourceRepresentation.create().name("other-user-resource").build();
        otherResource.setOwner(resourceOwner.getId());
        try (Response response = rs1.admin().authorization().resources().create(otherResource)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "resource", "other-user-resource")));
        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "other-user-resource", "resource")));
    }

    @Test
    public void testInvalidResourceWhenNoRequestedResourceCanBeResolved() {
        String idToken = getIdToken();

        for (String[] resources : List.of(new String[] { "unknown-resource" }, new String[] { "unknown-resource", "another-unknown-resource" })) {
            AccessTokenResponse response = requestPermissions(idToken, resources);
            assertNull(response.getAccessToken());
            assertEquals("invalid_resource", response.getError());
            assertEquals("Resource with id [unknown-resource] does not exist.", response.getErrorDescription());
        }

        AccessTokenResponse serviceAccountResponse = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().param("permission", "unknown-resource").send();
        assertNull(serviceAccountResponse.getAccessToken());
        assertEquals("invalid_resource", serviceAccountResponse.getError());
    }

    @Test
    public void testInvalidScopeDoesNotDependOnPermissionOrder() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("resource").grant();

        for (AccessTokenResponse response : List.of(
                requestPermissions(idToken, "unknown-resource", "resource#unknown-scope"),
                requestPermissions(idToken, "resource#unknown-scope", "unknown-resource"))) {
            assertNull(response.getAccessToken());
            assertEquals("invalid_scope", response.getError());
            assertEquals("One of the given scopes [unknown-scope] is invalid", response.getErrorDescription());
        }
    }

    @Test
    public void testScopeRequestDoesNotExtendScopesGrantedByOwner() {
        ResourceRepresentation document = createOwnerDocument("owner-document");
        grantByOwner(document, "view");

        assertEquals(Set.of("view"), grantedScopes(document, null, "owner-document#view", "#delete"));
        assertEquals(Set.of("view"), grantedScopes(document, null, "owner-document#view", "#edit", "#delete"));
    }

    @Test
    public void testScopeRequestsDoNotExtendScopesGrantedByOwnerInAnyOrder() {
        ResourceRepresentation document = createOwnerDocument("owner-document");
        grantByOwner(document, "view");
        grantByOwner(document, "edit");

        // the granted scopes are kept regardless of the order
        assertEquals(Set.of("view"), grantedScopes(document, null, "#view", "#delete"));
        assertEquals(Set.of("view"), grantedScopes(document, null, "#delete", "#view"));
        assertEquals(Set.of("view", "edit"), grantedScopes(document, null, "#delete", "#view", "#edit"));
        assertEquals(Set.of("edit"), grantedScopes(document, null, "#delete,edit", "owner-document#view"));

        // scopes requested for a resource are ignored if a previous scope request already included the resource, so that
        // only the scope that is not granted is evaluated
        assertNull(requestRpt(null, "#delete", "owner-document#view"));
    }

    @Test
    public void testScopeRequestIncludesOtherScopesGrantedByOwner() {
        ResourceRepresentation document = createOwnerDocument("owner-document");
        grantByOwner(document, "view");
        grantByOwner(document, "edit");

        assertEquals(Set.of("view", "edit"), grantedScopes(document, null, "owner-document#view", "#edit"));
        assertEquals(Set.of("view", "edit"), grantedScopes(document, null, "owner-document#view", "#edit", "#delete"));
    }

    @Test
    public void testScopeRequestIncludesScopesGrantedByPolicy() {
        ResourceRepresentation document = createOwnerDocument("owner-document");
        grantByOwner(document, "view");

        ScopePermissionRepresentation editPermission = new ScopePermissionRepresentation();
        editPermission.setName("edit-permission");
        editPermission.addResource(document.getId());
        editPermission.addScope("edit");
        editPermission.addPolicy(Authz.createAlwaysGrantPolicy(rs1).getId());
        try (Response response = rs1.admin().authorization().permissions().scope().create(editPermission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        assertEquals(Set.of("view", "edit"), grantedScopes(document, null, "owner-document#view", "#edit", "#delete"));
    }

    @Test
    public void testPreviousRptDoesNotExtendScopesGrantedByOwner() {
        // when a previous RPT is sent, the requested permission itself needs to be granted. For that, create a resource
        // with the same name that is owned by the resource server
        ResourceRepresentation serverDocument = new ResourceRepresentation("document", "view");
        try (Response response = rs1.admin().authorization().resources().create(serverDocument)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        Authz.create(rs1, ResourcePermissionRepresentation.create()
                .name("document-permission")
                .resources(Set.of("document"))
                .policies(Set.of(Authz.createAlwaysGrantPolicy(rs1).getId()))
                .build());
        ResourceRepresentation document = createOwnerDocument("document");
        grantByOwner(document, "view");
        PermissionTicketRepresentation deleteTicket = grantByOwner(document, "delete");

        String rpt = requestRpt(null, "document");
        assertEquals(Set.of("view", "delete"), scopesOf(document, rpt));

        authzClient(rs1).protection(resourceOwner.getUsername(), resourceOwner.getPassword()).permission().delete(deleteTicket.getId());

        assertEquals(Set.of("view"), grantedScopes(document, rpt, "document#view"));
    }

    private ResourceRepresentation createOwnerDocument(String name) {
        ResourceRepresentation document = new ResourceRepresentation(name, "view", "edit", "delete");
        document.setOwner(resourceOwner.getId());
        document.setOwnerManagedAccess(true);

        try (Response response = rs1.admin().authorization().resources().create(document)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            document.setId(response.readEntity(ResourceRepresentation.class).getId());
        }

        resourceOwner.admin().roles().clientLevel(rs1.getId())
                .add(List.of(rs1.admin().roles().get("uma_protection").toRepresentation()));

        return document;
    }

    private PermissionTicketRepresentation grantByOwner(ResourceRepresentation resource, String scope) {
        PermissionTicketRepresentation ticket = new PermissionTicketRepresentation();
        ticket.setResource(resource.getId());
        ticket.setScopeName(scope);
        ticket.setRequesterName(user.getUsername());
        ticket.setGranted(true);
        return authzClient(rs1).protection(resourceOwner.getUsername(), resourceOwner.getPassword()).permission().create(ticket);
    }

    /**
     * Returns the scopes the user obtains for the given resource, or an empty set if the request is denied.
     */
    private Set<String> grantedScopes(ResourceRepresentation resource, String previousRpt, String... permissions) {
        String rpt = requestRpt(previousRpt, permissions);
        return rpt == null ? Set.of() : scopesOf(resource, rpt);
    }

    private String requestRpt(String previousRpt, String... permissions) {
        String accessToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword())
                .getAccessToken();
        PermissionGrantRequest request = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest()
                .bearerToken(accessToken);
        for (String permission : permissions) {
            request.param("permission", permission);
        }
        if (previousRpt != null) {
            request.param("rpt", previousRpt);
        }
        AccessTokenResponse response = request.send();
        if (response.getAccessToken() == null) {
            assertEquals("access_denied", response.getError(), response.getErrorDescription());
        }
        return response.getAccessToken();
    }

    private Set<String> scopesOf(ResourceRepresentation resource, String rpt) {
        return oauth.parseToken(rpt, AccessToken.class).getAuthorization().getPermissions().stream()
                .filter(permission -> resource.getId().equals(permission.getResourceId()))
                .flatMap(permission -> permission.getScopes().stream())
                .collect(Collectors.toSet());
    }

    private String getIdToken() {
        String idToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword())
                .getIdToken();
        assertNotNull(idToken);
        return idToken;
    }

    private AccessTokenResponse requestPermissions(String idToken, String... resources) {
        PermissionGrantRequest request = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest()
                .claimToken(idToken);
        for (String resource : resources) {
            request.param("permission", resource);
        }
        return request.send();
    }

    private List<String> grantedResources(AccessTokenResponse tokenResponse) {
        assertNull(tokenResponse.getError(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getAccessToken());
        AccessToken rpt = oauth.parseToken(tokenResponse.getAccessToken(), AccessToken.class);
        return rpt.getAuthorization().getPermissions().stream().map(p -> p.getResourceName()).toList();
    }
}
