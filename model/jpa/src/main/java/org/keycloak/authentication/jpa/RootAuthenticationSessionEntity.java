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

package org.keycloak.authentication.jpa;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.MapKey;
import jakarta.persistence.NamedQueries;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.NamedStatement;
import jakarta.persistence.NamedStatements;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.keycloak.connections.jpa.AsynchronousCommitAllowed;

import org.hibernate.annotations.DynamicUpdate;

@NamedQueries({
        @NamedQuery(
                name = "findExpiredRootAuthSessionIdsByRealm",
                query = "SELECT sess.id, sess.timestamp FROM RootAuthenticationSessionEntity sess" +
                        " WHERE sess.realmId = :realmId AND sess.sessionBucket = :sessionBucket AND sess.timestampCoarse < :timestampCoarse"
        ),
        @NamedQuery(
                name = "findAnyRootAuthSessionIdByRealm",
                query = "SELECT sess.id FROM RootAuthenticationSessionEntity sess WHERE sess.realmId = :realmId"
        )
})
@NamedStatements({
        @NamedStatement(
                name = "deleteRootAuthSessionByRealm",
                statement= "DELETE FROM RootAuthenticationSessionEntity sess" +
                        " WHERE sess.realmId = :realmId"),
        @NamedStatement(
            name = "deleteRootAuthSessionsByUser",
            statement= "DELETE FROM RootAuthenticationSessionEntity sess" +
                " WHERE sess.realmId = :realmId" +
                " AND (:rootSessionIdToKeep IS NULL OR sess.id <> :rootSessionIdToKeep)" +
                " AND EXISTS (" +
                " SELECT auth.tabId FROM AuthenticationSessionEntity auth" +
                " WHERE auth.rootAuthenticationSession = sess AND auth.authUserId = :userId" +
                " )"
        ),
        @NamedStatement(
                name = "deleteExpiredRootAuthSessionByIds",
                statement= "DELETE FROM RootAuthenticationSessionEntity e WHERE e.id IN :ids AND e.timestamp < :timestamp"
        ),
        @NamedStatement(
                name = "insertRootAuthSessionIfAbsent",
                statement= "insert into RootAuthenticationSessionEntity (id, realmId, timestamp, createdOn, sessionBucket, timestampCoarse, version)" +
                        " values (:id, :realmId, :timestamp, :createdOn, :sessionBucket, :timestampCoarse, 0)" +
                        " on conflict (id) do nothing"
        ),
        @NamedStatement(
                name = "setRootAuthSessionTimestampCoarseToExact",
                statement= "UPDATE RootAuthenticationSessionEntity sess" +
                        " SET sess.timestampCoarse = sess.timestamp" +
                        " WHERE sess.id IN :ids"
        )
})
@Entity
@Table(name = "ROOT_AUTH_SESSION")
@DynamicUpdate
public class RootAuthenticationSessionEntity implements AsynchronousCommitAllowed {

    static final int SESSION_BUCKET_COUNT = 64;

    @Id
    @Column(name = "ID", length = 36)
    private String id;

    @Column(name = "REALM_ID")
    private String realmId;

    @Column(name = "TIMESTAMP")
    private long timestamp;

    @Column(name = "CREATED_ON")
    private long createdOn;

    @Column(name = "SESSION_BUCKET")
    private Integer sessionBucket;

    @Column(name = "TIMESTAMP_COARSE")
    private long timestampCoarse;

    @Version
    @Column(name = "VERSION")
    private int version;

    @OneToMany(mappedBy = "rootAuthenticationSession", fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    @MapKey(name = "tabId")
    private Map<String, AuthenticationSessionEntity> authenticationSessions = new HashMap<>();

    @PrePersist
    void computeSessionBucket() {
        if (sessionBucket == null && id != null) {
            sessionBucket = Math.floorMod(id.hashCode(), SESSION_BUCKET_COUNT);
        }
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getRealmId() {
        return realmId;
    }

    public void setRealmId(String realmId) {
        this.realmId = realmId;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public long getCreatedOn() {
        return createdOn;
    }

    public void setCreatedOn(long createdOn) {
        this.createdOn = createdOn;
    }

    public Integer getSessionBucket() {
        return sessionBucket;
    }

    public void setSessionBucket(Integer sessionBucket) {
        this.sessionBucket = sessionBucket;
    }

    public long getTimestampCoarse() {
        return timestampCoarse;
    }

    public void setTimestampCoarse(long timestampCoarse) {
        this.timestampCoarse = timestampCoarse;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public Map<String, AuthenticationSessionEntity> getAuthenticationSessions() {
        return authenticationSessions;
    }

    public void setAuthenticationSessions(Map<String, AuthenticationSessionEntity> authenticationSessions) {
        this.authenticationSessions = authenticationSessions;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RootAuthenticationSessionEntity that)) return false;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return id != null ? id.hashCode() : 0;
    }

    @Override
    public String toString() {
        return String.format("RootAuthenticationSessionEntity [ id=%s, realm=%s ]", id, realmId);
    }
}
