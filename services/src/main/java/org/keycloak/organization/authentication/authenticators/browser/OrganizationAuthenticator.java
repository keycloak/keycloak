/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.organization.authentication.authenticators.browser;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

import org.keycloak.WebAuthnConstants;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.FlowStatus;
import org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator;
import org.keycloak.authentication.authenticators.browser.IdentityProviderAuthenticator;
import org.keycloak.authentication.authenticators.browser.WebAuthnConditionalUIAuthenticator;
import org.keycloak.authentication.authenticators.util.AuthenticatorUtils;
import org.keycloak.email.freemarker.beans.ProfileBean;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.forms.login.freemarker.model.AuthenticationContextBean;
import org.keycloak.forms.login.freemarker.model.IdentityProviderBean;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationDomainModel;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.FormMessage;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.organization.forms.login.freemarker.model.OrganizationAwareAuthenticationContextBean;
import org.keycloak.organization.forms.login.freemarker.model.OrganizationAwareIdentityProviderBean;
import org.keycloak.organization.forms.login.freemarker.model.OrganizationAwareRealmBean;
import org.keycloak.organization.protocol.mappers.oidc.OrganizationScope;
import org.keycloak.organization.utils.Organizations;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.validation.Validation;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.util.Booleans;

import static org.keycloak.authentication.AuthenticatorUtil.isSSOAuthentication;
import static org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator.USER_SET_BEFORE_USERNAME_PASSWORD_AUTH;
import static org.keycloak.models.utils.KeycloakModelUtils.findUserByNameOrEmail;
import static org.keycloak.organization.utils.Organizations.getEmailDomain;
import static org.keycloak.organization.utils.Organizations.getMatchingDomain;
import static org.keycloak.organization.utils.Organizations.isEnabledAndOrganizationsPresent;
import static org.keycloak.organization.utils.Organizations.resolveHomeBroker;
import static org.keycloak.utils.StringUtil.isBlank;

public class OrganizationAuthenticator extends IdentityProviderAuthenticator {

    private final KeycloakSession session;
    private final WebAuthnConditionalUIAuthenticator webauthnAuth;

    public OrganizationAuthenticator(KeycloakSession session) {
        this.session = session;
        this.webauthnAuth = new WebAuthnConditionalUIAuthenticator(session, (context) -> createLoginForm(context));
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        OrganizationProvider provider = getOrganizationProvider();

        if (!isEnabledAndOrganizationsPresent(provider)) {
            attempted(context);
            return;
        }

        AuthenticationSessionModel authSession = context.getAuthenticationSession();
        String loginHint = authSession.getClientNote(OIDCLoginProtocol.LOGIN_HINT_PARAM);
        OrganizationModel organization = Organizations.resolveOrganization(session);

        if (loginHint == null && organization == null) {
            initialChallenge(context);
            return;
        }

        if (organization != null) {
            // make sure the organization is set to the auth session to remember it when processing subsequent requests
            authSession.setAuthNote(OrganizationModel.ORGANIZATION_ATTRIBUTE, organization.getId());
        }

        action(context, loginHint);
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        HttpRequest request = context.getHttpRequest();
        MultivaluedMap<String, String> parameters = request.getDecodedFormParameters();
        String username = parameters.getFirst(UserModel.USERNAME);

        // Skip when re-entered from a form without the rememberMe field (e.g. select-organization.ftl):
        // an unconditional call would clear the authNote saved on the first action() call.
        if (parameters.containsKey("rememberMe")) {
            AuthenticatorUtils.processRememberMe(context, parameters);
        }

        // check if it's a webauthn submission and perform the webauth login
        if (webauthnAuth.isPasskeysEnabled() && (parameters.containsKey(WebAuthnConstants.AUTHENTICATOR_DATA)
                || parameters.containsKey(WebAuthnConstants.ERROR))) {
            webauthnAuth.action(context);
            if (FlowStatus.SUCCESS != context.getStatus()) {
                // if failure doing webauthn authentication return error; continue if success checking organizations
                return;
            }
        }

        UserModel user = context.getUser();

        if (username != null) {
            username = username.trim();
        }

        if (user == null && isBlank(username)) {
            AuthenticationSessionModel authSession = context.getAuthenticationSession();
            boolean isHiddenUsername = Boolean.parseBoolean(authSession.getAuthNote(AbstractUsernameFormAuthenticator.USERNAME_HIDDEN));

            if (isHiddenUsername) {
                AuthenticatorUtils.dummyHash(context);
                context.getEvent().error(Errors.USER_NOT_FOUND);

                if (webauthnAuth.isPasskeysEnabled()) {
                    webauthnAuth.fillContextForm(context);
                }

                OrganizationModel organization = Organizations.resolveOrganization(session);
                Function<LoginFormsProvider, Response> errorForm = form -> {
                    form.addError(new FormMessage(Validation.FIELD_PASSWORD, Messages.INVALID_USER));
                    return form.createLoginUsernamePassword();
                };
                Response challengeResponse = organization == null
                        ? createLoginForm(context, errorForm)
                        : errorForm.apply(createUnknownUserForm(context, organization, context.getRealm()));
                context.failureChallenge(AuthenticationFlowError.INVALID_USER, challengeResponse);
                return;
            }

            initialChallenge(context, form -> {
                form.addError(new FormMessage(UserModel.USERNAME, Messages.INVALID_USERNAME));
                return form.createLoginUsername();
            });
            return;
        }

        if (AuthenticatorUtils.isUsernameTooLong(username)) {
            context.getEvent().error(Errors.USER_NOT_FOUND);
            Response challengeResponse = context.form()
                .addError(new FormMessage(UserModel.USERNAME, Messages.INVALID_USERNAME))
                .createLoginUsername();
            context.failureChallenge(AuthenticationFlowError.INVALID_USER, challengeResponse);
            return;
        }

        action(context, username);
    }

