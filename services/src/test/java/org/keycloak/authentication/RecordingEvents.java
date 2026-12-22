package org.keycloak.authentication;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.keycloak.events.Event;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.tracing.TracingProvider;

import io.opentelemetry.api.trace.Span;

/**
 * A session factory whose new sessions record the events sent to their event listener.
 */
public class RecordingEvents {

    private static final String LISTENER_ID = "recording";

    public final List<Event> events = new ArrayList<>();
    /** Thrown when a new session is created, if not null, as when the database is still unavailable. */
    public RuntimeException newSessionFailure;

    public final KeycloakSessionFactory factory = proxy(KeycloakSessionFactory.class, (p, m, a) -> switch (m.getName()) {
        case "create" -> newSession();
        case "getProviderFactoriesStream" -> Stream.of(listenerFactory());
        default -> defaultValue(m.getReturnType());
    });

    /** The realm as the new session loads it, with the recording listener enabled. */
    public final RealmModel realm = proxy(RealmModel.class, (p, m, a) -> switch (m.getName()) {
        case "getId" -> "realm-id";
        case "getEventsListenersStream" -> Stream.of(LISTENER_ID);
        default -> m.getReturnType() == Stream.class ? Stream.empty() : defaultValue(m.getReturnType());
    });

    private KeycloakSession newSession() {
        if (newSessionFailure != null) {
            throw newSessionFailure;
        }
        RealmProvider realms = proxy(RealmProvider.class, (p, m, a) ->
                m.getName().equals("getRealm") ? realm : defaultValue(m.getReturnType()));
        KeycloakContext context = proxy(KeycloakContext.class, (p, m, a) -> defaultValue(m.getReturnType()));
        KeycloakTransactionManager tx = proxy(KeycloakTransactionManager.class,
                (p, m, a) -> defaultValue(m.getReturnType()));
        TracingProvider tracing = proxy(TracingProvider.class, (p, m, a) ->
                m.getName().equals("getCurrentSpan") ? Span.getInvalid() : defaultValue(m.getReturnType()));
        EventListenerProvider listener = proxy(EventListenerProvider.class, (p, m, a) -> {
            if (m.getName().equals("onEvent") && a[0] instanceof Event event) {
                events.add(event);
            }
            return defaultValue(m.getReturnType());
        });
        return proxy(KeycloakSession.class, (p, m, a) -> switch (m.getName()) {
            case "realms" -> realms;
            case "getContext" -> context;
            case "getTransactionManager" -> tx;
            case "getKeycloakSessionFactory" -> factory;
            case "getProvider" -> a[0] == TracingProvider.class ? tracing
                    : a[0] == EventListenerProvider.class ? listener : null;
            default -> defaultValue(m.getReturnType());
        });
    }

    private static EventListenerProviderFactory listenerFactory() {
        return proxy(EventListenerProviderFactory.class, (p, m, a) ->
                m.getName().equals("getId") ? LISTENER_ID : defaultValue(m.getReturnType()));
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
