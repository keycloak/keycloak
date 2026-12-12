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
package org.keycloak.tests.saml;

import org.keycloak.common.Profile;
import org.keycloak.representations.idm.RequiredActionProviderRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A SAML response that {@code SamlProtocol#authenticated} turns into an error (here: an e-mail NameID is
 * requested for a user without an e-mail address) is returned as a response rather than thrown, so it must
 * not be recorded as the user's last successful authentication.
 */
@KeycloakIntegrationTest(config = LastSuccessfulAuthenticationSamlTest.ServerConfig.class)
public class LastSuccessfulAuthenticationSamlTest extends AbstractSamlTest {

    private static final String SSO_URL_NAME = "sales-post";

    // METHOD lifecycle: the other test's successful login must not leave a timestamp behind for this one.
    @InjectUser(lifecycle = LifeCycle.METHOD, config = NoEmailUserConfig.class)
    ManagedUser user;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @Test
    public void nameIdFailureDoesNotRecordLastSuccessfulAuthentication() throws Exception {
        samlRealm.updateClientWithCleanup(SAML_CLIENT_ID_SALES_POST,
                client -> client.attribute("saml_name_id_format", "email"));

        loginViaIdpInitiatedSso();

        UserRepresentation rep = user.admin().toRepresentation();
        assertNull(rep.getLastSuccessfulAuthentication(), "an error response must not count as a successful authentication");
        assertTrue(rep.getAttributes() == null || rep.getAttributes().keySet().stream()
                        .noneMatch(name -> name.startsWith("aud_usr_last-login")),
                "no per-client last-login attribute must be written either");
    }

    @Test
    public void successfulSamlLoginRecordsLastSuccessfulAuthentication() throws Exception {
        samlRealm.updateClientWithCleanup(SAML_CLIENT_ID_SALES_POST,
                client -> client.attribute("saml_name_id_format", "username"));

        loginViaIdpInitiatedSso();

        UserRepresentation rep = user.admin().toRepresentation();
        assertNotNull(rep.getLastSuccessfulAuthentication(), "the same login with a resolvable NameID is recorded");
        assertTrue(rep.getAttributes().keySet().stream().anyMatch(name -> name.startsWith("aud_usr_last-login_")));
    }

    private void loginViaIdpInitiatedSso() throws Exception {
        // A user without an e-mail would otherwise be stopped by the VERIFY_PROFILE required action before the
        // SAML response (and its NameID) is ever built.
        RequiredActionProviderRepresentation verifyProfile = samlRealm.admin().flows().getRequiredAction("VERIFY_PROFILE");
        boolean wasEnabled = verifyProfile.isEnabled();
        verifyProfile.setEnabled(false);
        samlRealm.admin().flows().updateRequiredAction("VERIFY_PROFILE", verifyProfile);
        try {
            driver.open(getAuthServerRealmBase(REALM_NAME).toString());
            driver.cookies().deleteAll();
            user.admin().logout();
            driver.open(getAuthServerRealmBase(REALM_NAME) + "/protocol/saml/clients/" + SSO_URL_NAME);
            loginPage.assertCurrent();
            loginPage.fillLogin(user.getUsername(), user.getPassword());
            loginPage.submit();
        } finally {
            verifyProfile.setEnabled(wasEnabled);
            samlRealm.admin().flows().updateRequiredAction("VERIFY_PROFILE", verifyProfile);
        }
        // Authentication itself completed in both scenarios; only what the SAML protocol did afterwards differs.
        assertEquals(1, user.admin().getUserSessions().size(), "the login must have got past authentication");
    }

    public static class NoEmailUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("saml-no-email-user")
                    .password("password")
                    .firstName("No")
                    .lastName("Email");
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.USER_LAST_SUCCESSFUL_AUTHENTICATION);
        }
    }
}
