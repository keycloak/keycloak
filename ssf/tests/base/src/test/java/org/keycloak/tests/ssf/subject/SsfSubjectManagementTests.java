package org.keycloak.tests.ssf.subject;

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

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.common.Profile;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.AccountRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.UserModel;
import org.keycloak.representations.account.UserRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.representations.userprofile.config.UPConfig.UnmanagedAttributePolicy;
import org.keycloak.ssf.Ssf;
import org.keycloak.ssf.event.caep.CaepSessionRevoked;
import org.keycloak.ssf.subject.SubjectResolver;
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
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.DefaultKeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.HttpServerUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.userprofile.UserProfileConstants;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration tests for SSF subject management: the admin
 * add/remove/ignore/check endpoints, the receiver add/remove endpoints
 * with the add policy and admin ignores they must honor, and the
 * dispatcher's subject subscription filter.
 *
 * <p>The realm is configured with {@code default_subjects=NONE} on the
 * receiver client so events are only delivered to explicitly subscribed
 * users. A test user is pre-created for the password-grant + logout flow.
 */
@KeycloakIntegrationTest(config = SsfSubjectManagementTests.SubjectMgmtServerConfig.class)
public class SsfSubjectManagementTests {

    static final String RECEIVER = "ssf-receiver-subjects";
    static final String RECEIVER_SECRET = "receiver-subjects-secret";

    static final String TEST_USER = "subject-tester";
    static final String TEST_EMAIL = "subject-tester@local.test";
    static final String TEST_PASSWORD = "test";

    static final String PUSH_CONTEXT_PATH = "/ssf/push-subjects";
    static final String MOCK_PUSH_ENDPOINT = "http://127.0.0.1:8500" + PUSH_CONTEXT_PATH;
    static final String PUSH_AUTH_HEADER = "Bearer dummy-subjects-receiver";

    static final long PUSH_WAIT_SECONDS = 5;

    @InjectRealm(config = SubjectMgmtRealm.class)
    ManagedRealm realm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectOAuthClient
    OAuthClient oauthClient;

    @InjectSimpleHttp
    SimpleHttp http;

    @InjectAdminClient
    Keycloak adminClient;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectHttpServer
    HttpServer mockReceiverServer;

    private final BlockingQueue<String> pushes = new LinkedBlockingQueue<>();

