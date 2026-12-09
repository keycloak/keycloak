/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.authorization.authorization;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuthErrorException;
import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.common.DefaultEvaluationContext;
import org.keycloak.authorization.common.KeycloakIdentity;
import org.keycloak.authorization.identity.Identity;
import org.keycloak.authorization.model.PermissionTicket;
import org.keycloak.authorization.model.Resource;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.model.Scope;
import org.keycloak.authorization.permission.Permissions;
import org.keycloak.authorization.permission.ResourcePermission;
import org.keycloak.authorization.policy.evaluation.EvaluationContext;
import org.keycloak.authorization.policy.evaluation.PermissionTicketAwareDecisionResultCollector;
import org.keycloak.authorization.store.ResourceServerStore;
import org.keycloak.authorization.store.ResourceStore;
import org.keycloak.authorization.store.ScopeStore;
import org.keycloak.authorization.store.StoreFactory;
import org.keycloak.authorization.util.Tokens;
import org.keycloak.common.ClientConnection;
import org.keycloak.common.constants.ServiceAccountConstants;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.PathMatcher;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.UserSessionProvider;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.TokenManager;
import org.keycloak.protocol.oidc.TokenManager.AccessTokenResponseBuilder;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.AccessToken.Authorization;
import org.keycloak.representations.IDToken;
import org.keycloak.representations.RefreshToken;
import org.keycloak.representations.idm.authorization.AuthorizationRequest;
import org.keycloak.representations.idm.authorization.AuthorizationRequest.Metadata;
import org.keycloak.representations.idm.authorization.AuthorizationResponse;
import org.keycloak.representations.idm.authorization.Permission;
import org.keycloak.representations.idm.authorization.PermissionTicketToken;
import org.keycloak.services.CorsErrorResponseException;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.Urls;
import org.keycloak.services.cors.Cors;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.managers.UserSessionManager;
import org.keycloak.services.util.DefaultClientSessionContext;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.util.JsonSerialization;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
public class AuthorizationTokenService {

    public static final String CLAIM_TOKEN_FORMAT_ID_TOKEN = "http://openid.net/specs/openid-connect-core-1_0.html#IDToken";
    public static final String CLAIM_TOKEN_FORMAT_JWT = "urn:ietf:params:oauth:token-type:jwt";

    private static final Logger logger = Logger.getLogger(AuthorizationTokenService.class);
    private static final String RESPONSE_MODE_DECISION = "decision";
    private static final String RESPONSE_MODE_PERMISSIONS = "permissions";
    private static final String RESPONSE_MODE_DECISION_RESULT = "result";
    private static Map<String, BiFunction<KeycloakAuthorizationRequest, AuthorizationProvider, Identity>> CLAIM_TOKEN_FORMAT_HANDLERS;

