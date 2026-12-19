/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.authorization.protection.policy;

import java.io.IOException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuthErrorException;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.admin.PermissionService;
import org.keycloak.authorization.admin.PolicyTypeResourceService;
import org.keycloak.authorization.common.KeycloakIdentity;
import org.keycloak.authorization.identity.Identity;
import org.keycloak.authorization.model.Policy;
import org.keycloak.authorization.model.Resource;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.store.ResourceStore;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.representations.idm.authorization.UmaPermissionRepresentation;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.resources.admin.AdminEventBuilder;
import org.keycloak.util.JsonSerialization;

import org.jboss.resteasy.reactive.NoCache;

/**
 * @author <a href="mailto:federico@martel-innovate.com">Federico M. Facca</a>
 */
public class UserManagedPermissionService {

    private final ResourceServer resourceServer;
    private final Identity identity;
    private final AuthorizationProvider authorization;
    private final PermissionService delegate;
    private final AdminEventBuilder adminEvent;

    public UserManagedPermissionService(KeycloakIdentity identity, ResourceServer resourceServer, AuthorizationProvider authorization, AdminEventBuilder eventBuilder) {
        this.identity = identity;
        this.resourceServer = resourceServer;
        this.authorization = authorization;
        this.adminEvent = eventBuilder;
        delegate = new PermissionService(resourceServer, authorization, null, eventBuilder);
    }

    @POST
    @Path("{resourceId}")
    @Consumes("application/json")
    @Produces("application/json")
    public Response create(@PathParam("resourceId") String resourceId, UmaPermissionRepresentation representation) {
        if (representation.getId() != null) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Newly created uma policies should not have an id", Response.Status.BAD_REQUEST);
        }

        checkRequest(resourceId, representation, null);

        representation.addResource(resourceId);
        representation.setOwner(identity.getId());

        Policy policy = delegate.create(representation);

        representation.setId(policy.getId());
        adminEvent.resource(ResourceType.AUTHORIZATION_POLICY)
                .operation(OperationType.CREATE)
                .resourcePath("authz", "protection", "uma-policy", policy.getId())
                .representation(representation)
                .success();

