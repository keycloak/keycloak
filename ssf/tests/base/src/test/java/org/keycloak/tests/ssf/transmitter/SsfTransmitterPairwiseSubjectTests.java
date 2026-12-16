package org.keycloak.tests.ssf.transmitter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.common.Profile;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.mappers.PairwiseSubMapperHelper;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.ssf.Ssf;
import org.keycloak.ssf.event.caep.CaepSessionRevoked;
import org.keycloak.ssf.event.risc.RiscAccountDisabled;
import org.keycloak.ssf.event.risc.RiscAccountEnabled;
import org.keycloak.ssf.event.risc.RiscAccountPurged;
import org.keycloak.ssf.transmitter.DefaultSsfTransmitterProviderFactory;
import org.keycloak.ssf.transmitter.SsfScopes;
import org.keycloak.ssf.transmitter.SsfTransmitterConfig;
import org.keycloak.ssf.transmitter.stream.StreamConfig;
import org.keycloak.ssf.transmitter.stream.StreamDeliveryConfig;
import org.keycloak.ssf.transmitter.stream.storage.client.ClientStreamStore;
import org.keycloak.ssf.transmitter.support.SsfTransmitterUrls;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectHttpServer;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectSimpleHttp;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.server.DefaultKeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testframework.util.HttpServerUtil;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration tests proving that a receiver client with a pairwise
 * subject identifier mapper receives the same pairwise {@code sub} in
 * its Security Event Tokens as in its OIDC tokens — and never the
 * internal Keycloak user ID.
 *
 * <p>The pairwise receiver runs with {@code default_subjects=NONE} and
 * an explicitly subscribed user, so every delivery in this class also
 * proves that the subject gates keep resolving the user even though the
 * subject on the wire no longer carries the user ID. A second receiver
 * without a pairwise mapper guards the unchanged default behavior.
 */
@KeycloakIntegrationTest(config = SsfTransmitterPairwiseSubjectTests.PairwiseServerConfig.class)
public class SsfTransmitterPairwiseSubjectTests {

    static final String PAIRWISE_RECEIVER = "ssf-receiver-pairwise";
    static final String PAIRWISE_RECEIVER_SECRET = "receiver-pairwise-secret";

    static final String PLAIN_RECEIVER = "ssf-receiver-plain";
    static final String PLAIN_RECEIVER_SECRET = "receiver-plain-secret";

    static final String TEST_USER = "pairwise-tester";
    static final String TEST_EMAIL = TEST_USER + "@local.test";
    static final String TEST_PASSWORD = "test";

    static final String PAIRWISE_PUSH_CONTEXT_PATH = "/ssf/push-pairwise";
    static final String PLAIN_PUSH_CONTEXT_PATH = "/ssf/push-plain";
    static final String MOCK_PUSH_BASE_URL = "http://127.0.0.1:8500";
    static final String PUSH_AUTH_HEADER = "Bearer dummy-pairwise-receiver";

    static final long PUSH_WAIT_SECONDS = 5;

    @InjectRealm(config = PairwiseRealm.class)
    ManagedRealm realm;

    @InjectSimpleHttp
    SimpleHttp http;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectHttpServer
    HttpServer mockReceiverServer;

    private final BlockingQueue<String> pairwisePushes = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> plainPushes = new LinkedBlockingQueue<>();

    private String testUserId;

    /** The {@code sub} the pairwise receiver sees in its OIDC tokens for the test user. */
    private String pairwiseSubject;

