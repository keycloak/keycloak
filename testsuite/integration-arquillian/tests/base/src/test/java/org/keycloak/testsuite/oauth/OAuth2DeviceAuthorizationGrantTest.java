/*
 * Copyright 2019 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.testsuite.oauth;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientsResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.common.Profile;
import org.keycloak.events.Errors;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.Constants;
import org.keycloak.models.OAuth2DeviceConfig;
import org.keycloak.models.utils.DefaultAuthenticationFlows;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.TimeBasedOTP;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.grants.device.endpoints.DeviceEndpoint;
import org.keycloak.protocol.oidc.grants.device.endpoints.UserCodeLocation;
import org.keycloak.protocol.oidc.representations.OIDCConfigurationRepresentation;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.UserInfo;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testsuite.AbstractKeycloakTest;
import org.keycloak.testsuite.AssertEvents;
import org.keycloak.testsuite.admin.AdminApiUtil;
import org.keycloak.testsuite.events.TestEventsListenerProviderFactory;
import org.keycloak.testsuite.forms.LevelOfAssuranceFlowTest;
import org.keycloak.testsuite.pages.ErrorPage;
import org.keycloak.testsuite.pages.LoginTotpPage;
import org.keycloak.testsuite.pages.OAuth2DeviceVerificationPage;
import org.keycloak.testsuite.pages.OAuthGrantPage;
import org.keycloak.testsuite.util.ContainerAssume;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.OAuthClient;
import org.keycloak.testsuite.util.oauth.PkceGenerator;
import org.keycloak.testsuite.util.oauth.device.DeviceAuthorizationResponse;
import org.keycloak.util.BasicAuthHelper;

import org.apache.http.NameValuePair;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.message.BasicNameValuePair;
import org.jboss.arquillian.graphene.page.Page;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.jupiter.api.Assertions;
import org.openqa.selenium.Cookie;

import static org.junit.Assert.assertTrue;

import static org.keycloak.models.OAuth2DeviceConfig.DEFAULT_OAUTH2_DEVICE_CODE_LIFESPAN;
import static org.keycloak.models.OAuth2DeviceConfig.DEFAULT_OAUTH2_DEVICE_POLLING_INTERVAL;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @author <a href="mailto:h2-wada@nri.co.jp">Hiroyuki Wada</a>
 */
public class OAuth2DeviceAuthorizationGrantTest extends AbstractKeycloakTest {

    private static String userId;

    private static final String REALM_NAME = "test";
    private static final String DEVICE_APP = "test-device";
    private static final String DEVICE_APP_SECRET = "secret";
    private static final String DEVICE_APP_PUBLIC = "test-device-public";
    private static final String DEVICE_APP_PUBLIC_CUSTOM_CONSENT = "test-device-public-custom-consent";
    private static final String DEVICE_APP_WITHOUT_SCOPES = "test-device-without-scopes";
    private static final String SHORT_DEVICE_FLOW_URL = "https://keycloak.org/device";
    private static final String DEVICE_LOGIN_ACR_USER = "device-login-acr";

    @Rule
    public AssertEvents events = new AssertEvents(this);

    @Page
    protected OAuth2DeviceVerificationPage verificationPage;

    @Page
    protected OAuthGrantPage grantPage;

    @Page
    protected ErrorPage errorPage;

    @Page
    protected LoginTotpPage loginTotpPage;

    private final TimeBasedOTP totp = new TimeBasedOTP();

