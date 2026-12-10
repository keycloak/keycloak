package org.keycloak.tests.broker.oidc;

import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.AuthenticationFlowException;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.IdentityBrokerException;
import org.keycloak.common.Profile;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.light.LightweightUserAdapter;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.services.ErrorPageException;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import org.junit.jupiter.api.Assertions;

import static org.keycloak.broker.oidc.OIDCIdentityProvider.BROKER_NONCE_PARAM;
import static org.keycloak.models.Constants.SESSION_NOTE_LIGHTWEIGHT_USER;

@KeycloakIntegrationTest(config = TransientBrokerSessionBindingTest.ServerConfig.class)
public class TransientBrokerSessionBindingTest {

    @InjectRealm(config = BrokerRealm.class)
    ManagedRealm managedRealm;

    @TestOnServer
    public void onlyTheOriginalOwnerCanReuseTheSession(KeycloakSession session) {
        RealmModel realm = managedRealm(session);
        RootAuthenticationSessionModel root = new AuthenticationSessionManager(session).createAuthenticationSession(realm, true);
        AuthenticationSessionModel first = brokerTab(session, root, "first");
        AuthenticationSessionModel sameOwner = brokerTab(session, root, "first");
        AuthenticationSessionModel otherOwner = brokerTab(session, root, "second");
        first.getAuthenticatedUser().setCreatedTimestamp(1000L);
        sameOwner.getAuthenticatedUser().setCreatedTimestamp(3000L);
        attach(session, first);
        UserSessionModel existing = session.getContext().getUserSession();
        Assertions.assertEquals(root.getId(), existing.getId());
        Assertions.assertEquals("first", LightweightUserAdapter.getBrokerOwner(existing.getUser()));

        attach(session, sameOwner);
        Assertions.assertEquals(existing.getId(), session.getContext().getUserSession().getId());
        String snapshot = existing.getNote(SESSION_NOTE_LIGHTWEIGHT_USER);
        Assertions.assertEquals(1000L, LightweightUserAdapter.fromString(session, realm, snapshot).getCreatedTimestamp());
        ErrorPageException error = Assertions.assertThrows(ErrorPageException.class, () -> attach(session, otherOwner));

        Assertions.assertEquals(Messages.DIFFERENT_USER_AUTHENTICATED, error.getMessage());
        Assertions.assertEquals(snapshot, existing.getNote(SESSION_NOTE_LIGHTWEIGHT_USER));
        Assertions.assertEquals("first", LightweightUserAdapter.getBrokerOwner(existing.getUser()));
    }

    @TestOnServer
    public void clearingTheTabDetachesItsLightweightUser(KeycloakSession session) {
        RealmModel realm = managedRealm(session);
        RootAuthenticationSessionModel root = new AuthenticationSessionManager(session).createAuthenticationSession(realm, true);
        AuthenticationSessionModel tab = brokerTab(session, root, "first");
        UserModel previous = tab.getAuthenticatedUser();

        tab.setAuthenticatedUser(null);
        previous.setUsername("updated");

        Assertions.assertNull(tab.getAuthenticatedUser());
        Assertions.assertNull(tab.getUserSessionNotes().get(SESSION_NOTE_LIGHTWEIGHT_USER));
    }

    @TestOnServer
    public void aBrowserRootCanCreateOnlyOneSession(KeycloakSession session) {
        RealmModel realm = managedRealm(session);
        AuthenticationSessionManager manager = new AuthenticationSessionManager(session);
        RootAuthenticationSessionModel root = manager.createAuthenticationSession(realm, true);
        AuthenticationSessionModel tab = brokerTab(session, root, "first");
        tab.setAction(AuthenticationSessionModel.Action.REQUIRED_ACTIONS.name());
        Assertions.assertTrue(manager.claimUserSessionCreation(root));

        ErrorPageException error = Assertions.assertThrows(ErrorPageException.class, () -> attach(session, tab));

        Assertions.assertEquals(Messages.STALE_CODE, error.getMessage());
        Assertions.assertEquals(400, error.getResponse().getStatus());
        Assertions.assertNull(session.sessions().getUserSession(realm, root.getId()));
    }

    @TestOnServer
    public void brokerMappersCannotReplaceInternalSessionNotes(KeycloakSession session) {
        managedRealm(session);
        IdentityProviderModel provider = session.identityProviders().getByAlias("provider");
        BrokeredIdentityContext identity = new BrokeredIdentityContext("subject", provider);
        identity.setTransientUserOwner("issuer", identity.getId());
        String owner = identity.getTransientUserOwner();
        identity.setId("mapped-name");

        Assertions.assertEquals(owner, identity.getTransientUserOwner());
        Assertions.assertThrows(IdentityBrokerException.class, () -> identity.setSessionNote(SESSION_NOTE_LIGHTWEIGHT_USER, "value"));
        Assertions.assertThrows(IdentityBrokerException.class, () -> identity.setTransientUserOwner(null, "subject"));
    }

