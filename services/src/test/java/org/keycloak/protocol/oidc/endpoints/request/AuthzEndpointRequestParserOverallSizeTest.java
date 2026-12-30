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
 *
 */

package org.keycloak.protocol.oidc.endpoints.request;

import java.net.URI;
import java.util.Map;

import org.keycloak.Config;
import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.resteasy.HttpRequestImpl;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.utils.ScopeUtil;

import org.jboss.resteasy.mock.MockHttpRequest;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

/**
 * Tests the {@code add-req-params-max-overall-size} accounting of {@link AuthzEndpointRequestParser}.
 */
public class AuthzEndpointRequestParserOverallSizeTest {

    private static final int OVERALL_SIZE = 3000;

    private static KeycloakSession session;

    @BeforeClass
    @SuppressWarnings("deprecation")
    public static void setup() {
        HttpRequest httpRequest = new HttpRequestImpl(
                MockHttpRequest.create("GET", URI.create("https://keycloak.org/"), URI.create("https://keycloak.org")));

        Profile.defaults();
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());

        Map<String, String> options = Map.of(
                OIDCLoginProtocolFactory.CONFIG_OIDC_ADD_REQ_PARAMS_MAX_OVERALL_SIZE, String.valueOf(OVERALL_SIZE));
        Config.init(new Config.ConfigProvider() {
            @Override
            public String getProvider(String spi) {
                return null;
            }

            @Override
            public String getDefaultProvider(String spi) {
                return null;
            }

            @Override
            public Config.Scope scope(String... scope) {
                return ScopeUtil.createScope(options);
            }
        });

        ResteasyKeycloakSessionFactory sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        session = new ResteasyKeycloakSession(sessionFactory);
        session.getContext().setHttpRequest(httpRequest);
    }

    @Test
    public void testReplacementThatGrowsTheEntryIsStillBounded() {
        TestParser parser = new TestParser(session, true);
        parser.params.put("other", "v".repeat(1500));
        parser.params.put("extra", "v".repeat(500));
        parser.params.put("ex\rtra", "w".repeat(1900));

        assertThrows(ErrorResponseException.class, () -> parser.parseRequest(new AuthorizationEndpointRequest()));
    }

    @Test
    public void testDifferentNamesAreStillSummed() {
        TestParser parser = new TestParser(session, true);
        parser.params.put("extra", "v".repeat(1900));
        parser.params.put("other", "w".repeat(1900));

        assertThrows(ErrorResponseException.class, () -> parser.parseRequest(new AuthorizationEndpointRequest()));
    }

    @Test
    public void testOversizedReplacementIsIgnoredWhenNotFailFastAndKeepsEarlierEntry() {
        TestParser parser = new TestParser(session, false);
        parser.params.put("other", "v".repeat(1500));
        parser.params.put("extra", "v".repeat(500));
        parser.params.put("ex\rtra", "w".repeat(1900));

        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
        parser.parseRequest(request);

        assertEquals("v".repeat(500), request.additionalReqParams.get("extra"));
        assertFalse(request.additionalReqParams.containsValue("w".repeat(1900)));
    }

    /**
     * A later parser pass (e.g. the request object after the PAR form) replaces an entry stored by an earlier pass.
     * The overall limit applies to the whole map, not only to the entries seen in the current pass.
     */
    @Test
    public void testReplacementAcrossPassesCannotBypassOverallLimit() {
        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
        TestParser form = new TestParser(session, true);
        for (int i = 0; i < 5; i++) {
            form.params.put("custom_" + i, "v".repeat(400));
        }
        form.parseRequest(request);

        TestParser requestObject = new TestParser(session, true);
        requestObject.params.put("custom_0", "w".repeat(1900));

        assertThrows(ErrorResponseException.class, () -> requestObject.parseRequest(request));
    }

    @Test
    public void testReplacementAcrossPassesWithinOverallLimitIsAllowed() {
        AuthorizationEndpointRequest request = new AuthorizationEndpointRequest();
        TestParser form = new TestParser(session, true);
        for (int i = 0; i < 5; i++) {
            form.params.put("custom_" + i, "v".repeat(400));
        }
        form.parseRequest(request);

        TestParser requestObject = new TestParser(session, true);
        requestObject.params.put("custom_0", "w".repeat(900));
        requestObject.parseRequest(request);

        assertEquals("w".repeat(900), request.additionalReqParams.get("custom_0"));
    }
}
