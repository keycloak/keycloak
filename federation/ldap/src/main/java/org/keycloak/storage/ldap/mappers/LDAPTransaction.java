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

package org.keycloak.storage.ldap.mappers;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.naming.ldap.LdapName;

import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.UserCache;
import org.keycloak.storage.UserStorageUtil;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.LDAPUtils;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.mappers.membership.MembershipType;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class LDAPTransaction extends AbstractKeycloakTransaction {

    public static final Logger logger = Logger.getLogger(LDAPTransaction.class);

    private final LDAPStorageProvider ldapProvider;
    private final LDAPObject ldapUser;

    // Tracks the attributes updated in this transaction
    private final Set<String> updatedAttributes = new HashSet<>();

    private final Map<String, PendingGroupMembership> pendingGroupMemberships = new LinkedHashMap<>();

    public LDAPTransaction(LDAPStorageProvider ldapProvider, LDAPObject ldapUser) {
        this.ldapProvider = ldapProvider;
        this.ldapUser = ldapUser;
    }


    @Override
    protected void commitImpl() {
        if (logger.isTraceEnabled()) {
            logger.trace("Transaction commit! Updating LDAP attributes for object " + ldapUser.getDn() + ", attributes: " + ldapUser.getAttributes());
        }
        if (ldapUser.isWaitingForExecutionOnMandatoryAttributesComplete()) {
            throw new ModelValidationException("LDAPObject cannot be committed because some mandatory attributes are not set: "
                    + ldapUser.getMandatoryAttributeNamesRemaining());
        }

        if (!updatedAttributes.isEmpty()) {
            ldapProvider.getLdapIdentityStore().update(ldapUser);
        }

        flushPendingGroupMembershipChanges();
    }

    /**
     * Applies staged LDAP_ONLY membership changes. Used at commit and when removing a user from LDAP.
     */
    public void flushPendingGroupMembershipChanges() {
        if (pendingGroupMemberships.isEmpty()) {
            return;
        }

        for (PendingGroupMembership pending : pendingGroupMemberships.values()) {
            // addMember/deleteMember only need the group DN; identity store handles duplicate add and empty-member fallback on remove.
            if (pending.getKind() == PendingGroupMembership.Kind.ADD) {
                String memberValue = LDAPUtils.getMemberValueOfChildObject(ldapUser, pending.getMembershipType(),
                        pending.getMembershipUserLdapAttribute());
                ldapProvider.getLdapIdentityStore().addMemberToGroup(
                        pending.getGroupDn(), pending.getMembershipLdapAttribute(), memberValue);
            } else {
                ldapProvider.getLdapIdentityStore().removeMemberFromGroup(
                        pending.getGroupDn(), pending.getMembershipLdapAttribute(), pending.getStagedMemberValue());
            }
        }
        pendingGroupMemberships.clear();
        // User cache invalidation may run before this afterCompletion commit; evict again so reload sees LDAP membership.
        evictManagedUserFromCacheAfterMembershipChange();
    }

    private void evictManagedUserFromCacheAfterMembershipChange() {
        KeycloakSession session = ldapProvider.getSession();
        if (session == null) {
            return;
        }
        RealmModel realm = session.getContext().getRealm();
        if (realm == null) {
            return;
        }
        UserCache userCache = UserStorageUtil.userCache(session);
        if (userCache == null) {
            return;
        }
        ldapProvider.getUserManager().forEachManagedUser((UserModel user, LDAPTransaction tx) -> {
            if (tx == this) {
                userCache.evict(realm, user);
            }
        });
    }


    @Override
    protected void rollbackImpl() {
        logger.warn("Transaction rollback! Ignoring LDAP updates for object " + ldapUser.getDn());
        pendingGroupMemberships.clear();
    }

    public PendingGroupMembership.Kind getPendingKind(String mapperId, LdapName groupDn) {
        PendingGroupMembership pending = pendingGroupMemberships.get(PendingGroupMembership.pendingKey(mapperId, groupDn));
        return pending == null ? null : pending.getKind();
    }

    public void removePendingMembership(String mapperId, LdapName groupDn) {
        pendingGroupMemberships.remove(PendingGroupMembership.pendingKey(mapperId, groupDn));
    }

    public void clearPendingGroupAdds() {
        pendingGroupMemberships.entrySet().removeIf(
                entry -> entry.getValue().getKind() == PendingGroupMembership.Kind.ADD);
    }

    public void setPendingMembership(PendingGroupMembership pending) {
        pendingGroupMemberships.put(PendingGroupMembership.pendingKey(pending.getMapperId(), pending.getGroupDn()), pending);
    }

    public Collection<PendingGroupMembership> getPendingMemberships(String mapperId) {
        return pendingGroupMemberships.values().stream()
                .filter(p -> mapperId.equals(p.getMapperId()))
                .toList();
    }

    /**
     * Add attribute, which will be updated in LDAP in this transaction
     *
     * @param attributeName model attribute name (For example "firstName", "lastName", "street")
     */
    public void addUpdatedAttribute(String attributeName) {
        if (ldapUser.getDn() != null) {
            // only add the attribute if the ldapObject is created, it has a DN
            updatedAttributes.add(attributeName);
        }
    }

    /**
     * @param attributeName model attribute name (For example "firstName", "lastName", "street")
     * @return true if attribute was updated in this transaction
     */
    public boolean isAttributeUpdated(String attributeName) {
        return updatedAttributes.contains(attributeName);
    }

    /**
     * Add required action, which will be updated in LDAP in this transaction
     *
     * @param requiredActionName
     */
    public void addUpdatedRequiredAction(String requiredActionName) {
        updatedAttributes.add("requiredAction(" + requiredActionName + ")");
    }

    /**
     *
     * @param requiredActionName
     * @return true if requiredAction was updated in this transaction
     */
    public boolean isRequiredActionUpdated(String requiredActionName) {
        return updatedAttributes.contains("requiredAction(" + requiredActionName + ")");
    }

    /**
     * Stage a join for LDAP_ONLY group membership with 4-state coalescing (per mapper and group DN).
     */
    public void stageJoinGroup(
            String mapperId,
            GroupModel kcGroup,
            LdapName groupDn,
            MembershipType membershipType,
            String membershipLdapAttribute,
            String membershipUserLdapAttribute,
            LDAPObject ldapUser,
            boolean rawLdapMember) {
        PendingGroupMembership.Kind pending = getPendingKind(mapperId, groupDn);
        if (pending == PendingGroupMembership.Kind.REMOVE) {
            removePendingMembership(mapperId, groupDn);
            return;
        }
        if (!rawLdapMember && pending != PendingGroupMembership.Kind.ADD) {
            setPendingMembership(pendingMembership(mapperId, PendingGroupMembership.Kind.ADD, kcGroup, groupDn,
                    membershipType, membershipLdapAttribute, membershipUserLdapAttribute, ldapUser));
        }
    }

    /**
     * Stage a leave for LDAP_ONLY group membership with 4-state coalescing (per mapper and group DN).
     *
     * @return true when a pending ADD was cancelled (no LDAP flush needed)
     */
    public boolean stageLeaveGroup(
            String mapperId,
            GroupModel kcGroup,
            LdapName groupDn,
            MembershipType membershipType,
            String membershipLdapAttribute,
            String membershipUserLdapAttribute,
            LDAPObject ldapUser,
            boolean rawLdapMember) {
        PendingGroupMembership.Kind pending = getPendingKind(mapperId, groupDn);
        if (pending == PendingGroupMembership.Kind.ADD) {
            removePendingMembership(mapperId, groupDn);
            return true;
        }
        if (rawLdapMember && pending != PendingGroupMembership.Kind.REMOVE) {
            setPendingMembership(pendingMembership(mapperId, PendingGroupMembership.Kind.REMOVE, kcGroup, groupDn,
                    membershipType, membershipLdapAttribute, membershipUserLdapAttribute, ldapUser));
        }
        return false;
    }

    private static PendingGroupMembership pendingMembership(
            String mapperId,
            PendingGroupMembership.Kind kind,
            GroupModel kcGroup,
            LdapName groupDn,
            MembershipType membershipType,
            String membershipLdapAttribute,
            String membershipUserLdapAttribute,
            LDAPObject ldapUser) {
        String stagedMemberValue = LDAPUtils.getMemberValueOfChildObject(ldapUser, membershipType, membershipUserLdapAttribute);
        return new PendingGroupMembership(mapperId, kind, kcGroup, groupDn, membershipType, membershipLdapAttribute,
                membershipUserLdapAttribute, ldapUser, stagedMemberValue);
    }

}