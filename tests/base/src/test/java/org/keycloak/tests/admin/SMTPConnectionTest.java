/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.admin;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import jakarta.mail.Address;
import jakarta.mail.internet.MimeMessage;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.email.EmailSenderProvider;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.server.KeycloakUrls;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import static org.keycloak.representations.idm.ComponentRepresentation.SECRET_VALUE;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author <a href="mailto:bruno@abstractj.org">Bruno Oliveira</a>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@KeycloakIntegrationTest
public class SMTPConnectionTest {

    @InjectRealm(config = SMTPRealmWithClientAndUser.class)
    private ManagedRealm managedRealm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    private Keycloak adminClient;

    @InjectOAuthClient
    OAuthClient oAuthClient;

    @InjectMailServer
    private MailServer mailServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @Test
    @Order(1)
    public void testWithNullSettings() throws Exception {
        Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings(null, null, null, null, null, null, null, null));
        assertStatus(response, 500);
    }

    @Test
    @Order(2)
    public void testWithProperSettings() throws Exception {
        Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", null, null, null, null, null));
        assertStatus(response, 204);
        assertMailReceived();
    }

    @Test
    @Order(3)
    public void testWithAuthEnabledCredentialsEmpty() throws Exception {
        Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null, null, null));
        assertStatus(response, 500);
    }

    @Test
    @Order(4)
    public void testWithAuthEnabledValidCredentials() throws Exception {
        String password = "admin";

        mailServer.credentials("admin@localhost", password);
        Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null, "admin@localhost", password));
        assertStatus(response, 204);
    }

    @Test
    @Order(5)
    public void testAuthEnabledAndSavedCredentials() throws Exception {
        String password = "admin";
        RealmResource realm = adminClient.realms().realm(managedRealm.getName());

        RealmRepresentation realmRep = realm.toRepresentation();
        realmRep.setSmtpServer(smtpMap("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", password, null, null, null));
        managedRealm.updateWithCleanup(r -> r.update(realmRep));

        mailServer.credentials("admin@localhost", password);
        Response response = realm.testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", SECRET_VALUE));
        assertStatus(response, 204);

        // no reuse password if the server is different (localhost) to the saved one (127.0.0.1)
        mailServer.credentials("admin@localhost", password);
        response = realm.testSMTPConnection(settings("localhost", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", SECRET_VALUE));
        assertStatus(response, 500);

        // from address changed — guard must reject reuse even though host/port/user match
        mailServer.credentials("admin@localhost", password);
        response = realm.testSMTPConnection(smtpMap("127.0.0.1", "3025", "attacker@evil.example", "true", null, null,
                "admin@localhost", SECRET_VALUE, null, null, null));
        assertStatus(response, 500);

        // all fields match including the newly-checked ones — reuse must succeed
        mailServer.credentials("admin@localhost", password);
        response = realm.testSMTPConnection(smtpMap("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", SECRET_VALUE, "", "", null));
        assertStatus(response, 204);
    }

    @Test
    @Order(6)
    public void testWithTokenAuthEnabledAndTokenCacheAndSavedCredentials() throws Exception {
        final var realm = adminClient.realms().realm(managedRealm.getName());

        final var realmRep = realm.toRepresentation();
        realmRep.setSmtpServer(smtpMapForTokenAuth("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-I", "secret", "basic", null, null));
        managedRealm.updateWithCleanup(r -> RealmBuilder.update(realmRep));

        //verify token sent to smtp
        mailServer.credentials("admin@localhost", token -> {
            var accessToken = oAuthClient.verifyToken(token, AccessToken.class);
            return accessToken.isActive();
        });

        final var firstResponse = realm.testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-I", SECRET_VALUE, "basic"));

        assertStatus(firstResponse, 204);
        assertMailReceived();
        assertClientLoginEventsCountAndClear(realm, "test-smtp-client-I", 1);
        assertEventsEmpty(realm);

        final var secondResponse = realm.testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-I", SECRET_VALUE, "basic"));

        assertStatus(secondResponse, 204);
        assertMailReceived();
        assertEventsEmpty(realm);

        // no reuse password if the server is different (localhost) to the saved one (127.0.0.1)
        final var thirdResponse = realm.testSMTPConnection(settings("localhost", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-I", SECRET_VALUE, "basic"));
        assertStatus(thirdResponse, 500);

        final var fourthResponse = realm.testSMTPConnection(smtpMapForTokenAuth("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", "http://attacker.evil.example/steal", "test-smtp-client-I", SECRET_VALUE, "basic", null, null));
        assertStatus(fourthResponse, 500);
    }

    @Test
    @Order(7)
    public void testWithTokenAuthEnabledRetryGivesUp() throws Exception {
        RealmResource realm = adminClient.realms().realm(managedRealm.getName());
        RealmRepresentation realmRep = realm.toRepresentation();

        //decline token sent to smtp
        mailServer.credentials("admin@localhost", token -> false);

        final var response = realm.testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-II", "secret", "basic"));

        assertStatus(response, 500);
        assertMailNotReceived();
        assertClientLoginEventsCountAndClear(realm, "test-smtp-client-II", 2);
        assertEventsEmpty(realm);

    }

    @Test
    @Order(8)
    public void testWithTokenAuthEnabledAndRetryWithValidTokenInSecondTry() throws Exception {
        final var realm = adminClient.realms().realm(managedRealm.getName());

        final List<AccessToken> tempAccessToken = new ArrayList<>();

        //decline token sent to smtp
        mailServer.credentials("admin@localhost", token -> {
            var accessToken = oAuthClient
                    .verifyToken(token, AccessToken.class);
            if (tempAccessToken.isEmpty()) {
                tempAccessToken.add(accessToken);
                // even a valid token is declined for the test
                return false;
            } else {
                // make sure retry created a new token
                Assertions.assertNotEquals(tempAccessToken.stream().findFirst().orElseThrow().getId(),accessToken.getId());
                tempAccessToken.clear();
                return accessToken.isActive();
            }

        });

        final var response = realm.testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), "test-smtp-client-III", "secret", "basic"));

        assertStatus(response, 204);
        assertMailReceived();
        assertClientLoginEventsCountAndClear(realm, "test-smtp-client-III", 2);
        assertEventsEmpty(realm);

    }

    @Test
    @Order(10)
    public void testWithTokenAuthRefreshesTokenBeforeItExpires() throws Exception {
        // 120-second token: refreshed 30 seconds before it expires
        assertTokenReusedThenRefreshed("test-smtp-client-IV", 60, 100);
    }

    @Test
    @Order(11)
    public void testWithTokenAuthRefreshesShortLivedTokenHalfwayThroughItsLifetime() throws Exception {
        // 40-second token: refreshed after 20 seconds, a 30-second margin would already refresh it after 10
        assertTokenReusedThenRefreshed("test-smtp-client-V", 15, 25);
    }

    private void assertTokenReusedThenRefreshed(String clientId, int reusedAfterSeconds, int refreshedAfterSeconds) throws Exception {
        final var realm = adminClient.realms().realm(managedRealm.getName());
        mailServer.credentials("admin@localhost", token -> true);
        final var settings = settings("127.0.0.1", "3025", "auto@keycloak.org", "true", null, null,
                "admin@localhost", keycloakUrls.getToken(managedRealm.getName()), clientId, "secret", "basic");

        assertStatus(realm.testSMTPConnection(settings), 204);
        assertMailReceived();
        assertClientLoginEventsCountAndClear(realm, clientId, 1);

        timeOffSet.set(reusedAfterSeconds);
        assertStatus(realm.testSMTPConnection(settings), 204);
        assertMailReceived();
        assertEventsEmpty(realm);

        timeOffSet.set(refreshedAfterSeconds);
        assertStatus(realm.testSMTPConnection(settings), 204);
        assertMailReceived();
        assertClientLoginEventsCountAndClear(realm, clientId, 1);
        assertEventsEmpty(realm);
    }

    @Test
    @Order(9)
    public void testAllowUTF8() throws Exception {
        // utf8 on from not allowed if allowutf8 not enabled
        Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "autoñ@keycloak.org",
                null, null, null, null, null));
        assertStatus(response, 500);

        // utf-8 on domain part is not allowed if allowutf8 not present
        response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloakñ.org",
                null, null, null, null, null));
        assertStatus(response, 500);

        // GreenMail advertises SMTPUTF8, so a UTF-8 in domain is allowed if utf8 configured
        response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(smtpMap("127.0.0.1", "3025", "auto@keycloakñ.org",
                null, null, null, null, null, null, null, "true"));
        assertStatus(response, 204);
        assertMailReceived();

        // GreenMail advertises SMTPUTF8, so a UTF-8 in username is allowed if utf8 configured
        response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(smtpMap("127.0.0.1", "3025", "autoñ@keycloak.org",
                null, null, null, null, null, null, null, "true"));
        assertStatus(response, 204);
        assertMailReceived();

        // utf8 on address
        RealmResource realmRes = adminClient.realms().realm(managedRealm.getName());
        RealmRepresentation realmRep = realmRes.toRepresentation();
        realmRep.getSmtpServer().put(EmailSenderProvider.CONFIG_ALLOW_UTF8, Boolean.TRUE.toString());
        realmRes.update(realmRep);

        AccessToken token = oAuthClient.parseToken(adminClient.tokenManager().getAccessToken().getToken(), AccessToken.class);
        UserResource userRes = adminClient.realm("default").users().get(token.getSubject());
        UserRepresentation userRep = userRes.toRepresentation();
        final String previousEmail = userRep.getEmail();
        userRep.setEmail("adminñ@localhost");
        userRes.update(userRep);

        try {
            // not allowed on address if allowutf8 not enabled
            response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(settings("127.0.0.1", "3025", "auto@keycloak.org",
                    null, null, null, null, null));
            assertStatus(response, 500);

            // a UTF-8 recipient is allowed when the server advertises SMTPUTF8
            response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(smtpMap("127.0.0.1", "3025", "auto@keycloak.org",
                    null, null, null, null, null, null, null, "true"));
            assertStatus(response, 204);
            assertMailReceived();
        } finally {
            userRep.setEmail(previousEmail);
            userRes.update(userRep);
            realmRep.getSmtpServer().remove(EmailSenderProvider.CONFIG_ALLOW_UTF8);
            realmRes.update(realmRep);
        }
    }

    @Test
    @Order(12)
    public void testAllowUTF8RejectedWithoutSMTPUTF8() throws Exception {
        try (SmtpServerWithoutUtf8 smtpServer = new SmtpServerWithoutUtf8()) {
            Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(smtpMap(
                    "127.0.0.1", Integer.toString(smtpServer.getPort()), "autoñ@keycloak.org",
                    null, null, null, null, null, null, null, "true"));
            assertStatus(response, 500);
            SmtpResult result = smtpServer.result().get(10, TimeUnit.SECONDS);
            assertTrue(result.ehloReceived());
            assertFalse(result.mailFromReceived());
        }
    }

    @Test
    @Order(13)
    public void testAllowUTF8ConnectionTestRequiresSMTPUTF8WithAsciiAddresses() throws Exception {
        try (SmtpServerWithoutUtf8 smtpServer = new SmtpServerWithoutUtf8()) {
            Response response = adminClient.realms().realm(managedRealm.getName()).testSMTPConnection(smtpMap(
                    "127.0.0.1", Integer.toString(smtpServer.getPort()), "auto@keycloak.org",
                    null, null, null, null, null, null, null, "true"));
            assertStatus(response, 500);
            SmtpResult result = smtpServer.result().get(10, TimeUnit.SECONDS);
            assertTrue(result.ehloReceived());
            assertFalse(result.mailFromReceived());
        }
    }

    @Test
    @Order(14)
    public void testAllowUTF8NormalSendAllowsAsciiAddressesWithoutSMTPUTF8() throws Exception {
        try (SmtpServerWithoutUtf8 smtpServer = new SmtpServerWithoutUtf8()) {
            RealmResource realm = adminClient.realms().realm(managedRealm.getName());
            RealmRepresentation realmRep = realm.toRepresentation();
            Map<String, String> previousSettings = realmRep.getSmtpServer();
            realmRep.setSmtpServer(smtpMap("127.0.0.1", Integer.toString(smtpServer.getPort()), "auto@keycloak.org",
                    null, null, null, null, null, null, null, "true"));
            realm.update(realmRep);

            try {
                AccessToken token = oAuthClient.parseToken(adminClient.tokenManager().getAccessToken().getToken(), AccessToken.class);
                adminClient.realm(managedRealm.getName()).users().get(token.getSubject()).sendVerifyEmail();
                SmtpResult result = smtpServer.result().get(10, TimeUnit.SECONDS);
                assertTrue(result.ehloReceived());
                assertTrue(result.mailFromReceived());
                assertTrue(result.messageReceived());
            } finally {
                realmRep.setSmtpServer(previousSettings);
                realm.update(realmRep);
            }
        }
    }

    @Test
    @Order(15)
    public void testAllowUTF8NormalSendRejectsNonAsciiAddressesWithoutSMTPUTF8() throws Exception {
        RealmResource realm = adminClient.realms().realm(managedRealm.getName());
        RealmRepresentation realmRep = realm.toRepresentation();
        Map<String, String> previousSettings = realmRep.getSmtpServer();
        AccessToken token = oAuthClient.parseToken(adminClient.tokenManager().getAccessToken().getToken(), AccessToken.class);
        UserResource user = adminClient.realm(managedRealm.getName()).users().get(token.getSubject());
        UserRepresentation userRep = user.toRepresentation();
        String previousEmail = userRep.getEmail();

        try {
            for (String field : List.of("from", "recipient", "replyTo", "envelopeFrom")) {
                try (SmtpServerWithoutUtf8 smtpServer = new SmtpServerWithoutUtf8()) {
                    Map<String, String> config = smtpMap("127.0.0.1", Integer.toString(smtpServer.getPort()), "auto@keycloak.org",
                            null, null, null, null, null, null, null, "true");
                    userRep.setEmail("recipient".equals(field) ? "adminñ@localhost" : previousEmail);
                    user.update(userRep);
                    if (!"recipient".equals(field)) {
                        config.put(field, "autoñ@keycloak.org");
                    }
                    realmRep.setSmtpServer(config);
                    realm.update(realmRep);

                    WebApplicationException error = assertThrows(WebApplicationException.class, user::sendVerifyEmail, field);
                    assertEquals(500, error.getResponse().getStatus(), field);
                    SmtpResult result = smtpServer.result().get(10, TimeUnit.SECONDS);
                    assertTrue(result.ehloReceived(), field);
                    assertFalse(result.mailFromReceived(), field);
                }
            }
        } finally {
            userRep.setEmail(previousEmail);
            user.update(userRep);
            realmRep.setSmtpServer(previousSettings);
            realm.update(realmRep);
        }
    }

    private record SmtpResult(boolean ehloReceived, boolean mailFromReceived, boolean messageReceived) {
    }

    private static class SmtpServerWithoutUtf8 implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final CompletableFuture<SmtpResult> result;

        private SmtpServerWithoutUtf8() throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            serverSocket.setSoTimeout(10000);
            result = CompletableFuture.supplyAsync(this::serve);
        }

        private int getPort() {
            return serverSocket.getLocalPort();
        }

        private CompletableFuture<SmtpResult> result() {
            return result;
        }

        private SmtpResult serve() {
            try (Socket socket = serverSocket.accept();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                socket.setSoTimeout(10000);
                respond(writer, "220 localhost ready");
                boolean ehloReceived = false;
                boolean mailFromReceived = false;
                boolean messageReceived = false;
                boolean readingData = false;
                String command;
                while ((command = reader.readLine()) != null) {
                    if (readingData) {
                        if (command.equals(".")) {
                            readingData = false;
                            messageReceived = true;
                            respond(writer, "250 accepted");
                        }
                    } else if (command.startsWith("EHLO ")) {
                        ehloReceived = true;
                        respond(writer, "250 localhost");
                    } else if (command.startsWith("MAIL FROM:")) {
                        mailFromReceived = true;
                        respond(writer, "250 accepted");
                    } else if (command.startsWith("RCPT TO:")) {
                        respond(writer, "250 accepted");
                    } else if (command.equals("DATA")) {
                        readingData = true;
                        respond(writer, "354 end with <CRLF>.<CRLF>");
                    } else if (command.equals("QUIT")) {
                        respond(writer, "221 goodbye");
                        break;
                    } else {
                        throw new IOException("Unexpected SMTP command: " + command);
                    }
                }
                return new SmtpResult(ehloReceived, mailFromReceived, messageReceived);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }

        private static void respond(BufferedWriter writer, String response) throws IOException {
            writer.write(response);
            writer.write("\r\n");
            writer.flush();
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }

    private Map<String, String> settings(String host, String port, String from, String auth, String ssl, String starttls,
                                         String username, String password) throws Exception {
        return smtpMap(host, port, from, auth, ssl, starttls, username, password, "", "", null);
    }

    private Map<String, String> settings(String host, String port, String from, String auth, String ssl, String starttls,
                                         String username, String authTokenUrl, String authTokenClientId, String authTokenClientSecret, String authTokenScope) throws Exception {
        return smtpMapForTokenAuth(host, port, from, auth, ssl, starttls, username, authTokenUrl, authTokenClientId, authTokenClientSecret, authTokenScope,"", "");
    }

    private Map<String, String> smtpMapForTokenAuth(String host, String port, String from, String auth, String ssl, String starttls,
                                                    String username, String authTokenUrl, String authTokenClientId, String authTokenClientSecret, String authTokenScope, String replyTo, String envelopeFrom) {
        Map<String, String> config = new HashMap<>();
        config.put("host", host);
        config.put("port", port);
        config.put("from", from);
        config.put("ssl", ssl);
        config.put("starttls", starttls);
        config.put("user", username);
        config.put("auth", auth);
        config.put("authType", "token");
        config.put("authTokenUrl", authTokenUrl);
        config.put("authTokenClientId", authTokenClientId);
        config.put("authTokenClientSecret", authTokenClientSecret);
        config.put("authTokenScope", authTokenScope);
        config.put("replyTo", replyTo);
        config.put("envelopeFrom", envelopeFrom);
        return config;
    }

    private Map<String, String> smtpMap(String host, String port, String from, String auth, String ssl, String starttls,
                                        String username, String password, String replyTo, String envelopeFrom, String allowutf8) {
        Map<String, String> config = new HashMap<>();
        config.put("host", host);
        config.put("port", port);
        config.put("from", from);
        config.put("auth", auth);
        config.put("authType", "basic");
        config.put("ssl", ssl);
        config.put("starttls", starttls);
        config.put("user", username);
        config.put("password", password);
        config.put("replyTo", replyTo);
        config.put("envelopeFrom", envelopeFrom);
        if (allowutf8 != null) {
            config.put(EmailSenderProvider.CONFIG_ALLOW_UTF8, allowutf8);
        }
        return config;
    }

    private void assertClientLoginEventsCountAndClear(RealmResource realm, String clientId, int count) {
        var events = realm.getEvents();
        Assertions.assertEquals(count, events.stream().filter(e -> clientId.equals(e.getClientId())).count());
        events.stream().filter(e -> clientId.equals(e.getClientId())).forEach(event -> Assertions.assertEquals("CLIENT_LOGIN", event.getType()));
        realm.clearEvents();
    }

    private void assertEventsEmpty(RealmResource realm) {
        Assertions.assertTrue(realm.getEvents().isEmpty());
    }

    private void assertStatus(Response response, int status) {
        assertEquals(status, response.getStatus());
        response.close();
    }

    private void assertMailReceived(String... from) {
        if (mailServer.getReceivedMessages().length == 1) {
            try {
                MimeMessage message = mailServer.getReceivedMessages()[0];
                if (from.length > 0) {
                    assertArrayEquals(from, Arrays.stream(message.getFrom()).map(Address::toString).toArray(String[]::new));
                }
                assertEquals("[KEYCLOAK] - SMTP test message", message.getSubject());
                mailServer.runCleanup();
            } catch (Exception e) {
                e.printStackTrace();
            }
        } else {
            fail("E-mail was not received");
        }
    }

    private void assertMailNotReceived() {
        assertEquals(0, mailServer.getReceivedMessages().length);
    }

    public static class SMTPRealmWithClientAndUser implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.eventsEnabled(true); //testing XOAUTH2 token caching behaviour

            realm.clients(ClientBuilder.create("myclient")
                    .secret("mysecret")
                    .directAccessGrantsEnabled(true));

            //add client for token gathering (XOAUTH2)
            //reuse the same client does not work
            realm.clients(ClientBuilder.create("test-smtp-client-I")
                    .secret("secret")
                    .serviceAccountsEnabled(true));
            realm.clients(ClientBuilder.create("test-smtp-client-II")
                    .secret("secret")
                    .serviceAccountsEnabled(true));
            realm.clients(ClientBuilder.create("test-smtp-client-III")
                    .secret("secret")
                    .serviceAccountsEnabled(true));
            realm.clients(ClientBuilder.create("test-smtp-client-IV")
                    .secret("secret")
                    .serviceAccountsEnabled(true)
                    .attribute(OIDCConfigAttributes.ACCESS_TOKEN_LIFESPAN, "120"));
            realm.clients(ClientBuilder.create("test-smtp-client-V")
                    .secret("secret")
                    .serviceAccountsEnabled(true)
                    .attribute(OIDCConfigAttributes.ACCESS_TOKEN_LIFESPAN, "40"));

            realm.users(UserBuilder.create("myadmin")
                    .name("My", "Admin")
                    .email("admin@localhost")
                    .emailVerified(true)
                    .password("myadmin")
                    .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.REALM_ADMIN));

            return realm;
        }
    }
}
