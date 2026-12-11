package org.keycloak.events;

import java.util.Set;

import org.keycloak.provider.Provider;

/**
 * Provides custom {@link EventType event types}.
 *
 * @see EventTypeProviderFactory
 */
public interface EventTypeProvider extends Provider {

    /**
     * The custom event types. The names must be unique across all event types, otherwise the startup fails. Prefix
     * them with the name of the vendor, for instance {@code ACME_RISK_SCORE} and {@code ACME_RISK_SCORE_ERROR}, to
     * avoid clashes with other extensions and with event types added to Keycloak in future releases.
     * <p>
     * A name consists of at most 255 upper case letters, digits and underscores, and starts with a letter, otherwise
     * the startup fails. An event type can have a counterpart for failed events, whose name is the name of the event type
     * followed by {@code _ERROR}. Without such a counterpart, a failed event keeps its type and is only recognizable
     * by its error.
     */
    Set<? extends EventType> getEventTypes();

    @Override
    default void close() {
    }
}