    @BeforeEach
    public void setup() throws IOException {
        pairwisePushes.clear();
        plainPushes.clear();

        mockReceiverServer.createContext(PAIRWISE_PUSH_CONTEXT_PATH, collectingHandler(pairwisePushes));
        mockReceiverServer.createContext(PLAIN_PUSH_CONTEXT_PATH, collectingHandler(plainPushes));

        testUserId = realm.admin().users().searchByUsername(TEST_USER, true).get(0).getId();
        // Start from a known state before the streams exist, so that the
        // reset itself does not produce an account-enabled push.
        setUserEnabled(true);

        pairwiseSubject = obtainTokenSubject(PAIRWISE_RECEIVER, PAIRWISE_RECEIVER_SECRET);
        Assertions.assertNotEquals(testUserId, pairwiseSubject,
                "test setup: the pairwise receiver's tokens must not carry the internal user ID");
        Assertions.assertEquals(testUserId, obtainTokenSubject(PLAIN_RECEIVER, PLAIN_RECEIVER_SECRET),
                "test setup: the plain receiver's tokens must carry the internal user ID");

        for (String receiver : List.of(PAIRWISE_RECEIVER, PLAIN_RECEIVER)) {
            assignOptionalClientScopes(receiver, SsfScopes.SCOPE_SSF_READ, SsfScopes.SCOPE_SSF_MANAGE);
        }
        createPushStream(PAIRWISE_RECEIVER, PAIRWISE_RECEIVER_SECRET, PAIRWISE_PUSH_CONTEXT_PATH);
        createPushStream(PLAIN_RECEIVER, PLAIN_RECEIVER_SECRET, PLAIN_PUSH_CONTEXT_PATH);

        // default_subjects=NONE on the pairwise receiver: only explicitly
        // subscribed users are delivered.
        subscribeTestUser(PAIRWISE_RECEIVER);
    }

