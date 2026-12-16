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
package org.keycloak.tests.actions;

import java.util.Map;

import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.models.utils.TimeBasedOTP;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.RequiredActionConfigRepresentation;
import org.keycloak.representations.idm.RequiredActionProviderRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.DeleteCredentialPage;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.tests.utils.PasswordGenerateUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.openqa.selenium.WebElement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class DeleteCredentialMaxAuthAgeTest {

    private static final String ACTION = "delete_credential";
    private static final String PASSWORD = PasswordGenerateUtil.generatePassword();
    private static final String OTP_SECRET = "test-delete-credential-secret";

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = TestUserConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedUser user;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    DeleteCredentialPage deleteCredentialPage;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @AfterEach
    public void resetTime() {
        timeOffSet.set(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void expiredConfirmationRequiresReauthenticationAndNewConfirmation(boolean expireUserSession) {
        setMaxAuthAge(30);
        if (expireUserSession) {
            RealmRepresentation representation = realm.admin().toRepresentation();
            representation.setSsoSessionMaxLifespan(30);
            realm.admin().update(representation);
        }
        String credentialId = loginAndAddOtp();
        openConfirmation(credentialId);
        deleteCredentialPage.assertCurrent();

        timeOffSet.set(35);
        deleteCredentialPage.confirm();

        loginPage.assertCurrent();
        assertEquals(1, countOtpCredentials());

        authenticateWithOtp();
        deleteCredentialPage.assertCurrent();
        assertEquals(1, countOtpCredentials());

        confirmDeletion();
    }

    @Test
    public void freshConfirmationDeletesCredential() {
        setMaxAuthAge(30);
        openConfirmation(loginAndAddOtp());
        deleteCredentialPage.assertCurrent();

        timeOffSet.set(10);
        confirmDeletion();
    }

    @Test
    public void expiredConfirmationCanBeCanceled() {
        setMaxAuthAge(30);
        openConfirmation(loginAndAddOtp());
        deleteCredentialPage.assertCurrent();

        timeOffSet.set(35);
        deleteCredentialPage.cancel();

        assertTrue(oauth.parseLoginResponse().isSuccess());
        assertEquals(1, countOtpCredentials());
    }

    @Test
    public void zeroMaxAgeRequiresActiveAuthenticationOnceForTheAction() {
        setMaxAuthAge(0);
        openConfirmation(loginAndAddOtp());
        loginPage.assertCurrent();

        authenticateWithOtp();
        deleteCredentialPage.assertCurrent();

        timeOffSet.set(10);
        confirmDeletion();
    }

    @Test
    public void customActionAliasStillRequiresReauthentication() {
        String alias = "custom-delete-credential";
        // Keep the confirmation form valid past the default max auth age that applies to the custom alias.
        RealmRepresentation representation = realm.admin().toRepresentation();
        representation.setAccessCodeLifespanUserAction(Constants.KC_ACTION_MAX_AGE * 2);
        realm.admin().update(representation);
        RequiredActionProviderRepresentation action = realm.admin().flows().getRequiredAction(ACTION);
        action.setAlias(alias);
        realm.admin().flows().updateRequiredAction(ACTION, action);

        String credentialId = loginAndAddOtp();
        oauth.loginForm().kcAction(alias + ":" + credentialId).open();
        deleteCredentialPage.assertCurrent();

        timeOffSet.set(Constants.KC_ACTION_MAX_AGE + 5);
        deleteCredentialPage.confirm();

        loginPage.assertCurrent();
        assertEquals(1, countOtpCredentials());

        authenticateWithOtp();
        deleteCredentialPage.assertCurrent();
        assertEquals(1, countOtpCredentials());
    }

    private String loginAndAddOtp() {
        oauth.loginForm().doLogin(user.getUsername(), PASSWORD);
        assertTrue(oauth.parseLoginResponse().isSuccess());

        String realmName = realm.getName();
        String userId = user.getId();
        return runOnServer.fetchString(session -> {
            RealmModel serverRealm = session.realms().getRealmByName(realmName);
            UserModel serverUser = session.users().getUserById(serverRealm, userId);
            return serverUser.credentialManager()
                    .createStoredCredential(OTPCredentialModel.createFromPolicy(serverRealm, OTP_SECRET))
                    .getId();
        });
    }

    private void openConfirmation(String credentialId) {
        oauth.loginForm().kcAction(ACTION + ":" + credentialId).open();
    }

    private void authenticateWithOtp() {
        if (loginPage.isUsernameInputPresent()) {
            loginPage.fillLogin(user.getUsername(), PASSWORD);
        } else {
            loginPage.fillPassword(PASSWORD);
        }
        loginPage.submit();
        WebElement otp = driver.findElement(By.name("otp"));
        otp.sendKeys(new TimeBasedOTP().generateTOTP(OTP_SECRET));
        otp.submit();
    }

    private void confirmDeletion() {
        deleteCredentialPage.confirm();
        assertTrue(oauth.parseLoginResponse().isSuccess());
        assertEquals(0, countOtpCredentials());
    }

    private long countOtpCredentials() {
        return user.admin().credentials().stream()
                .filter(credential -> OTPCredentialModel.TYPE.equals(credential.getType()))
                .count();
    }

    private void setMaxAuthAge(int maxAuthAge) {
        RequiredActionConfigRepresentation config = new RequiredActionConfigRepresentation();
        config.setConfig(Map.of(Constants.MAX_AUTH_AGE_KEY, String.valueOf(maxAuthAge)));
        realm.admin().flows().updateRequiredActionConfig(ACTION, config);
    }

    public static class TestUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("delete-credential-user")
                    .email("delete-credential-user@example.org")
                    .name("Test", "User")
                    .password(PASSWORD)
                    .emailVerified(true);
        }
    }
}