    private void action(AuthenticationFlowContext context, String username) {
        UserModel user = resolveUser(context, username);
        RealmModel realm = context.getRealm();
        String domain = getEmailDomain(username);
        OrganizationModel organization = resolveOrganization(context, user, domain);

        if (FlowStatus.FAILED.equals(context.getStatus())) {
            return;
        }

        if (organization == null) {
            // remember the username before the org selection challenge so it can be preserved
            // when the user switches organizations (the switch handler reads ATTEMPTED_USERNAME)
            if (user != null && username != null) {
                context.getAuthenticationSession().setAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME, username);
            }
            if (shouldUserSelectOrganization(context, user)) {
                return;
            }

            if (isMembershipRequired(context, null, user)) {
                return;
            }

            clearAuthenticationSession(context);
            if (user == null && isRequiresMembership(context)) {
                // the password page shown for an unknown address offers no passkey when membership is required
                context.getAuthenticationSession().setAuthNote(AbstractUsernameFormAuthenticator.PASSKEYS_DISABLED, Boolean.TRUE.toString());
            }
            // request does not map to any organization, go to the next step/sub-flow
            attempted(context, username);
            return;
        }

        // remember the organization during the lifetime of the authentication session
        AuthenticationSessionModel authSession = context.getAuthenticationSession();
        authSession.setAuthNote(OrganizationModel.ORGANIZATION_ATTRIBUTE, organization.getId());
        // make sure the organization is set to the session to make it available to templates
        session.getContext().setOrganization(organization);

        if (isMembershipRequired(context, organization, user)) {
            return;
        }

        if (tryRedirectBroker(context, organization, user, username, domain)) {
            return;
        }

        if (user == null) {
            // when membership is required, keep the form in this execution, so that it checks whoever signs in there
            if (username == null || isRequiresMembership(context)) {
                unknownUserChallenge(context, organization, realm, username);
                return;
            }

            if (hasPublicBrokers(organization)) {
                // users who do not exist yet are expected to register through the identity provider of the organization
                authSession.setAuthNote(LoginFormsProvider.REGISTRATION_DISABLED, Boolean.TRUE.toString());
            }

            // go on as for a known user, so that the same execution renders the password form
            attempted(context, username);
            return;
        }

        // user exists, check if enabled
        if (!user.isEnabled()) {
            context.failure(AuthenticationFlowError.INVALID_USER);
            return;
        }

