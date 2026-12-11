package org.keycloak.quarkus.runtime.services.metrics.events;

import java.util.List;
import java.util.Set;

import org.keycloak.events.EventType;
import org.keycloak.events.EventTypeProviderFactory;
import org.keycloak.events.EventTypeRegistry;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

public class MicrometerUserEventMetricsEventListenerProviderFactoryTest {

    @After
    public void resetEventTypes() {
        EventTypeRegistry.register(List.of());
    }

    @Test
    public void acceptsBuiltinEvents() {
        MicrometerUserEventMetricsEventListenerProviderFactory.validateEvents(Set.of("login", "refresh_token"));
    }

    @Test
    public void acceptsCustomEvents() {
        assertRejected("[acme_score]", Set.of("login", "acme_score"));

        EventTypeRegistry.register(List.of(new AcmeEventTypes()));

        MicrometerUserEventMetricsEventListenerProviderFactory.validateEvents(Set.of("login", "acme_score"));
    }

    @Test
    public void rejectsUnknownEvents() {
        assertRejected("[logn]", Set.of("login", "logn"));
        // errors are covered by the event of the success type, see the error tag
        assertRejected("[login_error]", Set.of("login_error"));
        assertRejected("[LOGIN]", Set.of("LOGIN"));
        assertRejected("[validate_access_token]", Set.of("validate_access_token"));
    }

    private static void assertRejected(String unknown, Set<String> events) {
        IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class,
                () -> MicrometerUserEventMetricsEventListenerProviderFactory.validateEvents(events));
        Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("Unknown events for collecting user event metrics: " + unknown));
    }

    private static class AcmeEventTypes implements EventTypeProviderFactory {

        @Override
        public String getId() {
            return "acme";
        }

        @Override
        public Set<? extends EventType> getEventTypes() {
            return Set.of(new AcmeEventType("ACME_SCORE"), new AcmeEventType("ACME_SCORE_ERROR"));
        }
    }

    private record AcmeEventType(String name) implements EventType {

        @Override
        public boolean isSaveByDefault() {
            return true;
        }
    }
}