    @BeforeEach
    public void setup() {
        pushes.clear();
        mockReceiverServer.createContext(PUSH_CONTEXT_PATH, new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try (InputStream is = exchange.getRequestBody()) {
                    pushes.add(new String(is.readAllBytes(), StandardCharsets.UTF_8));
                }
                HttpServerUtil.sendResponse(exchange, 202, Map.of());
            }
        });
        assignOptionalClientScopes(RECEIVER, SsfScopes.SCOPE_SSF_READ, SsfScopes.SCOPE_SSF_MANAGE);
    }

    @AfterEach
    public void cleanup() {
        bestEffortDeleteStream(RECEIVER);
        try {
            mockReceiverServer.removeContext(PUSH_CONTEXT_PATH);
        } catch (IllegalArgumentException ignored) {
        }
        // Clear the ssf.notify attribute from the test user
        bestEffortClearNotifyAttribute();
        // Drop any org created by an inspection test so the next test
        // starts from a clean slate.
        bestEffortDeleteAllOrganizations();
        // Drop sessions created via the receiver and restore the default
        // add policy so receiver-add tests don't leak into each other.
        bestEffortLogoutTestUser();
        setReceiverSubjectAddPolicy(null);
    }

    // ---- admin add / remove / ignore endpoints ----

    @Test
    public void adminAddSubject_byEmail_returns200() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("notified", body.get("status").asText());
            Assertions.assertEquals("user", body.get("entity_type").asText());
            Assertions.assertNotNull(body.get("entity_id").asText());
        }
    }

    @Test
    public void adminAddSubject_idempotent_returns200() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
        }
        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus(),
                    "second add for the same subject should still succeed (idempotent)");
        }
    }

    @Test
    public void adminRemoveSubject_returns200() throws IOException {

        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {}
        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/remove",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("not_notified", body.get("status").asText());
            Assertions.assertEquals("user", body.get("entity_type").asText());
            Assertions.assertNotNull(body.get("entity_id").asText());
        }
    }

    @Test
    public void adminIgnoreSubject_returns200() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("ignored", body.get("status").asText());
        }
    }

    @Test
    public void adminAddSubject_unknownUser_returns404() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", "nonexistent@nowhere.test")) {
            Assertions.assertEquals(404, res.getStatus());
        }
    }

    @Test
    public void adminAddSubject_byUsername_returns200() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-username", TEST_USER)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("notified", body.get("status").asText());
            Assertions.assertEquals("user", body.get("entity_type").asText());
        }
    }

    // ---- admin check endpoint (read-only inspection) ----

    @Test
    public void adminCheckSubject_unsubscribedUser_NONE_returns_not_notified() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("not_notified", body.get("status").asText());
            Assertions.assertEquals("user", body.get("entity_type").asText());
            Assertions.assertNotNull(body.get("entity_id").asText());
        }
    }

    @Test
    public void adminCheckSubject_afterAdd_returns_notified() throws IOException {

        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {}

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            Assertions.assertEquals("notified", res.asJson().get("status").asText());
        }
    }

    @Test
    public void adminCheckSubject_afterIgnore_returns_ignored() throws IOException {

        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            Assertions.assertEquals("ignored", res.asJson().get("status").asText());
        }
    }

    @Test
    public void adminCheckSubject_unknownUser_returns404() throws IOException {

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", "nonexistent@nowhere.test")) {
            Assertions.assertEquals(404, res.getStatus());
        }
    }

    @Test
    public void adminCheckSubject_orgNotifies_noUserExplicit_returns_notified_via_org() throws IOException {

        // Create an org with notify=true for the receiver and add the user as a member.
        String orgAlias = createOrgWithReceiverAttribute(true);
        addUserToOrg(orgAlias, TEST_EMAIL);

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("notified_via_org", body.get("status").asText());
            Assertions.assertEquals(orgAlias, body.get("source_org_alias").asText(),
                    "source_org_alias should identify which membership tipped the gate");
        }
    }

    /**
     * Regression guard: per-user explicit settings must always win over
     * org-membership inheritance. A user with
     * {@code ssf.notify.<clientId>=false} (set via /subjects/ignore)
     * who also belongs to an org with {@code ssf.notify.<clientId>=true}
     * must inspect as {@code "ignored"}, not {@code "notified_via_org"}.
     */
    @Test
    public void adminCheckSubject_userIgnoredOverridesOrgNotified_returns_ignored() throws IOException {

        // Org notifies the user.
        String orgAlias = createOrgWithReceiverAttribute(true);
        addUserToOrg(orgAlias, TEST_EMAIL);
        // User-level ignore — should win over the org-level notify.
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
            var body = res.asJson();
            Assertions.assertEquals("ignored", body.get("status").asText(),
                    "per-user ssf.notify=false must win over an org's ssf.notify=true");
            Assertions.assertTrue(body.get("source_org_alias") == null
                            || body.get("source_org_alias").isNull(),
                    "source_org_alias must be absent when the decision is user-explicit");
        }
    }

    // ---- dispatcher filter: NONE mode ----

    @Test
    public void dispatcher_defaultSubjectsNone_skipsUnsubscribedUser() throws Exception {
        String token = obtainReceiverToken();
        createPushStream(token);

        // User is NOT subscribed — logout should NOT produce a push
        triggerUserLogout();

        String push = pushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNull(push,
                "unsubscribed user's event should NOT reach the receiver in NONE mode");
    }

    @Test
    public void dispatcher_defaultSubjectsNone_deliversSubscribedUser() throws Exception {

        // Subscribe the user first
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/add",
                "user-email", TEST_EMAIL)) {}

        String token = obtainReceiverToken();
        createPushStream(token);

        triggerUserLogout();

        String push = pushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNotNull(push,
                "subscribed user's event should reach the receiver in NONE mode");
    }

    @Test
    public void accountStaleSavePreservesSubscriptionAndDeliversOnNoneStream() throws Exception {
        realm.dirty();
        UPConfig profileConfig = realm.admin().users().userProfile().getConfiguration();
        profileConfig.setUnmanagedAttributePolicy(UnmanagedAttributePolicy.ENABLED);
        UPAttributePermissions userEditable = new UPAttributePermissions(Set.of(UserProfileConstants.ROLE_USER),
                Set.of(UserProfileConstants.ROLE_USER, UserProfileConstants.ROLE_ADMIN));
        profileConfig.addOrReplaceAttribute(new UPAttribute("ssf.notify." + RECEIVER, userEditable));
        profileConfig.addOrReplaceAttribute(new UPAttribute("ssf.notifyRemovedAt." + RECEIVER, userEditable));
        realm.admin().users().userProfile().update(profileConfig);
        String accountUrl = realm.getBaseUrl() + "/account";
        AccessTokenResponse userToken = oauthClient.passwordGrantRequest(TEST_USER, TEST_PASSWORD).send();
        Assertions.assertNotNull(userToken.getAccessToken(), "password grant should succeed for account API access");
        UserRepresentation staleAccount;
        try (SimpleHttpResponse response = http.doGet(accountUrl).acceptJson().auth(userToken.getAccessToken()).asResponse()) {
            Assertions.assertEquals(200, response.getStatus());
            staleAccount = response.asJson(UserRepresentation.class);
        }

        // These values come from the trusted admin-managed subscription state.
        runOnServer.run(session -> {
            UserModel user = session.users().getUserByUsername(session.getContext().getRealm(), TEST_USER);
            user.setSingleAttribute("ssf.notify." + RECEIVER, "true");
            user.setSingleAttribute("ssf.notifyRemovedAt." + RECEIVER, "1");
        });

        // The stale payload omits the subscription and tries to alter its tombstone.
        staleAccount.singleAttribute("ssf.notifyRemovedAt." + RECEIVER, "999");
        staleAccount.singleAttribute("ssf.notify.unmanaged", "true");
        staleAccount.setFirstName("Updated");
        try (SimpleHttpResponse response = http.doPost(accountUrl).acceptJson()
                .auth(userToken.getAccessToken()).json(staleAccount).asResponse()) {
            Assertions.assertEquals(204, response.getStatus(), "ordinary account update should succeed");
        }

        runOnServer.run(session -> {
            UserModel user = session.users().getUserByUsername(session.getContext().getRealm(), TEST_USER);
            Assertions.assertEquals("true", user.getFirstAttribute("ssf.notify." + RECEIVER));
            Assertions.assertEquals("1", user.getFirstAttribute("ssf.notifyRemovedAt." + RECEIVER));
            Assertions.assertNull(user.getFirstAttribute("ssf.notify.unmanaged"));
            Assertions.assertEquals("Updated", user.getFirstName());
        });

        String token = obtainReceiverToken();
        createPushStream(token);
        triggerUserLogout();
        Assertions.assertNotNull(pushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS),
                "the preserved subscription should receive a SET on the NONE stream");
    }

    @Test
    public void dispatcher_defaultSubjectsNone_ignoredUserDoesNotReceive() throws Exception {

        // Explicitly ignore the user
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}

        String token = obtainReceiverToken();
        createPushStream(token);

        triggerUserLogout();

        String push = pushes.poll(PUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertNull(push,
                "ignored user's event should NOT reach the receiver");
    }

    // ---- receiver add: ssf.receiverSubjectAddPolicy ----

    @Test
    public void receiverAdd_defaultPolicy_unrelatedUser_notSubscribed() throws Exception {
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);

        // Silent mode: the denial is indistinguishable from success on the wire.
        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("not_notified",
                "a receiver must not subscribe a user who never authenticated via it");
    }

    @Test
    public void receiverAdd_defaultPolicy_userAuthenticatedViaReceiver_subscribed() throws Exception {
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);
        loginTestUserViaReceiver();

        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("notified",
                "a user with a session for the receiver may be added under AUTHENTICATED");
    }

    @Test
    public void receiverAdd_adminIgnoredUser_staysIgnored() throws Exception {
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);
        loginTestUserViaReceiver();
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}

        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("ignored", "a receiver add must not lift an admin ignore");
    }

    @Test
    public void receiverAdd_anyPolicy_unrelatedUser_subscribed() throws Exception {
        setReceiverSubjectAddPolicy("ANY");
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);

        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("notified", "ANY lets the receiver add any realm user");
    }

    @Test
    public void receiverAdd_nonePolicy_userAuthenticatedViaReceiver_notSubscribed() throws Exception {
        setReceiverSubjectAddPolicy("NONE");
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);
        loginTestUserViaReceiver();

        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("not_notified", "NONE rejects every receiver-driven add");
    }

    // ---- receiver remove: admin exclusion ----

    @Test
    public void receiverRemoveThenAdd_adminIgnoredUser_staysIgnored() throws Exception {
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);
        // Without the ignore, AUTHENTICATED would permit the add.
        loginTestUserViaReceiver();
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}

        // The denied remove still answers 204, so it doesn't reveal the ignore.
        Assertions.assertEquals(204, receiverRemove(token, stream.getStreamId(), TEST_EMAIL));
        Assertions.assertEquals(200, receiverAdd(token, stream.getStreamId(), TEST_EMAIL));

        assertCheckStatus("ignored",
                "a receiver must not lift an admin ignore by removing and re-adding the subject");
    }

    @Test
    public void receiverRemoveThenAdd_anyPolicy_adminIgnoredOrganization_staysIgnored() throws Exception {
        // ANY is the only policy under which a receiver may add an organization.
        setReceiverSubjectAddPolicy("ANY");
        // The org carries the exclusion marker the admin console's "Ignore" writes.
        String orgAlias = createOrgWithReceiverAttribute(false);
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);

        Assertions.assertEquals(204, receiverRemoveOrganization(token, stream.getStreamId(), orgAlias));
        Assertions.assertEquals(200, receiverAddOrganization(token, stream.getStreamId(), orgAlias));

        assertCheckStatus("org-alias", orgAlias, "ignored",
                "a receiver must not lift an admin ignore on an organization by removing and re-adding it");
    }

    @Test
    public void adminRemove_afterReceiverRemove_liftsIgnore() throws Exception {
        String token = obtainReceiverToken();
        StreamConfig stream = createPushStream(token);
        try (SimpleHttpResponse ignored = adminSubjectRequest(RECEIVER, "subjects/ignore",
                "user-email", TEST_EMAIL)) {}
        Assertions.assertEquals(204, receiverRemove(token, stream.getStreamId(), TEST_EMAIL));

        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/remove",
                "user-email", TEST_EMAIL)) {
            Assertions.assertEquals(200, res.getStatus());
        }

        assertCheckStatus("not_notified", "an admin remove must still lift an admin ignore");
    }

    // ---- helpers ----

    protected int receiverAdd(String token, String streamId, String email) throws IOException {
        return receiverSubjectRequest("subjects/add", token, streamId, Map.of("format", "email", "email", email));
    }

    protected int receiverRemove(String token, String streamId, String email) throws IOException {
        return receiverSubjectRequest("subjects/remove", token, streamId, Map.of("format", "email", "email", email));
    }

    protected int receiverAddOrganization(String token, String streamId, String orgAlias) throws IOException {
        return receiverSubjectRequest("subjects/add", token, streamId, organizationSubject(orgAlias));
    }

    protected int receiverRemoveOrganization(String token, String streamId, String orgAlias) throws IOException {
        return receiverSubjectRequest("subjects/remove", token, streamId, organizationSubject(orgAlias));
    }

    protected Map<String, Object> organizationSubject(String orgAlias) {
        return Map.of(
                "format", "complex",
                "tenant", Map.of("format", "uri", "uri", SubjectResolver.ORG_URN_ALIAS_PREFIX + orgAlias));
    }

    protected int receiverSubjectRequest(String action, String token, String streamId,
                                         Map<String, Object> subject) throws IOException {
        Map<String, Object> body = Map.of(
                "stream_id", streamId,
                "subject", subject);
        try (SimpleHttpResponse res = http.doPost(realm.getBaseUrl() + "/ssf/transmitter/" + action)
                .json(body)
                .auth(token)
                .asResponse()) {
            return res.getStatus();
        }
    }

    protected void assertCheckStatus(String expected, String message) throws IOException {
        assertCheckStatus("user-email", TEST_EMAIL, expected, message);
    }

    protected void assertCheckStatus(String type, String value, String expected, String message) throws IOException {
        try (SimpleHttpResponse res = adminSubjectRequest(RECEIVER, "subjects/check", type, value)) {
            Assertions.assertEquals(200, res.getStatus());
            Assertions.assertEquals(expected, res.asJson().get("status").asText(), message);
        }
    }

    /**
     * Password grant through the receiver client so the test user ends
     * up with a user session holding a client session for the receiver.
     */
    protected void loginTestUserViaReceiver() throws IOException {
        String tokenUrl = realm.getBaseUrl() + "/protocol/openid-connect/token";
        try (SimpleHttpResponse response = http.doPost(tokenUrl)
                .authBasic(RECEIVER, RECEIVER_SECRET)
                .param("grant_type", "password")
                .param("username", TEST_USER)
                .param("password", TEST_PASSWORD)
                .asResponse()) {
            Assertions.assertEquals(200, response.getStatus());
        }
    }

    /**
     * Sets the receiver's add policy; {@code null} restores the default.
     * The default is restored by blanking the attribute rather than
     * omitting it, because a client update only writes the attributes
     * present in the representation — an omitted key keeps its stored
     * value. A blank value parses to the default policy.
     */
    protected void setReceiverSubjectAddPolicy(String policy) {
        ClientRepresentation client = findClientByClientId(RECEIVER);
        client.getAttributes().put(ClientStreamStore.SSF_RECEIVER_SUBJECT_ADD_POLICY_KEY,
                policy == null ? "" : policy);
        realm.admin().clients().get(client.getId()).update(client);
    }

    protected void bestEffortLogoutTestUser() {
        try {
            realm.admin().users().searchByUsername(TEST_USER, true)
                    .forEach(u -> realm.admin().users().get(u.getId()).logout());
        } catch (Exception ignored) {
        }
    }

    protected SimpleHttpResponse adminSubjectRequest(String clientId, String action,
                                                     String type, String value) throws IOException {
        String url = keycloakUrls.getAdmin() + "/realms/" + realm.getName()
                + "/ssf/clients/" + clientId + "/" + action;
        return http.doPost(url)
                .auth(adminClient.tokenManager().getAccessTokenString())
                .json(Map.of("type", type, "value", value))
                .asResponse();
    }

    protected String obtainReceiverToken() throws IOException {
        String tokenUrl = realm.getBaseUrl() + "/protocol/openid-connect/token";
        try (SimpleHttpResponse response = http.doPost(tokenUrl)
                .authBasic(RECEIVER, RECEIVER_SECRET)
                .param("grant_type", "client_credentials")
                .param("scope", SsfScopes.SCOPE_SSF_MANAGE + " " + SsfScopes.SCOPE_SSF_READ)
                .asResponse()) {
            Assertions.assertEquals(200, response.getStatus());
            return response.asJson().get("access_token").asText();
        }
    }

    protected StreamConfig createPushStream(String token) throws IOException {
        StreamDeliveryConfig delivery = new StreamDeliveryConfig();
        delivery.setMethod(Ssf.DELIVERY_METHOD_PUSH_URI);
        delivery.setEndpointUrl(MOCK_PUSH_ENDPOINT);
        delivery.setAuthorizationHeader(PUSH_AUTH_HEADER);

        StreamConfig streamConfig = new StreamConfig();
        streamConfig.setDelivery(delivery);
        streamConfig.setEventsRequested(Set.of(CaepSessionRevoked.TYPE));
        streamConfig.setDescription("Subject management integration test");

        try (SimpleHttpResponse response = http.doPost(SsfTransmitterUrls.getStreamsEndpointUrl(realm.getBaseUrl()))
                .json(streamConfig)
                .auth(token)
                .acceptJson()
                .asResponse()) {
            Assertions.assertEquals(201, response.getStatus());
            return response.asJson(StreamConfig.class);
        }
    }

    protected void triggerUserLogout() {
        AccessTokenResponse tokenResponse = oauthClient.passwordGrantRequest(TEST_USER, TEST_PASSWORD).send();
        Assertions.assertNotNull(tokenResponse.getAccessToken());
        oauthClient.doLogout(tokenResponse.getRefreshToken());
    }

    protected ClientRepresentation findClientByClientId(String clientId) {
        List<ClientRepresentation> clients = realm.admin().clients().findByClientId(clientId);
        Assertions.assertFalse(clients.isEmpty(),
                () -> "expected client '" + clientId + "' to exist");
        return clients.get(0);
    }

    protected void assignOptionalClientScopes(String clientId, String... scopeNames) {
        ClientRepresentation client = findClientByClientId(clientId);
        ClientResource clientResource = realm.admin().clients().get(client.getId());
        Set<String> alreadyAssigned = clientResource.getOptionalClientScopes().stream()
                .map(ClientScopeRepresentation::getName)
                .collect(Collectors.toSet());
        List<ClientScopeRepresentation> allScopes = realm.admin().clientScopes().findAll();
        for (String scopeName : scopeNames) {
            if (alreadyAssigned.contains(scopeName)) continue;
            ClientScopeRepresentation scope = allScopes.stream()
                    .filter(s -> scopeName.equals(s.getName()))
                    .findFirst().orElse(null);
            Assertions.assertNotNull(scope);
            clientResource.addOptionalClientScope(scope.getId());
        }
    }

    protected void bestEffortDeleteStream(String clientId) {
        ClientRepresentation client = findClientByClientId(clientId);
        if (client == null) return;
        String url = keycloakUrls.getAdmin() + "/realms/" + realm.getName()
                + "/ssf/clients/" + client.getClientId() + "/stream";
        try (SimpleHttpResponse ignored = http.doDelete(url)
                .auth(adminClient.tokenManager().getAccessTokenString())
                .asResponse()) {
        } catch (IOException ignored) {
        }
    }

    protected void bestEffortClearNotifyAttribute() {
        try {
                adminSubjectRequest(RECEIVER, "subjects/remove", "user-email", TEST_EMAIL).close();
        } catch (Exception ignored) {
        }
    }

    protected void bestEffortDeleteAllOrganizations() {
        try {
            realm.admin().organizations().getAll().forEach(o ->
                    realm.admin().organizations().get(o.getId()).delete().close());
        } catch (Exception ignored) {
        }
    }

    /**
     * Creates an organization with {@code ssf.notify.<RECEIVER>=true|false}
     * set and returns its alias. The realm enables organizations in
     * {@link SubjectMgmtRealm}; the feature is enabled at server level
     * in {@link SubjectMgmtServerConfig}.
     */
    protected String createOrgWithReceiverAttribute(boolean notify) {
        String orgAlias = "subj-mgmt-org-" + System.nanoTime();
        OrganizationRepresentation rep = new OrganizationRepresentation();
        rep.setName(orgAlias);
        rep.setAlias(orgAlias);
        rep.addDomain(new OrganizationDomainRepresentation(orgAlias + ".local.test"));
        rep.singleAttribute("ssf.notify." + RECEIVER, Boolean.toString(notify));
        try (jakarta.ws.rs.core.Response response = realm.admin().organizations().create(rep)) {
            Assertions.assertEquals(201, response.getStatus(),
                    "test organization creation should succeed");
        }
        return orgAlias;
    }

    protected void addUserToOrg(String orgAlias, String userEmail) {
        String orgId = realm.admin().organizations().getAll().stream()
                .filter(o -> orgAlias.equals(o.getAlias()))
                .map(OrganizationRepresentation::getId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("expected org with alias '" + orgAlias + "' to exist"));
        String userId = realm.admin().users().searchByEmail(userEmail, true).stream()
                .findFirst()
                .map(u -> u.getId())
                .orElseThrow(() -> new AssertionError("expected user '" + userEmail + "' to exist"));
        realm.admin().organizations().get(orgId).members().addMember(userId).close();
    }

    // ---- config ----

    public static class SubjectMgmtServerConfig extends DefaultKeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            KeycloakServerConfigBuilder configured = super.configure(config);
            // ORGANIZATION is required for the org-inheritance subject
            // inspection tests; SSF for the rest.
            config.features(Profile.Feature.SSF, Profile.Feature.ORGANIZATION);
            config.log().categoryLevel("org.keycloak.ssf", "DEBUG");
            config.spiOption("ssf-transmitter", "default",
                    SsfTransmitterConfig.CONFIG_MIN_VERIFICATION_INTERVAL_SECONDS, "0");
            config.spiOption("ssf-transmitter", "default",
                    DefaultSsfTransmitterProviderFactory.CONFIG_OUTBOX_DRAINER_INTERVAL, "500ms");
            // Test pushes to a local mock server on a loopback URL (http://127.0.0.1:NNNN/...).
            // Relax the http-scheme + private-host gate so the mock URL is accepted; the
            // per-client ssf.validPushUrls allow-list configured on each receiver below
            // is still the SSRF defence.
            config.spiOption("ssf-transmitter", "default",
                    SsfTransmitterConfig.CONFIG_ALLOW_INSECURE_PUSH_TARGETS, "true");
            return configured;
        }
    }

    public static class SubjectMgmtRealm implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("ssf-subject-mgmt");
            realm.attribute(Ssf.SSF_TRANSMITTER_ENABLED_KEY, "true");
            realm.organizationsEnabled(true);

            realm.eventsEnabled(true);
            realm.adminEventsEnabled(true);
            realm.eventsListeners("jboss-logging", "ssf-events");

            realm.users(
                    UserBuilder.create(TEST_USER)
                    .email(TEST_EMAIL)
                    .firstName("Subject")
                    .lastName("Tester")
                    .enabled(true)
                    .password(TEST_PASSWORD)
                    .clientRoles(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, AccountRoles.MANAGE_ACCOUNT)
                    .build()
            );

            realm.clients(
                    ClientBuilder.create(RECEIVER)
                    .secret(RECEIVER_SECRET)
                    .serviceAccountsEnabled(true)
                    // Lets receiver-add tests give the test user a session
                    // with this receiver via the password grant.
                    .directAccessGrantsEnabled(true)
                    .publicClient(false)
                    .attribute(ClientStreamStore.SSF_ENABLED_KEY, "true")
                    .attribute(ClientStreamStore.SSF_VALID_PUSH_URLS_KEY, "http://127.0.0.1:8500/*")
                    .attribute(ClientStreamStore.SSF_DEFAULT_SUBJECTS_KEY, "NONE")
                    .build()
            );

            return realm;
        }
    }
}
