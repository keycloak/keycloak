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
    public void testInvalidPermissionFormat() {
        String idToken = getIdToken();

        for (String permission : List.of("resource#read#write", "resource##read", "resource#read,", "resource#")) {
            AccessTokenResponse response = requestPermissions(idToken, permission);
            assertInvalidRequest(response);
        }
    }

    @Test
    public void testDuplicatePermissionGrantParametersAreRejected() {
        String idToken = getIdToken();
        String resource = Authz.create(rs1, ResourceRepresentation.create().name("document").build()).getId();

        AccessTokenResponse response = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("permission", resource).param("scope", "read").param("scope", "write").send();

        assertInvalidRequest(response);
    }

    @Test
    public void testDecisionRequiresEveryRequestedResource() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("allowed").grant();
        Permission.create(rs1).resource("also-allowed").grant();
        Authz.create(rs1, ResourceRepresentation.create().name("denied").build());
        String allowed = resourceId("allowed");
        String alsoAllowed = resourceId("also-allowed");
        String denied = resourceId("denied");

        assertDecisionGranted(decisionRequest(idToken, null, allowed));
        assertDecisionGranted(decisionRequest(idToken, null, allowed, alsoAllowed));
        assertDecisionDenied(decisionRequest(idToken, null));
        assertDecisionDenied(decisionRequest(idToken, null, allowed, "unknown"));
        assertDecisionDenied(decisionRequest(idToken, null, "unknown", allowed));
        assertDecisionDenied(decisionRequest(idToken, null, allowed, denied));
        assertDecisionDenied(decisionRequest(idToken, null, denied, allowed));
        AccessTokenResponse limited = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "1")
                .param("permission", allowed).param("permission", alsoAllowed).send();
        assertDecisionGranted(limited);
        AccessTokenResponse limitedWithDenied = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "1")
                .param("permission", allowed).param("permission", denied).send();
        assertDecisionDenied(limitedWithDenied);
        AccessTokenResponse withinLimit = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "1").param("permission", allowed).send();
        assertDecisionGranted(withinLimit);

        AccessTokenResponse zeroLimit = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "0").param("permission", allowed).send();
        assertDecisionGranted(zeroLimit);
        AccessTokenResponse invalidLimit = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "not-an-integer").param("permission", allowed).send();
        assertDecisionGranted(invalidLimit);
        AccessTokenResponse overflowingLimit = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                .param("response_permissions_limit", "999999999999999999999").param("permission", allowed).send();
        assertDecisionGranted(overflowingLimit);

        AccessTokenResponse limitedRpt = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_permissions_limit", "1")
                .param("permission", "allowed").param("permission", "also-allowed").send();
        assertEquals(1, grantedResources(limitedRpt).size());

        assertInvalidResource(decisionRequest(idToken, null, "allowed"));
        assertInvalidResource(decisionRequest(idToken, null, "unknown"));
        assertDecisionDenied(decisionRequest(idToken, null, allowed, "allowed"));
    }

    @Test
    public void testDecisionRequiresEveryRequestedScope() {
        String idToken = getIdToken();
        ResourceRepresentation resource = new ResourceRepresentation();
        resource.setName("document");
        resource.addScope("read");
        resource.addScope("write");
        resource = Authz.create(rs1, resource);

        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName("read-document");
        permission.addResource("document");
        permission.addScope("read");
        permission.addPolicy(Authz.createAlwaysGrantPolicy(rs1).getId());
        try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        String document = resource.getId();
        assertDecisionGranted(decisionRequest(idToken, null, document + "#read"));
        assertDecisionDenied(decisionRequest(idToken, null, document));
        assertDecisionDenied(decisionRequest(idToken, null, document, document + "#read"));
        assertDecisionDenied(decisionRequest(idToken, null, document + "#read", document));
        assertInvalidRequest(decisionRequest(idToken, null, document + "#read", "#read"));
        assertInvalidRequest(decisionRequest(idToken, null, "#read", document + "#read"));
        assertDecisionDenied(decisionRequest(idToken, null, "#read"));
        assertDecisionDenied(decisionRequest(idToken, null, resource.getId() + "#write"));
        assertDecisionDenied(decisionRequest(idToken, null, document + "#read", document + "#write"));
        assertDecisionDenied(decisionRequest(idToken, null, document + "#read,write"));
        assertDecisionDenied(decisionRequest(idToken, null, document + "#read,unknown"));

        String rpt = requestPermissions(idToken, "document#read").getAccessToken();
        assertNotNull(rpt);
        assertInvalidRequest(decisionRequest(idToken, rpt, document + "#read"));
        assertInvalidRequest(decisionRequest(idToken, "invalid-rpt", document + "#read"));

        permission.setName("write-document");
        permission.setScopes(Set.of("write"));
        try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        assertDecisionGranted(decisionRequest(idToken, null, document));
    }

    @Test
    public void testResourceOnlyDecisionRequiresInheritedScopes() {
        String idToken = getIdToken();
        ResourceRepresentation scopeCatalog = new ResourceRepresentation();
        scopeCatalog.setName("scope-catalog");
        scopeCatalog.setType("document");
        scopeCatalog.addScope("share");
        Authz.create(rs1, scopeCatalog);

        ResourceRepresentation resource = new ResourceRepresentation();
        resource.setName("owner-document");
        resource.setOwner(user.getId());
        resource.setType("document");
        resource.addScope("read");
        resource = Authz.create(rs1, resource);

        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName("read-owner-document");
        permission.addResource(resource.getId());
        permission.addScope("read");
        permission.addPolicy(Authz.createAlwaysGrantPolicy(rs1).getId());
        try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }

        assertDecisionGranted(decisionRequest(idToken, null, resource.getId() + "#read"));
        assertDecisionDenied(decisionRequest(idToken, null, resource.getId()));
    }

    @Test
    public void testDecisionRejectsRpt() {
        String idToken = getIdToken();
        ResourceRepresentation resource = new ResourceRepresentation();
        resource.setName("document");
        resource.addScope("read", "write");
        resource = Authz.create(rs1, resource);

        Authz.create(rs1, ResourcePermissionRepresentation.create()
                .name("document-permission")
                .resources(Set.of("document"))
                .policies(Set.of(Authz.createAlwaysGrantPolicy(rs1).getId()))
                .build());

        String rpt = requestPermissions(idToken, resource.getId() + "#read,write").getAccessToken();
        assertNotNull(rpt);
        assertInvalidRequest(decisionRequest(idToken, rpt, resource.getId() + "#read,write"));
    }

    @Test
    public void testDecisionDoesNotCombineScopesAcrossResources() {
        String idToken = getIdToken();
        for (String name : List.of("first-document", "second-document")) {
            ResourceRepresentation resource = new ResourceRepresentation();
            resource.setName(name);
            resource.addScope("read");
            resource.addScope("write");
            Authz.create(rs1, resource);
        }

        String policyId = Authz.createAlwaysGrantPolicy(rs1).getId();
        for (Map.Entry<String, String> entry : Map.of("first-document", "read", "second-document", "write").entrySet()) {
            ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
            permission.setName(entry.getKey() + "-scope");
            permission.addResource(entry.getKey());
            permission.addScope(entry.getValue());
            permission.addPolicy(policyId);
            try (Response response = rs1.admin().authorization().permissions().scope().create(permission)) {
                assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            }
        }

        String first = resourceId("first-document");
        String second = resourceId("second-document");
        assertDecisionGranted(decisionRequest(idToken, null, first + "#read"));
        assertDecisionGranted(decisionRequest(idToken, null, second + "#write"));
        assertDecisionDenied(decisionRequest(idToken, null, first + "#read,write", second + "#read,write"));
    }

    @Test
    public void testDecisionRequiresScopesOnEachSameNamedResource() {
        String idToken = getIdToken();

        for (String name : List.of("owner-granted", "server-granted")) {
            ResourceRepresentation ownerResource = new ResourceRepresentation();
            ownerResource.setName(name);
            ownerResource.setOwner(user.getId());
            if (name.equals("owner-granted")) {
                ownerResource.addScope("read");
            }
            ownerResource = Authz.create(rs1, ownerResource);

            ResourceRepresentation serverResource = new ResourceRepresentation();
            serverResource.setName(name);
            if (name.equals("server-granted")) {
                serverResource.addScope("read");
            }
            try (Response response = rs1.admin().authorization().resources().create(serverResource)) {
                assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
            }

            String ownerResourceId = ownerResource.getId();
            String serverResourceId = rs1.admin().authorization().resources().findByName(name).stream()
                    .map(ResourceRepresentation::getId).filter(id -> !id.equals(ownerResourceId)).findFirst().orElseThrow();
            grantAccessTo(ownerResourceId, serverResourceId);
            assertDecisionGranted(decisionRequest(idToken, null,
                    (name.equals("owner-granted") ? ownerResourceId : serverResourceId) + "#read"));
            assertInvalidResource(decisionRequest(idToken, null, name + "#read"));
            assertDecisionDenied(decisionRequest(idToken, null,
                    name.equals("owner-granted") ? serverResourceId : ownerResourceId, name + "#read"));
        }
    }

    @Test
    public void testDecisionIgnoresPermissionLimitForScopedResources() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("allowed").grant();

        ResourceRepresentation document = new ResourceRepresentation();
        document.setName("document");
        document.addScope("read");
        document.addScope("write");
        Authz.create(rs1, document);
        grantAccessTo("document");

        String allowed = resourceId("allowed");
        String scoped = resourceId("document") + "#read,write";
        for (List<String> permissions : List.of(List.of(allowed, scoped), List.of(scoped, allowed))) {
            AccessTokenResponse response = oauth.client(rs1.getClientId(), rs1.getSecret())
                    .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                    .param("response_permissions_limit", "1")
                    .param("permission", permissions.get(0)).param("permission", permissions.get(1)).send();
            assertDecisionGranted(response);
        }
    }

    @Test
    public void testDecisionRejectsPermissionTicket() {
        String idToken = getIdToken();
        Permission.create(rs1).resource("allowed").grant();
        String allowed = resourceId("allowed");
        String ticket = authzClient(rs1).protection().permission()
                .create(new PermissionRequest(allowed)).getTicket();

        AccessTokenResponse decision = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("ticket", ticket)
                .param("response_mode", "decision").param("response_permissions_limit", "0").send();
        assertInvalidRequest(decision);
        assertEquals("Permission tickets are not supported in decision mode.", decision.getErrorDescription());

        AccessTokenResponse decisionWithPermission = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("ticket", ticket)
                .param("permission", allowed).param("response_mode", "decision").send();
        assertInvalidRequest(decisionWithPermission);

        AccessTokenResponse rpt = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("ticket", ticket).send();
        assertNotNull(rpt.getAccessToken());

        String accessToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword()).getAccessToken();
        List<org.keycloak.representations.idm.authorization.Permission> permissions =
                authzClient(rs1).authorization(accessToken).getPermissions(new AuthorizationRequest(ticket));
        assertEquals(List.of(allowed), permissions.stream().map(p -> p.getResourceId()).toList());
    }

    @Test
    public void testDecisionRejectsResourceTypeSelectors() {
        String idToken = getIdToken();
        ResourceRepresentation allowed = new ResourceRepresentation();
        allowed.setName("allowed");
        allowed.setType("document");
        allowed.addScope("read");
        Authz.create(rs1, allowed);
        grantAccessTo("allowed");
        String allowedId = resourceId("allowed");

        for (String selector : List.of("resource-type:document", "resource-type-any:document",
                "resource-type-instance:document", "resource-type-owner:document")) {
            assertInvalidResource(decisionRequest(idToken, null, selector));
            assertDecisionDenied(decisionRequest(idToken, null, allowedId, selector + "#read"));
        }

        assertEquals(List.of("allowed"), grantedResources(requestPermissions(idToken, "resource-type-any:document")));
    }

    @Test
    public void testDecisionRejectsUriFormat() {
        String idToken = getIdToken();
        createResource("pattern", "/documents/*");
        createResource("exact", "/documents/exact");
        grantAccessTo("pattern", "exact");

        for (String matching : List.of("true", "false")) {
            for (String uri : List.of("/documents/exact", "/documents/other")) {
                AccessTokenResponse response = oauth.client(rs1.getClientId(), rs1.getSecret())
                        .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision")
                        .param("permission_resource_format", "uri").param("permission_resource_matching_uri", matching)
                        .param("permission", uri).send();
                assertInvalidRequest(response);
            }
        }

        AccessTokenResponse exact = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken)
                .param("permission_resource_format", "uri").param("permission_resource_matching_uri", "false")
                .param("permission", "/documents/exact").send();
        assertEquals(List.of("exact"), grantedResources(exact));

        AccessTokenResponse rpt = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("permission_resource_format", "uri")
                .param("permission_resource_matching_uri", "true").param("permission", "/documents/other").send();
        assertEquals(List.of("pattern"), grantedResources(rpt));
    }

    @Test
    public void testNonDecisionResolvesAllUriPermissions() {
        String idToken = getIdToken();
        ResourceRepresentation first = new ResourceRepresentation();
        first.setName("first");
        first.setUris(Set.of("/document", "/DOCUMENT", "/first", "/shared-name", "/shared-denied"));
        first.addScope("read");
        first = Authz.create(rs1, first);
        ResourceRepresentation second = new ResourceRepresentation();
        second.setName("second");
        second.setUris(Set.of("/document"));
        second.addScope("read");
        Authz.create(rs1, second);
        ResourceRepresentation third = new ResourceRepresentation();
        third.setName("third");
        third.setUris(Set.of("/other"));
        third.addScope("read");
        Authz.create(rs1, third);
        ResourceRepresentation denied = new ResourceRepresentation();
        denied.setName("denied");
        denied.setUris(Set.of("/denied", "/shared-denied"));
        denied.addScope("read");
        Authz.create(rs1, denied);
        grantAccessTo("first", "second", "third");

        ResourceRepresentation sameName = new ResourceRepresentation();
        sameName.setName("first");
        sameName.setOwner(user.getId());
        sameName.setUris(Set.of("/shared-name"));
        sameName.addScope("read");
        try (Response response = rs1.admin().authorization().resources().create(sameName)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        String firstId = first.getId();
        String sameNameId = rs1.admin().authorization().resources().findByName("first").stream()
                .map(ResourceRepresentation::getId).filter(id -> !id.equals(firstId)).findFirst().orElseThrow();
        grantAccessTo(sameNameId);

        AccessTokenResponse granted = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("permission_resource_format", "uri")
                .param("permission", "/document").param("permission", "/other").send();
        assertEquals(Set.of("first", "second", "third"), Set.copyOf(grantedResources(granted)));

        AccessTokenResponse unknown = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("permission_resource_format", "uri")
                .param("permission", "/document").param("permission", "/unknown").send();
        assertInvalidResource(unknown);
    }

    @Test
    public void testPermissionsResponseIncludesResolvedGrants() {
        Permission.create(rs1).resource("allowed").grant();
        Permission.create(rs1).resource("also-allowed").grant();
        String accessToken = oauth.client(rs1.getClientId(), rs1.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword()).getAccessToken();
        assertNotNull(accessToken);

        for (List<String> resourceNames : List.of(List.of("allowed", "unknown"), List.of("unknown", "allowed"))) {
            AuthorizationRequest request = new AuthorizationRequest();
            resourceNames.forEach(request::addPermission);
            List<org.keycloak.representations.idm.authorization.Permission> permissions =
                    authzClient(rs1).authorization(accessToken).getPermissions(request);
            assertEquals(List.of("allowed"), permissions.stream().map(p -> p.getResourceName()).toList());
        }

        String rpt = requestPermissions(getIdToken(), "allowed").getAccessToken();
        assertNotNull(rpt);
        AuthorizationRequest request = new AuthorizationRequest();
        request.setRpt(rpt);
        request.addPermission("also-allowed");
        List<org.keycloak.representations.idm.authorization.Permission> permissions =
                authzClient(rs1).authorization(accessToken).getPermissions(request);
        assertEquals(Set.of("allowed", "also-allowed"),
                permissions.stream().map(p -> p.getResourceName()).collect(Collectors.toSet()));
    }

    private AccessTokenResponse decisionRequest(String idToken, String rpt, String... resources) {
        PermissionGrantRequest request = oauth.client(rs1.getClientId(), rs1.getSecret())
                .permissionGrantRequest().claimToken(idToken).param("response_mode", "decision");
        if (rpt != null) {
            request.param("rpt", rpt);
        }
        for (String resource : resources) {
            request.param("permission", resource);
        }
        return request.send();
    }

    private void assertDecisionGranted(AccessTokenResponse response) {
        assertEquals(Status.OK.getStatusCode(), response.getStatusCode(), response.getErrorDescription());
        assertEquals(Boolean.TRUE, response.getOtherClaims().get("result"));
    }

    private void assertDecisionDenied(AccessTokenResponse response) {
        assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatusCode(), response.getErrorDescription());
        assertEquals("access_denied", response.getError());
    }

    private void assertInvalidRequest(AccessTokenResponse response) {
        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_request", response.getError());
    }

    private void assertInvalidResource(AccessTokenResponse response) {
        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatusCode());
        assertEquals("invalid_resource", response.getError());
    }

    private String resourceId(String name) {
        return rs1.admin().authorization().resources().findByName(name).get(0).getId();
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