        if (isSSOAuthentication(authSession)) {
            // if re-authenticating in the scope of an organization
            context.success();
        } else {
            attempted(context, username);
        }
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return realm.isOrganizationsEnabled();
    }

    private OrganizationModel resolveOrganization(AuthenticationFlowContext context, UserModel user, String domain) {
        KeycloakContext kcContext = session.getContext();
        HttpRequest request = kcContext.getHttpRequest();
        AuthenticationSessionModel authSession = kcContext.getAuthenticationSession();
        MultivaluedMap<String, String> parameters = request.getDecodedFormParameters();
        // parameter from the organization selection page
        List<String> alias = OrganizationScope.ANY.equals(OrganizationScope.valueOfScope(session))
                ? parameters.getOrDefault(OrganizationModel.ORGANIZATION_ATTRIBUTE, List.of())
                : List.of();
        OrganizationModel organization = null;

        if (!alias.isEmpty()) {
            organization = getOrganizationProvider().getByAlias(alias.get(0));

            if (organization != null && !organization.isEnabled()) {
                organization = null;
            }

            if (organization != null && user != null && !organization.isMember(user)) {
                if (isRequiresMembership(context)) {
                    notMemberError(context, organization, user);
                    return null;
                }
                organization = null;
            }

            if (organization == null || user == null) {
                alias = List.of();
            }
        }

        if (alias.isEmpty()) {
            organization = Organizations.resolveOrganization(session, user, domain);
        }

        if (organization == null || !organization.isEnabled()) {
            return null;
        }

        if (!alias.isEmpty() || isSSOAuthentication(authSession)) {
            // make sure the organization selected by the user is available from the client session when running mappers and issuing tokens
            authSession.setClientNote(OrganizationModel.ORGANIZATION_ATTRIBUTE, organization.getId());
        }

        if (!alias.isEmpty() && hasMultipleOrganizations(user)) {
            // user explicitly selected one of several organizations, allow switching later in the flow
            authSession.setAuthNote(OrganizationModel.ORGANIZATION_SWITCHABLE_ATTRIBUTE, Boolean.TRUE.toString());
        }

        return organization;
    }

    private boolean hasMultipleOrganizations(UserModel user) {
        return getOrganizationProvider().getByMember(user).filter(OrganizationModel::isEnabled).count() > 1;
    }

    private boolean shouldUserSelectOrganization(AuthenticationFlowContext context, UserModel user) {
        if (user == null || !OrganizationScope.ANY.equals(OrganizationScope.valueOfScope(session))) {
            return false;
        }

        AuthenticationSessionModel authSession = context.getAuthenticationSession();

        if (authSession.getClientNote(OrganizationModel.ORGANIZATION_ATTRIBUTE) != null) {
            // organization already selected
            return false;
        }

        if (hasMultipleOrganizations(user)) {
            LoginFormsProvider form = context.form();
            form.setAttribute("user", new ProfileBean(user, session));
            form.setAttributeMapper(new Function<Map<String, Object>, Map<String, Object>>() {
                @Override
                public Map<String, Object> apply(Map<String, Object> attributes) {
                    attributes.computeIfPresent("auth",
                            (key, bean) -> new OrganizationAwareAuthenticationContextBean((AuthenticationContextBean) bean, false)
                    );
                    return attributes;
                }
            });
            clearAuthenticationSession(context);
            context.challenge(form.createForm("select-organization.ftl"));
            return true;
        }

        return false;
    }

    private boolean tryRedirectBroker(AuthenticationFlowContext context, OrganizationModel organization, UserModel user, String username, String domain) {
        // an existing SSO session must be honoured as-is; redirecting to the broker under prompt=none
        // would produce login_required even though the user is already authenticated (see #53154)
        if (isSSOAuthentication(context.getAuthenticationSession())) {
            return false;
        }

        // the user has credentials set; do not redirect to allow the user to pick how to authenticate
        if (user != null && user.credentialManager().getFirstFactorCredentialsStream().findAny().isPresent()) {
            return false;
        }

        String loginHint = getAttemptedUsernameOrDefault(context, username);
        List<IdentityProviderModel> broker = resolveHomeBroker(session, user);

        if (broker.size() == 1) {
            // user is a managed member and associated with a broker, redirect automatically
            redirect(context, broker.get(0).getAlias(), loginHint);
            return true;
        }

        domain = domain == null ? getEmailDomain(user) : domain;

        return redirect(context, organization, loginHint, domain);
    }

    private boolean redirect(AuthenticationFlowContext context, OrganizationModel organization, String username, String domain) {
        if (domain == null) {
            return false;
        }

        OrganizationDomainModel matching = getMatchingDomain(domain, organization);

        if (matching == null) {
            return false;
        }

        String idpAlias = matching.getIdentityProviderAlias();

        if (idpAlias != null && matching.isAutoRedirect()) {
            redirect(context, idpAlias, username);
            return true;
        }

        return false;
    }

    private UserModel resolveUser(AuthenticationFlowContext context, String username) {
        if (context.getUser() != null) {
            return context.getUser();
        }

        if (username == null) {
            return null;
        }

        RealmModel realm = session.getContext().getRealm();
        UserModel user = findUserByNameOrEmail(session, realm, username);

        // make sure the organization will be resolved based on the username provided
        clearAuthenticationSession(context);

        if (user != null && !user.isEnabled()) {
            // answer as for an unknown name, so that the state of an account does not show before a password
            context.getEvent().clone().user(user).detail(Details.USERNAME, user.getUsername()).error(Errors.USER_DISABLED);
            return null;
        }

        context.setUser(user);

        return user;
    }

    private void unknownUserChallenge(AuthenticationFlowContext context, OrganizationModel organization, RealmModel realm, String username) {
        // the user does not exist and is authenticating in the scope of the organization, show the identity-first login page and the
        // public organization brokers for selection
        LoginFormsProvider form = createUnknownUserForm(context, organization, realm);

        // user is null, setup webauthn data if enabled
        if (webauthnAuth.isPasskeysEnabled()) {
            webauthnAuth.fillContextForm(context);
        }

        if (username != null) {
            AuthenticationSessionModel authenticationSession = context.getAuthenticationSession();
            authenticationSession.setAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME, username);
            authenticationSession.setAuthNote(AbstractUsernameFormAuthenticator.USERNAME_HIDDEN, Boolean.TRUE.toString());
            context.challenge(form.createLoginUsernamePassword());
        } else {
            context.challenge(form.createLoginUsername());
        }
    }

    private LoginFormsProvider createUnknownUserForm(AuthenticationFlowContext context, OrganizationModel organization, RealmModel realm) {
        return context.form()
                .setAttributeMapper(attributes -> {
                    if (hasPublicBrokers(organization)) {
                        attributes.computeIfPresent("social",
                                (key, bean) -> new OrganizationAwareIdentityProviderBean((IdentityProviderBean) bean, true)
                        );
                        // do not show the self-registration link if there are public brokers available from the organization to force the user to register using a broker
                        attributes.computeIfPresent("realm",
                                (key, bean) -> new OrganizationAwareRealmBean(realm)
                        );
                    } else {
                        attributes.computeIfPresent("social",
                                (key, bean) -> new OrganizationAwareIdentityProviderBean((IdentityProviderBean) bean, false, true)
                        );
                    }

                    attributes.computeIfPresent("auth",
                            (key, bean) -> new OrganizationAwareAuthenticationContextBean((AuthenticationContextBean) bean, false)
                    );

                    return attributes;
                });
    }

    private void initialChallenge(AuthenticationFlowContext context) {
        initialChallenge(context, null);
    }

    private void initialChallenge(AuthenticationFlowContext context, Function<LoginFormsProvider, Response> formCreator) {
        AuthenticationSessionModel authenticationSession = context.getAuthenticationSession();
        UserModel user = context.getUser();

        if (user == null) {
            // setup webauthn data when the user is not already selected
            if (webauthnAuth.isPasskeysEnabled()) {
                webauthnAuth.fillContextForm(context);
            }

            context.challenge(createLoginForm(context, formCreator));
        } else if (isSSOAuthentication(authenticationSession)) {
            if (shouldUserSelectOrganization(context, user)) {
                return;
            }

            // user is re-authenticating, and there are no organizations to select
            context.success();
        } else {
            // user is re-authenticating, there is no organization to process
            String username = getAttemptedUsernameOrDefault(context, null);
            attempted(context, username == null ? user.getUsername() : username);
        }
    }

    private Response createLoginForm(AuthenticationFlowContext context) {
        return createLoginForm(context, null);
    }

    private Response createLoginForm(AuthenticationFlowContext context, Function<LoginFormsProvider, Response> formCreator) {
        // the default challenge won't show any broker but just the identity-first login page and the option to try a different authentication mechanism
        LoginFormsProvider form = context.form()
                .setAttributeMapper(attributes -> {
                    attributes.computeIfPresent("social",
                            (key, bean) -> new OrganizationAwareIdentityProviderBean((IdentityProviderBean) bean, false, true)
                    );
                    attributes.computeIfPresent("auth",
                            (key, bean) -> new OrganizationAwareAuthenticationContextBean((AuthenticationContextBean) bean, false)
                    );
                    return attributes;
                });

        String loginHint = context.getAuthenticationSession().getClientNote(OIDCLoginProtocol.LOGIN_HINT_PARAM);

        if (loginHint != null) {
            form.setFormData(new MultivaluedHashMap<>(Map.of(UserModel.USERNAME, loginHint)));
        } else {
            context.getAuthenticationSession().removeAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH);
            String rememberMeUsername = AuthenticationManager.getRememberMeUsername(context.getSession());
            if (rememberMeUsername != null) {
                MultivaluedHashMap<String, String> formData = new MultivaluedHashMap<>();
                formData.add(AuthenticationManager.FORM_USERNAME, rememberMeUsername);
                formData.add("rememberMe", "on");
                form.setFormData(formData);
            }
        }

        return formCreator == null ? form.createLoginUsername() : formCreator.apply(form);
    }

    private String getAttemptedUsernameOrDefault(AuthenticationFlowContext context, String username) {
        return username != null ? username
                : context.getAuthenticationSession().getAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME);
    }

    private void attempted(AuthenticationFlowContext context) {
        attempted(context, null);
    }

    private void attempted(AuthenticationFlowContext context, String username) {
        AuthenticationSessionModel authenticationSession = context.getAuthenticationSession();

        if (username != null) {
            authenticationSession.setAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME, username);
            authenticationSession.setAuthNote(AbstractUsernameFormAuthenticator.USERNAME_HIDDEN, Boolean.TRUE.toString());
        }

        context.attempted();
    }

    private boolean hasPublicBrokers(OrganizationModel organization) {
        return organization.getIdentityProviders().anyMatch(i -> Booleans.isFalse(i.isHideOnLogin()));
    }

    private OrganizationProvider getOrganizationProvider() {
        return session.getProvider(OrganizationProvider.class);
    }

    private boolean isRequiresMembership(AuthenticationFlowContext context) {
        return Boolean.parseBoolean(getConfig(context).getOrDefault(OrganizationAuthenticatorFactory.REQUIRES_USER_MEMBERSHIP, Boolean.FALSE.toString()));
    }

    private Map<String, String> getConfig(AuthenticationFlowContext context) {
        return Optional.ofNullable(context.getAuthenticatorConfig()).map(AuthenticatorConfigModel::getConfig).orElse(Map.of());
    }

    private void clearAuthenticationSession(AuthenticationFlowContext context) {
        AuthenticationSessionModel authenticationSession = context.getAuthenticationSession();
        authenticationSession.removeAuthNote(OrganizationModel.ORGANIZATION_ATTRIBUTE);
        authenticationSession.removeAuthNote(LoginFormsProvider.REGISTRATION_DISABLED);
        authenticationSession.removeAuthNote(AbstractUsernameFormAuthenticator.PASSKEYS_DISABLED);
    }

    private boolean isMembershipRequired(AuthenticationFlowContext context, OrganizationModel organization, UserModel user) {
        if (user == null || !isRequiresMembership(context)) {
            return false;
        }

        if (organization == null) {
            OrganizationScope scope = OrganizationScope.valueOfScope(session);

            if (OrganizationScope.SPECIFIC.equals(scope)) {
                organization = scope.resolveOrganizations(session).findAny().orElse(null);
            }
        }

        if (organization != null && organization.isMember(user)) {
            return false;
        }

        notMemberError(context, organization, user);

        return true;
    }

    private static void notMemberError(AuthenticationFlowContext context, OrganizationModel organization, UserModel user) {
        // do not show try another way
        context.setAuthenticationSelections(List.of());

        LoginFormsProvider form = context.form();
        String errorMessage;
        String failureMessage;

        if (organization == null) {
            errorMessage = "notMemberOfAnyOrganization";
            failureMessage = "User " + user.getUsername() + " not a member of any organization";
            form.setError(errorMessage);
        } else {
            errorMessage = "notMemberOfOrganization";
            failureMessage = "User " + user.getUsername() + " not a member of organization " + organization.getAlias();
            form.setError(errorMessage, organization.getName());
        }

        context.failure(AuthenticationFlowError.GENERIC_AUTHENTICATION_ERROR,
                form.createErrorPage(Response.Status.FORBIDDEN),
                failureMessage, errorMessage);
    }
}
