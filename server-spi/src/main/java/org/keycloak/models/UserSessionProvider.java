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

package org.keycloak.models;

import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.keycloak.provider.Provider;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public interface UserSessionProvider extends Provider {

    AuthenticatedClientSessionModel createClientSession(RealmModel realm, ClientModel client, UserSessionModel userSession);

    /**
     * Gets the authenticated client session for a given user session and client.
     *
     * @param userSession The user's session model.
     * @param client      The client model.
     * @param offline     If {@code true}, retrieves the offline session; otherwise, retrieves the online session.
     * @return The authenticated client session, or {@code null} if it doesn't exist.
     */
    AuthenticatedClientSessionModel getClientSession(UserSessionModel userSession, ClientModel client, boolean offline);

    /**
     * Creates a new user session with the given parameters.
     *
     * @param id identifier. Is generated if {@code null}
     * @param realm the realm
     * @param user user associated with the created user session
     * @return Model of the created user session
     */
    UserSessionModel createUserSession(String id, RealmModel realm, UserModel user, String loginUsername, String ipAddress,
                                       String authMethod, boolean rememberMe, String brokerSessionId, String brokerUserId, UserSessionModel.SessionPersistenceState persistenceState);

    UserSessionModel getUserSession(RealmModel realm, String id);

    /**
     * Obtains the online user sessions associated with the specified user.
     *
     * @param realm a reference to the realm.
     * @param user the user whose sessions are being searched.
     * @return a non-null {@link Stream} of online user sessions.
     */
    Stream<UserSessionModel> getUserSessionsStream(RealmModel realm, UserModel user);

    /**
     * Obtains the online user sessions associated with the user that matches the specified {@code brokerUserId}.
     *
     * @param realm a reference to the realm.
     * @param brokerUserId the id of the broker user whose sessions are being searched.
     * @return a non-null {@link Stream} of online user sessions.
     */
    Stream<UserSessionModel> getUserSessionByBrokerUserIdStream(RealmModel realm, String brokerUserId);

    UserSessionModel getUserSessionByBrokerSessionId(RealmModel realm, String brokerSessionId);

    /**
     * Return userSession of specified ID as long as the predicate passes. Otherwise, returns {@code null}.
     * If predicate doesn't pass, implementation can do some best-effort actions to try to have predicate passing (e.g. download userSession from other DC)
     */
    UserSessionModel getUserSessionWithPredicate(RealmModel realm, String id, boolean offline, Predicate<UserSessionModel> predicate);

    long getActiveUserSessions(RealmModel realm, ClientModel client);

    /**
     * Returns a summary of client sessions key is client.getId()
     */
    Map<String, Long> getActiveClientSessionStats(RealmModel realm, boolean offline);

    /** This will remove attached ClientLoginSessionModels too **/
    void removeUserSession(RealmModel realm, UserSessionModel session);
    void removeUserSessions(RealmModel realm, UserModel user);

    /**
     * Removes all user sessions (regular and offline) from the specified realm.
     *
     * @param realm the realm whose sessions are to be removed.
     */
    void removeUserSessions(RealmModel realm);

    /**
     * Callback method invoked when a realm is removed. Implementations should clear any sessions associated with the removed
     * realm.
     *
     * @param realm a reference to the realm being removed.
     */
    void onRealmRemoved(RealmModel realm);

    /**
     * Callback method invoked when a client is removed. Implementations should clear any sessions associated with the
     * removed client.
     *
     * @param realm a reference to the realm.
     * @param client a reference to the client being removed.
     */
    void onClientRemoved(RealmModel realm, ClientModel client);

    /** Newly created userSession won't contain attached AuthenticatedClientSessions **/
    UserSessionModel createOfflineUserSession(UserSessionModel userSession);
    UserSessionModel getOfflineUserSession(RealmModel realm, String userSessionId);

    /** Removes the attached clientSessions as well **/
    void removeOfflineUserSession(RealmModel realm, UserSessionModel userSession);

    /** Will automatically attach newly created offline client session to the offlineUserSession **/
    AuthenticatedClientSessionModel createOfflineClientSession(AuthenticatedClientSessionModel clientSession, UserSessionModel offlineUserSession);

    /**
     * Obtains the offline user sessions associated with the specified user.
     *
     * @param realm a reference to the realm.
     * @param user the user whose offline sessions are being searched.
     * @return a non-null {@link Stream} of offline user sessions.
     */
    Stream<UserSessionModel> getOfflineUserSessionsStream(RealmModel realm, UserModel user);

    /**
     * Obtains the offline user sessions associated with the user that matches the specified {@code brokerUserId}.
     *
     * @param realm a reference to the realm.
     * @param brokerUserId the id of the broker user whose sessions are being searched.
     * @return a non-null {@link Stream} of offline user sessions.
     */
    Stream<UserSessionModel> getOfflineUserSessionByBrokerUserIdStream(RealmModel realm, String brokerUserId);

    long getOfflineSessionsCount(RealmModel realm, ClientModel client);

    void close();

    int getStartupTime(RealmModel realm);

    default void migrate(String modelVersion) {
    }

    /**
     * Returns the {@link UserSessionModel} if the user session with ID {@code userSessionId} exist, and it has an
     * {@link AuthenticatedClientSessionModel} from a {@link ClientModel} with ID {@code clientUUID}.
     * <p>
     * If the {@link AuthenticatedClientSessionModel} from the client or the {@link UserSessionModel} does not exist,
     * this method returns {@code null}.
     *
     * @param realm         The {@link RealmModel} where the session belongs to.
     * @param userSessionId The ID of the {@link UserSessionModel}.
     * @param offline       If {@code true}, it fetches an offline session and, if {@code false}, an online session.
     * @param clientUUID    The {@link ClientModel#getId()}.
     * @return The {@link UserSessionModel} if it has a session from the {@code clientUUID}.
     */
    default UserSessionModel getUserSessionIfClientExists(RealmModel realm, String userSessionId, boolean offline, String clientUUID) {
        return getUserSessionWithPredicate(realm, userSessionId, offline, userSession -> userSession.getAuthenticatedClientSessionByClient(clientUUID) != null);
    }

    /**
     * Stream all the regular sessions in the realm.
     * <p>
     * The returned {@link UserSessionModel} instances are immutable. More precisely, the entity is not tracked by the transaction and any
     * modification may throw an {@link UnsupportedOperationException}.
     *
     * @param realm The {@link RealmModel} instance.
     * @return A {@link Stream} for all the sessions in the realm.
     */
    default Stream<UserSessionModel> readOnlyStreamUserSessions(RealmModel realm) {
        return getActiveClientSessionStats(realm, false)
                .keySet()
                .stream()
                .map(realm::getClientById)
                .flatMap((client) -> readOnlyStreamUserSessions(realm, client, -1, -1));
    }

    /**
     * Stream all the offline sessions in the realm.
     * <p>
     * The returned {@link UserSessionModel} instances are immutable. More precisely, the entity is not tracked by the transaction and any
     * modification may throw an {@link UnsupportedOperationException}.
     *
     * @param realm The {@link RealmModel} instance.
     * @return A {@link Stream} for all the sessions in the realm.
     */
    default Stream<UserSessionModel> readOnlyStreamOfflineUserSessions(RealmModel realm) {
        return getActiveClientSessionStats(realm, true)
                .keySet()
                .stream()
                .map(realm::getClientById)
                .flatMap((client) -> readOnlyStreamOfflineUserSessions(realm, client, -1, -1));
    }

    /**
     * Stream all the regular sessions belonging to the realm and having a client session from the client.
     * <p>
     * The returned {@link UserSessionModel} instances are immutable. More precisely, the entity is not tracked by the
     * transaction and any modification may throw an {@link UnsupportedOperationException}.
     * <p>
     * The {@code skip} and {@code maxResults} parameters control how many sessions should be streamed. A negative value
     * for either parameter is ignored (no skip/limit applied). If {@code maxResults} is zero, an empty stream is
     * returned.
     *
     * @param realm      The {@link RealmModel} instance.
     * @param client     The {@link ClientModel} instance.
     * @param skip       The number of leading elements to skip.
     * @param maxResults The number of elements the stream should be limited to.
     * @return A {@link Stream} for all the sessions matching the parameters.
     */
    Stream<UserSessionModel> readOnlyStreamUserSessions(RealmModel realm, ClientModel client, int skip, int maxResults);

    /**
     * Stream all the offline sessions belonging to the realm and having a client session from the client.
     * <p>
     * The returned {@link UserSessionModel} instances are immutable. More precisely, the entity is not tracked by the
     * transaction and any modification may throw an {@link UnsupportedOperationException}.
     * <p>
     * The {@code skip} and {@code maxResults} parameters control how many sessions should be streamed. A negative value
     * for either parameter is ignored (no skip/limit applied). If {@code maxResults} is zero, an empty stream is
     * returned.
     *
     * @param realm      The {@link RealmModel} instance.
     * @param client     The {@link ClientModel} instance.
     * @param skip       The number of leading elements to skip.
     * @param maxResults The number of elements the stream should be limited to.
     * @return A {@link Stream} for all the sessions matching the parameters.
     */
    Stream<UserSessionModel> readOnlyStreamOfflineUserSessions(RealmModel realm, ClientModel client, int skip, int maxResults);
}
