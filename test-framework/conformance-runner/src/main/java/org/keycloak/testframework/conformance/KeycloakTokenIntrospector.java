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

package org.keycloak.testframework.conformance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.keycloak.util.BasicAuthHelper;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.HttpHeaders;
import org.apache.http.client.HttpClient;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;

/**
 * Introspects access tokens at Keycloak's token introspection endpoint as the confidential client
 * {@link ConformanceResourceServer#CLIENT_ID} of the realm. Keycloak verifies the signature, the expiration and the
 * revocation of the access token, its not-before policies, its user session and its user.
 */
final class KeycloakTokenIntrospector implements ConformanceResourceServer.TokenIntrospector {

    private final HttpClient httpClient;
    private final String keycloakBaseUrl;

    KeycloakTokenIntrospector(HttpClient httpClient, String keycloakBaseUrl) {
        this.httpClient = httpClient;
        this.keycloakBaseUrl = keycloakBaseUrl;
    }

    @Override
    public JsonNode introspect(String realm, String accessToken) throws IOException {
        HttpPost request = new HttpPost(keycloakBaseUrl + "/realms/" + realm + "/protocol/openid-connect/token/introspect");
        request.setHeader(HttpHeaders.AUTHORIZATION, BasicAuthHelper.RFC6749.createHeader(
                ConformanceResourceServer.CLIENT_ID, ConformanceResourceServer.CLIENT_SECRET));
        request.setHeader(HttpHeaders.ACCEPT, "application/json");
        request.setEntity(new UrlEncodedFormEntity(List.of(new BasicNameValuePair("token", accessToken)),
                StandardCharsets.UTF_8));
        return httpClient.execute(request, response -> {
            int status = response.getStatusLine().getStatusCode();
            String body = response.getEntity() != null ? EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8) : "";
            if (status != 200) {
                throw new IOException("Token introspection failed with status " + status);
            }
            return JsonSerialization.mapper.readTree(body);
        });
    }
}
