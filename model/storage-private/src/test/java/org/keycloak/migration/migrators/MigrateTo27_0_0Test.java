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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.keycloak.component.ComponentModel;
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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;

public class MigrateTo27_0_0Test {

    private final MigrateTo27_0_0 migrator = new MigrateTo27_0_0();

    @Test
    public void migrateDoesNotAccessPersistedRealms() {
        migrator.migrate(null);
    }

    @Test
    public void migrateRealmUpdatesBuiltinLoginThemes() {
        assertLoginThemeMigrated("keycloak", "keycloak.v3");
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
    public void migrateRealmUpdatesBuiltinAdminThemes() {
        assertAdminThemeMigrated("keycloak.v2", "keycloak.v3");
        assertAdminThemeMigrated("rh-sso.v2", "keycloak.v3");
    }

    @Test
    public void migrateRealmLeavesCustomAdminTheme() {
        assertAdminThemeMigrated("my-custom-admin-theme", "my-custom-admin-theme");
    }

    @Test
    public void migrateRealmLeavesNullAdminTheme() {
        assertAdminThemeMigrated(null, null);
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
    public void migrateImportUpdatesAdminTheme() {
        RealmModel realm = realmWithAdminTheme("keycloak.v2");
        migrator.migrateImport(null, realm, new RealmRepresentation(), false);
        assertThat(realm.getAdminTheme(), is("keycloak.v3"));
    }

    @Test
    public void migrateRealmRemovesRetiredClientRegistrationPolicies() {
        ComponentModel anonDefaultRoles = policy("c1", "Default Roles Disabled", "default-roles", "anonymous");
        ComponentModel authDefaultRoles = policy("c2", "Default Roles Disabled", "default-roles", "authenticated");
        ComponentModel renamedMappers = policy("c3", "My renamed mapper policy", "allowed-protocol-mappers", "anonymous");
        ComponentModel duplicateMappers = policy("c4", "Allowed Protocol Mapper Types", "allowed-protocol-mappers", "anonymous");
        ComponentModel authMappers = policy("c5", "Allowed Protocol Mapper Types", "allowed-protocol-mappers", "authenticated");
        ComponentModel scope = policy("c6", "Full Scope Disabled", "scope", "authenticated");
        ComponentModel clientScopes = policy("c7", "Allowed Client Scopes", "allowed-client-templates", "anonymous");
        ComponentModel otherType = component("c8", "Unrelated", "default-roles", "org.keycloak.keys.KeyProvider", null);

        List<ComponentModel> components = new ArrayList<>(List.of(anonDefaultRoles, authDefaultRoles, renamedMappers,
                duplicateMappers, authMappers, scope, clientScopes, otherType));
        RealmModel realm = realmWithComponents(components);

        migrator.migrateRealm(null, realm);

        assertThat(components, containsInAnyOrder(scope, clientScopes, otherType));
    }

    @Test
    public void migrateRealmWithoutRetiredClientRegistrationPoliciesIsIdempotent() {
        ComponentModel scope = policy("c1", "Full Scope Disabled", "scope", "authenticated");
        List<ComponentModel> components = new ArrayList<>(List.of(scope));
        RealmModel realm = realmWithComponents(components);

        migrator.migrateRealm(null, realm);
        migrator.migrateRealm(null, realm);

        assertThat(components, contains(scope));
    }

    private static ComponentModel policy(String id, String name, String providerId, String subType) {
        return component(id, name, providerId, RetiredClientRegistrationPolicies.CLIENT_REGISTRATION_POLICY, subType);
    }

    private static ComponentModel component(String id, String name, String providerId, String providerType, String subType) {
        ComponentModel model = new ComponentModel();
        model.setId(id);
        model.setName(name);
        model.setProviderId(providerId);
        model.setProviderType(providerType);
        model.setSubType(subType);
        return model;
    }

    private static RealmModel realmWithComponents(List<ComponentModel> components) {
        return new RealmModelDelegate(null) {
            @Override
            public String getId() {
                return "realm-id";
            }

            @Override
            public Stream<ComponentModel> getComponentsStream(String parentId, String providerType) {
                return components.stream().filter(c -> providerType.equals(c.getProviderType()));
            }

            @Override
            public void removeComponent(ComponentModel component) {
                components.remove(component);
            }

            @Override
            public String getLoginTheme() {
                return null;
            }

            @Override
            public String getAccountTheme() {
                return null;
            }

            @Override
            public String getAdminTheme() {
                return null;
            }

            @Override
            public Stream<ClientModel> getClientsStream() {
                return Stream.empty();
            }
        };
    }

    private void assertLoginThemeMigrated(String before, String after) {
        RealmModel realm = realmWithThemes(before, null);
        migrator.migrateRealm(null, realm);
        assertThat(realm.getLoginTheme(), is(equalTo(after)));
    }

    private void assertAccountThemeMigrated(String before, String after) {
        RealmModel realm = realmWithThemes(null, before);
        migrator.migrateRealm(null, realm);
        if (after == null) {
            assertThat(realm.getAccountTheme(), nullValue());
        } else {
            assertThat(realm.getAccountTheme(), is(equalTo(after)));
        }
    }

    private void assertAdminThemeMigrated(String before, String after) {
        RealmModel realm = realmWithAdminTheme(before);
        migrator.migrateRealm(null, realm);
        if (after == null) {
            assertThat(realm.getAdminTheme(), nullValue());
        } else {
            assertThat(realm.getAdminTheme(), is(equalTo(after)));
        }
    }

    private static RealmModel realmWithThemes(String loginTheme, String accountTheme) {
        return new RealmModelDelegate(null) {
            private String login = loginTheme;
            private String account = accountTheme;

            @Override
            public String getId() {
                return "realm-id";
            }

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
            public String getAdminTheme() {
                return null;
            }

            @Override
            public Stream<ClientModel> getClientsStream() {
                return Stream.empty();
            }

            @Override
            public Stream<ComponentModel> getComponentsStream(String parentId, String providerType) {
                return Stream.empty();
            }
        };
    }

    private static RealmModel realmWithAdminTheme(String adminTheme) {
        return new RealmModelDelegate(null) {
            private String theme = adminTheme;

            @Override
            public String getId() {
                return "realm-id";
            }

            @Override
            public String getAdminTheme() {
                return theme;
            }

            @Override
            public void setAdminTheme(String theme) {
                this.theme = theme;
            }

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
                return Stream.empty();
            }

            @Override
            public Stream<ComponentModel> getComponentsStream(String parentId, String providerType) {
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
            public String getAdminTheme() {
                return null;
            }

            @Override
            public Stream<ClientModel> getClientsStream() {
                return clients;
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
