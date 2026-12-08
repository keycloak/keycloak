package org.keycloak.connections.jpa.support;

import java.io.IOException;
import java.sql.SQLException;

import org.keycloak.models.ModelException;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class EntityManagerProxyConvertTest {

    @Test
    public void jdbcExceptionIsKeptAsTheCauseOfAFailedDatabaseOperation() {
        // Postgres reports a dropped connection as 08006, caused by the I/O exception of the socket. Converting it
        // used to keep only the deepest cause (the I/O exception), and the JDBC exception was lost.
        IOException socket = new IOException("Connection reset");
        SQLException jdbc = new SQLException("An I/O error occurred while sending to the backend.", "08006", socket);
        RuntimeException failure = new RuntimeException("could not execute query", new RuntimeException("wrapper", jdbc));

        ModelException converted = EntityManagerProxy.convert(failure);

        assertEquals("Database operation failed", converted.getMessage());
        assertSame(jdbc, converted.getCause());
        assertSame(socket, converted.getCause().getCause());
    }

    @Test
    public void deepestCauseIsKeptWhenThereIsNoJdbcException() {
        IllegalStateException deepest = new IllegalStateException("deepest");
        RuntimeException failure = new RuntimeException("outer", new RuntimeException("inner", deepest));

        assertSame(deepest, EntityManagerProxy.convert(failure).getCause());
    }
}
