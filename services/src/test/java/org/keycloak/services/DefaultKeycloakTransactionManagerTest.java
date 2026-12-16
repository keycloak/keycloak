package org.keycloak.services;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RefreshTokenReuseException;
import org.keycloak.tracing.TracingProvider;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultKeycloakTransactionManagerTest {

    @Test
    void failureInAfterCompletionRollsBackRemainingCallbacks() {
        TracingProvider tracing = (TracingProvider) Proxy.newProxyInstance(TracingProvider.class.getClassLoader(),
                new Class<?>[] { TracingProvider.class }, (proxy, method, args) -> {
                    if (method.getName().equals("trace") && args[2] instanceof Consumer<?> action) {
                        action.accept(null);
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        KeycloakSession session = (KeycloakSession) Proxy.newProxyInstance(KeycloakSession.class.getClassLoader(),
                new Class<?>[] { KeycloakSession.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getProvider") && args[0] == TracingProvider.class) {
                        return tracing;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        DefaultKeycloakTransactionManager manager = new DefaultKeycloakTransactionManager(session);
        manager.setJTAPolicy(KeycloakTransactionManager.JTAPolicy.NOT_SUPPORTED);
        manager.begin();
        RefreshTokenReuseException replay = new RefreshTokenReuseException();
        AtomicBoolean cleanedUp = new AtomicBoolean();
        manager.enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                throw replay;
            }

            @Override
            protected void rollbackImpl() {
            }
        });
        manager.enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
            }

            @Override
            protected void rollbackImpl() {
                cleanedUp.set(true);
            }
        });

        assertSame(replay, assertThrows(RefreshTokenReuseException.class, manager::commit));
        assertTrue(cleanedUp.get());
    }
}
