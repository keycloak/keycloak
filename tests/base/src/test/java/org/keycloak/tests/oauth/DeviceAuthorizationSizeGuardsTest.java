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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.OAuth2Constants;
import org.keycloak.models.OAuth2DeviceCodeModel;
import org.keycloak.models.OAuth2DeviceConfig;
import org.keycloak.protocol.oidc.OIDCProviderConfig;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.http.NameValuePair;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the size of the entry that the device authorization endpoint stores in the single use object store for a
 * request made by a public client, which needs no credentials. Each entry is kept until the device code expires, so
 * the size of one entry bounds how much unauthenticated callers can make the server hold.
 *
 * <p>The default server configuration is used: at most {@value OIDCProviderConfig#DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_NUMBER}
 * additional parameters of at most {@value OIDCProviderConfig#DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE} characters each,
 * and {@code add-req-params-fail-fast} disabled, so offending additional parameters are dropped instead of rejected.
 */
@KeycloakIntegrationTest
public class DeviceAuthorizationSizeGuardsTest {

    private static final String CLIENT_ID = "device-size-guard-client";
    private static final String ADDITIONAL_PARAM_PREFIX = "additional_param_";

    /** Upper bound for what one default-configured device authorization entry may reasonably hold. */
    private static final int MAX_EXPECTED_ENTRY_SIZE = 64 * 1024;

    @InjectRealm(config = DeviceSizeGuardsRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void additionalParamsWithinLimitsAreStored() throws IOException {
        List<NameValuePair> params = baseParams();
        params.add(new BasicNameValuePair("extra", "v".repeat(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE)));

        String deviceCode = requestDeviceCode(params);

        assertEquals(1, storedAdditionalParamCount(deviceCode));
    }

    @Test
    public void additionalParamValueTooLongIsNotStored() throws IOException {
        List<NameValuePair> params = baseParams();
        params.add(new BasicNameValuePair("extra", "v".repeat(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE + 1)));

        String deviceCode = requestDeviceCode(params);

        assertEquals(0, storedAdditionalParamCount(deviceCode));
    }

    @Test
    public void additionalParamCountIsLimited() throws IOException {
        List<NameValuePair> params = baseParams();
        for (int i = 0; i < OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_NUMBER + 3; i++) {
            params.add(new BasicNameValuePair("extra" + i, "v"));
        }

        String deviceCode = requestDeviceCode(params);

        assertEquals(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_NUMBER, storedAdditionalParamCount(deviceCode));
    }

    @Test
    public void knownParamValueTooLongIsNotStored() throws IOException {
        List<NameValuePair> params = baseParams();
        params.add(new BasicNameValuePair("nonce", "n".repeat(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE + 1)));

        String deviceCode = requestDeviceCode(params);

        assertTrue(storedEntrySize(deviceCode) < MAX_EXPECTED_ENTRY_SIZE);
        assertEquals(0, storedNonceLength(deviceCode));
    }

    /**
     * The name of an additional parameter is stored like its value, so it is limited in the same way. A name just over
     * the limit is dropped by default, and the device code is still issued.
     */
    @Test
    public void additionalParamNameTooLongIsNotStored() throws IOException {
        List<NameValuePair> params = baseParams();
        for (int i = 0; i < OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_NUMBER; i++) {
            params.add(new BasicNameValuePair(i + "n".repeat(OIDCProviderConfig.DEFAULT_ADDITIONAL_REQ_PARAMS_MAX_SIZE), "v"));
        }

        String deviceCode = requestDeviceCode(params);

        assertEquals(0, storedAdditionalParamCount(deviceCode));
        assertTrue(storedEntrySize(deviceCode) < MAX_EXPECTED_ENTRY_SIZE);
    }

    private String requestDeviceCode(List<NameValuePair> params) throws IOException {
        try (CloseableHttpResponse response = oauth.httpClient().get().execute(buildPost(params))) {
            String body = EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
            assertEquals(200, response.getStatusLine().getStatusCode(), body);
            String deviceCode = JsonSerialization.readValue(body, ObjectNode.class).get("device_code").asText();
            assertNotNull(deviceCode);
            return deviceCode;
        }
    }

    private int storedAdditionalParamCount(String deviceCode) {
        return runOnServer.fetch(session -> {
            var notes = session.singleUseObjects().get(OAuth2DeviceCodeModel.createKey(deviceCode));
            return (int) notes.keySet().stream().filter(k -> k.startsWith(ADDITIONAL_PARAM_PREFIX)).count();
        }, Integer.class);
    }

    private int storedEntrySize(String deviceCode) {
        return runOnServer.fetch(session -> {
            var notes = session.singleUseObjects().get(OAuth2DeviceCodeModel.createKey(deviceCode));
            int size = 0;
            for (var entry : notes.entrySet()) {
                size += entry.getKey().length() + (entry.getValue() == null ? 0 : entry.getValue().length());
            }
            return size;
        }, Integer.class);
    }

    private int storedNonceLength(String deviceCode) {
        return runOnServer.fetch(session -> {
            var nonce = session.singleUseObjects().get(OAuth2DeviceCodeModel.createKey(deviceCode)).get("nonce");
            return nonce == null ? 0 : nonce.length();
        }, Integer.class);
    }

    private List<NameValuePair> baseParams() {
        List<NameValuePair> params = new ArrayList<>();
        params.add(new BasicNameValuePair(OAuth2Constants.CLIENT_ID, CLIENT_ID));
        params.add(new BasicNameValuePair(OAuth2Constants.SCOPE, OAuth2Constants.SCOPE_OPENID));
        return params;
    }

    private HttpPost buildPost(List<NameValuePair> params) {
        oauth.realm(realm.getName());
        HttpPost post = new HttpPost(oauth.getEndpoints().getDeviceAuthorization());
        post.setHeader("Content-Type", "application/x-www-form-urlencoded");
        post.setEntity(new UrlEncodedFormEntity(params, StandardCharsets.UTF_8));
        return post;
    }

    public static class DeviceSizeGuardsRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.clients(
                    ClientBuilder.create(CLIENT_ID)
                            .publicClient()
                            .attribute(OAuth2DeviceConfig.OAUTH2_DEVICE_AUTHORIZATION_GRANT_ENABLED, "true"));
        }
    }
}
