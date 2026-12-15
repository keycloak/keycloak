/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.oidc;

import org.keycloak.OAuthErrorException;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.common.BasicRealmWithUserConfig;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The switches to exclude "session_state" and "iss" from the authorization response were removed.
 * The obsolete client attributes must be ignored.
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest
public class OIDCBackwardsCompatibilityTest extends AbstractOIDCScopeTest {

    // obsolete attributes must be ignored
    private static final String LEGACY_EXCLUDE_SESSION_STATE_ATTRIBUTE = "exclude.session.state.from.auth.response";
    private static final String LEGACY_EXCLUDE_ISSUER_ATTRIBUTE = "exclude.issuer.from.auth.response";

    @InjectRealm(config = BasicRealmWithUserConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    // KEYCLOAK-6286
    @Test
    public void testLegacyRedirectAttributesAreIgnoredOnSuccess() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), c -> c
                .attribute(LEGACY_EXCLUDE_SESSION_STATE_ATTRIBUTE, "true")
                .attribute(LEGACY_EXCLUDE_ISSUER_ATTRIBUTE, "true"));

        String expectedIssuer = oauth.doWellKnownRequest().getIssuer();

        AuthorizationEndpointResponse authzResponse = oauth.doLogin(BasicRealmWithUserConfig.USERNAME, BasicRealmWithUserConfig.PASSWORD);
        Assertions.assertTrue(authzResponse.isSuccess());
        String sessionId = EventAssertion.expectLoginSuccess(events.poll())
                .details(Details.USERNAME, BasicRealmWithUserConfig.USERNAME)
                .getEvent().getSessionId();

        Assertions.assertNotNull(sessionId);
        Assertions.assertEquals(sessionId, authzResponse.getSessionState());
        Assertions.assertEquals(expectedIssuer, authzResponse.getIssuer());
    }

    @Test
    public void testLegacyIssuerAttributeIsIgnoredOnRequestError() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), c -> c
                .attribute(LEGACY_EXCLUDE_SESSION_STATE_ATTRIBUTE, "true")
                .attribute(LEGACY_EXCLUDE_ISSUER_ATTRIBUTE, "true"));

        String expectedIssuer = oauth.doWellKnownRequest().getIssuer();

        oauth.responseType("tokenn");
        oauth.openLoginForm();

        AuthorizationEndpointResponse errorResponse = oauth.parseLoginResponse();
        Assertions.assertTrue(errorResponse.isRedirected());
        Assertions.assertEquals(OAuthErrorException.UNSUPPORTED_RESPONSE_TYPE, errorResponse.getError());
        Assertions.assertEquals(expectedIssuer, errorResponse.getIssuer());

        EventAssertion.assertError(events.poll()).type(EventType.LOGIN_ERROR).error(Errors.INVALID_REQUEST).userId(null).sessionId(null).details(Details.RESPONSE_TYPE, "tokenn");
    }

    @Test
    public void testLegacyIssuerAttributeIsIgnoredOnLoginRequired() {
        managedRealm.updateClientWithCleanup(oauth.getClientId(), c -> c
                .attribute(LEGACY_EXCLUDE_SESSION_STATE_ATTRIBUTE, "true")
                .attribute(LEGACY_EXCLUDE_ISSUER_ATTRIBUTE, "true"));

        String expectedIssuer = oauth.doWellKnownRequest().getIssuer();

        oauth.loginForm().prompt("none").open();

        AuthorizationEndpointResponse errorResponse = oauth.parseLoginResponse();
        Assertions.assertTrue(errorResponse.isRedirected());
        Assertions.assertNull(errorResponse.getCode());
        Assertions.assertEquals(OAuthErrorException.LOGIN_REQUIRED, errorResponse.getError());
        Assertions.assertEquals(expectedIssuer, errorResponse.getIssuer());

        Assertions.assertNull(events.poll());
    }
}
