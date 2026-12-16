package org.keycloak.tests.broker.oidc;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.broker.provider.IdpLinkAction;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.common.util.UriUtils;
import org.keycloak.cookie.CookieType;
import org.keycloak.dom.saml.v2.protocol.AuthnRequestType;
import org.keycloak.events.Details;
import org.keycloak.events.EventType;
import org.keycloak.models.Constants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.saml.SamlConfigAttributes;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.saml.processing.api.saml.v2.request.SAML2Request;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectHttpServer;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.IdpConfirmLinkPage;
import org.keycloak.testframework.ui.page.LoginPasswordResetPage;
import org.keycloak.testframework.ui.page.LoginUpdateProfilePage;
import org.keycloak.tests.broker.AbstractKcOidcBrokerTest;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.broker.oidc.TestKeycloakOidcIdentityProviderFactory;
import org.keycloak.tests.saml.SamlClient;
import org.keycloak.tests.saml.SamlClientBuilder;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.oauth.LoginUrlBuilder;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.w3c.dom.Document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-authentication required by the consumer is forwarded to the identity provider as {@code prompt=login}, and an
 * {@code auth_time} older than the request is rejected.
 */
@KeycloakIntegrationTest(config = CustomProvidersServerConfig.class)
public class KcOidcBrokerForcedReauthenticationTest extends AbstractKcOidcBrokerTest {

    private static final String SECOND_IDP_ALIAS = "kc-oidc-idp-2";
    private static final String SAML_CLIENT_ID = "saml-client";
    private static final String REAUTHENTICATION_FAILED = "The identity provider did not ask you to sign in again. Please try again.";

    @InjectRealm(ref = "consumer", lifecycle = LifeCycle.METHOD,
            config = ForcedReauthenticationConsumerRealmConfig.class)
    ManagedRealm consumerRealm;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @InjectHttpServer
    HttpServer httpServer;

    @InjectRunOnServer(realmRef = "consumer")
    RunOnServerClient runOnServer;

    @InjectPage
    LoginUpdateProfilePage loginUpdateProfilePage;

    @InjectPage
    IdpConfirmLinkPage idpConfirmLinkPage;

    @InjectPage
    LoginPasswordResetPage loginPasswordResetPage;

    private final List<String> authorizationRequests = new CopyOnWriteArrayList<>();

