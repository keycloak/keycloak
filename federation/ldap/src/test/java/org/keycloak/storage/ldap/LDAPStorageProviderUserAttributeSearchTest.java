/*
 * Copyright 2027 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.storage.ldap;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.ModelException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.UserModelDelegate;
import org.keycloak.storage.ldap.idm.model.LDAPDn;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.idm.store.ldap.LDAPIdentityStore;

import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.Assert.assertThrows;

/**
 * Tests that attribute-based LDAP user lookup matches an existing local user only when both the federation link
 * and the stored LDAP unique identifier match the resolved LDAP entry.
 */
public class LDAPStorageProviderUserAttributeSearchTest {

    private static final String PROVIDER_ID = "ldap-provider";
    private static final String LDAP_UUID_1 = "5f2c1d0e-0000-4000-8000-000000000001";
    private static final String LDAP_UUID_2 = "5f2c1d0e-0000-4000-8000-000000000002";

    private UserModel localUser;
    private UserModel importResult;
    private List<LDAPObject> queryResults;
    private List<LDAPObject> proxiedLdapObjects;
    private AtomicBoolean importCalled;
    private final UserModel proxied = userWithLdapId("proxied-user", null, null);
    private LDAPStorageProvider provider;

    @Before
    public void setUp() {
        MultivaluedHashMap<String, String> config = new MultivaluedHashMap<>();
        config.add(LDAPConstants.USERNAME_LDAP_ATTRIBUTE, LDAPConstants.UID);
        config.add(LDAPConstants.UUID_LDAP_ATTRIBUTE, LDAPConstants.ENTRY_UUID);
        ComponentModel model = new ComponentModel();
        model.setId(PROVIDER_ID);
        model.setName("ldap-test");
        model.setConfig(config);
        LDAPIdentityStore store = new LDAPIdentityStore(null, new LDAPConfig(config));

        proxiedLdapObjects = new ArrayList<>();
        importCalled = new AtomicBoolean();

        provider = new LDAPStorageProvider(null, null, model, store) {
            @Override
            protected List<LDAPObject> queryLDAPByUserAttribute(RealmModel realm, String attrName, String attrValue) {
                return queryResults;
            }

            @Override
            protected UserModel getLocalUserByUsername(RealmModel realm, String username) {
                assertThat(username, is("alice"));
                return localUser;
            }

            @Override
            protected UserModel importUserFromLDAP(KeycloakSession session, RealmModel realm, LDAPObject ldapObject, ImportType importType) {
                assertThat(importType, is(ImportType.FORCED));
                importCalled.set(true);
                return importResult;
            }

            @Override
            protected UserModel proxy(RealmModel realm, UserModel local, LDAPObject ldapObject, boolean newUser) {
                assertThat(local, is(sameInstance(localUser)));
                assertThat(newUser, is(false));
                proxiedLdapObjects.add(ldapObject);
                return proxied;
            }
        };
    }

    private static LDAPObject ldapEntry(String uuid, String dn) {
        LDAPObject entry = new LDAPObject();
        entry.setUuid(uuid);
        entry.setDn(LDAPDn.fromString(dn));
        entry.setSingleAttribute(LDAPConstants.UID, "Alice");
        return entry;
    }

    private static UserModel userWithLdapId(String id, String ldapId, String federationLink) {
        return new UserModelDelegate(null) {
            @Override
            public String getId() {
                return id;
            }

            @Override
            public String getFederationLink() {
                return federationLink;
            }

            @Override
            public String getFirstAttribute(String name) {
                return LDAPConstants.LDAP_ID.equals(name) ? ldapId : null;
            }

            @Override
            public int hashCode() {
                return id.hashCode();
            }

            @Override
            public boolean equals(Object obj) {
                return this == obj;
            }

            @Override
            public String toString() {
                return "UserModel(" + id + ")";
            }
        };
    }

    @Test
    public void testReturnsProxiedUserWhenFederationLinkAndLdapIdMatch() {
        LDAPObject matchingEntry = ldapEntry(LDAP_UUID_1, "uid=alice,ou=a,dc=example,dc=org");
        queryResults = List.of(matchingEntry);
        localUser = userWithLdapId("local-alice", LDAP_UUID_1, PROVIDER_ID);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-a").toList();

        assertThat(result, contains(proxied));
        assertThat(proxiedLdapObjects, contains(matchingEntry));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testReturnsEmptyWhenSameProviderHasDifferentLdapId() {
        queryResults = List.of(ldapEntry(LDAP_UUID_2, "uid=alice,ou=b,dc=example,dc=org"));
        localUser = userWithLdapId("local-alice", LDAP_UUID_1, PROVIDER_ID);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-b").toList();

        assertThat(result, is(empty()));
        assertThat(proxiedLdapObjects, is(empty()));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testReturnsEmptyWhenLocalUserHasNoLdapId() {
        queryResults = List.of(ldapEntry(LDAP_UUID_2, "uid=alice,ou=b,dc=example,dc=org"));
        localUser = userWithLdapId("local-alice", null, PROVIDER_ID);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-b").toList();

        assertThat(result, is(empty()));
        assertThat(proxiedLdapObjects, is(empty()));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testThrowsModelExceptionWhenLdapEntryHasNoUuid() {
        queryResults = List.of(ldapEntry(null, "uid=alice,ou=b,dc=example,dc=org"));
        localUser = userWithLdapId("local-alice", null, PROVIDER_ID);

        assertThrows(ModelException.class,
                () -> provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-b").toList());
        assertThat(proxiedLdapObjects, is(empty()));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testFiltersOutMismatchedEntryAndReturnsMatchingEntry() {
        LDAPObject mismatchedEntry = ldapEntry(LDAP_UUID_2, "uid=alice,ou=b,dc=example,dc=org");
        LDAPObject matchingEntry = ldapEntry(LDAP_UUID_1, "uid=alice,ou=a,dc=example,dc=org");
        queryResults = List.of(mismatchedEntry, matchingEntry);
        localUser = userWithLdapId("local-alice", LDAP_UUID_1, PROVIDER_ID);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-shared").toList();

        assertThat(result, contains(proxied));
        assertThat(proxiedLdapObjects, contains(matchingEntry));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testReturnsEmptyWhenLocalUserBelongsToAnotherProvider() {
        queryResults = List.of(ldapEntry(LDAP_UUID_1, "uid=alice,ou=a,dc=example,dc=org"));
        localUser = userWithLdapId("local-alice", LDAP_UUID_1, "another-provider");

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-a").toList();

        assertThat(result, is(empty()));
        assertThat(proxiedLdapObjects, is(empty()));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testReturnsEmptyWhenLocalUserIsUnlinked() {
        queryResults = List.of(ldapEntry(LDAP_UUID_1, "uid=alice,ou=a,dc=example,dc=org"));
        localUser = userWithLdapId("local-alice", LDAP_UUID_1, null);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-a").toList();

        assertThat(result, is(empty()));
        assertThat(proxiedLdapObjects, is(empty()));
        assertThat(importCalled.get(), is(false));
    }

    @Test
    public void testImportsUserWhenNoLocalUserExists() {
        queryResults = List.of(ldapEntry(LDAP_UUID_1, "uid=alice,ou=a,dc=example,dc=org"));
        localUser = null;
        importResult = userWithLdapId("imported-alice", LDAP_UUID_1, PROVIDER_ID);

        List<UserModel> result = provider.searchForUserByUserAttributeStream(null, "userCertificate", "cert-a").toList();

        assertThat(result, contains(importResult));
        assertThat(importCalled.get(), is(true));
        assertThat(proxiedLdapObjects, is(empty()));
    }
}
