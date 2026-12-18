package org.keycloak.admin.api.client;

import java.io.InputStream;
import java.util.Objects;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.api.PatchTypeNames;
import org.keycloak.admin.api.TypedResponse;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;

import com.fasterxml.jackson.jakarta.rs.yaml.YAMLMediaTypes;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;

public interface ClientApi {

    @GET
    @Produces({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Operation(summary = "Get a client", description = "Returns a single client by its clientId")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = BaseClientRepresentation.class))),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    BaseClientRepresentation getClient();

    @PUT
    @Consumes({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Produces({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Operation(summary = "Create or update a client", description = "Creates or updates a client in the realm")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = BaseClientRepresentation.class))),
        @APIResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(implementation = BaseClientRepresentation.class)))
    })
    Response createOrUpdateClient(BaseClientRepresentation client);

    /**
     * Convenience alternative to {@link #createOrUpdateClient(BaseClientRepresentation)} that
     * preserves the client subtype supplied by the caller.
     */
    default <T extends BaseClientRepresentation> TypedResponse<T> createOrUpdate(T client) {
        Objects.requireNonNull(client, "client cannot be null");
        @SuppressWarnings("unchecked")
        Class<T> entityType = (Class<T>) client.getClass();
        return new TypedResponse<>(createOrUpdateClient(client), entityType);
    }

    @PATCH
    @Consumes({PatchTypeNames.JSON_MERGE, PatchTypeNames.YAML_MERGE})
    @Produces({MediaType.APPLICATION_JSON, YAMLMediaTypes.APPLICATION_JACKSON_YAML})
    @Operation(summary = "Patch a client", description = "Partially updates a client using JSON Merge Patch (in either JSON or YAML form)")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = BaseClientRepresentation.class))),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    @RequestBody(required = true, content = @Content(schema = @Schema(type = SchemaType.OBJECT)))
    BaseClientRepresentation patchClient(InputStream patch);

    @DELETE
    @Operation(summary = "Delete a client", description = "Deletes a client from the realm")
    @APIResponses(value = {
        @APIResponse(responseCode = "204", description = "Client successfully deleted"),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    Response deleteClient();
}
