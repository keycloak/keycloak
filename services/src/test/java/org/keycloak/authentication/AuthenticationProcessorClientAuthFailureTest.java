package org.keycloak.authentication;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.authenticators.client.ClientAuthUtil;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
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
 * A failure of the database while a client is authenticated is a server error, not a problem with the client
 * credentials.
 */
class AuthenticationProcessorClientAuthFailureTest {

    @Test
    void sqlExceptionIsDatabaseFailure() {
        assertTrue(ClientAuthUtil.isDatabaseFailure(new SQLException("terminating connection", "57P01")));
    }

    @Test
    void sqlExceptionBehindModelExceptionIsDatabaseFailure() {
        // What EntityManagerProxy.convert produces for a dropped JDBC connection
        Exception failure = new ModelException("Database operation failed",
                new RuntimeException("could not execute query", new SQLException("connection closed", "08006")));

        assertTrue(ClientAuthUtil.isDatabaseFailure(failure));
    }

    @Test
    void otherFailuresAreNotDatabaseFailures() {
        assertFalse(ClientAuthUtil.isDatabaseFailure(new AuthenticationFlowException(AuthenticationFlowError.INVALID_CREDENTIALS)));
        assertFalse(ClientAuthUtil.isDatabaseFailure(new IllegalStateException("boom", new RuntimeException())));
        assertFalse(ClientAuthUtil.isDatabaseFailure(new ModelException("not from the database")));
    }

    @Test
    void failuresOfTheDataItselfAreNotDatabaseFailures() {
        // For example an oversized jti, which does not fit in the column of the single-use table
        assertFalse(ClientAuthUtil.isDatabaseFailure(new ModelException("Database operation failed",
                new SQLException("value too long for type character varying(255)", "22001"))));
        assertFalse(ClientAuthUtil.isDatabaseFailure(new ModelException("Database operation failed",
                new SQLException("duplicate key value violates unique constraint", "23505"))));
    }

    @Test
    void connectionAndAdministrativeFailuresAreDatabaseFailures() {
        assertTrue(ClientAuthUtil.isDatabaseFailure(new SQLException("connection closed", "08006")));
        assertTrue(ClientAuthUtil.isDatabaseFailure(new SQLException("terminating connection", "57P01")));
        assertTrue(ClientAuthUtil.isDatabaseFailure(new SQLException("no SQLSTATE")));
    }

    @Test
    void longCauseChainIsNotCutOff() {
        Throwable failure = new SQLException("connection closed", "08006");
        for (int i = 0; i < 50; i++) {
            failure = new RuntimeException("wrapper " + i, failure);
        }

        assertTrue(ClientAuthUtil.isDatabaseFailure(failure));
    }

