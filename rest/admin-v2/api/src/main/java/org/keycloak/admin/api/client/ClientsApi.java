package org.keycloak.admin.api.client;

import java.util.Objects;
import java.util.stream.Stream;

import jakarta.validation.Valid;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.api.ListOptions;
import org.keycloak.admin.api.TypedResponse;
import org.keycloak.common.constants.KeycloakOpenAPI;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;

import com.fasterxml.jackson.jakarta.rs.yaml.YAMLMediaTypes;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Tag(name = KeycloakOpenAPI.Admin.Tags.CLIENTS_V2)
@Extension(name = KeycloakOpenAPI.Profiles.ADMIN, value = "")
public interface ClientsApi {

    @GET
    @Produces({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Consumes({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Operation(summary = "Get all clients", description = "Returns a list of clients in the realm, optionally filtered by a query expression. "
            + "Results are paginated using offset (0-based, default 0) and limit (default 100).")
    @APIResponses(value = {
            @APIResponse(responseCode = "200", content = @Content(schema = @Schema(type = SchemaType.ARRAY, implementation = BaseClientRepresentation.class))),
            @APIResponse(responseCode = "400", description = "Invalid sort parameter")
    })
    Stream<BaseClientRepresentation> getClients(@BeanParam ListOptions params);

    default Stream<BaseClientRepresentation> getClients() {
        return getClients(new ListOptions());
    }

    @POST
    @Consumes({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Produces({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Operation(summary = "Create a new client", description = "Creates a new client in the realm")
    @APIResponses(value = {
            @APIResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(implementation = BaseClientRepresentation.class)))
    })
    Response createClient(@Valid BaseClientRepresentation client);

    /**
     * Convenience alternative to {@link #createClient(BaseClientRepresentation)} that preserves
     * the client subtype supplied by the caller.
     */
    default <T extends BaseClientRepresentation> TypedResponse<T> create(T client) {
        Objects.requireNonNull(client, "client cannot be null");
        @SuppressWarnings("unchecked")
        Class<T> entityType = (Class<T>) client.getClass();
        return new TypedResponse<>(createClient(client), entityType);
    }

    @Path("{id}")
    ClientApi client(@PathParam("id") String id);
}
