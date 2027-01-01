package org.keycloak.tests.federation.ldap;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.IntStream;

import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.LDAPStorageProviderFactory;
import org.keycloak.storage.ldap.LDAPUtils;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.mappers.LDAPStorageMapper;
import org.keycloak.storage.ldap.mappers.membership.LDAPGroupMapperMode;
import org.keycloak.storage.ldap.mappers.membership.MembershipType;
import org.keycloak.storage.ldap.mappers.membership.role.RoleLDAPStorageMapperFactory;
import org.keycloak.storage.ldap.mappers.membership.role.RoleMapperConfig;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.providers.runonserver.FetchOnServer;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testsuite.util.LDAPTestUtils;
import org.keycloak.util.ldap.LDAPEmbeddedServer;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;

/**
 * Pages through the members of a role that are stored in LDAP. The members are loaded in several chunks.
 */
@KeycloakIntegrationTest
public class LDAPRoleMembersPaginationTest {

    private static final int USERS = 30;
    private static final int CHUNK = 10;
    // not a divisor of the chunk, so the pages start and end inside of the chunks
    private static final int PAGE = 7;

    private static LDAPEmbeddedServer ldap;

    @InjectRealm(config = RealmConfiguration.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests.federation.ldap", "org.keycloak.testsuite.util"}, lifecycle = LifeCycle.METHOD)
    RunOnServerClient runOnServer;

    private String mapperId;

    @BeforeAll
    public static void startLdap() throws Exception {
        Properties properties = new Properties();
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_DSF, LDAPEmbeddedServer.DSF_INMEMORY);
        try (ServerSocket socket = new ServerSocket(0)) {
            properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_PORT, Integer.toString(socket.getLocalPort()));
        }
        ldap = new LDAPEmbeddedServer(properties);
        ldap.init();
        ldap.start();
    }

    @AfterAll
    public static void stopLdap() throws Exception {
        if (ldap != null) {
            ldap.stop();
        }
    }

    @BeforeEach
    public void configureLdap() {
        String ldapUrl = UriBuilder.newInstance().scheme("ldap").host(ldap.getBindHost()).port(ldap.getBindPort()).build().toString();
        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName("test-ldap");
        provider.setProviderId(LDAPStorageProviderFactory.PROVIDER_NAME);
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(new MultivaluedHashMap<>(Map.of(
                LDAPConstants.CONNECTION_URL, List.of(ldapUrl),
                LDAPConstants.USERS_DN, List.of("ou=People,dc=keycloak,dc=org"),
                LDAPConstants.BIND_DN, List.of("uid=admin,ou=system"),
                LDAPConstants.BIND_CREDENTIAL, List.of("secret"),
                LDAPConstants.EDIT_MODE, List.of(UserStorageProvider.EditMode.WRITABLE.name()),
                LDAPConstants.MAX_CONDITIONS, List.of(Integer.toString(CHUNK)),
                UserStorageProviderModel.CACHE_POLICY, List.of(UserStorageProviderModel.CachePolicy.NO_CACHE.name()))));
        String ldapId = ApiUtil.getCreatedId(managedRealm.admin().components().add(provider));

        ComponentRepresentation mapper = new ComponentRepresentation();
        mapper.setName("rolesMapper");
        mapper.setProviderId(RoleLDAPStorageMapperFactory.PROVIDER_ID);
        mapper.setProviderType(LDAPStorageMapper.class.getName());
        mapper.setParentId(ldapId);
        mapper.setConfig(new MultivaluedHashMap<>(Map.of(
                RoleMapperConfig.ROLES_DN, List.of("ou=RealmRoles,dc=keycloak,dc=org"),
                RoleMapperConfig.USE_REALM_ROLES_MAPPING, List.of("true"),
                RoleMapperConfig.MODE, List.of(LDAPGroupMapperMode.LDAP_ONLY.name()))));
        mapperId = ApiUtil.getCreatedId(managedRealm.admin().components().add(mapper));
        runOnServer.run(ServerCode.seedLdap(USERS));
    }

    @Test
    public void testMembersByDn() {
        assertPages();
    }

    @Test
    public void testMembersByUsername() {
        managedRealm.updateComponent(mapperId, mapper -> {
            mapper.getConfig().putSingle(RoleMapperConfig.MEMBERSHIP_ATTRIBUTE_TYPE, MembershipType.UID.name());
            mapper.getConfig().putSingle(RoleMapperConfig.MEMBERSHIP_LDAP_ATTRIBUTE, "description");
            mapper.getConfig().putSingle(RoleMapperConfig.MEMBERSHIP_USER_LDAP_ATTRIBUTE, LDAPConstants.UID);
        });
        assertPages();
    }

    /**
     * The LDAP server of the test does not maintain "memberOf", so another attribute of the users has the DN of the role.
     */
    @Test
    public void testMembersByMemberOf() {
        useMemberOf();
        assertPages();
    }

    @Test
    public void testRenamedMemberIsUpdated() {
        useMemberOf();
        listMembers(0, 100);
        assertRenamedMemberIsUpdated("old-name");
        // a different username, although equalsIgnoreCase accepts the long s
        assertRenamedMemberIsUpdated("u\u017Fer5");
    }

    private void assertRenamedMemberIsUpdated(String oldName) {
        // as if the user was renamed in LDAP after the import
        runOnServer.run(ServerCode.renameLocalUser("user5", oldName));

        assertThat(listMembers(0, 100), hasItem("user5"));
        assertThat(managedRealm.admin().users().searchByUsername(oldName, true), is(empty()));
    }

    private void useMemberOf() {
        managedRealm.updateComponent(mapperId, mapper -> {
            mapper.getConfig().putSingle(RoleMapperConfig.USER_ROLES_RETRIEVE_STRATEGY, RoleMapperConfig.GET_ROLES_FROM_USER_MEMBEROF_ATTRIBUTE);
            mapper.getConfig().putSingle(RoleMapperConfig.MEMBEROF_LDAP_ATTRIBUTE, "street");
        });
    }

    private void assertPages() {
        // the first listing imports the users
        List<String> members = listMembers(0, 100);
        assertThat(members, containsInAnyOrder(IntStream.range(0, USERS).mapToObj(i -> "user" + i).toArray()));
        assertThat(listAllPages(), is(members));

        // one user has to be imported again, in a chunk with users that exist
        runOnServer.run(ServerCode.removeLocalUser("user12"));
        assertThat(listAllPages(), is(members));

        // the import of a user that is not linked to the provider is refused, and must not shrink or shift a page
        runOnServer.run(ServerCode.unlinkLocalUser("user3"));
        List<String> remaining = new ArrayList<>(members);
        remaining.remove("user3");
        assertThat(listAllPages(), is(remaining));
    }

    @Test
    public void testChangedDnIsUpdated() {
        listMembers(0, 100);
        String dn = runOnServer.fetchString(ServerCode.getLocalDn("user5"));
        runOnServer.run(ServerCode.setLocalDn("user5", "uid=user5,ou=Old,dc=keycloak,dc=org"));

        listMembers(0, 100);
        assertThat(runOnServer.fetchString(ServerCode.getLocalDn("user5")), is(dn));
    }

    @Test
    public void testImportedUsersAreNotLoadedOneByOne() {
        listMembers(0, 100);
        long queries = runOnServer.fetch(ServerCode.countQueriesOfPage(USERS - 5, 5), Long.class);
        assertThat(queries, lessThan((long) USERS));
    }

    private List<String> listMembers(int first, int max) {
        return managedRealm.admin().roles().get("members").getUserMembers(first, max).stream().map(UserRepresentation::getUsername).toList();
    }

    private List<String> listAllPages() {
        List<String> members = new ArrayList<>();
        List<String> page;
        do {
            page = listMembers(members.size(), PAGE);
            members.addAll(page);
        } while (page.size() == PAGE);
        return members;
    }

    public static class RealmConfiguration implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.roles("members");
        }
    }

    // Keep server-side lambdas separate from the client-side LDAP server and admin client dependencies.
    public static class ServerCode {

        public static RunOnServer seedLdap(int users) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                ComponentModel model = LDAPTestUtils.getLdapProviderModel(realm);
                LDAPStorageProvider provider = LDAPTestUtils.getLdapProvider(session, model);
                LDAPTestUtils.removeAllLDAPUsers(provider, realm);
                LDAPTestUtils.removeAllLDAPRoles(session, realm, model, "rolesMapper");
                LDAPObject role = LDAPTestUtils.getRoleMapper(LDAPTestUtils.getSubcomponentByName(realm, model, "rolesMapper"), provider, realm)
                        .createLDAPRole("members");
                for (int i = 0; i < users; i++) {
                    addMember(provider, role, LDAPTestUtils.addLDAPUser(provider, realm, "user" + i, "First", "Last", "user" + i + "@email.org", null, "1234"));
                    if (i == 8) {
                        // a member without an entry in LDAP
                        LDAPObject missing = LDAPTestUtils.addLDAPUser(provider, realm, "missing", "First", "Last", "missing@email.org", null, "1234");
                        addMember(provider, role, missing);
                        provider.getLdapIdentityStore().remove(missing);
                    }
                }
            };
        }

        private static void addMember(LDAPStorageProvider provider, LDAPObject role, LDAPObject user) {
            LDAPUtils.addMember(provider, MembershipType.DN, LDAPConstants.MEMBER, "not-used", role, user);
            LDAPUtils.addMember(provider, MembershipType.UID, "description", LDAPConstants.UID, role, user);
            user.setSingleAttribute("street", role.getDn().toString());
            provider.getLdapIdentityStore().update(user);
        }

        public static RunOnServer removeLocalUser(String username) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                UserStoragePrivateUtil.userLocalStorage(session)
                        .removeUser(realm, UserStoragePrivateUtil.userLocalStorage(session).getUserByUsername(realm, username));
            };
        }

        public static RunOnServer renameLocalUser(String username, String newUsername) {
            return session -> UserStoragePrivateUtil.userLocalStorage(session)
                    .getUserByUsername(session.getContext().getRealm(), username).setUsername(newUsername);
        }

        public static RunOnServer unlinkLocalUser(String username) {
            return session -> UserStoragePrivateUtil.userLocalStorage(session)
                    .getUserByUsername(session.getContext().getRealm(), username).setFederationLink(null);
        }

        public static RunOnServer setLocalDn(String username, String dn) {
            return session -> UserStoragePrivateUtil.userLocalStorage(session)
                    .getUserByUsername(session.getContext().getRealm(), username).setSingleAttribute(LDAPConstants.LDAP_ENTRY_DN, dn);
        }

        public static FetchOnServer getLocalDn(String username) {
            return session -> UserStoragePrivateUtil.userLocalStorage(session)
                    .getUserByUsername(session.getContext().getRealm(), username).getFirstAttribute(LDAPConstants.LDAP_ENTRY_DN);
        }

        public static FetchOnServer countQueriesOfPage(int first, int max) {
            return session -> {
                RealmModel realm = session.getContext().getRealm();
                RoleModel role = realm.getRole("members");
                Statistics statistics = session.getProvider(JpaConnectionProvider.class).getEntityManager()
                        .getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
                boolean wasEnabled = statistics.isStatisticsEnabled();
                statistics.setStatisticsEnabled(true);
                statistics.clear();
                try {
                    List<UserModel> page = session.users().getRoleMembersStream(realm, role, first, max).toList();
                    if (page.size() != max) {
                        throw new AssertionError("Expected " + max + " members but got " + page.size());
                    }
                    return statistics.getPrepareStatementCount();
                } finally {
                    statistics.setStatisticsEnabled(wasEnabled);
                }
            };
        }
    }
}
