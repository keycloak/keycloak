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

package org.keycloak.storage.ldap.mappers.membership.group;

import java.util.Set;

import org.keycloak.storage.ldap.idm.model.LDAPDn;

import org.junit.Assert;
import org.junit.Test;

/**
 * Tests for {@link GroupLDAPStorageMapper#isNonGroupMemberInSharedContainer}.
 */
public class GroupLDAPStorageMapperTest {

    private static LDAPDn dn(String dn) {
        return LDAPDn.fromString(dn);
    }

    @Test
    public void userInSharedContainerIsNotAGroup() {
        LDAPDn container = dn("CN=Users,DC=samdom,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Domain Admins,CN=Users,DC=samdom,DC=example,DC=com"));

        Assert.assertTrue(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Administrator,CN=Users,DC=samdom,DC=example,DC=com"), groups, container, container));
    }

    @Test
    public void knownGroupInSharedContainerStaysAGroup() {
        LDAPDn container = dn("CN=Users,DC=samdom,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Domain Admins,CN=Users,DC=samdom,DC=example,DC=com"));

        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Domain Admins,CN=Users,DC=samdom,DC=example,DC=com"), groups, container, container));
    }

    @Test
    public void knownGroupMatchIgnoresDnLetterCase() {
        LDAPDn container = dn("CN=Users,DC=samdom,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Domain Admins,CN=Users,DC=samdom,DC=example,DC=com"));

        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("cn=domain admins,cn=users,dc=SAMDOM,dc=example,dc=com"), groups, container, container));
    }

    @Test
    public void usersDnUnderGroupsDn() {
        LDAPDn groupsDn = dn("DC=example,DC=com");
        LDAPDn usersDn = dn("OU=People,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Admins,DC=example,DC=com"));

        Assert.assertTrue(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("UID=joe,OU=People,DC=example,DC=com"), groups, usersDn, groupsDn));
        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Admins,DC=example,DC=com"), groups, usersDn, groupsDn));
        // a missing group outside the users DN must still be reported
        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Missing,DC=example,DC=com"), groups, usersDn, groupsDn));
    }

    @Test
    public void separateContainers() {
        LDAPDn groupsDn = dn("OU=Groups,DC=example,DC=com");
        LDAPDn usersDn = dn("OU=People,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Admins,OU=Groups,DC=example,DC=com"));

        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Missing,OU=Groups,DC=example,DC=com"), groups, usersDn, groupsDn));
        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("UID=joe,OU=People,DC=example,DC=com"), groups, usersDn, groupsDn));
    }

    @Test
    public void groupsDnUnderBroadUsersDn() {
        LDAPDn usersDn = dn("DC=example,DC=com");
        LDAPDn groupsDn = dn("OU=Groups,DC=example,DC=com");
        Set<LDAPDn> groups = Set.of(dn("CN=Admins,OU=Groups,DC=example,DC=com"));

        // the users DN does not lie within the groups DN, so no member is treated as a user
        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Missing,OU=Groups,DC=example,DC=com"), groups, usersDn, groupsDn));
        Assert.assertFalse(GroupLDAPStorageMapper.isNonGroupMemberInSharedContainer(
                dn("CN=Admins,OU=Groups,DC=example,DC=com"), groups, usersDn, groupsDn));
    }
}