    @Test
    void cyclicCauseChainTerminates() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);

        assertFalse(ClientAuthUtil.isDatabaseFailure(a));
    }

    @Test
    void databaseFailureIsServerErrorAndRollsBackTheTransaction() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        AuthenticationProcessor processor = processor(rollbackOnly, event);

        Response response = processor.handleClientAuthException(new ModelException("Database operation failed",
                new SQLException("terminating connection due to administrator command", "57P01")));

        assertEquals(500, response.getStatus());
        OAuth2ErrorRepresentation error = (OAuth2ErrorRepresentation) response.getEntity();
        assertEquals(OAuthErrorException.SERVER_ERROR, error.getError());
        assertTrue(rollbackOnly.get());
        assertEquals(Errors.SERVER_ERROR, event[0].error);
    }

    @Test
    void failureToRecordTheEventDoesNotReplaceTheServerError() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        AuthenticationProcessor processor = processor(rollbackOnly, event);
        event[0].failToRecord = true;

        Response response = processor.handleClientAuthException(new ModelException("Database operation failed",
                new SQLException("connection closed", "08006")));

        assertEquals(500, response.getStatus());
        assertEquals(OAuthErrorException.SERVER_ERROR, ((OAuth2ErrorRepresentation) response.getEntity()).getError());
    }

    @Test
    void authenticationFlowExceptionFallbackIsUnchanged() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        AuthenticationProcessor processor = processor(rollbackOnly, event);

        Response response = processor.handleClientAuthException(
                new AuthenticationFlowException(AuthenticationFlowError.INVALID_CREDENTIALS));

        assertEquals(401, response.getStatus());
        assertEquals("invalid_client", ((OAuth2ErrorRepresentation) response.getEntity()).getError());
        assertFalse(rollbackOnly.get());
        assertEquals(Errors.INVALID_CLIENT_CREDENTIALS, event[0].error);
    }

    @Test
    void otherUnexpectedFailuresAreUnchanged() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        AuthenticationProcessor processor = processor(rollbackOnly, event);

        Response response = processor.handleClientAuthException(new IllegalStateException("unexpected"));

        assertEquals(400, response.getStatus());
        assertEquals("unauthorized_client", ((OAuth2ErrorRepresentation) response.getEntity()).getError());
        assertFalse(rollbackOnly.get());
        assertEquals(Errors.INVALID_CLIENT_CREDENTIALS, event[0].error);
    }

    /** Records the error instead of sending the event, which needs a real session factory. */
    private static class RecordingEventBuilder extends EventBuilder {

        private String error;
        private boolean failToRecord;

        RecordingEventBuilder(RealmModel realm, KeycloakSession session) {
            super(realm, session);
        }

        @Override
        public void error(String error) {
            if (failToRecord) {
                throw new ModelException("Database operation failed");
            }
            this.error = error;
        }
    }

    @Test
    void databaseFailureWhileLookingUpTheFlowIsServerError() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        AuthenticationProcessor processor = processor(rollbackOnly, event, new ModelException("Database operation failed",
                new SQLException("connection closed", "08006")));
        processor.setFlowId("client-flow");

        Response response = processor.authenticateClient();

        assertEquals(500, response.getStatus());
        assertEquals(OAuthErrorException.SERVER_ERROR, ((OAuth2ErrorRepresentation) response.getEntity()).getError());
        assertTrue(rollbackOnly.get());
        assertEquals(Errors.SERVER_ERROR, event[0].error);
    }

    @Test
    void otherFailureWhileLookingUpTheFlowPropagates() {
        AtomicBoolean rollbackOnly = new AtomicBoolean();
        RecordingEventBuilder[] event = new RecordingEventBuilder[1];
        IllegalStateException failure = new IllegalStateException("unexpected");
        AuthenticationProcessor processor = processor(rollbackOnly, event, failure);
        processor.setFlowId("client-flow");

        assertSame(failure, assertThrows(IllegalStateException.class, processor::authenticateClient));
        assertFalse(rollbackOnly.get());
    }

    private static AuthenticationProcessor processor(AtomicBoolean rollbackOnly, RecordingEventBuilder[] eventHolder) {
        return processor(rollbackOnly, eventHolder, null);
    }

    /** @param flowLookupFailure thrown when the authentication flow is looked up, if not null */
    private static AuthenticationProcessor processor(AtomicBoolean rollbackOnly, RecordingEventBuilder[] eventHolder,
                                                     RuntimeException flowLookupFailure) {
        KeycloakTransactionManager tx = proxy(KeycloakTransactionManager.class, (p, m, a) -> {
            if (m.getName().equals("setRollbackOnly")) {
                rollbackOnly.set(true);
            }
            return defaultValue(m.getReturnType());
        });
        KeycloakSessionFactory factory = proxy(KeycloakSessionFactory.class, (p, m, a) ->
                m.getReturnType() == Stream.class ? Stream.empty() : defaultValue(m.getReturnType()));
        KeycloakSession session = proxy(KeycloakSession.class, (p, m, a) -> switch (m.getName()) {
            case "getTransactionManager" -> tx;
            case "getKeycloakSessionFactory" -> factory;
            default -> defaultValue(m.getReturnType());
        });
        RealmModel realm = proxy(RealmModel.class, (p, m, a) -> {
            if (flowLookupFailure != null && m.getName().equals("getAuthenticationFlowById")) {
                throw flowLookupFailure;
            }
            return m.getReturnType() == Stream.class ? Stream.empty() : defaultValue(m.getReturnType());
        });

        RecordingEventBuilder event = new RecordingEventBuilder(realm, session);
        eventHolder[0] = event;
        return new AuthenticationProcessor()
                .setSession(session)
                .setRealm(realm)
                .setEventBuilder(event);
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
