/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.authentication.authenticators.client.ClientAssertionState;
import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantConfig;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.JWTAuthorizationGrantProvider;
import org.keycloak.cache.AlternativeLookupProvider;
import org.keycloak.common.Profile;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.jose.jws.JWSInputException;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderType;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.TokenManager;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.services.CorsErrorResponseException;
import org.keycloak.services.Urls;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.clientpolicy.context.JWTAuthorizationGrantContext;
import org.keycloak.services.clientpolicy.context.JWTAuthorizationGrantResponseContext;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.managers.UserSessionManager;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.util.Booleans;

public class JWTAuthorizationGrantType extends OAuth2GrantTypeBase {

    @Override
    public boolean isConfidentialOnlyGrantType() {
        // According to Section 2.1 of RFC 7523, the client authentication is optional. But keycloak requires client authentication for this grant type.
        return true;
    }

    @Override
    public Response process(Context context) {
        setContext(context);

        String assertion = formParams.getFirst(OAuth2Constants.ASSERTION);

        try {

            if (assertion == null) {
                throw new IllegalArgumentException("Missing parameter:" + OAuth2Constants.ASSERTION);
            }

            JWSInput jws;
            JsonWebToken jwt;
            try {
                jws = new JWSInput(assertion);
                jwt = jws.readJsonContent(JsonWebToken.class);
            } catch (JWSInputException e) {
                throw new RuntimeException("The provided assertion is not a valid JWT");
            }

            String jwtTokenType = jws.getHeader().getType();
            
            ClientAssertionState clientAssertionState = new ClientAssertionState(OAuth2Constants.JWT_AUTHORIZATION_GRANT, assertion, jws, jwt);
            clientAssertionState.setClient(context.getClient());

            JWTAuthorizationGrantValidator authorizationGrantContext;
            if (Profile.isFeatureEnabled(Profile.Feature.IDENTITY_ASSERTION_JWT) && jwtTokenType != null 
                    && jwtTokenType.equals(OAuth2Constants.IDENTITY_ASSERTION_JWT_HEADER_TYPE)) {
                authorizationGrantContext = IDJWTAuthorizationGrantValidator.createValidator(
                    context.getSession(), formParams.getFirst(OAuth2Constants.SCOPE), clientAssertionState);
            } else {
                authorizationGrantContext = DefaultJWTAuthorizationGrantValidator.createValidator(
                    context.getSession(), formParams.getFirst(OAuth2Constants.SCOPE), clientAssertionState);
            }
            event.detail(Details.IDENTITY_PROVIDER_ISSUER, authorizationGrantContext.getIssuer());
            event.detail(Details.IDENTITY_PROVIDER_USER_ID, authorizationGrantContext.getSubject());

            //client must be confidential
            authorizationGrantContext.validateClient();

            //mandatory claims
            authorizationGrantContext.validateIssuer();
            authorizationGrantContext.validateSubject();

            //select the idp using the issuer claim
            String jwtIssuer = authorizationGrantContext.getIssuer();
            AlternativeLookupProvider lookupProvider = context.getSession().getProvider(AlternativeLookupProvider.class);
            IdentityProviderModel identityProviderModel = lookupProvider.lookupIdentityProviderFromIssuer(session, IdentityProviderType.JWT_AUTHORIZATION_GRANT, jwtIssuer);
            if (identityProviderModel == null) {
                throw new RuntimeException("No Identity Provider for provided issuer");
            }
            event.detail(Details.IDENTITY_PROVIDER, identityProviderModel.getAlias());

            if (!identityProviderModel.isEnabled()) {
                throw new RuntimeException("Identity Provider is not enabled");
            }

            if (Booleans.isTrue(identityProviderModel.isLinkOnly())) {
                throw new RuntimeException("Identity Provider is not allowed to perform a login");
            }

            OIDCAdvancedConfigWrapper oidcClient = OIDCAdvancedConfigWrapper.fromClientModel(context.getClient());
            if(!oidcClient.getJWTAuthorizationGrantAllowedIdentityProviders().contains(identityProviderModel.getAlias())) {
                throw new RuntimeException("Identity Provider is not allowed for the client");
            }

            JWTAuthorizationGrantProvider jwtAuthorizationGrantProvider = IdentityBrokerService.getIdentityProvider(session, identityProviderModel, JWTAuthorizationGrantProvider.class);
            if (jwtAuthorizationGrantProvider == null) {
                throw new RuntimeException("Identity Provider is not configured for JWT Authorization Grant");
            }

            // assign the signature alg and validate
            authorizationGrantContext.validateSignatureAlgorithm(jwtAuthorizationGrantProvider.getAssertionSignatureAlg());

            //validate the JWT assertion and get the brokered identity from the idp
            BrokeredIdentityContext brokeredIdentityContext = jwtAuthorizationGrantProvider.validateAuthorizationGrantAssertion(authorizationGrantContext);
            if (brokeredIdentityContext == null) {
                throw new RuntimeException("Error validating JWT with identity provider");
            }

            // Validate audience
            List<String> validAudiences = oidcClient.getJWTAuthorizationGrantAudience().get(identityProviderModel.getAlias());
            if (validAudiences == null) {
                validAudiences = jwtAuthorizationGrantProvider.getAllowedAudienceForJWTGrant();
            }
            authorizationGrantContext.validateTokenAudience(validAudiences, false);

            authorizationGrantContext.validateTokenActive(jwtAuthorizationGrantProvider.getAllowedClockSkew(), jwtAuthorizationGrantProvider.getMaxAllowedExpiration(), jwtAuthorizationGrantProvider.isAssertionReuseAllowed());

            //user must exist in keycloak
            FederatedIdentityModel federatedIdentityModel = new FederatedIdentityModel(identityProviderModel.getAlias(), brokeredIdentityContext.getId(), brokeredIdentityContext.getUsername(), brokeredIdentityContext.getToken());
            UserModel user = lookupUserByFederatedIdentity(federatedIdentityModel, clientAssertionState);
            if (user == null) {
                user = linkExistingUserByEmail(jwtAuthorizationGrantProvider, identityProviderModel, federatedIdentityModel, authorizationGrantContext.getJWT());
            }
            if (user == null) {
                throw new RuntimeException("User not found");
            }
            if (!user.isEnabled()) {
                throw new RuntimeException("User is not enabled");
            }
            if (user.getRequiredActionsStream().findAny().isPresent()) {
                throw new RuntimeException("Account is not fully set up");
            }
            event.user(user);
            event.detail(Details.USERNAME, user.getUsername());

            String scopeParam = getRequestedScopes();

            if (!TokenManager.verifyConsentStillAvailable(session, user, client, null, scopeParam)) {
                String errorMessage = "Missing consents for the client " + client.getClientId();
                event.detail(Details.REASON, errorMessage);
                event.error(Errors.CONSENT_DENIED);
                throw new CorsErrorResponseException(cors, OAuthErrorException.INVALID_SCOPE, errorMessage, Response.Status.BAD_REQUEST);
            }

            try {
                session.clientPolicy().triggerOnEvent(new JWTAuthorizationGrantContext(context.getSession(), authorizationGrantContext, identityProviderModel.getAlias()));
            } catch (ClientPolicyException cpe) {
                event.detail(Details.REASON, Details.CLIENT_POLICY_ERROR);
                event.detail(Details.CLIENT_POLICY_ERROR, cpe.getError());
                event.detail(Details.CLIENT_POLICY_ERROR_DETAIL, cpe.getErrorDetail());
                event.error(cpe.getError());
                throw new CorsErrorResponseException(cors, cpe.getError(), cpe.getErrorDetail(), cpe.getErrorStatus());
            }

            RootAuthenticationSessionModel rootAuthSession = new AuthenticationSessionManager(session).createAuthenticationSession(realm, false);
            AuthenticationSessionModel authSession = createSessionModel(rootAuthSession, user, client, scopeParam);
            UserSessionModel userSession = new UserSessionManager(session).createUserSession(authSession.getParentSession().getId(), realm, user, user.getUsername(),
                    clientConnection.getRemoteHost(), "authorization-grant", false, null, null, UserSessionModel.SessionPersistenceState.TRANSIENT);
            event.session(userSession);
            ClientSessionContext clientSessionCtx = TokenManager.attachAuthenticationSession(this.session, userSession,
                    authSession, authorizationGrantContext.getRestrictedScopes(), false);
            TokenManager.AccessTokenResponseBuilder responseBuilder = createTokenResponseBuilder(user, userSession, clientSessionCtx, scopeParam,
                    accessTokenResponseBuilder -> new JWTAuthorizationGrantResponseContext(formParams, clientSessionCtx, accessTokenResponseBuilder));
            if (jwtAuthorizationGrantProvider.isLimitAccessTokenExpiration()) {
                if (authorizationGrantContext.getJWT().getExp() < responseBuilder.getAccessToken().getExp()) {
                    responseBuilder.getAccessToken().exp(authorizationGrantContext.getJWT().getExp());
                }
            }
            return createTokenResponse(responseBuilder, clientSessionCtx, true);
        } catch (CorsErrorResponseException e) {
            throw e;
        } catch (Exception e) {
            event.detail(Details.REASON, e.getMessage());
            event.error(Errors.INVALID_REQUEST);
            throw new CorsErrorResponseException(cors, OAuthErrorException.INVALID_GRANT, e.getMessage(), Response.Status.BAD_REQUEST);
        }
    }

