package org.keycloak.tests.admin.realm;

import java.util.Map;
import java.util.function.BiConsumer;

import jakarta.ws.rs.BadRequestException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class AbstractRealmTest {

    static final Map<String, BiConsumer<RealmRepresentation, String>> FLOW_BINDINGS = Map.of(
            "browserFlow", RealmRepresentation::setBrowserFlow,
            "registrationFlow", RealmRepresentation::setRegistrationFlow,
            "directGrantFlow", RealmRepresentation::setDirectGrantFlow,
            "resetCredentialsFlow", RealmRepresentation::setResetCredentialsFlow,
            "clientAuthenticationFlow", RealmRepresentation::setClientAuthenticationFlow,
            "dockerAuthenticationFlow", RealmRepresentation::setDockerAuthenticationFlow,
            "firstBrokerLoginFlow", RealmRepresentation::setFirstBrokerLoginFlow);

    @InjectRealm(ref = "managedRealm")
    ManagedRealm managedRealm;

    @InjectAdminClient(ref = "managed", realmRef = "managedRealm")
    Keycloak adminClient;

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @InjectRunOnServer(ref = "managed", realmRef = "managedRealm")
    RunOnServerClient runOnServer;

    @InjectAdminEvents(ref = "managedEvents", realmRef = "managedRealm")
    AdminEvents adminEvents;

    static void assertBadRequest(String expectedMessage, Executable request) {
        BadRequestException e = assertThrows(BadRequestException.class, request);
        assertEquals(expectedMessage, e.getResponse().readEntity(ErrorRepresentation.class).getErrorMessage());
    }
}
