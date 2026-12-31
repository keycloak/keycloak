package org.keycloak.ssf.event.token;

import java.util.LinkedHashMap;
import java.util.Map;

import org.keycloak.ssf.subject.OpaqueSubjectId;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class SsfSecurityEventTokenTest {

    /**
     * Compares the serialized form, so a claim that is added later but
     * forgotten in {@link SsfSecurityEventToken#copy()} fails this test
     * as soon as it is set here.
     */
    @Test
    void copy_carriesAllClaims() {
        SsfSecurityEventToken original = token();

        SsfSecurityEventToken copy = original.copy();

        assertNotSame(original, copy);
        assertEquals(JsonSerialization.mapper.valueToTree(original),
                (JsonNode) JsonSerialization.mapper.valueToTree(copy));
        assertSame(original.getSubjectId(), copy.getSubjectId());
    }

    @Test
    void copy_isIndependentOfTheOriginal() {
        SsfSecurityEventToken original = token();
        OpaqueSubjectId originalSubject = (OpaqueSubjectId) original.getSubjectId();

        SsfSecurityEventToken copy = original.copy();
        copy.setSubjectId(new OpaqueSubjectId());
        copy.getEvents().put("urn:example:other-event", Map.of());
        copy.getAud()[0] = "changed";

        assertSame(originalSubject, original.getSubjectId());
        assertEquals(1, original.getEvents().size());
        assertEquals("https://receiver.example.test", original.getAud()[0]);
    }

    private static SsfSecurityEventToken token() {
        OpaqueSubjectId subject = new OpaqueSubjectId();
        subject.setId("subject-1");

        Map<String, Object> events = new LinkedHashMap<>();
        events.put("urn:example:event", Map.of("reason", "test"));

        SsfSecurityEventToken token = new SsfSecurityEventToken();
        token.setJti("jti-1");
        token.setIss("https://kc.example.test/realms/test");
        token.setIat(1700000000);
        token.setAud(new String[]{"https://receiver.example.test"});
        token.setTxn("txn-1");
        token.setEvents(events);
        token.setSubjectId(subject);
        return token;
    }
}
