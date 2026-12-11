package org.keycloak.tests.providers.events;

import java.util.EnumSet;
import java.util.Set;

import org.keycloak.events.EventType;
import org.keycloak.events.EventTypeProviderFactory;

/**
 * Sample custom event type provided by the test providers.
 */
public enum MyEventType implements EventType {

    MY_EVENT(true),
    MY_EVENT_ERROR(true),
    // an event type without an _ERROR counterpart
    MY_INFO(true);

    private final boolean saveByDefault;

    MyEventType(boolean saveByDefault) {
        this.saveByDefault = saveByDefault;
    }

    @Override
    public boolean isSaveByDefault() {
        return saveByDefault;
    }

    public static class Factory implements EventTypeProviderFactory {

        @Override
        public String getId() {
            return "my-events";
        }

        @Override
        public Set<? extends EventType> getEventTypes() {
            return EnumSet.allOf(MyEventType.class);
        }
    }
}
