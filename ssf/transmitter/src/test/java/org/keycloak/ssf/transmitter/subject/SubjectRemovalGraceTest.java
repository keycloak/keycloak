package org.keycloak.ssf.transmitter.subject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.common.util.Time;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.UserModel;
import org.keycloak.ssf.subject.SubjectId;
import org.keycloak.ssf.subject.SubjectResolution;
import org.keycloak.ssf.transmitter.resources.RemoveSubjectRequest;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubjectRemovalGraceTest {
    private static final String CLIENT_ID = "receiver";
    private static final String NOTIFY = SsfNotifyAttributes.attributeKey(CLIENT_ID);
    private static final String REMOVED_AT = SsfNotifyAttributes.removedAtKey(CLIENT_ID);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void removingAnUnsubscribedSubjectDoesNotEnableDelivery(boolean organization) {
        Fixture fixture = new Fixture(organization);
        assertEquals(SubjectManagementResult.OK, fixture.remove());
        assertFalse(fixture.attributes.containsKey(REMOVED_AT));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void removingASubscribedSubjectPreservesTheGraceWindow(boolean organization) {
        Fixture fixture = new Fixture(organization);
        fixture.attributes.put(NOTIFY, List.of("true"));
        assertEquals(SubjectManagementResult.OK, fixture.remove());
        assertNotNull(fixture.attributes.get(REMOVED_AT));
        assertFalse(fixture.attributes.containsKey(NOTIFY));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void repeatedRemovalDoesNotExtendTheGraceWindow(boolean organization) {
        Fixture fixture = new Fixture(organization);
        List<String> original = List.of(Long.toString((long) Time.currentTime() - SsfNotifyAttributes.STAMP_GRANULARITY_SECONDS - 1));
        fixture.attributes.put(REMOVED_AT, original);
        assertEquals(SubjectManagementResult.OK, fixture.remove());
        assertEquals(original, fixture.attributes.get(REMOVED_AT));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void explicitlyExcludedSubjectsRemainExcluded(boolean organization) {
        Fixture fixture = new Fixture(organization);
        fixture.attributes.put(NOTIFY, List.of("false"));
        assertEquals(SubjectManagementResult.SUBJECT_NOT_PERMITTED, fixture.remove());
        assertEquals(List.of("false"), fixture.attributes.get(NOTIFY));
        assertFalse(fixture.attributes.containsKey(REMOVED_AT));
    }

    private static class Fixture {
        final Map<String, List<String>> attributes = new HashMap<>();
        final SubjectManagementService service;

        Fixture(boolean organization) {
            SubjectResolution resolution;
            if (organization) {
                OrganizationModel org = mock(OrganizationModel.class);
                when(org.getAttributes()).thenAnswer(invocation -> attributes);
                doAnswer(invocation -> {
                    Map<String, List<String>> updated = invocation.getArgument(0);
                    attributes.clear();
                    attributes.putAll(updated);
                    return null;
                }).when(org).setAttributes(anyMap());
                resolution = new SubjectResolution.Organization(org);
            } else {
                UserModel user = mock(UserModel.class);
                when(user.getFirstAttribute(anyString())).thenAnswer(invocation -> {
                    List<String> values = attributes.get(invocation.getArgument(0));
                    return values == null ? null : values.get(0);
                });
                doAnswer(invocation -> {
                    attributes.put(invocation.getArgument(0), List.of(invocation.getArgument(1, String.class)));
                    return null;
                }).when(user).setSingleAttribute(anyString(), anyString());
                doAnswer(invocation -> {
                    attributes.remove(invocation.getArgument(0));
                    return null;
                }).when(user).removeAttribute(anyString());
                resolution = new SubjectResolution.User(user);
            }
            service = new SubjectManagementService(null) {
                @Override
                protected SubjectManagementResult checkOwnership(String clientId, String streamId) {
                    return null;
                }

                @Override
                protected String resolveClientClientId(String clientUuid) {
                    return CLIENT_ID;
                }

                @Override
                protected SubjectResolution resolveSubject(SubjectId subjectId) {
                    return resolution;
                }
            };
        }

        SubjectManagementResult remove() {
            return service.removeSubject("receiver-uuid", new RemoveSubjectRequest());
        }
    }
}
