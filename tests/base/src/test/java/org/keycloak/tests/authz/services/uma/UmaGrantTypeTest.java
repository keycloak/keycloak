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
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.AccessToken.Authorization;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UmaGrantTypeTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectUser(ref = "other-user", config = OtherUserConfig.class)
    ManagedUser otherUser;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-foo")
    ManagedClient rs1;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server-bar")
    ManagedClient rs2;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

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

        Permission.create(rs1)
                .resource("resource")
                .grant();

        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "resource", "unknown-resource")));
        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "unknown-resource", "resource")));
    }

    @Test
    public void testResourceOwnedByAnotherUserDoesNotDependOnPermissionOrder() {
        String idToken = getIdToken();

        Permission.create(rs1)
                .resource("resource")
                .grant();

        ResourceRepresentation otherResource = ResourceRepresentation.create().name("other-user-resource").build();
        otherResource.setOwner(otherUser.getId());
        try (Response response = rs1.admin().authorization().resources().create(otherResource)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "resource", "other-user-resource")));
        assertEquals(List.of("resource"), grantedResources(requestPermissions(idToken, "other-user-resource", "resource")));
    }

    @Test
    public void testInvalidResourceWhenNoRequestedResourceCanBeResolved() {
        String idToken = getIdToken();

        AccessTokenResponse tokenResponse = requestPermissions(idToken, "unknown-resource");
        assertNull(tokenResponse.getAccessToken());
        assertEquals("invalid_resource", tokenResponse.getError());
        assertEquals("Resource with id [unknown-resource] does not exist.", tokenResponse.getErrorDescription());

        tokenResponse = requestPermissions(idToken, "unknown-resource", "another-unknown-resource");
        assertNull(tokenResponse.getAccessToken());
        assertEquals("invalid_resource", tokenResponse.getError());
        assertEquals("Resource with id [unknown-resource] does not exist.", tokenResponse.getErrorDescription());
    }

    @Test
    public void testInvalidScopeDoesNotDependOnPermissionOrder() {
        String idToken = getIdToken();

        Permission.create(rs1)
                .resource("resource")
                .grant();

        for (AccessTokenResponse tokenResponse : List.of(
                requestPermissions(idToken, "unknown-resource", "resource#unknown-scope"),
                requestPermissions(idToken, "resource#unknown-scope", "unknown-resource"))) {
            assertNull(tokenResponse.getAccessToken());
            assertEquals("invalid_scope", tokenResponse.getError());
            assertEquals("One of the given scopes [unknown-scope] is invalid", tokenResponse.getErrorDescription());
        }
    }

    /**
     * A {@code decision} response carries a single boolean, so it can only answer for the resources the client named.
     * A request that names none of them asks for every permission the identity has, and the boolean would say nothing
     * about any particular resource.
     */
    @Test
    public void testDecisionDeniesRequestWithoutRequestedResource() {
        String idToken = getIdToken();

        grantScope("resource", "read");

        // no permission requested at all, which queries every permission the identity has
        assertDenied(decisionRequest(idToken).send());

        // only scopes requested, which queries every resource those scopes resolve to
        assertDenied(decisionRequest(idToken).param("permission", "#read").send());

        // the default response mode keeps answering with the permissions the identity has
        assertEquals(List.of("resource"), grantedResources(permissionRequest(idToken).send()));
        assertEquals(List.of("resource"), grantedResources(permissionRequest(idToken)
                .param("permission", "#read")
                .send()));
    }

    @Test
    public void testDecisionRequiresEveryRequestedResourceToResolve() {
        String idToken = getIdToken();

        Permission.create(rs1)
                .resource("resource")
                .grant();

        assertTrue(isGranted(decisionRequest(idToken).param("permission", "resource").send()));

        // "resource" on its own would be granted, but nothing is known about "unknown-resource"
        AccessTokenResponse tokenResponse = decisionRequest(idToken)
                .param("permission", "resource")
                .param("permission", "unknown-resource")
                .send();
        assertEquals(Status.BAD_REQUEST.getStatusCode(), tokenResponse.getStatusCode());
        assertEquals("invalid_resource", tokenResponse.getError());
        assertEquals("Resource with id [unknown-resource] does not exist.", tokenResponse.getErrorDescription());

        // the default response mode still answers with the permissions that could be resolved
        assertEquals(List.of("resource"), grantedResources(permissionRequest(idToken)
                .param("permission", "resource")
                .param("permission", "unknown-resource")
                .send()));
    }

    @Test
    public void testDecisionRequiresEveryRequestedScopeToResolve() {
        String idToken = getIdToken();

        grantScope("resource", "read");

        assertTrue(isGranted(decisionRequest(idToken).param("permission", "resource#read").send()));

        AccessTokenResponse tokenResponse = decisionRequest(idToken)
                .param("permission", "resource#read,unknown-scope")
                .send();
        assertEquals(Status.BAD_REQUEST.getStatusCode(), tokenResponse.getStatusCode());
        assertEquals("invalid_scope", tokenResponse.getError());

        // the default response mode still ignores an unknown scope as long as one of them is known
        assertEquals(List.of("resource"), grantedResources(permissionRequest(idToken)
                .param("permission", "resource#read,unknown-scope")
                .send()));
    }

    @Test
    public void testDecisionRequiresEveryRequestedScopeToBeGranted() {
        String idToken = getIdToken();

        // the resource has both scopes, only "read" is granted by a permission
        grantScope("resource", "read", "write");

        assertTrue(isGranted(decisionRequest(idToken).param("permission", "resource#read").send()));
        assertDenied(decisionRequest(idToken).param("permission", "resource#read,write").send());

        // the default response mode still answers with the scopes that were granted
        assertEquals(List.of("read"), grantedScopes(permissionRequest(idToken)
                .param("permission", "resource#read,write")
                .send()));
    }

    /**
     * A client asking for permissions on its own behalf authenticates as the resource server, and resources owned by
     * the resource server are only ever looked up by owner. The decision still has to cover every resource the
     * request named.
     */
    @Test
    public void testDecisionCoversRequestFromResourceServerItself() {
        createResource("resource", "/resource");
        grantAccessTo("resource");

        // no claim token, so the server issues a token for the client itself and the identity is the resource server
        assertTrue(isGranted(ownBehalfRequest()
                .param("response_mode", "decision")
                .param("permission", "resource")
                .send()));

        AccessTokenResponse response = ownBehalfRequest()
                .param("response_mode", "decision")
                .param("permission", "resource")
                .param("permission", "unknown-resource")
                .send();

        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_resource", response.getError());
        assertEquals("Resource with id [unknown-resource] does not exist.", response.getErrorDescription());

        // a scope the resource server knows but that is not associated with the requested resource fails the same way
        Authz.create(rs1, new ResourceRepresentation("other-resource", "other-scope"));

        response = ownBehalfRequest()
                .param("response_mode", "decision")
                .param("permission", "resource#other-scope")
                .send();

        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_scope", response.getError());

        // the default response mode keeps answering with the resource that resolved
        assertEquals(List.of("resource"), grantedResources(ownBehalfRequest()
                .param("permission", "resource")
                .param("permission", "unknown-resource")
                .send()));
    }

    /**
     * The permissions limit caps the list in the response, which a decision does not carry. It must not cap resolution
     * either: one uri can match several resources, and leaving any of them out would make the decision say nothing
     * about those.
     */
    @Test
    public void testDecisionIgnoresPermissionsLimitWhenResolvingUri() {
        // resources are searched ordered by name, so a limit of one keeps the granted resource below
        createResourceWithUri("a-granted-resource", "/shared", "read");
        createResourceWithUri("z-denied-resource", "/shared", "read");
        grantAccessTo("a-granted-resource");

        assertDenied(decisionRequest(getIdToken())
                .param("permission", "/shared#read")
                .param("permission_resource_format", "uri")
                .param("response_permissions_limit", "1")
                .send());

        // the default response mode still caps the permissions it returns
        assertEquals(List.of("a-granted-resource"), grantedResources(permissionRequest(getIdToken())
                .param("permission", "/shared#read")
                .param("permission_resource_format", "uri")
                .param("response_permissions_limit", "1")
                .send()));
    }

    /**
     * A resource type resolves to resources whose ids it does not match, so the scopes requested for it have to be
     * required against each resolved resource rather than against the identifier the client used.
     */
    @Test
    public void testDecisionRequiresRequestedScopesForResourceType() {
        createTypedResource("typed-resource", "urn:typed", "read", "write");
        grantScopePermission("read");

        assertTrue(isGranted(decisionRequest(getIdToken())
                .param("permission", "resource-type:urn:typed#read")
                .send()));

        // write is not granted for the resource the type resolved to, so the decision can not be positive
        assertDenied(decisionRequest(getIdToken())
                .param("permission", "resource-type:urn:typed#read,write")
                .send());

        // the default response mode keeps answering with the scopes that were granted
        assertEquals(List.of("read"), grantedScopes(permissionRequest(getIdToken())
                .param("permission", "resource-type:urn:typed#read,write")
                .send()));
    }

    /**
     * One request can name the same resource twice, by name and by id. A decision covers both entries, so the scopes
     * of each have to be evaluated and a fully granted request must not be denied.
     */
    @Test
    public void testDecisionMergesScopesRequestedForTheSameResource() {
        ResourceRepresentation resource = Authz.create(rs1, new ResourceRepresentation("resource", "read", "write"));

        grantAccessTo("resource");

        assertTrue(isGranted(decisionRequest(getIdToken())
                .param("permission", "resource#read")
                .param("permission", resource.getId() + "#write")
                .send()));

        // the default response mode is unchanged: it resolves the resource once, with the scopes of the entry that
        // resolved it first, so it still answers with those. Merging aliases there would change what an rpt carries
        assertEquals(List.of("read"), grantedScopes(permissionRequest(getIdToken())
                .param("permission", "resource#read")
                .param("permission", resource.getId() + "#write")
                .send()));
    }

    /**
     * A type selector matches several resources and a decision covers all of them. A resource that does not carry one
     * of the requested scopes could never have it granted, so the request fails instead of leaving that resource out
     * of a decision that reads as covering the whole request.
     */
    @Test
    public void testDecisionRejectsScopeMissingFromOneMatchedResource() {
        createTypedResource("typed-with-read", "urn:typed-partial", "read", "write");
        createTypedResource("typed-without-read", "urn:typed-partial", "write");
        grantScopePermission("read", "write");

        AccessTokenResponse response = decisionRequest(getIdToken())
                .param("permission", "resource-type:urn:typed-partial#read")
                .send();

        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_scope", response.getError());

        // the default response mode keeps answering with the resource that carries the scope
        assertEquals(List.of("typed-with-read"), grantedResources(permissionRequest(getIdToken())
                .param("permission", "resource-type:urn:typed-partial#read")
                .send()));
    }

    /**
     * A name can belong to several resources: one the owner shared with the requester and one the resource server
     * owns. A decision covers both, so a resource that does not carry the requested scope fails the request instead of
     * being dropped while the shared one carries the decision on its own.
     */
    @Test
    public void testDecisionCoversEveryResourceSharingAName() {
        shareWithUser("other-user", "shared-by-name", Set.of("read"), "read", "write");
        createOwnedResource("shared-by-name", null, false, "write");

        AccessTokenResponse response = decisionRequest(getIdToken())
                .param("permission", "shared-by-name#read")
                .send();

        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_scope", response.getError());
    }

    /**
     * A scope the resource carries but the owner did not share is not a malformed request, so it has to be an
     * authorization denial rather than {@code invalid_scope}: the scope resolves, it simply was not granted.
     */
    @Test
    public void testDecisionDeniesScopeTheOwnerDidNotShare() {
        shareWithUser("other-user", "shared-partly", Set.of("read"), "read", "write");
        // a second resource of the same name, owned by the resource server and carrying only one of the scopes
        createOwnedResource("shared-partly", null, false, "write");

        assertDenied(decisionRequest(getIdToken())
                .param("permission", "shared-partly#write")
                .send());
    }

    /**
     * Naming an owner-shared resource by name and by id in one request stays granted when the owner shared every
     * scope asked for, whichever order the entries arrive in. The name resolves through the owner's grant and the id
     * through the resource itself, so the scopes of both entries have to end up in one evaluation.
     */
    @Test
    public void testDecisionMergesScopesForOwnerSharedResource() {
        ResourceRepresentation shared = shareWithUser("other-user", "shared-fully", Set.of("read", "write"), "read", "write");

        assertTrue(isGranted(decisionRequest(getIdToken())
                .param("permission", "shared-fully#read")
                .param("permission", shared.getId() + "#write")
                .send()));

        assertTrue(isGranted(decisionRequest(getIdToken())
                .param("permission", shared.getId() + "#write")
                .param("permission", "shared-fully#read")
                .send()));
    }

    /**
     * Creates a resource with the given scopes and a scope permission granting the first of them.
     */
    private void grantScope(String resourceName, String... scopes) {
        Authz.create(rs1, new ResourceRepresentation(resourceName, scopes));

        PolicyRepresentation alwaysGrant = Authz.createAlwaysGrantPolicy(rs1);
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();

        permission.setName(KeycloakModelUtils.generateId());
        permission.addScope(scopes[0]);
        permission.addPolicy(alwaysGrant.getId());

        try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    /**
     * A permission request the client makes on its own behalf: without a claim token the server issues a token for the
     * client itself, so the identity evaluated is the resource server.
     */
    private PermissionGrantRequest ownBehalfRequest() {
        return oauth.client(rs1.getClientId(), rs1.getSecret()).permissionGrantRequest();
    }

    /**
     * Creates a resource, optionally owned by a user with user-managed access. Unlike {@link Authz#create}, this does
     * not look the resource up by name afterwards, so several resources may share one name.
     */
    private ResourceRepresentation createOwnedResource(String name, String ownerId, boolean ownerManagedAccess, String... scopes) {
        ResourceRepresentation resource = new ResourceRepresentation(name, scopes);

        if (ownerId != null) {
            resource.setOwner(ownerId);
            resource.setOwnerManagedAccess(ownerManagedAccess);
        }

        try (Response response = rs1.admin().authorization().resources().create(resource)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            return response.readEntity(ResourceRepresentation.class);
        }
    }

    /**
     * Creates a resource owned by the given user and has the resource server grant the requesting user the given
     * scopes of it, the way a resource owner sharing a resource does.
     */
    private ResourceRepresentation shareWithUser(String ownerUsername, String name, Set<String> sharedScopes, String... scopes) {
        String ownerId = managedRealm.admin().users().search(ownerUsername).get(0).getId();
        ResourceRepresentation resource = createOwnedResource(name, ownerId, true, scopes);
        AuthzClient authzClient = AuthzClient.create(new Configuration(keycloakUrls.getBase(), managedRealm.getName(),
                rs1.getClientId(), Map.of("secret", rs1.getSecret()), httpClient));

        for (String scope : sharedScopes) {
            PermissionTicketRepresentation ticket = new PermissionTicketRepresentation();

            ticket.setResource(resource.getId());
            ticket.setScopeName(scope);
            ticket.setRequesterName(user.getUsername());
            ticket.setGranted(true);

            authzClient.protection().permission().create(ticket);
        }

        return resource;
    }

    private void createTypedResource(String name, String type, String... scopes) {
        ResourceRepresentation resource = new ResourceRepresentation(name, scopes);

        resource.setType(type);
        Authz.create(rs1, resource);
    }

    private void createResourceWithUri(String name, String uri, String... scopes) {
        ResourceRepresentation resource = new ResourceRepresentation(name, scopes);

        resource.setUris(Set.of(uri));
        Authz.create(rs1, resource);
    }

    /**
     * Creates a scope permission granting the given scopes wherever they appear, without binding it to a resource.
     */
    private void grantScopePermission(String... scopes) {
        PolicyRepresentation alwaysGrant = Authz.createAlwaysGrantPolicy(rs1);
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();

        permission.setName(KeycloakModelUtils.generateId());
        permission.addPolicy(alwaysGrant.getId());

        for (String scope : scopes) {
            permission.addScope(scope);
        }

        try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    private PermissionGrantRequest permissionRequest(String idToken) {
        return oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest()
                .claimToken(idToken);
    }

    private PermissionGrantRequest decisionRequest(String idToken) {
        return permissionRequest(idToken).param("response_mode", "decision");
    }

    private boolean isGranted(AccessTokenResponse tokenResponse) {
        assertNull(tokenResponse.getError(), tokenResponse.getErrorDescription());
        return Boolean.TRUE.equals(tokenResponse.getOtherClaims().get("result"));
    }

    private void assertDenied(AccessTokenResponse tokenResponse) {
        assertEquals(Status.FORBIDDEN.getStatusCode(), tokenResponse.getStatusCode());
        assertEquals("access_denied", tokenResponse.getError());
        assertEquals("not_authorized", tokenResponse.getErrorDescription());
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
        return grantedPermissions(tokenResponse).stream()
                .map(org.keycloak.representations.idm.authorization.Permission::getResourceName).toList();
    }

    private List<String> grantedScopes(AccessTokenResponse tokenResponse) {
        return grantedPermissions(tokenResponse).stream()
                .flatMap(p -> p.getScopes().stream()).sorted().toList();
    }

    private List<org.keycloak.representations.idm.authorization.Permission> grantedPermissions(AccessTokenResponse tokenResponse) {
        assertNull(tokenResponse.getError(), tokenResponse.getErrorDescription());
        assertNotNull(tokenResponse.getAccessToken());
        AccessToken rpt = oauth.parseToken(tokenResponse.getAccessToken(), AccessToken.class);
        return List.copyOf(rpt.getAuthorization().getPermissions());
    }

    public static class OtherUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("other-user").password("password").email("other@localhost").name("Other", "User");
        }
    }
}
