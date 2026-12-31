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

package org.keycloak.tests.admin.authz.fgap;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.cache.AlternativeLookupProvider;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderMapperSyncMode;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.IdentityProviderMapperRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.CLIENTS;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.MANAGE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.models.utils.KeycloakModelUtils.MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks that updating a client through the admin API only rewrites the role references of identity provider mappers
 * when the client ID is actually changed, for an administrator that is only granted fine-grained admin permissions
 * (v2) on the client.
 */
@KeycloakIntegrationTest
public class ClientIdChangeIdpMapperTest extends AbstractPermissionTest {

    private static final String IDP_ALIAS = "test-idp";
    private static final String CLIENT_ID = "myclient";
    private static final String SIBLING_CLIENT_ID = "myclient.sub";
    private static final String ROLE_NAME = "admin";

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak realmAdminClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    private ClientRepresentation myclient;
    private String mapperId;
    private String siblingMapperId;

    @BeforeEach
    public void createMappers() {
        myclient = realm.admin().clients().findByClientId(CLIENT_ID).get(0);

        // a realm role that has the same name as the client role referenced by the mapper
        realm.admin().roles().create(new RoleRepresentation(ROLE_NAME, null, false));
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(ROLE_NAME, null, false));

        ClientRepresentation sibling = ClientBuilder.create(SIBLING_CLIENT_ID).build();
        String siblingId;
        try (Response response = realm.admin().clients().create(sibling)) {
            siblingId = ApiUtil.getCreatedId(response);
        }
        realm.admin().clients().get(siblingId).roles().create(new RoleRepresentation(ROLE_NAME, null, false));

        IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
        idp.setAlias(IDP_ALIAS);
        idp.setProviderId("oidc");
        idp.setEnabled(true);
        try (Response response = realm.admin().identityProviders().create(idp)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }

