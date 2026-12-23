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

package org.keycloak.tests.admin.userstorage;

import java.util.List;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ComponentsResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.keys.KeyProvider;
import org.keycloak.representations.idm.ComponentExportRepresentation;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * User federation providers must have unique names within a realm.
 */
@KeycloakIntegrationTest
public class UserStorageProviderNameTest extends AbstractUserStorageRestTest {

    @InjectAdminClient(mode = InjectAdminClient.Mode.BOOTSTRAP)
    Keycloak adminClient;

    @Test
    public void testCreateWithDuplicateNameFails() {
        createProvider(ldapRep("my-ldap"));

        assertConflictOnCreate(ldapRep("my-ldap"), "my-ldap");
    }

    @Test
    public void testCreateWithDuplicateNameIgnoringCaseAndWhitespaceFails() {
        createProvider(ldapRep("my-ldap"));

        assertConflictOnCreate(ldapRep("  MY-Ldap "), "MY-Ldap");
    }

    @Test
    public void testStoredNameWithTabsAndNewlinesIsComparedTrimmed() {
        // The stored name and the new name are trimmed the same way, whichever is created first.
        createProvider(ldapRep("\tCorporate LDAP\n"));

        assertConflictOnCreate(ldapRep("Corporate LDAP"), "Corporate LDAP");
    }

    @Test
    public void testUnicodeSpacesAroundNameAreIgnored() {
        // A no-break space is often pasted from web pages; it is trimmed at the ends like any other whitespace.
        createProvider(ldapRep("Corporate LDAP"));

        assertConflictOnCreate(ldapRep("\u00a0Corporate LDAP\u2003"), "Corporate LDAP");

        // A name made only of Unicode spaces is blank, and blank names are not checked.
        createProvider(ldapRep("\u00a0"));
        createProvider(ldapRep("\u3000"));
    }

