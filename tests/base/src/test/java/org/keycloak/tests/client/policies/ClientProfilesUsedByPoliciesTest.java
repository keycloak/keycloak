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
package org.keycloak.tests.client.policies;

import java.util.List;

import jakarta.ws.rs.BadRequestException;

import org.keycloak.representations.idm.ClientPoliciesRepresentation;
import org.keycloak.representations.idm.ClientPolicyRepresentation;
import org.keycloak.representations.idm.ClientProfileRepresentation;
import org.keycloak.representations.idm.ClientProfilesRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.FullScopeDisabledExecutorFactory;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientPolicyBuilder;
import org.keycloak.testframework.realm.ClientProfileBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.suites.DatabaseTest;

import org.junit.jupiter.api.Test;

import static org.keycloak.tests.utils.ClientPoliciesUtil.createAnyClientConditionConfig;
import static org.keycloak.tests.utils.ClientPoliciesUtil.createFullScopeDisabledExecutorConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A client profile that a client policy uses cannot be renamed or removed, because the policy would point at a
 * profile that does not exist and would no longer apply its executors.
 */
@DatabaseTest
@KeycloakIntegrationTest
public class ClientProfilesUsedByPoliciesTest extends AbstractClientPoliciesTest {

    private static final String PROFILE = "executor";
    private static final String POLICY = "policy";

    @InjectRealm
    protected ManagedRealm realm;

    @Test
    public void renamingProfileUsedByPolicyIsRejected() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        assertRejected(profiles(profile("renamed")));

        assertProfileNames(PROFILE);
        assertPolicyProfiles(PROFILE);
    }

    @Test
    public void removingProfileUsedByPolicyIsRejected() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        assertRejected(profiles());

        assertProfileNames(PROFILE);
        assertPolicyProfiles(PROFILE);
    }

    @Test
    public void renamingProfileAfterPolicyStopsUsingItIsAllowed() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        realm.admin().clientPoliciesPoliciesResource().updatePolicies(policies(policy()));
        realm.admin().clientPoliciesProfilesResource().updateProfiles(profiles(profile("renamed")));
        realm.admin().clientPoliciesPoliciesResource().updatePolicies(policies(policy("renamed")));

        assertProfileNames("renamed");
        assertPolicyProfiles("renamed");
    }

    @Test
    public void addingProfileNextToProfileUsedByPolicyIsAllowed() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        realm.admin().clientPoliciesProfilesResource().updateProfiles(profiles(profile(PROFILE), profile("other")));

        assertProfileNames(PROFILE, "other");
        assertPolicyProfiles(PROFILE);
    }

    @Test
    public void realmUpdateRenamingProfileTogetherWithPolicyIsAllowed() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        RealmRepresentation rep = realm.admin().toRepresentation();
        rep.setParsedClientProfiles(profiles(profile("renamed")));
        rep.setParsedClientPolicies(policies(policy("renamed")));
        realm.admin().update(rep);

        assertProfileNames("renamed");
        assertPolicyProfiles("renamed");
    }

    @Test
    public void realmUpdateRenamingOnlyProfileUsedByPolicyIsRejected() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        RealmRepresentation rep = realm.admin().toRepresentation();
        rep.setParsedClientProfiles(profiles(profile("renamed")));
        rep.setParsedClientPolicies(null);
        assertBadRequest("Client profile " + PROFILE + " is used by client policy " + POLICY, () -> realm.admin().update(rep));

        assertProfileNames(PROFILE);
        assertPolicyProfiles(PROFILE);
    }

    @Test
    public void realmUpdateWithPolicyUsingMissingProfileIsRejected() throws Exception {
        setupPolicy(realm, FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE),
                AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());

        RealmRepresentation rep = realm.admin().toRepresentation();
        rep.setParsedClientProfiles(null);
        rep.setParsedClientPolicies(policies(policy("missing")));
        assertBadRequest("Policy " + POLICY + " contains invalid profile missing", () -> realm.admin().update(rep));

        assertProfileNames(PROFILE);
        assertPolicyProfiles(PROFILE);
    }

    private void assertRejected(ClientProfilesRepresentation profiles) {
        assertBadRequest("Client profile " + PROFILE + " is used by client policy " + POLICY,
                () -> realm.admin().clientPoliciesProfilesResource().updateProfiles(profiles));
    }

    private static void assertBadRequest(String expectedMessage, Runnable request) {
        BadRequestException e = assertThrows(BadRequestException.class, request::run);
        ErrorRepresentation error = e.getResponse().readEntity(ErrorRepresentation.class);
        assertEquals(expectedMessage, error.getErrorMessage());
    }

    private void assertProfileNames(String... names) {
        List<String> actual = realm.admin().clientPoliciesProfilesResource().getProfiles(false).getProfiles().stream()
                .map(ClientProfileRepresentation::getName)
                .toList();
        assertEquals(List.of(names), actual);
    }

    private void assertPolicyProfiles(String... profiles) {
        List<ClientPolicyRepresentation> policies = realm.admin().clientPoliciesPoliciesResource().getPolicies().getPolicies();
        assertEquals(1, policies.size());
        assertEquals(List.of(profiles), policies.get(0).getProfiles());
    }

    private static ClientProfileRepresentation profile(String name) {
        return ClientProfileBuilder.create()
                .name(name)
                .description("executor description")
                .executor(FullScopeDisabledExecutorFactory.PROVIDER_ID, createFullScopeDisabledExecutorConfig(Boolean.TRUE))
                .build();
    }

    private static ClientProfilesRepresentation profiles(ClientProfileRepresentation... profiles) {
        ClientProfilesRepresentation rep = new ClientProfilesRepresentation();
        rep.setProfiles(List.of(profiles));
        return rep;
    }

    private static ClientPolicyRepresentation policy(String... profiles) {
        ClientPolicyBuilder builder = ClientPolicyBuilder.create()
                .name(POLICY)
                .description("description of policy")
                .condition(AnyClientConditionFactory.PROVIDER_ID, createAnyClientConditionConfig());
        if (profiles.length > 0) {
            builder.profile(profiles);
        }
        return builder.build();
    }

    private static ClientPoliciesRepresentation policies(ClientPolicyRepresentation... policies) {
        ClientPoliciesRepresentation rep = new ClientPoliciesRepresentation();
        rep.setPolicies(List.of(policies));
        return rep;
    }
}
