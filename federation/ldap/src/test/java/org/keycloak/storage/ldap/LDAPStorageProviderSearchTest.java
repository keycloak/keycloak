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

package org.keycloak.storage.ldap;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.ModelException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.UserModelDelegate;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.idm.store.ldap.LDAPIdentityStore;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests how a user search treats an LDAP user that another request imported while the search was running.
 */
public class LDAPStorageProviderSearchTest {

    private static final String PROVIDER_ID = "ldap-provider";
    private static final String LDAP_UUID = "5f2c1d0e-0000-4000-8000-000000000001";

    private UserModel localUser;
    private UserModel importResult;
    private Iterator<UserModel> localLookups;
    private ModelException localLookupFailure;
    private final UserModel proxied = new UserModelDelegate(null);
    private LDAPStorageProvider provider;
    private LDAPObject ldapUser;

    @Before
    public void setUp() {
        MultivaluedHashMap<String, String> config = new MultivaluedHashMap<>();
        config.add(LDAPConstants.USERNAME_LDAP_ATTRIBUTE, LDAPConstants.UID);
        config.add(LDAPConstants.UUID_LDAP_ATTRIBUTE, LDAPConstants.ENTRY_UUID);
        ComponentModel model = new ComponentModel();
        model.setId(PROVIDER_ID);
        model.setConfig(config);
        LDAPIdentityStore store = new LDAPIdentityStore(null, new LDAPConfig(config));

        provider = new LDAPStorageProvider(null, null, model, store) {
            @Override
            protected UserModel importUserFromLDAP(KeycloakSession session, RealmModel realm, LDAPObject ldapObject, ImportType importType) {
                Assert.assertEquals(ImportType.NOT_FORCED_RETURN_NULL, importType);
                return importResult;
            }

            @Override
            protected UserModel getLocalUserByUsername(RealmModel realm, String username) {
                Assert.assertEquals("jdoe", username);
                if (localLookupFailure != null) {
                    throw localLookupFailure;
                }
                return localLookups != null ? localLookups.next() : localUser;
            }

            @Override
            protected Stream<LDAPObject> searchLDAP(RealmModel realm, String search, Integer firstResult, Integer maxResults) {
                return Stream.of(ldapUser);
            }

            @Override
            protected UserModel proxy(RealmModel realm, UserModel local, LDAPObject ldapObject, boolean newUser) {
                Assert.assertSame(localUser, local);
                return proxied;
            }
        };

        ldapUser = new LDAPObject();
        ldapUser.setUuid(LDAP_UUID);
        ldapUser.setSingleAttribute(LDAPConstants.UID, "JDoe");
    }

    private static UserModel userWithLdapId(String ldapId) {
        return userWithLdapId(ldapId, PROVIDER_ID);
    }

    private static UserModel userWithLdapId(String ldapId, String federationLink) {
        return new UserModelDelegate(null) {
            @Override
            public String getFederationLink() {
                return federationLink;
            }

            @Override
            public String getFirstAttribute(String name) {
                return LDAPConstants.LDAP_ID.equals(name) ? ldapId : null;
            }
        };
    }

    @Test
    public void testImportedUserIsReturnedAsIs() {
        importResult = userWithLdapId(LDAP_UUID);
        Assert.assertSame(importResult, provider.importUserForSearch(null, ldapUser));
    }

    @Test
    public void testUserImportedConcurrentlyIsNotDropped() {
        // the import finds a local user and returns null, but the user was not there when the search filtered local users
        importResult = null;
        localUser = userWithLdapId(LDAP_UUID);
        Assert.assertSame(proxied, provider.importUserForSearch(null, ldapUser));
    }

    @Test
    public void testSearchReturnsUserImportedBetweenFilterAndImport() {
        // first lookup is the filter of local users, the second one is the fallback after the import returned null
        importResult = null;
        localUser = userWithLdapId(LDAP_UUID);
        localLookups = Stream.of(null, localUser).iterator();
        List<UserModel> result = provider.searchForUserStream(null, Map.of(UserModel.SEARCH, "jdoe"), 0, 10).collect(Collectors.toList());
        Assert.assertEquals(1, result.size());
        Assert.assertSame(proxied, result.get(0));
    }

    @Test
    public void testSearchReturnsNothingWhenUserStaysMissing() {
        importResult = null;
        localLookups = Stream.<UserModel>of(null, null).iterator();
        List<UserModel> result = provider.searchForUserStream(null, Map.of(UserModel.SEARCH, "jdoe"), 0, 10).collect(Collectors.toList());
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void testNullWhenNoLocalUserExists() {
        // the import was skipped for another reason, for example a duplicate that was cleaned up
        importResult = null;
        localUser = null;
        Assert.assertNull(provider.importUserForSearch(null, ldapUser));
    }

    @Test
    public void testNullWhenLocalUserBelongsToAnotherProvider() {
        // same directory-scoped id, but the user was imported by a different LDAP provider
        importResult = null;
        localUser = userWithLdapId(LDAP_UUID, "another-provider");
        Assert.assertTrue("a user of another provider must not be returned", provider.importUserForSearch(null, ldapUser) == null);
    }

    @Test
    public void testLocalLookupFailureIsPropagated() {
        // a failed local lookup may leave the transaction rollback-only, the search must fail instead of listing incompletely
        importResult = null;
        localLookupFailure = new ModelException("lookup failed");
        Assert.assertThrows(ModelException.class, () -> provider.importUserForSearch(null, ldapUser));
    }

    @Test
    public void testNullWhenLocalUserIsLinkedToAnotherLdapEntry() {
        importResult = null;
        localUser = userWithLdapId("another-uuid");
        Assert.assertNull(provider.importUserForSearch(null, ldapUser));
    }
}
