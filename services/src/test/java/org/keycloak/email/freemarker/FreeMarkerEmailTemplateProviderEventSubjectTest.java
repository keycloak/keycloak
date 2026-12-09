package org.keycloak.email.freemarker;

import java.lang.reflect.Proxy;

import org.keycloak.events.EventType;
import org.keycloak.models.KeycloakSession;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FreeMarkerEmailTemplateProviderEventSubjectTest {

    private final FreeMarkerEmailTemplateProvider provider = new FreeMarkerEmailTemplateProvider(session());

    @Test
    void subjectKeyOfBuiltinEventType() {
        assertEquals("eventLoginErrorSubject", provider.toCamelCase(EventType.LOGIN_ERROR) + "Subject");
    }

    @Test
    void subjectKeyOfCustomEventTypeWithConsecutiveUnderscores() {
        assertEquals("eventAcmeRiskSubject", provider.toCamelCase(new CustomEventType("ACME__RISK")) + "Subject");
        assertEquals("eventAcmeRiskSubject", provider.toCamelCase(new CustomEventType("ACME_RISK__")) + "Subject");
    }

    private static KeycloakSession session() {
        return (KeycloakSession) Proxy.newProxyInstance(KeycloakSession.class.getClassLoader(),
                new Class<?>[] { KeycloakSession.class }, (proxy, method, args) -> null);
    }

    private record CustomEventType(String name) implements EventType {

        @Override
        public boolean isSaveByDefault() {
            return true;
        }
    }
}
