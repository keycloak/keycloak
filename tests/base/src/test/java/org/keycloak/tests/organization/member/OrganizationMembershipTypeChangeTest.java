package org.keycloak.tests.organization.member;

import java.sql.Connection;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.annotations.TestOnServer;

import org.hibernate.Session;
import org.junit.jupiter.api.Assumptions;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/**
 * A session that already loaded the organizations managing a user must not act on, or cache, a membership type that
 * another transaction changed in the meantime.
 */
@KeycloakIntegrationTest
public class OrganizationMembershipTypeChangeTest {

    // a realm for each test, so that the organizations and users of a test are removed with it
    @InjectRealm(config = OrganizationMembershipTypeChangeRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @TestOnServer
    public void removeMemberKeepsUserWhenMembershipBecameUnmanaged(KeycloakSession session) {
        assumeReadCommitted(session);
        String name = "became-unmanaged";
        createMember(session, name, MembershipType.MANAGED);

        removeMemberAfterMembershipTypeChange(session, name, MembershipType.MANAGED, MembershipType.UNMANAGED);

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), verify -> {
            OrganizationProvider provider = getJpaProvider(verify);
            UserModel user = getUser(verify, name);
            assertThat(user, is(notNullValue()));
            assertThat(provider.isMember(provider.getByAlias(name), user), is(false));
        });
    }

    @TestOnServer
    public void removeMemberDeletesUserWhenMembershipBecameManaged(KeycloakSession session) {
        assumeReadCommitted(session);
        String name = "became-managed";
        createMember(session, name, MembershipType.UNMANAGED);

        removeMemberAfterMembershipTypeChange(session, name, MembershipType.UNMANAGED, MembershipType.MANAGED);

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), verify ->
                assertThat(getUser(verify, name), is(nullValue())));
    }

    @TestOnServer
    public void membershipIsNotCachedWithTheTypeLoadedBeforeTheChange(KeycloakSession session) {
        assumeReadCommitted(session);
        String name = "cached-membership";
        createMember(session, name, MembershipType.UNMANAGED);
        KeycloakSessionFactory factory = session.getKeycloakSessionFactory();

        KeycloakModelUtils.runJobInTransaction(factory, session.getContext(), loading -> {
            OrganizationProvider provider = loading.getProvider(OrganizationProvider.class);
            OrganizationModel organization = provider.getByAlias(name);
            UserModel user = getUser(loading, name);

            // loads the organizations managing the user in this session
            assertThat(provider.isManagedMember(organization, user), is(false));

            changeMembershipType(loading, name, MembershipType.MANAGED);

            // a cache miss here is what stores the membership, with its type, for other sessions
            assertThat(provider.getMemberById(organization, user.getId()), is(notNullValue()));
        });

        KeycloakModelUtils.runJobInTransaction(factory, session.getContext(), verify -> {
            OrganizationProvider provider = verify.getProvider(OrganizationProvider.class);
            assertThat(provider.isManagedMember(provider.getByAlias(name), getUser(verify, name)), is(true));
        });
    }

    private static void createMember(KeycloakSession session, String name, MembershipType membershipType) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), setup -> {
            OrganizationProvider provider = setup.getProvider(OrganizationProvider.class);
            OrganizationModel organization = provider.create(null, name, name);
            UserModel user = setup.users().addUser(setup.getContext().getRealm(), name);
            assertThat(provider.addMember(organization, user), is(true));
            assertThat(provider.updateMembershipType(organization, user, membershipType), is(true));
        });
    }

    private static void removeMemberAfterMembershipTypeChange(KeycloakSession session, String name, MembershipType loaded, MembershipType committed) {
        KeycloakSessionFactory factory = session.getKeycloakSessionFactory();

        KeycloakModelUtils.runJobInTransaction(factory, session.getContext(), removing -> {
            OrganizationProvider provider = getJpaProvider(removing);
            OrganizationModel organization = provider.getByAlias(name);
            UserModel user = getUser(removing, name);

            // loads the organizations managing the user in the removing session
            assertThat(provider.isManagedMember(organization, user), is(MembershipType.MANAGED.equals(loaded)));

            changeMembershipType(removing, name, committed);

            assertThat(provider.removeMember(organization, user), is(true));
        });
    }

    /**
     * Changes the membership type in another transaction, which is committed when this method returns.
     */
    private static void changeMembershipType(KeycloakSession session, String name, MembershipType membershipType) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), changing -> {
            OrganizationProvider provider = changing.getProvider(OrganizationProvider.class);
            assertThat(provider.updateMembershipType(provider.getByAlias(name), getUser(changing, name), membershipType), is(true));
        });
    }

    private static OrganizationProvider getJpaProvider(KeycloakSession session) {
        // the jpa provider directly, so that the membership type is not answered by the organization cache
        return session.getProvider(OrganizationProvider.class, "jpa");
    }

    private static UserModel getUser(KeycloakSession session, String username) {
        return session.users().getUserByUsername(session.getContext().getRealm(), username);
    }

    private static void assumeReadCommitted(KeycloakSession session) {
        int isolation = session.getProvider(JpaConnectionProvider.class).getEntityManager()
                .unwrap(Session.class).doReturningWork(Connection::getTransactionIsolation);
        Assumptions.assumeTrue(isolation == Connection.TRANSACTION_READ_COMMITTED,
                "A transaction reads the membership type committed by another one only under READ COMMITTED");
    }

    private static class OrganizationMembershipTypeChangeRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.name("org-membership-type-change").organizationsEnabled(true);
        }
    }
}
