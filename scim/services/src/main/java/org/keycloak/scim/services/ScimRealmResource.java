package org.keycloak.scim.services;

import java.util.Set;

import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.RealmModel;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.scim.protocol.response.ErrorResponse;
import org.keycloak.scim.resource.ResourceTypeRepresentation;
import org.keycloak.scim.resource.ScimOrganizationContext;
import org.keycloak.scim.resource.spi.ScimResourceTypeProvider;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.AdminEventBuilder;

import org.jboss.logging.Logger;

public class ScimRealmResource {

    private static final Logger logger = Logger.getLogger(ScimRealmResource.class);

    private static final Set<String> ORGANIZATION_RESOURCE_TYPES = Set.of("Users", "ResourceTypes", "Schemas", "ServiceProviderConfig");

    private final KeycloakSession session;
    private final AdminAuth auth;

    public ScimRealmResource(KeycloakSession session, AdminAuth auth) {
        this.session = session;
        this.auth = auth;
    }

    @Path("/v2/{resourceType}")
    public Object resourceType(@PathParam("resourceType") String resourceType) {
        ScimResourceTypeProvider<?> provider = session.getProvider(ScimResourceTypeProvider.class, resourceType);

        if (provider == null || !(ResourceTypeRepresentation.class.isAssignableFrom(provider.getResourceType()))) {
            logger.debugf("SCIM resource type '%s' not found", resourceType);
            throw notFound("Resource type not found");
        }

        AdminEventBuilder adminEvent = createAdminEventBuilder();

        return new ScimResourceTypeResource<>(session, (ScimResourceTypeProvider<? extends ResourceTypeRepresentation>)provider, adminEvent);
    }

    /**
     * Manages the resources of a single organization. The caller needs the permission to view or manage the
     * organization; users and groups outside the organization are not reachable through this path.
     */
    @Path("/organizations/{organization}/v2/{resourceType}")
    public Object organizationResourceType(@PathParam("organization") String alias, @PathParam("resourceType") String resourceType) {
        OrganizationProvider organizations = session.getProvider(OrganizationProvider.class);
        OrganizationModel organization = organizations == null || !organizations.isEnabled() ? null : organizations.getByAlias(alias);

        if (organization == null) {
            logger.debugf("SCIM organization '%s' not found", alias);
            throw notFound("Organization not found");
        }

        if (!ORGANIZATION_RESOURCE_TYPES.contains(resourceType)) {
            logger.debugf("SCIM resource type '%s' not available for organizations", resourceType);
            throw notFound("Resource type not found");
        }

        ScimOrganizationContext.bind(session, organization, new ScimOrganizationPermissions(session, organization, auth), ORGANIZATION_RESOURCE_TYPES);

        return resourceType(resourceType);
    }

    private static ErrorResponseException notFound(String message) {
        return new ErrorResponseException(Response.status(Status.NOT_FOUND)
                .type(MediaType.APPLICATION_JSON)
                .entity(new ErrorResponse(message, Status.NOT_FOUND.getStatusCode()))
                .build());
    }

    private AdminEventBuilder createAdminEventBuilder() {
        RealmModel realm = session.getContext().getRealm();
        return new AdminEventBuilder(realm, auth, session, session.getContext().getConnection());
    }
}
