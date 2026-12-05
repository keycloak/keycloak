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
import java.util.UUID;
import java.util.stream.Stream;

import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticationFlowModel;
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

public class MigrateTo27_0_0Test {

    private static final AuthenticationFlowModel BOUND_POST_BROKER_LOGIN_FLOW = buildFlow("post broker login");

    private final MigrateTo27_0_0 migrator = new MigrateTo27_0_0();

    @Test
    public void migrateDoesNotAccessPersistedRealms() {
        migrator.migrate(null);
    }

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
    public void migrateRealmKeepsBoundPostBrokerLoginFlow() {
        FlowRealm realm = new FlowRealm();
        AuthenticationFlowModel boundFlow = realm.addAuthenticationFlow(buildFlow("my post broker login"));
        realm.setPostBrokerLoginFlow(boundFlow);

        migrator.migrateRealm(null, realm);

        assertThat(realm.getPostBrokerLoginFlow(), is(boundFlow));
        assertThat(realm.flows.size(), is(1));
    }

    @Test
    public void migrateRealmBindsDefaultPostBrokerLoginFlow() {
        FlowRealm realm = new FlowRealm();

        migrator.migrateRealm(null, realm);

        assertThat(realm.getPostBrokerLoginFlow().getAlias(), is("post broker login"));
        assertThat(realm.executions.get(0).getAuthenticator(), is("allow-access-authenticator"));
    }

    @Test
    public void migrateRealmRenamesUnboundFlowHoldingTheDefaultAlias() {
        FlowRealm realm = new FlowRealm();
        AuthenticationFlowModel customFlow = realm.addAuthenticationFlow(buildFlow("post broker login"));

        migrator.migrateRealm(null, realm);

        assertThat(customFlow.getAlias(), is("post broker login custom"));
        assertThat(realm.getPostBrokerLoginFlow().getAlias(), is("post broker login"));
    }

    @Test
    public void migrateRealmNumbersTheRenamedFlowWhenTheCustomAliasIsTaken() {
        FlowRealm realm = new FlowRealm();
        AuthenticationFlowModel customFlow = realm.addAuthenticationFlow(buildFlow("post broker login"));
        realm.addAuthenticationFlow(buildFlow("post broker login custom"));

        migrator.migrateRealm(null, realm);

        assertThat(customFlow.getAlias(), is("post broker login custom 1"));
        assertThat(realm.getPostBrokerLoginFlow().getAlias(), is("post broker login"));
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
            public AuthenticationFlowModel getPostBrokerLoginFlow() {
                return BOUND_POST_BROKER_LOGIN_FLOW;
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
        };
    }

    private static AuthenticationFlowModel buildFlow(String alias) {
        AuthenticationFlowModel flow = new AuthenticationFlowModel();
        flow.setAlias(alias);
        return flow;
    }

    private static final class FlowRealm extends RealmModelDelegate {

        private final List<AuthenticationFlowModel> flows = new ArrayList<>();
        private final List<AuthenticationExecutionModel> executions = new ArrayList<>();
        private AuthenticationFlowModel postBrokerLoginFlow;

        private FlowRealm() {
            super(null);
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
        public String getName() {
            return "test";
        }

        @Override
        public Stream<ClientModel> getClientsStream() {
            return Stream.empty();
        }

        @Override
        public AuthenticationFlowModel getFlowByAlias(String alias) {
            return flows.stream().filter(flow -> alias.equals(flow.getAlias())).findFirst().orElse(null);
        }

        @Override
        public AuthenticationFlowModel addAuthenticationFlow(AuthenticationFlowModel model) {
            model.setId(UUID.randomUUID().toString());
            flows.add(model);
            return model;
        }

        @Override
        public AuthenticationExecutionModel addAuthenticatorExecution(AuthenticationExecutionModel model) {
            executions.add(model);
            return model;
        }

        @Override
        public AuthenticationFlowModel getPostBrokerLoginFlow() {
            return postBrokerLoginFlow;
        }

        @Override
        public void setPostBrokerLoginFlow(AuthenticationFlowModel flow) {
            this.postBrokerLoginFlow = flow;
        }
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
