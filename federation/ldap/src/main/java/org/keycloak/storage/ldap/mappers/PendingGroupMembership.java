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

import javax.naming.ldap.LdapName;

import org.keycloak.models.GroupModel;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.mappers.membership.MembershipType;

/**
 * Staged LDAP group membership change flushed in {@link LDAPTransaction#commitImpl()}.
 */
public class PendingGroupMembership {

    public enum Kind {
        ADD,
        REMOVE
    }

    private final String mapperId;
    private final Kind kind;
    private final GroupModel kcGroup;
    private final LdapName groupDn;
    private final MembershipType membershipType;
    private final String membershipLdapAttribute;
    private final String membershipUserLdapAttribute;
    private final LDAPObject ldapUser;
    /** Member attribute value captured at stage time (stable if ldapUser changes before commit). */
    private final String stagedMemberValue;

    public PendingGroupMembership(
            String mapperId,
            Kind kind,
            GroupModel kcGroup,
            LdapName groupDn,
            MembershipType membershipType,
            String membershipLdapAttribute,
            String membershipUserLdapAttribute,
            LDAPObject ldapUser,
            String stagedMemberValue) {
        this.mapperId = mapperId;
        this.kind = kind;
        this.kcGroup = kcGroup;
        this.groupDn = groupDn;
        this.membershipType = membershipType;
        this.membershipLdapAttribute = membershipLdapAttribute;
        this.membershipUserLdapAttribute = membershipUserLdapAttribute;
        this.ldapUser = ldapUser;
        this.stagedMemberValue = stagedMemberValue;
    }

    public String getMapperId() {
        return mapperId;
    }

    public Kind getKind() {
        return kind;
    }

    public GroupModel getKcGroup() {
        return kcGroup;
    }

    public LdapName getGroupDn() {
        return groupDn;
    }

    public MembershipType getMembershipType() {
        return membershipType;
    }

    public String getMembershipLdapAttribute() {
        return membershipLdapAttribute;
    }

    public String getMembershipUserLdapAttribute() {
        return membershipUserLdapAttribute;
    }

    public LDAPObject getLdapUser() {
        return ldapUser;
    }

    public String getStagedMemberValue() {
        return stagedMemberValue;
    }

    static String pendingKey(String mapperId, LdapName groupDn) {
        return mapperId + "|" + groupDn;
    }
}