    @Test
    public void expiredMaxAgeForcesLoginAtIdentityProvider() {
        loginThroughBroker();

        timeOffSet.set(2);
        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertIdentityProviderAsksForCredentials("login");

        loginPage.fillPassword(getUserPassword());
        loginPage.submit();
        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void clientPromptLoginOverridesConfiguredPrompt() {
        updateIdentityProvider(idp -> idp.getConfig().put("prompt", "select_account"));
        loginThroughBroker();

        oauth.loginForm().prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertIdentityProviderAsksForCredentials("login");

        loginPage.fillPassword(getUserPassword());
        loginPage.submit();
        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void promptLoginIsCombinedWithConfiguredAndClientPrompt() {
        loginThroughBroker();
        routeAuthorizationRequestsToHttpServer("");
        timeOffSet.set(2);

        updateIdentityProvider(idp -> idp.getConfig().put("prompt", "none"));
        assertEquals("login", getPromptSentForLogin(oauth.loginForm().maxAge(1)));

        updateIdentityProvider(idp -> idp.getConfig().put("prompt", "consent"));
        assertEquals("login consent", getPromptSentForLogin(oauth.loginForm().prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)));

        updateIdentityProvider(idp -> idp.getConfig().remove("prompt"));
        assertEquals("login consent", getPromptSentForLogin(oauth.loginForm().prompt("login consent")));
    }

    @Test
    public void kcActionReauthenticationForcesLoginAtIdentityProvider() {
        loginThroughBroker();

        timeOffSet.set(Constants.KC_ACTION_MAX_AGE + 10);
        oauth.loginForm().kcAction(UserModel.RequiredAction.UPDATE_PROFILE.name()).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertIdentityProviderAsksForCredentials("login");

        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        loginUpdateProfilePage.assertCurrent();
        loginUpdateProfilePage.update("Changed", "Name");
        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void samlClientForceAuthnForcesLoginAtIdentityProvider() throws Exception {
        String consumerBaseUrl = consumerRealm.getBaseUrl();
        URI samlEndpoint = URI.create(consumerBaseUrl + "/protocol/saml");
        String salesPostUrl = consumerBaseUrl.substring(0, consumerBaseUrl.indexOf("/realms/")) + "/sales-post";
        String assertionConsumerUrl = salesPostUrl + "/saml";
        try (Response response = consumerRealm.admin().clients().create(ClientBuilder.create(SAML_CLIENT_ID)
                .protocol(SamlProtocol.LOGIN_PROTOCOL)
                .redirectUris(salesPostUrl + "/*")
                .attribute(SamlConfigAttributes.SAML_CLIENT_SIGNATURE_ATTRIBUTE, SamlProtocol.ATTRIBUTE_FALSE_VALUE)
                .build())) {
            assertEquals(201, response.getStatus());
        }
        AuthnRequestType authnRequest = SamlClient.createLoginRequestDocument(SAML_CLIENT_ID, assertionConsumerUrl, samlEndpoint);
        authnRequest.setForceAuthn(true);
        Document document = SAML2Request.convert(authnRequest);
        AtomicReference<URI> providerUri = new AtomicReference<>();

        new SamlClientBuilder()
                .addStep((client, uri, response, context) -> SamlClient.Binding.POST.createSamlUnsignedRequest(samlEndpoint, null, document))
                .login().idp(getIdpAlias()).build()
                .addStep((client, uri, response, context) -> {
                    providerUri.set(uri);
                    return null;
                })
                .execute();

        assertTrue(providerUri.get().toString().startsWith(providerRealm.getBaseUrl() + "/"), providerUri.get().toString());
        assertEquals("login", getPrompt(providerUri.get().toString()));
    }

    @Test
    public void loginWithoutReauthenticationIsNotForced() {
        loginThroughBroker();
        AccountHelper.logout(consumerRealm.admin(), getUserLogin());

        String request = captureAuthorizationRequest(() -> {
            oauth.openLoginForm();
            logInWithBroker();
        });

        assertNull(getPrompt(request), request);
    }

    @Test
    public void passiveLoginIsForwardedWithPromptNone() {
        updateIdentityProvider(idp -> idp.getConfig().put("acceptsPromptNoneForwardFromClient", "true"));

        String request = captureAuthorizationRequest(() -> oauth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_NONE)
                .param("kc_idp_hint", getIdpAlias())
                .open());

        assertEquals(List.of(OIDCLoginProtocol.PROMPT_VALUE_NONE), getPrompts(request));
    }

    @Test
    public void passiveLoginIsNotForwardedWhenReauthenticationIsRequired() {
        loginThroughBroker();
        updateIdentityProvider(idp -> idp.getConfig().put("acceptsPromptNoneForwardFromClient", "true"));
        routeAuthorizationRequestsToHttpServer("");

        timeOffSet.set(2);
        oauth.loginForm()
                .maxAge(1)
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_NONE)
                .param("kc_idp_hint", getIdpAlias())
                .open();

        assertEquals(OAuthErrorException.LOGIN_REQUIRED, oauth.parseLoginResponse().getError());
        assertTrue(authorizationRequests.isEmpty(), authorizationRequests.toString());
    }

    @Test
    public void promptIsSentOnceWhenReauthenticationIsRequired() {
        updateIdentityProvider(idp -> {
            idp.getConfig().put("prompt", "select_account");
            idp.getConfig().put("forwardParameters", OIDCLoginProtocol.PROMPT_PARAM);
        });
        routeAuthorizationRequestsToHttpServer("?prompt=consent");

        oauth.loginForm().prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN).open();
        logInWithBroker();