    static {
        CLAIM_TOKEN_FORMAT_HANDLERS = new HashMap<>();
        CLAIM_TOKEN_FORMAT_HANDLERS.put(CLAIM_TOKEN_FORMAT_JWT, (request, authorization) -> {
            Map<String, List<String>> claims = new HashMap<>();
            String claimToken = request.getClaimToken();

            if (claimToken != null) {
                try {
                    Map<String, List<String>> claimTokenClaims = JsonSerialization.readValue(Base64Url.decode(request.getClaimToken()), Map.class);
                    claims.putAll(claimTokenClaims);
                } catch (Exception cause) {
                    throw new CorsErrorResponseException(request.getCors(), "invalid_request", "Invalid claims",
                            Status.BAD_REQUEST);
                }
            }

            claims.putAll(Optional.ofNullable(request.getClaims()).orElse(Map.of()));
            request.setClaims(claims);

            try {
                return new KeycloakIdentity(authorization.getKeycloakSession(),
                        Tokens.getAccessToken(request.getSubjectToken(), authorization.getKeycloakSession()));
            } catch (Exception cause) {
                fireErrorEvent(request.getEvent(), Errors.INVALID_TOKEN, cause);
                throw new CorsErrorResponseException(request.getCors(), "unauthorized_client", "Invalid identity", Status.BAD_REQUEST);
            }
        });
        CLAIM_TOKEN_FORMAT_HANDLERS.put(CLAIM_TOKEN_FORMAT_ID_TOKEN, (request, authorization) -> {
            KeycloakSession keycloakSession = authorization.getKeycloakSession();
            String subjectToken = request.getSubjectToken();

            if (subjectToken == null) {
                throw new CorsErrorResponseException(request.getCors(), "invalid_request", "Subject token can not be null and must be a valid ID or Access Token",
                        Status.BAD_REQUEST);
            }

            IDToken idToken;

            try {
                idToken = new TokenManager().verifyIDTokenSignature(keycloakSession, subjectToken);
            } catch (Exception cause) {
                fireErrorEvent(request.getEvent(), Errors.INVALID_SIGNATURE, cause);
                throw new CorsErrorResponseException(request.getCors(), "unauthorized_client", "Invalid signature", Status.BAD_REQUEST);
            }

            String clientId = keycloakSession.getContext().getClient().getClientId();

            if (!clientId.equals(idToken.getIssuedFor())) {
                CorsErrorResponseException exception = new CorsErrorResponseException(request.getCors(), "invalid_claim_token", "Token issued to a different client", Status.BAD_REQUEST);
                fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, exception);
                throw exception;
            }

            if (idToken.isExpired()) {
                CorsErrorResponseException exception = new CorsErrorResponseException(request.getCors(), "invalid_claim_token", "Expired token", Status.BAD_REQUEST);
                fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, exception);
                throw exception;
            }

            try {
                return new KeycloakIdentity(keycloakSession, idToken);
            } catch (Exception cause) {
                fireErrorEvent(request.getEvent(), Errors.INVALID_TOKEN, cause);
                throw new CorsErrorResponseException(request.getCors(), "unauthorized_client", "Invalid identity", Status.BAD_REQUEST);
            }
        });
    }

    private static final AuthorizationTokenService INSTANCE = new AuthorizationTokenService();

    public static AuthorizationTokenService instance() {
        return INSTANCE;
    }

    private static void fireErrorEvent(EventBuilder event, String error, Exception cause) {
        if (cause instanceof CorsErrorResponseException) {
            // cast the exception to populate the event with a more descriptive reason
            CorsErrorResponseException originalCause = (CorsErrorResponseException) cause;
            event.detail(Details.REASON, originalCause.getErrorDescription() == null ? "<unknown>" : originalCause.getErrorDescription())
                    .error(error);
        } else {
            event.detail(Details.REASON, cause == null || cause.getMessage() == null ? "<unknown>" : cause.getMessage())
                    .error(error);
        }

        logger.debug(event.getEvent().getType(), cause);
    }

    /**
     * Requests using the {@code decision} response mode are answered with a single boolean, so the decision must cover
     * the whole request. Resolving only part of the requested permissions is not enough, as clients would read a
     * positive decision as if everything they asked for had been granted.
     */
    private static boolean isDecisionResponseMode(AuthorizationRequest request) {
        Metadata metadata = request.getMetadata();
        return metadata != null && RESPONSE_MODE_DECISION.equals(metadata.getResponseMode());
    }

    private static CorsErrorResponseException invalidResource(KeycloakAuthorizationRequest request, String resourceId) {
        CorsErrorResponseException invalidResourceException = new CorsErrorResponseException(request.getCors(), "invalid_resource", "Resource with id [" + resourceId + "] does not exist.", Status.BAD_REQUEST);
        fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, invalidResourceException);
        return invalidResourceException;
    }

    /**
     * What a {@code decision} response has to cover: for every resource the request resolved to, the scopes the client
     * requested for it. A resource mapped to an empty set was requested without naming scopes, so only the resource
     * itself has to be granted.
     *
     * <p>Requirements are keyed by the id of the resource that was actually resolved, not by the identifier the client
     * used. A {@code resource-type:} selector, a matching uri and a resource name all resolve to resources whose ids
     * they do not match, and a request may also name one resource twice, by name and by id.
     */
    private static final class DecisionCoverage {

        private final Map<String, Set<String>> requiredScopesByResource = new HashMap<>();
        private final Map<String, Set<String>> sharedScopesByResource = new HashMap<>();
        private Set<String> requestedScopes;

        /**
         * Sets the scopes requested by the permission being resolved. Every resource that permission resolves to
         * requires them.
         */
        private void requesting(Permission permission) {
            requestedScopes = permission.getScopes();
        }

        private void require(Resource resource) {
            Set<String> required = requiredScopesByResource.computeIfAbsent(resource.getId(), key -> new HashSet<>());

            if (requestedScopes != null) {
                required.addAll(requestedScopes);
            }
        }

        /**
         * Records the scopes the resource owner shared for a resource, so that merging the scopes of a second
         * permission naming the same resource can tell whether the share still covers all of them.
         */
        private void shared(Resource resource, Collection<Scope> scopes) {
            sharedScopesByResource.computeIfAbsent(resource.getId(), key -> new HashSet<>())
                    .addAll(scopes.stream().map(Scope::getName).collect(Collectors.toSet()));
        }

        private boolean isSharedFor(Resource resource, Collection<Scope> scopes) {
            Set<String> shared = sharedScopesByResource.get(resource.getId());

            return shared != null && shared.containsAll(scopes.stream().map(Scope::getName).collect(Collectors.toSet()));
        }

        /**
         * Checks that every resource the request resolved to was granted, and with all the scopes requested for it.
         */
        private boolean isFullyGranted(Collection<ResourcePermission> evaluatedPermissions, Collection<Permission> grantedPermissions) {
            Map<String, Set<String>> grantedScopesByResource = new HashMap<>();

            for (Permission grantedPermission : grantedPermissions) {
                String resourceId = grantedPermission.getResourceId();

                if (resourceId != null) {
                    Set<String> grantedScopes = grantedScopesByResource.computeIfAbsent(resourceId, key -> new HashSet<>());

                    if (grantedPermission.getScopes() != null) {
                        grantedScopes.addAll(grantedPermission.getScopes());
                    }
                }
            }

            for (ResourcePermission evaluatedPermission : evaluatedPermissions) {
                Resource resource = evaluatedPermission.getResource();

                if (resource == null) {
                    return false;
                }

                Set<String> grantedScopes = grantedScopesByResource.get(resource.getId());

                if (grantedScopes == null) {
                    return false;
                }

                Set<String> requiredScopes = requiredScopesByResource.get(resource.getId());

                if (requiredScopes != null && !grantedScopes.containsAll(requiredScopes)) {
                    return false;
                }
            }

            return true;
        }
    }

    /**
     * In the {@code decision} response mode every scope the client requested has to be associated with each resource
     * the request matched. A resource that does not carry one of them could never have it granted, so the request is
     * rejected rather than leaving that resource out of a decision that reads as covering all of it.
     */
    private static void requireRequestedScopes(KeycloakAuthorizationRequest request, ResourceServer resourceServer,
            AuthorizationProvider authorization, Set<Scope> requestedScopesModel, Resource resource, Permission permission) {
        if (requestedScopesModel.isEmpty()) {
            return;
        }

        if (!Permissions.resolveScopes(resource, resourceServer, requestedScopesModel, authorization).containsAll(requestedScopesModel)) {
            throw invalidScope(request, permission);
        }
    }

    private static CorsErrorResponseException invalidScope(KeycloakAuthorizationRequest request, Permission permission) {
        CorsErrorResponseException invalidScopeException = new CorsErrorResponseException(request.getCors(), "invalid_scope", "One of the given scopes " + permission.getScopes() + " is invalid", Status.BAD_REQUEST);
        fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, invalidScopeException);
        return invalidScopeException;
    }

    public Response authorize(KeycloakAuthorizationRequest request) {
        EventBuilder event = request.getEvent();

        // it is not secure to allow public clients to push arbitrary claims because message can be tampered
        if (isPublicClientRequestingEntitlementWithClaims(request)) {
            CorsErrorResponseException forbiddenClientException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_GRANT, "Public clients are not allowed to send claims", Status.FORBIDDEN);
            fireErrorEvent(event, Errors.INVALID_REQUEST, forbiddenClientException);
            throw forbiddenClientException;
        }

        try {
            PermissionTicketToken ticket = getPermissionTicket(request);

            request.setClaims(ticket.getClaims());

            EvaluationContext evaluationContext = createEvaluationContext(request);
            KeycloakIdentity identity = KeycloakIdentity.class.cast(evaluationContext.getIdentity());

            if (identity != null) {
                event.user(identity.getId());
                request.getKeycloakSession().getContext().setBearerToken(identity.getAccessToken());
            }

            ResourceServer resourceServer = getResourceServer(ticket, request);

            if (isDecisionResponseMode(request) && (ticket.getPermissions().isEmpty()
                    || ticket.getPermissions().stream().anyMatch(permission -> permission.getResourceId() == null))) {
                // a decision can only answer for the resources the client named. Requests that do not name them all
                // query every permission the identity has, and the boolean would say nothing about those resources.
                CorsErrorResponseException notAuthorizedException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.ACCESS_DENIED, "not_authorized", Status.FORBIDDEN);
                fireErrorEvent(event, Errors.ACCESS_DENIED, notAuthorizedException);
                throw notAuthorizedException;
            }

            DecisionCoverage coverage = isDecisionResponseMode(request) ? new DecisionCoverage() : null;
            Collection<ResourcePermission> evaluatedPermissions = null;
            Collection<Permission> permissions;

            if (request.getTicket() != null) {
                evaluatedPermissions = createPermissions(ticket, request, resourceServer, request.getAuthorization(), evaluationContext, coverage);
                permissions = evaluateUserManagedPermissions(request, ticket, resourceServer, evaluationContext, evaluatedPermissions);
            } else if (ticket.getPermissions().isEmpty() && request.getRpt() == null) {
                permissions = evaluateAllPermissions(request, resourceServer, evaluationContext);
            } else {
                evaluatedPermissions = createPermissions(ticket, request, resourceServer, request.getAuthorization(), evaluationContext, coverage);
                permissions = evaluatePermissions(request, resourceServer, evaluationContext, evaluatedPermissions);
            }

            if (isGranted(ticket, request, coverage, evaluatedPermissions, permissions)) {
                AuthorizationProvider authorization = request.getAuthorization();
                ClientModel targetClient = authorization.getRealm().getClientById(resourceServer.getClientId());
                Metadata metadata = request.getMetadata();
                String responseMode = metadata != null ? metadata.getResponseMode() : null;

                if (responseMode != null) {
                    if (RESPONSE_MODE_DECISION.equals(metadata.getResponseMode())) {
                        Map<String, Object> responseClaims = new HashMap<>();

                        responseClaims.put(RESPONSE_MODE_DECISION_RESULT, true);

                        return createSuccessfulResponse(responseClaims, request);
                    } else if (RESPONSE_MODE_PERMISSIONS.equals(metadata.getResponseMode())) {
                        return createSuccessfulResponse(permissions, request);
                    } else {
                        CorsErrorResponseException invalidResponseModeException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Invalid response_mode", Status.BAD_REQUEST);
                        fireErrorEvent(event, Errors.INVALID_REQUEST, invalidResponseModeException);
                        throw invalidResponseModeException;
                    }
                } else {
                    try {
                        return createSuccessfulResponse(createAuthorizationResponse(identity, permissions, request, targetClient), request);
                    } catch (IllegalArgumentException iae) {
                        CorsErrorResponseException invalidResponseModeException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, iae.getMessage(), Status.BAD_REQUEST);
                        fireErrorEvent(event, Errors.INVALID_REQUEST, invalidResponseModeException);
                        throw invalidResponseModeException;
                    }
                }
            }

            if (request.isSubmitRequest()) {
                CorsErrorResponseException submittedRequestException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.ACCESS_DENIED, "request_submitted", Status.FORBIDDEN);
                fireErrorEvent(event, Errors.ACCESS_DENIED, submittedRequestException);
                throw submittedRequestException;
            } else {
                CorsErrorResponseException notAuthorizedException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.ACCESS_DENIED, "not_authorized", Status.FORBIDDEN);
                fireErrorEvent(event, Errors.ACCESS_DENIED, notAuthorizedException);
                throw notAuthorizedException;
            }
        } catch (ErrorResponseException | CorsErrorResponseException cause) {
            if (logger.isDebugEnabled()) {
                logger.debug("Error while evaluating permissions", cause);
            }
            throw cause;
        } catch (Exception cause) {
            logger.error("Unexpected error while evaluating permissions", cause);
            throw new CorsErrorResponseException(request.getCors(), OAuthErrorException.SERVER_ERROR, "Unexpected error while evaluating permissions", Status.INTERNAL_SERVER_ERROR);
        }
    }

    private Response createSuccessfulResponse(Object response, KeycloakAuthorizationRequest request) {
        return Cors.builder()
                .checkAllowedOrigins(request.getKeycloakSession(), request.getKeycloakSession().getContext().getClient())
                .allowedMethods(HttpMethod.POST)
                .exposedHeaders(Cors.ACCESS_CONTROL_ALLOW_METHODS)
                .add(Response.status(Status.OK).type(MediaType.APPLICATION_JSON_TYPE).entity(response));
    }

    private boolean isPublicClientRequestingEntitlementWithClaims(KeycloakAuthorizationRequest request) {
        return request.getClaimToken() != null && request.getKeycloakSession().getContext().getClient().isPublicClient() && request.getTicket() == null;
    }

    private Collection<Permission> evaluatePermissions(KeycloakAuthorizationRequest request, ResourceServer resourceServer, EvaluationContext evaluationContext, Collection<ResourcePermission> permissionsToEvaluate) {
        return request.getAuthorization().evaluators()
                .from(permissionsToEvaluate, evaluationContext)
                .evaluate(resourceServer, request);
    }

    private Collection<Permission> evaluateUserManagedPermissions(KeycloakAuthorizationRequest request, PermissionTicketToken ticket, ResourceServer resourceServer, EvaluationContext evaluationContext, Collection<ResourcePermission> permissionsToEvaluate) {
        AuthorizationProvider authorization = request.getAuthorization();
        return authorization.evaluators()
                .from(permissionsToEvaluate, evaluationContext)
                .evaluate(new PermissionTicketAwareDecisionResultCollector(request, ticket, evaluationContext.getIdentity(), resourceServer, authorization)).results();
    }

    private Collection<Permission> evaluateAllPermissions(KeycloakAuthorizationRequest request, ResourceServer resourceServer, EvaluationContext evaluationContext) {
        AuthorizationProvider authorization = request.getAuthorization();
        return authorization.evaluators()
                .from(evaluationContext, resourceServer, request)
                .evaluate(resourceServer, request);
    }

    private AuthorizationResponse createAuthorizationResponse(KeycloakIdentity identity, Collection<Permission> entitlements, KeycloakAuthorizationRequest request, ClientModel targetClient) {
        KeycloakSession keycloakSession = request.getKeycloakSession();
        AccessToken accessToken = identity.getAccessToken();
        RealmModel realm = request.getRealm();
        UserSessionProvider sessions = keycloakSession.sessions();
        UserSessionModel userSessionModel;
        if (accessToken.getSessionState() == null) {
            // Create temporary (request-scoped) transient session
            UserModel user = TokenManager.lookupUserFromStatelessToken(keycloakSession, realm, accessToken);
            if (user == null) {
                throw new IllegalArgumentException("User from token not found");
            }
            userSessionModel = new UserSessionManager(keycloakSession).createUserSession(KeycloakModelUtils.generateId(), realm, user, user.getUsername(), request.getClientConnection().getRemoteHost(),
                    ServiceAccountConstants.CLIENT_AUTH, false, null, null, UserSessionModel.SessionPersistenceState.TRANSIENT);
        } else {
            userSessionModel = sessions.getUserSession(realm, accessToken.getSessionState());

            if (userSessionModel == null) {
                userSessionModel = sessions.getOfflineUserSession(realm, accessToken.getSessionState());
            }
        }

        ClientModel client = realm.getClientByClientId(accessToken.getIssuedFor());
        AuthenticatedClientSessionModel clientSession = userSessionModel.getAuthenticatedClientSessionByClient(targetClient.getId());
        ClientSessionContext clientSessionCtx;

        if (clientSession == null) {
            RootAuthenticationSessionModel rootAuthSession = keycloakSession.authenticationSessions().getRootAuthenticationSession(realm, userSessionModel.getId());

            if (rootAuthSession == null) {
                if (userSessionModel.getUser().getServiceAccountClientLink() == null) {
                    rootAuthSession = keycloakSession.authenticationSessions().createRootAuthenticationSession(realm, userSessionModel.getId());
                } else {
                    // if the user session is associated with a service account
                    rootAuthSession = new AuthenticationSessionManager(keycloakSession).createAuthenticationSession(realm, false);
                }
            }

            AuthenticationSessionModel authSession = rootAuthSession.createAuthenticationSession(targetClient);

            authSession.setAuthenticatedUser(userSessionModel.getUser());
            authSession.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
            authSession.setClientNote(OIDCLoginProtocol.ISSUER, Urls.realmIssuer(keycloakSession.getContext().getUri().getBaseUri(), realm.getName()));

            AuthenticationManager.setClientScopesInSession(keycloakSession, authSession);
            clientSessionCtx = TokenManager.attachAuthenticationSession(keycloakSession, userSessionModel, authSession, true);
        } else {
            clientSessionCtx = DefaultClientSessionContext.fromClientSessionScopeParameter(clientSession, keycloakSession);
        }

        TokenManager tokenManager = request.getTokenManager();
        EventBuilder event = request.getEvent();
        AccessTokenResponseBuilder responseBuilder = tokenManager.responseBuilder(realm, client, event, keycloakSession, userSessionModel, clientSessionCtx)
                .generateAccessToken();

        AccessToken rpt = responseBuilder.getAccessToken();
        Authorization authorization = new Authorization();

        authorization.setPermissions(entitlements);

        rpt.setAuthorization(authorization);

        if (accessToken.getSessionState() == null) {
            // Skip generating refresh token for accessToken without sessionState claim. This is "stateless" accessToken not pointing to any real persistent userSession
            rpt.setSessionId(null);
        } else {
            if (OIDCAdvancedConfigWrapper.fromClientModel(client).isUseRefreshToken()) {
                responseBuilder.generateRefreshToken();
                RefreshToken refreshToken = responseBuilder.getRefreshToken();

                refreshToken.issuedFor(client.getClientId());
                refreshToken.setAuthorization(authorization);
            }
        }

        if (!rpt.hasAudience(targetClient.getClientId())) {
            rpt.audience(targetClient.getClientId());
        }

        return new AuthorizationResponse(responseBuilder.build(), isUpgraded(request, authorization));
    }

    private boolean isUpgraded(AuthorizationRequest request, Authorization authorization) {
        AccessToken previousRpt = request.getRpt();

        if (previousRpt == null) {
            return false;
        }

        Authorization previousAuthorization = previousRpt.getAuthorization();

        if (previousAuthorization != null) {
            Collection<Permission> previousPermissions = previousAuthorization.getPermissions();

            if (previousPermissions != null) {
                for (Permission previousPermission : previousPermissions) {
                    if (!authorization.getPermissions().contains(previousPermission)) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

    private PermissionTicketToken getPermissionTicket(KeycloakAuthorizationRequest request) {
        PermissionTicketToken ticket;

        // if there is a ticket is because it is a UMA flow and the ticket was sent by the client after obtaining it from the target resource server
        if (request.getTicket() != null) {
            ticket = verifyPermissionTicket(request);
        } else {
            // if there is no ticket, we use the permissions the client is asking for.
            // This is a Keycloak extension to UMA flow where clients are capable of obtaining a RPT without a ticket
            ticket = request.getPermissions();

            // an issuedFor must be set by the client when doing this method of obtaining RPT, that is how we know the target resource server
            ticket.issuedFor(request.getAudience());
        }

        return ticket;
    }

    private ResourceServer getResourceServer(PermissionTicketToken ticket, KeycloakAuthorizationRequest request) {
        AuthorizationProvider authorization = request.getAuthorization();
        StoreFactory storeFactory = authorization.getStoreFactory();
        ResourceServerStore resourceServerStore = storeFactory.getResourceServerStore();
        String issuedFor = ticket.getIssuedFor();

        if (issuedFor == null) {
            CorsErrorResponseException missingIssuedForException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "You must provide the issuedFor", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, missingIssuedForException);
            throw missingIssuedForException;
        }

        ClientModel clientModel = request.getRealm().getClientByClientId(issuedFor);

        if (clientModel == null) {
            CorsErrorResponseException unknownServerIdException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Unknown resource server id: [" + issuedFor + "]", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, unknownServerIdException);
            throw unknownServerIdException;
        }

        if (!clientModel.isEnabled()) {
            CorsErrorResponseException disabledClientException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Resource server client is disabled: [" + issuedFor + "]", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, disabledClientException);
            throw disabledClientException;
        }

        if (clientModel.getProtocol() != null && !OIDCLoginProtocol.LOGIN_PROTOCOL.equals(clientModel.getProtocol())) {
            CorsErrorResponseException invalidProtocolException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Resource server client does not use the OpenID Connect protocol: [" + issuedFor + "]", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, invalidProtocolException);
            throw invalidProtocolException;
        }

        ResourceServer resourceServer = resourceServerStore.findByClient(clientModel);

        if (resourceServer == null) {
            CorsErrorResponseException unsupportedPermissionsException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Client does not support permissions", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, unsupportedPermissionsException);
            throw unsupportedPermissionsException;
        }

        return resourceServer;
    }

    private EvaluationContext createEvaluationContext(KeycloakAuthorizationRequest request) {
        String claimTokenFormat = request.getClaimTokenFormat();

        if (claimTokenFormat == null) {
            claimTokenFormat = CLAIM_TOKEN_FORMAT_JWT;
        }

        BiFunction<KeycloakAuthorizationRequest, AuthorizationProvider, Identity> claimTokenFormatHandler = CLAIM_TOKEN_FORMAT_HANDLERS.get(claimTokenFormat);

        if (claimTokenFormatHandler == null) {
            CorsErrorResponseException unsupportedClaimTokenFormatException = new CorsErrorResponseException(request.getCors(), OAuthErrorException.INVALID_REQUEST, "Claim token format [" + claimTokenFormat + "] not supported", Status.BAD_REQUEST);
            fireErrorEvent(request.getEvent(), Errors.INVALID_REQUEST, unsupportedClaimTokenFormatException);
            throw unsupportedClaimTokenFormatException;
        }

        Identity identity = claimTokenFormatHandler.apply(request, request.getAuthorization());

        Map<String, List<String>> claims = request.getClaims();

        if (claims != null) {
            claims.keySet().removeIf(key -> key.startsWith("kc."));
        }

        return new DefaultEvaluationContext(identity, claims, request.getKeycloakSession());
    }

    private Collection<ResourcePermission> createPermissions(PermissionTicketToken ticket, KeycloakAuthorizationRequest request, ResourceServer resourceServer, AuthorizationProvider authorization, EvaluationContext context, DecisionCoverage coverage) {
        KeycloakIdentity identity = (KeycloakIdentity) context.getIdentity();
        StoreFactory storeFactory = authorization.getStoreFactory();
        Map<String, ResourcePermission> permissionsToEvaluate = new LinkedHashMap<>();
        ResourceStore resourceStore = storeFactory.getResourceStore();
        ScopeStore scopeStore = storeFactory.getScopeStore();
        Metadata metadata = request.getMetadata();
        boolean decisionResponseMode = isDecisionResponseMode(request);
        // a limit caps the permissions in the response, and a decision response carries none. Honoring it would stop
        // the loop below before every requested permission was resolved
        final AtomicInteger limit = metadata != null && metadata.getLimit() != null && !decisionResponseMode ? new AtomicInteger(metadata.getLimit()) : null;
        String unresolvedResourceId = null;

        for (Permission permission : ticket.getPermissions()) {
            if (limit != null && limit.get() <= 0) {
                break;
            }

            Set<Scope> requestedScopesModel = resolveRequestedScopes(request, resourceServer, scopeStore, permission);
            String resourceId = permission.getResourceId();

            if (coverage != null) {
                coverage.requesting(permission);
            }

            if (resourceId != null) {
                boolean resolved = resolveResourcePermission(request, resourceServer, identity, authorization, storeFactory, permissionsToEvaluate,
                        resourceStore,
                        limit, permission, requestedScopesModel, resourceId, coverage);

                if (!resolved) {
                    if (decisionResponseMode) {
                        throw invalidResource(request, resourceId);
                    }

                    if (unresolvedResourceId == null) {
                        unresolvedResourceId = resourceId;
                    }
                }
            } else {
                resolveScopePermissions(request, resourceServer, authorization, permissionsToEvaluate, resourceStore, limit,
                        requestedScopesModel);
            }
        }

        // unresolved resources are skipped as long as any other permission was resolved, regardless of their order in the request
        if (unresolvedResourceId != null && permissionsToEvaluate.isEmpty()) {
            throw invalidResource(request, unresolvedResourceId);
        }

        // permissions carried over from an rpt were not requested, so they only have to be granted, and the
        // coverage records no scope requirement for them
        resolvePreviousGrantedPermissions(request, resourceServer, permissionsToEvaluate, resourceStore, scopeStore, limit);

        return permissionsToEvaluate.values();
    }

    private void resolvePreviousGrantedPermissions(KeycloakAuthorizationRequest request, ResourceServer resourceServer,
                                                   Map<String, ResourcePermission> permissionsToEvaluate, ResourceStore resourceStore, ScopeStore scopeStore,
                                                   AtomicInteger limit) {
        AccessToken rpt = request.getRpt();

        if (rpt != null && rpt.isActive()) {
            Authorization authorizationData = rpt.getAuthorization();

            if (authorizationData != null) {
                Collection<Permission> permissions = authorizationData.getPermissions();

                if (permissions != null) {
                    for (Permission grantedPermission : permissions) {
                        if (limit != null && limit.get() <= 0) {
                            break;
                        }

                        Resource resource = resourceStore.findById(resourceServer, grantedPermission.getResourceId());

                        if (resource != null) {
                            ResourcePermission permission = permissionsToEvaluate.get(resource.getId());

                            if (permission == null) {
                                permission = new ResourcePermission(resource, new ArrayList<>(), resourceServer, grantedPermission.getClaims());
                                permissionsToEvaluate.put(resource.getId(), permission);
                                if (limit != null) {
                                    limit.decrementAndGet();
                                }
                            } else {
                                if (grantedPermission.getClaims() != null) {
                                    for (Entry<String, Set<String>> entry : grantedPermission.getClaims().entrySet()) {
                                        Set<String> claims = permission.getClaims().get(entry.getKey());

                                        if (claims != null) {
                                            claims.addAll(entry.getValue());
                                        }
                                    }
                                }
                            }

                            for (String scopeName : grantedPermission.getScopes()) {
                                Scope scope = scopeStore.findByName(resourceServer, scopeName);

                                if (scope != null) {
                                    if (!permission.getScopes().contains(scope)) {
                                        permission.getScopes().add(scope);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private void resolveScopePermissions(KeycloakAuthorizationRequest request,
            ResourceServer resourceServer, AuthorizationProvider authorization,
            Map<String, ResourcePermission> permissionsToEvaluate, ResourceStore resourceStore, AtomicInteger limit,
            Set<Scope> requestedScopesModel) {
        AtomicBoolean processed = new AtomicBoolean();

        resourceStore.findByScopes(resourceServer, requestedScopesModel, resource -> {
            if (limit != null && limit.get() <= 0) {
                return;
            }

            ResourcePermission perm = permissionsToEvaluate.get(resource.getId());

            if (perm == null) {
                perm = Permissions.createResourcePermissions(resource, resourceServer, requestedScopesModel, authorization, request);
                permissionsToEvaluate.put(resource.getId(), perm);
                if (limit != null) {
                    limit.decrementAndGet();
                }
            } else {
                for (Scope scope : requestedScopesModel) {
                    perm.addScope(scope);
                }
            }

            processed.compareAndSet(false, true);
        });

        if (!processed.get()) {
            for (Scope scope : requestedScopesModel) {
                if (limit != null && limit.getAndDecrement() <= 0) {
                    break;
                }
                permissionsToEvaluate.computeIfAbsent(scope.getId(), s -> new ResourcePermission(null, new ArrayList<>(Arrays.asList(scope)), resourceServer, request.getClaims()));
            }
        }
    }

    /**
     * Resolves the permissions for the given resource.
     *
     * @return {@code false} if no permission could be resolved for the requested resource. In the default response mode
     *         a resource looked up by id or through a resource type always resolves, as the request is still answered
     *         with the permissions of the resources that could be resolved
     * @throws CorsErrorResponseException in the {@code decision} response mode, if the requested resource was found but
     *         none of the requested scopes is associated with it
     */
    private boolean resolveResourcePermission(KeycloakAuthorizationRequest request,
            ResourceServer resourceServer, KeycloakIdentity identity, AuthorizationProvider authorization,
            StoreFactory storeFactory, Map<String, ResourcePermission> permissionsToEvaluate, ResourceStore resourceStore,
            AtomicInteger limit, Permission permission, Set<Scope> requestedScopesModel, String resourceId,
            DecisionCoverage coverage) {
        boolean decisionResponseMode = isDecisionResponseMode(request);
        Boolean resourceTypeResolved = null;
        Resource resource;

        if (resourceId.indexOf('-') != -1) {
            resource = resourceStore.findById(resourceServer, resourceId);
        } else {
            resource = null;
        }

        if (resource != null) {
            boolean resolved = addPermission(request, resourceServer, authorization, permissionsToEvaluate, limit, requestedScopesModel, resource, coverage, permission) != null;

            if (decisionResponseMode && !resolved) {
                throw invalidScope(request, permission);
            }
        } else if (resourceId.startsWith("resource-type:")) {
            // only resource types, no resource instances. resource types are owned by the resource server
            String resourceType = resourceId.substring("resource-type:".length());
            resourceTypeResolved = resolveResourceTypePermission(request, resourceServer, authorization, permissionsToEvaluate, limit, permission, requestedScopesModel, coverage,
                    consumer -> resourceStore.findByType(resourceServer, resourceType, resourceServer.getClientId(), consumer));
        } else if (resourceId.startsWith("resource-type-any:")) {
            // any resource with a given type
            String resourceType = resourceId.substring("resource-type-any:".length());
            resourceTypeResolved = resolveResourceTypePermission(request, resourceServer, authorization, permissionsToEvaluate, limit, permission, requestedScopesModel, coverage,
                    consumer -> resourceStore.findByType(resourceServer, resourceType, null, consumer));
        } else if (resourceId.startsWith("resource-type-instance:")) {
            // only resource instances with a given type
            String resourceType = resourceId.substring("resource-type-instance:".length());
            resourceTypeResolved = resolveResourceTypePermission(request, resourceServer, authorization, permissionsToEvaluate, limit, permission, requestedScopesModel, coverage,
                    consumer -> resourceStore.findByTypeInstance(resourceServer, resourceType, consumer));
        } else if (resourceId.startsWith("resource-type-owner:")) {
            // only resources where the current identity is the owner
            String resourceType = resourceId.substring("resource-type-owner:".length());
            resourceTypeResolved = resolveResourceTypePermission(request, resourceServer, authorization, permissionsToEvaluate, limit, permission, requestedScopesModel, coverage,
                    consumer -> resourceStore.findByType(resourceServer, resourceType, identity.getId(), consumer));
        } else {
            boolean found = false;
            boolean resolved = false;
            Resource ownerResource = resourceStore.findByName(resourceServer, resourceId, identity.getId());

            if (ownerResource != null) {
                found = true;
                permission.setResourceId(ownerResource.getId());
                if (addPermission(request, resourceServer, authorization, permissionsToEvaluate, limit, requestedScopesModel, ownerResource, coverage, permission) != null) {
                    resolved = true;
                }
            }

            // a resource server only ever owns the resources it asks about, so the lookup above is the only one
            // that applies to it
            boolean ownResourcesOnly = identity.isResourceServer() && identity.getId().equals(resourceServer.getClientId());

            if (!ownResourcesOnly) {
                // resources are only unique per owner, so different owners can have different resources sharing the
                // same name. Group the granted tickets by their actual resource so that scopes granted by one owner
                // are never merged into a resource owned by someone else.
                List<PermissionTicket> tickets = storeFactory.getPermissionTicketStore().findGranted(resourceServer, resourceId, identity.getId());

                if (!tickets.isEmpty()) {
                    found = true;

                    Map<Resource, List<Scope>> scopesByResource = new LinkedHashMap<>();

                    for (PermissionTicket permissionTicket : tickets) {
                        scopesByResource.computeIfAbsent(permissionTicket.getResource(), r -> new ArrayList<>()).add(permissionTicket.getScope());
                    }

                    for (Entry<Resource, List<Scope>> entry : scopesByResource.entrySet()) {
                        Resource grantedResource = entry.getKey();

                        if (limit != null && limit.get() <= 0 && !permissionsToEvaluate.containsKey(grantedResource.getId())) {
                            // limit reached and this resource was not yet added, skip it so we don't exceed the limit
                            continue;
                        }

                        List<Scope> scopes = entry.getValue();
                        Set<Scope> grantedScopesModel = new HashSet<>(requestedScopesModel);

                        grantedScopesModel.retainAll(scopes);

                        if (coverage != null) {
                            // a decision covers every resource the name resolved to, so a resource the owner shared
                            // only in part is still evaluated with everything that was requested for it, rather than
                            // being skipped and silently left out of the decision
                            found = true;
                            coverage.shared(grantedResource, scopes);

                            ResourcePermission sharedPermission = addPermission(request, resourceServer, authorization,
                                    permissionsToEvaluate, limit,
                                    requestedScopesModel, grantedResource, coverage, permission);

                            if (sharedPermission != null) {
                                resolved = true;

                                if (grantedScopesModel.containsAll(requestedScopesModel)) {
                                    // the owner shared everything that was requested, so the evaluation engine does
                                    // not have to run for it
                                    Collection<Scope> sharedScopes = sharedPermission.getScopes();

                                    if (sharedScopes != null && requestedScopesModel.isEmpty()) {
                                        sharedScopes.retainAll(scopes);
                                    }

                                    sharedPermission.setGranted(true);
                                }
                            }

                            continue;
                        }

                        if (!requestedScopesModel.isEmpty() && grantedScopesModel.isEmpty()) {
                            // none of the requested scopes were granted for this resource, skip it so that scopes
                            // granted for a different resource sharing the same name are not returned instead
                            continue;
                        }

                        ResourcePermission resourcePermission = addPermission(request, resourceServer, authorization,
                                permissionsToEvaluate, limit,
                                grantedScopesModel, grantedResource, coverage, permission);
                        if (resourcePermission != null) {
                            resolved = true;
                            Collection<Scope> permissionScopes = resourcePermission.getScopes();
                            if (permissionScopes != null) {
                                permissionScopes.retainAll(scopes);
                            }
                            // the permission is explicitly granted by the owner, mark this permission as granted so that we don't run the evaluation engine on it
                            resourcePermission.setGranted(true);
                        }
                    }
                }

                Resource serverResource = resourceStore.findByName(resourceServer, resourceId);

                if (serverResource != null) {
                    found = true;
                    permission.setResourceId(serverResource.getId());
                    if (addPermission(request, resourceServer, authorization, permissionsToEvaluate, limit, requestedScopesModel, serverResource, coverage, permission) != null) {
                        resolved = true;
                    }
                }
            }

            if (decisionResponseMode) {
                // a scope that is not associated with a matched resource already failed the request while that
                // resource was being added, so a matched resource is always resolved here. A scope the owner did not
                // share is not an error: it goes through the evaluation and the decision denies it
                return resolved;
            }

            if (!ownResourcesOnly) {
                return resolved;
            }
        }

        // a resource type that resolved to no resource at all can only be left out when the request is answered with
        // the permissions that did resolve
        if (decisionResponseMode && Boolean.FALSE.equals(resourceTypeResolved)) {
            return false;
        }

        return true;
    }

    /**
     * Adds a permission to evaluate for every resource resolved by the given {@code finder}.
     *
     * @return {@code false} if the finder resolved to no resource at all
     * @throws CorsErrorResponseException in the {@code decision} response mode, if resources were resolved but none of
     *         the requested scopes is associated with any of them
     */
    private boolean resolveResourceTypePermission(KeycloakAuthorizationRequest request, ResourceServer resourceServer,
            AuthorizationProvider authorization, Map<String, ResourcePermission> permissionsToEvaluate, AtomicInteger limit,
            Permission permission, Set<Scope> requestedScopesModel, DecisionCoverage coverage, Consumer<Consumer<Resource>> finder) {
        AtomicBoolean resolved = new AtomicBoolean();

        finder.accept(resource -> {
            // in the decision response mode this fails the request if the resource does not carry one of the
            // requested scopes, so no resource a type resolved to is left out of the decision
            if (addPermission(request, resourceServer, authorization, permissionsToEvaluate, limit, requestedScopesModel, resource, coverage, permission) != null) {
                resolved.set(true);
            }
        });

        return resolved.get();
    }

    private Set<Scope> resolveRequestedScopes(KeycloakAuthorizationRequest request,
            ResourceServer resourceServer, ScopeStore scopeStore, Permission permission) {
        String clientAdditionalScopes = request.getScope();
        Set<String> requestedScopes = permission.getScopes();

        if (permission.getScopes() == null) {
            requestedScopes = new HashSet<>();
        }

        if (clientAdditionalScopes != null) {
            requestedScopes.addAll(Arrays.asList(clientAdditionalScopes.split(" ")));
        }

        Set<Scope> requestedScopesModel = requestedScopes.stream().map(s -> scopeStore.findByName(resourceServer, s)).filter(
                Objects::nonNull).collect(Collectors.toSet());

        if (!requestedScopes.isEmpty() && requestedScopesModel.isEmpty()) {
            throw invalidScope(request, permission);
        }

        if (isDecisionResponseMode(request)) {
            // a decision covers the whole request, so every requested scope must be known and not only one of them
            Set<String> resolvedScopes = requestedScopesModel.stream().map(Scope::getName).collect(Collectors.toSet());

            if (requestedScopes.stream().anyMatch(scope -> !scope.isBlank() && !resolvedScopes.contains(scope))) {
                throw invalidScope(request, permission);
            }
        }

        return requestedScopesModel;
    }

    private ResourcePermission addPermission(KeycloakAuthorizationRequest request, ResourceServer resourceServer,
            AuthorizationProvider authorization, Map<String, ResourcePermission> permissionsToEvaluate, AtomicInteger limit,
            Set<Scope> requestedScopesModel, Resource resource, DecisionCoverage coverage, Permission permissionRequest) {
        if (coverage != null) {
            // checked before anything is created or reused, so that a resource missing one of the requested scopes
            // fails the request instead of being dropped from the decision
            requireRequestedScopes(request, resourceServer, authorization, requestedScopesModel, resource, permissionRequest);
        }

        ResourcePermission permission = permissionsToEvaluate.get(resource.getId());

        if (permission == null) {
            permission = new ResourcePermission(resource,
                    Permissions.resolveScopes(resource, resourceServer, requestedScopesModel, authorization), resourceServer,
                    request.getClaims());
            //if scopes were requested, check if the permission to evaluate resolves to any of the requested scopes.
            // if it is not the case, then the requested scope is invalid and we don't need to evaluate
            if (!requestedScopesModel.isEmpty() && permission.getScopes().isEmpty()) {
                return null;
            }
            permissionsToEvaluate.put(resource.getId(), permission);
            if (limit != null) {
                limit.decrementAndGet();
            }
        } else if (coverage != null && !requestedScopesModel.isEmpty()) {
            // the same resource can be named more than once in one request, by id and by name for instance. A decision
            // covers all of it, so the scopes requested the second time have to be evaluated as well
            Set<Scope> mergedScopes = new LinkedHashSet<>(permission.getScopes());

            if (mergedScopes.addAll(Permissions.resolveScopes(resource, resourceServer, requestedScopesModel, authorization))) {
                ResourcePermission merged = new ResourcePermission(resource, mergedScopes, resourceServer, request.getClaims());

                // a permission the owner shared is only granted up front while the share still covers every scope
                // merged into it. Anything beyond that has to go through the evaluation engine
                merged.setGranted(permission.isGranted() && coverage.isSharedFor(resource, mergedScopes));
                permissionsToEvaluate.put(resource.getId(), merged);
                permission = merged;
            }
        }

        if (coverage != null) {
            coverage.require(resource);
        }

        return permission;
    }

    private PermissionTicketToken verifyPermissionTicket(KeycloakAuthorizationRequest request) {
        String ticketString = request.getTicket();

        PermissionTicketToken ticket = request.getKeycloakSession().tokens().decode(ticketString, PermissionTicketToken.class);
        if (ticket == null) {
            CorsErrorResponseException ticketVerificationException = new CorsErrorResponseException(request.getCors(), "invalid_ticket", "Ticket verification failed", Status.FORBIDDEN);
            fireErrorEvent(request.getEvent(), Errors.INVALID_PERMISSION_TICKET, ticketVerificationException);
            throw ticketVerificationException;
        }

        if (!ticket.isActive()) {
            CorsErrorResponseException invalidTicketException = new CorsErrorResponseException(request.getCors(), "invalid_ticket", "Invalid permission ticket.", Status.FORBIDDEN);
            fireErrorEvent(request.getEvent(), Errors.INVALID_PERMISSION_TICKET, invalidTicketException);
            throw invalidTicketException;
        }

        return ticket;
    }

    private boolean isGranted(PermissionTicketToken ticket, AuthorizationRequest request, DecisionCoverage coverage,
            Collection<ResourcePermission> evaluatedPermissions, Collection<Permission> permissions) {
        List<Permission> requestedPermissions = ticket.getPermissions();

        // denies in case a rpt was provided along with the authorization request but any requested permission was not granted
        if (request.getRpt() != null && !requestedPermissions.isEmpty() && requestedPermissions.stream().anyMatch(permission -> !permissions.contains(permission))) {
            return false;
        }

        if (permissions.isEmpty()) {
            return false;
        }

        if (coverage == null) {
            return true;
        }

        return evaluatedPermissions != null && coverage.isFullyGranted(evaluatedPermissions, permissions);
    }


    public static class KeycloakAuthorizationRequest extends AuthorizationRequest {

        private final AuthorizationProvider authorization;
        private final TokenManager tokenManager;
        private final EventBuilder event;
        private final HttpRequest httpRequest;
        private final Cors cors;
        private final ClientConnection clientConnection;

        public KeycloakAuthorizationRequest(AuthorizationProvider authorization, TokenManager tokenManager, EventBuilder event, HttpRequest request, Cors cors, ClientConnection clientConnection) {
            this.authorization = authorization;
            this.tokenManager = tokenManager;
            this.event = event;
            httpRequest = request;
            this.cors = cors;
            this.clientConnection = clientConnection;
        }

        TokenManager getTokenManager() {
            return tokenManager;
        }

        EventBuilder getEvent() {
            return event;
        }

        HttpRequest getHttpRequest() {
            return httpRequest;
        }

        AuthorizationProvider getAuthorization() {
            return authorization;
        }

        Cors getCors() {
            return cors;
        }

        KeycloakSession getKeycloakSession() {
            return getAuthorization().getKeycloakSession();
        }

        RealmModel getRealm() {
            return getKeycloakSession().getContext().getRealm();
        }

        ClientConnection getClientConnection() {
            return clientConnection;
        }

        public void addPermissions(List<String> permissionList, String permissionResourceFormat, boolean matchingUri, Integer maxResults) {
            if (permissionResourceFormat == null) {
                permissionResourceFormat = "id";
            }

            if (isDecisionResponseMode(this)) {
                // the limit caps the permissions in the response, and a decision response carries none. Honoring it
                // here would resolve a uri to only some of the resources it matches, and the decision would then say
                // nothing about the ones left out
                maxResults = null;
            }

            switch (permissionResourceFormat) {
                case "id":
                    addPermissionsById(permissionList);
                    break;
                case "uri":
                    addPermissionsByUri(permissionList, matchingUri, maxResults);
                    break;
            }

        }

        private void addPermissionsById(List<String> permissionList) {
            for (String permission : permissionList) {
                String[] parts = permission.split("#");
                String rsid = parts[0];

                if (parts.length == 1) {
                    addPermission(rsid);
                } else {
                    String[] scopes = parts[1].split(",");
                    addPermission(rsid, scopes);
                }
            }
        }

        private void addPermissionsByUri(List<String> permissionList, boolean matchingUri, Integer maxResults) {
            StoreFactory storeFactory = authorization.getStoreFactory();

            for (String permission : permissionList) {
                String[] parts = permission.split("#");
                String uri = parts[0];

                if (parts.length == 1) {
                    // only resource uri is specified
                    if (uri.isEmpty()) {
                        CorsErrorResponseException invalidResourceException = new CorsErrorResponseException(getCors(),
                            OAuthErrorException.INVALID_REQUEST, "You must provide the uri", Status.BAD_REQUEST);
                        fireErrorEvent(getEvent(), Errors.INVALID_REQUEST, invalidResourceException);
                        throw invalidResourceException;
                    }

                    List<Resource> resources = getResourceListByUri(uri, storeFactory, matchingUri, maxResults);

                    if (resources == null || resources.isEmpty()) {
                        CorsErrorResponseException invalidResourceException = new CorsErrorResponseException(getCors(),
                            "invalid_resource", "Resource with uri [" + uri + "] does not exist.", Status.BAD_REQUEST);
                        fireErrorEvent(getEvent(), Errors.INVALID_REQUEST, invalidResourceException);
                        throw invalidResourceException;
                    }

                    resources.stream().forEach(resource -> addPermission(resource.getId()));
                } else {
                    // resource uri and scopes are specified, or only scopes are specified
                    String[] scopes = parts[1].split(",");

                    if (uri.isEmpty()) {
                        // only scopes are specified
                        addPermission("", scopes);
                        return;
                    }

                    List<Resource> resources = getResourceListByUri(uri, storeFactory, matchingUri, maxResults);

                    if (resources == null || resources.isEmpty()) {
                        CorsErrorResponseException invalidResourceException = new CorsErrorResponseException(getCors(),
                            "invalid_resource", "Resource with uri [" + uri + "] does not exist.", Status.BAD_REQUEST);
                        fireErrorEvent(getEvent(), Errors.INVALID_REQUEST, invalidResourceException);
                        throw invalidResourceException;
                    }

                    resources.stream().forEach(resource -> addPermission(resource.getId(), scopes));
                }
            }
        }

        private List<Resource> getResourceListByUri(String uri, StoreFactory storeFactory, boolean matchingUri, Integer maxResults) {
            Map<Resource.FilterOption, String[]> search = new EnumMap<>(Resource.FilterOption.class);
            search.put(Resource.FilterOption.URI, new String[] { uri });
            ResourceServer resourceServer = storeFactory.getResourceServerStore()
                .findByClient(getRealm().getClientByClientId(getAudience()));

            List<Resource> resources = storeFactory.getResourceStore().find(resourceServer, search, -1, maxResults);

            if (!matchingUri || !resources.isEmpty()) {
                return resources;
            }

            search = new EnumMap<>(Resource.FilterOption.class);
            search.put(Resource.FilterOption.URI_NOT_NULL, new String[] { "true" });
            search.put(Resource.FilterOption.OWNER, new String[] { resourceServer.getClientId() });

            List<Resource> serverResources = storeFactory.getResourceStore().find(resourceServer, search, -1, -1);

            PathMatcher<Map.Entry<String, Resource>> pathMatcher = new PathMatcher<Map.Entry<String, Resource>>() {
                @Override
                protected String getPath(Map.Entry<String, Resource> entry) {
                    return entry.getKey();
                }

                @Override
                protected Collection<Map.Entry<String, Resource>> getPaths() {
                    Map<String, Resource> result = new HashMap<>();
                    serverResources.forEach(resource -> resource.getUris().forEach(uri -> {
                        result.put(uri, resource);
                    }));

                    return result.entrySet();
                }
            };

            Map.Entry<String, Resource> matches = pathMatcher.matches(uri);

            if (matches != null) {
                return Collections.singletonList(matches.getValue());
            }

            return null;
        }
    }
}
