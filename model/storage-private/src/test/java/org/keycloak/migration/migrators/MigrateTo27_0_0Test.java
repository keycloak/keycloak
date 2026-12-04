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

package org.keycloak.migration.migrators;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.models.ClientModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.delegate.ClientModelLazyDelegate;
import org.keycloak.models.utils.RealmModelDelegate;
import org.keycloak.representations.idm.RealmRepresentation;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;

public class MigrateTo27_0_0Test {

    private final MigrateTo27_0_0 migrator = new MigrateTo27_0_0();

    @Test
    public void migrateRealmUpdatesBuiltinLoginThemes() {
        assertLoginThemeMigrated("keycloak.v2", "keycloak.v3");
        assertLoginThemeMigrated("rh-sso.v2", "keycloak.v3");
    }

    @Test
    public void migrateRealmLeavesCustomLoginTheme() {
        assertLoginThemeMigrated("my-custom-theme", "my-custom-theme");
    }

    @Test
    public void migrateRealmUpdatesBuiltinAccountThemes() {
        assertAccountThemeMigrated("keycloak", "keycloak.v4");
        assertAccountThemeMigrated("keycloak.v2", "keycloak.v4");
        assertAccountThemeMigrated("keycloak.v3", "keycloak.v4");
    }

    @Test
    public void migrateRealmLeavesCustomAccountTheme() {
        assertAccountThemeMigrated("my-custom-theme", "my-custom-theme");
    }

    @Test
    public void migrateRealmLeavesUnsetAccountTheme() {
        assertAccountThemeMigrated(null, null);
    }

    @Test
    public void migrateImportUpdatesClientLoginThemes() {
        Map<String, String> v2ClientAttrs = new HashMap<>();
        v2ClientAttrs.put("login_theme", "keycloak.v2");
        ClientModel v2Client = clientWithAttributes(v2ClientAttrs);

        Map<String, String> rhSsoClientAttrs = new HashMap<>();
        rhSsoClientAttrs.put("login_theme", "rh-sso.v2");
        ClientModel rhSsoClient = clientWithAttributes(rhSsoClientAttrs);

        Map<String, String> customClientAttrs = new HashMap<>();
        customClientAttrs.put("login_theme", "my-theme");
        ClientModel customClient = clientWithAttributes(customClientAttrs);

        RealmModel realm = realmWithClients(Stream.of(v2Client, rhSsoClient, customClient));
        migrator.migrateImport(null, realm, new RealmRepresentation(), false);

        assertThat(v2ClientAttrs.get("login_theme"), is("keycloak.v3"));
        assertThat(rhSsoClientAttrs.get("login_theme"), is("keycloak.v3"));
        assertThat(customClientAttrs.get("login_theme"), is("my-theme"));
    }

    @Test
    public void migrateImportUpdatesLoginAndAccountThemes() {
        RealmModel realm = realmWithThemes("keycloak.v2", "keycloak.v3");
        migrator.migrateImport(null, realm, new RealmRepresentation(), false);
        assertThat(realm.getLoginTheme(), is("keycloak.v3"));
        assertThat(realm.getAccountTheme(), is("keycloak.v4"));
    }

    @Test
    public void migrateEventTypesEmpty() {
        migrateEventTypes(Set.of(), Set.of());
    }

    @Test
    public void migrateEventTypesNotPresent() {
        migrateEventTypes(Set.of("LOGIN", "LOGIN_ERROR"), Set.of("LOGIN", "LOGIN_ERROR"));
    }

    @Test
    public void migrateEventTypesAll() {
        migrateEventTypes(Set.of("VALIDATE_ACCESS_TOKEN", "VALIDATE_ACCESS_TOKEN_ERROR", "UPDATE_PASSWORD",
                "UPDATE_PASSWORD_ERROR", "UPDATE_TOTP", "UPDATE_TOTP_ERROR", "REMOVE_TOTP", "REMOVE_TOTP_ERROR"),
                Set.of("UPDATE_CREDENTIAL", "UPDATE_CREDENTIAL_ERROR", "REMOVE_CREDENTIAL", "REMOVE_CREDENTIAL_ERROR"));
    }

    @Test
    public void migrateEventTypesSuccess() {
        migrateEventTypes(Set.of("LOGIN", "UPDATE_PASSWORD", "UPDATE_TOTP", "REMOVE_TOTP"),
                Set.of("LOGIN", "UPDATE_CREDENTIAL", "REMOVE_CREDENTIAL"));
    }

    @Test
    public void migrateEventTypesError() {
        migrateEventTypes(Set.of("LOGIN", "UPDATE_PASSWORD_ERROR", "UPDATE_TOTP_ERROR", "REMOVE_TOTP_ERROR"),
                Set.of("LOGIN", "UPDATE_CREDENTIAL_ERROR", "REMOVE_CREDENTIAL_ERROR"));
    }

