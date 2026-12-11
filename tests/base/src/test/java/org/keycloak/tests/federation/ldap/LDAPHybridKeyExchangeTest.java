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
package org.keycloak.tests.federation.ldap;

import java.util.List;

import jakarta.ws.rs.core.Response;

import org.keycloak.common.Profile;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.models.LDAPConstants;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.federation.ldap.LDAPFailoverServer.ConnectionType;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.keycloak.tests.federation.ldap.LDAPFailoverServer.PASSWORD;
import static org.keycloak.tests.federation.ldap.LDAPFailoverServer.USERNAME;
import static org.keycloak.tests.federation.ldap.LDAPFailoverServer.USER_DN;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

/**
 * Proves Keycloak's own LDAP client, not just a stock JNDI one, completes a post-quantum handshake against a server
 * that accepts it. The {@code jdk.tls.namedGroups} system property is pinned to a single hybrid group on the JVM
 * command line (see {@code HybridKeyExchangeTestSuite}), which constrains every TLS connection in this fork,
 * including the embedded LDAP server started by the test. A successful login is therefore proof that group was
 * negotiated: TLS 1.3 cannot fall back to a group neither side offered.
 */
@KeycloakIntegrationTest(config = LDAPHybridKeyExchangeTest.ServerConfig.class)
// Base2TestSuite also selects this package recursively. Without this, running there unpinned leaves no hybrid group
// available and the server fails to start, instead of this test skipping, as it does only in HybridKeyExchangeTestSuite.
@EnabledIfSystemProperty(named = "jdk.tls.namedGroups", matches = ".+",
        disabledReason = "Requires jdk.tls.namedGroups pinned to a hybrid group; run via HybridKeyExchangeTestSuite")
public class LDAPHybridKeyExchangeTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectOAuthClient(config = LDAPFailoverTest.ClientConfiguration.class, lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    private LDAPFailoverServer ldap;

    @BeforeEach
    void startDirectory() throws Exception {
        ldap = new LDAPFailoverServer();
        ldap.init();
        ldap.start();
    }

    @AfterEach
    void stopDirectory() throws Exception {
        if (ldap != null) {
            ldap.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    void hybridGroupNegotiated(ConnectionType connectionType) {
        MultivaluedHashMap<String, String> config = new MultivaluedHashMap<>();
        config.putSingle(LDAPConstants.CONNECTION_URL, ldap.url(true, connectionType));
        config.putSingle(LDAPConstants.USERS_DN, "ou=People,dc=keycloak,dc=org");
        config.putSingle(LDAPConstants.BIND_DN, LDAPFailoverServer.SERVICE_DN);
        config.putSingle(LDAPConstants.BIND_CREDENTIAL, PASSWORD);
        config.putSingle(LDAPConstants.AUTH_TYPE, LDAPConstants.AUTH_TYPE_SIMPLE);
        config.putSingle(LDAPConstants.EDIT_MODE, UserStorageProvider.EditMode.READ_ONLY.name());
        config.putSingle(LDAPConstants.USERNAME_LDAP_ATTRIBUTE, "uid");
        config.putSingle(LDAPConstants.RDN_LDAP_ATTRIBUTE, "uid");
        config.putSingle(LDAPConstants.UUID_LDAP_ATTRIBUTE, "entryUUID");
        config.putSingle(LDAPConstants.USER_OBJECT_CLASSES, "inetOrgPerson");
        config.putSingle(LDAPConstants.CONNECTION_POOLING, "false");
        config.putSingle(LDAPConstants.CONNECTION_TIMEOUT, "2000");
        config.putSingle(LDAPConstants.READ_TIMEOUT, "2000");
        config.putSingle(LDAPConstants.START_TLS, String.valueOf(connectionType == ConnectionType.LDAP));
        config.putSingle(UserStorageProviderModel.CACHE_POLICY, UserStorageProviderModel.CachePolicy.NO_CACHE.name());

        ComponentRepresentation provider = new ComponentRepresentation();
        provider.setName("hybrid-key-exchange-ldap");
        provider.setProviderId("ldap");
        provider.setProviderType(UserStorageProvider.class.getName());
        provider.setConfig(config);
        try (Response response = realm.admin().components().add(provider)) {
            assertThat(response.getStatus(), is(201));
        }

        assertThat(realm.admin().users().searchByUsername(USERNAME, true), hasSize(1));

        AccessTokenResponse grant = oauth.doPasswordGrantRequest(USERNAME, PASSWORD);
        assertThat(grant.getErrorDescription(), grant.getStatusCode(), is(200));
        assertThat(grant.getAccessToken(), notNullValue());

        List<LDAPFailoverServer.BindAttempt> binds = ldap.binds(true, USER_DN);
        assertThat(binds, hasSize(1));
        // Proves the bind itself, not just the transport, was protected: for ConnectionType.LDAP the server
        // accepts plaintext binds too, so an unsecured session here would mean StartTLS was never negotiated.
        assertThat(binds.get(0).secured(), is(true));
    }

    public static class ServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.TLS_HYBRID_KEY_EXCHANGE)
                    .option("truststore-paths", LDAPFailoverServer.trustedCertificate().toString());
        }
    }
}
