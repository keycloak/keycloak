package org.keycloak.protocol.oidc;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.common.profile.CommaSeparatedListProfileConfigResolver;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.rar.AuthorizationRequestContext;
import org.keycloak.representations.AccessToken;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

public class TokenManagerTest {

    private static ResteasyKeycloakSessionFactory sessionFactory;
    private static KeycloakSession session;

    @BeforeAll
    public static void beforeAll() {
        Profile.configure();
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());
        sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        session = new ResteasyKeycloakSession(sessionFactory);
    }

    @AfterAll
    public static void afterAll() {
        if (session != null) {
            session.close();
        }
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    @AfterEach
    public void resetProfile() {
        Profile.reset();
    }

    @Test
    public void shouldUseProvidedAuthorizationRequestContextWhenParameterizedScopesEnabled() {
        Profile.configure(new CommaSeparatedListProfileConfigResolver(Profile.Feature.PARAMETERIZED_SCOPES.getVersionedKey(), ""));

        AuthorizationRequestContext authorizationRequestContext = new AuthorizationRequestContext(List.of());

        // If the provided authorizationRequestContext is honored, validation fails because it contains no scopes.
        // Before the fix, this overload ignored the provided context and attempted to rebuild one from session/client.
        boolean valid = TokenManager.isValidScope(session, "foo", authorizationRequestContext, null);

        assertFalse(valid);
    }

    @Test
    public void shouldResolveServiceAccountFromStatelessTokenWithUsernameSubject() {
        UserModel serviceAccount = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "client-uuid"));
        assertSame(serviceAccount, lookupStateless(serviceAccount, "fachlogik"));
    }

    @Test
    public void shouldNotResolveServiceAccountFromStatelessTokenWhenClientDisabled() {
        UserModel serviceAccount = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "client-uuid"));
        assertNull(lookupStateless(serviceAccount, "fachlogik", false));
    }

    @Test
    public void shouldNotResolveServiceAccountFromStatelessTokenWhenSubjectMismatches() {
        UserModel serviceAccount = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "client-uuid"));
        assertNull(lookupStateless(serviceAccount, "fachlogik", true, "someone-else", "client-uuid", null));
    }

    @Test
    public void shouldNotResolveNormalUserWithoutServiceAccountLink() {
        UserModel normalUser = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik"));
        assertNull(lookupStateless(normalUser, "fachlogik"));
    }

    @Test
    public void shouldNotResolveServiceAccountLinkedToAnotherClient() {
        UserModel serviceAccount = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "other-client-uuid"));
        assertNull(lookupStateless(serviceAccount, "fachlogik"));
    }

    @Test
    public void shouldNotResolveReplacementServiceAccountCreatedAfterTokenIssued() {
        // Client deleted and recreated with the same clientId: the replacement service
        // account reuses the username but was created after the token was issued.
        UserModel replacement = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "client-uuid",
                "getCreatedTimestamp", (TOKEN_IAT + 60) * 1000L));
        assertNull(lookupStateless(replacement, "fachlogik"));
    }

    @Test
    public void shouldNotResolveWhenClientRecreatedAfterTokenIssued() {
        UserModel serviceAccount = stub(UserModel.class, Map.of(
                "getUsername", "service-account-fachlogik",
                "getServiceAccountClientLink", "client-uuid",
                "getCreatedTimestamp", (TOKEN_IAT - 3600) * 1000L));
        assertNull(lookupStateless(serviceAccount, "fachlogik", true,
                "service-account-fachlogik", "client-uuid", (TOKEN_IAT + 60) * 1000L));
    }

    private static final long TOKEN_IAT = 1_700_000_000L;

    private static UserModel lookupStateless(UserModel serviceAccount, String issuedFor) {
        return lookupStateless(serviceAccount, issuedFor, true);
    }

    private static UserModel lookupStateless(UserModel serviceAccount, String issuedFor, boolean clientEnabled) {
        return lookupStateless(serviceAccount, issuedFor, clientEnabled,
                "service-account-fachlogik", "client-uuid", null);
    }

    private static UserModel lookupStateless(UserModel serviceAccount, String issuedFor, boolean clientEnabled,
                                             String subject, String clientUuid, Long clientCreatedTimestamp) {
        Map<String, Object> clientValues = new java.util.HashMap<>(Map.of(
                "getId", clientUuid,
                "isEnabled", clientEnabled));
        if (clientCreatedTimestamp != null) {
            clientValues.put("getCreatedTimestamp", clientCreatedTimestamp);
        }
        ClientModel client = stub(ClientModel.class, clientValues);
        RealmModel realm = stub(RealmModel.class, Map.of("getClientByClientId", client));
        UserProvider users = stub(UserProvider.class, Map.of("getUserByUsername", serviceAccount));
        KeycloakSession session = stub(KeycloakSession.class, Map.of("users", users));

        AccessToken token = new AccessToken();
        token.subject(subject);
        token.setPreferredUsername("service-account-fachlogik");
        token.issuedFor(issuedFor);
        token.iat(TOKEN_IAT);

        return TokenManager.lookupUserFromStatelessToken(session, realm, token);
    }

    private static <T> T stub(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> values.get(method.getName())));
    }
}
