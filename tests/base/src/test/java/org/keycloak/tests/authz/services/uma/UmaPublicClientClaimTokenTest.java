/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package org.keycloak.tests.authz.services.uma;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.authorization.authorization.AuthorizationTokenService;
import org.keycloak.authorization.client.AuthzClient;
import org.keycloak.authorization.client.Configuration;
import org.keycloak.common.util.Base64Url;
import org.keycloak.representations.idm.authorization.PermissionRequest;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.RegexPolicyRepresentation;
import org.keycloak.representations.idm.authorization.ResourcePermissionRepresentation;
import org.keycloak.representations.idm.authorization.ResourceRepresentation;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.tests.authz.services.Authz;
import org.keycloak.tests.authz.services.config.DefaultAuthzServicesServerConfig;
import org.keycloak.tests.authz.services.config.DefaultResourceServerConfig;
import org.keycloak.tests.common.BasicUserConfig;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.apache.http.client.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Tests that claims pushed through the {@code claim_token} parameter are never accepted from public clients, even when the
 * request carries a permission ticket.
 */
@KeycloakIntegrationTest(config = DefaultAuthzServicesServerConfig.class)
public class UmaPublicClientClaimTokenTest {

    private static final String CLAIM_TOKEN = Base64Url.encode("{\"dept\":[\"engineering\"]}".getBytes(StandardCharsets.UTF_8));

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = BasicUserConfig.class)
    ManagedUser user;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "resource-server")
    ManagedClient resourceServer;

    @InjectClient(config = PublicClientConfig.class, ref = "public-requesting-client")
    ManagedClient publicClient;

    @InjectClient(config = DefaultResourceServerConfig.class, ref = "confidential-requesting-client")
    ManagedClient confidentialClient;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    private ResourceRepresentation resource;

    @BeforeEach
    public void createClaimBasedPermission() {
        resource = Authz.create(resourceServer, ResourceRepresentation.create().name("claim-protected-resource").build());

        RegexPolicyRepresentation policy = new RegexPolicyRepresentation();
        policy.setName("dept-policy");
        policy.setTargetClaim("dept");
        policy.setPattern("engineering");
        policy.setTargetContextAttributes(true);

        try (Response response = resourceServer.admin().authorization().policies().regex().create(policy)) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        PolicyRepresentation created = resourceServer.admin().authorization().policies().findByName(policy.getName());
        assertNotNull(created);

        Authz.create(resourceServer, ResourcePermissionRepresentation.create()
                .name("dept-permission")
                .resources(Set.of(resource.getId()))
                .policies(Set.of(created.getId()))
                .build());
    }

    @Test
    public void publicClientCannotPushClaimsWithTicket() {
        AccessTokenResponse response = requestPermissions(publicClient, CLAIM_TOKEN);

        assertNull(response.getAccessToken());
        assertEquals(403, response.getStatusCode());
        assertEquals("invalid_grant", response.getError());
        assertEquals("Public clients are not allowed to send claims", response.getErrorDescription());
    }

    @Test
    public void publicClientCannotPushClaimsWithoutTicket() {
        AccessTokenResponse response = oauth
                .client(publicClient.getClientId())
                .permissionGrantRequest()
                .bearerToken(obtainAccessToken(publicClient))
                .param("audience", resourceServer.getClientId())
                .param("claim_token", CLAIM_TOKEN)
                .param("claim_token_format", AuthorizationTokenService.CLAIM_TOKEN_FORMAT_JWT)
                .send();

        assertNull(response.getAccessToken());
        assertEquals(403, response.getStatusCode());
        assertEquals("Public clients are not allowed to send claims", response.getErrorDescription());
    }

    @Test
    public void confidentialClientCanPushClaimsWithTicket() {
        // without the pushed claim the policy must deny access, otherwise the tests above would not prove anything
        AccessTokenResponse denied = requestPermissions(confidentialClient, null);
        assertNull(denied.getAccessToken());
        assertEquals(403, denied.getStatusCode());
        assertEquals("access_denied", denied.getError());

        AccessTokenResponse granted = requestPermissions(confidentialClient, CLAIM_TOKEN);
        assertEquals(200, granted.getStatusCode(), granted.getErrorDescription());
        assertNotNull(granted.getAccessToken());
    }

    private AccessTokenResponse requestPermissions(ManagedClient requestingClient, String claimToken) {
        boolean isPublic = requestingClient == publicClient;
        var request = oauth
                .client(requestingClient.getClientId(), isPublic ? null : requestingClient.getSecret())
                .permissionGrantRequest()
                .bearerToken(obtainAccessToken(requestingClient))
                .param("audience", resourceServer.getClientId())
                .param("ticket", createPermissionTicket());

        if (claimToken != null) {
            request.param("claim_token", claimToken)
                    .param("claim_token_format", AuthorizationTokenService.CLAIM_TOKEN_FORMAT_JWT);
        }

        return request.send();
    }

    private String obtainAccessToken(ManagedClient requestingClient) {
        boolean isPublic = requestingClient == publicClient;
        AccessTokenResponse tokenResponse = oauth
                .client(requestingClient.getClientId(), isPublic ? null : requestingClient.getSecret())
                .doPasswordGrantRequest(user.getUsername(), user.getPassword());
        assertEquals(200, tokenResponse.getStatusCode(), tokenResponse.getErrorDescription());
        return tokenResponse.getAccessToken();
    }

    private String createPermissionTicket() {
        AuthzClient client = AuthzClient.create(new Configuration(keycloakUrls.getBase(), realm.getName(), resourceServer.getClientId(),
                Map.of("secret", resourceServer.getSecret()), httpClient));
        return client.protection().permission().create(new PermissionRequest(resource.getId())).getTicket();
    }

    public static class PublicClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("public-requesting-client").publicClient(true).directAccessGrantsEnabled(true);
        }
    }
}