    @Override
    public void addTestRealms(List<RealmRepresentation> testRealms) {
        RealmBuilder realm = RealmBuilder.create().name(REALM_NAME)
                .eventsListeners(TestEventsListenerProviderFactory.PROVIDER_ID);


        ClientRepresentation app = ClientBuilder.create()
                .id(KeycloakModelUtils.generateId())
                .clientId(DEVICE_APP)
                .secret("secret")
                .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
                .build();
        realm.clients(app);

        ClientRepresentation appPublic = ClientBuilder.create().id(KeycloakModelUtils.generateId()).publicClient()
            .clientId(DEVICE_APP_PUBLIC).attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
            .redirectUris(OAuthClient.APP_ROOT + "/auth")
            .build();
        realm.clients(appPublic);

        ClientRepresentation appPublicCustomConsent = ClientBuilder.create().id(KeycloakModelUtils.generateId()).publicClient()
                .clientId(DEVICE_APP_PUBLIC_CUSTOM_CONSENT).attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
                .consentRequired(true)
                .attribute(ClientScopeModel.DISPLAY_ON_CONSENT_SCREEN, "true")
                .attribute(ClientScopeModel.CONSENT_SCREEN_TEXT, "This is the custom consent screen text.")
                .build();
        realm.clients(appPublicCustomConsent);

        ClientRepresentation appWithoutScopes = ClientBuilder.create().publicClient()
                .id(KeycloakModelUtils.generateId())
                .clientId(DEVICE_APP_WITHOUT_SCOPES)
                .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true")
                .build();
        realm.clients(appWithoutScopes);

        userId = KeycloakModelUtils.generateId();
        UserRepresentation user = UserBuilder.create()
                .id(userId)
                .username("device-login")
                .email("device-login@localhost")
                .password("password")
                .attribute("phoneNumber","211211211")
                .build();
        realm.users(user);

        // Dedicated user so OTP is not attached to the shared device-login account
        realm.users(UserBuilder.create().id(KeycloakModelUtils.generateId()).username(DEVICE_LOGIN_ACR_USER)
                .email("device-login-acr@localhost").password("password").totpSecret("totpSecret").build());

        testRealms.add(realm.build());
    }

    @Before
    public void resetConfig() {
        RealmRepresentation realm = getAdminClient().realm(REALM_NAME).toRepresentation();
        realm.setOAuth2DeviceCodeLifespan(60);
        realm.setOAuth2DevicePollingInterval(5);
        getAdminClient().realm(REALM_NAME).update(realm);
    }

