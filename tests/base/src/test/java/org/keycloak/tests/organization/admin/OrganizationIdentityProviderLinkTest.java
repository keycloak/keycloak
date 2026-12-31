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

package org.keycloak.tests.organization.admin;

import java.util.List;
import java.util.Map;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.resource.IdentityProviderResource;
import org.keycloak.admin.client.resource.OrganizationIdentityProviderResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.admin.client.resource.OrganizationsResource;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderStorageProvider.FetchMode;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.OrganizationIdentityProviderLinkRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class OrganizationIdentityProviderLinkTest extends AbstractOrganizationTest {

    @InjectAdminEvents
    AdminEvents adminEvents;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    private OrganizationIdentityProviderLinkRepresentation getOrgLink(IdentityProviderRepresentation idpRep, String orgId) {
        assertNotNull(idpRep.getOrganizationLinks());
        return idpRep.getOrganizationLinks().stream()
                .filter(l -> orgId.equals(l.getOrganizationId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No organization link found for org " + orgId));
    }

    private void setOrganizationEnabled(OrganizationRepresentation org, boolean enabled) {
        org.setEnabled(enabled);
        try (Response response = realm.admin().organizations().get(org.getId()).update(org)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
    }

    private void assertLoginIdentityProviderCount(String orgId, long expected) {
        runOnServer.run(session -> assertEquals(expected, session.identityProviders().getForLogin(FetchMode.ORG_ONLY, orgId).count()));
    }

    @Test
    public void testDefaultLinkConfig() {
        OrganizationRepresentation org = createOrganization("test-default");
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());

        IdentityProviderRepresentation idpRep = orgResource.identityProviders()
                .get("test-default-identity-provider").toRepresentation();

        OrganizationIdentityProviderLinkRepresentation link = getOrgLink(idpRep, org.getId());
        assertNotNull(link.getAutoMembership());
        assertTrue(link.getAutoMembership());
        assertEquals("UNMANAGED", link.getMembershipType());
    }

    @Test
    public void testUpdateLinkConfig() {
        OrganizationRepresentation org = createOrganization("test-update");
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());
        OrganizationIdentityProviderResource idpResource = orgResource.identityProviders()
                .get("test-update-identity-provider");
        String resourcePath = "organizations/" + org.getId() + "/identity-providers/test-update-identity-provider";
        adminEvents.skipAll();

        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(true);
        linkRep.setMembershipType("MANAGED");

        try (Response response = idpResource.update(linkRep)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        IdentityProviderRepresentation updated = idpResource.toRepresentation();
        OrganizationIdentityProviderLinkRepresentation updatedLink = getOrgLink(updated, org.getId());
        assertTrue(updatedLink.getAutoMembership());
        assertEquals("MANAGED", updatedLink.getMembershipType());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.ORGANIZATION)
                .resourcePath(resourcePath)
                .representation(linkRep);

        try (Response response = idpResource.delete()) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.DELETE)
                .resourceType(ResourceType.ORGANIZATION)
                .resourcePath(resourcePath);

        try (Response response = orgResource.identityProviders().addIdentityProvider(updated.getInternalId())) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.CREATE)
                .resourceType(ResourceType.ORGANIZATION)
                .resourcePath(resourcePath)
                .representation(Map.of("alias", updated.getAlias(), "autoMembership", true, "membershipType", "UNMANAGED"));
        assertNull(adminEvents.poll());
    }

    @Test
    public void testUpdateToUnmanaged() {
        OrganizationRepresentation org = createOrganization("test-unmanaged");
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());
        OrganizationIdentityProviderResource idpResource = orgResource.identityProviders()
                .get("test-unmanaged-identity-provider");

        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(false);
        linkRep.setMembershipType("UNMANAGED");

        try (Response response = idpResource.update(linkRep)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        IdentityProviderRepresentation updated = idpResource.toRepresentation();
        OrganizationIdentityProviderLinkRepresentation updatedLink = getOrgLink(updated, org.getId());
        assertEquals(false, updatedLink.getAutoMembership());
        assertEquals("UNMANAGED", updatedLink.getMembershipType());
    }

    @Test
    public void testRejectAmFalseWithManaged() {
        OrganizationRepresentation org = createOrganization("test-c2");
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());
        OrganizationIdentityProviderResource idpResource = orgResource.identityProviders()
                .get("test-c2-identity-provider");

        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(false);
        linkRep.setMembershipType("MANAGED");

        try (Response response = idpResource.update(linkRep)) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }

        IdentityProviderRepresentation unchanged = idpResource.toRepresentation();
        OrganizationIdentityProviderLinkRepresentation unchangedLink = getOrgLink(unchanged, org.getId());
        assertTrue(unchangedLink.getAutoMembership());
        assertEquals("UNMANAGED", unchangedLink.getMembershipType());
    }

    @Test
    public void testRejectDuplicateManaged() {
        OrganizationRepresentation orgA = createOrganization("test-c1-a");
        OrganizationRepresentation orgB = createOrganization("test-c1-b");

        // Create a shared IdP and link it to both orgs
        IdentityProviderRepresentation sharedIdp = createOrgBroker("shared-c1");
        realm.admin().identityProviders().create(sharedIdp).close();
        realm.cleanup().add(r -> {
            try {
                r.identityProviders().get("shared-c1-identity-provider").remove();
            } catch (NotFoundException ignored) {}
        });

        // Link shared IdP to both orgs (need to unlink per-org brokers first for this shared one)
        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());

        orgAResource.identityProviders().addIdentityProvider("shared-c1-identity-provider").close();
        orgBResource.identityProviders().addIdentityProvider("shared-c1-identity-provider").close();

        // Set orgA's link to MANAGED
        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(true);
        linkRep.setMembershipType("MANAGED");

        OrganizationIdentityProviderResource orgAIdpResource = orgAResource.identityProviders()
                .get("shared-c1-identity-provider");
        try (Response response = orgAIdpResource.update(linkRep)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        // Try to set orgB's link to MANAGED too — should fail (C1)
        OrganizationIdentityProviderResource orgBIdpResource = orgBResource.identityProviders()
                .get("shared-c1-identity-provider");
        try (Response response = orgBIdpResource.update(linkRep)) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        }
    }

    @Test
    public void testAllowUnmanagedOnMultipleOrgs() {
        OrganizationRepresentation orgA = createOrganization("test-multi-a");
        OrganizationRepresentation orgB = createOrganization("test-multi-b");

        IdentityProviderRepresentation sharedIdp = createOrgBroker("shared-multi");
        realm.admin().identityProviders().create(sharedIdp).close();
        realm.cleanup().add(r -> {
            try {
                r.identityProviders().get("shared-multi-identity-provider").remove();
            } catch (NotFoundException ignored) {}
        });

        OrganizationResource orgAResource = realm.admin().organizations().get(orgA.getId());
        OrganizationResource orgBResource = realm.admin().organizations().get(orgB.getId());

        orgAResource.identityProviders().addIdentityProvider("shared-multi-identity-provider").close();
        orgBResource.identityProviders().addIdentityProvider("shared-multi-identity-provider").close();

        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(true);
        linkRep.setMembershipType("UNMANAGED");

        try (Response responseA = orgAResource.identityProviders().get("shared-multi-identity-provider").update(linkRep)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), responseA.getStatus());
        }

        try (Response responseB = orgBResource.identityProviders().get("shared-multi-identity-provider").update(linkRep)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), responseB.getStatus());
        }
    }

    @Test
    public void testListIncludesLinkConfig() {
        OrganizationRepresentation org = createOrganization("test-list");
        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());

        // Update the link to MANAGED
        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(true);
        linkRep.setMembershipType("MANAGED");
        orgResource.identityProviders().get("test-list-identity-provider").update(linkRep).close();

        List<IdentityProviderRepresentation> idps = orgResource.identityProviders().getIdentityProviders();

        IdentityProviderRepresentation found = idps.stream()
                .filter(idp -> "test-list-identity-provider".equals(idp.getAlias()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("IdP not found in list"));

        OrganizationIdentityProviderLinkRepresentation foundLink = getOrgLink(found, org.getId());
        assertTrue(foundLink.getAutoMembership());
        assertEquals("MANAGED", foundLink.getMembershipType());
    }

    @Test
    public void testUpdateIdentityProviderOfDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-disabled-org");
        IdentityProviderResource idp = realm.admin().identityProviders().get("test-disabled-org-identity-provider");

        setOrganizationEnabled(org, false);
        IdentityProviderRepresentation idpRep = idp.toRepresentation();
        assertTrue(idpRep.isEnabled());
        assertFalse(idpRep.isEffectivelyEnabled());
        idpRep.setDisplayName("Renamed");
        idp.update(idpRep);
        assertFalse(idp.toRepresentation().isEffectivelyEnabled());

        setOrganizationEnabled(org, true);
        assertEquals("Renamed", idp.toRepresentation().getDisplayName());
        assertTrue(idp.toRepresentation().isEffectivelyEnabled());
    }

    @Test
    public void testListIdentityProviderOfDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-list-idp");
        setOrganizationEnabled(org, false);

        for (boolean brief : List.of(true, false)) {
            IdentityProviderRepresentation idpRep = realm.admin().identityProviders().find("test-list-idp-identity-provider", brief, null, null).get(0);
            assertTrue(idpRep.isEnabled());
            assertFalse(idpRep.isEffectivelyEnabled());
        }
    }

    @Test
    public void testExportIdentityProviderOfDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-export-idp");
        setOrganizationEnabled(org, false);

        IdentityProviderRepresentation idpRep = realm.admin().partialExport(false, false).getIdentityProviders().stream()
                .filter(idp -> "test-export-idp-identity-provider".equals(idp.getAlias()))
                .findFirst().orElseThrow();
        assertFalse(idpRep.isEnabled());
        assertNull(idpRep.isEffectivelyEnabled());
    }

    @Test
    public void testDisableIdentityProviderOfDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-disable-idp");
        IdentityProviderResource idp = realm.admin().identityProviders().get("test-disable-idp-identity-provider");

        setOrganizationEnabled(org, false);
        IdentityProviderRepresentation idpRep = idp.toRepresentation();
        idpRep.setEnabled(false);
        adminEvents.skipAll();
        idp.update(idpRep);
        IdentityProviderRepresentation eventRep = JsonSerialization.valueFromString(adminEvents.poll().getRepresentation(), IdentityProviderRepresentation.class);
        assertFalse(eventRep.isEnabled());
        assertNull(eventRep.isEffectivelyEnabled());

        setOrganizationEnabled(org, true);
        assertFalse(idp.toRepresentation().isEnabled());
        assertFalse(idp.toRepresentation().isEffectivelyEnabled());
    }

    @Test
    public void testUpdateIdentityProviderReadBeforeOrganizationIsEnabledAgain() {
        OrganizationRepresentation org = createOrganization("test-stale-idp");
        IdentityProviderResource idp = realm.admin().identityProviders().get("test-stale-idp-identity-provider");

        setOrganizationEnabled(org, false);
        IdentityProviderRepresentation idpRep = idp.toRepresentation();
        setOrganizationEnabled(org, true);
        idp.update(idpRep);
        assertTrue(idp.toRepresentation().isEffectivelyEnabled());
    }

    @Test
    public void testUpdateIdentityProviderSharedByDisabledOrganizations() {
        OrganizationRepresentation org = createOrganization("test-shared-idp");
        OrganizationRepresentation otherOrg = createOrganization("test-shared-idp-other");
        String alias = "test-shared-idp-identity-provider";
        try (Response response = realm.admin().organizations().get(otherOrg.getId()).identityProviders().addIdentityProvider(alias)) {
            assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        IdentityProviderResource idp = realm.admin().identityProviders().get(alias);

        setOrganizationEnabled(org, false);
        assertTrue(idp.toRepresentation().isEffectivelyEnabled());
        setOrganizationEnabled(otherOrg, false);
        assertFalse(idp.toRepresentation().isEffectivelyEnabled());
        idp.update(idp.toRepresentation());

        setOrganizationEnabled(otherOrg, true);
        assertTrue(idp.toRepresentation().isEffectivelyEnabled());
    }

    @Test
    public void testUpdateIdentityProviderWhileOrganizationsAreDisabledForRealm() {
        createOrganization("test-realm-idp");
        IdentityProviderResource idp = realm.admin().identityProviders().get("test-realm-idp-identity-provider");

        realm.updateWithCleanup(r -> r.organizationsEnabled(false));
        assertFalse(idp.toRepresentation().isEffectivelyEnabled());
        idp.update(idp.toRepresentation());

        realm.updateWithCleanup(r -> r.organizationsEnabled(true));
        assertTrue(idp.toRepresentation().isEffectivelyEnabled());
    }

    @Test
    public void testEnableIdentityProviderModelCopiedFromDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-copy-idp");
        setOrganizationEnabled(org, false);

        runOnServer.run(session -> {
            IdentityProviderModel copy = new IdentityProviderModel(session.identityProviders().getByAlias("test-copy-idp-identity-provider"));
            copy.setEnabled(true);
            assertFalse(copy.isEnabled());
        });
    }

    @Test
    public void testUpdateIdentityProviderModelOfDisabledOrganization() {
        OrganizationRepresentation org = createOrganization("test-disabled-org", true);
        String orgId = org.getId();
        String alias = "test-disabled-org-identity-provider";
        assertLoginIdentityProviderCount(orgId, 1);

        setOrganizationEnabled(org, false);
        runOnServer.run(session -> {
            IdentityProviderModel idp = new IdentityProviderModel(session.identityProviders().getByAlias(alias));
            assertFalse(idp.isEnabled());
            idp.setHideOnLogin(true);
            session.identityProviders().update(idp);
        });
        setOrganizationEnabled(org, true);
        assertTrue(realm.admin().identityProviders().get(alias).toRepresentation().isEffectivelyEnabled());
        assertLoginIdentityProviderCount(orgId, 0);

        setOrganizationEnabled(org, false);
        runOnServer.run(session -> {
            IdentityProviderModel idp = session.identityProviders().getByAlias(alias);
            idp.setHideOnLogin(false);
            session.identityProviders().update(idp);
        });
        setOrganizationEnabled(org, true);
        assertLoginIdentityProviderCount(orgId, 1);
    }

    @Test
    public void testUpdateNonLinkedIdp() {
        OrganizationRepresentation org = createOrganization("test-nolink");

        // Create an IdP that is NOT linked to the org
        IdentityProviderRepresentation unlinkedIdp = createOrgBroker("unlinked");
        realm.admin().identityProviders().create(unlinkedIdp).close();
        realm.cleanup().add(r -> {
            try {
                r.identityProviders().get("unlinked-identity-provider").remove();
            } catch (NotFoundException ignored) {}
        });

        OrganizationResource orgResource = realm.admin().organizations().get(org.getId());

        OrganizationIdentityProviderLinkRepresentation linkRep = new OrganizationIdentityProviderLinkRepresentation();
        linkRep.setAutoMembership(true);
        linkRep.setMembershipType("UNMANAGED");

        try (Response response = orgResource.identityProviders().get("unlinked-identity-provider").update(linkRep)) {
            assertEquals(Status.NOT_FOUND.getStatusCode(), response.getStatus());
        }
    }

    @Test
    public void testSearchByIdentityProvider() {
        OrganizationRepresentation orgA = createOrganization("idp-search-a");
        OrganizationRepresentation orgB = createOrganization("idp-search-b");
        OrganizationRepresentation orgC = createOrganization("idp-search-c");

        IdentityProviderRepresentation sharedIdp = createOrgBroker("idp-search-shared");
        String sharedAlias = sharedIdp.getAlias();
        realm.admin().identityProviders().create(sharedIdp).close();
        realm.cleanup().add(r -> {
            try {
                r.identityProviders().get(sharedAlias).remove();
            } catch (NotFoundException ignored) {}
        });

        OrganizationsResource organizations = realm.admin().organizations();

        for (OrganizationRepresentation org : List.of(orgA, orgB, orgC)) {
            organizations.get(org.getId()).identityProviders().addIdentityProvider(sharedAlias).close();
        }

        assertEquals(List.of("idp-search-a", "idp-search-b", "idp-search-c"),
                names(organizations.searchByIdentityProvider(sharedAlias, null, null, null, null, null)));
        assertEquals(3, organizations.countByIdentityProvider(sharedAlias, null, null));

        // an organization's own broker resolves to that organization only
        assertEquals(List.of("idp-search-c"),
                names(organizations.searchByIdentityProvider("idp-search-c-identity-provider", null, null, null, null, null)));

        assertEquals(List.of("idp-search-a", "idp-search-b"),
                names(organizations.searchByIdentityProvider(sharedAlias, null, null, 0, 2, null)));
        assertEquals(List.of("idp-search-c"),
                names(organizations.searchByIdentityProvider(sharedAlias, null, null, 2, 2, null)));

        // the search term narrows the linked organizations down
        assertEquals(List.of("idp-search-b"),
                names(organizations.searchByIdentityProvider(sharedAlias, "idp-search-b", null, null, null, null)));
        assertEquals(1, organizations.countByIdentityProvider(sharedAlias, "idp-search-b", null));

        assertThrows(BadRequestException.class,
                () -> organizations.searchByIdentityProvider("does-not-exist", null, null, null, null, null));
        assertThrows(BadRequestException.class,
                () -> organizations.countByIdentityProvider("does-not-exist", null, null));
    }

    private static List<String> names(List<OrganizationRepresentation> organizations) {
        return organizations.stream().map(OrganizationRepresentation::getName).toList();
    }
}
