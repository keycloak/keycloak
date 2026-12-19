package org.keycloak.tests.admin.authz.fgap;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import jakarta.ws.rs.ForbiddenException;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
import org.keycloak.storage.ldap.mappers.LDAPStorageMapper;
import org.keycloak.storage.ldap.mappers.membership.LDAPGroupMapperMode;
import org.keycloak.storage.ldap.mappers.membership.MembershipType;
import org.keycloak.storage.ldap.mappers.membership.group.GroupLDAPStorageMapperFactory;
import org.keycloak.storage.ldap.mappers.membership.group.GroupMapperConfig;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.providers.runonserver.FetchOnServer;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.util.ldap.LDAPEmbeddedServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;
import static org.keycloak.storage.UserStorageProviderModel.IMPORT_ENABLED;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class LDAPUserFederationFilteringTest extends AbstractPermissionTest {

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak realmAdminClient;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    @TempDir
    Path temporaryDirectory;

    @Test
    public void testDeniedLdapOnlyGroupMemberRemainsHiddenAfterImport() throws Exception {
        String baseDn = "dc=fgap-" + KeycloakModelUtils.generateId() + ",dc=org";
        Path ldif = temporaryDirectory.resolve("users.ldif");
        Files.writeString(ldif, """
                dn: ou=People,%1$s
                objectClass: organizationalUnit
                ou: People

                dn: ou=Groups,%1$s
                objectClass: organizationalUnit
                ou: Groups

                dn: uid=ldap-hidden,ou=People,%1$s
                objectClass: inetOrgPerson
                uid: ldap-hidden
                cn: Hidden
                sn: User

                dn: uid=ldap-visible,ou=People,%1$s
                objectClass: inetOrgPerson
                uid: ldap-visible
                cn: Visible
                sn: User

                dn: cn=protected-group,ou=Groups,%1$s
                objectClass: groupOfNames
                cn: protected-group
                member: uid=ldap-hidden,ou=People,%1$s
                """.formatted(baseDn));

        try (TestLDAPServer ldap = new TestLDAPServer(baseDn, ldif)) {
            ldap.init();
            ldap.start();

            ComponentRepresentation provider = new ComponentRepresentation();
            provider.setName("ldap");
            provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
            provider.setProviderType(UserStorageProvider.class.getName());
            provider.setConfig(new MultivaluedHashMap<>());
            provider.getConfig().putSingle(LDAPConstants.CONNECTION_URL, ldap.getConnectionUrl());
            provider.getConfig().putSingle(LDAPConstants.BIND_DN, "uid=admin,ou=system");
            provider.getConfig().putSingle(LDAPConstants.BIND_CREDENTIAL, "secret");
            provider.getConfig().putSingle(LDAPConstants.USERS_DN, "ou=People," + baseDn);
            provider.getConfig().putSingle(LDAPConstants.USERNAME_LDAP_ATTRIBUTE, LDAPConstants.UID);
            provider.getConfig().putSingle(LDAPConstants.RDN_LDAP_ATTRIBUTE, LDAPConstants.UID);
            provider.getConfig().putSingle(LDAPConstants.UUID_LDAP_ATTRIBUTE, "entryUUID");
            provider.getConfig().putSingle(LDAPConstants.USER_OBJECT_CLASSES, "inetOrgPerson");
            provider.getConfig().putSingle(LDAPConstants.EDIT_MODE, UserStorageProvider.EditMode.READ_ONLY.name());
            provider.getConfig().putSingle(IMPORT_ENABLED, Boolean.TRUE.toString());
            String providerId = ApiUtil.getCreatedId(realm.admin().components().add(provider));

            try {
                ComponentRepresentation mapper = new ComponentRepresentation();
                mapper.setName("groups");
                mapper.setParentId(providerId);
                mapper.setProviderId(GroupLDAPStorageMapperFactory.PROVIDER_ID);
                mapper.setProviderType(LDAPStorageMapper.class.getName());
                mapper.setConfig(new MultivaluedHashMap<>());
                mapper.getConfig().putSingle(GroupMapperConfig.GROUPS_DN, "ou=Groups," + baseDn);
                mapper.getConfig().putSingle(GroupMapperConfig.MODE, LDAPGroupMapperMode.LDAP_ONLY.name());
                mapper.getConfig().putSingle(GroupMapperConfig.MEMBERSHIP_LDAP_ATTRIBUTE, LDAPConstants.MEMBER);
                mapper.getConfig().putSingle(GroupMapperConfig.MEMBERSHIP_ATTRIBUTE_TYPE, MembershipType.DN.name());
                mapper.getConfig().putSingle(GroupMapperConfig.USER_ROLES_RETRIEVE_STRATEGY,
                        GroupMapperConfig.LOAD_GROUPS_BY_MEMBER_ATTRIBUTE);
                String mapperId = ApiUtil.getCreatedId(realm.admin().components().add(mapper));
                assertEquals(0, realm.admin().userStorage().syncMapperData(providerId, mapperId, "fedToKeycloak").getFailed());

                GroupRepresentation protectedGroup = realm.admin().groups().groups("protected-group", 0, 10).get(0);
                String groupId = protectedGroup.getId();
                String adminId = realm.admin().users().search("myadmin", true).get(0).getId();
                UserPolicyRepresentation allow = createUserPolicy(realm, adminPermissionsClient, "Allow admin", adminId);
                UserPolicyRepresentation deny = createUserPolicy(Logic.NEGATIVE, realm, adminPermissionsClient, "Deny admin", adminId);
                createAllPermission(adminPermissionsClient, USERS_RESOURCE_TYPE, allow, Set.of(VIEW));
                createPermission(adminPermissionsClient, groupId, GROUPS_RESOURCE_TYPE, Set.of(VIEW), allow);
                createPermission(adminPermissionsClient, groupId, GROUPS_RESOURCE_TYPE, Set.of(VIEW_MEMBERS), deny);

                runOnServer.run(LDAPAssertions.usersAreNotImported());

                var users = realmAdminClient.realm(realm.getName()).users();
                assertThat("The initial LDAP search must exclude the denied group member",
                        users.search("ldap-", 0, 10).stream().map(UserRepresentation::getUsername).toList(),
                        is(List.of("ldap-visible")));

                String hiddenId = runOnServer.fetchString(LDAPAssertions.importedUserHasOnlyLdapMembership(providerId, groupId));

                assertThrows(ForbiddenException.class, () -> users.get(hiddenId).toRepresentation());
                assertThat("The same search must still exclude the denied group member after LDAP import",
                        users.search("ldap-", 0, 10).stream().map(UserRepresentation::getUsername).toList(),
                        is(List.of("ldap-visible")));
            } finally {
                realm.admin().components().component(providerId).remove();
            }
        }
    }

    private static class LDAPAssertions {

        static RunOnServer usersAreNotImported() {
            return session -> {
                var local = UserStoragePrivateUtil.userLocalStorage(session);
                var realmModel = session.getContext().getRealm();
                assertNull(local.getUserByUsername(realmModel, "ldap-hidden"));
                assertNull(local.getUserByUsername(realmModel, "ldap-visible"));
            };
        }

        static FetchOnServer importedUserHasOnlyLdapMembership(String providerId, String groupId) {
            return session -> {
                var realmModel = session.getContext().getRealm();
                var hidden = UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realmModel, "ldap-hidden");
                assertNotNull(hidden);
                assertEquals(providerId, hidden.getFederationLink());
                assertEquals(0L, hidden.getGroupsStream().count());
                assertTrue(session.users().getUserById(realmModel, hidden.getId()).getGroupsStream()
                        .anyMatch(group -> groupId.equals(group.getId())));
                return hidden.getId();
            };
        }
    }

    private static class TestLDAPServer extends LDAPEmbeddedServer implements AutoCloseable {

        TestLDAPServer(String baseDn, Path ldif) {
            super(new Properties());
            this.baseDN = baseDn;
            this.bindHost = "127.0.0.1";
            this.bindPort = 0;
            this.ldifFile = ldif.toString();
            this.directoryServiceFactory = DSF_INMEMORY;
            this.enableSSL = false;
            this.enableStartTLS = false;
        }

        String getConnectionUrl() {
            InetSocketAddress address = (InetSocketAddress) ldapServer.getTransports()[0].getAcceptor().getLocalAddress();
            return "ldap://127.0.0.1:" + address.getPort();
        }

        @Override
        public void close() throws Exception {
            if (ldapServer != null) {
                stopLdapServer();
            }
            if (directoryService != null) {
                shutdownDirectoryService();
            }
        }
    }
}