    @Test
    public void testConfidentialClient() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        // Verify user code from verification page using browser
        openVerificationPage(response.getVerificationUri());
        verificationPage.assertCurrent();
        verificationPage.submit(response.getUserCode());

        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT);
        grantPage.accept();

        verificationPage.assertApprovedPage();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);
    }

    @Test
    public void testMinimumAcrValueEnforced() throws Exception {
        LevelOfAssuranceFlowTest.configureStepUpFlow(REALM_NAME, testingClient);
        getTestingClient().testing().setTestingInfinispanTimeService();

        ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP);
        ClientRepresentation clientRep = client.toRepresentation();
        Map<String, String> originalAttributes = clientRep.getAttributes() == null ? new HashMap<>() : new HashMap<>(clientRep.getAttributes());
        if (clientRep.getAttributes() == null) {
            clientRep.setAttributes(new HashMap<>());
        }
        clientRep.getAttributes().put(Constants.ACR_LOA_MAP, "{\"copper\":0,\"silver\":1,\"gold\":2}");
        OIDCAdvancedConfigWrapper.fromClientRepresentation(clientRep).setMinimumAcrValue("gold");
        client.update(clientRep);

        try {
            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
            DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();
            Assertions.assertEquals(200, response.getStatusCode());

            openVerificationPage(response.getVerificationUri());
            verificationPage.assertCurrent();
            verificationPage.submit(response.getUserCode());

            loginPage.assertCurrent();
            oauth.fillLoginForm(DEVICE_LOGIN_ACR_USER, "password");

            // Password alone must not finish authorization when minimum ACR requires OTP
            loginTotpPage.assertCurrent();
            AccessTokenResponse pendingResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());
            Assertions.assertEquals(400, pendingResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", pendingResponse.getError());
            assertNull(pendingResponse.getAccessToken());
            assertNull(pendingResponse.getIdToken());

            loginTotpPage.login(totp.generateTOTP("totpSecret"));
            grantPage.assertCurrent();
            grantPage.accept();
            verificationPage.assertApprovedPage();

            timeOffSet.set(5); // honor device polling interval after the pending token poll
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());
            Assertions.assertEquals(200, tokenResponse.getStatusCode());
            Assertions.assertEquals("gold", oauth.verifyToken(tokenResponse.getAccessToken()).getAcr());
            Assertions.assertEquals("gold", oauth.verifyIDToken(tokenResponse.getIdToken()).getAcr());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
            timeOffSet.set(0);
            clientRep = client.toRepresentation();
            clientRep.setAttributes(new HashMap<>(originalAttributes));
            client.update(clientRep);
            RealmRepresentation realm = adminClient.realm(REALM_NAME).toRepresentation();
            realm.setBrowserFlow(DefaultAuthenticationFlows.BROWSER_FLOW);
            adminClient.realm(REALM_NAME).update(realm);
        }
    }

    @Test
    public void testPublicClient() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);
    }


    @Test
    public void testCustomVerificationUri() throws Exception {
        // Device Authorization Request from device
        try {
            RealmResource testRealm = adminClient.realm(REALM_NAME);
            RealmRepresentation realmRep = testRealm.toRepresentation();
            realmRep.getAttributes().put(DeviceEndpoint.SHORT_VERIFICATION_URI, SHORT_DEVICE_FLOW_URL);
            testRealm.update(realmRep);
            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP_PUBLIC);
            DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

            Assertions.assertEquals(200, response.getStatusCode());
            assertNotNull(response.getDeviceCode());
            assertNotNull(response.getUserCode());
            Assertions.assertEquals(SHORT_DEVICE_FLOW_URL,response.getVerificationUri());
            Assertions.assertEquals(SHORT_DEVICE_FLOW_URL + "?user_code=" + response.getUserCode(),response.getVerificationUriComplete());
        } finally {
            RealmResource testRealm = adminClient.realm(REALM_NAME);
            RealmRepresentation realmRep = testRealm.toRepresentation();
            realmRep.getAttributes().remove("shortVerificationUri");
            testRealm.update(realmRep);
        }
    }

    @Test
    public void testUserCodeInPath() {
        try {
            RealmResource testRealm = adminClient.realm(REALM_NAME);
            RealmRepresentation realmRep = testRealm.toRepresentation();
            realmRep.getAttributes().put(DeviceEndpoint.USER_CODE_LOCATION, UserCodeLocation.PATH_PARAM.toString());
            testRealm.update(realmRep);
            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP_PUBLIC);
            DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

            Assert.assertEquals(200, response.getStatusCode());
            assertNotNull(response.getDeviceCode());
            assertNotNull(response.getUserCode());
            assertNotNull(response.getVerificationUri());

            assertTrue(response.getVerificationUriComplete().endsWith("/" + response.getUserCode()));

            openVerificationPage(response.getVerificationUriComplete());
            loginPage.assertCurrent();
        } finally {
            RealmResource testRealm = adminClient.realm(REALM_NAME);
            RealmRepresentation realmRep = testRealm.toRepresentation();
            realmRep.getAttributes().remove(DeviceEndpoint.USER_CODE_LOCATION);
            testRealm.update(realmRep);
        }
    }

    @Test
    public void testVerifyHolderOfDeviceCode() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        assertEquals(60, response.getExpiresIn());
        assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);

        for (Cookie cookie : driver.manage().getCookies()) {
            driver.manage().deleteCookie(cookie);
        }

        oauth.openLoginForm();

        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC_CUSTOM_CONSENT);

        oauth.fillLoginForm("device-login", "password");

        for (Cookie cookie : driver.manage().getCookies()) {
            driver.manage().deleteCookie(cookie);
        }

        oauth.openLoginForm();

        response = oauth.device().doDeviceAuthorizationRequest();

        openVerificationPage(response.getVerificationUriComplete());

        // Consent
        Assertions.assertTrue(grantPage.getDisplayedGrants().contains("This is the custom consent screen text."));
        grantPage.accept();

        oauth.client(DEVICE_APP_PUBLIC);

        // Token request from device
        tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        assertEquals(400, tokenResponse.getStatusCode());
        assertEquals("unauthorized client", tokenResponse.getErrorDescription());
    }

    @Test
    public void testPublicClientOptionalScope() throws Exception {
        // Device Authorization Request from device - check giving optional scope phone
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        DeviceAuthorizationResponse response = null;
        try {
            oauth.scope("phone");
            response = oauth.device().doDeviceAuthorizationRequest();
        } finally {
            oauth.scope(null);
        }

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT, OAuthGrantPage.PHONE_CONSENT_TEXT);
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);

        UserInfo userInfo = oauth.doUserInfoRequest(tokenString).getUserInfo();
        assertNotNull(userInfo);
        //UserInfo consists preferredUsername, email( required scopes) and phoneNumber(given optional scope)
        Assertions.assertEquals("device-login", userInfo.getPreferredUsername());
        Assertions.assertEquals("device-login@localhost", userInfo.getEmail());
        Assertions.assertEquals("211211211", userInfo.getPhoneNumber());
    }

    @Test
    public void testPublicClientWithPKCESuccess() throws Exception {
        // Successful Device Authorization Request with PKCE from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        PkceGenerator pkce = PkceGenerator.s256();
        DeviceAuthorizationResponse response = oauth.device().deviceAuthorizationRequest().codeChallenge(pkce).send();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().deviceTokenRequest(response.getDeviceCode()).codeVerifier(pkce.getCodeVerifier()).send();

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);
    }

    @Test
    public void testPublicClientWithPKCEFail() throws Exception {
        // Device Authorization Request with PKCE from device - device send false code_verifier
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        PkceGenerator pkce = PkceGenerator.s256();
        DeviceAuthorizationResponse response = oauth.device().deviceAuthorizationRequest().codeChallenge(pkce).send();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().deviceTokenRequest(response.getDeviceCode()).codeVerifier(pkce.getCodeVerifier()+"a").send();

        Assertions.assertEquals(400, tokenResponse.getStatusCode());
        Assertions.assertEquals("invalid_grant", tokenResponse.getError());
        Assertions.assertEquals("PKCE verification failed: Code mismatch", tokenResponse.getErrorDescription());
    }


    @Test
    public void testPublicClientCustomConsent() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC_CUSTOM_CONSENT);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        Assertions.assertTrue(grantPage.getDisplayedGrants().contains("This is the custom consent screen text."));
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        String tokenString = tokenResponse.getAccessToken();
        assertNotNull(tokenString);
        AccessToken token = oauth.verifyToken(tokenString);

        assertNotNull(token);
    }

    @Test
    public void testPublicClientConsentWithoutScopes() throws Exception {

        ClientsResource clients = realmsResouce().realm(REALM_NAME).clients();
        ClientRepresentation clientRep = clients.findByClientId(DEVICE_APP_WITHOUT_SCOPES).get(0);
        ClientResource client =  clients.get(clientRep.getId());

        List<ClientScopeRepresentation> defaultClientScopes =  client.getDefaultClientScopes();
        defaultClientScopes.forEach(scope -> client.removeDefaultClientScope(scope.getId()));

        List<ClientScopeRepresentation> optionalClientScopes =  client.getOptionalClientScopes();
        optionalClientScopes.forEach(scope -> client.removeOptionalClientScope(scope.getId()));

        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_WITHOUT_SCOPES);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getVerificationUriComplete());
        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");
        // Consent
        grantPage.assertCurrent();
    }

    @Test
    public void testNoRefreshToken() throws Exception {
        ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP);
        ClientRepresentation clientRepresentation = client.toRepresentation();
        clientRepresentation.getAttributes().put(OIDCConfigAttributes.USE_REFRESH_TOKEN, "false");
        client.update(clientRepresentation);
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        // Verify user code from verification page using browser
        openVerificationPage(response.getVerificationUri());
        verificationPage.submit(response.getUserCode());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());

        assertNotNull(tokenResponse.getAccessToken());
        assertNull(tokenResponse.getRefreshToken());

        clientRepresentation.getAttributes().put(OIDCConfigAttributes.USE_REFRESH_TOKEN, "true");
        client.update(clientRepresentation);
    }

    @Test
    public void testConsentCancel() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT);
        grantPage.cancel();

        verificationPage.assertDeniedPage();
 
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(400, tokenResponse.getStatusCode());
        Assertions.assertEquals("access_denied", tokenResponse.getError());
    }

    @Test
    public void testInvalidUserCode() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUri());
        verificationPage.submit("x");

        verificationPage.assertInvalidUserCodePage();
    }

    @Test
    public void testExpiredUserCodeTest() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        try {
            timeOffSet.set(610);
            openVerificationPage(response.getVerificationUriComplete());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
            timeOffSet.set(0);
        }

        // device code not found in the cache because of expiration => invalid_grant error and redirection to the login page
        verificationPage.assertCurrent();
    }

    @Test
    public void testInvalidDeviceCode() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT);
        grantPage.accept();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest("x");

        Assertions.assertEquals(400, tokenResponse.getStatusCode());
        Assertions.assertEquals("invalid_grant", tokenResponse.getError());
    }

    @Test
    public void testSuccessVerificationUriComplete() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT);
        grantPage.accept();

        verificationPage.assertApprovedPage();

        // Token request from device
        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(200, tokenResponse.getStatusCode());
    }

    @Test
    public void testExpiredDeviceCode() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        try {
            timeOffSet.set(610);
            // Token request from device
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("invalid_grant", tokenResponse.getError());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
            timeOffSet.set(0);
        }
    }

    @Test
    public void testDuplicatedRequestParams() throws Exception {
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        DeviceAuthorizationResponse response = doDeviceAuthorizationWithDuplicatedParams(DEVICE_APP_PUBLIC, null);
        
        Assertions.assertEquals(400, response.getStatusCode());
        Assertions.assertEquals("invalid_request", response.getError());
        Assertions.assertEquals("duplicated parameter", response.getErrorDescription());
    }

    @Test
    public void testDeviceCodeLifespanPerClient() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();
        ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP);
        ClientRepresentation clientRepresentation = client.toRepresentation();
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_CODE_LIFESPAN_PER_CLIENT, "120");
        clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_POLLING_INTERVAL_PER_CLIENT, "600000");
        client.update(clientRepresentation);

        response = oauth.device().doDeviceAuthorizationRequest();
        Assertions.assertEquals(120, response.getExpiresIn());
        AccessTokenResponse tokenResponse;

        try {
            timeOffSet.set(100);
            // Token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());

            timeOffSet.set(125);
            // Token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("expired_token", tokenResponse.getError());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
            timeOffSet.set(0);
        }

        clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_CODE_LIFESPAN_PER_CLIENT, "");
        clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_POLLING_INTERVAL_PER_CLIENT, "");
        client.update(clientRepresentation);
    }

    @Test
    public void testExpiredClientSession() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();
        ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP_PUBLIC);
        ClientRepresentation clientRepresentation = client.toRepresentation();

        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUriComplete());

        // Make the client session idle timeout shorter than the user session timeout
        clientRepresentation.getAttributes().put(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT, "5");
        client.update(clientRepresentation);

        openVerificationPage(response.getVerificationUriComplete());

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.accept();

        try {
            // Wait until the client session is expired while the user session is still alive
            timeOffSet.set(10);

            // Token request from device
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("invalid_grant", tokenResponse.getError());
            Assertions.assertEquals("Session not active", tokenResponse.getErrorDescription());
        } finally {
            timeOffSet.set(0);
            clientRepresentation.getAttributes().remove(OIDCConfigAttributes.CLIENT_SESSION_IDLE_TIMEOUT);
            client.update(clientRepresentation);
            getTestingClient().testing().revertTestingInfinispanTimeService();
        }
    }

    @Test
    public void testDevicePollingIntervalPerClient() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();
        ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP);
        ClientRepresentation clientRepresentation = client.toRepresentation();
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_POLLING_INTERVAL_PER_CLIENT, "10");
        client.update(clientRepresentation);

        response = oauth.device().doDeviceAuthorizationRequest();
        Assertions.assertEquals(10, response.getInterval());

        try {
            // Token request from device
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());

            // Token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("slow_down", tokenResponse.getError());

            timeOffSet.set(7);

            // Token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("slow_down", tokenResponse.getError());

            timeOffSet.set(10);

            // Token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
            clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_POLLING_INTERVAL_PER_CLIENT, "");
            client.update(clientRepresentation);
        }
    }

    @Test
    public void testPolling() throws Exception {
        getTestingClient().testing().setTestingInfinispanTimeService();

        try {
            RealmRepresentation realm = getAdminClient().realm(REALM_NAME).toRepresentation();
            realm.setOAuth2DeviceCodeLifespan(600);
            getAdminClient().realm(REALM_NAME).update(realm);
            // Device Authorization Request from device
            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
            DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

            Assertions.assertEquals(600, response.getExpiresIn());
            Assertions.assertEquals(5, response.getInterval());

            // Polling token request from device
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Not approved yet
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());

            // Polling again without waiting
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Slow down
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("slow_down", tokenResponse.getError());

            // Wait the interval
            timeOffSet.set(5);

            // Polling again
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Not approved yet
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());

            // Change the interval setting of the realm from 5 seconds to 10 seconds.
            realm.setOAuth2DevicePollingInterval(10);
            getAdminClient().realm(REALM_NAME).update(realm);

            // Checking the new interval is applied
            response = oauth.device().doDeviceAuthorizationRequest();

            Assertions.assertEquals(600, response.getExpiresIn());
            Assertions.assertEquals(10, response.getInterval());

            // Polling token request from device
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Not approved yet
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());

            // Wait
            timeOffSet.set(10);

            // Polling again without waiting
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Slow down
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("slow_down", tokenResponse.getError());

            // Wait
            timeOffSet.set(15);

            // Polling again
            tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

            // Not approved yet
            Assertions.assertEquals(400, tokenResponse.getStatusCode());
            Assertions.assertEquals("authorization_pending", tokenResponse.getError());
        } finally {
            getTestingClient().testing().revertTestingInfinispanTimeService();
        }
    }

    @Test
    public void testUpdateConfig() {
        RealmResource realm = getAdminClient().realm(REALM_NAME);
        RealmRepresentation rep = realm.toRepresentation();

        rep.setOAuth2DevicePollingInterval(DEFAULT_OAUTH2_DEVICE_POLLING_INTERVAL);
        rep.setOAuth2DeviceCodeLifespan(DEFAULT_OAUTH2_DEVICE_CODE_LIFESPAN);

        realm.update(rep);
        rep = realm.toRepresentation();

        Assertions.assertEquals(DEFAULT_OAUTH2_DEVICE_POLLING_INTERVAL, rep.getOAuth2DevicePollingInterval().intValue());
        Assertions.assertEquals(DEFAULT_OAUTH2_DEVICE_CODE_LIFESPAN, rep.getOAuth2DeviceCodeLifespan().intValue());

        rep.setOAuth2DevicePollingInterval(10);
        rep.setOAuth2DeviceCodeLifespan(15);

        realm.update(rep);
        rep = realm.toRepresentation();

        Assertions.assertEquals(10, rep.getOAuth2DevicePollingInterval().intValue());
        Assertions.assertEquals(15, rep.getOAuth2DeviceCodeLifespan().intValue());
    }

    // KEYCLOAK-19700
    @Test
    public void testConsentCancelCannotBeReused() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.cancel();

        verificationPage.assertDeniedPage();

        openVerificationPage(response.getVerificationUriComplete());

        verificationPage.assertInvalidUserCodePage();
    }

    @Test
    public void testConsentCancelCannotBeReusedAfterBackClicked() throws Exception {
        // Device Authorization Request from device
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP, DEVICE_APP_SECRET);
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(200, response.getStatusCode());
        assertNotNull(response.getDeviceCode());
        assertNotNull(response.getUserCode());
        assertNotNull(response.getVerificationUri());
        assertNotNull(response.getVerificationUriComplete());
        Assertions.assertEquals(60, response.getExpiresIn());
        Assertions.assertEquals(5, response.getInterval());

        openVerificationPage(response.getVerificationUriComplete());
        loginPage.assertCurrent();

        // Do Login
        oauth.fillLoginForm("device-login", "password");

        // Consent
        grantPage.assertCurrent();
        grantPage.cancel();

        //click back after cancel
        driver.navigate().back();

        // Accept consent
        grantPage.assertCurrent();
        grantPage.assertGrants(OAuthGrantPage.PROFILE_CONSENT_TEXT, OAuthGrantPage.EMAIL_CONSENT_TEXT, OAuthGrantPage.ROLES_CONSENT_TEXT);
        grantPage.accept();

        verificationPage.assertDeniedPage();

        AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest(response.getDeviceCode());

        Assertions.assertEquals(400, tokenResponse.getStatusCode());
        Assertions.assertEquals("access_denied", tokenResponse.getError());
    }

    @Test
    public void testNotFoundClient() throws Exception {
        oauth.realm(REALM_NAME);
        oauth.client("test-device-public2");
        DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();

        Assertions.assertEquals(401, response.getStatusCode());
        Assertions.assertEquals(Errors.INVALID_CLIENT, response.getError());
        Assertions.assertEquals("Invalid client or Invalid client credentials", response.getErrorDescription());
    }

    @Test
    public void testDeviceFlowInvalidScopeAndResource() throws Exception {
        oauth.realm(REALM_NAME);
        oauth.client(DEVICE_APP_PUBLIC);

        // 1. Test failing flow due to an invalid/unsupported scope
        DeviceAuthorizationResponse scopeResponse;
        try {
            oauth.scope("service_account");
            scopeResponse = oauth.device().doDeviceAuthorizationRequest();
        } finally {
            oauth.scope(null); // Reset scope for subsequent tests
        }

        Assertions.assertEquals(400, scopeResponse.getStatusCode());
        Assertions.assertEquals("invalid_scope", scopeResponse.getError());
        Assertions.assertTrue(scopeResponse.getErrorDescription().toLowerCase().contains("invalid scope"));
    }

    @Test
    public void testClientWithErrors() throws Exception {
        try {
            ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP_PUBLIC);
            ClientRepresentation clientRepresentation = client.toRepresentation();
            clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "false");
            client.update(clientRepresentation);
            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP_PUBLIC);

            //DeviceAuthorizationGrant not enabled
            DeviceAuthorizationResponse response = oauth.device().doDeviceAuthorizationRequest();
            Assertions.assertEquals(400, response.getStatusCode());
            Assertions.assertEquals(Errors.UNAUTHORIZED_CLIENT, response.getError());
            Assertions.assertEquals("Client is not allowed to initiate OAuth 2.0 Device Authorization Grant. The flow is disabled for the client.", response.getErrorDescription());

            clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true");
            clientRepresentation.setBearerOnly(true);
            client.update(clientRepresentation);

            //BearerOnly client
            response = oauth.device().doDeviceAuthorizationRequest();
            Assertions.assertEquals(403, response.getStatusCode());
            Assertions.assertEquals(Errors.UNAUTHORIZED_CLIENT, response.getError());
            Assertions.assertEquals("Bearer-only applications are not allowed to initiate browser login.", response.getErrorDescription());

        } finally {
            ClientResource client = AdminApiUtil.findClientByClientId(adminClient.realm(REALM_NAME), DEVICE_APP_PUBLIC);
            ClientRepresentation clientRepresentation = client.toRepresentation();
            clientRepresentation.getAttributes().put(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true");
            clientRepresentation.setBearerOnly(false);
            client.update(clientRepresentation);
        }
    }

    @Test
    public void ensureDeviceFlowConfigPresentWhenDeviceFlowIsEnabled() {

        OIDCConfigurationRepresentation oidcConfigRep = oauth.doWellKnownRequest();
        Assertions.assertNotNull(oidcConfigRep.getDeviceAuthorizationEndpoint(), "deviceAuthorizationEndpoint should be not null");
        Assertions.assertNotNull(oidcConfigRep.getMtlsEndpointAliases().getDeviceAuthorizationEndpoint(), "mtlsEndpointAliases.deviceAuthorizationEndpoint should be not null");
    }

    @Test
    // @DisableFeature(value = Profile.Feature.DEVICE_FLOW, executeAsLast = false, skipRestart = true)
    public void ensureDeviceFlowConfigNotPresentWhenDeviceFlowIsDisabled() throws Exception {

        // this test currently does not work with -Pauth-server-quarkus
        ContainerAssume.assumeAuthServerUndertow();

        testingClient.disableFeature(Profile.Feature.DEVICE_FLOW);

        try {
            OIDCConfigurationRepresentation oidcConfigRep = oauth.doWellKnownRequest();
            Assertions.assertNull(oidcConfigRep.getDeviceAuthorizationEndpoint(), "deviceAuthorizationEndpoint should be null");
            Assertions.assertNull(oidcConfigRep.getMtlsEndpointAliases().getDeviceAuthorizationEndpoint(), "mtlsEndpointAliases.deviceAuthorizationEndpoint should be null");

            try (CloseableHttpResponse response = oauth.httpClient().get().execute(new HttpGet(oauth.getEndpoints().getDeviceAuthorization()))) {
                Assertions.assertEquals(404, response.getStatusLine().getStatusCode(), "Should return not found for device auth endpoint");
            }

            oauth.realm(REALM_NAME);
            oauth.client(DEVICE_APP_PUBLIC);
            AccessTokenResponse tokenResponse = oauth.device().doDeviceTokenRequest("dummy");
            Assertions.assertEquals(OAuthErrorException.UNSUPPORTED_GRANT_TYPE, tokenResponse.getError());
        } finally {
            testingClient.resetFeature(Profile.Feature.DEVICE_FLOW);
        }
    }

    private void openVerificationPage(String verificationUri) {
        driver.navigate().to(verificationUri);
    }

    private DeviceAuthorizationResponse doDeviceAuthorizationWithDuplicatedParams(String clientId, String clientSecret) throws Exception {
        try (CloseableHttpClient client = HttpClientBuilder.create().build()) {
            HttpPost post = new HttpPost(oauth.getEndpoints().getDeviceAuthorization());

            List<NameValuePair> parameters = new LinkedList<>();
            if (clientSecret != null) {
                String authorization = BasicAuthHelper.createHeader(clientId, clientSecret);
                post.setHeader("Authorization", authorization);
            } else {
                parameters.add(new BasicNameValuePair("client_id", clientId));
            }

            parameters.add(new BasicNameValuePair(OAuth2Constants.SCOPE, "profile"));
            parameters.add(new BasicNameValuePair(OAuth2Constants.SCOPE, "foo"));

            UrlEncodedFormEntity formEntity = new UrlEncodedFormEntity(parameters, StandardCharsets.UTF_8);
            post.setEntity(formEntity);

            return new DeviceAuthorizationResponse(client.execute(post));
        }
    }
}
