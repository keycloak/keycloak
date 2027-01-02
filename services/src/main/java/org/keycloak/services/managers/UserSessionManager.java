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
package org.keycloak.services.managers;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.OAuth2Constants;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.common.util.Time;
import org.keycloak.device.DeviceActivityManager;
import org.keycloak.models.AuthenticatedClientSessionModel;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.RoleUtils;
import org.keycloak.protocol.oidc.scope.ParameterizedScopeTypeProvider;
import org.keycloak.services.ServicesLogger;

import org.jboss.logging.Logger;


/**
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class UserSessionManager {

    private static final Logger logger = Logger.getLogger(UserSessionManager.class);

    private final KeycloakSession kcSession;

    public UserSessionManager(KeycloakSession session) {
        this.kcSession = session;
    }

    public void createOrUpdateOfflineSession(AuthenticatedClientSessionModel clientSession, UserSessionModel userSession) {
        UserModel user = userSession.getUser();

        // Create and persist offline userSession if we don't have one
        UserSessionModel offlineUserSession = kcSession.sessions().getOfflineUserSession(clientSession.getRealm(), userSession.getId());
        if (offlineUserSession == null) {
            offlineUserSession = createOfflineUserSession(user, userSession);
        } else {
            // update lastSessionRefresh but don't need to persist
            offlineUserSession.setLastSessionRefresh(Time.currentTime());
        }

        // Create and persist clientSession
        AuthenticatedClientSessionModel offlineClientSession = offlineUserSession.getAuthenticatedClientSessionByClient(clientSession.getClient().getId());
        if (offlineClientSession == null) {
            offlineClientSession = createOfflineClientSession(user, clientSession, offlineUserSession);
            offlineClientSession.removeNote(AuthenticationProcessor.FIRST_OFFLINE_ACCESS);
        } else {
            // keep a reused offline client session's identity pins in sync with the online one
            ParameterizedScopeTypeProvider.syncPinnedIdentities(clientSession, offlineClientSession);
            offlineClientSession.setTimestamp(clientSession.getTimestamp());
        }
    }


    public UserSessionModel findOfflineUserSession(RealmModel realm, String userSessionId) {
        return kcSession.sessions().getOfflineUserSession(realm, userSessionId);
    }

    public Set<ClientModel> findClientsWithOfflineToken(RealmModel realm, UserModel user) {
        return kcSession.sessions().getOfflineUserSessionsStream(realm, user)
                .flatMap(userSession -> userSession.getAuthenticatedClientSessions().keySet().stream())
                .map(clientUUID -> realm.getClientById(clientUUID))
                .collect(Collectors.toSet());
    }

    @Deprecated
    public List<UserSessionModel> findOfflineSessions(RealmModel realm, UserModel user) {
        return this.findOfflineSessionsStream(realm, user).collect(Collectors.toList());
    }

    public Stream<UserSessionModel> findOfflineSessionsStream(RealmModel realm, UserModel user) {
        return kcSession.sessions().getOfflineUserSessionsStream(realm, user);
    }

    public boolean revokeOfflineToken(UserModel user, ClientModel client) {
        RealmModel realm = client.getRealm();

        AtomicBoolean anyRemoved = new AtomicBoolean(false);
        kcSession.sessions().getOfflineUserSessionsStream(realm, user).collect(Collectors.toList())
                .forEach(userSession -> {
                    if (removeClientFromOfflineUserSession(realm, userSession, client, user)) {
                        anyRemoved.set(true);
                    }
                });

        return anyRemoved.get();
    }

    public boolean removeClientFromOfflineUserSession(RealmModel realm, UserSessionModel userSession, ClientModel client, UserModel user) {
        AuthenticatedClientSessionModel clientSession = userSession.getAuthenticatedClientSessionByClient(client.getId());
        if (clientSession != null) {
            if (logger.isTraceEnabled()) {
                logger.tracef("Removing existing offline token for user '%s' and client '%s' .",
                        user.getUsername(), client.getClientId());
            }

            clientSession.detachFromUserSession();
            checkOfflineUserSessionHasClientSessions(realm, user, userSession);
            return true;
        } else {
            return false;
        }
    }

    public void revokeOfflineUserSession(UserSessionModel userSession) {
        if (logger.isTraceEnabled()) {
            logger.tracef("Removing offline user session '%s' for user '%s' ", userSession.getId(), userSession.getLoginUsername());
        }
        kcSession.sessions().removeOfflineUserSession(userSession.getRealm(), userSession);
        // Offline sessions share the same ID as the online session they were created from.
        // Only remove the root authentication session when no corresponding online session exists,
        // otherwise in-progress browser tabs backed by that online session would be disrupted.
        if (kcSession.sessions().getUserSession(userSession.getRealm(), userSession.getId()) == null) {
            kcSession.authenticationSessions().removeRootAuthenticationSession(userSession.getRealm(), userSession.getId());
        }
    }

    public boolean isOfflineTokenAllowed(ClientSessionContext clientSessionCtx) {
        RealmModel realm = clientSessionCtx.getClientSession().getRealm();
        // Reuse the realm scope already resolved for this request when it is among the allowed scopes, which
        // is the case for permitted offline-token issuance and refresh. Enumerating all realm client scopes
        // instead would resolve every scope in the realm on each check, as the cached implementation
        // materialises the full list before streaming it. A client whose client ID is "offline_access" is
        // not the realm scope and must not be treated as such, so ClientModel results are excluded; for the
        // same reason KeycloakModelUtils.getClientScopeByName, which falls back to such a client, cannot be
        // used here.
        ClientScopeModel offlineAccessScope = clientSessionCtx.getClientScopesStream()
                .filter(clientScope -> !(clientScope instanceof ClientModel))
                .filter(clientScope -> OAuth2Constants.OFFLINE_ACCESS.equals(clientScope.getName()))
                .findFirst()
                .orElse(null);
        if (offlineAccessScope == null) {
            // The scope is not among the allowed scopes: it is either absent from the realm, excluded by a
            // downscope/restricted-scopes policy, not assigned to the client, not requested, or not
            // permitted for the user because its mappings do not intersect the user's roles. Only the first
            // case may fall through to the legacy realm-role check below, so the realm scopes have to be
            // enumerated to tell them apart. If the realm scope exists but is not allowed for this request,
            // offline tokens must be denied outright: isOfflineTokenRequested() checks the unfiltered
            // requested scope IDs, so without this denial a downscope policy excluding a default
            // offline_access scope with no mappings would still permit an offline token during token
            // exchange, even for a user without the offline_access role.
            boolean realmScopeExists = realm.getClientScopesStream()
                    .anyMatch(clientScope -> OAuth2Constants.OFFLINE_ACCESS.equals(clientScope.getName()));
            if (realmScopeExists) {
                return false;
            }
        }
        if (offlineAccessScope != null) {
            Set<RoleModel> scopeMappings = offlineAccessScope.getScopeMappingsStream().collect(Collectors.toSet());

            // Client scope is automatically permitted if it doesn't have any role scope mappings, consistent
            // with DefaultClientSessionContext.isClientScopePermittedForUser. This allows an admin to permit
            // offline tokens for every user by removing the role scope mapping from the offline_access scope.
            if (scopeMappings.isEmpty()) {
                return true;
            }

            // Require at least one of the mapped roles, expanding composite mappings. getRolesStream()
            // contains the user's deep roles filtered to this client and its allowed scopes, which is
            // the same role set the legacy realm-role check below uses, so the default mapping to the
            // offline_access role keeps today's behaviour.
            Set<RoleModel> userRoles = clientSessionCtx.getRolesStream().collect(Collectors.toSet());
            return RoleUtils.expandCompositeRoles(scopeMappings).stream().anyMatch(userRoles::contains);
        }

        RoleModel offlineAccessRole = realm.getRole(Constants.OFFLINE_ACCESS_ROLE);
        if (offlineAccessRole == null) {
            ServicesLogger.LOGGER.roleNotInRealm(Constants.OFFLINE_ACCESS_ROLE);
            return false;
        }

        // Check if offline_access is allowed here. Even through composite roles
        return clientSessionCtx.getRolesStream().collect(Collectors.toSet()).contains(offlineAccessRole);
    }

    private UserSessionModel createOfflineUserSession(UserModel user, UserSessionModel userSession) {
        if (logger.isTraceEnabled()) {
            logger.tracef("Creating new offline user session. UserSessionID: '%s' , Username: '%s'", userSession.getId(), user.getUsername());
        }

        UserSessionModel offlineUserSession = kcSession.sessions().createOfflineUserSession(userSession);
        return offlineUserSession;
    }

    private AuthenticatedClientSessionModel createOfflineClientSession(UserModel user, AuthenticatedClientSessionModel clientSession, UserSessionModel offlineUserSession) {
        if (logger.isTraceEnabled()) {
            logger.tracef("Creating new offline token client session. ClientSessionId: '%s', UserSessionID: '%s' , Username: '%s', Client: '%s'" ,
                    clientSession.getId(), offlineUserSession.getId(), user.getUsername(), clientSession.getClient().getClientId());
        }

        return kcSession.sessions().createOfflineClientSession(clientSession, offlineUserSession);
    }

    // Check if userSession has any offline clientSessions attached to it. Remove userSession if not
    private void checkOfflineUserSessionHasClientSessions(RealmModel realm, UserModel user, UserSessionModel userSession) {
        // TODO: Might need optimization to prevent loading client sessions from cache
        if (! userSession.getAuthenticatedClientSessions().isEmpty()) {
            return;
        }

        if (logger.isTraceEnabled()) {
            logger.tracef("Removing offline userSession for user %s as it doesn't have any client sessions attached. UserSessionID: %s", user.getUsername(), userSession.getId());
        }
        revokeOfflineUserSession(userSession);
    }

    public UserSessionModel createUserSession(RealmModel realm, UserModel user, String loginUsername, String ipAddress,
                                              String authMethod, boolean rememberMe, String brokerSessionId, String brokerUserId) {
        return createUserSession(null, realm, user, loginUsername, ipAddress, authMethod, rememberMe, brokerSessionId, brokerUserId, UserSessionModel.SessionPersistenceState.PERSISTENT);
    }

    public UserSessionModel createUserSession(String id, RealmModel realm, UserModel user, String loginUsername, String ipAddress,
                                              String authMethod, boolean rememberMe, String brokerSessionId, String brokerUserId,
                                              UserSessionModel.SessionPersistenceState persistenceState) {
        // Create user session in store
        UserSessionModel userSession = kcSession.sessions().createUserSession(id, realm, user, loginUsername, ipAddress, authMethod, rememberMe, brokerSessionId, brokerUserId, persistenceState);

        // Attach device info into user session notes
        if (userSession != null) {
            DeviceActivityManager.attachDevice(userSession, kcSession);
        }

        return userSession;
    }
}
