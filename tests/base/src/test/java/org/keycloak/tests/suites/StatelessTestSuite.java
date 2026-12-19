package org.keycloak.tests.suites;

import org.keycloak.common.Profile;
import org.keycloak.testframework.infinispan.CacheType;
import org.keycloak.testframework.injection.SuiteSupport;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.admin.client.SessionTest;
import org.keycloak.tests.admin.concurrency.ConcurrentLoginTest;
import org.keycloak.tests.cli.admin.KcAdmSessionTest;
import org.keycloak.tests.db.AsyncCommitHqlTest;
import org.keycloak.tests.db.JdbcPingReconnectCacheClearTest;
import org.keycloak.tests.forms.AuthenticationSessionUserTest;
import org.keycloak.tests.forms.RecoveryAuthnCodesAuthenticatorTest;
import org.keycloak.tests.loginfailures.LoginFailureExpirationTest;
import org.keycloak.tests.model.AuthenticationSessionExpirationTest;
import org.keycloak.tests.model.AuthenticationSessionProviderTest;
import org.keycloak.tests.model.SingleUseProviderTest;
import org.keycloak.tests.model.UserSessionProviderOfflineTest;
import org.keycloak.tests.model.UserSessionProviderTest;
import org.keycloak.tests.oauth.RefreshTokenTimeoutsTest;
import org.keycloak.tests.oidc.LightWeightAccessTokenTest;
import org.keycloak.tests.organization.member.OrganizationMemberTest;
import org.keycloak.tests.session.SessionTimeoutValidationTest;
import org.keycloak.tests.sessionlimits.UserSessionLimitsTest;

import org.junit.platform.suite.api.AfterSuite;
import org.junit.platform.suite.api.BeforeSuite;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

@Suite
@SelectClasses({
        SessionTest.class,
        ConcurrentLoginTest.class,
        RefreshTokenTimeoutsTest.class,
        UserSessionProviderTest.class,
        UserSessionProviderOfflineTest.class,
        UserSessionLimitsTest.class,
        SessionTimeoutValidationTest.class,
        LoginFailureExpirationTest.class,
        OrganizationMemberTest.class,
        KcAdmSessionTest.class,
        RecoveryAuthnCodesAuthenticatorTest.class,
        AsyncCommitHqlTest.class,
        AuthenticationSessionExpirationTest.class,
        AuthenticationSessionProviderTest.class,
        AuthenticationSessionUserTest.class,
        SingleUseProviderTest.class,
        JdbcPingReconnectCacheClearTest.class,
        LightWeightAccessTokenTest.class
})
public class StatelessTestSuite {

    @BeforeSuite
    public static void beforeSuite() {
        SuiteSupport.startSuite()
                .registerServerConfig(StatelessServerConfig.class);
    }

    @AfterSuite
    public static void afterSuite() {
        SuiteSupport.stopSuite();
    }

    public static class StatelessServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.STATELESS)
                    .cache(CacheType.ISPN)
                    .cacheEmbeddedClusterName("C1");
        }
    }
}
