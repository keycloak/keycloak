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

package org.keycloak.storage.ldap.mappers;

import java.util.List;
import javax.naming.ldap.LdapName;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.LDAPConstants;
import org.keycloak.storage.ldap.LDAPConfig;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.idm.model.LDAPDn;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.idm.query.internal.LDAPQuery;
import org.keycloak.storage.ldap.idm.store.ldap.LDAPIdentityStore;
import org.keycloak.storage.ldap.mappers.membership.MembershipType;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Staged LDAP_ONLY group membership behavior on {@link LDAPTransaction}.
 */
public class LDAPTransactionMembershipTest {

    private static final String MAPPER_ID = "mapper-1";
    private static final String GROUP_DN = "cn=team,ou=groups,dc=test,dc=org";
    private static final String USER_DN = "uid=alice,ou=people,dc=test,dc=org";

    private CountingIdentityStore identityStore;
    private LDAPStorageProvider ldapProvider;
    private LDAPObject ldapUser;
    private LDAPObject ldapGroup;
    private GroupModel kcGroup;

    @Before
    public void setUp() throws Exception {
        MultivaluedHashMap<String, String> cfg = new MultivaluedHashMap<>();
        cfg.add(LDAPConstants.RDN_LDAP_ATTRIBUTE, LDAPConstants.UID);
        cfg.add(LDAPConstants.USERS_DN, "ou=people,dc=test,dc=org");
        cfg.add("groupsDn", "ou=groups,dc=test,dc=org");
        LDAPConfig ldapConfig = new LDAPConfig(cfg);

        ldapGroup = new LDAPObject();
        ldapGroup.setDn(LDAPDn.fromString(GROUP_DN));
        ldapGroup.setSingleAttribute(LDAPConstants.CN, "team");
        ldapGroup.setSingleAttribute("member", "uid=dummy");

        ldapUser = new LDAPObject();
        ldapUser.setDn(LDAPDn.fromString(USER_DN));
        ldapUser.setSingleAttribute(LDAPConstants.UID, "alice");

        identityStore = new CountingIdentityStore(ldapConfig, ldapGroup);
        ComponentModel ldapComponent = new ComponentModel();
        ldapComponent.setId("ldap");
        ldapProvider = new LDAPStorageProvider(null, null, ldapComponent, identityStore);

        kcGroup = new StubGroupModel("group-id-team", "team");
    }

    @Test
    public void joinStagesUntilCommit() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        Assert.assertEquals(0, identityStore.addMemberCount);
        tx.begin();
        tx.commit();
        Assert.assertEquals(1, identityStore.addMemberCount);
    }

    @Test
    public void rollbackAfterJoinDoesNotTouchLdap() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        tx.begin();
        tx.rollback();
        Assert.assertEquals(0, identityStore.addMemberCount);
        Assert.assertEquals(0, identityStore.removeMemberCount);
    }

    @Test
    public void joinThenLeaveInSameTransactionCoalescesToZeroFlushOps() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        tx.stageLeaveGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        Assert.assertNull(tx.getPendingKind(MAPPER_ID, groupDn));
        tx.begin();
        tx.commit();
        Assert.assertEquals(0, identityStore.addMemberCount);
        Assert.assertEquals(0, identityStore.removeMemberCount);
    }

    @Test
    public void leaveThenJoinOnExistingMemberCoalescesToZeroFlushOps() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageLeaveGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, true);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, true);
        Assert.assertNull(tx.getPendingKind(MAPPER_ID, groupDn));
        tx.begin();
        tx.commit();
        Assert.assertEquals(0, identityStore.addMemberCount);
        Assert.assertEquals(0, identityStore.removeMemberCount);
    }

    @Test
    public void duplicateJoinStagesSingleAdd() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        Assert.assertEquals(1, tx.getPendingMemberships(MAPPER_ID).size());
        tx.begin();
        tx.commit();
        Assert.assertEquals(1, identityStore.addMemberCount);
    }

    @Test
    public void leaveOnExistingMemberStagesRemove() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageLeaveGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, true);
        Assert.assertEquals(0, identityStore.removeMemberCount);
        tx.begin();
        tx.commit();
        Assert.assertEquals(1, identityStore.removeMemberCount);
    }

    @Test
    public void pendingIsolatedByMapperId() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup("mapper-a", kcGroup, groupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        Assert.assertTrue(tx.getPendingMemberships("mapper-a").size() == 1);
        Assert.assertTrue(tx.getPendingMemberships("mapper-b").isEmpty());
    }

    @Test
    public void clearPendingGroupAddsDropsAddsPreservesRemovesOnCommit() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName addGroupDn = new LdapName(GROUP_DN);
        LdapName removeGroupDn = new LdapName("cn=other,ou=groups,dc=test,dc=org");
        GroupModel otherGroup = new StubGroupModel("group-id-other", "other");
        tx.stageJoinGroup(MAPPER_ID, kcGroup, addGroupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, false);
        tx.stageLeaveGroup(MAPPER_ID, otherGroup, removeGroupDn, MembershipType.DN, "member", LDAPConstants.UID, ldapUser, true);
        Assert.assertEquals(PendingGroupMembership.Kind.ADD, tx.getPendingKind(MAPPER_ID, addGroupDn));
        Assert.assertEquals(PendingGroupMembership.Kind.REMOVE, tx.getPendingKind(MAPPER_ID, removeGroupDn));
        tx.clearPendingGroupAdds();
        tx.begin();
        tx.commit();
        Assert.assertEquals(0, identityStore.addMemberCount);
        Assert.assertEquals(1, identityStore.removeMemberCount);
    }

    @Test
    public void commitAddUsesCurrentLdapUserValueAtCommit() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageJoinGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.UID, "member", LDAPConstants.UID, ldapUser, false);
        ldapUser.setSingleAttribute(LDAPConstants.UID, "alice-renamed");
        tx.begin();
        tx.commit();
        Assert.assertEquals(1, identityStore.addMemberCount);
        Assert.assertEquals("alice-renamed", identityStore.lastAddMemberValue);
    }

    @Test
    public void commitRemoveUsesStagedMemberValueAfterUserAttributeChanges() throws Exception {
        LDAPTransaction tx = new LDAPTransaction(ldapProvider, ldapUser);
        LdapName groupDn = new LdapName(GROUP_DN);
        tx.stageLeaveGroup(MAPPER_ID, kcGroup, groupDn, MembershipType.UID, "member", LDAPConstants.UID, ldapUser, true);
        ldapUser.setSingleAttribute(LDAPConstants.UID, "alice-renamed");
        tx.begin();
        tx.commit();
        Assert.assertEquals(1, identityStore.removeMemberCount);
        Assert.assertEquals("alice", identityStore.lastRemoveMemberValue);
    }

    private static final class CountingIdentityStore extends LDAPIdentityStore {
        final LDAPObject groupForObjectScope;
        int addMemberCount;
        int removeMemberCount;
        String lastAddMemberValue;
        String lastRemoveMemberValue;

        CountingIdentityStore(LDAPConfig config, LDAPObject groupForObjectScope) {
            super(null, config);
            this.groupForObjectScope = groupForObjectScope;
        }

        @Override
        public void addMemberToGroup(LdapName groupDn, String memberAttrName, String value) {
            addMemberCount++;
            lastAddMemberValue = value;
        }

        @Override
        public void removeMemberFromGroup(LdapName groupDn, String memberAttrName, String value) {
            removeMemberCount++;
            lastRemoveMemberValue = value;
        }

        @Override
        public List<LDAPObject> fetchQueryResults(LDAPQuery identityQuery) {
            return List.of(groupForObjectScope);
        }
    }
}