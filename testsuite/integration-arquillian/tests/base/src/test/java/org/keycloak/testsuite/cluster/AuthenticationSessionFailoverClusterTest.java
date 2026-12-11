/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.testsuite.cluster;

import java.io.IOException;

import jakarta.mail.MessagingException;

import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.cookie.CookieType;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.testsuite.pages.LoginPasswordUpdatePage;
import org.keycloak.testsuite.pages.LoginUpdateProfilePage;

import org.infinispan.Cache;
import org.jboss.arquillian.graphene.page.Page;
import org.junit.Test;
import org.junit.jupiter.api.Assertions;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.WebDriver;

import static org.keycloak.testsuite.util.WaitUtils.pause;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class AuthenticationSessionFailoverClusterTest extends AbstractFailoverClusterTest {

    @Page
    protected LoginPasswordUpdatePage updatePasswordPage;


    @Page
    protected LoginUpdateProfilePage updateProfilePage;


    @Test
    public void failoverDuringAuthentication() throws Exception {

        boolean expectSuccessfulFailover = SESSION_CACHE_OWNERS >= 2;

        log.info("AUTHENTICATION FAILOVER TEST: cluster size = " + getClusterSize() + ", session-cache owners = " + SESSION_CACHE_OWNERS
                + " --> Testsing for " + (expectSuccessfulFailover ? "" : "UN") + "SUCCESSFUL session failover.");

        assertEquals(2, getClusterSize());

        failoverTest(expectSuccessfulFailover);
    }


    protected void failoverTest(boolean expectSuccessfulFailover) throws IOException, MessagingException {
        oauth.openLoginForm();

        String cookieValue1 = getAuthSessionCookieValue(driver);

        // Login and assert on "updateProfile" page
        loginPage.login("login-test", "password");
        updateProfilePage.assertCurrent();

        // Cookie didn't change
        Assertions.assertEquals(cookieValue1, getAuthSessionCookieValue(driver));

        log.info("Authentication session cookie: " + cookieValue1);

        // Determine which node owns the auth session in the cache and kill it
        int ownerNodeIndex = findSessionOwnerNodeIndex(cookieValue1);
        log.info("Auth session owner is backend node " + ownerNodeIndex);
        setCurrentFailNodeIndex(ownerNodeIndex);

        failure();
        pause(REBALANCE_WAIT);
        logFailoverSetup();

        // Trigger the action now
        updateProfilePage.prepareUpdate().firstName("John").lastName("Doe3").email("john@doe3.com").submit();

        if (expectSuccessfulFailover) {
            //Action was successful
            updatePasswordPage.assertCurrent();

        } else {
            loginPage.assertCurrent();
            String error = loginPage.getError();
            log.info("Failover not successful as expected. Error on login page: " + error);
            Assertions.assertNotNull(error);

            loginPage.login("login-test", "password");
            updateProfilePage.prepareUpdate().firstName("John").lastName("Doe3").email("john@doe3.com").submit();
        }


        updatePasswordPage.assertCurrent();

        // Successfully update password and assert user logged
        updatePasswordPage.changePassword("password", "password");
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    private int findSessionOwnerNodeIndex(String cookieValue) {
        Boolean ownedByNode0 = getTestingClientFor(backendNode(0)).server("test").fetch(session -> {
            String authSessionId = new AuthenticationSessionManager(session).decodeBase64AndValidateSignature(cookieValue);
            Cache<Object, Object> cache = session.getProvider(InfinispanConnectionProvider.class)
                    .getCache(InfinispanConnectionProvider.AUTHENTICATION_SESSIONS_CACHE_NAME);
            return cache.getAdvancedCache().getDistributionManager()
                    .getCacheTopology().getDistribution(authSessionId).isPrimary();
        }, Boolean.class);
        return Boolean.TRUE.equals(ownedByNode0) ? 0 : 1;
    }

    public static String getAuthSessionCookieValue(WebDriver driver) {
        Cookie authSessionCookie = driver.manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName());
        Assertions.assertNotNull(authSessionCookie);
        return authSessionCookie.getValue();
    }
}
