package org.keycloak.services.client.scim;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.keycloak.representations.idm.ClientRepresentation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingClientRepresentationTest {

    @Test
    void everyRecordingFieldConstantHasASetterAndEverySetterIsOverridden() {
        Set<String> setters = new TreeSet<>();
        for (Method method : RecordingClientRepresentation.class.getDeclaredMethods()) {
            if (method.getName().startsWith("set") && !Modifier.isPrivate(method.getModifiers())) {
                String property = method.getName().substring(3);
                setters.add(Character.toLowerCase(property.charAt(0)) + property.substring(1));
            }
        }
        Set<String> inherited = new TreeSet<>();
        for (Method method : ClientRepresentation.class.getDeclaredMethods()) {
            if (method.getName().startsWith("set")) {
                String property = method.getName().substring(3);
                inherited.add(Character.toLowerCase(property.charAt(0)) + property.substring(1));
            }
        }
        // setAttributes is not overridden, the attributes are compared with a snapshot
        inherited.remove("attributes");
        assertEquals(inherited, setters);
        Set<String> constants = new TreeSet<>();
        Arrays.stream(RecordingClientRepresentation.class.getDeclaredFields())
                .filter(f -> Modifier.isStatic(f.getModifiers()) && f.getType() == String.class)
                .forEach(f -> {
                    try {
                        f.setAccessible(true);
                        constants.add((String) f.get(null));
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                });
        assertTrue(setters.containsAll(constants));
    }

    @Test
    void recordedWritesAreNotUnsupportedChanges() {
        RecordingClientRepresentation rep = recording(new ClientRepresentation());
        rep.setName("name");
        rep.setRedirectUris(new ArrayList<>(List.of("http://localhost/*")));
        rep.setAttributes(new HashMap<>(Map.of("key", "value")));

        assertTrue(rep.isTouched(RecordingClientRepresentation.NAME));
        assertTrue(rep.unsupportedChanges().isEmpty());
    }

    @Test
    void writesBeforeRecordingStartsAreNotRecorded() {
        ClientRepresentation source = new ClientRepresentation();
        source.setName("name");
        RecordingClientRepresentation rep = RecordingClientRepresentation.copyOf(source);
        rep.setDescription("description");
        rep.startRecording();

        assertFalse(rep.isTouched(RecordingClientRepresentation.DESCRIPTION));
        assertTrue(rep.unsupportedChanges().isEmpty());
    }

    @Test
    void unrecordedWriteIsAnUnsupportedChange() {
        RecordingClientRepresentation rep = recording(new ClientRepresentation());
        rep.setDefaultClientScopes(new ArrayList<>(List.of("email")));

        assertEquals(List.of("defaultClientScopes"), rep.unsupportedChanges());
    }

    @Test
    void unrecordedWriteOfTheExistingValueIsAnUnsupportedChange() {
        RecordingClientRepresentation rep = recording(new ClientRepresentation());
        rep.setDefaultClientScopes(new ArrayList<>());
        rep.setPublicClient(rep.isPublicClient());

        assertEquals(List.of("defaultClientScopes", "publicClient"), rep.unsupportedChanges());
    }

    @Test
    void unrecordedWritesBeforeRecordingStartsAreNotUnsupportedChanges() {
        RecordingClientRepresentation rep = RecordingClientRepresentation.copyOf(new ClientRepresentation());
        rep.setDefaultClientScopes(new ArrayList<>());
        rep.startRecording();

        assertTrue(rep.unsupportedChanges().isEmpty());
    }

    @Test
    void everyUnrecordedSetterIsAnUnsupportedChange() throws Exception {
        Set<String> recorded = new TreeSet<>();
        Arrays.stream(RecordingClientRepresentation.class.getDeclaredFields())
                .filter(f -> Modifier.isStatic(f.getModifiers()) && f.getType() == String.class)
                .forEach(f -> {
                    try {
                        f.setAccessible(true);
                        recorded.add((String) f.get(null));
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                });
        for (Method setter : ClientRepresentation.class.getDeclaredMethods()) {
            String property = setter.getName().length() > 3 ? setter.getName().substring(3) : "";
            property = property.isEmpty() ? property : Character.toLowerCase(property.charAt(0)) + property.substring(1);
            if (!setter.getName().startsWith("set") || recorded.contains(property) || "attributes".equals(property)) {
                continue;
            }
            RecordingClientRepresentation rep = recording(new ClientRepresentation());
            setter.invoke(rep, new Object[] {null});
            assertEquals(List.of(property), rep.unsupportedChanges(), property);
        }
    }

    @Test
    void settingUnrecordedFieldToNullIsAnUnsupportedChange() {
        ClientRepresentation source = new ClientRepresentation();
        source.setProtocolMappers(new ArrayList<>());
        source.setRegisteredNodes(new HashMap<>(Map.of("node", 1)));
        RecordingClientRepresentation rep = recording(source);
        rep.setRegisteredNodes(null);

        assertEquals(List.of("registeredNodes"), rep.unsupportedChanges());
    }

    @Test
    void inPlaceMutationOfUnrecordedCollectionIsAnUnsupportedChange() {
        ClientRepresentation source = new ClientRepresentation();
        source.setRegisteredNodes(new HashMap<>(Map.of("node", 1)));
        RecordingClientRepresentation rep = recording(source);
        rep.getRegisteredNodes().put("other", 2);

        assertEquals(List.of("registeredNodes"), rep.unsupportedChanges());
    }

    private static RecordingClientRepresentation recording(ClientRepresentation source) {
        RecordingClientRepresentation rep = RecordingClientRepresentation.copyOf(source);
        rep.startRecording();
        return rep;
    }
}
