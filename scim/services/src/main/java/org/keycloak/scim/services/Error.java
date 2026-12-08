package org.keycloak.scim.services;

import java.io.IOException;
import java.text.MessageFormat;
import java.util.Locale;
import java.util.Properties;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.ModelValidationException;
import org.keycloak.scim.filter.ScimFilterException;
import org.keycloak.scim.protocol.ForbiddenException;
import org.keycloak.scim.protocol.response.ErrorResponse;
import org.keycloak.scim.resource.spi.ScimInvalidValueException;
import org.keycloak.scim.resource.spi.ScimMutabilityException;
import org.keycloak.scim.resource.spi.ScimPatchException;
import org.keycloak.theme.Theme;

import org.jboss.logging.Logger;

class Error {

    private static final Logger logger = Logger.getLogger(Error.class);

    static Response toResponse(KeycloakSession session, Exception e) {
        session.getTransactionManager().setRollbackOnly();

        if (e instanceof ScimInvalidValueException ive) {
            return badRequest("invalidValue", localize(session, ive.getMessage(), ive.getParameters()));
        } else if (e instanceof ModelValidationException mve) {
            return invalidSyntax(localize(session, mve.getMessage(), mve.getParameters()));
        } else if (e instanceof ModelDuplicateException) {
            return errorResponse(Status.CONFLICT, "uniqueness", "A resource with the same unique attribute already exists");
        } else if (e instanceof ScimFilterException) {
            return badRequest("invalidFilter", e.getMessage());
        } else if (e instanceof ScimMutabilityException) {
            return badRequest("mutability", localizeIfKey(session, e.getMessage()));
        } else if (e instanceof ScimPatchException) {
            return badRequest("tooMany", e.getMessage());
        } else if (e instanceof ForbiddenException) {
            logger.debug("SCIM request denied: caller does not have the required permissions");
            return forbidden();
        } else if (e instanceof jakarta.ws.rs.ForbiddenException fe) {
            throw fe;
        }

        logger.error("Unexpected error processing SCIM request", e);
        return errorResponse(Status.INTERNAL_SERVER_ERROR, "An unexpected error occurred when processing the request");
    }

    static Response resourceNotFound(String id) {
        return errorResponse(Status.NOT_FOUND, "Resource not found with id " + id);
    }

    static Response badRequest(String type, String detail) {
        return errorResponse(Status.BAD_REQUEST, type, detail);
    }

    static Response badRequest(String detail) {
        return badRequest(null, detail);
    }

    static Response invalidSyntax(String detail) {
        return badRequest("invalidSyntax", detail);
    }

    static Response forbidden() {
        return errorResponse(Status.FORBIDDEN, null);
    }

    private static Response errorResponse(Status status, String type, String detail) {
        ErrorResponse error = new ErrorResponse(detail, status.getStatusCode());
        error.setScimType(type);
        return Response.status(error.getStatusInt()).type(MediaType.APPLICATION_JSON).entity(error).build();
    }

    private static Response errorResponse(Status status, String detail) {
        return errorResponse(status, null, detail);
    }

    private static String localize(KeycloakSession session, String key, Object[] parameters) {
        String language = session.getContext().getRequestHeaders().getHeaderString(HttpHeaders.ACCEPT_LANGUAGE);
        Properties messages = getMessageBundle(session, language);
        String format = messages.getProperty(key, key)
                .replace("{{", "{").replace("}}", "}")
                .replace("'", "");
        return MessageFormat.format(format, parameters);
    }

    /**
     * Resolves the message if it is a key of the message bundle, and returns it as it is otherwise.
     */
    private static String localizeIfKey(KeycloakSession session, String message) {
        String language = session.getContext().getRequestHeaders().getHeaderString(HttpHeaders.ACCEPT_LANGUAGE);
        return getMessageBundle(session, language).getProperty(message, message);
    }

    private static Properties getMessageBundle(KeycloakSession session, String lang) {
        try {
            Theme theme = session.theme().getTheme(Theme.Type.ADMIN);
            Locale locale = lang != null ? Locale.forLanguageTag(lang) : Locale.ENGLISH;
            return theme.getMessages(locale);
        } catch (IOException e) {
            return new Properties();
        }
    }
}
