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

package org.keycloak.tests.admin.authentication;

import java.util.UUID;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.representations.idm.AuthenticationFlowRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.AuthenticationExecutionExportBuilder;
import org.keycloak.testframework.realm.AuthenticationFlowBuilder;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.RealmBuilder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class PostBrokerLoginFlowImportTest {

    @InjectAdminClient
    Keycloak adminClient;

    @Test
    public void importWithoutPostBrokerLoginBindingRenamesCustomFlowHoldingTheBuiltInAlias() {
        String realmName = "post-broker-login-import-" + UUID.randomUUID();
        RealmRepresentation rep = RealmBuilder.create()
                .name(realmName)
                .authenticationFlows(AuthenticationFlowBuilder.create("post broker login", "Custom flow of an older export", "basic-flow", true, false)
                        .authenticationExecutions(AuthenticationExecutionExportBuilder.authenticator("deny-access-authenticator", "REQUIRED", 10, false)))
                .identityProviders(IdentityProviderBuilder.create()
                        .providerId(OIDCIdentityProviderFactory.PROVIDER_ID)
                        .alias("custom-flow-idp")
                        .postBrokerLoginFlowAlias("post broker login"))
                .build();

        adminClient.realms().create(rep);
        RealmResource realm = adminClient.realm(realmName);
        try {
            assertEquals("post broker login", realm.toRepresentation().getPostBrokerLoginFlow());
            AuthenticationFlowRepresentation builtInFlow = realm.flows().getFlows().stream()
                    .filter(flow -> "post broker login".equals(flow.getAlias()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(builtInFlow.isBuiltIn());
            assertEquals("allow-access-authenticator", builtInFlow.getAuthenticationExecutions().get(0).getAuthenticator());
            assertEquals("post broker login custom", realm.identityProviders().get("custom-flow-idp").toRepresentation().getPostBrokerLoginFlowAlias());
            assertEquals("deny-access-authenticator", realm.flows().getExecutions("post broker login custom").get(0).getProviderId());
        } finally {
            realm.remove();
        }
    }
}
