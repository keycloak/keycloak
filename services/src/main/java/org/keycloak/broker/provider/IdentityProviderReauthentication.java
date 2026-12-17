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
package org.keycloak.broker.provider;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.authentication.AuthenticatorUtil;
import org.keycloak.common.util.Time;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.sessions.AuthenticationSessionModel;

/**
 * Forwards a required re-authentication to the identity provider the user logs in with, and checks that the identity
 * provider re-authenticated the user.
 */
public final class IdentityProviderReauthentication {

    private static final String REQUESTED_AT_PREFIX = "BROKER_REAUTHENTICATION_REQUESTED_AT.";

    // same tolerance as the default not-before check of JsonWebToken.isActive()
    private static final int MINIMUM_CLOCK_SKEW = 10;

    private IdentityProviderReauthentication() {
    }

    /**
     * Checks if the user must re-authenticate at the identity provider the user is sent to. This is the case when the
     * authentication flow decided that the user must re-authenticate, for example because of an expired
     * {@code max_age} or an application-initiated action, unless the user is sent to the identity provider to link it
     * to the account. It is also the case when the client requested it, for example with {@code prompt=login} or SAML
     * {@code ForceAuthn}. {@link LoginProtocol#requireReauthentication} is called with a {@code null} user session for
     * that, so only the request of the client is checked.
     *
     * @param session the session
     * @param authSession the authentication session of the login
     * @return {@code true} if the user must re-authenticate at the identity provider
     */
    public static boolean isRequired(KeycloakSession session, AuthenticationSessionModel authSession) {
        if (AuthenticatorUtil.isForcedReauthentication(authSession)
                && authSession.getAuthNote(IdentityBrokerService.LINKING_IDENTITY_PROVIDER) == null) {
            return true;
        }

        if (authSession.getProtocol() == null) {
            return false;
        }

        LoginProtocol protocol = session.getProvider(LoginProtocol.class, authSession.getProtocol());
        return protocol != null && protocol.requireReauthentication(null, authSession);
    }

    /**
     * Records whether re-authentication was requested from the identity provider, and when.
     *
     * @param authSession the authentication session of the login
     * @param alias the alias of the identity provider
     * @param requested {@code true} if re-authentication was requested
     */
    public static void setRequested(AuthenticationSessionModel authSession, String alias, boolean requested) {
        if (requested) {
            authSession.setAuthNote(REQUESTED_AT_PREFIX + alias, String.valueOf(Time.currentTimeSeconds()));
        } else {
            authSession.removeAuthNote(REQUESTED_AT_PREFIX + alias);
        }
    }

    /**
     * @param authSession the authentication session of the login
     * @param alias the alias of the identity provider
     * @return the time re-authentication was requested from the identity provider, in seconds, or {@code null} if it
     *         was not requested
     */
    public static Long getRequestedAt(AuthenticationSessionModel authSession, String alias) {
        String requestedAt = authSession.getAuthNote(REQUESTED_AT_PREFIX + alias);
        return requestedAt == null ? null : Long.valueOf(requestedAt);
    }

    /**
     * Checks if the identity provider re-authenticated the user when re-authentication is required. This is not the
     * case if re-authentication was not requested from the identity provider, for example because the login was
     * restarted after the user was sent to it, or if the identity provider authenticated the user before the request.
     * The larger of the allowed clock skew and 10 seconds is tolerated. A missing time of authentication is accepted.
     *
     * @param authSession the authentication session of the login
     * @param alias the alias of the identity provider
     * @param authTime the time of the authentication reported by the identity provider, in seconds, or {@code null}
     * @param allowedClockSkew the allowed clock skew configured for the identity provider, in seconds
     * @return {@code true} if the identity provider re-authenticated the user
     */
    public static boolean isReauthenticated(AuthenticationSessionModel authSession, String alias, Long authTime, int allowedClockSkew) {
        Long requestedAt = getRequestedAt(authSession, alias);

        if (requestedAt == null) {
            return false;
        }

        return authTime == null || !isAuthenticatedBefore(authTime, requestedAt, allowedClockSkew);
    }

    /**
     * Reports that the identity provider did not re-authenticate the user. The user returns to the login page with an
     * error message, or to the application when the identity provider is being linked to the account or the login is
     * passive.
     *
     * @param callback the callback of the identity provider
     * @param config the configuration of the identity provider
     * @param event the event builder of the request
     * @param authSession the authentication session of the login
     * @param reason the reason recorded in the event
     * @return the response
     */
    public static Response notReauthenticated(UserAuthenticationIdentityProvider.AuthenticationCallback callback, IdentityProviderModel config,
            EventBuilder event, AuthenticationSessionModel authSession, String reason) {
        event.event(EventType.IDENTITY_PROVIDER_LOGIN)
                .detail(Details.IDENTITY_PROVIDER, config.getAlias())
                .detail(Details.REASON, reason)
                .error(Errors.IDENTITY_PROVIDER_LOGIN_FAILURE);

        // a passive login returns login_required to the client instead of showing the login page
        String message = "true".equals(authSession.getAuthNote(AuthenticationProcessor.FORWARDED_PASSIVE_LOGIN))
                ? OAuthErrorException.LOGIN_REQUIRED
                : Messages.IDENTITY_PROVIDER_NOT_REAUTHENTICATED;

        return callback.error(config, Errors.IDENTITY_PROVIDER_LOGIN_FAILURE, message);
    }

    /**
     * @param allowedClockSkew the allowed clock skew configured for the identity provider, in seconds
     * @return the clock difference tolerated when comparing a time of authentication, in seconds
     */
    public static int getTolerance(int allowedClockSkew) {
        return Math.max(allowedClockSkew, MINIMUM_CLOCK_SKEW);
    }

    static boolean isAuthenticatedBefore(long authTime, long requestedAt, int allowedClockSkew) {
        return authTime + getTolerance(allowedClockSkew) < requestedAt;
    }
}
