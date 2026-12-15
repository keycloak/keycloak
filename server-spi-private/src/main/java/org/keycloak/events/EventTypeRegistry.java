package org.keycloak.events;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Holds the built-in event types and the custom event types provided through {@link EventTypeProviderFactory}.
 * <p>
 * The custom event types are registered by the Keycloak session factory once the provider factories are loaded, and
 * before {@link org.keycloak.provider.ProviderFactory#postInit} is called on any of them. Until then only the
 * built-in event types are known.
 */
public final class EventTypeRegistry {

    private static final String ERROR_SUFFIX = "_ERROR";

    // the length of the columns that hold the type of a stored event and the enabled event types of a realm
    private static final int MAX_NAME_LENGTH = 255;

    private static final Pattern VALID_NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    private static final Map<String, EventType> BUILTIN = builtinTypes();

    private static volatile Map<String, EventType> types = BUILTIN;

    private EventTypeRegistry() {
    }

    /**
     * Replaces the registered custom event types with the event types of the given factories.
     *
     * @throws IllegalStateException if an event type name is invalid or used more than once
     */
    public static void register(Collection<? extends EventTypeProviderFactory> factories) {
        Map<String, EventType> all = new LinkedHashMap<>(BUILTIN);
        Map<String, String> owners = new LinkedHashMap<>();

        factories.stream().sorted(Comparator.comparing(EventTypeProviderFactory::getId)).forEach(factory -> {
            Set<? extends EventType> eventTypes = factory.getEventTypes();
            if (eventTypes == null) {
                throw new IllegalStateException("Event type provider '" + factory.getId() + "' returned no event types");
            }
            for (EventType type : eventTypes) {
                String name = type == null ? null : type.name();
                if (name == null || !VALID_NAME.matcher(name).matches()) {
                    throw new IllegalStateException("Invalid event type name '" + name + "' provided by '" + factory.getId()
                            + "', names must consist of upper case letters, digits and underscores, and start with a letter");
                }
                if (name.length() > MAX_NAME_LENGTH) {
                    throw new IllegalStateException("Event type name '" + name + "' provided by '" + factory.getId()
                            + "' is longer than " + MAX_NAME_LENGTH + " characters");
                }
                EventType existing = all.putIfAbsent(name, type);
                if (existing != null && existing != type) {
                    throw new IllegalStateException("Duplicate event type '" + name + "' provided by '" + factory.getId()
                            + "', already defined by " + owners.getOrDefault(name, "Keycloak"));
                }
                owners.put(name, "'" + factory.getId() + "'");
            }
        });

        types = Collections.unmodifiableMap(all);
    }

    static EventType valueOf(String name) {
        if (name == null) {
            throw new NullPointerException("Name is null");
        }
        EventType type = types.get(name);
        if (type == null) {
            throw new IllegalArgumentException("Unknown event type: " + name);
        }
        return type;
    }

    /**
     * Returns the event type that is emitted when an event of the given type fails: the type whose name is the name
     * of the given type followed by {@code _ERROR} if there is one, and the given type otherwise.
     */
    static EventType errorTypeOf(EventType type) {
        if (type.name().endsWith(ERROR_SUFFIX)) {
            return type;
        }
        EventType errorType = types.get(type.name() + ERROR_SUFFIX);
        return errorType != null ? errorType : type;
    }

    static EventType resolve(String name) {
        if (name == null) {
            throw new NullPointerException("Name is null");
        }
        EventType type = types.get(name);
        return type != null ? type : new UnknownEventType(name);
    }

    static EventType[] values() {
        return types.values().toArray(new EventType[0]);
    }

    private static Map<String, EventType> builtinTypes() {
        Map<String, EventType> builtin = new LinkedHashMap<>();
        for (BuiltinEventType type : BuiltinEventType.values()) {
            builtin.put(type.name(), type);
        }
        return Collections.unmodifiableMap(builtin);
    }

    /**
     * Stands in for an event type that is no longer registered, for example because the extension that provided it
     * was removed while events of that type are still stored.
     */
    private record UnknownEventType(String name) implements EventType {

        @Override
        public boolean isSaveByDefault() {
            return false;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