        webDriver.waiting().until(d -> !authorizationRequests.isEmpty());
        assertEquals(List.of(OIDCLoginProtocol.PROMPT_VALUE_LOGIN), getPrompts(authorizationRequests.get(0)));
    }

    @Test
    public void forcedReauthenticationIsClearedWhenTheSessionIsRecentEnough() {
        loginThroughBroker();

        timeOffSet.set(Constants.KC_ACTION_MAX_AGE + 10);
        oauth.loginForm().kcAction(UserModel.RequiredAction.UPDATE_PROFILE.name()).open();
        loginPage.assertCurrent();
        String restartUrl = getRestartUrl();

        // the restart keeps the requirement, but the session is now recent enough for the action
        timeOffSet.set(0);
        webDriver.open(restartUrl);
        loginUpdateProfilePage.assertCurrent();

        MultivaluedHashMap<String, String> query = UriUtils.decodeQueryString(URI.create(webDriver.getCurrentUrl()).getRawQuery());
        String tabId = query.getFirst(Constants.TAB_ID);
        String clientId = query.getFirst(Constants.CLIENT_ID);
        String authSessionId = webDriver.driver().manage().getCookieNamed(CookieType.AUTH_SESSION_ID.getName()).getValue();
        String forced = runOnServer.fetchString(session -> {
            RealmModel realm = session.getContext().getRealm();
            AuthenticationSessionModel authSession = new AuthenticationSessionManager(session)
                    .getAuthenticationSessionByEncodedIdAndClient(realm, authSessionId, realm.getClientByClientId(clientId), tabId);
            return authSession.getAuthNote(AuthenticationManager.FORCED_REAUTHENTICATION);
        });
        assertNull(forced);
    }

    @Test
    public void maxAgeZeroWithoutSessionForcesLoginAtIdentityProvider() {
        String request = captureAuthorizationRequest(() -> {
            oauth.loginForm().maxAge(0).open();
            logInWithBroker();
        });

        assertEquals("login", getPrompt(request));
    }

    @Test
    public void forgotPasswordAfterRestartForcesLoginAtIdentityProvider() {
        loginThroughBroker();

        timeOffSet.set(2);
        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        // logs out the session, so the expired max_age can no longer be detected
        loginPage.clickResetLogin();

        // the password reset forks the authentication session, and the login continues in the fork
        loginPage.assertCurrent();
        loginPage.resetPassword();
        loginPasswordResetPage.assertCurrent();
        loginPasswordResetPage.changePassword(getUserLogin());
        loginPage.assertCurrent();
        logInWithBroker();

        assertIdentityProviderAsksForCredentials("login");
    }

    @Test
    public void reviewedProfileVerifiesExistingAccountWithLoginAtIdentityProvider() {
        loginThroughBroker();
        addSecondIdentityProvider();

        timeOffSet.set(2);
        oauth.loginForm().maxAge(1).param("kc_idp_hint", SECOND_IDP_ALIAS).open();
        assertIdentityProviderAsksForCredentials("login");
        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        // the account exists already and is verified with the identity provider it is linked to
        updateAccountInformation();
        idpConfirmLinkPage.assertCurrent();
        idpConfirmLinkPage.clickReviewProfile();
        updateAccountInformation();
        idpConfirmLinkPage.assertCurrent();
        idpConfirmLinkPage.clickLinkAccount();
        loginPage.clickSocial(getIdpAlias());

        assertIdentityProviderAsksForCredentials("login");
        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        assertTrue(oauth.parseLoginResponse().isSuccess());
        assertNumFederatedIdentities(getUserLogin(), 2);
    }

    @Test
    public void authTimeOlderThanReauthenticationRequestIsRejected() {
        updateIdentityProvider(TestKeycloakOidcIdentityProviderFactory::setIgnorePromptParam);
        loginThroughBroker();
        consumerRealm.admin().clearEvents();

        timeOffSet.set(30);
        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertRejected();
    }

    @Test
    public void rejectionAfterRedirectWithIdpHintIsShown() {
        updateIdentityProvider(TestKeycloakOidcIdentityProviderFactory::setIgnorePromptParam);
        loginThroughBroker();
        consumerRealm.admin().clearEvents();

        timeOffSet.set(30);
        oauth.loginForm().maxAge(1).param("kc_idp_hint", getIdpAlias()).open();

        assertRejected();
    }

    @Test
    public void missingAuthTimeIsAccepted() {
        removeProviderAuthTimeMapper();
        updateIdentityProvider(TestKeycloakOidcIdentityProviderFactory::setIgnorePromptParam);
        loginThroughBroker();

        timeOffSet.set(30);
        oauth.loginForm().maxAge(1).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertTrue(oauth.parseLoginResponse().isSuccess());
    }

    @Test
    public void linkingAfterReauthenticationDoesNotForceLogin() {
        loginThroughBroker();
        addSecondIdentityProvider();

        timeOffSet.set(Constants.KC_ACTION_MAX_AGE + 10);
        oauth.loginForm().kcAction(IdpLinkAction.PROVIDER_ID + ":" + SECOND_IDP_ALIAS).open();
        loginPage.assertCurrent();
        logInWithBroker();

        assertIdentityProviderAsksForCredentials("login");
        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        webDriver.findElement(By.id("kc-continue")).click();

        // the provider does not ask for credentials again when the second identity provider is linked
        assertTrue(oauth.parseLoginResponse().isSuccess());
        assertNumFederatedIdentities(getUserLogin(), 2);
    }

    @Test
    public void linkingDoesNotCheckAuthTime() {
        loginThroughBroker();
        addSecondIdentityProvider(config -> config.put(TestKeycloakOidcIdentityProviderFactory.IGNORE_PROMPT_PARAM, "true"));
        setConsumerPassword();

        timeOffSet.set(30);
        oauth.loginForm()
                .prompt(OIDCLoginProtocol.PROMPT_VALUE_LOGIN)
                .kcAction(IdpLinkAction.PROVIDER_ID + ":" + SECOND_IDP_ALIAS)
                .open();
        loginPage.assertCurrent();
        loginPage.fillPassword(getUserPassword());
        loginPage.submit();

        webDriver.findElement(By.id("kc-continue")).click();

        // the provider returns the auth_time of the first login, which is older than the request
        assertTrue(oauth.parseLoginResponse().isSuccess());
        assertNumFederatedIdentities(getUserLogin(), 2);
    }

    private void assertRejected() {
        loginPage.assertCurrent();
        assertTrue(webDriver.getCurrentUrl().startsWith(consumerRealm.getBaseUrl() + "/"), webDriver.getCurrentUrl());
        assertEquals(Optional.of(REAUTHENTICATION_FAILED), loginPage.getErrorMessage());

        EventRepresentation event = consumerRealm.admin().getEvents().stream()
                .filter(e -> EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name().equals(e.getType()))
                .findFirst()
                .orElse(null);
        assertNotNull(event, "An identity provider login error must be recorded");
        assertEquals("User not re-authenticated by the target OpenID Provider", event.getDetails().get(Details.REASON));
        assertEquals(getIdpAlias(), event.getDetails().get(Details.IDENTITY_PROVIDER));
    }

    private void loginThroughBroker() {
        oauth.openLoginForm();
        logInWithBroker();
        logInAsUserInIDPForFirstTime();
        updateAccountInformation();
        assertTrue(oauth.parseLoginResponse().isSuccess(), "Should be logged in");
    }

    private void assertIdentityProviderAsksForCredentials(String expectedPrompt) {
        loginPage.assertCurrent();
        String url = webDriver.getCurrentUrl();
        assertTrue(url.startsWith(providerRealm.getBaseUrl() + "/"), url);
        assertEquals(expectedPrompt, getPrompt(url));
    }

    private String getPromptSentForLogin(LoginUrlBuilder login) {
        authorizationRequests.clear();
        login.open();
        loginPage.assertCurrent();
        logInWithBroker();
        webDriver.waiting().until(d -> !authorizationRequests.isEmpty());
        return getPrompt(authorizationRequests.get(0));
    }

    private String captureAuthorizationRequest(Runnable login) {
        routeAuthorizationRequestsToHttpServer("");
        login.run();
        webDriver.waiting().until(d -> !authorizationRequests.isEmpty());
        return authorizationRequests.get(0);
    }

    private void routeAuthorizationRequestsToHttpServer(String query) {
        httpServer.createContext("/upstream", exchange -> {
            authorizationRequests.add(exchange.getRequestURI().toString());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        String upstreamUrl = "http://" + httpServer.getAddress().getHostString() + ":" + httpServer.getAddress().getPort() + "/upstream";
        updateIdentityProvider(idp -> idp.getConfig().put("authorizationUrl", upstreamUrl + query));
    }

    @AfterEach
    void removeHttpServerContext() {
        try {
            httpServer.removeContext("/upstream");
        } catch (IllegalArgumentException e) {
            // the test did not route the authorization requests
        }
    }

    private String getRestartUrl() {
        URI action = URI.create(webDriver.findElement(By.id("kc-form-login")).getAttribute("action"));
        return consumerRealm.getBaseUrl() + "/login-actions/restart?" + action.getRawQuery() + "&" + Constants.SKIP_LOGOUT + "=true";
    }

    private static List<String> getPrompts(String url) {
        return UriUtils.decodeQueryString(URI.create(url).getRawQuery()).get(OIDCLoginProtocol.PROMPT_PARAM);
    }

    private static String getPrompt(String url) {
        return UriUtils.decodeQueryString(URI.create(url).getRawQuery()).getFirst(OIDCLoginProtocol.PROMPT_PARAM);
    }

    private void updateIdentityProvider(Consumer<IdentityProviderRepresentation> change) {
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        change.accept(idp);
        idp.getConfig().put("clientSecret", CLIENT_SECRET);
        consumerRealm.admin().identityProviders().get(getIdpAlias()).update(idp);
    }

    // Same provider as the first identity provider under another alias, so the provider user can be linked once more.
    private void addSecondIdentityProvider() {
        addSecondIdentityProvider(config -> {});
    }

    private void addSecondIdentityProvider(Consumer<Map<String, String>> change) {
        IdentityProviderRepresentation first = consumerRealm.admin().identityProviders().get(getIdpAlias()).toRepresentation();
        Map<String, String> config = new HashMap<>(first.getConfig());
        config.put("clientSecret", CLIENT_SECRET);
        change.accept(config);

        IdentityProviderRepresentation second = new IdentityProviderRepresentation();
        second.setAlias(SECOND_IDP_ALIAS);
        second.setProviderId(first.getProviderId());
        second.setEnabled(true);
        second.setConfig(config);
        try (Response response = consumerRealm.admin().identityProviders().create(second)) {
            assertEquals(201, response.getStatus());
        }

        ClientRepresentation client = providerRealm.admin().clients().findByClientId(CLIENT_ID).get(0);
        List<String> redirectUris = new ArrayList<>(client.getRedirectUris());
        redirectUris.add(consumerRealm.getBaseUrl() + "/broker/" + SECOND_IDP_ALIAS + "/endpoint/*");
        client.setRedirectUris(redirectUris);
        providerRealm.admin().clients().get(client.getId()).update(client);
    }

    private void setConsumerPassword() {
        CredentialRepresentation credential = new CredentialRepresentation();
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue(getUserPassword());
        credential.setTemporary(false);
        String userId = consumerRealm.admin().users().search(getUserLogin(), true).get(0).getId();
        consumerRealm.admin().users().get(userId).resetPassword(credential);
    }

    private void removeProviderAuthTimeMapper() {
        ClientScopeRepresentation basic = providerRealm.admin().clientScopes().findAll().stream()
                .filter(scope -> "basic".equals(scope.getName()))
                .findFirst()
                .orElseThrow();
        ProtocolMapperRepresentation mapper = basic.getProtocolMappers().stream()
                .filter(m -> IDToken.AUTH_TIME.equals(m.getName()))
                .findFirst()
                .orElseThrow();
        providerRealm.admin().clientScopes().get(basic.getId()).getProtocolMappers().delete(mapper.getId());
    }

    static class ForcedReauthenticationConsumerRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            // the shared configuration sends prompt=login on every login, which would hide what is tested here
            return configureConsumerRealm(realm,
                    createOidcIdentityProvider()
                            .providerId(TestKeycloakOidcIdentityProviderFactory.ID)
                            .attribute("prompt", null))
                    .eventsEnabled(true)
                    .enabledEventTypes(EventType.IDENTITY_PROVIDER_LOGIN.name(), EventType.IDENTITY_PROVIDER_LOGIN_ERROR.name());
        }
    }
}
