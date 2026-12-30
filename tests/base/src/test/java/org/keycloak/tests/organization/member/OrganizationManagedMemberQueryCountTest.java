package org.keycloak.tests.organization.member;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.UserModel;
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
import org.hibernate.SessionEventListener;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

@KeycloakIntegrationTest
public class OrganizationManagedMemberQueryCountTest {

    private static final int ORGANIZATIONS = 10;

    // a realm for each test, so that the organizations and users of a test are removed with it
    @InjectRealm(config = OrganizationManagedMemberQueryCountRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @TestOnServer
    public void managedOrganizationsAreLoadedOncePerSessionWhenNoneManagesTheUser(KeycloakSession session) {
        OrganizationProvider provider = getJpaProvider(session);
        UserModel user = session.users().addUser(session.getContext().getRealm(), "unmanaged-member");
        List<OrganizationModel> organizations = createOrganizations(session, provider, "unmanaged", user);

        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(1L));
        assertThat(getManagedOrganizations(provider, organizations, user), is(empty()));
        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(0L));

        // a membership change in the same session loads the managed organizations again
        OrganizationModel managing = organizations.get(ORGANIZATIONS - 1);
        provider.updateMembershipType(managing, user, MembershipType.MANAGED);
        flush(session);

        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(1L));
        assertThat(getManagedOrganizations(provider, organizations, user), contains(managing));
    }

    @TestOnServer
    public void managedOrganizationsAreLoadedOncePerSessionWhenOneManagesTheUser(KeycloakSession session) {
        OrganizationProvider provider = getJpaProvider(session);
        UserModel user = session.users().addUser(session.getContext().getRealm(), "managed-member");
        List<OrganizationModel> organizations = createOrganizations(session, provider, "managed", user);
        OrganizationModel managing = organizations.get(ORGANIZATIONS - 1);
        provider.updateMembershipType(managing, user, MembershipType.MANAGED);
        flush(session);

        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(1L));
        assertThat(getManagedOrganizations(provider, organizations, user), contains(managing));
        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(0L));

        // a membership change in the same session loads the managed organizations again
        provider.updateMembershipType(managing, user, MembershipType.UNMANAGED);
        flush(session);

        assertThat(countQueries(session, () -> getManagedOrganizations(provider, organizations, user)), is(1L));
        assertThat(getManagedOrganizations(provider, organizations, user), is(empty()));
    }

    private static OrganizationProvider getJpaProvider(KeycloakSession session) {
        // the jpa provider directly, so that the answers are not served by the organization cache
        return session.getProvider(OrganizationProvider.class, "jpa");
    }

    private static List<OrganizationModel> createOrganizations(KeycloakSession session, OrganizationProvider provider, String prefix, UserModel user) {
        List<OrganizationModel> organizations = new ArrayList<>();

        for (int i = 0; i < ORGANIZATIONS; i++) {
            OrganizationModel organization = provider.create(null, prefix + "-" + i, prefix + "-" + i);
            provider.addMember(organization, user);
            organizations.add(organization);
        }

        flush(session);

        return organizations;
    }

    private static List<OrganizationModel> getManagedOrganizations(OrganizationProvider provider, List<OrganizationModel> organizations, UserModel user) {
        return organizations.stream().filter(organization -> provider.isManagedMember(organization, user)).toList();
    }

    private static void flush(KeycloakSession session) {
        getEntityManager(session).flush();
    }

    private static EntityManager getEntityManager(KeycloakSession session) {
        return session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    private static long countQueries(KeycloakSession session, Supplier<?> work) {
        StatementCounter counter = getStatementCounter(session);
        long before = counter.count;
        work.get();
        return counter.count - before;
    }

    private static StatementCounter getStatementCounter(KeycloakSession session) {
        StatementCounter counter = session.getAttribute(StatementCounter.class.getName(), StatementCounter.class);

        if (counter == null) {
            // a listener cannot be removed from the session, so one is added and used for every measured block
            counter = new StatementCounter();
            getEntityManager(session).unwrap(Session.class).addEventListeners(counter);
            session.setAttribute(StatementCounter.class.getName(), counter);
        }

        return counter;
    }

    /**
     * Counts the statements of one session, so that other work on the server does not change the result.
     */
    private static class StatementCounter implements SessionEventListener {

        private long count;

        @Override
        public void jdbcPrepareStatementStart() {
            count++;
        }
    }

    private static class OrganizationManagedMemberQueryCountRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.name("org-managed-member-query-count").organizationsEnabled(true);
        }
    }
}
