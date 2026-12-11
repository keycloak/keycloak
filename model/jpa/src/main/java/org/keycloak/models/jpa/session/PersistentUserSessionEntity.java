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

package org.keycloak.models.jpa.session;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.NamedQueries;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.keycloak.connections.jpa.AsynchronousCommitAllowed;
import org.keycloak.storage.jpa.KeyUtils;

import org.hibernate.annotations.DynamicUpdate;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@NamedQueries({
        @NamedQuery(name="deleteUserSessionsByRealm", query="delete from PersistentUserSessionEntity sess where sess.realmId = :realmId"),
        @NamedQuery(name="deleteUserSessionsByUser", query="delete from PersistentUserSessionEntity sess where sess.userId = :userId"),
        // The query "deleteExpiredUserSessions" is deprecated (since 26.5) and may be removed in the future.
        @NamedQuery(name="deleteExpiredUserSessions", query="delete from PersistentUserSessionEntity sess where sess.realmId = :realmId AND sess.offline = :offline AND sess.lastSessionRefresh < :lastSessionRefresh"),
        @NamedQuery(name="deleteUserSessions", query="delete from PersistentUserSessionEntity sess where sess.offline = :offline AND sess.userSessionId IN (:userSessionIds)"),
        // The query "findExpiredUserSessions" is deprecated (since 26.5) and may be removed in the future.
        @NamedQuery(name="findExpiredUserSessions", query="select sess.userSessionId, sess.userId from PersistentUserSessionEntity sess where sess.realmId = :realmId AND sess.offline = :offline AND sess.lastSessionRefresh < :lastSessionRefresh"),
        @NamedQuery(name="updateUserSessionLastSessionRefresh", query="update PersistentUserSessionEntity sess set lastSessionRefresh = :lastSessionRefresh," +
                " lastSessionRefreshCoarse = FLOOR((:lastSessionRefresh - MOD(sess.createdOn, :granularity)) / :granularity) * :granularity + MOD(sess.createdOn, :granularity)" +
                " where sess.realmId = :realmId AND sess.offline = :offline AND sess.userSessionId IN (:userSessionIds)"),
        @NamedQuery(name="findUserSessionsCount", query="select count(sess) from PersistentUserSessionEntity sess where sess.offline = :offline"),
        // The query "findUserSession" is deprecated (since 26.7) and may be removed in the future.
        @NamedQuery(name="findUserSession", query="select sess from PersistentUserSessionEntity sess where sess.offline = :offline" +
                " AND sess.userSessionId = :userSessionId AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh"),
        @NamedQuery(name="findUserSessionsByUserId", query="select sess from PersistentUserSessionEntity sess where sess.offline = :offline" +
                " AND sess.realmId = :realmId AND sess.userId = :userId AND sess.lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name="findUserSessionsByBrokerSessionId", query="select sess from PersistentUserSessionEntity sess where sess.brokerSessionId = :brokerSessionId" +
                " AND sess.realmId = :realmId AND sess.offline = :offline AND lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name="findUserSessionsByClientId", query="SELECT sess FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                " ON sess.userSessionId = clientSess.userSessionId AND sess.offline = clientSess.offline AND clientSess.clientId = :clientId WHERE sess.offline = :offline " +
                " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name="findUserSessionsByExternalClientId", query="SELECT sess FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                " ON sess.userSessionId = clientSess.userSessionId AND clientSess.clientStorageProvider = :clientStorageProvider AND sess.offline = clientSess.offline AND clientSess.externalClientId = :externalClientId WHERE sess.offline = :offline " +
                " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionAndDataWithNullRememberMe",
                query = "SELECT sess.userSessionId, sess.userId, sess.data" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = :offline AND sess.rememberMe IS NULL"),
        @NamedQuery(name = "updateUserSessionRememberMeColumn",
                query = "UPDATE PersistentUserSessionEntity sess" +
                        " SET sess.rememberMe = :rememberMe" +
                        " WHERE sess.offline = :offline AND sess.userSessionId IN (:userSessionIds)"),
        @NamedQuery(name = "findExpiredOfflineUserSessionsLastRefresh",
                query = "SELECT sess.userSessionId, sess.userId, sess.lastSessionRefresh" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = '1' AND sess.rememberMe = :rememberMe AND sess.sessionBucket = :sessionBucket AND sess.lastSessionRefreshCoarse < :lastSessionRefreshCoarse"),
        @NamedQuery(name = "findExpiredOfflineUserSessionsCreatedOn",
                query = "SELECT sess.userSessionId, sess.userId" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = '1' AND sess.rememberMe = :rememberMe AND sess.sessionBucket = :sessionBucket AND sess.createdOn < :createdOn"),
        @NamedQuery(name = "setLastSessionRefreshCoarseToExact",
                query = "UPDATE PersistentUserSessionEntity sess" +
                        " SET sess.lastSessionRefreshCoarse = sess.lastSessionRefresh" +
                        " WHERE sess.offline = :offline AND sess.userSessionId IN (:userSessionIds)"),
        @NamedQuery(name = "findExpiredRegularUserSessionsLastRefresh",
                query = "SELECT sess.userSessionId, sess.userId, sess.lastSessionRefresh" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = '0' AND sess.rememberMe = :rememberMe AND sess.sessionBucket = :sessionBucket AND sess.lastSessionRefreshCoarse < :lastSessionRefreshCoarse"),
        @NamedQuery(name = "findExpiredRegularUserSessionsCreatedOn",
                query = "SELECT sess.userSessionId, sess.userId" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = '0' AND sess.rememberMe = :rememberMe AND sess.sessionBucket = :sessionBucket AND sess.createdOn < :createdOn"),
        @NamedQuery(name = "findAnyUserSessionIdByRealm",
                query = "SELECT sess.userSessionId FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = :offline"),
        @NamedQuery(name = "findInvalidRegularUserSessions",
                query = "SELECT sess.userSessionId, sess.userId" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = '0' AND sess.rememberMe = true"),
        @NamedQuery(name = "findUserSessionsByRealmAndTypeReadOnly",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = :offline AND sess.lastSessionRefresh >= :lastSessionRefresh" +
                        " ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionsByRealmAndTypeReadOnlyAfter",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.offline = :offline AND sess.lastSessionRefresh >= :lastSessionRefresh" +
                        " AND sess.userSessionId > :lastSessionId" +
                        " ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionsByClientIdReadOnly",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                        " ON sess.userSessionId = clientSess.userSessionId AND sess.offline = clientSess.offline AND clientSess.clientId = :clientId WHERE sess.offline = :offline " +
                        " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionsByClientIdReadOnlyAfter",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                        " ON sess.userSessionId = clientSess.userSessionId AND sess.offline = clientSess.offline AND clientSess.clientId = :clientId WHERE sess.offline = :offline " +
                        " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh AND sess.userSessionId > :lastSessionId ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionsByExternalClientIdReadOnly",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                        " ON sess.userSessionId = clientSess.userSessionId AND clientSess.clientStorageProvider = :clientStorageProvider AND sess.offline = clientSess.offline AND clientSess.externalClientId = :externalClientId WHERE sess.offline = :offline " +
                        " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh ORDER BY sess.userSessionId"),
        @NamedQuery(name = "findUserSessionsByExternalClientIdReadOnlyAfter",
                query = "SELECT new org.keycloak.models.jpa.session.ImmutablePersistentUserSessionEntity(sess.userSessionId, sess.realmId, sess.userId, sess.createdOn, sess.lastSessionRefresh, sess.brokerSessionId, sess.offline, sess.data, sess.rememberMe)" +
                        " FROM PersistentUserSessionEntity sess INNER JOIN PersistentClientSessionEntity clientSess " +
                        " ON sess.userSessionId = clientSess.userSessionId AND clientSess.clientStorageProvider = :clientStorageProvider AND sess.offline = clientSess.offline AND clientSess.externalClientId = :externalClientId WHERE sess.offline = :offline " +
                        " AND sess.realmId = :realmId AND sess.lastSessionRefresh >= :lastSessionRefresh AND sess.userSessionId > :lastSessionId ORDER BY sess.userSessionId"),
        @NamedQuery(name="findUserAndClientSessionsByUserId", query="SELECT sess.userSessionId, cs.clientId, cs.clientStorageProvider, cs.externalClientId FROM PersistentUserSessionEntity sess" +
                " LEFT JOIN PersistentClientSessionEntity cs ON cs.userSessionId = sess.userSessionId AND cs.offline = sess.offline" +
                " WHERE sess.offline = :offline AND sess.realmId = :realmId AND sess.userId = :userId"),
})
@Table(name="OFFLINE_USER_SESSION")
@Entity
@DynamicUpdate
@IdClass(PersistentUserSessionEntity.Key.class)
public class PersistentUserSessionEntity implements AsynchronousCommitAllowed {

    // Session bucket spreads expiration index inserts across multiple leaf pages instead of one,
    // avoiding page-level latch contention (PAGELATCH_EX on MSSQL, buffer busy waits on Oracle)
    // that occurs because the expiration indexes' leading columns (REALM_ID, OFFLINE_FLAG, REMEMBER_ME)
    // are typically single-valued, funneling all inserts into the same B-tree leaf page.
    static final int SESSION_BUCKET_COUNT = 64;

    @Override
    public boolean isAsyncCommitAllowed(EntityOperationType operationType) {
        // If a session is removed via a user logout,
        // this needs to be durable to prevent a security relevant timing attack
        return operationType != EntityOperationType.DELETE;
    }

    @Id
    @Column(name="USER_SESSION_ID", length = 36)
    protected String userSessionId;

    @Column(name = "REALM_ID", length = 36)
    protected String realmId;

    @Column(name="USER_ID")
    protected String userId;

    @Column(name = "CREATED_ON")
    protected int createdOn;

    @Column(name = "LAST_SESSION_REFRESH")
    protected int lastSessionRefresh;

    @Column(name = "BROKER_SESSION_ID")
    protected String brokerSessionId;

    @Version
    @Column(name="VERSION")
    private int version;

    @Id
    @Column(name = "OFFLINE_FLAG")
    protected String offline;

    @Column(name="DATA")
    protected String data;

    @Column(name="REMEMBER_ME")
    protected Boolean rememberMe;

    @Column(name="SESSION_BUCKET")
    protected Integer sessionBucket;

    @Column(name="LAST_SESSION_REFRESH_COARSE")
    protected int lastSessionRefreshCoarse;

    @PrePersist
    void computeSessionBucket() {
        if (sessionBucket == null && userSessionId != null) {
            sessionBucket = Math.floorMod(userSessionId.hashCode(), SESSION_BUCKET_COUNT);
        }
    }

    public String getUserSessionId() {
        return userSessionId;
    }

    public void setUserSessionId(String userSessionId) {
        this.userSessionId = userSessionId;
    }

    public String getRealmId() {
        return realmId;
    }

    public void setRealmId(String realmId) {
        this.realmId = realmId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        KeyUtils.assertValidKey(userId);
        this.userId = userId;
    }

    public int getCreatedOn() {
        return createdOn;
    }

    public void setCreatedOn(int createdOn) {
        this.createdOn = createdOn;
    }

    public int getLastSessionRefresh() {
        return lastSessionRefresh;
    }

    public void setLastSessionRefresh(int lastSessionRefresh) {
        this.lastSessionRefresh = lastSessionRefresh;
    }

    public String getOffline() {
        return offline;
    }

    public void setOffline(String offline) {
        this.offline = offline;
    }

    public String getBrokerSessionId() {
        return brokerSessionId;
    }

    public void setBrokerSessionId(String brokerSessionId) {
        this.brokerSessionId = brokerSessionId;
    }

    public String getData() {
        return data;
    }

    public void setData(String data) {
        this.data = data;
    }

    public boolean isRememberMe() {
        return rememberMe == Boolean.TRUE;
    }

    public void setRememberMe(boolean rememberMe) {
        this.rememberMe = rememberMe;
    }

    public Integer getSessionBucket() {
        return sessionBucket;
    }

    public void setSessionBucket(Integer sessionBucket) {
        this.sessionBucket = sessionBucket;
    }

    public int getLastSessionRefreshCoarse() {
        return lastSessionRefreshCoarse;
    }

    public void setLastSessionRefreshCoarse(int lastSessionRefreshCoarse) {
        this.lastSessionRefreshCoarse = lastSessionRefreshCoarse;
    }

    public int getVersion() {
        return version;
    }

    public static class Key implements Serializable {

        protected String userSessionId;

        protected String offline;

        public Key() {
        }

        public Key(String userSessionId, String offline) {
            this.userSessionId = userSessionId;
            this.offline = offline;
        }

        public String getUserSessionId() {
            return userSessionId;
        }

        public String getOffline() {
            return offline;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;

            Key key = (Key) o;

            return Objects.equals(this.userSessionId, key.userSessionId) &&
                    Objects.equals(this.offline, key.offline);
        }

        @Override
        public int hashCode() {
            int result = this.userSessionId != null ? this.userSessionId.hashCode() : 0;
            result = 31 * result + (this.offline != null ? this.offline.hashCode() : 0);
            return result;
        }

        @Override
        public String toString() {
            return "PersistentUserSessionEntity$Key [" +
                   "userSessionId='" + userSessionId + '\'' +
                   ", offline='" + offline + '\'' +
                   ']';
        }
    }
}
