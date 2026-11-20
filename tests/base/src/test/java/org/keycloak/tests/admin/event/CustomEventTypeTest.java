package org.keycloak.tests.admin.event;

import java.util.List;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.events.EventBuilder;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.events.MyEventType;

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
    public void customEventIsStored() {
        fireCustomEvent();

        List<EventRepresentation> events = managedRealm.admin().getEvents();
        Assertions.assertEquals(1, events.size());
        Assertions.assertEquals(MyEventType.MY_EVENT.name(), events.get(0).getType());
        Assertions.assertEquals("my_value", events.get(0).getDetails().get("my_detail"));
    }

    @Test
    public void customEventCanBeFilteredByType() {
        fireCustomEvent();

        String customType = MyEventType.MY_EVENT.name();
        Assertions.assertEquals(1, managedRealm.admin().getEvents(List.of(customType), null, null, null, null, null, null, null).size());
        Assertions.assertEquals(0, managedRealm.admin().getEvents(List.of("LOGIN"), null, null, null, null, null, null, null).size());
    }

    @Test
    public void customEventIsNotStoredIfTypeIsNotEnabled() {
        managedRealm.updateWithCleanup(r -> r.setEnabledEventTypes(List.of("LOGIN")));
        fireCustomEvent();
        Assertions.assertEquals(0, managedRealm.admin().getEvents().size());

        managedRealm.updateWithCleanup(r -> r.setEnabledEventTypes(List.of("LOGIN", MyEventType.MY_EVENT.name())));
        fireCustomEvent();
        Assertions.assertEquals(1, managedRealm.admin().getEvents().size());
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
