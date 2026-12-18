package org.keycloak.rest.admin.api.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Optional;

import jakarta.annotation.Nonnull;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.api.client.ClientApi;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;
import org.keycloak.services.DefaultKeycloakSessionFactory;
import org.keycloak.services.PatchType;
import org.keycloak.services.client.scim.ClientResourceTypeProvider;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.clientpolicy.context.AdminClientViewContext;
import org.keycloak.services.error.ProblemException;
import org.keycloak.services.error.ProblemType;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;


public class DefaultClientApi implements ClientApi {
    
    // only used to parse the patch document into a tree, the update itself is applied via the session mapper
    private static final ObjectMapper YAML_MAPPER = new YAMLMapper()
            .configure(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, true);

    private final KeycloakSession session;
    private final String clientId;
    private final ClientResourceTypeProvider typeProvider;

    public DefaultClientApi(@Nonnull KeycloakSession session,
                            @Nonnull String clientId,
                            @Nonnull ClientResourceTypeProvider typeProvider) {
        this.session = session;
        this.clientId = clientId;
        this.typeProvider = typeProvider;
    }

    private static ProblemException clientNotFound() {
        return new ProblemException(ProblemType.NOT_FOUND, "Cannot find the specified client");
    }

    @Override
    public BaseClientRepresentation getClient() {
        try {
            BaseClientRepresentation result = Optional.ofNullable(typeProvider.get(clientId))
                    .orElseThrow(DefaultClientApi::clientNotFound);
            
            // matches v1 behavior - the event is only triggered on getting a single client,
            // not on a search, nor other logic that does typeProvider.get
            //
            // TODO: however this is not a great design - this logic is very specific to clients and surfaces more from
            // the type provider logic than it should
            session.clientPolicy().triggerOnEvent(new AdminClientViewContext(typeProvider.getModel(clientId), typeProvider.getPermissions().adminAuth()));
            return result;
        } catch (ClientPolicyException e) {
            throw new ProblemException(ProblemType.POLICY_VIOLATION, e.getErrorDetail());
        }
    }

    @Override
    public Response createOrUpdateClient(BaseClientRepresentation client) {
        if (client == null) {
            throw new ProblemException(ProblemType.MALFORMED_BODY, "A request body is required");
        }
        // the lookup enforces access rights, including the anti-phishing check, so it must happen before any other validation
        var current = typeProvider.get(clientId);

        assertSameClientIds(clientId, client.getClientId());

        if (current == null) {
            return Response.status(Response.Status.CREATED).entity(typeProvider.create(client)).build();
        }

        return Response.status(Response.Status.OK).entity(typeProvider.update(client)).build();
    }

    /**
     * v2 uses json merge patching rather than scim patching. For now the logic for this will be in the 
     * rest, rather than the type layer
     */
    @Override
    public BaseClientRepresentation patchClient(InputStream patch) {
        String contentType = session.getContext().getHttpRequest().getHttpHeaders().getHeaderString(HttpHeaders.CONTENT_TYPE);
        PatchType patchType = PatchType.getByMediaType(contentType)
                .orElseThrow(() -> new ProblemException(ProblemType.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"));

        // typeProvider.get enforces VIEW (same as GET), producing the same filtered representation that
        // is used as the merge-patch base, so a PATCH with an empty body cannot expose fields that GET
        // would not. It returns null for a missing resource after checking canQuery for the 403/404 choice.
        BaseClientRepresentation current = typeProvider.get(clientId);

        if (current == null) {
            throw clientNotFound();
        }

        ClientModel model = typeProvider.getModel(clientId);

        if (!typeProvider.getPermissions().clients().canManage(model)) {
            throw new jakarta.ws.rs.ForbiddenException();
        }

        BaseClientRepresentation updated;
        try {
            ObjectMapper mapper = ((DefaultKeycloakSessionFactory) session.getKeycloakSessionFactory()).getObjectMapper();
            JsonNode patchNode = switch (patchType) {
                case JSON_MERGE -> mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(patch, JsonNode.class);
                case YAML_MERGE -> YAML_MAPPER.readValue(patch, JsonNode.class);
            };
            if (patchNode == null || !patchNode.isObject()) {
                throw new ProblemException(ProblemType.INVALID_PATCH, "Cannot replace client resource with non-object");
            }
            final ObjectReader objectReader = mapper.readerForUpdating(current);
            updated = objectReader.readValue(patchNode);
        } catch (JsonMappingException e) {
            if (e.getPath().isEmpty()) {
                throw new ProblemException(ProblemType.INVALID_PATCH, "Invalid patch");
            }
            throw new ProblemException(ProblemType.INVALID_PATCH, "Invalid value for %s".formatted(toFieldPath(e)));
        } catch (JsonProcessingException e) {
            throw new ProblemException(ProblemType.MALFORMED_BODY, "Cannot parse the patch document");
        } catch (IOException e) {
            throw new ProblemException(ProblemType.INTERNAL_ERROR, "Unable to read the request body");
        }

        assertSameClientIds(clientId, updated.getClientId());

        return typeProvider.update(updated);
    }
    
    /**
     * Builds the path of the invalid property, for example {@code loginFlows[0]}.
     * The reference of an array element has an index instead of a field name.
     */
    private static String toFieldPath(JsonMappingException e) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference reference : e.getPath()) {
            if (reference.getFieldName() != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(reference.getFieldName());
            } else if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            }
        }
        return path.toString();
    }

    protected void assertSameClientIds(String pathId, String payloadId) {
        if (payloadId == null) {
            // When the payload clientId is null, it is not part of the payload at all - validated via @NotBlank validator annotation
            return;
        }
        if (!Objects.equals(pathId, payloadId)) {
            throw ProblemException.invalid("clientId", "does not match the clientId in the request path");
        }
    }

    @Override
    public Response deleteClient() {
        if (typeProvider.get(clientId) == null) {
            throw clientNotFound();
        }
        typeProvider.delete(clientId); // TODO: not currently using the boolean return
        return Response.noContent().build();
    }
}
