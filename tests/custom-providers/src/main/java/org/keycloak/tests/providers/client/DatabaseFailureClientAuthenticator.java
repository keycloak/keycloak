package org.keycloak.tests.providers.client;

import java.sql.SQLException;
import java.util.Collections;
import java.util.Set;

import org.keycloak.authentication.ClientAuthenticationFlowContext;
import org.keycloak.authentication.authenticators.client.ClientIdAndSecretAuthenticator;
import org.keycloak.models.ModelException;

/**
 * A client authenticator that fails like the database does when the connection is lost while the client is looked up.
 */
public class DatabaseFailureClientAuthenticator extends ClientIdAndSecretAuthenticator {

    public static final String PROVIDER_ID = "testsuite-database-failure";

    @Override
    public void authenticateClient(ClientAuthenticationFlowContext context) {
        // What EntityManagerProxy produces for a dropped JDBC connection (SQLSTATE 08006, connection failure)
        throw new ModelException("Database operation failed",
                new SQLException("An I/O error occurred while sending to the backend", "08006"));
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<String> getProtocolAuthenticatorMethods(String loginProtocol) {
        return Collections.emptySet();
    }
}
