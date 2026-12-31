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


package org.keycloak.tests.conformance.fapi2;

import java.net.URI;
import java.util.List;

import org.keycloak.testframework.conformance.ConformanceResourceServer;
import org.keycloak.testframework.conformance.runner.BrowserFlow;
import org.keycloak.testframework.conformance.runner.BrowserInteraction;
import org.keycloak.testframework.conformance.runner.SuiteOptions;
import org.keycloak.tests.conformance.ConformanceSigningKey;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import static org.keycloak.tests.conformance.fapi2.Fapi2RealmUtil.CONFORMANCE_CALLBACK;
import static org.keycloak.tests.conformance.fapi2.Fapi2RealmUtil.PASSWORD;
import static org.keycloak.tests.conformance.fapi2.Fapi2RealmUtil.USER;

/**
 * The test configuration uploaded to the conformance suite for the FAPI 2.0 plans. Every profile gets the TLS client
 * certificates, which the MTLS ones use for client authentication or certificate bound access tokens. The suite calls
 * the resource endpoint with the sender constrained access token, for which the {@link ConformanceResourceServer} is
 * used.
 */
record Fapi2SuiteConfig(
        String alias,
        Server server,
        Client client,
        Client client2,
        Mtls mtls,
        Mtls mtls2,
        Resource resource,
        List<BrowserFlow> browser,
        SuiteOptions options) {

    static Fapi2SuiteConfig create(URI keycloakBaseUri, Fapi2Profile profile, String realm,
            BrowserInteraction browserInteraction) {
        String realmUri = keycloakBaseUri + "/realms/" + realm;
        return new Fapi2SuiteConfig(
                "keycloak",
                new Server(realmUri + "/.well-known/openid-configuration"),
                new Client(profile.clientId(), profile.scope(), Fapi2ClientKey.key().privateJwks()),
                new Client(profile.client2Id(), profile.scope(), Fapi2ClientKey.key2().privateJwks()),
                Mtls.of(Fapi2ClientKey.key()),
                Mtls.of(Fapi2ClientKey.key2()),
                new Resource(ConformanceResourceServer.resourceUrl(realm)),
                browserInteraction.browserFlows(new BrowserInteraction.BrowserContext(
                        realm,
                        USER,
                        PASSWORD,
                        CONFORMANCE_CALLBACK)),
                SuiteOptions.WITHOUT_BROWSER_CSS);
    }

    JsonNode toJson() {
        return JsonSerialization.writeValueAsNode(this);
    }

    record Server(@JsonProperty("discoveryUrl") String discoveryUrl) {
    }

    record Client(
            @JsonProperty("client_id") String clientId,
            @JsonProperty("scope") String scope,
            @JsonProperty("jwks") JsonNode jwks) {
    }

    record Mtls(
            @JsonProperty("cert") String cert,
            @JsonProperty("key") String key,
            @JsonProperty("ca") String ca) {

        static Mtls of(ConformanceSigningKey key) {
            return new Mtls(key.certificatePem(), key.privateKeyPem(), key.caCertificatePem());
        }
    }

    record Resource(@JsonProperty("resourceUrl") String resourceUrl) {
    }
}
