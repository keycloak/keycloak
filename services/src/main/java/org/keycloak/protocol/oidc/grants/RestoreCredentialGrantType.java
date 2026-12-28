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
package org.keycloak.protocol.oidc.grants;

import java.util.Set;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.authenticators.util.AuthenticatorUtils;
import org.keycloak.credential.CredentialProvider;
import org.keycloak.credential.RestoreCredentialProvider;
import org.keycloak.credential.RestoreCredentialProviderFactory;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.TokenManager;
import org.keycloak.services.CorsErrorResponseException;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.managers.BruteForceProtector;
import org.keycloak.services.managers.UserSessionManager;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;

import com.webauthn4j.util.exception.WebAuthnException;
import org.jboss.logging.Logger;

/**
 * Signs a user in on a new Android device with the restore key that Android transferred from the previous device.
 * <p>
 * The client first requests a challenge from the restore credential endpoint, lets the Android Credential Manager
 * sign it with the restore key and sends the response in the {@code restore_credential} parameter.
 */
public class RestoreCredentialGrantType extends OAuth2GrantTypeBase {

    private static final Logger logger = Logger.getLogger(RestoreCredentialGrantType.class);

    @Override
    public Response process(Context context) {
        setContext(context);
        event.detail(Details.CREDENTIAL_TYPE, RestoreCredentialProvider.TYPE);

        if (clientConfig.getRestoreCredentialAllowedOrigins().isEmpty()) {
            throw error(Errors.NOT_ALLOWED, OAuthErrorException.UNAUTHORIZED_CLIENT, "Client not allowed to use restore credentials");
        }
        String response = formParams.getFirst(OAuth2Constants.RESTORE_CREDENTIAL);
        if (response == null) {
            throw error(Errors.INVALID_REQUEST, OAuthErrorException.INVALID_REQUEST, "Missing parameter: " + OAuth2Constants.RESTORE_CREDENTIAL);
        }

        RestoreCredentialProvider provider = (RestoreCredentialProvider) session.getProvider(CredentialProvider.class, RestoreCredentialProviderFactory.PROVIDER_ID);
        RestoreCredentialProvider.Authentication authentication;
        try {
            authentication = provider.authenticate(client, response);
        } catch (WebAuthnException e) {
            logger.debug("Restore credential verification failed", e);
            // Same response whether the user, the restore key or the signature is the problem
            throw error(Errors.INVALID_USER_CREDENTIALS, OAuthErrorException.INVALID_GRANT, "Invalid restore credential");
        }

        UserModel user = authentication.user();
        event.user(user);
        event.detail(Details.USERNAME, user.getUsername());
        event.detail(Details.CREDENTIAL_ID, authentication.credential().getId());

        if (!user.isEnabled()) {
            throw error(Errors.USER_DISABLED, OAuthErrorException.INVALID_GRANT, "Account disabled");
        }
        String bruteForceError = AuthenticatorUtils.getDisabledByBruteForceEventError(session.getProvider(BruteForceProtector.class), session, realm, user);
        if (bruteForceError != null) {
            throw error(bruteForceError, OAuthErrorException.INVALID_GRANT, "Account disabled");
        }

        String scopeParam = getRequestedScopes();
        if (!TokenManager.verifyConsentStillAvailable(session, user, client, null, scopeParam)) {
            throw error(Errors.CONSENT_DENIED, OAuthErrorException.INVALID_SCOPE, "Missing consents for the client " + client.getClientId());
        }

        AuthenticationSessionModel authSession = new AuthenticationSessionManager(session).createAuthenticationSession(realm, false)
                .createAuthenticationSession(client);
        authSession.setAuthenticatedUser(user);
        authSession.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        authSession.setAction(AuthenticatedClientSessionModel.Action.AUTHENTICATE.name());
        authSession.setClientNote(OIDCLoginProtocol.ISSUER, Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName()));
        authSession.setClientNote(OIDCLoginProtocol.SCOPE_PARAM, scopeParam);

        // Same as for the password grant: actions set on the user and actions that are triggered now
        AuthenticationManager.evaluateRequiredActionTriggers(session, authSession, request, event, realm, user);
        if (user.getRequiredActionsStream().findAny().isPresent() || !authSession.getRequiredActions().isEmpty()) {
            // Auth session removal must persist even when the error response rolls back the main tx.
            KeycloakModelUtils.enlistAfterRollback(session, ctx -> {
                RootAuthenticationSessionModel root = ctx.findRootAuthSession(authSession);
                if (root != null) {
                    ctx.session().authenticationSessions().removeRootAuthenticationSession(ctx.realm(), root);
                }
            });
            throw error(Errors.RESOLVE_REQUIRED_ACTIONS, OAuthErrorException.INVALID_GRANT, "Account is not fully set up");
        }
        AuthenticationManager.setClientScopesInSession(session, authSession);

        UserSessionModel userSession = new UserSessionManager(session).createUserSession(authSession.getParentSession().getId(), realm, user, user.getUsername(),
                clientConnection.getRemoteHost(), RestoreCredentialProvider.TYPE, false, null, null, UserSessionModel.SessionPersistenceState.PERSISTENT);
        updateUserSessionFromClientAuth(userSession);
        event.session(userSession);

        ClientSessionContext clientSessionCtx = TokenManager.attachAuthenticationSession(session, userSession, authSession);
        return createTokenResponse(user, userSession, clientSessionCtx, scopeParam, true, null);
    }

    private CorsErrorResponseException error(String eventError, String error, String description) {
        event.detail(Details.REASON, description);
        event.error(eventError);
        return new CorsErrorResponseException(cors, error, description, Response.Status.BAD_REQUEST);
    }

    @Override
    public EventType getEventType() {
        return EventType.LOGIN;
    }

    @Override
    public Set<String> getTokenParameterNames() {
        return Set.of(OAuth2Constants.RESTORE_CREDENTIAL);
    }
}
