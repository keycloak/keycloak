package org.keycloak.tests.scim.tck;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.AdminEventRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.scim.client.ResourceFilter;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.protocol.request.PatchRequest;
import org.keycloak.scim.protocol.response.ErrorResponse;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.group.Group;
import org.keycloak.scim.resource.group.Member;
import org.keycloak.scim.resource.user.User;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class GroupTest extends AbstractScimTest {

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @Test
    public void testCreate() {
        Group expected = new Group();
        expected.setDisplayName(KeycloakModelUtils.generateId());
        expected.setExternalId(KeycloakModelUtils.generateId());
        expected = client.groups().create(expected);
        assertNotNull(expected);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.CREATE)
                .resourceType(ResourceType.GROUP)
                .representation(Map.of("displayName", expected.getDisplayName()));

        Group actual = client.groups().get(expected.getId());
        assertNotNull(actual);
        assertEquals(expected.getDisplayName(), actual.getDisplayName());
        assertEquals(expected.getExternalId(), actual.getExternalId());
    }

    @Test
    public void testDelete() {
        Group expected = new Group();
        expected.setDisplayName(KeycloakModelUtils.generateId());
        expected = client.groups().create(expected);
        assertNotNull(expected);
        String id = expected.getId();
        String displayName = expected.getDisplayName();
        adminEvents.clear();

        client.groups().delete(id);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.DELETE)
                .resourceType(ResourceType.GROUP)
                .representation(Map.of("id", id, "displayName", displayName));

        expected = client.groups().get(id);
        assertNull(expected);
    }

    @Test
    public void testUpdate() {
        Group expected = new Group();
        expected.setDisplayName(KeycloakModelUtils.generateId());
        expected = client.groups().create(expected);
        assertNotNull(expected);

        expected = client.groups().get(expected.getId());
        expected.setDisplayName("Updated " + expected.getDisplayName());
        expected.setExternalId(KeycloakModelUtils.generateId());
        adminEvents.clear();
        client.groups().update(expected);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP)
                .representation(Map.of("displayName", expected.getDisplayName()));

        Group actual = client.groups().get(expected.getId());
        assertEquals(expected.getDisplayName(), actual.getDisplayName());
        assertEquals(expected.getExternalId(), actual.getExternalId());
    }

    @Test
    public void testPatch() {
        Group expected = new Group();
        expected.setDisplayName(KeycloakModelUtils.generateId());
        expected = client.groups().create(expected);
        assertNotNull(expected);

        expected = client.groups().get(expected.getId());
        expected.setDisplayName("Updated " + expected.getDisplayName());
        adminEvents.clear();
        client.groups().patch(expected.getId(), PatchRequest.create()
                .replace("displayName", expected.getDisplayName())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP)
                .representation(Map.of("displayName", expected.getDisplayName()));

        Group actual = client.groups().get(expected.getId());
        assertEquals(expected.getDisplayName(), actual.getDisplayName());
    }

    @Test
    public void testPatchImmutableAttribute() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group.setExternalId(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String originalExternalId = group.getExternalId();
        adminEvents.clear();

        // PATCH replace on immutable externalId should fail
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .replace("externalId", "new-value")
                    .build());
            fail("should fail because externalId is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
            assertTrue(error.getDetail().contains("externalId"));
        }

        // PATCH add on immutable externalId should fail
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .add("externalId", "new-value")
                    .build());
            fail("should fail because externalId is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }

        // PATCH remove on immutable externalId should fail
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("externalId")
                    .build());
            fail("should fail because externalId is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }

        // verify externalId was not changed
        Group actual = client.groups().get(group.getId());
        assertEquals(originalExternalId, actual.getExternalId());
    }

    @Test
    public void testPatchInitializeImmutableAttribute() {
        // create a group without externalId
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        assertNull(group.getExternalId());
        adminEvents.clear();

        // PATCH add on unset immutable externalId should succeed (RFC 7644 §3.5.2)
        String externalId = KeycloakModelUtils.generateId();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("externalId", externalId)
                .build());
        Group actual = client.groups().get(group.getId());
        assertEquals(externalId, actual.getExternalId());

        // subsequent PATCH on the now-set externalId should fail
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .add("externalId", "another-value")
                    .build());
            fail("should fail because externalId is already set and immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }

        // verify externalId was not changed
        actual = client.groups().get(group.getId());
        assertEquals(externalId, actual.getExternalId());
    }

    @Test
    public void testPatchReplaceInitializeImmutableAttribute() {
        // create a group without externalId
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        assertNull(group.getExternalId());
        adminEvents.clear();

        // PATCH replace on unset immutable externalId should succeed (RFC 7644 §3.5.2)
        String externalId = KeycloakModelUtils.generateId();
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("externalId", externalId)
                .build());
        Group actual = client.groups().get(group.getId());
        assertEquals(externalId, actual.getExternalId());
    }

    @Test
    public void testPatchImmutableMetaCreated() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .replace("meta.created", "2020-01-01T00:00:00Z")
                    .build());
            fail("should fail because meta.created is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }
    }

    @Test
    public void testUpdateImmutableAttribute() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group.setExternalId(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String originalExternalId = group.getExternalId();
        adminEvents.clear();

        // PUT with a changed externalId should fail because it is immutable
        group.setExternalId("changed-" + originalExternalId);
        try {
            client.groups().update(group);
            fail("should fail because externalId is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
            assertTrue(error.getDetail().contains("externalId"));
        }

        // verify externalId was not changed
        Group actual = client.groups().get(group.getId());
        assertEquals(originalExternalId, actual.getExternalId());
    }

    @Test
    public void testUpdateUnchangedImmutableAttribute() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group.setExternalId(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        // PUT round-trip that resubmits the same externalId and meta.created should succeed (RFC 7644 §3.5.1)
        group = client.groups().get(group.getId());
        group.setDisplayName("Updated " + group.getDisplayName());
        client.groups().update(group);

        Group actual = client.groups().get(group.getId());
        assertEquals(group.getDisplayName(), actual.getDisplayName());
        assertEquals(group.getExternalId(), actual.getExternalId());
    }

    @Test
    public void testUpdateInitializeImmutableAttribute() {
        // create a group without externalId
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        assertNull(group.getExternalId());
        adminEvents.clear();

        // PUT initializing a previously-unset externalId should succeed (RFC 7644 §3.5.1)
        String externalId = KeycloakModelUtils.generateId();
        group.setExternalId(externalId);
        client.groups().update(group);

        Group actual = client.groups().get(group.getId());
        assertEquals(externalId, actual.getExternalId());
    }

    @Test
    public void testUpdateImmutableMetaCreated() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        group = client.groups().get(group.getId());
        group.getMeta().setCreated(Instant.EPOCH.toString());
        try {
            client.groups().update(group);
            fail("should fail because meta.created is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }
    }

    @Test
    public void testMetaLocationUrl() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String id = group.getId();

        // location from create response should end with /Groups/{id}
        assertNotNull(group.getMeta());
        assertTrue(group.getMeta().getLocation().endsWith("/Groups/" + id),
                "Create location should end with /Groups/" + id + " but was: " + group.getMeta().getLocation());
        assertFalse(group.getMeta().getLocation().contains(id + "/" + id),
                "Create location should not contain duplicated ID: " + group.getMeta().getLocation());

        // location from single-resource GET should also be correct
        Group fetched = client.groups().get(id);
        assertNotNull(fetched.getMeta());
        assertTrue(fetched.getMeta().getLocation().endsWith("/Groups/" + id),
                "GET location should end with /Groups/" + id + " but was: " + fetched.getMeta().getLocation());
        assertFalse(fetched.getMeta().getLocation().contains(id + "/" + id),
                "GET location should not contain duplicated ID: " + fetched.getMeta().getLocation());

        // location from list response should match
        String filter = ResourceFilter.filter().eq("displayName", group.getDisplayName()).build();
        ListResponse<Group> response = client.groups().getAll(filter);
        assertFalse(response.getResources().isEmpty());
        Group listed = response.getResources().get(0);
        assertNotNull(listed.getMeta());
        assertTrue(listed.getMeta().getLocation().endsWith("/Groups/" + id),
                "List location should end with /Groups/" + id + " but was: " + listed.getMeta().getLocation());

        // all three locations should be equal
        assertEquals(group.getMeta().getLocation(), fetched.getMeta().getLocation());
        assertEquals(group.getMeta().getLocation(), listed.getMeta().getLocation());
    }

    @Test
    public void testMetaTimestamps() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        Group afterCreate = client.groups().get(group.getId());
        assertNotNull(afterCreate.getMeta());
        assertNotNull(afterCreate.getMeta().getCreated());
        assertNotNull(afterCreate.getMeta().getLastModified());

        Instant createdTimestamp = Instant.parse(afterCreate.getMeta().getCreated());
        Instant lastModifiedAfterCreate = Instant.parse(afterCreate.getMeta().getLastModified());

        // after create, lastModified should be >= created
        assertThat(lastModifiedAfterCreate, greaterThanOrEqualTo(createdTimestamp));

        // update the group
        afterCreate.setDisplayName("Updated " + afterCreate.getDisplayName());
        client.groups().update(afterCreate);
        Group afterUpdate = client.groups().get(afterCreate.getId());

        Instant createdAfterUpdate = Instant.parse(afterUpdate.getMeta().getCreated());
        Instant lastModifiedAfterUpdate = Instant.parse(afterUpdate.getMeta().getLastModified());

        // created should not change after update
        assertEquals(createdTimestamp, createdAfterUpdate);
        // lastModified should be >= created after update
        assertThat(lastModifiedAfterUpdate, greaterThanOrEqualTo(createdAfterUpdate));
        // lastModified should have advanced after update
        assertThat(lastModifiedAfterUpdate, greaterThanOrEqualTo(lastModifiedAfterCreate));
    }


    @Test
    public void testPatchUpdatesMetaTimestamps() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        User user = createScimUser();

        Instant lastModifiedBeforePatch = Instant.parse(group.getMeta().getLastModified());

        timeOffSet.set(10);
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", "[{\"value\":\"" + user.getId() + "\"}]").build());

        Group afterPatch = client.groups().get(group.getId(), List.of("displayName", "members"));
        assertEquals(1, afterPatch.getMembers().size());
        assertMember(afterPatch.getMembers(), user.getId(), user.getUserName());
        assertEquals(group.getMeta().getCreated(), afterPatch.getMeta().getCreated());
        assertThat(Instant.parse(afterPatch.getMeta().getLastModified()), greaterThan(lastModifiedBeforePatch));

        String filter = ResourceFilter.filter().eq("displayName", afterPatch.getDisplayName()).and()
                .gt("meta.lastModified", lastModifiedBeforePatch.toString()).build();
        ListResponse<Group> response = client.groups().getAll(filter);
        assertEquals(1, response.getTotalResults());
        assertEquals(group.getId(), response.getResources().get(0).getId());
        assertEquals(afterPatch.getMeta().getLastModified(), response.getResources().get(0).getMeta().getLastModified());
    }

    @Test
    public void testGetWithAttributes() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // Request only displayName
        Group actual = client.groups().get(group.getId(), List.of("displayName"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(group.getDisplayName(), actual.getDisplayName());
    }

    @Test
    public void testGetWithExcludedAttributes() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // Exclude displayName
        Group actual = client.groups().get(group.getId(), null, List.of("displayName"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNull(actual.getDisplayName());
    }

    @Test
    public void testGetExisting() {
        GroupRepresentation rep = new GroupRepresentation();
        rep.setName(KeycloakModelUtils.generateId());
        realm.admin().groups().add(rep).close();
        rep = realm.admin().groups().groups(rep.getName(), -1, -1).get(0);

        Group group = client.groups().get(rep.getId());
        assertNotNull(group);
        assertEquals(rep.getName(), group.getDisplayName());
    }

    @Test
    public void testSearchByExternalId() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group.setExternalId(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        Group group2 = new Group();
        group2.setDisplayName(KeycloakModelUtils.generateId());
        group2.setExternalId(KeycloakModelUtils.generateId());
        group2 = client.groups().create(group2);

        String filter = ResourceFilter.filter().eq("externalId", group.getExternalId()).build();
        ListResponse<Group> response = client.groups().getAll(filter);
        assertFalse(response.getResources().isEmpty());
        assertThat(response.getTotalResults(), is(1));
        assertThat(response.getResources().get(0).getExternalId(), is(group.getExternalId()));

        filter = ResourceFilter.filter().eq("externalId", group2.getExternalId()).build();
        response = client.groups().getAll(filter);
        assertFalse(response.getResources().isEmpty());
        assertThat(response.getTotalResults(), is(1));
        assertThat(response.getResources().get(0).getExternalId(), is(group2.getExternalId()));
    }

    @Test
    public void testCreateDuplicate() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        client.groups().create(group);

        try {
            client.groups().create(group);
            fail("should fail because of duplicate group");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(409, error.getStatusInt());
            assertEquals("uniqueness", error.getScimType());
            assertNotNull(error.getDetail());
        }
    }

    @Test
    public void testGroupMembershipAdminEvents() {
        User userA = createScimUser();
        User userB = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        // adding two new members produces the generic PATCH event followed by one GROUP_MEMBERSHIP CREATE event per member
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertMembershipEvents(OperationType.CREATE, group, userA, userB);
        assertNull(adminEvents.poll());

        // re-adding an already existing member is a no-op: no GROUP_MEMBERSHIP event should be emitted
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertNull(adminEvents.poll());

        // removing a member produces the generic PATCH event followed by a GROUP_MEMBERSHIP DELETE event
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + userA.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertMembershipEvent(adminEvents.poll(), OperationType.DELETE, group, userA);
        assertNull(adminEvents.poll());

        // removing a user that is not a member is a no-op: no GROUP_MEMBERSHIP event should be emitted
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + userA.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testGroupMembers() {
        // create users via SCIM
        User userA = createScimUser();
        User userB = createScimUser();
        User userC = createScimUser();

        // create a group via SCIM
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        // initially no members
        Group fetched = client.groups().get(group.getId());
        assertNotNull(fetched);
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());

        // PATCH add two members
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"), null);
        assertNotNull(fetched.getMembers());
        assertEquals(2, fetched.getMembers().size());
        assertMember(fetched.getMembers(), userA.getId(), userA.getUserName());
        assertMember(fetched.getMembers(), userB.getId(), userB.getUserName());

        // PATCH add a third member
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userC.getId())
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"), null);
        assertNotNull(fetched.getMembers());
        assertEquals(3, fetched.getMembers().size());
        assertMember(fetched.getMembers(), userC.getId(), userC.getUserName());

        // PATCH remove one member using value path filter
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + userB.getId() + "\"]")
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"), null);
        assertNotNull(fetched.getMembers());
        assertEquals(2, fetched.getMembers().size());
        assertMember(fetched.getMembers(), userA.getId(), userA.getUserName());
        assertMember(fetched.getMembers(), userC.getId(), userC.getUserName());

        // capture groupId for use in lambdas
        String groupId = group.getId();

        // verify user's groups reflect the membership (bi-directional)
        User fetchedUserA = client.users().get(userA.getId(), List.of("groups"));
        assertNotNull(fetchedUserA.getGroups());
        assertTrue(fetchedUserA.getGroups().stream().anyMatch(g -> g.getValue().equals(groupId)));

        User fetchedUserB = client.users().get(userB.getId(), List.of("groups"));
        assertTrue(fetchedUserB.getGroups() == null || fetchedUserB.getGroups().stream().noneMatch(g -> g.getValue().equals(groupId)));

        // filter groups by members.value
        String filter = ResourceFilter.filter().eq("members.value", userA.getId()).build();
        ListResponse<Group> response = client.groups().getAll(filter);
        assertFalse(response.getResources().isEmpty());
        assertTrue(response.getResources().stream().anyMatch(g -> g.getId().equals(groupId)));

        filter = ResourceFilter.filter().eq("members.value", userB.getId()).build();
        response = client.groups().getAll(filter);
        assertTrue(response.getResources().isEmpty() || response.getResources().stream().noneMatch(g -> g.getId().equals(groupId)));

        // PATCH remove all remaining members
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + userA.getId() + "\"]")
                .remove("members[value eq \"" + userC.getId() + "\"]")
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());

        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .add("members", userC.getId())
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(3, fetched.getMembers().size());

        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members[value eq \"" + userA.getId() + "\" or value eq \"" + userC.getId() + "\"]")
                .build());
        fetched = client.groups().get(group.getId(), List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(1, fetched.getMembers().size());
        assertMember(fetched.getMembers(), userB.getId(), userB.getUserName());
    }

    @Test
    public void testGroupMembersFilterByDisplayRejected() {
        // create users via SCIM
        User userA = createScimUser();

        // create a group
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // add member
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());

        // PATCH remove member with display sub-attribute (not supported - only value is supported)
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("members[display eq \"" + userA.getUserName() + "\"]")
                    .build());
            fail("Should have thrown an exception - only 'value' sub-attribute is supported for members filtering");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "Filtering members by non-value sub-attributes should return 400, got " + error.getStatusInt());
            assertTrue(error.getDetail().contains("Only value sub-attribute is supported for filtering complex multivalued attributes, got: display"),
                    "Error should mention only 'value' sub-attribute is supported, got: " + error.getDetail());
        }
    }

    @Test
    public void testGroupMembersFilterByAndOperatorRejected() {
        // create users via SCIM
        User userA = createScimUser();

        // create a group
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // add member
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());

        // PATCH remove using AND filter - should fail (AND is not supported for multivalued attributes)
        // AND is not supported because filtering is restricted to 'value' sub-attribute only,
        // making AND filters like "value eq id1 and value eq id2" semantically invalid
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("members[value eq \"" + userA.getId() + "\" and value eq \"other-id\"]")
                    .build());
            fail("Should have thrown an exception - AND operator is not supported for multivalued attributes");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "AND operator on multivalued attributes should return 400, got " + error.getStatusInt());
            assertTrue(error.getDetail().contains("and operator is not supported for multivalued or non-complex attributes"),
                    "Error should mention AND operator not supported, got: " + error.getDetail());
        }
    }

    @Test
    public void testSimpleAttributeFilterWithAndOperatorRejected() {
        // create a group
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // PATCH using AND filter on simple single-valued attribute (displayName)
        // Should fail with 400, not 500 (NPE from visitComparisonExpression returning null)
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("displayName[value eq \"" + group.getDisplayName() + "\" and value eq \"other\"]")
                    .build());
            fail("Should have thrown an exception for AND on simple attribute");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "AND operator on simple single-valued attributes should return 400, not 500 (NPE), got " + error.getStatusInt());
        }
    }

    @Test
    public void testSimpleAttributeFilterWithOrOperatorRejected() {
        // create a group
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        // PATCH using OR filter on simple single-valued attribute (displayName)
        // Should fail with 400, not 500 (NPE from flattenIntoArray on a null node)
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("displayName[value eq \"" + group.getDisplayName() + "\" or value eq \"other\"]")
                    .build());
            fail("Should have thrown an exception for OR on simple attribute");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "OR operator on simple single-valued attributes should return 400, not 500 (NPE), got " + error.getStatusInt());
        }
    }

    @Test
    public void testGroupFilterMembersConjunctionAndNegation() {
        // Regression test for https://github.com/keycloak/keycloak/issues/51805: JOIN-based predicate
        // generation for the "members" relation could not correctly express conjunction across
        // independent values, nor negation (NOT was applied per joined row instead of per resource).
        User userA = createScimUser();
        User userB = createScimUser();

        Group groupA = new Group();
        groupA.setDisplayName(KeycloakModelUtils.generateId());
        groupA = client.groups().create(groupA);

        Group groupB = new Group();
        groupB.setDisplayName(KeycloakModelUtils.generateId());
        groupB = client.groups().create(groupB);
        adminEvents.clear();

        client.groups().patch(groupA.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());
        client.groups().patch(groupB.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());

        Group emptyGroup = new Group();
        emptyGroup.setDisplayName(KeycloakModelUtils.generateId());
        emptyGroup = client.groups().create(emptyGroup);
        String emptyGroupId = emptyGroup.getId();

        // conjunction: groupB has BOTH userA and userB as members
        String filter = ResourceFilter.filter()
                .eq("members.value", userA.getId())
                .and()
                .eq("members.value", userB.getId())
                .build();
        ListResponse<Group> response = client.groups().getAll(filter);
        String groupBId = groupB.getId();
        assertTrue(response.getResources().stream().anyMatch(g -> g.getId().equals(groupBId)));
        String groupAId = groupA.getId();
        assertFalse(response.getResources().stream().anyMatch(g -> g.getId().equals(groupAId)));

        // negation: groupB DOES have userA as a member, so negating that eq must not match it, while a group
        // with no members at all must still match the negated filter
        filter = ResourceFilter.filter().not().lparen().eq("members.value", userA.getId()).rparen().build();
        response = client.groups().getAll(filter);
        assertFalse(response.getResources().stream().anyMatch(g -> g.getId().equals(groupBId)));
        assertTrue(response.getResources().stream().anyMatch(g -> g.getId().equals(emptyGroupId)));
    }

    @Test
    public void testGroupMembersOnCreate() {
        // create users via SCIM
        User userA = createScimUser();
        User userB = createScimUser();

        // create a group with members set in the initial representation
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group.addMember(userA.getId());
        group.addMember(userB.getId());

        try {
            client.groups().create(group);
            fail("Should have thrown an exception");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals("Managing members on updates are not supported", error.getDetail());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testGroupMembersReplace(boolean emptyMembers) {
        // create users via SCIM
        User userA = createScimUser();
        User userB = createScimUser();
        User userC = createScimUser();

        // create a group and add initial members
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());

        // PUT update: replace members with a different or empty set
        Group toUpdate = client.groups().get(group.getId());
        toUpdate.setMembers(new ArrayList<>());
        if (!emptyMembers) {
            toUpdate.addMember(userC.getId());
        }
        try {
            client.groups().update(toUpdate);
            fail("Should have thrown an exception");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(Status.BAD_REQUEST.getStatusCode(), error.getStatusInt());
            assertEquals("Managing members on updates is not supported", error.getDetail());
        }
    }

    @Test
    public void testPatchRemoveMembersByValue() {
        // Microsoft Entra ID removes members with "path": "members" and the members to remove in "value"
        User userA = createScimUser();
        User userB = createScimUser();
        User userC = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", "[{\"value\":\"" + userA.getId() + "\"},{\"value\":\"" + userB.getId() + "\"},{\"value\":\"" + userC.getId() + "\"}]")
                .build());
        adminEvents.clear();

        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members", "[{\"$ref\":null,\"value\":\"" + userA.getId() + "\"}]")
                .build());
        assertEquals(List.of(userB.getId(), userC.getId()).stream().sorted().toList(), getMemberIds(group.getId()));
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertMembershipEvent(adminEvents.poll(), OperationType.DELETE, group, userA);
        assertNull(adminEvents.poll());

        // removing a user that is no longer a member succeeds and changes nothing, as with a filtered remove
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members", "[{\"value\":\"" + userA.getId() + "\"}]")
                .build());
        assertEquals(2, getMemberIds(group.getId()).size());
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertNull(adminEvents.poll());

        // removing the last members leaves the group empty
        client.groups().patch(group.getId(), PatchRequest.create()
                .remove("members", "[{\"value\":\"" + userB.getId() + "\"},{\"value\":\"" + userC.getId() + "\"}]")
                .build());
        assertTrue(getMemberIds(group.getId()).isEmpty());
    }

    @Test
    public void testPatchRemoveMembersByValueWithUnknownUserRemovesNobody() {
        User userA = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        client.groups().patch(groupId, PatchRequest.create().add("members", userA.getId()).build());

        String unknownId = KeycloakModelUtils.generateId();
        assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create()
                .remove("members", "[{\"value\":\"" + userA.getId() + "\"},{\"value\":\"" + unknownId + "\"}]")
                .build()), "User with id " + unknownId + " not found");
        assertEquals(List.of(userA.getId()), getMemberIds(groupId));
    }

    @Test
    public void testPatchRemoveMembersByValueRejectsInvalidTargets() {
        User userA = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        client.groups().patch(groupId, PatchRequest.create().add("members", userA.getId()).build());

        // a member entry without a value
        assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create().remove("members", "[{\"display\":\"someone\"}]").build()),
                "Member value is required");
        // a filter and a value together
        assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create()
                        .remove("members[value eq \"" + userA.getId() + "\"]", "[{\"value\":\"" + userA.getId() + "\"}]").build()),
                "Patch operation remove cannot have both a filter in the path and a value");

        assertEquals(List.of(userA.getId()), getMemberIds(groupId));
    }

    @Test
    public void testPatchMembersRejectsEntriesThatAreNotObjects() {
        User userA = createScimUser();
        User userB = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        client.groups().patch(groupId, PatchRequest.create().add("members", userA.getId()).build());

        // add and remove reject the same malformed entries with 400 instead of failing with 500
        for (String value : List.of("[null]", "[\"" + userB.getId() + "\"]")) {
            assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create().add("members", value).build()),
                    "Each entry of members must be an object");
        }
        for (String value : List.of("[null]", "[\"" + userA.getId() + "\"]")) {
            assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create().remove("members", value).build()),
                    "Each entry of members must be an object");
        }

        assertEquals(List.of(userA.getId()), getMemberIds(groupId));
    }

    @Test
    public void testPatchMembersWithPathInAnotherCase() {
        // attribute names are case insensitive (RFC 7643, section 2.1), so "Members" with one member object works as "members" does
        User userA = createScimUser();
        User userB = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        client.groups().patch(groupId, PatchRequest.create().add("members", userA.getId()).build());

        client.groups().patch(groupId, PatchRequest.create().remove("Members", "{\"value\":\"" + userA.getId() + "\"}").build());
        assertTrue(getMemberIds(groupId).isEmpty());

        client.groups().patch(groupId, PatchRequest.create().add("Members", "{\"value\":\"" + userB.getId() + "\"}").build());
        assertEquals(List.of(userB.getId()), getMemberIds(groupId));
    }

    @Test
    public void testPatchMembersRejectsEntriesWithAnInvalidValue() {
        User userA = createScimUser();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        String groupId = group.getId();
        client.groups().patch(groupId, PatchRequest.create().add("members", userA.getId()).build());

        // remove and add reject an id that is not a string, such as an object, with 400 instead of failing with 500
        for (String value : List.of("[{\"value\":{}}]", "{\"value\":{}}")) {
            assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create().remove("members", value).build()),
                    "Invalid value for members");
            assertBadRequest(() -> client.groups().patch(groupId, PatchRequest.create().add("members", value).build()),
                    "Invalid value for members");
        }

        assertEquals(List.of(userA.getId()), getMemberIds(groupId));
    }

    @Test
    public void testQueryGroupsExcludesOrganizationGroup() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        Group expected = new Group();
        expected.setDisplayName(KeycloakModelUtils.generateId());
        expected = client.groups().create(expected);
        String expectedId = expected.getId();

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.organizations().get(orgRep.getId()).delete().close());

        GroupRepresentation group = new GroupRepresentation();
        group.setName(KeycloakModelUtils.generateId());
        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());
        try (Response response = orgResource.groups().addTopLevelGroup(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }
        String organizationGroupId = group.getId();

        ListResponse<Group> groups = client.groups().getAll("displayName pr");
        assertTrue(groups.getResources().stream().anyMatch(g -> expectedId.equals(g.getId())));
        assertTrue(groups.getResources().stream().noneMatch(g -> organizationGroupId.equals(g.getId())));

        assertNull(client.groups().get(group.getId()));
    }

    @Test
    public void testOrganizationGroupMembersNotManagedViaScim() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> {
            realm.organizations().get(orgRep.getId()).delete().close();
        });

        GroupRepresentation group = new GroupRepresentation();
        group.setName(KeycloakModelUtils.generateId());
        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());
        try (Response response = orgResource.groups().addTopLevelGroup(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }

        try {
            User userA = createScimUser();
            client.groups().patch(group.getId(), PatchRequest.create()
                    .add("members", userA.getId())
                    .build());
            fail("Should have thrown an exception when managing organization group via SCIM");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals("Resource not found with id " + group.getId(), error.getDetail());
        }
    }

    @Test
    public void testOrganizationSubGroupNotManagedViaScim() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.organizations().get(orgRep.getId()).delete().close());

        GroupRepresentation orgGroup = new GroupRepresentation();
        orgGroup.setName(KeycloakModelUtils.generateId());
        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());
        try (Response response = orgResource.groups().addTopLevelGroup(orgGroup)) {
            orgGroup.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation child = new GroupRepresentation();
        child.setName(KeycloakModelUtils.generateId());
        try (Response response = realm.admin().organizations().get(orgRep.getId()).groups().group(orgGroup.getId()).addSubGroup(child)) {
            child.setId(ApiUtil.getCreatedId(response));
        }

        // child of org group should be excluded from listing
        ListResponse<Group> groups = client.groups().getAll("displayName pr");
        assertTrue(groups.getResources().stream().noneMatch(g -> child.getId().equals(g.getId())));

        // direct GET by ID should not return the child
        assertNull(client.groups().get(child.getId()));

        // direct UPDATE should fail
        Group update = new Group();
        update.setId(child.getId());
        update.setDisplayName("hijacked");
        try {
            client.groups().update(child.getId(), update);
            fail("Should not be able to update a subgroup of an organization group via SCIM");
        } catch (ScimClientException e) {
            assertEquals(404, e.getError().getStatusInt());
        }

        // direct PATCH should fail
        try {
            client.groups().patch(child.getId(), PatchRequest.create()
                    .replace("displayName", "hijacked")
                    .build());
            fail("Should not be able to patch a subgroup of an organization group via SCIM");
        } catch (ScimClientException e) {
            assertEquals(404, e.getError().getStatusInt());
        }

        // direct DELETE should fail
        try {
            client.groups().delete(child.getId());
            fail("Should not be able to delete a subgroup of an organization group via SCIM");
        } catch (ScimClientException e) {
            assertEquals(404, e.getError().getStatusInt());
        }

        // membership operations on the child should also fail
        try {
            User user = createScimUser();
            client.groups().patch(child.getId(), PatchRequest.create()
                    .add("members", user.getId())
                    .build());
            fail("Should not be able to add members to a subgroup of an organization group via SCIM");
        } catch (ScimClientException e) {
            assertEquals(404, e.getError().getStatusInt());
        }
    }

    @Test
    public void testUserGroupsAttributeExcludesOrganizationGroups() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        // create an organization with a group and a child under it
        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.organizations().get(orgRep.getId()).delete().close());

        GroupRepresentation orgGroup = new GroupRepresentation();
        orgGroup.setName(KeycloakModelUtils.generateId());
        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());
        try (Response response = orgResource.groups().addTopLevelGroup(orgGroup)) {
            orgGroup.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation orgChildGroup = new GroupRepresentation();
        orgChildGroup.setName(KeycloakModelUtils.generateId());
        try (Response response = realm.admin().organizations().get(orgRep.getId()).groups().group(orgGroup.getId()).addSubGroup(orgChildGroup)) {
            orgChildGroup.setId(ApiUtil.getCreatedId(response));
        }

        // create a regular REALM group
        Group realmGroup = new Group();
        realmGroup.setDisplayName(KeycloakModelUtils.generateId());
        realmGroup = client.groups().create(realmGroup);
        adminEvents.clear();

        // create a user, add to realm group, then add as org member and assign to org groups
        User user = createScimUser();
        realm.admin().users().get(user.getId()).joinGroup(realmGroup.getId());
        orgResource.members().addMember(user.getId()).close();
        orgResource.groups().group(orgGroup.getId()).addMember(user.getId());
        orgResource.groups().group(orgChildGroup.getId()).addMember(user.getId());

        // fetch the user via SCIM requesting the groups attribute
        User fetched = client.users().get(user.getId(), List.of("groups"));
        assertNotNull(fetched.getGroups());

        List<String> returnedGroupIds = fetched.getGroups().stream()
                .map(g -> g.getValue())
                .toList();

        // only the regular REALM group should be present
        assertTrue(returnedGroupIds.contains(realmGroup.getId()));
        assertFalse(returnedGroupIds.contains(orgGroup.getId()));
        assertFalse(returnedGroupIds.contains(orgChildGroup.getId()));
    }

    private static void assertMember(List<Member> members, String userId, String userName) {
        assertTrue(members.stream().anyMatch(m ->
                userId.equals(m.getValue())
                        && userName.equals(m.getDisplay())
                        && "User".equals(m.getType())
        ), "Expected member with userId=" + userId + " and userName=" + userName);
    }

    private static void assertMembershipEvent(AdminEventRepresentation event, OperationType operationType, Group group, User user) {
        // the representation is built via ModelToRepresentation.toRepresentation(GroupModel, boolean), i.e. the Admin
        // API's GroupRepresentation (field "name"), not the SCIM Group representation (field "displayName")
        AdminEventAssertion.assertSuccess(event)
                .operationType(operationType)
                .resourceType(ResourceType.GROUP_MEMBERSHIP)
                .resourcePath("scim/v2/Groups/" + group.getId() + "/" + user.getId())
                .representation(Map.of("id", group.getId(), "name", group.getDisplayName()));
        Map<String, String> expectedDetails = user.getEmail() != null
                ? Map.of(UserModel.USERNAME, user.getUserName(), UserModel.EMAIL, user.getEmail())
                : Map.of(UserModel.USERNAME, user.getUserName());
        assertThat(event.getDetails(), is(equalTo(expectedDetails)));
    }

    private void assertReplaceMembershipEvents(Group group, List<User> removed, List<User> added) {
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        List<AdminEventRepresentation> events = new ArrayList<>();
        for (int i = 0; i < removed.size() + added.size(); i++) {
            events.add(adminEvents.poll());
        }
        for (User user : removed) {
            assertMembershipEvent(takeMembershipEvent(events, user.getId()), OperationType.DELETE, group, user);
        }
        for (User user : added) {
            assertMembershipEvent(takeMembershipEvent(events, user.getId()), OperationType.CREATE, group, user);
        }
        assertTrue(events.isEmpty());
        assertNull(adminEvents.poll());
    }

    private static AdminEventRepresentation takeMembershipEvent(List<AdminEventRepresentation> events, String userId) {
        String resourcePathSuffix = "/" + userId;
        AdminEventRepresentation event = events.stream()
                .filter(e -> e.getResourcePath().endsWith(resourcePathSuffix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No membership event found for user " + userId));
        events.remove(event);
        return event;
    }

    private void assertScimMembers(String groupId, User... users) {
        Group fetched = client.groups().get(groupId, List.of("members"));
        assertNotNull(fetched.getMembers());
        assertEquals(users.length, fetched.getMembers().size());
        for (User user : users) {
            assertMember(fetched.getMembers(), user.getId(), user.getUserName());
        }
    }

    private String createServiceAccount(String clientId) {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());
        return realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
    }

    private Group createEmptyGroup() {
        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        return client.groups().create(group);
    }

    private static String membersJson(String... userIds) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < userIds.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append("{\"value\":\"").append(userIds[i]).append("\"}");
        }
        return builder.append(']').toString();
    }

    private static List<String> sortedIds(String... ids) {
        List<String> sorted = new ArrayList<>(List.of(ids));
        sorted.sort(null);
        return sorted;
    }

    /**
     * Asserts a GROUP_MEMBERSHIP event was emitted for each of the given {@code users}, matching each event to its
     * corresponding user by resource path rather than by polling order: multivalued PATCH values are materialized
     * as a {@code Set} internally, so events for a single request are not guaranteed to be emitted in request order.
     */
    private void assertMembershipEvents(OperationType operationType, Group group, User... users) {
        List<AdminEventRepresentation> events = new ArrayList<>();
        for (int i = 0; i < users.length; i++) {
            events.add(adminEvents.poll());
        }
        for (User user : users) {
            String resourcePathSuffix = "/" + user.getId();
            AdminEventRepresentation event = events.stream()
                    .filter(e -> e.getResourcePath().endsWith(resourcePathSuffix))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No membership event found for user " + user.getId()));
            events.remove(event);
            assertMembershipEvent(event, operationType, group, user);
        }
    }

    @Test
    public void testGroupMembershipAdminEventNotEmittedForInheritedSubgroupMembership() {
        // parent group managed via SCIM, subgroup created via the admin client (subgroups are not exposed via SCIM)
        Group parent = new Group();
        parent.setDisplayName(KeycloakModelUtils.generateId());
        parent = client.groups().create(parent);

        GroupRepresentation subGroupRep = new GroupRepresentation();
        subGroupRep.setName(KeycloakModelUtils.generateId());
        String subGroupId;
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(subGroupRep)) {
            subGroupId = ApiUtil.getCreatedId(response);
        }

        User user = createScimUser();
        realm.admin().users().get(user.getId()).joinGroup(subGroupId);
        adminEvents.clear();

        // user.isMemberOf(parent) would return true here (inherited via the subgroup), but the user is not a
        // direct member of the parent group, so leaveGroup(parent) is a no-op and no membership event should fire
        client.groups().patch(parent.getId(), PatchRequest.create()
                .remove("members[value eq \"" + user.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testGroupMembershipAdminEventDoesNotLeakDetailsAcrossMembers() {
        User userWithEmail = createScimUser();
        User userWithoutEmail = createScimUserWithoutEmail();

        Group group = new Group();
        group.setDisplayName(KeycloakModelUtils.generateId());
        group = client.groups().create(group);
        adminEvents.clear();

        // userWithEmail is added first so its EMAIL detail must not leak into userWithoutEmail's event
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userWithEmail.getId())
                .add("members", userWithoutEmail.getId())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertMembershipEvents(OperationType.CREATE, group, userWithEmail, userWithoutEmail);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testCannotCreateGroupWithServiceAccountMember() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-create-group-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();

        // Try to create a group with service account in members
        Group newGroup = new Group();
        newGroup.setDisplayName("test-sa-group-" + KeycloakModelUtils.generateId());
        newGroup.addMember(serviceAccountUserId);

        try {
            client.groups().create(newGroup);
            fail("Should not be able to create group with service account member");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCanRemoveRegularMemberWhenServiceAccountIsAlsoMember() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-remove-regular-test-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        User regularUser = createScimUser();
        Group group = new Group();
        group.setDisplayName("test-group-" + KeycloakModelUtils.generateId());
        group = client.groups().create(group);

        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();

        // Add both service account and regular user to group via Admin API
        realm.admin().users().get(serviceAccountUserId).joinGroup(group.getId());
        realm.admin().users().get(regularUser.getId()).joinGroup(group.getId());

        // Verify regular user is removed from group
        Group updated = client.groups().get(group.getId(), List.of("members"), null);
        assertNotNull(updated.getMembers(), "Members list should not be null");
        assertEquals(1, updated.getMembers().size());
        assertTrue(updated.getMembers().stream().anyMatch(m -> regularUser.getId().equals(m.getValue())), "Regular user should be in group");


        // Should be able to remove the regular user even though service account is in the group
        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .remove("members[value eq \"" + regularUser.getId() + "\"]")
                    .build());
        } catch (ScimClientException sce) {
            fail("Should be able to remove regular member even when service account is in the group: " + sce.getError().getDetail());
        }

        // Verify regular user is removed from group
        updated = client.groups().get(group.getId(), List.of("members"), null);
        assertNull(updated.getMembers(), "Members list should be null");

        // Verify service account is still in the group (using Admin API, since SCIM filters them out)
        List<String> groupIds = Optional.ofNullable(realm.admin().users().get(serviceAccountUserId).groups()).orElse(List.of()).stream().map(GroupRepresentation::getId).toList();
        assertTrue(groupIds.contains(group.getId()), "Service account should still be in group");
    }

    @Test
    public void testPatchReplaceMembers() {
        User userA = createScimUser();
        User userB = createScimUser();
        User userC = createScimUser();
        Group group = createEmptyGroup();

        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());
        adminEvents.clear();

        // partial overlap: A,B replaced with B,C drops A and adds C
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", membersJson(userB.getId(), userC.getId()))
                .build());
        assertEquals(sortedIds(userB.getId(), userC.getId()), getMemberIds(group.getId()));
        assertReplaceMembershipEvents(group, List.of(userA), List.of(userC));

        // full swap: B,C replaced with A leaves only A
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", membersJson(userA.getId()))
                .build());
        assertEquals(List.of(userA.getId()), getMemberIds(group.getId()));
        assertScimMembers(group.getId(), userA);
        assertReplaceMembershipEvents(group, List.of(userB, userC), List.of(userA));

        // same members in a different order is a no-op: the generic PATCH event only
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", membersJson(userA.getId()))
                .build());
        assertEquals(List.of(userA.getId()), getMemberIds(group.getId()));
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.GROUP);
        assertNull(adminEvents.poll());

        // empty replace removes every member
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[]")
                .build());
        assertEquals(List.of(), getMemberIds(group.getId()));
        assertReplaceMembershipEvents(group, List.of(userA), List.of());
    }

    @Test
    public void testPatchReplaceMembersPathless() {
        User userA = createScimUser();
        User userB = createScimUser();
        Group group = createEmptyGroup();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());
        adminEvents.clear();

        String displayName = KeycloakModelUtils.generateId();
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("{\"displayName\":\"" + displayName + "\",\"members\":" + membersJson(userB.getId()) + "}")
                .build());

        Group fetched = client.groups().get(group.getId(), List.of("displayName", "members"));
        assertEquals(displayName, fetched.getDisplayName());
        assertEquals(List.of(userB.getId()), getMemberIds(group.getId()));
        assertScimMembers(group.getId(), userB);
        // the membership event is emitted after the patch, so it carries the renamed group
        group.setDisplayName(displayName);
        assertReplaceMembershipEvents(group, List.of(userA), List.of(userB));
    }

    @Test
    public void testPatchReplaceFilteredMemberKeepsOthers() {
        User userA = createScimUser();
        User userB = createScimUser();
        User userC = createScimUser();
        Group group = createEmptyGroup();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .add("members", userB.getId())
                .build());

        // a filter selects one value; the rest of the collection stays
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members[value eq \"" + userA.getId() + "\"]", userC.getId())
                .build());

        assertEquals(sortedIds(userB.getId(), userC.getId()), getMemberIds(group.getId()));
    }

    @Test
    public void testPatchReplaceMembersRejectsUnknownUser() {
        User userA = createScimUser();
        Group group = createEmptyGroup();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());

        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .replace("members", membersJson(KeycloakModelUtils.generateId()))
                    .build());
            fail("Should have rejected an unknown member");
        } catch (ScimClientException e) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), e.getError().getStatusInt());
            assertTrue(e.getError().getDetail().contains("not found"), e.getError().getDetail());
        }

        assertEquals(List.of(userA.getId()), getMemberIds(group.getId()));
    }

    @Test
    public void testPatchReplaceMembersDuplicateIds() {
        User userA = createScimUser();
        User userB = createScimUser();
        Group group = createEmptyGroup();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());
        adminEvents.clear();

        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", membersJson(userB.getId(), userB.getId()))
                .build());

        assertEquals(List.of(userB.getId()), getMemberIds(group.getId()));
        assertReplaceMembershipEvents(group, List.of(userA), List.of(userB));
    }

    @Test
    public void testPatchReplaceMembersBySchemaId() {
        User userA = createScimUser();
        User userB = createScimUser();
        Group group = createEmptyGroup();
        client.groups().patch(group.getId(), PatchRequest.create()
                .add("members", userA.getId())
                .build());
        adminEvents.clear();

        // a path that is the group schema id is a full attribute replace, same as a pathless replace
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace(Scim.GROUP_CORE_SCHEMA, "{\"members\":" + membersJson(userB.getId()) + "}")
                .build());

        assertEquals(List.of(userB.getId()), getMemberIds(group.getId()));
        assertReplaceMembershipEvents(group, List.of(userA), List.of(userB));
    }

    @Test
    public void testPatchReplaceEmptyMembersWhenOnlyMemberIsServiceAccount() {
        String serviceAccountUserId = createServiceAccount("sa-replace-empty-only-sa");
        Group group = createEmptyGroup();
        realm.admin().users().get(serviceAccountUserId).joinGroup(group.getId());

        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[]")
                .build());

        assertEquals(List.of(serviceAccountUserId), getMemberIds(group.getId()));
        Group fetched = client.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());
    }

    @Test
    public void testPatchReplaceMembersRejectsRetainedServiceAccount() {
        String serviceAccountUserId = createServiceAccount("sa-replace-retained-sa");
        Group group = createEmptyGroup();
        realm.admin().users().get(serviceAccountUserId).joinGroup(group.getId());

        try {
            client.groups().patch(group.getId(), PatchRequest.create()
                    .replace("members", membersJson(serviceAccountUserId))
                    .build());
            fail("A retained service account in the replace payload should be rejected, as add is");
        } catch (ScimClientException e) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), e.getError().getStatusInt());
            assertTrue(e.getError().getDetail().contains("not found"), e.getError().getDetail());
        }

        assertEquals(List.of(serviceAccountUserId), getMemberIds(group.getId()));
    }

    @Test
    public void testPatchReplaceMembersKeepsServiceAccount() {
        ClientRepresentation confidentialClient = ClientBuilder.create()
                .clientId("sa-replace-members-client")
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        String clientDbId;
        try (Response response = realm.admin().clients().create(confidentialClient)) {
            clientDbId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientDbId).remove());

        User userA = createScimUser();
        User userB = createScimUser();
        Group group = createEmptyGroup();
        String serviceAccountUserId = realm.admin().clients().get(clientDbId).toRepresentation().getServiceAccountUserId();
        realm.admin().users().get(serviceAccountUserId).joinGroup(group.getId());
        realm.admin().users().get(userA.getId()).joinGroup(group.getId());
        adminEvents.clear();

        // the service account is not part of the SCIM members attribute, so replacing that attribute leaves it in the group
        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", membersJson(userB.getId()))
                .build());
        assertEquals(sortedIds(serviceAccountUserId, userB.getId()), getMemberIds(group.getId()));
        assertScimMembers(group.getId(), userB);
        assertReplaceMembershipEvents(group, List.of(userA), List.of(userB));

        client.groups().patch(group.getId(), PatchRequest.create()
                .replace("members", "[]")
                .build());
        assertEquals(List.of(serviceAccountUserId), getMemberIds(group.getId()));
        Group fetched = client.groups().get(group.getId(), List.of("members"));
        assertTrue(fetched.getMembers() == null || fetched.getMembers().isEmpty());
        assertReplaceMembershipEvents(group, List.of(userB), List.of());
    }

    private User createScimUser() {
        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user.setEmail(user.getUserName() + "@keycloak.org");
        user.setFirstName("firstName");
        user.setLastName("lastName");
        user.setActive(true);
        User created = client.users().create(user);
        adminEvents.clear();
        return created;
    }

    private User createScimUserWithoutEmail() {
        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user.setFirstName("firstName");
        user.setLastName("lastName");
        user.setActive(true);
        User created = client.users().create(user);
        adminEvents.clear();
        return created;
    }

    /**
     * The ids of the group's direct members as stored, read through the admin API, sorted.
     */
    private List<String> getMemberIds(String groupId) {
        return realm.admin().groups().group(groupId).members(0, Integer.MAX_VALUE).stream()
                .map(UserRepresentation::getId)
                .sorted()
                .toList();
    }

    private static void assertBadRequest(Runnable request, String detail) {
        try {
            request.run();
            fail("expected HTTP 400");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(Status.BAD_REQUEST.getStatusCode(), error.getStatusInt());
            assertTrue(error.getDetail().contains(detail), "expected detail containing '" + detail + "', got: " + error.getDetail());
        }
    }
}