        mapperId = createMapper("client-role-mapper", CLIENT_ID + "." + ROLE_NAME);
        siblingMapperId = createMapper("sibling-client-role-mapper", SIBLING_CLIENT_ID + "." + ROLE_NAME);
    }

    @Test
    public void partialUpdateWithoutClientIdDoesNotRewriteMapperAsFgapClientManager() {
        grantManageOnMyClient();

        // the administrator has no access to the identity provider mappers, nor to the realm roles
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).identityProviders().get(IDP_ALIAS).getMappers());
        assertThrows(ForbiddenException.class, () -> realmAdminClient.realm(realm.getName()).identityProviders().get(IDP_ALIAS).getMapperById(mapperId));

        // update that does not contain the client ID
        ClientRepresentation partial = new ClientRepresentation();
        partial.setDescription("just a description");
        realmAdminClient.realm(realm.getName()).clients().get(myclient.getId()).update(partial);

        assertEquals("just a description", realm.admin().clients().get(myclient.getId()).toRepresentation().getDescription());
        assertEquals(CLIENT_ID, realm.admin().clients().get(myclient.getId()).toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void updateWithUnchangedClientIdDoesNotRewriteMapper() {
        grantManageOnMyClient();

        ClientRepresentation rep = realm.admin().clients().get(myclient.getId()).toRepresentation();
        rep.setDescription("just a description");
        realmAdminClient.realm(realm.getName()).clients().get(myclient.getId()).update(rep);

        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void changedClientIdRewritesMapper() {
        grantManageOnMyClient();

        ClientRepresentation rep = realm.admin().clients().get(myclient.getId()).toRepresentation();
        rep.setClientId("renamed");
        realmAdminClient.realm(realm.getName()).clients().get(myclient.getId()).update(rep);

        assertEquals("renamed." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdDoesNotRewriteMapperOfClientWithSamePrefix() {
        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        clientResource.update(rep);

        assertEquals("renamed." + ROLE_NAME, getMapperRole(mapperId));
        // the mapper refers to the role of the client "myclient.sub", which was not renamed
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void changedClientIdKeepsRoleNameContainingDots() {
        String dottedRole = "my.dotted.role";
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(dottedRole, null, false));
        String dottedMapperId = createMapper("dotted-role-mapper", CLIENT_ID + "." + dottedRole);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        clientResource.update(rep);

        assertEquals("renamed." + dottedRole, getMapperRole(dottedMapperId));
    }

    @Test
    public void renamedRoleWithWildcardCharacterDoesNotRewriteOtherMappers() {
        // the mapper searches treat a trailing '*' as wildcard, the role name must be matched literally
        String wildcardRole = "adm*";
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(wildcardRole, null, false));
        String wildcardMapperId = createMapper("wildcard-role-mapper", CLIENT_ID + "." + wildcardRole);

        RoleRepresentation role = realm.admin().clients().get(myclient.getId()).roles().get(wildcardRole).toRepresentation();
        role.setName("renamed-role");
        realm.admin().clients().get(myclient.getId()).roles().get(wildcardRole).update(role);

        assertEquals(CLIENT_ID + ".renamed-role", getMapperRole(wildcardMapperId));
        // refers to the role "admin" of the same client, which does not match the literal name "adm*"
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void renamedGroupWithWildcardCharacterDoesNotRewriteOtherMappers() {
        // the mapper searches treat a trailing '*' as wildcard, the group path must be matched literally
        String wildcardGroupId = createGroup("grp*").getId();
        createGroup("grpother");
        String wildcardMapperId = createGroupMapper("wildcard-group-mapper", "/grp*");
        String otherMapperId = createGroupMapper("other-group-mapper", "/grpother");

        GroupRepresentation rep = realm.admin().groups().group(wildcardGroupId).toRepresentation();
        rep.setName("renamed-group");
        realm.admin().groups().group(wildcardGroupId).update(rep);

        assertEquals("/renamed-group", getMapperConfig(wildcardMapperId, "group"));
        assertEquals("/grpother", getMapperConfig(otherMapperId, "group"));
    }

    @Test
    public void changedClientIdIsRejectedIfMapperWouldReferToRoleOfAnotherClient() {
        // "myclient.other.admin" becomes "renamed.other.admin", which resolves to the role "admin" of the client "renamed.other"
        String ambiguousRole = "other." + ROLE_NAME;
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(ambiguousRole, null, false));
        String ambiguousMapperId = createMapper("ambiguous-role-mapper", CLIENT_ID + "." + ambiguousRole);
        createClientWithRole("renamed.other", ROLE_NAME);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ambiguousRole, getMapperRole(ambiguousMapperId));
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfNewReferenceIsNameOfRealmRole() {
        // the realm role "renamed.admin" could still be resolved from the lookup cache at login
        realm.admin().roles().create(new RoleRepresentation("renamed." + ROLE_NAME, null, false));

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfNewReferenceIsAlsoRoleOfClientWithShorterId() {
        // "target.sub.admin" would be the role "admin" of the renamed client "target.sub", but it is also the role
        // "sub.admin" of the client "target", which the lookup cache could still resolve it to at login
        createClientWithRole("target", "sub." + ROLE_NAME);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("target.sub");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void renamedRoleIsRejectedIfNewReferenceIsNameOfRealmRole() {
        String roleName = "plain";
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(roleName, null, false));
        String plainMapperId = createMapper("plain-role-mapper", CLIENT_ID + "." + roleName);
        // the realm role "myclient.renamed" could still be resolved from the lookup cache at login
        realm.admin().roles().create(new RoleRepresentation(CLIENT_ID + ".renamed", null, false));

        RoleRepresentation role = realm.admin().clients().get(myclient.getId()).roles().get(roleName).toRepresentation();
        role.setName("renamed");
        assertThrows(BadRequestException.class,
                () -> realm.admin().clients().get(myclient.getId()).roles().get(roleName).update(role));

        assertEquals(roleName, realm.admin().clients().get(myclient.getId()).roles().get(roleName).toRepresentation().getName());
        assertEquals(CLIENT_ID + "." + roleName, getMapperRole(plainMapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfItShadowsMapperOfAnotherClient() {
        // "other.sub.admin" is the role "sub.admin" of the client "other", but it would resolve to the role "admin" of
        // the renamed client if its client ID becomes "other.sub"
        String shadowedRole = "sub." + ROLE_NAME;
        createClientWithRole("other", shadowedRole);
        String shadowedMapperId = createMapper("shadowed-role-mapper", "other." + shadowedRole);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("other.sub");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals("other." + shadowedRole, getMapperRole(shadowedMapperId));
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdIgnoresMapperWithMoreDotsThanResolvableAtRuntime() {
        // the reference needs one lookup more than the maximum of lookups to be resolved to a role of "myclient", so it
        // does not refer to it at runtime and must be left alone
        String unresolvableRole = "a.".repeat(MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE) + "b";
        String unresolvableMapperId = createMapper("unresolvable-role-mapper", CLIENT_ID + "." + unresolvableRole);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        clientResource.update(rep);

        assertEquals("renamed." + ROLE_NAME, getMapperRole(mapperId));
        assertEquals(CLIENT_ID + "." + unresolvableRole, getMapperRole(unresolvableMapperId));
    }

    @Test
    public void renamedRoleIsRejectedIfAmbiguousReferenceOfSiblingClientIsAffected() {
        // "myclient.sub.admin" is the role "sub.admin" of "myclient" or the role "admin" of "myclient.sub". Without
        // a lookup cache, the latter wins, but a cache entry of the former stays valid as long as the role exists, so
        // the mapper could grant the role of either client, and the rename would change which one.
        String dottedRole = "sub." + ROLE_NAME;
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(dottedRole, null, false));

        RoleRepresentation role = realm.admin().clients().get(myclient.getId()).roles().get(dottedRole).toRepresentation();
        role.setName("sub.renamed");
        assertThrows(BadRequestException.class,
                () -> realm.admin().clients().get(myclient.getId()).roles().get(dottedRole).update(role));

        assertEquals(dottedRole, realm.admin().clients().get(myclient.getId()).roles().get(dottedRole).toRepresentation().getName());
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void renamedRoleWithoutAmbiguousReferenceDoesNotRewriteMapperOfSiblingClient() {
        // the role "sub.admin" of "myclient" does not exist, so "myclient.sub.admin" is the role of "myclient.sub" only
        String dottedRole = "sub.other";
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(dottedRole, null, false));
        String dottedMapperId = createMapper("dotted-role-mapper", CLIENT_ID + "." + dottedRole);

        RoleRepresentation role = realm.admin().clients().get(myclient.getId()).roles().get(dottedRole).toRepresentation();
        role.setName("sub.renamed");
        realm.admin().clients().get(myclient.getId()).roles().get(dottedRole).update(role);

        assertEquals(CLIENT_ID + ".sub.renamed", getMapperRole(dottedMapperId));
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void renamedRealmRoleIsRejectedIfReferenceIsAlsoRoleOfClient() {
        // the realm role "myclient.admin" could be cached for the reference "myclient.admin", which is also the role
        // "admin" of the client "myclient": once the realm role is renamed, the reference grants the client role
        realm.admin().roles().create(new RoleRepresentation(CLIENT_ID + "." + ROLE_NAME, null, false));

        RoleRepresentation role = realm.admin().roles().get(CLIENT_ID + "." + ROLE_NAME).toRepresentation();
        role.setName("renamed-realm-role");
        assertThrows(BadRequestException.class, () -> realm.admin().roles().get(CLIENT_ID + "." + ROLE_NAME).update(role));

        assertEquals(CLIENT_ID + "." + ROLE_NAME, realm.admin().roles().get(CLIENT_ID + "." + ROLE_NAME).toRepresentation().getName());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfAmbiguousReferenceIsNotRewritten() {
        // "myclient.sub.admin" is the role "sub.admin" of "myclient" or the role "admin" of "myclient.sub". The mapper
        // is not rewritten, as "myclient.sub" is another client, but the rename of "myclient" removes one of the roles
        // it could grant.
        String dottedRole = "sub." + ROLE_NAME;
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(dottedRole, null, false));

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
        assertEquals(SIBLING_CLIENT_ID + "." + ROLE_NAME, getMapperRole(siblingMapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfReferenceIsAlsoRealmRole() {
        // the realm role "myclient.admin" could be cached for the reference "myclient.admin", which is the role
        // "admin" of the client "myclient" as well
        realm.admin().roles().create(new RoleRepresentation(CLIENT_ID + "." + ROLE_NAME, null, false));

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdRewritesMapperWithDanglingReference() {
        // the reference does not refer to an existing role before and after the change, so it cannot be retargeted
        String danglingMapperId = createMapper("dangling-role-mapper", CLIENT_ID + ".missing");

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        clientResource.update(rep);

        assertEquals("renamed.missing", getMapperRole(danglingMapperId));
        assertEquals("renamed." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdIsRejectedIfDanglingReferenceBecomesActive() {
        // "renamed.missing" does not refer to a role now, but it would refer to the role "missing" of the renamed client
        String danglingMapperId = createMapper("dangling-role-mapper", "renamed.missing");
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation("missing", null, false));

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals("renamed.missing", getMapperRole(danglingMapperId));
    }

    @Test
    public void rejectedClientIdChangeLeavesAllMappersUntouched() {
        // the mapper of the role "admin" is checked before or after the ambiguous one, in any case none is rewritten
        createClientWithRole("renamed.other", ROLE_NAME);
        String ambiguousRole = "other." + ROLE_NAME;
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(ambiguousRole, null, false));
        String ambiguousMapperId = createMapper("ambiguous-role-mapper", CLIENT_ID + "." + ambiguousRole);

        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("renamed");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
        assertEquals(CLIENT_ID + "." + ambiguousRole, getMapperRole(ambiguousMapperId));
    }

    @Test
    public void renamedRoleIsRejectedIfMapperWouldReferToRoleOfAnotherClient() {
        String roleName = "plain";
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(roleName, null, false));
        String plainMapperId = createMapper("plain-role-mapper", CLIENT_ID + "." + roleName);

        // "myclient.sub.renamed" would resolve to the role "renamed" of the client "myclient.sub"
        String siblingId = realm.admin().clients().findByClientId(SIBLING_CLIENT_ID).get(0).getId();
        realm.admin().clients().get(siblingId).roles().create(new RoleRepresentation("renamed", null, false));

        RoleRepresentation role = realm.admin().clients().get(myclient.getId()).roles().get(roleName).toRepresentation();
        role.setName("sub.renamed");
        assertThrows(BadRequestException.class,
                () -> realm.admin().clients().get(myclient.getId()).roles().get(roleName).update(role));

        assertEquals(roleName, realm.admin().clients().get(myclient.getId()).roles().get(roleName).toRepresentation().getName());
        assertEquals(CLIENT_ID + "." + roleName, getMapperRole(plainMapperId));
    }

    @Test
    public void renamedRealmRoleIsRejectedWithWarmLookupCache() {
        // the lookup cache resolves "app.admin" to the realm role as long as there is no client "app"
        String realmName = realm.getName();
        String reference = "app." + ROLE_NAME;
        realm.admin().roles().create(new RoleRepresentation(reference, null, false));
        String appMapperId = createMapper("app-role-mapper", reference);

        runOnServer.run(session -> {
            RealmModel serverRealm = session.realms().getRealmByName(realmName);
            RoleModel role = session.getProvider(AlternativeLookupProvider.class).lookupRoleFromString(serverRealm, reference);
            assertNotNull(role);
            assertFalse(role.isClientRole());
        });

        // once the client "app" exists, the reference is ambiguous and renaming the realm role must not change it
        createClientWithRole("app", ROLE_NAME);

        RoleRepresentation role = realm.admin().roles().get(reference).toRepresentation();
        role.setName("renamed-realm-role");
        assertThrows(BadRequestException.class, () -> realm.admin().roles().get(reference).update(role));

        assertEquals(reference, getMapperRole(appMapperId));
        runOnServer.run(session -> {
            RealmModel serverRealm = session.realms().getRealmByName(realmName);
            RoleModel resolved = session.getProvider(AlternativeLookupProvider.class).lookupRoleFromString(serverRealm, reference);
            assertNotNull(resolved);
            assertFalse(resolved.isClientRole());
        });
    }

    @Test
    public void changedClientIdIsRejectedWithWarmLookupCache() {
        // the lookup cache resolves "source.sub.admin" to the role "sub.admin" of the client "source"
        String realmName = realm.getName();
        String shadowedRole = "sub." + ROLE_NAME;
        String reference = "source." + shadowedRole;
        createClientWithRole("source", shadowedRole);
        String sourceMapperId = createMapper("source-role-mapper", reference);

        runOnServer.run(session -> {
            RealmModel serverRealm = session.realms().getRealmByName(realmName);
            RoleModel role = session.getProvider(AlternativeLookupProvider.class).lookupRoleFromString(serverRealm, reference);
            assertNotNull(role);
            assertEquals("sub.admin", role.getName());
        });

        // a client with the ID "source.sub" would be preferred by an uncached lookup
        ClientResource clientResource = realm.admin().clients().get(myclient.getId());
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("source.sub");
        assertThrows(BadRequestException.class, () -> clientResource.update(rep));

        assertEquals(CLIENT_ID, clientResource.toRepresentation().getClientId());
        assertEquals(reference, getMapperRole(sourceMapperId));
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
        runOnServer.run(session -> {
            RealmModel serverRealm = session.realms().getRealmByName(realmName);
            RoleModel resolved = session.getProvider(AlternativeLookupProvider.class).lookupRoleFromString(serverRealm, reference);
            assertNotNull(resolved);
            assertEquals("sub.admin", resolved.getName());
        });
    }

    @Test
    public void changedClientIdRejectsOnlyAffectedMapperWithPreExistingAmbiguousReference() {
        // "myclient.sub.admin" is already ambiguous, but renaming an unrelated client must not be blocked by it
        String unrelatedId;
        try (Response response = realm.admin().clients().create(ClientBuilder.create("unrelated").build())) {
            unrelatedId = ApiUtil.getCreatedId(response);
        }
        String ambiguousRole = "sub." + ROLE_NAME;
        realm.admin().clients().get(myclient.getId()).roles().create(new RoleRepresentation(ambiguousRole, null, false));
        String ambiguousMapperId = createMapper("pre-existing-ambiguous-mapper", CLIENT_ID + "." + ambiguousRole);

        ClientResource clientResource = realm.admin().clients().get(unrelatedId);
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("unrelated-renamed");
        clientResource.update(rep);

        assertEquals("unrelated-renamed", clientResource.toRepresentation().getClientId());
        assertEquals(CLIENT_ID + "." + ambiguousRole, getMapperRole(ambiguousMapperId));
        assertEquals(CLIENT_ID + "." + ROLE_NAME, getMapperRole(mapperId));
    }

    @Test
    public void changedClientIdWithWildcardCharacterDoesNotAffectOtherMappers() {
        // the "*" of the client ID must not be treated as a wildcard by the mapper lookup
        createClientWithRole("wild*", ROLE_NAME);
        String wildcardMapperId = createMapper("wildcard-role-mapper", "wild*." + ROLE_NAME);
        createClientWithRole("wildother", ROLE_NAME);
        String otherMapperId = createMapper("wildother-role-mapper", "wildother." + ROLE_NAME);

        String wildcardClientId = realm.admin().clients().findByClientId("wild*").get(0).getId();
        ClientResource clientResource = realm.admin().clients().get(wildcardClientId);
        ClientRepresentation rep = clientResource.toRepresentation();
        rep.setClientId("wild-renamed");
        clientResource.update(rep);

        assertEquals("wild-renamed." + ROLE_NAME, getMapperRole(wildcardMapperId));
        assertEquals("wildother." + ROLE_NAME, getMapperRole(otherMapperId));
    }

    private void createClientWithRole(String clientId, String roleName) {
        String id;
        try (Response response = realm.admin().clients().create(ClientBuilder.create(clientId).build())) {
            id = ApiUtil.getCreatedId(response);
        }
        realm.admin().clients().get(id).roles().create(new RoleRepresentation(roleName, null, false));
    }

    private String createGroupMapper(String name, String group) {
        IdentityProviderMapperRepresentation mapper = new IdentityProviderMapperRepresentation();
        mapper.setIdentityProviderAlias(IDP_ALIAS);
        mapper.setName(name);
        mapper.setIdentityProviderMapper("oidc-hardcoded-group-idp-mapper");
        Map<String, String> config = new HashMap<>();
        config.put("group", group);
        config.put(IdentityProviderMapperModel.SYNC_MODE, IdentityProviderMapperSyncMode.FORCE.toString());
        mapper.setConfig(config);
        try (Response response = realm.admin().identityProviders().get(IDP_ALIAS).addMapper(mapper)) {
            return ApiUtil.getCreatedId(response);
        }
    }

    private void grantManageOnMyClient() {
        UserRepresentation myadmin = realm.admin().users().search("myadmin").get(0);
        UserPolicyRepresentation policy = createUserPolicy(realm, adminPermissionsClient, "Only My Admin User Policy", myadmin.getId());
        createPermission(adminPermissionsClient, myclient.getId(), CLIENTS.getType(), Set.of(VIEW, MANAGE), policy);
    }

    private String createMapper(String name, String role) {
        IdentityProviderMapperRepresentation mapper = new IdentityProviderMapperRepresentation();
        mapper.setIdentityProviderAlias(IDP_ALIAS);
        mapper.setName(name);
        mapper.setIdentityProviderMapper("oidc-hardcoded-role-idp-mapper");
        Map<String, String> config = new HashMap<>();
        config.put("role", role);
        config.put(IdentityProviderMapperModel.SYNC_MODE, IdentityProviderMapperSyncMode.FORCE.toString());
        mapper.setConfig(config);
        try (Response response = realm.admin().identityProviders().get(IDP_ALIAS).addMapper(mapper)) {
            return ApiUtil.getCreatedId(response);
        }
    }

    private String getMapperRole(String id) {
        return getMapperConfig(id, "role");
    }

    private String getMapperConfig(String id, String key) {
        return realm.admin().identityProviders().get(IDP_ALIAS).getMapperById(id).getConfig().get(key);
    }
}
