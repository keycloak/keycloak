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
package org.keycloak.tests.oauth;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.Map;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.credential.RestoreCredentialProvider;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpRequest;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.UserModel;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.RefreshToken;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.util.DPoPGenerator;
import org.keycloak.util.JsonSerialization;
import org.keycloak.util.TokenUtil;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = RestoreCredentialTest.ServerConfig.class)
public class RestoreCredentialTest {

    private static final String APP = "android-app";
    private static final String APP_ORIGIN = "android:apk-key-hash:Z3VmN2RrYW5nZXdhbmdld2FuZ2V3YW5nZXdhbmdld2E";
    private static final String OTHER_APP = "other-android-app";
    private static final String OTHER_APP_ORIGIN = "android:apk-key-hash:b3RoZXJhcHBvdGhlcmFwcG90aGVyYXBwb3RoZXJhcHA";
    private static final String CONFIDENTIAL_APP = "confidential-app";
    private static final String DPOP_APP = "dpop-app";
    private static final String NOT_ALLOWED_APP = "not-allowed-app";
    private static final String PASSWORD = "password";

    @InjectRealm(config = RestoreCredentialRealmConfig.class)
    ManagedRealm realm;

    @InjectUser(config = RestoreCredentialUserConfig.class)
    ManagedUser user;

    @InjectOAuthClient
    OAuthClient oAuthClient;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectEvents
    Events events;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @AfterEach
    public void removeRestoreKeys() {
        restoreKeys().forEach(key -> user.admin().removeCredential(key.getId()));
    }

    @Test
    public void testRestoreOnNewDevice() throws Exception {
        AccessTokenResponse login = login(APP);
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login.getRefreshToken());
        assertEquals(List.of(APP + " (" + key.credentialId().substring(0, 8) + ")"), restoreKeyLabels());

