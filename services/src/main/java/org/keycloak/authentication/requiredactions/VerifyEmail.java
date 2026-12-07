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

package org.keycloak.authentication.requiredactions;

import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriBuilderException;
import jakarta.ws.rs.core.UriInfo;

import org.keycloak.Config;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.authentication.InitiatedActionSupport;
import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionFactory;
import org.keycloak.authentication.RequiredActionProvider;
import org.keycloak.authentication.actiontoken.verifyemail.VerifyEmailActionToken;
import org.keycloak.authentication.requiredactions.util.EmailCooldownManager;
import org.keycloak.common.util.Time;
import org.keycloak.cookie.CookieProvider;
import org.keycloak.cookie.CookieType;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RequiredActionConfigModel;
import org.keycloak.models.UserModel;
import org.keycloak.policy.MaxAuthAgePasswordPolicyProviderFactory;
import org.keycloak.protocol.AuthorizationEndpointBase;
import org.keycloak.protocol.RestartLoginCookie;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.services.Urls;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.validation.Validation;
import org.keycloak.sessions.AuthenticationSessionCompoundId;
import org.keycloak.sessions.AuthenticationSessionModel;

import org.jboss.logging.Logger;

import static org.keycloak.services.managers.AuthenticationManager.NEW_USER_REGISTERED;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class VerifyEmail implements RequiredActionProvider, RequiredActionFactory {
    public static final String EMAIL_RESEND_COOLDOWN_KEY_PREFIX = "verify-email-cooldown-";
    private static final Logger logger = Logger.getLogger(VerifyEmail.class);

    // Auth note to set that verifyEmail is triggered during registration
    private static final String VERIFY_EMAIL_DURING_REGISTRATION = "VERIFY_EMAIL_DURING_REGISTRATION";
    // Client note in the restart cookie set while a newly registered user waits for email verification. Its value is the
    // tab id of the registration, as the restart cookie is shared by all tabs of the browser.
    private static final String REGISTRATION_RESTART_NOTE = "verify_email_registration_restart";
    public static final String CONTINUE_AS_REGISTERED_USER = "continue-as-registered-user";

    /**
     * Removes the marker of the registration in the given browser tab from the restart cookie, if the cookie has it, and
     * keeps the rest of the cookie. A marker of another tab is kept. Called whenever the marker stops applying: on the
     * restart of that tab that consumes it, when the email is verified in that tab's browser, and when that tab's login
     * restarts without the cookie because its code expired.
     */
    public static void removeRegistrationRestartMarker(KeycloakSession session, String tabId) {
        String encoded = RestartLoginCookie.getRestartCookie(session);
        if (encoded == null || tabId == null) {
            return;
        }
        try {
            RestartLoginCookie restart = RestartLoginCookie.decryptAndDecode(session, encoded);
            if (restart != null && restart.getNotes().remove(REGISTRATION_RESTART_NOTE, tabId)) {
                session.getProvider(CookieProvider.class).set(CookieType.AUTH_RESTART, RestartLoginCookie.encodeAndEncrypt(session, restart));
            }
        } catch (Exception e) {
            logger.debug("Failed to parse the restart cookie to remove the registration restart marker", e);
        }
    }

    /**
     * For an authentication session just restarted from the restart cookie by a request of the given browser tab, returns
     * the newly registered user when the restart is for that tab's registration, which was waiting for email verification,
     * and the user has verified their email since (typically in another browser, which removes the authentication session).
     * Otherwise returns null. Removes the marker from the authentication session, and from the restart cookie when it is
     * that tab's, so it applies to this restart only. A marker of another tab stays in the cookie for that tab.
     */
    public static UserModel consumeRegistrationRestart(KeycloakSession session, RealmModel realm, AuthenticationSessionModel authSession,
                                                       String requestTabId) {
        String restartNote = authSession.getClientNote(REGISTRATION_RESTART_NOTE);
        if (restartNote == null) {
            return null;
        }
        authSession.removeClientNote(REGISTRATION_RESTART_NOTE);
        if (!restartNote.equals(requestTabId)) {
            return null;
        }
        removeRegistrationRestartMarker(session, requestTabId);
        String username = authSession.getClientNote(OIDCLoginProtocol.LOGIN_HINT_PARAM);
        if (username == null) {
            return null;
        }
        UserModel user = session.users().getUserByUsername(realm, username);
        return user != null && user.isEnabled() && user.isEmailVerified() ? user : null;
    }

    /**
     * Whether the login restarted after the registered user verified their email in another browser should continue with
     * that user already chosen, see {@link #CONTINUE_AS_REGISTERED_USER}. Not when the browser has a login session
     * cookie, possibly of another user: the browser flow then goes on as without the option. A login session started in
     * another tab after this check fails in the cookie authenticator as a different user, before any of its state is
     * copied.
     */
    public static boolean isContinueAsRegisteredUser(KeycloakSession session, RealmModel realm) {
        RequiredActionConfigModel config = realm.getRequiredActionConfigByAlias(UserModel.RequiredAction.VERIFY_EMAIL.name());
        return config != null && Boolean.parseBoolean(config.getConfigValue(CONTINUE_AS_REGISTERED_USER))
                && session.getProvider(CookieProvider.class).get(CookieType.IDENTITY) == null;
    }

    @Override
    public void evaluateTriggers(RequiredActionContext context) {
        if (context.getRealm().isVerifyEmail() && !context.getUser().isEmailVerified()) {
            if (Validation.isBlank(context.getUser().getEmail())) {
                logger.debug("Skipping VERIFY_EMAIL because the user has no email set");
                return;
            }
            // Don't add VERIFY_EMAIL if UPDATE_EMAIL is already present (UPDATE_EMAIL takes precedence)
            if (context.getUser().getRequiredActionsStream().noneMatch(action -> UserModel.RequiredAction.UPDATE_EMAIL.name().equals(action))) {
                context.getUser().addRequiredAction(UserModel.RequiredAction.VERIFY_EMAIL);
                logger.debug("User is required to verify email");
            } else {
                logger.debug("Skipping VERIFY_EMAIL because UPDATE_EMAIL is already present");
            }
        }
    }

    @Override
    public InitiatedActionSupport initiatedActionSupport() {
        return InitiatedActionSupport.SUPPORTED;
    }

    @Override
    public void requiredActionChallenge(RequiredActionContext context) {
        process(context, true);
    }

    private void process(RequiredActionContext context, boolean isChallenge) {
        AuthenticationSessionModel authSession = context.getAuthenticationSession();

        if (context.getUser().isEmailVerified()) {
            if ("true".equals(context.getAuthenticationSession().getAuthNote(NEW_USER_REGISTERED))) {
                // If registration of the user happened in this authSession, but email was later verified in different authSession, this authSession should not continue
                URI redirectToRestartUrl = Urls.realmLoginRestartPage(context.getUriInfo().getBaseUri(), context.getRealm().getName(),
                        authSession.getClient().getClientId(),
                        authSession.getTabId(),
                        AuthenticationProcessor.getClientData(context.getSession(), authSession), false);
                Response response = Response.status(302).location(redirectToRestartUrl).build();
                context.challenge(response);
                return;
            }
            context.success();
            authSession.removeAuthNote(Constants.VERIFY_EMAIL_KEY);
            return;
        }

        // When triggered during registration, make sure to add requiredAction also to the authSession
        if ("true".equals(context.getAuthenticationSession().getAuthNote(NEW_USER_REGISTERED))) {
            context.getAuthenticationSession().addRequiredAction(UserModel.RequiredAction.VERIFY_EMAIL);
        }

        String email = context.getUser().getEmail();
        if (Validation.isBlank(email)) {
            context.ignore();
            return;
        }

        LoginFormsProvider loginFormsProvider = context.form();
        loginFormsProvider.setAuthenticationSession(context.getAuthenticationSession());
        Response challenge;
        authSession.setClientNote(AuthorizationEndpointBase.APP_INITIATED_FLOW, null);
        if ("true".equals(authSession.getAuthNote(NEW_USER_REGISTERED))) {
            // When the email is verified in another browser, this authentication session is removed (see VerifyEmailActionTokenHandler).
            // Make the restart go to the login page, with the registered username as login_hint (client note set during registration).
            RestartLoginCookie restart = new RestartLoginCookie(authSession);
            restart.setAction(AuthenticationSessionModel.Action.AUTHENTICATE.name());
            restart.getNotes().put(REGISTRATION_RESTART_NOTE, authSession.getTabId());
            context.getSession().getProvider(CookieProvider.class)
                    .set(CookieType.AUTH_RESTART, RestartLoginCookie.encodeAndEncrypt(context.getSession(), restart));
        }

        // Do not allow resending e-mail by simple page refresh, i.e. when e-mail sent, it should be resent properly via email-verification endpoint
        if (!Objects.equals(authSession.getAuthNote(Constants.VERIFY_EMAIL_KEY), email) && !(isCurrentActionTriggeredFromAIA(context) && isChallenge)) {
            // Adding the cooldown entry first to prevent concurrent operations
            EmailCooldownManager.addCooldownEntry(context, EMAIL_RESEND_COOLDOWN_KEY_PREFIX);
            authSession.setAuthNote(Constants.VERIFY_EMAIL_KEY, email);
            EventBuilder event = context.getEvent().clone().event(EventType.SEND_VERIFY_EMAIL).detail(Details.EMAIL, email);
            challenge = sendVerifyEmail(context, event);
        } else {
            challenge = loginFormsProvider.createResponse(UserModel.RequiredAction.VERIFY_EMAIL);
        }

        context.challenge(challenge);
    }

    private boolean isCurrentActionTriggeredFromAIA(RequiredActionContext context) {
        return Objects.equals(context.getAuthenticationSession().getClientNote(Constants.KC_ACTION), getId());
    }

    @Override
    public void processAction(RequiredActionContext context) {
        logger.debugf("Re-sending email requested for user: %s", context.getUser().getUsername());

        Long remaining = EmailCooldownManager.retrieveCooldownEntry(context, EMAIL_RESEND_COOLDOWN_KEY_PREFIX);
        if (remaining != null) {
            Response retryPage = context.form()
                    .setError(Messages.COOLDOWN_VERIFICATION_EMAIL, remaining)
                    .createResponse(UserModel.RequiredAction.VERIFY_EMAIL); // re-render same verify email page

            context.challenge(retryPage);
            return;
        }

        // This will allow user to re-send email again
        context.getAuthenticationSession().removeAuthNote(Constants.VERIFY_EMAIL_KEY);

        process(context, false);

    }


    @Override
    public void close() {

    }

    @Override
    public RequiredActionProvider create(KeycloakSession session) {
        return this;
    }

    @Override
    public void init(Config.Scope config) {

    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {

    }

    @Override
    public String getDisplayText() {
        return "Verify Email";
    }


    @Override
    public String getId() {
        return UserModel.RequiredAction.VERIFY_EMAIL.name();
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {

        ProviderConfigProperty maxAge = new ProviderConfigProperty();
        maxAge.setName(Constants.MAX_AUTH_AGE_KEY);
        maxAge.setLabel("Maximum Age of Authentication");
        maxAge.setHelpText("Configures the duration in seconds this action can be used after the last authentication before the user is required to re-authenticate. " +
                "This parameter is used just in the context of AIA when the kc_action parameter is available in the request, which is for instance when user " +
                "himself updates his password in the account console.");
        maxAge.setType(ProviderConfigProperty.STRING_TYPE);
        maxAge.setDefaultValue(MaxAuthAgePasswordPolicyProviderFactory.DEFAULT_MAX_AUTH_AGE);

        ProviderConfigProperty continueAsRegisteredUser = new ProviderConfigProperty();
        continueAsRegisteredUser.setName(CONTINUE_AS_REGISTERED_USER);
        continueAsRegisteredUser.setLabel("Continue as registered user");
        continueAsRegisteredUser.setHelpText("When a user registers, then verifies their email in another browser, the login in the browser used " +
                "for the registration restarts with the registered user already chosen, so the user isn't asked for their username again. " +
                "The user still has to authenticate as the browser flow requires, for example with their password. " +
                "Not applied when the browser has a login session cookie; the login then continues as without this option.");
        continueAsRegisteredUser.setType(ProviderConfigProperty.BOOLEAN_TYPE);
        continueAsRegisteredUser.setDefaultValue(false);

        return List.of(maxAge, EmailCooldownManager.createCooldownConfigProperty(), continueAsRegisteredUser);
    }


    private Response sendVerifyEmail(RequiredActionContext context, EventBuilder event) throws UriBuilderException, IllegalArgumentException {
        RealmModel realm = context.getRealm();
        UriInfo uriInfo = context.getUriInfo();
        UserModel user = context.getUser();
        AuthenticationSessionModel authSession = context.getAuthenticationSession();
        KeycloakSession session = context.getSession();

        int validityInSecs = realm.getActionTokenGeneratedByUserLifespan(VerifyEmailActionToken.TOKEN_TYPE);
        int absoluteExpirationInSecs = Time.currentTime() + validityInSecs;

        String authSessionEncodedId = AuthenticationSessionCompoundId.fromAuthSession(authSession).getEncodedId();
        VerifyEmailActionToken token = new VerifyEmailActionToken(user.getId(), absoluteExpirationInSecs, authSessionEncodedId, user.getEmail(), authSession.getClient().getClientId());
        token.setNote(VerifyEmailActionToken.ORGANIZATION_EMAIL_VERIFICATION,
                authSession.getAuthNote(VerifyEmailActionToken.ORGANIZATION_EMAIL_VERIFICATION));
        UriBuilder builder = Urls.actionTokenBuilder(uriInfo.getBaseUri(), token.serialize(session, realm, uriInfo),
                authSession.getClient().getClientId(), authSession.getTabId(), AuthenticationProcessor.getClientData(session, authSession));
        String link = builder.build(realm.getName()).toString();
        long expirationInMinutes = TimeUnit.SECONDS.toMinutes(validityInSecs);

        try {
            session
              .getProvider(EmailTemplateProvider.class)
              .setAuthenticationSession(authSession)
              .setRealm(realm)
              .setUser(user)
              .sendVerifyEmail(link, expirationInMinutes);
            event.success();

            return context.form().createResponse(UserModel.RequiredAction.VERIFY_EMAIL);
        } catch (EmailException e) {
            event.clone().event(EventType.SEND_VERIFY_EMAIL)
                    .detail(Details.REASON, e.getMessage())
                    .user(user)
                    .error(Errors.EMAIL_SEND_FAILED);
            logger.error("Failed to send verification email", e);
            context.failure(Messages.EMAIL_SENT_ERROR);
            return context.form()
                    .setError(Messages.EMAIL_SENT_ERROR)
                    .createErrorPage(Response.Status.INTERNAL_SERVER_ERROR);
        }
    }

}