    @Test
    public void migrateEventTypesUpdatesOnly() {
        migrateEventTypes(Set.of("LOGIN", "UPDATE_PASSWORD", "UPDATE_PASSWORD_ERROR"),
                Set.of("LOGIN", "UPDATE_CREDENTIAL", "UPDATE_CREDENTIAL_ERROR"));
    }

    @Test
    public void migrateEventTypesRemovesOnly() {
        migrateEventTypes(Set.of("LOGIN", "REMOVE_TOTP_ERROR", "REMOVE_TOTP"),
                Set.of("LOGIN", "REMOVE_CREDENTIAL", "REMOVE_CREDENTIAL_ERROR"));
    }

    @Test
    public void migrateEventTypeAlreadyPresent() {
        migrateEventTypes(Set.of("LOGIN", "UPDATE_CREDENTIAL", "UPDATE_CREDENTIAL_ERROR", "VALIDATE_ACCESS_TOKEN",
                "REMOVE_CREDENTIAL", "REMOVE_CREDENTIAL_ERROR", "VALIDATE_ACCESS_TOKEN_ERROR", "UPDATE_PASSWORD",
                "UPDATE_PASSWORD_ERROR", "UPDATE_TOTP", "UPDATE_TOTP_ERROR", "REMOVE_TOTP", "REMOVE_TOTP_ERROR"),
                Set.of("LOGIN", "UPDATE_CREDENTIAL", "UPDATE_CREDENTIAL_ERROR", "REMOVE_CREDENTIAL", "REMOVE_CREDENTIAL_ERROR"));
    }

    public void migrateEventTypes(Set<String> enabledEventTypes, Set<String> expectedEventTypes) {
        RealmModel realm = new RealmModelDelegate(null) {

            private Set<String> set = Set.copyOf(enabledEventTypes);

            @Override
            public Stream<String> getEnabledEventTypesStream() {
                return set.stream();
            }

            @Override
            public void setEnabledEventTypes(Set<String> enabledEventTypes) {
                this.set = enabledEventTypes;
            }

        };

        migrator.migrateEventTypes(realm);
        assertEquals(expectedEventTypes, realm.getEnabledEventTypesStream().collect(Collectors.toSet()));
    }

    private void assertLoginThemeMigrated(String before, String after) {
        RealmModel realm = realmWithThemes(before, null);
        migrator.migrateImport(null, realm, new RealmRepresentation(), false);
        assertThat(realm.getLoginTheme(), is(equalTo(after)));
    }

    private void assertAccountThemeMigrated(String before, String after) {
        RealmModel realm = realmWithThemes(null, before);
        migrator.migrateImport(null, realm, new RealmRepresentation(), false);
        if (after == null) {
            assertThat(realm.getAccountTheme(), nullValue());
        } else {
            assertThat(realm.getAccountTheme(), is(equalTo(after)));
        }
    }

    private static RealmModel realmWithThemes(String loginTheme, String accountTheme) {
        return new RealmModelDelegate(null) {
            private String login = loginTheme;
            private String account = accountTheme;

            @Override
            public String getLoginTheme() {
                return login;
            }

            @Override
            public void setLoginTheme(String theme) {
                this.login = theme;
            }

            @Override
            public String getAccountTheme() {
                return account;
            }

            @Override
            public void setAccountTheme(String theme) {
                this.account = theme;
            }

            @Override
            public Stream<ClientModel> getClientsStream() {
                return Stream.empty();
            }

            @Override
            public Stream<String> getEnabledEventTypesStream() {
                return Stream.empty();
            }
        };
    }

    private static RealmModel realmWithClients(Stream<ClientModel> clients) {
        return new RealmModelDelegate(null) {
            @Override
            public String getLoginTheme() {
                return null;
            }

            @Override
            public String getAccountTheme() {
                return null;
            }

            @Override
            public Stream<ClientModel> getClientsStream() {
                return clients;
            }

            @Override
            public Stream<String> getEnabledEventTypesStream() {
                return Stream.empty();
            }
        };
    }

    private static ClientModel clientWithAttributes(Map<String, String> attributes) {
        return new ClientModelLazyDelegate(() -> {
            throw new UnsupportedOperationException("Unexpected delegate access");
        }) {
            @Override
            public String getAttribute(String name) {
                return attributes.get(name);
            }

            @Override
            public void setAttribute(String name, String value) {
                attributes.put(name, value);
            }

            @Override
            public Map<String, String> getAttributes() {
                return attributes;
            }
        };
    }
}
