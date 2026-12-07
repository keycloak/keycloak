package org.keycloak.events;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

public class EventTypeRegistryTest {

    @After
    public void resetRegistry() {
        EventTypeRegistry.register(List.of());
    }

    @Test
    public void registersCustomEventTypes() {
        EventTypeRegistry.register(List.of(factory("acme", "ACME_SCORE", "ACME_SCORE_ERROR")));

        Assert.assertEquals("ACME_SCORE", EventType.valueOf("ACME_SCORE").name());
        Assert.assertSame(EventType.LOGIN, EventType.valueOf("LOGIN"));
        Assert.assertTrue(Arrays.stream(EventType.values()).anyMatch(type -> type.name().equals("ACME_SCORE_ERROR")));
    }

    @Test
    public void failedRegistrationKeepsRegisteredEventTypes() {
        EventTypeRegistry.register(List.of(factory("acme", "ACME_SCORE", "ACME_SCORE_ERROR")));

        assertRejected("Duplicate event type", factory("other", "LOGIN"));

        Assert.assertEquals("ACME_SCORE", EventType.valueOf("ACME_SCORE").name());
    }

    @Test
    public void rejectsDuplicateNames() {
        assertRejected("Duplicate event type 'LOGIN'", factory("acme", "LOGIN"));
        assertRejected("Duplicate event type 'ACME_SCORE'",
                factory("a", "ACME_SCORE", "ACME_SCORE_ERROR"), factory("b", "ACME_SCORE"));
    }

    @Test
    public void rejectsInvalidNames() {
        assertRejected("Invalid event type name 'acme_score'", factory("acme", "acme_score", "acme_score_ERROR"));
        assertRejected("Invalid event type name 'Acme_Score'", factory("acme", "Acme_Score"));
        assertRejected("Invalid event type name ''", factory("acme", ""));
        assertRejected("Invalid event type name ' ACME'", factory("acme", " ACME"));
        assertRejected("Invalid event type name '1ACME'", factory("acme", "1ACME"));
        assertRejected("Invalid event type name 'null'", factory("acme", (String) null));
        assertRejected("returned no event types", factory("acme", (String[]) null));
    }

    @Test
    public void rejectsNamesThatDoNotFitIntoTheEventStore() {
        assertRejected("is longer than 255 characters", factory("acme", "A".repeat(256)));

        EventTypeRegistry.register(List.of(factory("acme", "A".repeat(255))));
    }

    @Test
    public void errorTypeIsTheErrorCounterpartIfThereIsOne() {
        EventTypeRegistry.register(List.of(factory("acme", "ACME_SCORE", "ACME_SCORE_ERROR", "ACME_INFO")));

        Assert.assertSame(EventType.LOGIN_ERROR, EventTypeRegistry.errorTypeOf(EventType.LOGIN));
        Assert.assertSame(EventType.LOGIN_ERROR, EventTypeRegistry.errorTypeOf(EventType.LOGIN_ERROR));
        Assert.assertEquals("ACME_SCORE_ERROR", EventTypeRegistry.errorTypeOf(EventType.valueOf("ACME_SCORE")).name());
        Assert.assertEquals("ACME_INFO", EventTypeRegistry.errorTypeOf(EventType.valueOf("ACME_INFO")).name());
    }

    @Test
    public void resolveReturnsPlaceholderForUnknownName() {
        Assert.assertSame(EventType.LOGIN, EventType.resolve("LOGIN"));

        EventType unknown = EventType.resolve("REMOVED_EVENT");
        Assert.assertEquals("REMOVED_EVENT", unknown.name());
        Assert.assertFalse(unknown.isSaveByDefault());
        Assert.assertThrows(IllegalArgumentException.class, () -> EventType.valueOf("REMOVED_EVENT"));
    }

    private static void assertRejected(String expectedMessage, EventTypeProviderFactory... factories) {
        IllegalStateException e = Assert.assertThrows(IllegalStateException.class,
                () -> EventTypeRegistry.register(List.of(factories)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains(expectedMessage));
    }

    private static EventTypeProviderFactory factory(String id, String... names) {
        Set<EventType> types = names == null ? null : new LinkedHashSet<>();
        if (names != null) {
            for (String name : names) {
                types.add(new TestEventType(name));
            }
        }
        return new EventTypeProviderFactory() {

            @Override
            public String getId() {
                return id;
            }

            @Override
            public Set<? extends EventType> getEventTypes() {
                return types;
            }
        };
    }

    private record TestEventType(String name) implements EventType {

        @Override
        public boolean isSaveByDefault() {
            return true;
        }
    }
}
