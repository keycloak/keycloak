package org.keycloak.tests.admin.event;

import java.util.List;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.events.Event;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventStoreProvider;
import org.keycloak.events.EventType;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.events.MyEventType;
import org.keycloak.tests.suites.DatabaseTest;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;

/**
 * Tests custom event types provided by an extension through an {@code EventTypeProviderFactory}.
 */
@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class CustomEventTypeTest {

    @InjectRealm(config = EventsRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectEvents
    Events events;

    @BeforeEach
    public void init() {
        managedRealm.admin().clearEvents();
    }

    @Test
    public void customEventTypesAreListedInServerInfo() {
        List<String> eventTypes = adminClient.serverInfo().getInfo().getEnums().get("eventType");

        assertThat(eventTypes, Matchers.hasItems("LOGIN", MyEventType.MY_EVENT.name(), MyEventType.MY_EVENT_ERROR.name()));
    }

    @Test
    @DatabaseTest
    public void customEventIsStored() {
        fireCustomEvent();

        List<EventRepresentation> events = managedRealm.admin().getEvents();
        Assertions.assertEquals(1, events.size());
        Assertions.assertEquals(MyEventType.MY_EVENT.name(), events.get(0).getType());
        Assertions.assertEquals("my_value", events.get(0).getDetails().get("my_detail"));
    }

    @Test
    @DatabaseTest
    public void customEventCanBeFilteredByType() {
        fireCustomEvent();

        String customType = MyEventType.MY_EVENT.name();
        Assertions.assertEquals(1, managedRealm.admin().getEvents(List.of(customType), null, null, null, null, null, null, null).size());
        Assertions.assertEquals(0, managedRealm.admin().getEvents(List.of("LOGIN"), null, null, null, null, null, null, null).size());
    }

    @Test
    @DatabaseTest
    public void customEventIsNotStoredIfTypeIsNotEnabled() {
        managedRealm.updateWithCleanup(r -> r.setEnabledEventTypes(List.of("LOGIN")));
        fireCustomEvent();
        Assertions.assertEquals(0, managedRealm.admin().getEvents().size());

        managedRealm.updateWithCleanup(r -> r.setEnabledEventTypes(List.of("LOGIN", MyEventType.MY_EVENT.name())));
        fireCustomEvent();
        Assertions.assertEquals(1, managedRealm.admin().getEvents().size());
    }

    @Test
    @DatabaseTest
    public void storedEventOfUnknownTypeIsStillListed() {
        String realmId = managedRealm.getId();
        runOnServer.run(session -> {
            // simulates an event stored by an extension that is no longer deployed
            Event event = new Event();
            event.setType(EventType.resolve("REMOVED_EVENT"));
            event.setRealmId(realmId);
            event.setTime(System.currentTimeMillis());
            session.getProvider(EventStoreProvider.class).onEvent(event);
        });
        fireCustomEvent();

        List<String> types = managedRealm.admin().getEvents().stream().map(EventRepresentation::getType).toList();
        assertThat(types, Matchers.containsInAnyOrder("REMOVED_EVENT", MyEventType.MY_EVENT.name()));
        Assertions.assertEquals(1, managedRealm.admin().getEvents(List.of("REMOVED_EVENT"), null, null, null, null, null, null, null).size());
    }

    @Test
    @DatabaseTest
    public void failedCustomEventUsesErrorCounterpartIfThereIsOne() {
        String realmName = managedRealm.getName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            new EventBuilder(realm, session).event(MyEventType.MY_EVENT).error("my_error");
            new EventBuilder(realm, session).event(MyEventType.MY_INFO).error("my_error");
        });

        List<EventRepresentation> events = managedRealm.admin().getEvents();
        assertThat(events.stream().map(EventRepresentation::getType).toList(),
                Matchers.containsInAnyOrder(MyEventType.MY_EVENT_ERROR.name(), MyEventType.MY_INFO.name()));
        assertThat(events.stream().map(EventRepresentation::getError).toList(), Matchers.everyItem(Matchers.is("my_error")));

        // the test framework recognizes the failed event without an _ERROR counterpart by its error
        EventRepresentation failedInfo = events.stream().filter(e -> MyEventType.MY_INFO.name().equals(e.getType())).findFirst().orElseThrow();
        EventAssertion.assertError(failedInfo).type(MyEventType.MY_INFO);
        Assertions.assertThrows(AssertionError.class, () -> EventAssertion.assertSuccess(failedInfo));
    }

    @Test
    public void customEventCanBeAssertedWithTestFramework() {
        // custom event types are not registered in the JVM of the test
        Assertions.assertThrows(IllegalArgumentException.class, () -> EventType.valueOf(MyEventType.MY_EVENT.name()));

        fireCustomEvent();

        EventAssertion.assertSuccess(events.poll()).type(MyEventType.MY_EVENT);
    }

    private void fireCustomEvent() {
        String realmName = managedRealm.getName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            new EventBuilder(realm, session)
                    .event(MyEventType.MY_EVENT)
                    .detail("my_detail", "my_value")
                    .success();
        });
    }

    private static class EventsRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.eventsEnabled(true);
        }
    }
}