    @TestOnServer
    public void changingTheIdentitySourceChangesTheFallbackOwner(KeycloakSession session) {
        RealmModel realm = managedRealm(session);
        RootAuthenticationSessionModel root = new AuthenticationSessionManager(session).createAuthenticationSession(realm, true);
        IdentityProviderModel provider = new IdentityProviderModel(session.identityProviders().getByAlias("provider"));

        String first = fallbackOwner(session, root, provider);
        provider.getConfig().put("apiUrl", "https://different.example");
        String second = fallbackOwner(session, root, provider);

        Assertions.assertNotEquals(first, second);
    }

    @TestOnServer
    public void anAuthenticatorCanOnlyReassignTheSameBrokerUser(KeycloakSession session) {
        RealmModel realm = managedRealm(session);
        RootAuthenticationSessionModel root = new AuthenticationSessionManager(session).createAuthenticationSession(realm, true);
        AuthenticationSessionModel tab = brokerTab(session, root, "first");
        AuthenticationSessionModel sameOwner = brokerTab(session, root, "first");
        AuthenticationSessionModel otherOwner = brokerTab(session, root, "second");
        AuthenticationProcessor processor = new AuthenticationProcessor().setAuthenticationSession(tab);
        processor.setAutheticatedUser(sameOwner.getAuthenticatedUser());

        AuthenticationFlowException error = Assertions.assertThrows(AuthenticationFlowException.class,
                () -> processor.setAutheticatedUser(otherOwner.getAuthenticatedUser()));

        Assertions.assertEquals(AuthenticationFlowError.USER_CONFLICT, error.getError());
        Assertions.assertEquals("first", LightweightUserAdapter.getBrokerOwner(tab.getAuthenticatedUser()));
    }

    private static RealmModel managedRealm(KeycloakSession session) {
        RealmModel realm = session.realms().getRealmByName("default");
        session.getContext().setRealm(realm);
        session.getContext().setClient(realm.getClientByClientId("account"));
        return realm;
    }

    private static AuthenticationSessionModel brokerTab(KeycloakSession session, RootAuthenticationSessionModel root, String owner) {
        AuthenticationSessionModel tab = root.createAuthenticationSession(session.getContext().getClient());
        tab.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        tab.setAction(AuthenticationSessionModel.Action.AUTHENTICATE.name());
        LightweightUserAdapter user = new LightweightUserAdapter(session, root.getRealm(), root.getId(), owner);
        user.setUsername(owner);
        user.setEnabled(true);
        tab.setAuthenticatedUser(user);
        return tab;
    }

    private static String fallbackOwner(KeycloakSession session, RootAuthenticationSessionModel root, IdentityProviderModel provider) {
        AuthenticationSessionModel tab = root.createAuthenticationSession(session.getContext().getClient());
        tab.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        tab.setClientNote(BROKER_NONCE_PARAM, "nonce");
        session.getContext().setAuthenticationSession(tab);

        BrokeredIdentityContext identity = new BrokeredIdentityContext("subject", provider);
        identity.getContextData().put(BROKER_NONCE_PARAM, "nonce");
        identity.setAuthenticationSession(tab);
        identity.setIdp(IdentityBrokerService.getIdentityProvider(session, provider.getAlias()));

        IdentityBrokerService broker = new IdentityBrokerService(session);
        broker.init();
        try (var response = broker.authenticated(identity)) {
            Assertions.assertEquals(302, response.getStatus());
        }
        String owner = identity.getTransientUserOwner();
        Assertions.assertNotNull(owner);
        return owner;
    }

    private static void attach(KeycloakSession session, AuthenticationSessionModel authSession) {
        RealmModel realm = authSession.getRealm();
        AuthenticationProcessor.attachSession(authSession, null, session, realm, session.getContext().getConnection(),
                new EventBuilder(realm, session).event(EventType.LOGIN));
    }

    public static class BrokerRealm implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder builder) {
            return builder.identityProviders(IdentityProviderBuilder.create().alias("provider").providerId("keycloak-oidc").enabled(true)
                    .attribute(IdentityProviderModel.DO_NOT_STORE_USERS, "true"));
        }
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder builder) {
            return builder.features(Profile.Feature.TRANSIENT_USERS);
        }
    }
}
