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

import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.UserModelDelegate;
import org.keycloak.storage.ldap.LDAPConfig;
import org.keycloak.storage.ldap.LDAPStorageProvider;
import org.keycloak.storage.ldap.idm.model.LDAPObject;
import org.keycloak.storage.ldap.idm.store.ldap.LDAPIdentityStore;

import org.junit.Assert;
import org.junit.Test;

/**
 * Mapper-level tests for {@link UserAttributeLDAPStorageMapper}.
 */
public class UserAttributeLDAPStorageMapperTest {

    @Test
    public void testAlwaysReadEmailAndUsernameFromLdap() {
        Assert.assertEquals("user@new.com", proxyAlwaysRead(UserModel.EMAIL, "mail", "user@new.com").getEmail());
        Assert.assertEquals("newuser", proxyAlwaysRead(UserModel.USERNAME, "uid", "newuser").getUsername());
    }

    private UserModel proxyAlwaysRead(String userModelAttribute, String ldapAttribute, String ldapValue) {
        LDAPIdentityStore ldapIdentityStore = new LDAPIdentityStore(null, new LDAPConfig(new MultivaluedHashMap<>()));
        LDAPStorageProvider ldapProvider = new LDAPStorageProvider(null, null, new ComponentModel(), ldapIdentityStore);

        ComponentModel mapperModel = new ComponentModel();
        mapperModel.getConfig().putSingle(UserAttributeLDAPStorageMapper.USER_MODEL_ATTRIBUTE, userModelAttribute);
        mapperModel.getConfig().putSingle(UserAttributeLDAPStorageMapper.LDAP_ATTRIBUTE, ldapAttribute);
        mapperModel.getConfig().putSingle(UserAttributeLDAPStorageMapper.ALWAYS_READ_VALUE_FROM_LDAP, "true");
        mapperModel.getConfig().putSingle(UserAttributeLDAPStorageMapper.READ_ONLY, "true");

        LDAPObject ldapUser = new LDAPObject();
        ldapUser.setSingleAttribute(ldapAttribute, ldapValue);

        UserModel delegate = new UserModelDelegate(null) {
            @Override
            public String getEmail() {
                return "user@old.com";
            }

            @Override
            public String getUsername() {
                return "olduser";
            }
        };
        return new UserAttributeLDAPStorageMapper(mapperModel, ldapProvider).proxy(ldapUser, delegate, null);
    }
}
