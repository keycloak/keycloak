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
package org.keycloak.tests.broker.saml;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.keycloak.events.Details;
import org.keycloak.events.EventType;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.tests.broker.AbstractKcSamlBrokerTest;
import org.keycloak.tests.saml.SamlClient;
import org.keycloak.tests.saml.SamlClientBuilder;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-authentication required by the consumer is forwarded to the SAML identity provider as {@code ForceAuthn}, and an
 * {@code AuthnInstant} older than the request is rejected.
 */
@KeycloakIntegrationTest
public class KcSamlBrokerForcedReauthenticationTest extends AbstractKcSamlBrokerTest {

    private static final String ASSERTION_NS = "urn:oasis:names:tc:SAML:2.0:assertion";

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @Test
    public void expiredMaxAgeForcesLoginAtIdentityProvider() {
        oauth.openLoginForm();
        logInWithBroker();
        logInAsUserInIDPForFirstTime();
        updateAccountInformation();
        assertTrue(oauth.parseLoginResponse().isSuccess(), "Should be logged in");

        timeOffSet.set(2);
        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        logInWithBroker();

        loginPage.assertCurrent();
        assertTrue(webDriver.getCurrentUrl().startsWith(providerRealm.getBaseUrl() + "/"), webDriver.getCurrentUrl());

        loginPage.fillPassword(getUserPassword());
        loginPage.submit();
        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void expiredMaxAgeSendsForceAuthn() {
        disableUpdateProfileOnFirstLogin();
        String loginUrl = oauth.loginForm().param("kc_idp_hint", IDP_SAML_ALIAS).build();
        String reauthenticationUrl = oauth.loginForm().maxAge(1).param("kc_idp_hint", IDP_SAML_ALIAS).build();

        new SamlClientBuilder()
                .navigateTo(loginUrl)
                .processSamlResponse(SamlClient.Binding.POST)
                    .targetAttributeSamlRequest()
                    .transformDocument(document -> {
                        assertForceAuthn(document, "false");
                        return document;
                    })
                    .build()
                .login().user(getUserLogin(), getUserPassword()).build()
                .processSamlResponse(SamlClient.Binding.POST).build()
                .addStep((client, uri, response, context) -> {
                    timeOffSet.set(2);
                    return new HttpGet(reauthenticationUrl);
                })
                .processSamlResponse(SamlClient.Binding.POST)
                    .targetAttributeSamlRequest()
                    .transformDocument(document -> {
                        assertForceAuthn(document, "true");
                        return document;
                    })
                    .build()
                .execute();
    }

    @Test
    public void authnInstantOlderThanReauthenticationRequestIsRejected() {
        reauthenticateWithChangedResponse((document, requestedAt) -> setAuthnInstant(document, requestedAt.minusSeconds(3600)),
                body -> assertTrue(body.contains("The identity provider did not ask you to sign in again. Please try again."), body));

        EventRepresentation event = consumerRealm.admin().getEvents().stream()
                .filter(e -> EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name().equals(e.getType()))
                .findFirst()
                .orElse(null);
        assertNotNull(event, "An identity provider login error must be recorded");
        assertEquals("User not re-authenticated by the SAML identity provider", event.getDetails().get(Details.REASON));
        assertEquals(IDP_SAML_ALIAS, event.getDetails().get(Details.IDENTITY_PROVIDER));
    }

    @Test
    public void authnInstantWithinClockSkewIsAccepted() {
        reauthenticateWithChangedResponse((document, requestedAt) -> setAuthnInstant(document, requestedAt.minusSeconds(5)),
                KcSamlBrokerForcedReauthenticationTest::assertFirstBrokerLoginContinues);
    }

    @Test
    public void latestAuthnInstantIsUsed() {
        reauthenticateWithChangedResponse((document, requestedAt) -> addOlderAuthnStatement(document, requestedAt, true),
                KcSamlBrokerForcedReauthenticationTest::assertFirstBrokerLoginContinues);
        reauthenticateWithChangedResponse((document, requestedAt) -> addOlderAuthnStatement(document, requestedAt, false),
                KcSamlBrokerForcedReauthenticationTest::assertFirstBrokerLoginContinues);
    }

    /**
     * Logs in with {@code prompt=login} through the SAML identity provider and changes the assertion of its response.
     *
     * @param change changes the response, given the {@code IssueInstant} of the authentication request
     * @param result checks the page shown after the response
     */
    private void reauthenticateWithChangedResponse(BiConsumer<Document, Instant> change, Consumer<String> result) {
        consumerRealm.admin().clearEvents();
        AtomicReference<Instant> requestedAt = new AtomicReference<>();

        new SamlClientBuilder()
                .navigateTo(oauth.loginForm().prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN).param("kc_idp_hint", IDP_SAML_ALIAS).build())
                .processSamlResponse(SamlClient.Binding.POST)
                    .targetAttributeSamlRequest()
                    .transformDocument(document -> {
                        requestedAt.set(Instant.parse(document.getDocumentElement().getAttribute("IssueInstant")));
                        return document;
                    })
                    .build()
                .login().user(getUserLogin(), getUserPassword()).build()
                .processSamlResponse(SamlClient.Binding.POST)
                    .transformDocument(document -> {
                        change.accept(document, requestedAt.get());
                        return signSamlResponse(document);
                    })
                    .build()
                .execute(response -> {
                    assertEquals(200, response.getStatusLine().getStatusCode());
                    result.accept(body(response));
                });
    }

    private static void assertFirstBrokerLoginContinues(String body) {
        assertTrue(body.contains("kc-idp-review-profile-form"), body);
    }

    private static void addOlderAuthnStatement(Document document, Instant requestedAt, boolean olderFirst) {
        Element statement = (Element) document.getElementsByTagNameNS(ASSERTION_NS, "AuthnStatement").item(0);
        Element older = (Element) statement.cloneNode(true);
        older.setAttribute("AuthnInstant", requestedAt.minusSeconds(3600).toString());
        statement.getParentNode().insertBefore(older, olderFirst ? statement : statement.getNextSibling());
    }

    private static String body(CloseableHttpResponse response) {
        try {
            return EntityUtils.toString(response.getEntity());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void assertForceAuthn(Document document, String expected) {
        assertEquals(expected, document.getDocumentElement().getAttribute("ForceAuthn"), "Unexpected ForceAuthn attribute value");
    }

    private static void setAuthnInstant(Document document, Instant instant) {
        Element statement = (Element) document.getElementsByTagNameNS(ASSERTION_NS, "AuthnStatement").item(0);
        statement.setAttribute("AuthnInstant", instant.toString());
    }
}