    @Test
    public void testRenameUsesSameCaseRuleAsCreate() {
        // Java treats the dotted capital I and the plain i as the same letter when ignoring case.
        createProvider(ldapRep("\u0130dp-ldap"));
        String secondId = createProvider(ldapRep("other-ldap"));

        assertConflictOnCreate(ldapRep("idp-ldap"), "idp-ldap");

        ComponentRepresentation second = managedRealm.admin().components().component(secondId).toRepresentation();
        second.setName("IDP-LDAP");
        ClientErrorException e = Assertions.assertThrows(ClientErrorException.class,
                () -> managedRealm.admin().components().component(secondId).update(second));
        Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), e.getResponse().getStatus());
    }

    @Test
    public void testCreateWithDifferentNameSucceeds() {
        createProvider(ldapRep("my-ldap"));
        createProvider(ldapRep("my-ldap-2"));
    }

    @Test
    public void testOtherComponentTypesMayReuseName() {
        createProvider(ldapRep("shared-name"));

        ComponentRepresentation keyRep = new ComponentRepresentation();
        keyRep.setName("shared-name");
        keyRep.setProviderId("rsa-generated");
        keyRep.setProviderType(KeyProvider.class.getName());
        keyRep.setConfig(new MultivaluedHashMap<>());
        keyRep.getConfig().putSingle("priority", "10");
        createProvider(keyRep);
    }

    @Test
    public void testChangeToUserFederationProviderChecksName() {
        createProvider(ldapRep("shared-name"));

        ComponentRepresentation keyRep = new ComponentRepresentation();
        keyRep.setName("shared-name");
        keyRep.setProviderId("rsa-generated");
        keyRep.setProviderType(KeyProvider.class.getName());
        keyRep.setConfig(new MultivaluedHashMap<>());
        keyRep.getConfig().putSingle("priority", "10");
        String keyId = createProvider(keyRep);

        // The name stays the same, but the component becomes a user federation provider.
        ComponentRepresentation changed = ldapRep("shared-name");
        changed.setId(keyId);
        ClientErrorException e = Assertions.assertThrows(ClientErrorException.class,
                () -> managedRealm.admin().components().component(keyId).update(changed));
        Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), e.getResponse().getStatus());
        Assertions.assertEquals(KeyProvider.class.getName(),
                managedRealm.admin().components().component(keyId).toRepresentation().getProviderType());
    }

    @Test
    public void testRenameToExistingNameFails() {
        createProvider(ldapRep("my-ldap"));
        String secondId = createProvider(ldapRep("my-ldap-2"));

        ComponentRepresentation second = managedRealm.admin().components().component(secondId).toRepresentation();
        second.setName("My-LDAP");

        ClientErrorException e = Assertions.assertThrows(ClientErrorException.class,
                () -> managedRealm.admin().components().component(secondId).update(second));
        Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), e.getResponse().getStatus());
        Assertions.assertEquals("User federation provider with name 'My-LDAP' already exists.",
                e.getResponse().readEntity(ErrorRepresentation.class).getErrorMessage());

        Assertions.assertEquals("my-ldap-2", managedRealm.admin().components().component(secondId).toRepresentation().getName());
    }

    @Test
    public void testUpdateWithoutRenameAndRenameToNewNameSucceed() {
        String id = createProvider(ldapRep("my-ldap"));

        ComponentRepresentation rep = managedRealm.admin().components().component(id).toRepresentation();
        rep.getConfig().putSingle("priority", "5");
        managedRealm.admin().components().component(id).update(rep);

        rep.setName(" MY-LDAP ");
        managedRealm.admin().components().component(id).update(rep);
        Assertions.assertEquals(" MY-LDAP ", managedRealm.admin().components().component(id).toRepresentation().getName());

        rep.setName("renamed-ldap");
        managedRealm.admin().components().component(id).update(rep);
        Assertions.assertEquals("renamed-ldap", managedRealm.admin().components().component(id).toRepresentation().getName());
    }

    @Test
    public void testExistingDuplicatesStayEditable() {
        ComponentsResource components = importRealmWithDuplicates("legacy-ldap", "legacy-ldap").components();

        ComponentRepresentation second = userStorageProviders(components).get(1);
        Assertions.assertEquals("legacy-ldap", second.getName());
        second.getConfig().putSingle("priority", "7");
        components.component(second.getId()).update(second);
        Assertions.assertEquals("7", components.component(second.getId()).toRepresentation().getConfig().getFirst("priority"));
    }

    @Test
    public void testExistingDuplicatesCanBeRenamed() {
        ComponentsResource components = importRealmWithDuplicates("legacy-ldap", "legacy-ldap").components();
        ComponentRepresentation second = userStorageProviders(components).get(1);
        String secondId = second.getId();

        // Changing only case or surrounding whitespace keeps the same name, so it is still allowed.
        second.setName("Legacy-LDAP ");
        components.component(secondId).update(second);
        Assertions.assertEquals("Legacy-LDAP ", components.component(secondId).toRepresentation().getName());

        second.setName("legacy-ldap-2");
        components.component(secondId).update(second);
        Assertions.assertEquals("legacy-ldap-2", components.component(secondId).toRepresentation().getName());

        // Once renamed, the old name belongs to the first provider again.
        second.setName("legacy-ldap");
        ClientErrorException e = Assertions.assertThrows(ClientErrorException.class,
                () -> components.component(secondId).update(second));
        Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), e.getResponse().getStatus());
    }

    @Test
    public void testRealmImportWithDuplicatesSucceeds() {
        ComponentsResource components = importRealmWithDuplicates("legacy-ldap", "Legacy-LDAP").components();

        List<ComponentRepresentation> providers = userStorageProviders(components);
        Assertions.assertEquals(2, providers.size());
        Assertions.assertTrue(providers.stream().allMatch(p -> p.getName().equalsIgnoreCase("legacy-ldap")));
    }

    /**
     * Realm import does not check the names, so it creates the duplicates that a realm can have from an earlier version.
     */
    private RealmResource importRealmWithDuplicates(String firstName, String secondName) {
        RealmRepresentation realmRep = new RealmRepresentation();
        realmRep.setRealm("user-storage-duplicate-names");
        realmRep.setEnabled(true);
        realmRep.setComponents(new MultivaluedHashMap<>());
        realmRep.getComponents().add(UserStorageProvider.class.getName(), toSubComponent(ldapRep(firstName)));
        realmRep.getComponents().add(UserStorageProvider.class.getName(), toSubComponent(ldapRep(secondName)));

        adminClient.realms().create(realmRep);
        RealmResource realm = adminClient.realm(realmRep.getRealm());
        managedRealm.cleanup().add(r -> realm.remove());
        return realm;
    }

    private static List<ComponentRepresentation> userStorageProviders(ComponentsResource components) {
        return components.query(null, UserStorageProvider.class.getName());
    }

    private static ComponentExportRepresentation toSubComponent(ComponentRepresentation rep) {
        ComponentExportRepresentation export = new ComponentExportRepresentation();
        export.setName(rep.getName());
        export.setProviderId(rep.getProviderId());
        export.setConfig(rep.getConfig());
        return export;
    }

    private void assertConflictOnCreate(ComponentRepresentation rep, String expectedName) {
        try (Response response = managedRealm.admin().components().add(rep)) {
            Assertions.assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
            Assertions.assertEquals("User federation provider with name '" + expectedName + "' already exists.",
                    response.readEntity(ErrorRepresentation.class).getErrorMessage());
        }
    }

    private String createProvider(ComponentRepresentation rep) {
        String id = createComponent(rep);
        managedRealm.cleanup().add(r -> r.components().component(id).remove());
        return id;
    }

    private ComponentRepresentation ldapRep(String name) {
        ComponentRepresentation rep = createBasicLDAPProviderRep();
        rep.setName(name);
        return rep;
    }
}