    protected UserModel lookupUserByFederatedIdentity(FederatedIdentityModel federatedIdentityModel, ClientAssertionState clientAssertionState) {
        return this.session.users().getUserByFederatedIdentity(realm, federatedIdentityModel);
    }

    /**
     * Links an existing realm user to the identity provider when no federated identity link exists yet, matching the
     * {@code email} claim of the assertion against the email of the user. Only enabled when the identity provider
     * trusts emails and the "link existing user by email" option is on. A successful match creates the federated
     * identity link, so subsequent requests resolve the user through {@link #lookupUserByFederatedIdentity}.
     *
     * @return the linked user, or {@code null} if linking is disabled or no user matches
     */
    protected UserModel linkExistingUserByEmail(JWTAuthorizationGrantProvider<?> provider, IdentityProviderModel identityProviderModel,
                                                FederatedIdentityModel federatedIdentityModel, JsonWebToken assertion) {
        if (!(provider.getConfig() instanceof JWTAuthorizationGrantConfig config) || !config.isJWTAuthorizationGrantLinkExistingUserByEmail()) {
            return null;
        }
        if (!Boolean.TRUE.equals(identityProviderModel.isTrustEmail())) {
            throw new RuntimeException("Linking users by email requires the identity provider to trust emails");
        }
        if (realm.isDuplicateEmailsAllowed()) {
            throw new RuntimeException("Linking users by email is not supported when duplicate emails are allowed");
        }

        Object emailClaim = assertion.getOtherClaims().get(IDToken.EMAIL);
        if (!(emailClaim instanceof String email) || email.isBlank()) {
            return null;
        }
        Object emailVerifiedClaim = assertion.getOtherClaims().get(IDToken.EMAIL_VERIFIED);
        if (emailVerifiedClaim != null && !Boolean.parseBoolean(String.valueOf(emailVerifiedClaim))) {
            throw new RuntimeException("Email not verified by the identity provider");
        }

        List<String> allowedDomains = config.getJWTAuthorizationGrantLinkEmailDomains();
        if (!allowedDomains.isEmpty()) {
            int at = email.lastIndexOf('@');
            String domain = at < 0 ? "" : email.substring(at + 1).toLowerCase(Locale.ROOT);
            if (!allowedDomains.contains(domain)) {
                throw new RuntimeException("Email domain not allowed for linking");
            }
        }

        UserModel user = session.users().getUserByEmail(realm, email);
        if (user == null || user.getEmail() == null || !user.getEmail().equalsIgnoreCase(email)) {
            return null;
        }
        if (session.users().getFederatedIdentity(realm, user, identityProviderModel.getAlias()) != null) {
            throw new RuntimeException("User is already linked to another identity of the identity provider");
        }
        if (!user.isEmailVerified()) {
            throw new RuntimeException("User email is not verified");
        }

        session.users().addFederatedIdentity(realm, user, new FederatedIdentityModel(identityProviderModel.getAlias(),
                federatedIdentityModel.getUserId(), federatedIdentityModel.getUserName()));
        event.detail(Details.IDENTITY_PROVIDER_LINKED_BY_EMAIL, Boolean.TRUE.toString());
        return user;
    }

    protected AuthenticationSessionModel createSessionModel(RootAuthenticationSessionModel rootAuthSession, UserModel targetUser, ClientModel client, String scope) {
        AuthenticationSessionModel authSession = rootAuthSession.createAuthenticationSession(client);
        authSession.setAuthenticatedUser(targetUser);
        authSession.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        authSession.setClientNote(OIDCLoginProtocol.ISSUER, Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName()));
        authSession.setClientNote(OIDCLoginProtocol.SCOPE_PARAM, scope);
        return authSession;
    }

    @Override
    protected boolean useRefreshToken() {
        return false; // jwt auth grant never generates the refresh token
    }

    @Override
    public EventType getEventType() {
        return EventType.JWT_AUTHORIZATION_GRANT;
    }

    @Override
    public Set<String> getTokenParameterNames() {
        return Set.of(OAuth2Constants.ASSERTION);
    }
}
