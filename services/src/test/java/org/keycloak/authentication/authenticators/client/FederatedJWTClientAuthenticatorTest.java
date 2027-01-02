package org.keycloak.authentication.authenticators.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.ClientAuthenticationFlowContext;
import org.keycloak.broker.provider.ClientAssertionIdentityProviderFactory;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ModelException;
import org.keycloak.provider.ProviderFactory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A failure of the database while the identity provider and the client are looked up is a server error, not a problem
 * with the client credentials.
 */
class FederatedJWTClientAuthenticatorTest {

    private static final String ASSERTION_TYPE = "urn:test:assertion-type";

    @Test
    void databaseFailureDuringLookupIsNotReportedAsInvalidCredentials() {
        ModelException failure = new ModelException("Database operation failed",
                new RuntimeException("could not execute query", new SQLException("connection closed", "08006")));
        List<AuthenticationFlowError> failures = new ArrayList<>();
        FederatedJWTClientAuthenticator authenticator = authenticator(failure);

        ModelException thrown = assertThrows(ModelException.class,
                () -> authenticator.authenticateClient(context(failures)));

        assertSame(failure, thrown);
        assertTrue(failures.isEmpty());
    }

    @Test
    void checkedDatabaseFailureDuringLookupIsRethrownAsRuntimeException() {
        SQLException failure = new SQLException("terminating connection", "57P01");
        List<AuthenticationFlowError> failures = new ArrayList<>();
        FederatedJWTClientAuthenticator authenticator = authenticator(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> authenticator.authenticateClient(context(failures)));

        assertSame(failure, thrown.getCause());
        assertTrue(failures.isEmpty());
    }

    @Test
    void otherFailureDuringLookupIsInvalidClientCredentials() {
        List<AuthenticationFlowError> failures = new ArrayList<>();
        FederatedJWTClientAuthenticator authenticator = authenticator(new IllegalStateException("unexpected"));

        authenticator.authenticateClient(context(failures));

        assertEquals(List.of(AuthenticationFlowError.INVALID_CLIENT_CREDENTIALS), failures);
    }

    @Test
    void failureOfTheDataItselfDuringLookupIsInvalidClientCredentials() {
        List<AuthenticationFlowError> failures = new ArrayList<>();
        FederatedJWTClientAuthenticator authenticator = authenticator(new ModelException("Database operation failed",
                new SQLException("value too long for type character varying(255)", "22001")));

        authenticator.authenticateClient(context(failures));

        assertEquals(List.of(AuthenticationFlowError.INVALID_CLIENT_CREDENTIALS), failures);
    }

    /** An authenticator whose only strategy fails the lookup with the given exception. */
    private static FederatedJWTClientAuthenticator authenticator(Exception lookupFailure) {
        ClientAssertionIdentityProviderFactory.ClientAssertionStrategy strategy =
                new ClientAssertionIdentityProviderFactory.ClientAssertionStrategy() {
                    @Override
                    public boolean isSupportedAssertionType(String assertionType) {
                        return ASSERTION_TYPE.equals(assertionType);
                    }

                    @Override
                    public ClientAssertionIdentityProviderFactory.LookupResult lookup(ClientAuthenticationFlowContext context) throws Exception {
                        throw lookupFailure;
                    }
                };
        Object providerFactory = proxy((p, m, a) ->
                m.getName().equals("getClientAssertionStrategy") ? strategy : null,
                ClientAssertionIdentityProviderFactory.class, ProviderFactory.class);
        KeycloakSessionFactory sessionFactory = proxy((p, m, a) ->
                m.getName().equals("getProviderFactoriesStream") ? Stream.of(providerFactory) : null,
                KeycloakSessionFactory.class);

        FederatedJWTClientAuthenticator authenticator = new FederatedJWTClientAuthenticator();
        authenticator.postInit(sessionFactory);
        return authenticator;
    }

    /** A flow context carrying an assertion of the supported type, which records the failures it is given. */
    private static ClientAuthenticationFlowContext context(List<AuthenticationFlowError> failures) {
        ClientAssertionState state = new ClientAssertionState(ASSERTION_TYPE, null, null, null);
        return proxy((p, m, a) -> switch (m.getName()) {
            case "getState" -> state;
            case "failure" -> {
                failures.add((AuthenticationFlowError) a[0]);
                yield null;
            }
            default -> null;
        }, ClientAuthenticationFlowContext.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(InvocationHandler handler, Class<?>... types) {
        return (T) Proxy.newProxyInstance(FederatedJWTClientAuthenticatorTest.class.getClassLoader(), types, handler);
    }
}
