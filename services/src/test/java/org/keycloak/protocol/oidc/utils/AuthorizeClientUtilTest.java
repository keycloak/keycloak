package org.keycloak.protocol.oidc.utils;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.RecordingEvents;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.ModelException;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loading the client authentication flow happens before the client is authenticated, so a failure of the database
 * there has to be reported as a server error as well.
 */
class AuthorizeClientUtilTest {

    @Test
    void databaseFailureWhileLoadingTheFlowIsServerError() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        KeycloakSession session = session(rollbackOnly, new ModelException("Database operation failed",
                new SQLException("connection closed", "08006")));

        WebApplicationException thrown = assertThrows(WebApplicationException.class,
                () -> AuthorizeClientUtil.authorizeClient(session, null, null));

        Response response = thrown.getResponse();
        assertEquals(500, response.getStatus());
        assertEquals(OAuthErrorException.SERVER_ERROR, ((OAuth2ErrorRepresentation) response.getEntity()).getError());
        assertTrue(rollbackOnly.get());
    }

    @Test
    void databaseFailureWhileLoadingTheFlowRecordsAServerErrorEvent() {
        RecordingEvents recorded = new RecordingEvents();
        KeycloakSession session = session(new AtomicBoolean(), new ModelException("Database operation failed",
                new SQLException("connection closed", "08006")), recorded);
        EventBuilder event = new EventBuilder(recorded.realm, session).event(EventType.LOGIN);

        assertThrows(WebApplicationException.class, () -> AuthorizeClientUtil.authorizeClient(session, event, null));

        assertEquals(1, recorded.events.size());
        assertEquals(EventType.LOGIN_ERROR, recorded.events.get(0).getType());
        assertEquals(Errors.SERVER_ERROR, recorded.events.get(0).getError());
    }

    @Test
    void otherFailureWhileLoadingTheFlowPropagates() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        IllegalStateException failure = new IllegalStateException("unexpected");
        KeycloakSession session = session(rollbackOnly, failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> AuthorizeClientUtil.authorizeClient(session, null, null)));
        assertFalse(rollbackOnly.get());
    }

    private static KeycloakSession session(AtomicBoolean rollbackOnly, RuntimeException flowLookupFailure) {
        return session(rollbackOnly, flowLookupFailure, new RecordingEvents());
    }

    private static KeycloakSession session(AtomicBoolean rollbackOnly, RuntimeException flowLookupFailure,
                                           RecordingEvents recorded) {
        KeycloakTransactionManager tx = proxy(KeycloakTransactionManager.class, (p, m, a) -> {
            if (m.getName().equals("setRollbackOnly")) {
                rollbackOnly.set(true);
            }
            return defaultValue(m.getReturnType());
        });
        RealmModel realm = proxy(RealmModel.class, (p, m, a) -> {
            if (m.getName().equals("getClientAuthenticationFlow")) {
                throw flowLookupFailure;
            }
            return defaultValue(m.getReturnType());
        });
        KeycloakContext context = proxy(KeycloakContext.class, (p, m, a) ->
                m.getName().equals("getRealm") ? realm : defaultValue(m.getReturnType()));
        return proxy(KeycloakSession.class, (p, m, a) -> switch (m.getName()) {
            case "getTransactionManager" -> tx;
            case "getContext" -> context;
            case "getKeycloakSessionFactory" -> recorded.factory;
            default -> defaultValue(m.getReturnType());
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class || type == long.class || type == short.class || type == byte.class) {
            return 0;
        }
        return null;
    }
}
