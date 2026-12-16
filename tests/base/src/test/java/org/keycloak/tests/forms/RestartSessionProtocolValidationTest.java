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
package org.keycloak.tests.forms;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpRequest;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.SystemClientUtil;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;

import org.apache.http.client.config.CookieSpecs;
import org.apache.http.client.config.RequestConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.openqa.selenium.Cookie;

/**
 * Restarting an authentication flow whose session carries a login protocol without a registered
 * {@code LoginProtocol} factory is rejected with an error page and an event instead of failing with an
 * unhandled exception.
 * <p>
 * The parameterized test sets the protocol directly on the server to put the authentication session in that
 * state. The logout confirmation tests reach it without any server-side setup: the logout session created
 * for a request without a session has no protocol, and the confirmation page links to the restart endpoint
 * for it.
 */
@KeycloakIntegrationTest
public class RestartSessionProtocolValidationTest {

    private static final String UNREGISTERED_PROTOCOL = "unregistered-test-protocol";

    private static final Pattern RESTART_URL = Pattern.compile("\"([^\"]*/login-actions/restart\\?[^\"]*)\"");

    @InjectRealm(config = RestartProtocolRealmConfig.class)
    ManagedRealm realm;

    @InjectUser(config = RestartProtocolUserConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedUser user;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectWebDriver(lifecycle = LifeCycle.METHOD)
    ManagedWebDriver driver;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    @InjectSimpleHttp
    SimpleHttp simpleHttp;

    @InjectEvents
    Events events;

    public static class RestartProtocolRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.eventsEnabled(true);
        }
    }

    public static class RestartProtocolUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("restart-protocol-user")
                    .name("Restart", "Protocol")
                    .password("password")
                    .email("restart-protocol-user@localhost")
                    .emailVerified(true);
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " ", UNREGISTERED_PROTOCOL })
    void unsupportedProtocolIsRejected(String protocol) throws IOException {
        startReAuthentication();
        String tabId = tabId();
        String restartUrl = restartUrl(tabId);
        String authSessionCookie = authSessionCookieValue();

        setAuthSessionProtocol(tabId, protocol);

        events.clear();
        int status = getStatus(restartUrl, authSessionCookie);

        Assertions.assertEquals(400, status,
                "restart with login protocol [" + protocol + "] must be rejected with HTTP 400, got " + status
                        + ". A 500 here means the protocol was dereferenced while building the redirect URL.");

        assertUnsupportedProtocolEvent();
    }

    @Test
    void registeredProtocolStillRestarts() throws IOException {
        startReAuthentication();
        String restartUrl = restartUrl(tabId());
        String authSessionCookie = authSessionCookieValue();

        // Protocol left untouched: the very same fixture and URL must still restart the flow.
        int status = getStatus(restartUrl, authSessionCookie);

        Assertions.assertEquals(302, status,
                "restart with the registered OIDC protocol must still redirect, got " + status
                        + ". Any other status means the fixture fails an earlier check, so the rejection test would not "
                        + "reach the protocol check.");
    }

    /**
     * The logout session belongs to the {@code account} client, or to the {@code _system} client when the
     * {@code account} client is disabled.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void restartFromLogoutConfirmationIsRejected(boolean accountClientEnabled) throws IOException {
        if (!accountClientEnabled) {
            realm.updateClientWithCleanup(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, client -> client.enabled(false));
        }
        LogoutConfirmation logout = openLogoutConfirmationWithoutSession(
                accountClientEnabled ? Constants.ACCOUNT_MANAGEMENT_CLIENT_ID : SystemClientUtil.SYSTEM_CLIENT_ID);

        events.clear();
        int status = getStatus(logout.restartUrl(), logout.authSessionCookie());

        Assertions.assertEquals(400, status,
                "restart of the logout session must be rejected with HTTP 400, got " + status);
        assertUnsupportedProtocolEvent();
    }

    @Test
    void restartFromLogoutConfirmationWithoutCookieIsRejectedBeforeProtocolCheck() throws IOException {
        LogoutConfirmation logout = openLogoutConfirmationWithoutSession(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID);

        events.clear();
        int status = getStatus(logout.restartUrl(), null);

        Assertions.assertEquals(400, status, "restart without the session cookie must be rejected, got " + status);
        EventRepresentation event = events.poll();
        Assertions.assertNotNull(event, "a RESTART_AUTHENTICATION_ERROR event must be recorded");
        Assertions.assertEquals(EventType.RESTART_AUTHENTICATION_ERROR.name(), event.getType());
        // Without the cookie no authentication session is resolved, so the protocol is never checked
        Assertions.assertEquals(Errors.COOKIE_NOT_FOUND, event.getError());
    }

    private void assertUnsupportedProtocolEvent() {
        EventRepresentation event = events.poll();
        Assertions.assertNotNull(event, "a RESTART_AUTHENTICATION_ERROR event must be recorded");
        Assertions.assertEquals(EventType.RESTART_AUTHENTICATION_ERROR.name(), event.getType());
        Assertions.assertEquals(Errors.INVALID_CODE, event.getError());

        // SessionCodeChecks also answers invalid_code with 400 in this same request path, so the reason
        // detail is what identifies the protocol branch in the event log.
        Assertions.assertEquals("Unsupported login protocol", event.getDetails().get(Details.REASON));
    }

    private record LogoutConfirmation(String restartUrl, String authSessionCookie) {
    }

    /**
     * Opens the logout endpoint without any cookie and parameter, which renders the logout confirmation page
     * for a new logout session, and reads the restart URL the page passes to its session polling script. Plain
     * HTTP is used instead of the web driver so that script cannot follow the URL on its own.
     */
    private LogoutConfirmation openLogoutConfirmationWithoutSession(String expectedClientId) throws IOException {
        try (SimpleHttpResponse response = simpleHttp
                .withRequestConfig(RequestConfig.custom().setCookieSpec(CookieSpecs.IGNORE_COOKIES).build())
                .doGet(realm.getBaseUrl() + "/protocol/openid-connect/logout")
                .asResponse()) {
            Assertions.assertEquals(200, response.getStatus(), "the logout confirmation page must be rendered");

            String cookiePrefix = CookieType.AUTH_SESSION_ID.getName() + "=";
            String authSessionCookie = response.getHeader("Set-Cookie").stream()
                    .filter(header -> header.startsWith(cookiePrefix))
                    .map(header -> header.substring(cookiePrefix.length()).split(";", 2)[0])
                    .findFirst()
                    .orElse(null);
            Assertions.assertNotNull(authSessionCookie, "the logout confirmation must set the AUTH_SESSION_ID cookie");

            Matcher restartUrl = RESTART_URL.matcher(response.asString());
            Assertions.assertTrue(restartUrl.find(), "the logout confirmation page must link to the restart endpoint");
            // The page renders the URL without scheme and host
            String url = URI.create(realm.getBaseUrl()).resolve(restartUrl.group(1)).toString();
            Assertions.assertEquals(expectedClientId,
                    UriUtils.decodeQueryString(URI.create(url).getRawQuery()).getFirst(Constants.CLIENT_ID),
                    "the restart URL must point to the logout session's client");
            return new LogoutConfirmation(url, authSessionCookie);
        }
    }

    /**
     * Logs in, then opens a second authorization request with {@code prompt=login} so the browser lands
     * back on the login form with a user session already attached to the authentication session, which is
     * the re-authentication branch of {@code restartSession()}.
     *
     * @return the id of the attached user session
     */
    private String startReAuthentication() {
        AuthorizationEndpointResponse login = oauth.doLogin(user.getUsername(), user.getPassword());
        Assertions.assertTrue(login.isSuccess(), "initial login must succeed");

        String userSessionId = oauth.verifyIDToken(oauth.doAccessTokenRequest(login.getCode()).getIdToken())
                .getSessionId();

        oauth.loginForm().prompt("login").open();
        Assertions.assertTrue(userSessionExists(userSessionId),
                "the user session must still be attached when the restart is requested");

        return userSessionId;
    }

    /**
     * The login form is rendered by the authorization endpoint itself, so the browser URL carries no
     * {@code tab_id}. The form's own action URL does, and it is what the browser would post back to. No
     * page object exposes that action, hence the direct element lookup.
     */
    private String tabId() {
        String loginAction = driver.driver().findElement(By.id("kc-form-login")).getAttribute("action");
        String tabId = UriUtils.decodeQueryString(URI.create(loginAction).getRawQuery()).getFirst(Constants.TAB_ID);
        Assertions.assertNotNull(tabId, "the login form action must carry a tab_id: " + loginAction);
        return tabId;
    }

    private String restartUrl(String tabId) {
        return realm.getBaseUrl() + "/login-actions/restart"
                + "?" + Constants.CLIENT_ID + "=" + oauth.getClientId()
                + "&" + Constants.TAB_ID + "=" + tabId;
    }

    private String authSessionCookieValue() {
        Cookie cookie = driver.driver().manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName());
        Assertions.assertNotNull(cookie, "AUTH_SESSION_ID cookie must be present to resolve the session");
        return cookie.getValue();
    }

    /**
     * Replays the browser's AUTH_SESSION_ID cookie so the status code can be read directly; the managed
     * web driver cannot report one. Cookie handling of the injected client is turned off, so only
     * this header is sent and no cookie from an earlier request is replayed. Redirects stay unfollowed so a
     * 302 restart is distinguishable from a re-rendered login page.
     */
    private int getStatus(String url, String authSessionCookie) throws IOException {
        SimpleHttpRequest request = simpleHttp
                .withRequestConfig(RequestConfig.custom().setRedirectsEnabled(false).setCookieSpec(CookieSpecs.IGNORE_COOKIES).build())
                .doGet(url);
        if (authSessionCookie != null) {
            request.header("Cookie", CookieType.AUTH_SESSION_ID.getName() + "=" + authSessionCookie);
        }
        try (SimpleHttpResponse response = request.asResponse()) {
            return response.getStatus();
        }
    }

    private void setAuthSessionProtocol(String tabId, String protocol) {
        final String realmName = realm.getName();
        final String rootId = rootAuthSessionId();
        final String clientId = oauth.getClientId();

        runOnServer.run(session -> {
            RealmModel realmModel = session.realms().getRealmByName(realmName);
            RootAuthenticationSessionModel root = session.authenticationSessions()
                    .getRootAuthenticationSession(realmModel, rootId);
            AuthenticationSessionModel authSession =
                    root.getAuthenticationSession(realmModel.getClientByClientId(clientId), tabId);
            authSession.setProtocol(protocol);
        });
    }

    private boolean userSessionExists(String userSessionId) {
        final String realmName = realm.getName();
        return runOnServer.fetch(session -> session.sessions()
                .getUserSession(session.realms().getRealmByName(realmName), userSessionId) != null, Boolean.class);
    }

    /**
     * The AUTH_SESSION_ID cookie holds {@code base64url(<rootId>.<signature>)}, optionally suffixed with
     * a route. {@code StaleAuthSessionLogoutTest} decodes it the same way through its own private
     * helper; there is no shared test utility for it, so this one stays local rather than reaching into
     * another test class. The cookie is read instead of reusing the user session id because the cookie
     * is what the server itself resolves the root session from, independently of root-session id reuse.
     */
    private String rootAuthSessionId() {
        String encoded = authSessionCookieValue();
        int routeSeparator = encoded.indexOf('.');
        if (routeSeparator != -1) {
            encoded = encoded.substring(0, routeSeparator);
        }
        String signed = new String(Base64Url.decode(encoded), StandardCharsets.UTF_8);
        return signed.substring(0, signed.lastIndexOf('.'));
    }
}
