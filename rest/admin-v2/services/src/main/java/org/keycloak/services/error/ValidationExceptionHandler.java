package org.keycloak.services.error;

import java.util.stream.Collectors;

import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

import org.keycloak.models.KeycloakSession;

/**
 * Handles bean validation failures.
 * <p>
 * This mapper is needed because Quarkus registers its own mapper for the parent type
 * {@link jakarta.validation.ValidationException}, which would otherwise be chosen over the mapper for
 * {@link Throwable}. It is registered globally, so requests outside of the Admin API v2 keep their previous response.
 */
@Provider
public class ValidationExceptionHandler implements ExceptionMapper<ConstraintViolationException> {

    @Context
    KeycloakSession session;

    @Override
    public Response toResponse(ConstraintViolationException exception) {
        if (KeycloakErrorHandler.isAdminApiV2Path(session.getContext().getUri().getPath())) {
            return KeycloakErrorHandler.getResponse(session, exception);
        }
        return Response.status(400)
                .entity(new ViolationExceptionResponse("Provided data is invalid",
                        exception.getConstraintViolations()
                                .stream()
                                .map(f -> "%s: %s".formatted(f.getPropertyPath(), f.getMessage()))
                                .collect(Collectors.toSet())))
                .type(MediaType.APPLICATION_JSON_TYPE)
                .build();
    }
}
