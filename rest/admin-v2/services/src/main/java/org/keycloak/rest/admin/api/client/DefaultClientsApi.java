package org.keycloak.rest.admin.api.client;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.annotation.Nonnull;
import jakarta.validation.Valid;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.api.ListOptions;
import org.keycloak.admin.api.client.ClientApi;
import org.keycloak.admin.api.client.ClientsApi;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.admin.v2.BaseClientRepresentation;
import org.keycloak.scim.resource.spi.SearchOptions;
import org.keycloak.scim.resource.spi.SortField;
import org.keycloak.scim.resource.spi.SortField.SortOrder;
import org.keycloak.services.client.scim.ClientResourceTypeProvider;
import org.keycloak.services.error.ProblemException;
import org.keycloak.services.error.ProblemType;

public class DefaultClientsApi implements ClientsApi {

    private final KeycloakSession session;
    private final RealmModel realm;
    private final ClientResourceTypeProvider typeProvider;

    public DefaultClientsApi(@Nonnull KeycloakSession session,
                             @Nonnull RealmModel realm) {
        this.session = session;
        this.realm = realm;
        this.typeProvider = new ClientResourceTypeProvider(session);
    }
    
    /**
     * Parses the raw {@code sort} query parameter into an ordered list of sort fields
     * (field name + direction), without resolving field names against any
     * resource-specific field set.
     */
    static List<SortField> getSortFields(String sort) {
        if (sort == null) {
            return null;
        }
        if (sort.isEmpty()) {
            return List.of();
        }
        List<SortField> parsedSortSegments = Arrays.stream(sort.split(","))
                .map(String::trim)
                .filter(segment -> !segment.isEmpty())
                .map(DefaultClientsApi::parseSortField)
                .collect(Collectors.toUnmodifiableList());
        if (parsedSortSegments.isEmpty()) {
            throw ProblemException.invalid("sort", "sort must specify at least one field");
        }
        return parsedSortSegments;
    }
    
    private static SortField parseSortField(String segment) {
        String[] parts = segment.split("\\|", 2);
        String fieldName = parts[0].trim();
        if (fieldName.isEmpty()) {
            throw ProblemException.invalid("sort", "sort must specify at least one field");
        }
        SortOrder order = parts.length == 1 ? SortOrder.ASC : parseSortOrder(parts[1].trim());
        return new SortField(fieldName, order);
    }
    
    private static SortOrder parseSortOrder(String value) {
        if (value.isEmpty()) {
            return SortOrder.ASC;
        }
        for (SortOrder order : SortOrder.values()) {
            if (order.name().equalsIgnoreCase(value)) {
                return order;
            }
        }
        throw ProblemException.invalid("sort", "sort direction must be asc or desc");
    }
    
    @Override
    public Stream<BaseClientRepresentation> getClients(ListOptions listOptions) {
        Integer offset;
        try {
            offset = listOptions.getOffset();
        } catch (NumberFormatException e) {
            throw ProblemException.invalid("offset", "offset must be an integer");
        }
        Integer limit;
        try {
            limit = listOptions.getLimit();
        } catch (NumberFormatException e) {
            throw ProblemException.invalid("limit", "limit must be an integer");
        }
        if (offset != null && offset < 0) {
            throw ProblemException.invalid("offset", "offset must be greater than or equal to 0");
        }
        if (limit != null && limit < 1) {
            throw ProblemException.invalid("limit", "limit must be greater than or equal to 1");
        }
        int normalizedOffset = offset != null ? offset : 0;
        int normalizedLimit = limit != null ? limit : Constants.DEFAULT_MAX_RESULTS;

        var builder = SearchOptions.builder();
        builder.withAttributes(Optional.ofNullable(listOptions.getFields()).map(List::copyOf).orElse(null))
                .withCount(normalizedLimit).withStartIndex(normalizedOffset).withFilter(listOptions.getQuery());

        String sort = listOptions.getSort();
        if (sort != null && !sort.isEmpty()) {
            builder.withSort(getSortFields(sort));
        }

        // The returned stream is lazy and is consumed while the response is serialized. Everything that can be
        // rejected up front (parameters, the query, permissions) is done by getAll before it returns, so it is
        // reported as a problem. A failure while a later element is read or converted happens after the opening
        // bracket of the array was written, so it can no longer be reported: the array is left unclosed.
        // TODO: the page is not materialized here to report those failures, until the maximum number of results is capped
        return typeProvider.getAll(builder.build());
    }

    @Override
    public Response createClient(@Valid BaseClientRepresentation client) {
        if (client == null) {
            throw new ProblemException(ProblemType.MALFORMED_BODY, "A request body is required");
        }
        return Response.status(Response.Status.CREATED)
                .entity(typeProvider.create(client))
                .build();
    }

    @Path("{id}")
    @Override
    public ClientApi client(@PathParam("id") String clientId) {
        return new DefaultClientApi(session, clientId, typeProvider);
    }

}
