package org.keycloak.tests.cluster;

import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.LoginPasswordUpdatePage;
import org.keycloak.testframework.ui.page.LoginUpdateProfilePage;

import org.infinispan.Cache;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@KeycloakIntegrationTest(config = ClusterFailoverServerConfig.class)
public class AuthenticationSessionFailoverClusterTest extends AbstractFailoverClusterTest {

    @InjectPage
    protected LoginPasswordUpdatePage updatePasswordPage;

    @InjectPage
    protected LoginUpdateProfilePage updateProfilePage;

    @Test
    public void failoverDuringAuthentication() {
        // Authentication-session caches are forced to at least two owners
        // (CacheConfigurator.ensureMinimumOwners), so failover must succeed even when
        // -Dsession.cache.owners=1.
        boolean expectSuccessfulFailover = true;

        log.infof("AUTHENTICATION FAILOVER TEST: cluster size = %d, session-cache owners = %d --> testing for %sSUCCESSFUL session failover",
                getClusterSize(), SESSION_CACHE_OWNERS, expectSuccessfulFailover ? "" : "UN");

        assertEquals(2, getClusterSize());
        failoverTest(expectSuccessfulFailover);
    }

    private void failoverTest(boolean expectSuccessfulFailover) {
        oauth.openLoginForm();

        String cookieValue1 = ClusterTestUtils.getAuthSessionCookieValue(driver.driver());

        loginPage.fillLogin("login-test", "password");
        loginPage.submit();
        updateProfilePage.assertCurrent();

        // Cookie didn't change
        Assertions.assertEquals(cookieValue1, ClusterTestUtils.getAuthSessionCookieValue(driver.driver()));

        // Determine which node owns the auth session in the cache and kill it
        int ownerNodeIndex = findSessionOwnerNodeIndex(cookieValue1);
        log.infof("Auth session owner is backend node %d", ownerNodeIndex);
        setCurrentFailNodeIndex(ownerNodeIndex);

        failure();
        pause(REBALANCE_WAIT);
        logFailoverSetup();

        updateProfilePage.prepareUpdate().firstName("John").lastName("Doe3").email("john@doe3.com").submit();

        if (expectSuccessfulFailover) {
            updatePasswordPage.assertCurrent();
        } else {
            loginPage.assertCurrent();
            assertNotNull(loginPage.getErrorMessage().orElse(null));

            loginPage.fillLogin("login-test", "password");
            loginPage.submit();
            updateProfilePage.prepareUpdate().firstName("John").lastName("Doe3").email("john@doe3.com").submit();
        }

        updatePasswordPage.assertCurrent();
        updatePasswordPage.changePassword("password", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    private int findSessionOwnerNodeIndex(String cookieValue) {
        Boolean ownedByNode0 = getTestingClientFor(backendNode(0)).server().fetch(session -> {
            String authSessionId = new AuthenticationSessionManager(session)
                    .decodeBase64AndValidateSignature(cookieValue);
            Cache<Object, Object> cache = session.getProvider(InfinispanConnectionProvider.class)
                    .getCache(InfinispanConnectionProvider.AUTHENTICATION_SESSIONS_CACHE_NAME);
            return cache.getAdvancedCache().getDistributionManager()
                    .getCacheTopology().getDistribution(authSessionId).isPrimary();
        }, Boolean.class);
        return Boolean.TRUE.equals(ownedByNode0) ? 0 : 1;
    }
}