        return findById(policy.getId());
    }

    @Path("{policyId}")
    @PUT
    @Consumes("application/json")
    @Produces("application/json")
    public Response update(@PathParam("policyId") String policyId, String payload) {
        UmaPermissionRepresentation representation;

        try {
            representation = JsonSerialization.readValue(payload, UmaPermissionRepresentation.class);
        } catch (IOException e) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Failed to parse representation", Status.BAD_REQUEST);
        }

        Policy policy = getOwnedPolicy(policyId);
        String resourceId = getAssociatedResourceId(policy);
        Set<String> resources = Optional.ofNullable(representation.getResources()).orElse(Set.of());

        if (resources.isEmpty() || (resources.size() == 1 && resources.contains(resourceId))) {
            checkRequest(resourceId, representation, policy);

            return PolicyTypeResourceService.class.cast(delegate.getResource(policyId)).update(payload);
        }

        throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Uma permission resource cannot be changed", Response.Status.BAD_REQUEST);
    }

    @Path("{policyId}")
    @DELETE
    public Response delete(@PathParam("policyId") String policyId) {
        checkRequest(getAssociatedResourceId(getOwnedPolicy(policyId)), null, null);
        PolicyTypeResourceService.class.cast(delegate.getResource(policyId)).delete();
        return Response.noContent().build();
    }

    @Path("{policyId}")
    @GET
    @Produces("application/json")
    public Response findById(@PathParam("policyId") String policyId) {
        checkRequest(getAssociatedResourceId(getOwnedPolicy(policyId)), null, null);
        return PolicyTypeResourceService.class.cast(delegate.getResource(policyId)).findById(null);
    }

    @GET
    @NoCache
    @Produces("application/json")
    public Response find(@QueryParam("name") String name,
                         @QueryParam("resource") String resource,
                         @QueryParam("scope") String scope,
                         @QueryParam("first") Integer firstResult,
                         @QueryParam("max") Integer maxResult) {
        return  delegate.findAll(null, name, "uma", null, resource, scope, true, identity.getId(), null, firstResult, maxResult);
    }

    private Policy getPolicy(@PathParam("policyId") String policyId) {
        Policy existing = authorization.getStoreFactory().getPolicyStore().findById(resourceServer, policyId);

        if (existing == null) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Policy with [" + policyId + "] does not exist", Status.NOT_FOUND);
        }

        return existing;
    }

    private void checkRequest(String resourceId, UmaPermissionRepresentation representation, Policy existing) {
        ResourceStore resourceStore = this.authorization.getStoreFactory().getResourceStore();
        Resource resource = resourceStore.findById(resourceServer, resourceId);

        if (resource == null) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Resource [" + resourceId + "] cannot be found", Response.Status.BAD_REQUEST);
        }

        if (!resource.getOwner().equals(identity.getId())) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Only resource owner can access policies for resource [" + resourceId + "]", Status.BAD_REQUEST);
        }

        if (!resource.isOwnerManagedAccess()) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Only resources with owner managed accessed can have policies", Status.BAD_REQUEST);
        }

        if (!resourceServer.isAllowRemoteResourceManagement()) {
            throw new ErrorResponseException(OAuthErrorException.REQUEST_NOT_SUPPORTED, "Remote Resource Management not enabled on resource server [" + resourceServer.getId() + "]", Status.FORBIDDEN);
        }

        if (representation != null) {
            if (representation.getResourceType() != null) {
                throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Resource type cannot be set on a user-managed permission", Response.Status.BAD_REQUEST);
            }

            Set<String> resourceScopes = resource.getScopes().stream().map(scope -> scope.getName()).collect(Collectors.toSet());
            Set<String> scopes = representation.getScopes();

            if (scopes == null || scopes.isEmpty()) {
                scopes = resourceScopes;
                representation.setScopes(scopes);
            }

            if (!resourceScopes.containsAll(scopes)) {
                throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Some of the scopes [" + scopes + "] are not valid for resource [" + resourceId + "]", Response.Status.BAD_REQUEST);
            }

            Set<String> resources = Optional.ofNullable(representation.getResources()).orElse(Set.of());

            if (!resources.isEmpty() && (resources.size() != 1 || !resources.contains(resource.getId()))) {
                throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Invalid resource", Response.Status.BAD_REQUEST);
            }

            // the uma policy provider rewrites every associated policy from the representation's roles, groups,
            // clients, users and condition, so an owner must not be able to associate an arbitrary policy of the
            // resource server, which may also be referenced by permissions governing resources they do not own
            Set<String> policies = Optional.ofNullable(representation.getPolicies()).orElse(Set.of());

            if (!policies.isEmpty()) {
                Set<String> associated = new HashSet<>();

                if (existing != null) {
                    for (Policy policy : existing.getAssociatedPolicies()) {
                        associated.add(policy.getId());
                        associated.add(policy.getName());
                    }
                }

                if (!associated.containsAll(policies)) {
                    throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Policies cannot be set on a user-managed permission", Response.Status.BAD_REQUEST);
                }
            }
        }
    }

    private String getAssociatedResourceId(Policy policy) {
        return policy.getResources().iterator().next().getId();
    }

    private Policy getOwnedPolicy(String policyId) {
        Policy policy = getPolicy(policyId);

        // the by-id endpoints otherwise have no way to tell an administrator-authored permission (any policy
        // type, any owner) from one created through this self-service API; the resource ownership check in
        // checkRequest() is not enough on its own, since the caller may happen to own the resource an
        // admin-authored permission of a different type governs. A policy with more than one resource is
        // also rejected here, since checkRequest() only ever validates ownership of the first one, and such
        // a policy may also govern a resource owned by someone else
        if (!"uma".equals(policy.getType()) || !identity.getId().equals(policy.getOwner()) || policy.getResources().size() != 1) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST, "Policy with [" + policyId + "] does not exist", Status.NOT_FOUND);
        }

        return policy;
    }
}
