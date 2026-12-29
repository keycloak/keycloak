/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.tests.organization.member;

import java.util.List;
import java.util.stream.Stream;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.OrganizationMembersResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.storage.StorageId;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.organization.admin.AbstractOrganizationTest;
import org.keycloak.tests.providers.federation.CountingUserStorageProvider;
import org.keycloak.tests.providers.federation.CountingUserStorageProviderFactory;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests listing and counting organization members provided by a user storage that does not import users, so that their
 * memberships are kept in the federated storage. Local members are returned first, sorted by username.
 */
@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class OrganizationFederatedMemberTest extends AbstractOrganizationTest {

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectAdminClient
    Keycloak adminClient;

    private OrganizationResource organization;
    private OrganizationMembersResource members;
    private String storageId;

    @BeforeEach
    public void onBefore() {
        runOnServer.run(session -> {
            CountingUserStorageProvider.reset();
            CountingUserStorageProvider.addUser("fed-a", "fed-a@external.org");
            CountingUserStorageProvider.addUser("fed-b", "fed-b@external.org");
            CountingUserStorageProvider.addUser("fed-c", "fed-c@external.org");
        });

        ComponentRepresentation storage = new ComponentRepresentation();
        storage.setName("external");
        storage.setProviderId(CountingUserStorageProviderFactory.PROVIDER_ID);
        storage.setProviderType(UserStorageProvider.class.getName());
        storage.setConfig(new MultivaluedHashMap<>());
        storageId = ApiUtil.getCreatedId(realm.admin().components().add(storage));
        realm.cleanup().add(r -> {
            try {
                r.components().component(storageId).remove();
            } catch (NotFoundException ignored) {}
        });

        organization = realm.admin().organizations().get(createOrganization().getId());
        members = organization.members();

        addMember(organization, "local-b", "local-b@neworg.org", "Bob", "Local", false);
        addMember(organization, "local-a", "local-a@neworg.org", "Alice", "Local", false);
        // not in the expected order on purpose
        addFederatedMember("fed-c");
        addFederatedMember("fed-a");
        addFederatedMember("fed-b");
    }

    @AfterEach
    public void onAfter() {
        runOnServer.run(session -> CountingUserStorageProvider.reset());
    }

    @Test
    public void testListAndCount() {
        assertThat(usernames(members.list(-1, -1)), contains("local-a", "local-b", "fed-a", "fed-b", "fed-c"));
        assertThat(members.count(), is(5L));

        members.member(federatedId("fed-b")).delete().close();

        assertThat(usernames(members.list(-1, -1)), contains("local-a", "local-b", "fed-a", "fed-c"));
        assertThat(members.count(), is(4L));
    }

    @Test
    @DatabaseTest
    public void testPagination() {
        assertThat(usernames(members.list(0, 1)), contains("local-a"));
        assertThat(usernames(members.list(0, 2)), contains("local-a", "local-b"));
        assertThat(usernames(members.list(0, 3)), contains("local-a", "local-b", "fed-a"));
        assertThat(usernames(members.list(1, 2)), contains("local-b", "fed-a"));
        assertThat(usernames(members.list(2, 2)), contains("fed-a", "fed-b"));
        assertThat(usernames(members.list(3, 10)), contains("fed-b", "fed-c"));
        assertThat(usernames(members.list(1, -1)), contains("local-b", "fed-a", "fed-b", "fed-c"));
        assertThat(usernames(members.list(4, -1)), contains("fed-c"));
        assertThat(members.list(5, 10), empty());
        assertThat(members.list(0, 0), empty());
    }

    @Test
    @DatabaseTest
    public void testSearch() {
        UserRepresentation user = realm.admin().users().get(federatedId("fed-c")).toRepresentation();
        user.setFirstName("Alice");
        user.setLastName("External");
        realm.admin().users().get(user.getId()).update(user);

        assertThat(search("fed", false), contains("fed-a", "fed-b", "fed-c"));
        assertThat(search("FED-B", false), contains("fed-b"));
        assertThat(search("b@external", false), contains("fed-b"));
        assertThat(search("alice", false), contains("local-a", "fed-c"));
        assertThat(search("f*b", false), contains("fed-b"));
        assertThat(search("f*-*b@*org", false), contains("fed-b"));
        assertThat(search("b*fed", false), empty());
        assertThat(search("*", false), contains("local-a", "local-b", "fed-a", "fed-b", "fed-c"));
        assertThat(search("fed.a", false), empty());

        assertThat(search("fed", true), empty());
        assertThat(search("fed-b", true), contains("fed-b"));
        assertThat(search("fed-b@external.org", true), contains("fed-b"));
        assertThat(search("ALICE", true), contains("local-a", "fed-c"));

        // the offset applies to the matching users only
        assertThat(usernames(members.search("alice", false, 0, 1)), contains("local-a"));
        assertThat(usernames(members.search("alice", false, 1, 1)), contains("fed-c"));
        assertThat(usernames(members.search("fed", false, 1, 1)), contains("fed-b"));
        assertThat(members.search("alice", false, 2, 1), empty());
    }

    @Test
    public void testMembershipType() {
        assertThat(usernames(members.search(null, null, MembershipType.UNMANAGED, -1, -1)),
                contains("local-a", "local-b", "fed-a", "fed-b", "fed-c"));
        assertThat(members.search(null, null, MembershipType.MANAGED, -1, -1), empty());
        assertThat(members.list(2, 1).get(0).getMembershipType(), is(MembershipType.UNMANAGED));
    }

    @Test
    public void testUserRemovedFromExternalStorage() {
        runOnServer.run(session -> {
            CountingUserStorageProvider.reset();
            CountingUserStorageProvider.addUser("fed-c", "fed-c@external.org");
        });
        realm.admin().clearUserCache();

        assertThat(usernames(members.list(-1, -1)), contains("local-a", "local-b", "fed-c"));
        assertThat(search("fed", false), contains("fed-c"));

        // missing users do not take up space in a page
        assertThat(usernames(members.list(0, 3)), contains("local-a", "local-b", "fed-c"));
        assertThat(usernames(members.list(2, 1)), contains("fed-c"));
        assertThat(members.list(3, 1), empty());
    }

    @Test
    public void testExternalStorageRemoved() {
        // make sure the count is cached
        assertThat(members.count(), is(5L));

        realm.admin().components().component(storageId).remove();

        assertThat(usernames(members.list(-1, -1)), contains("local-a", "local-b"));
        assertThat(members.count(), is(2L));
    }

    @Test
    public void testImportWithMissingUsers() {
        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm("org-import-missing-users");
        rep.setEnabled(true);
        rep.setOrganizationsEnabled(true);
        rep.setUsers(List.of(UserBuilder.create("local-a").build()));
        OrganizationRepresentation org = createRepresentation("imported", "imported.org");
        for (String username : List.of("fed-a", "local-a")) {
            MemberRepresentation member = new MemberRepresentation();
            member.setUsername(username);
            member.setMembershipType(MembershipType.UNMANAGED);
            org.addMember(member);
        }
        rep.addOrganization(org);

        adminClient.realms().create(rep);
        try {
            RealmResource imported = adminClient.realm(rep.getRealm());
            String orgId = imported.organizations().list(-1, -1).get(0).getId();
            assertThat(usernames(imported.organizations().get(orgId).members().list(-1, -1)), contains("local-a"));
        } finally {
            adminClient.realm(rep.getRealm()).remove();
        }
    }

    private void addFederatedMember(String username) {
        try (Response response = members.addMember(federatedId(username))) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    private String federatedId(String username) {
        return new StorageId(storageId, username).getId();
    }

    private List<String> search(String search, boolean exact) {
        return usernames(members.search(search, exact, -1, -1));
    }

    private static List<String> usernames(List<MemberRepresentation> members) {
        return Stream.ofNullable(members).flatMap(List::stream).map(MemberRepresentation::getUsername).toList();
    }
}