    @AfterEach
    public void cleanup() {
        bestEffortDeleteStream(PAIRWISE_RECEIVER);
        bestEffortDeleteStream(PLAIN_RECEIVER);
        for (String contextPath : List.of(PAIRWISE_PUSH_CONTEXT_PATH, PLAIN_PUSH_CONTEXT_PATH)) {
            try {
                mockReceiverServer.removeContext(contextPath);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    @Test
    public void nativeEvent_pairwiseReceiver_carriesPairwiseSubject() throws Exception {
        setUserEnabled(false);

        String push = pairwisePushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNotNull(push,
                "the subscribed user's event must reach the pairwise receiver under default_subjects=NONE");

        JsonNode set = decodeSet(push);
        Assertions.assertTrue(set.path("events").has(RiscAccountDisabled.TYPE));
        JsonNode subId = set.path("sub_id");
        Assertions.assertEquals("iss_sub", subId.path("format").asText());
        Assertions.assertEquals(set.path("iss").asText(), subId.path("iss").asText());
        Assertions.assertEquals(pairwiseSubject, subId.path("sub").asText(),
                "the SET must carry the same sub the receiver sees in its OIDC tokens");
        Assertions.assertFalse(push.contains(testUserId) || set.toString().contains(testUserId),
                "the internal user ID must not appear anywhere in the SET");
    }

    @Test
    public void nativeEvent_receiverWithoutPairwiseMapper_carriesUserId() throws Exception {
        setUserEnabled(false);

        String push = plainPushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNotNull(push, "the event must reach the receiver without a pairwise mapper");

        JsonNode subId = decodeSet(push).path("sub_id");
        Assertions.assertEquals("iss_sub", subId.path("format").asText());
        Assertions.assertEquals(testUserId, subId.path("sub").asText(),
                "a receiver without a pairwise mapper keeps receiving the internal user ID");
    }

    @Test
    public void emittedEvent_complexSubject_userMemberIsRewritten() throws Exception {
        // The emitter names the user by its internal ID; a receiver with a
        // pairwise mapper only understands the pairwise sub, so the user
        // member is rewritten while the other members pass through.
        String sessionId = "fake-session-id-123";
        try (SimpleHttpResponse res = http.doPost(emitEndpointUrl(PAIRWISE_RECEIVER))
                .auth(adminClient.tokenManager().getAccessTokenString())
                .json(Map.of(
                        "eventType", "CaepSessionRevoked",
                        "sub_id", Map.of(
                                "format", "complex",
                                "user", Map.of("format", "iss_sub", "iss", realm.getBaseUrl(), "sub", testUserId),
                                "session", Map.of("format", "opaque", "id", sessionId)),
                        "event", Map.of("event_timestamp", System.currentTimeMillis() / 1000)))
                .asResponse()) {
            Assertions.assertEquals(200, res.getStatus(), () -> "emit should succeed; body=" + safeBody(res));
            Assertions.assertEquals("dispatched", res.asJson().get("status").asText());
        }

        String push = pairwisePushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNotNull(push, "the emitted event must reach the pairwise receiver");

        JsonNode set = decodeSet(push);
        JsonNode subId = set.path("sub_id");
        Assertions.assertEquals("complex", subId.path("format").asText());
        Assertions.assertEquals("iss_sub", subId.path("user").path("format").asText());
        Assertions.assertEquals(pairwiseSubject, subId.path("user").path("sub").asText(),
                "the user member must carry the receiver's pairwise sub");
        Assertions.assertEquals(sessionId, subId.path("session").path("id").asText(),
                "the session member must pass through unchanged");
        Assertions.assertFalse(set.toString().contains(testUserId),
                "the internal user ID must not appear anywhere in the SET");
    }

    @Test
    public void emittedEvent_conflictingPairwiseMappers_reportsDeliveryFailure() throws Exception {
        // A second pairwise mapper with another salt makes the receiver's
        // pairwise subject ambiguous, so the SET cannot be shaped for it.
        // The emitter must learn about that instead of getting a jti for
        // an event that was never queued.
        ClientResource receiverClient = realm.admin().clients()
                .get(findClientByClientId(PAIRWISE_RECEIVER).getId());
        String conflictingMapperId;
        try (Response created = receiverClient.getProtocolMappers()
                .createMapper(pairwiseSubMapper("conflicting pairwise subject identifier", "another-salt"))) {
            Assertions.assertEquals(201, created.getStatus(), "test setup: the second pairwise mapper must be created");
            conflictingMapperId = ApiUtil.getCreatedId(created);
        }

        try (SimpleHttpResponse res = http.doPost(emitEndpointUrl(PAIRWISE_RECEIVER))
                .auth(adminClient.tokenManager().getAccessTokenString())
                .json(Map.of(
                        "eventType", "CaepSessionRevoked",
                        "sub_id", Map.of("format", "iss_sub", "iss", realm.getBaseUrl(), "sub", testUserId),
                        "event", Map.of("event_timestamp", System.currentTimeMillis() / 1000)))
                .asResponse()) {
            Assertions.assertEquals(500, res.getStatus(), () -> "emit must report the failure; body=" + safeBody(res));
            JsonNode body = res.asJson();
            Assertions.assertEquals("delivery_failed", body.get("error").asText());
            Assertions.assertFalse(body.toString().contains("pairwise"),
                    "the response must not disclose the receiver's mapper configuration");
        } finally {
            receiverClient.getProtocolMappers().delete(conflictingMapperId);
        }

        Assertions.assertNull(pairwisePushes.poll(2, TimeUnit.SECONDS),
                "nothing must reach the receiver when the pairwise subject is ambiguous");
    }

    @Test
    public void userDeleted_pairwiseReceiver_purgeCarriesPairwiseSubject() throws Exception {
        // The user row is gone before the event that drives account-purged
        // fires, so both the default_subjects=NONE gate and the pairwise
        // rewrite have to work from the pre-removal snapshot. If either
        // loses the user, the purge is dropped instead of delivered.
        String username = "pairwise-purged";
        String userId = createUser(username, username + "@local.test");
        subscribeUser(PAIRWISE_RECEIVER, "user-id", userId);
        String purgedPairwiseSubject = obtainTokenSubject(PAIRWISE_RECEIVER, PAIRWISE_RECEIVER_SECRET, username);
        Assertions.assertNotEquals(userId, purgedPairwiseSubject,
                "test setup: the pairwise receiver's tokens must not carry the internal user ID");

        try (Response response = realm.admin().users().delete(userId)) {
            Assertions.assertEquals(204, response.getStatus(), "user deletion should succeed");
        }

        JsonNode set = awaitSetWithEvent(pairwisePushes, RiscAccountPurged.TYPE);
        Assertions.assertNotNull(set,
                "the subscribed user's purge must reach the pairwise receiver under default_subjects=NONE");
        JsonNode subId = set.path("sub_id");
        Assertions.assertEquals("iss_sub", subId.path("format").asText());
        Assertions.assertEquals(purgedPairwiseSubject, subId.path("sub").asText(),
                "the purge must carry the sub the receiver saw in the user's OIDC tokens before the deletion");
        Assertions.assertFalse(set.toString().contains(userId),
                "the internal user ID must not appear anywhere in the SET");
    }

    // --- triggers ----------------------------------------------------------

    protected String createUser(String username, String email) {
        UserRepresentation user = UserBuilder.create(username)
                .email(email)
                .firstName("Ada")
                .lastName("PairwisePurged")
                .enabled(true)
                .password(TEST_PASSWORD)
                .build();
        try (Response response = realm.admin().users().create(user)) {
            Assertions.assertEquals(201, response.getStatus(),
                    () -> "user creation should succeed in test setup for " + username);
            return ApiUtil.getCreatedId(response);
        }
    }

    /**
     * Waits for a SET carrying the given event type, skipping pushes for
     * other events of the same user (e.g. the end of its session).
     * Returns {@code null} if none arrives in time.
     */
    protected JsonNode awaitSetWithEvent(BlockingQueue<String> pushes, String eventType) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(PUSH_WAIT_SECONDS);
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            String push = pushes.poll(remaining, TimeUnit.NANOSECONDS);
            if (push == null) {
                return null;
            }
            JsonNode set = decodeSet(push);
            if (set.path("events").has(eventType)) {
                return set;
            }
        }
        return null;
    }

    protected void setUserEnabled(boolean enabled) {
        UserResource userResource = realm.admin().users().get(testUserId);
        UserRepresentation rep = userResource.toRepresentation();
        rep.setEnabled(enabled);
        userResource.update(rep);
    }

    protected String emitEndpointUrl(String receiver) {
        return keycloakUrls.getAdmin() + "/realms/" + realm.getName()
                + "/ssf/clients/" + receiver + "/events/emit";
    }

    // --- setup ---------------------------------------------------------------

    protected HttpHandler collectingHandler(BlockingQueue<String> queue) {
        return new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try (InputStream is = exchange.getRequestBody()) {
                    queue.add(new String(is.readAllBytes(), StandardCharsets.UTF_8));
                }
                HttpServerUtil.sendResponse(exchange, 202, Map.of());
            }
        };
    }

    protected void createPushStream(String receiver, String secret, String pushContextPath) throws IOException {
        StreamDeliveryConfig delivery = new StreamDeliveryConfig();
        delivery.setMethod(Ssf.DELIVERY_METHOD_PUSH_URI);
        delivery.setEndpointUrl(MOCK_PUSH_BASE_URL + pushContextPath);
        delivery.setAuthorizationHeader(PUSH_AUTH_HEADER);

        StreamConfig streamConfig = new StreamConfig();
        streamConfig.setDelivery(delivery);
        streamConfig.setEventsRequested(Set.of(
                RiscAccountDisabled.TYPE, RiscAccountEnabled.TYPE, RiscAccountPurged.TYPE, CaepSessionRevoked.TYPE));
        streamConfig.setDescription("Pairwise subject integration test");

        String token = obtainReceiverManageToken(receiver, secret);
        try (SimpleHttpResponse response = http.doPost(SsfTransmitterUrls.getStreamsEndpointUrl(realm.getBaseUrl()))
                .json(streamConfig)
                .auth(token)
                .acceptJson()
                .asResponse()) {
            Assertions.assertEquals(201, response.getStatus(),
                    () -> "stream creation should succeed in test setup; body=" + safeBody(response));
        }
    }

    protected String obtainReceiverManageToken(String receiver, String secret) throws IOException {
        String tokenUrl = realm.getBaseUrl() + "/protocol/openid-connect/token";
        try (SimpleHttpResponse response = http.doPost(tokenUrl)
                .authBasic(receiver, secret)
                .param("grant_type", "client_credentials")
                .param("scope", SsfScopes.SCOPE_SSF_MANAGE + " " + SsfScopes.SCOPE_SSF_READ)
                .asResponse()) {
            Assertions.assertEquals(200, response.getStatus(),
                    "client_credentials grant should succeed for the receiver");
            return response.asJson().get("access_token").asText();
        }
    }

    /**
     * Logs the test user in to the given client and returns the
     * {@code sub} of the issued access token — the user identifier the
     * client actually knows.
     */
    protected String obtainTokenSubject(String clientId, String secret) throws IOException {
        return obtainTokenSubject(clientId, secret, TEST_USER);
    }

    protected String obtainTokenSubject(String clientId, String secret, String username) throws IOException {
        String tokenUrl = realm.getBaseUrl() + "/protocol/openid-connect/token";
        try (SimpleHttpResponse response = http.doPost(tokenUrl)
                .authBasic(clientId, secret)
                .param("grant_type", "password")
                .param("username", username)
                .param("password", TEST_PASSWORD)
                .asResponse()) {
            Assertions.assertEquals(200, response.getStatus(),
                    () -> "password grant should succeed for " + clientId + "; body=" + safeBody(response));
            String accessToken = response.asJson().get("access_token").asText();
            try {
                return decodeSet(accessToken).path("sub").asText();
            } catch (Exception e) {
                throw new IOException("Could not decode access token", e);
            }
        }
    }

    protected void subscribeTestUser(String receiver) throws IOException {
        subscribeUser(receiver, "user-email", TEST_EMAIL);
    }

    protected void subscribeUser(String receiver, String type, String value) throws IOException {
        String url = keycloakUrls.getAdmin() + "/realms/" + realm.getName()
                + "/ssf/clients/" + receiver + "/subjects/add";
        try (SimpleHttpResponse response = http.doPost(url)
                .auth(adminClient.tokenManager().getAccessTokenString())
                .json(Map.of("type", type, "value", value))
                .asResponse()) {
            Assertions.assertTrue(response.getStatus() >= 200 && response.getStatus() < 300,
                    () -> "subscribing the user should succeed; body=" + safeBody(response));
        }
    }

    // --- helpers ---------------------------------------------------------

    protected JsonNode decodeSet(String encoded) throws Exception {
        JWSInput jws = new JWSInput(encoded);
        return JsonSerialization.readValue(jws.getContent(), JsonNode.class);
    }

    protected void assignOptionalClientScopes(String clientId, String... scopeNames) {
        ClientRepresentation client = findClientByClientId(clientId);
        Assertions.assertNotNull(client, () -> "expected client '" + clientId + "' to exist");
        ClientResource clientResource = realm.admin().clients().get(client.getId());

        Set<String> alreadyAssigned = clientResource.getOptionalClientScopes().stream()
                .map(ClientScopeRepresentation::getName)
                .collect(Collectors.toSet());

        List<ClientScopeRepresentation> allScopes = realm.admin().clientScopes().findAll();
        for (String scopeName : scopeNames) {
            if (alreadyAssigned.contains(scopeName)) {
                continue;
            }
            ClientScopeRepresentation scope = allScopes.stream()
                    .filter(s -> scopeName.equals(s.getName()))
                    .findFirst()
                    .orElse(null);
            Assertions.assertNotNull(scope,
                    () -> "expected realm scope '" + scopeName + "' to exist");
            clientResource.addOptionalClientScope(scope.getId());
        }
    }

    protected ClientRepresentation findClientByClientId(String clientId) {
        List<ClientRepresentation> clients = realm.admin().clients().findByClientId(clientId);
        if (clients.isEmpty()) {
            return null;
        }
        return clients.get(0);
    }

    protected void bestEffortDeleteStream(String receiver) {
        String adminStreamUrl = keycloakUrls.getAdmin() + "/realms/" + realm.getName()
                + "/ssf/clients/" + receiver + "/stream";
        try (SimpleHttpResponse ignored = http.doDelete(adminStreamUrl)
                .auth(adminClient.tokenManager().getAccessTokenString())
                .asResponse()) {
            // 204 / 404 both fine
        } catch (IOException e) {
            // best-effort
        }
    }

    private String safeBody(SimpleHttpResponse response) {
        try {
            return response.asString();
        } catch (Exception e) {
            return "<no body: " + e.getMessage() + ">";
        }
    }

    // --- config ----------------------------------------------------------

    public static class PairwiseServerConfig extends DefaultKeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            KeycloakServerConfigBuilder configured = super.configure(config);
            config.features(Profile.Feature.SSF);
            config.log().categoryLevel("org.keycloak.ssf", "DEBUG");
            config.spiOption("ssf-transmitter", "default",
                    DefaultSsfTransmitterProviderFactory.CONFIG_OUTBOX_DRAINER_INTERVAL, "500ms");
            config.spiOption("ssf-transmitter", "default",
                    SsfTransmitterConfig.CONFIG_MIN_VERIFICATION_INTERVAL_SECONDS, "0");
            config.spiOption("ssf-transmitter", "default",
                    SsfTransmitterConfig.CONFIG_ALLOW_INSECURE_PUSH_TARGETS, "true");
            return configured;
        }
    }

    public static class PairwiseRealm implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("ssf-transmitter-pairwise");
            realm.attribute(Ssf.SSF_TRANSMITTER_ENABLED_KEY, "true");

            realm.eventsEnabled(true);
            realm.adminEventsEnabled(true);
            realm.eventsListeners("jboss-logging", "ssf-events");

            realm.users(
                    UserBuilder.create(TEST_USER)
                            .email(TEST_EMAIL)
                            .firstName("Ada")
                            .lastName("PairwiseTester")
                            .enabled(true)
                            .password(TEST_PASSWORD)
                            .build()
            );

            realm.clients(
                    receiver(PAIRWISE_RECEIVER, PAIRWISE_RECEIVER_SECRET, "NONE")
                            // No sector identifier URI: the sector is derived
                            // from the host of the client's redirect URIs.
                            .redirectUris("https://pairwise-receiver.local.test/*")
                            .protocolMappers(pairwiseSubMapper())
                            .build(),
                    receiver(PLAIN_RECEIVER, PLAIN_RECEIVER_SECRET, "ALL")
                            .build()
            );

            return realm;
        }

        private static ClientBuilder receiver(String clientId, String secret, String defaultSubjects) {
            return ClientBuilder.create(clientId)
                    .secret(secret)
                    .serviceAccountsEnabled(true)
                    // Used by the tests to learn the sub the client sees in its tokens.
                    .directAccessGrantsEnabled(true)
                    .publicClient(false)
                    .attribute(ClientStreamStore.SSF_ENABLED_KEY, "true")
                    .attribute(ClientStreamStore.SSF_VALID_PUSH_URLS_KEY, MOCK_PUSH_BASE_URL + "/*")
                    .attribute(ClientStreamStore.SSF_DEFAULT_SUBJECTS_KEY, defaultSubjects);
        }

        private static ProtocolMapperRepresentation pairwiseSubMapper() {
            return SsfTransmitterPairwiseSubjectTests.pairwiseSubMapper("pairwise subject identifier", "pairwise-test-salt");
        }
    }

    static ProtocolMapperRepresentation pairwiseSubMapper(String name, String salt) {
        ProtocolMapperRepresentation mapper = new ProtocolMapperRepresentation();
        mapper.setName(name);
        mapper.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        mapper.setProtocolMapper("oidc-sha256-pairwise-sub-mapper");
        mapper.setConfig(Map.of(PairwiseSubMapperHelper.PAIRWISE_SUB_ALGORITHM_SALT, salt));
        return mapper;
    }
}