        events.clear();
        AccessTokenResponse restored = restore(APP, key);
        assertTrue(restored.isSuccess());
        AccessToken accessToken = oAuthClient.parseToken(restored.getAccessToken(), AccessToken.class);
        assertEquals(APP, accessToken.getIssuedFor());
        assertEquals(user.getUsername(), accessToken.getPreferredUsername());
        // No level of authentication is recorded, so the token gets the default level of an authentication
        assertEquals("1", accessToken.getAcr());
        assertNotEquals(login.getSessionState(), restored.getSessionState());
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.LOGIN)
                .clientId(APP)
                .userId(user.getId())
                .details(Details.GRANT_TYPE, OAuth2Constants.RESTORE_CREDENTIAL_GRANT_TYPE)
                .details(Details.CREDENTIAL_TYPE, RestoreCredentialProvider.TYPE);

        // The restored session is a regular one: it can be refreshed
        assertTrue(oAuthClient.doRefreshTokenRequest(restored.getRefreshToken()).isSuccess());

        // Restore keys are not credentials the user manages
        SimpleHttpResponse credentials = simpleHttp.doGet(realm.getBaseUrl() + "/account/credentials")
                .header("Accept", "application/json").auth(restored.getAccessToken()).asResponse();
        assertEquals(200, credentials.getStatus());
        assertFalse(credentials.asString().contains(RestoreCredentialProvider.TYPE));

        // The new device registers its own key, the key stays valid on the previous device
        AndroidRestoreKey newKey = register(APP, APP_ORIGIN, restored.getRefreshToken());
        assertEquals(2, restoreKeys().size());
        assertTrue(restore(APP, key).isSuccess());
        assertTrue(restore(APP, newKey).isSuccess());
    }

    @Test
    public void testRegisterSameKeyAgain() throws Exception {
        String refreshToken = login(APP).getRefreshToken();
        AndroidRestoreKey key = register(APP, APP_ORIGIN, refreshToken);

        assertEquals(201, register(APP, key, refreshToken).getStatus());
        assertEquals(1, restoreKeys().size());
        assertTrue(restore(APP, key).isSuccess());
    }

    @Test
    public void testSignOutEverywhereRevokesRestoreKeys() throws Exception {
        timeOffSet.set(-10);
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());
        timeOffSet.set(0);
        assertTrue(restore(APP, key).isSuccess());

        user.admin().logout();
        assertInvalidGrant(restore(APP, key));

        // A key registered after signing in again works
        assertTrue(restore(APP, register(APP, APP_ORIGIN, login(APP).getRefreshToken())).isSuccess());
    }

    @Test
    public void testConfidentialClient() throws Exception {
        oAuthClient.client(CONFIDENTIAL_APP, "secret");
        AccessTokenResponse login = oAuthClient.doPasswordGrantRequest(user.getUsername(), PASSWORD);
        Map<String, String> clientAuth = Map.of(OAuth2Constants.CLIENT_ID, CONFIDENTIAL_APP, OAuth2Constants.CLIENT_SECRET, "secret");

        AndroidRestoreKey key = new AndroidRestoreKey(APP_ORIGIN);
        JsonNode options = json(post("registration/options", clientAuth, Map.of(OAuth2Constants.REFRESH_TOKEN, login.getRefreshToken())));
        assertEquals(201, post("registration", clientAuth,
                Map.of(OAuth2Constants.REFRESH_TOKEN, login.getRefreshToken(), OAuth2Constants.RESTORE_CREDENTIAL, key.register(options))).getStatus());

        // The client has to authenticate to get a challenge
        assertEquals(401, post("authentication/options", Map.of(OAuth2Constants.CLIENT_ID, CONFIDENTIAL_APP), Map.of()).getStatus());
        String response = key.authenticate(json(post("authentication/options", clientAuth, Map.of())));
        assertTrue(oAuthClient.restoreCredentialGrantRequest(response).send().isSuccess());
    }

    @Test
    public void testResponseCanBeUsedOnce() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());
        String response = key.authenticate(authenticationOptions(APP));

        oAuthClient.client(APP);
        assertTrue(oAuthClient.restoreCredentialGrantRequest(response).send().isSuccess());
        assertInvalidGrant(oAuthClient.restoreCredentialGrantRequest(response).send());

        // A registration challenge cannot be used to sign in
        JsonNode registrationOptions = json(post("registration/options", publicClient(APP), Map.of(OAuth2Constants.REFRESH_TOKEN, login(APP).getRefreshToken())));
        JsonNode options = JsonSerialization.mapper.createObjectNode()
                .put("challenge", registrationOptions.get("challenge").asText())
                .put("rpId", registrationOptions.get("rp").get("id").asText());
        assertInvalidGrant(oAuthClient.restoreCredentialGrantRequest(key.authenticate(options)).send());
    }

    @Test
    public void testInvalidResponse() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        oAuthClient.client(APP);
        assertInvalidGrant(oAuthClient.restoreCredentialGrantRequest("not json").send());
        assertInvalidGrant(oAuthClient.restoreCredentialGrantRequest("{}").send());

        // Signed with another private key
        key.keyPair = new AndroidRestoreKey(APP_ORIGIN).keyPair;
        events.clear();
        assertInvalidGrant(restore(APP, key));
        EventAssertion.assertError(events.poll())
                .type(EventType.LOGIN_ERROR)
                .clientId(APP)
                .error(Errors.INVALID_USER_CREDENTIALS);
    }

    @Test
    public void testSignatureCounter() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        key.signCount = 5;
        assertTrue(restore(APP, key).isSuccess());
        // The key is still bound to the client after the stored counter was updated
        key.signCount = 6;
        assertTrue(restore(APP, key).isSuccess());
        key.origin = OTHER_APP_ORIGIN;
        assertInvalidGrant(restore(OTHER_APP, key));

        // Inherited from the WebAuthn credential provider: a counter that does not increase is rejected
        key.origin = APP_ORIGIN;
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testRestoreKeyIsBoundToClient() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        // A challenge of another client is not accepted
        String response = key.authenticate(authenticationOptions(OTHER_APP));
        oAuthClient.client(APP);
        assertInvalidGrant(oAuthClient.restoreCredentialGrantRequest(response).send());

        // The key cannot be used to sign in to another client, even from an origin that client allows
        key.origin = OTHER_APP_ORIGIN;
        assertInvalidGrant(restore(OTHER_APP, key));

        key.origin = APP_ORIGIN;
        assertTrue(restore(APP, key).isSuccess());
    }

    @Test
    public void testCredentialIdBelongsToOneClient() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        // Another client cannot store its own key under the credential ID of the key and sign in with that key
        AndroidRestoreKey planted = new AndroidRestoreKey(OTHER_APP_ORIGIN);
        KeyPair keyPair = key.keyPair;
        key.keyPair = planted.keyPair;
        key.origin = OTHER_APP_ORIGIN;
        assertEquals(400, register(OTHER_APP, key, login(OTHER_APP).getRefreshToken()).getStatus());
        key.origin = APP_ORIGIN;
        assertInvalidGrant(restore(APP, key));

        key.keyPair = keyPair;
        assertTrue(restore(APP, key).isSuccess());
    }

    @Test
    public void testDPoPBoundRefreshToken() throws Exception {
        KeyPair dpopKey = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String tokenEndpoint = oAuthClient.getEndpoints().getToken();
        oAuthClient.client(DPOP_APP);
        String refreshToken = oAuthClient.passwordGrantRequest(user.getUsername(), PASSWORD)
                .dpopProof(DPoPGenerator.generateRsaSignedDPoPProof(dpopKey, "POST", tokenEndpoint, null)).send().getRefreshToken();
        Map<String, String> params = Map.of(OAuth2Constants.REFRESH_TOKEN, refreshToken);

        // The refresh token is bound to the DPoP key, so it needs a proof made with that key
        assertEquals(400, post("registration/options", publicClient(DPOP_APP), params).getStatus());
        assertEquals(400, post("registration/options", publicClient(DPOP_APP), params, KeyPairGenerator.getInstance("RSA").generateKeyPair()).getStatus());

        AndroidRestoreKey key = new AndroidRestoreKey(APP_ORIGIN);
        JsonNode options = json(post("registration/options", publicClient(DPOP_APP), params, dpopKey));
        assertEquals(201, post("registration", publicClient(DPOP_APP),
                Map.of(OAuth2Constants.REFRESH_TOKEN, refreshToken, OAuth2Constants.RESTORE_CREDENTIAL, key.register(options)), dpopKey).getStatus());

        // The tokens of the restore are bound to the DPoP key of the new device
        KeyPair newDpopKey = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String response = key.authenticate(authenticationOptions(DPOP_APP));
        oAuthClient.client(DPOP_APP);
        AccessTokenResponse restored = oAuthClient.restoreCredentialGrantRequest(response)
                .dpopProof(DPoPGenerator.generateRsaSignedDPoPProof(newDpopKey, "POST", tokenEndpoint, null)).send();
        assertTrue(restored.isSuccess());
        params = Map.of(OAuth2Constants.REFRESH_TOKEN, restored.getRefreshToken());
        assertEquals(400, post("registration/options", publicClient(DPOP_APP), params, dpopKey).getStatus());
        assertEquals(200, post("registration/options", publicClient(DPOP_APP), params, newDpopKey).getStatus());
    }

    @Test
    public void testOriginMustBeAllowedForClient() throws Exception {
        String refreshToken = login(APP).getRefreshToken();

        // An origin allowed by the realm WebAuthn policy is not enough
        RealmRepresentation rep = realm.admin().toRepresentation();
        rep.setWebAuthnPolicyPasswordlessExtraOrigins(List.of(OTHER_APP_ORIGIN));
        realm.admin().update(rep);
        try {
            AndroidRestoreKey unknownApp = new AndroidRestoreKey(OTHER_APP_ORIGIN);
            assertEquals(400, register(APP, unknownApp, refreshToken).getStatus());

            AndroidRestoreKey key = register(APP, APP_ORIGIN, refreshToken);
            key.origin = OTHER_APP_ORIGIN;
            assertInvalidGrant(restore(APP, key));
        } finally {
            rep.setWebAuthnPolicyPasswordlessExtraOrigins(List.of());
            realm.admin().update(rep);
        }
    }

    @Test
    public void testUserPresenceIsRequired() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());
        key.userPresent = false;
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testRegistrationRequiresRefreshTokenOfClient() throws Exception {
        AccessTokenResponse login = login(APP);
        AccessTokenResponse otherLogin = login(OTHER_APP);

        // An access token is sent to resource servers, so it must not be enough to register a restore key
        for (String token : new String[] { null, login.getAccessToken(), otherLogin.getRefreshToken() }) {
            Map<String, String> params = token == null ? Map.of() : Map.of(OAuth2Constants.REFRESH_TOKEN, token);
            assertEquals(400, post("registration/options", publicClient(APP), params).getStatus());
            assertEquals(400, post("registration", publicClient(APP), params).getStatus());
            assertEquals(400, post("revocation", publicClient(APP), params).getStatus());
        }

        // A registration challenge belongs to the user it was issued to
        JsonNode options = json(post("registration/options", publicClient(APP), Map.of(OAuth2Constants.REFRESH_TOKEN, login.getRefreshToken())));
        realm.addUser(UserBuilder.create().username("another-user").password(PASSWORD).email("another@localhost").name("Another", "User"));
        oAuthClient.client(APP);
        String anotherRefreshToken = oAuthClient.doPasswordGrantRequest("another-user", PASSWORD).getRefreshToken();
        assertEquals(400, post("registration", publicClient(APP), Map.of(OAuth2Constants.REFRESH_TOKEN, anotherRefreshToken,
                OAuth2Constants.RESTORE_CREDENTIAL, new AndroidRestoreKey(APP_ORIGIN).register(options))).getStatus());
    }

    @Test
    public void testRotatedRefreshTokenIsRejected() throws Exception {
        realm.updateWithCleanup(r -> r.revokeRefreshToken(true));
        String rotated = login(APP).getRefreshToken();
        String current = oAuthClient.doRefreshTokenRequest(rotated).getRefreshToken();

        assertEquals(400, post("registration/options", publicClient(APP), Map.of(OAuth2Constants.REFRESH_TOKEN, rotated)).getStatus());
        assertEquals(201, register(APP, new AndroidRestoreKey(APP_ORIGIN), current).getStatus());
    }

    @Test
    public void testOfflineToken() throws Exception {
        oAuthClient.client(APP).scope(OAuth2Constants.OFFLINE_ACCESS);
        try {
            AndroidRestoreKey key = register(APP, APP_ORIGIN, oAuthClient.doPasswordGrantRequest(user.getUsername(), PASSWORD).getRefreshToken());

            AccessTokenResponse restored = restore(APP, key);
            assertTrue(restored.isSuccess());
            assertEquals(TokenUtil.TOKEN_TYPE_OFFLINE, oAuthClient.parseToken(restored.getRefreshToken(), RefreshToken.class).getType());
        } finally {
            oAuthClient.scope(null);
        }
    }

    @Test
    public void testOldestKeysAreRemoved() throws Exception {
        AndroidRestoreKey otherAppKey = register(OTHER_APP, OTHER_APP_ORIGIN, login(OTHER_APP).getRefreshToken());
        String refreshToken = login(APP).getRefreshToken();
        AndroidRestoreKey oldest = register(APP, APP_ORIGIN, refreshToken);
        AndroidRestoreKey newest = null;
        for (int i = 0; i < RestoreCredentialProvider.MAX_KEYS_PER_CLIENT; i++) {
            newest = register(APP, APP_ORIGIN, refreshToken);
        }

        assertEquals(RestoreCredentialProvider.MAX_KEYS_PER_CLIENT + 1, restoreKeys().size());
        assertInvalidGrant(restore(APP, oldest));
        assertTrue(restore(APP, newest).isSuccess());
        assertTrue(restore(OTHER_APP, otherAppKey).isSuccess());

        // Registering a key again does not remove another key
        assertEquals(201, register(APP, newest, refreshToken).getStatus());
        assertEquals(RestoreCredentialProvider.MAX_KEYS_PER_CLIENT + 1, restoreKeys().size());
    }

    @Test
    public void testKeysOfRemovedClientAreRemoved() throws Exception {
        String removedApp = "removed-app";
        realm.admin().clients().create(ClientBuilder.create(removedApp).publicClient().directAccessGrantsEnabled()
                .attribute(OIDCConfigAttributes.RESTORE_CREDENTIAL_ALLOWED_ORIGINS, APP_ORIGIN).build()).close();
        register(removedApp, APP_ORIGIN, login(removedApp).getRefreshToken());
        realm.admin().clients().delete(realm.admin().clients().findByClientId(removedApp).get(0).getId()).close();
        assertEquals(1, restoreKeys().size());

        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());
        assertEquals(List.of(APP + " (" + key.credentialId().substring(0, 8) + ")"), restoreKeyLabels());
    }

    @Test
    public void testRevocation() throws Exception {
        String refreshToken = login(APP).getRefreshToken();
        AndroidRestoreKey key = register(APP, APP_ORIGIN, refreshToken);

        // Another client cannot revoke the key
        assertEquals(204, post("revocation", publicClient(OTHER_APP), Map.of(OAuth2Constants.REFRESH_TOKEN, login(OTHER_APP).getRefreshToken(),
                "credential_id", key.credentialId())).getStatus());
        assertEquals(1, restoreKeys().size());

        assertEquals(204, post("revocation", publicClient(APP), Map.of(OAuth2Constants.REFRESH_TOKEN, refreshToken,
                "credential_id", key.credentialId())).getStatus());
        assertTrue(restoreKeys().isEmpty());
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testDisabledUser() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        realm.updateUserWithCleanup(user.getUsername(), u -> u.enabled(false));
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testUserWithRequiredAction() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        realm.updateUserWithCleanup(user.getUsername(), u -> u.requiredActions(UserModel.RequiredAction.UPDATE_PASSWORD.name()));
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testUserWithTriggeredRequiredAction() throws Exception {
        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());

        // The email of the user is not verified, which is evaluated when the user signs in
        realm.updateWithCleanup(r -> r.verifyEmail(true));
        assertInvalidGrant(restore(APP, key));
    }

    @Test
    public void testClientNotAllowed() throws Exception {
        assertEquals(403, post("authentication/options", publicClient(NOT_ALLOWED_APP), Map.of()).getStatus());
        assertEquals(403, post("registration/options", publicClient(NOT_ALLOWED_APP),
                Map.of(OAuth2Constants.REFRESH_TOKEN, login(NOT_ALLOWED_APP).getRefreshToken())).getStatus());

        AndroidRestoreKey key = register(APP, APP_ORIGIN, login(APP).getRefreshToken());
        String response = key.authenticate(authenticationOptions(APP));
        oAuthClient.client(NOT_ALLOWED_APP);
        AccessTokenResponse restored = oAuthClient.restoreCredentialGrantRequest(response).send();
        assertEquals(OAuthErrorException.UNAUTHORIZED_CLIENT, restored.getError());
    }

    private AccessTokenResponse login(String clientId) {
        oAuthClient.client(clientId);
        AccessTokenResponse response = oAuthClient.doPasswordGrantRequest(user.getUsername(), PASSWORD);
        assertNotNull(response.getRefreshToken());
        return response;
    }

    private AndroidRestoreKey register(String clientId, String origin, String refreshToken) throws Exception {
        AndroidRestoreKey key = new AndroidRestoreKey(origin);
        assertEquals(201, register(clientId, key, refreshToken).getStatus());
        return key;
    }

    private SimpleHttpResponse register(String clientId, AndroidRestoreKey key, String refreshToken) throws Exception {
        JsonNode options = json(post("registration/options", publicClient(clientId), Map.of(OAuth2Constants.REFRESH_TOKEN, refreshToken)));
        return post("registration", publicClient(clientId),
                Map.of(OAuth2Constants.REFRESH_TOKEN, refreshToken, OAuth2Constants.RESTORE_CREDENTIAL, key.register(options)));
    }

    private JsonNode authenticationOptions(String clientId) throws Exception {
        return json(post("authentication/options", publicClient(clientId), Map.of()));
    }

    private AccessTokenResponse restore(String clientId, AndroidRestoreKey key) throws Exception {
        String response = key.authenticate(authenticationOptions(clientId));
        oAuthClient.client(clientId);
        return oAuthClient.restoreCredentialGrantRequest(response).send();
    }

    private SimpleHttpResponse post(String path, Map<String, String> clientAuth, Map<String, String> params) throws Exception {
        return post(path, clientAuth, params, null);
    }

    private SimpleHttpResponse post(String path, Map<String, String> clientAuth, Map<String, String> params, KeyPair dpopKey) throws Exception {
        String url = oAuthClient.getEndpoints().getIssuer() + "/protocol/openid-connect/ext/restore-credential/" + path;
        SimpleHttpRequest request = simpleHttp.doPost(url);
        if (dpopKey != null) {
            request.header(TokenUtil.TOKEN_TYPE_DPOP, DPoPGenerator.generateRsaSignedDPoPProof(dpopKey, "POST", url, null));
        }
        clientAuth.forEach(request::param);
        params.forEach(request::param);
        return request.asResponse();
    }

    private static Map<String, String> publicClient(String clientId) {
        return Map.of(OAuth2Constants.CLIENT_ID, clientId);
    }

    private static JsonNode json(SimpleHttpResponse response) throws Exception {
        assertEquals(200, response.getStatus());
        return response.asJson();
    }

    private static void assertInvalidGrant(AccessTokenResponse response) {
        assertFalse(response.isSuccess());
        assertEquals(OAuthErrorException.INVALID_GRANT, response.getError());
    }

    private List<CredentialRepresentation> restoreKeys() {
        return user.admin().credentials().stream().filter(c -> RestoreCredentialProvider.TYPE.equals(c.getType())).toList();
    }

    private List<String> restoreKeyLabels() {
        return restoreKeys().stream().map(CredentialRepresentation::getUserLabel).toList();
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.RESTORE_CREDENTIALS);
        }
    }

    public static class RestoreCredentialRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.clients(ClientBuilder.create(APP).publicClient().directAccessGrantsEnabled()
                    .attribute(OIDCConfigAttributes.RESTORE_CREDENTIAL_ALLOWED_ORIGINS, APP_ORIGIN));
            realm.clients(ClientBuilder.create(OTHER_APP).publicClient().directAccessGrantsEnabled()
                    .attribute(OIDCConfigAttributes.RESTORE_CREDENTIAL_ALLOWED_ORIGINS, OTHER_APP_ORIGIN));
            realm.clients(ClientBuilder.create(CONFIDENTIAL_APP).secret("secret").directAccessGrantsEnabled()
                    .attribute(OIDCConfigAttributes.RESTORE_CREDENTIAL_ALLOWED_ORIGINS, APP_ORIGIN));
            realm.clients(ClientBuilder.create(DPOP_APP).publicClient().directAccessGrantsEnabled()
                    .attribute(OIDCConfigAttributes.DPOP_BOUND_ACCESS_TOKENS, "true")
                    .attribute(OIDCConfigAttributes.RESTORE_CREDENTIAL_ALLOWED_ORIGINS, APP_ORIGIN));
            realm.clients(ClientBuilder.create(NOT_ALLOWED_APP).publicClient().directAccessGrantsEnabled());
            return realm;
        }
    }

    public static class RestoreCredentialUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("restore-user").password(PASSWORD).email("restore@localhost").name("Restore", "User");
        }
    }
}
