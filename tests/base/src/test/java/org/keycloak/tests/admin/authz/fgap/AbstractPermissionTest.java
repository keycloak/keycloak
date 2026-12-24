/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.admin.authz.fgap;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.PermissionsResource;
import org.keycloak.admin.client.resource.PoliciesResource;
import org.keycloak.admin.client.resource.ScopePermissionsResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.AbstractPolicyRepresentation;
import org.keycloak.representations.idm.authorization.AggregatePolicyRepresentation;
import org.keycloak.representations.idm.authorization.ClientPolicyRepresentation;
import org.keycloak.representations.idm.authorization.DecisionStrategy;
import org.keycloak.representations.idm.authorization.GroupPolicyRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.RolePolicyRepresentation;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.BeforeEach;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;

public abstract class AbstractPermissionTest {

    @InjectRealm(config = RealmAdminPermissionsConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    ClientResource adminPermissionsClient;

    @BeforeEach
    public void setup() {
        adminPermissionsClient = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
    }

    protected PermissionsResource getPermissionsResource(ClientResource client) {
        return client.authorization().permissions();
    }

    protected PoliciesResource getPolicies() {
        return adminPermissionsClient.authorization().policies();
    }

    protected ScopePermissionsResource getScopePermissionsResource(ClientResource client) {
        return getPermissionsResource(client).scope();
    }

    protected void createPermission(ClientResource client, ScopePermissionRepresentation permission) {
        PermissionTestUtils.createPermission(client, permission);
    }

    protected void createPermission(ClientResource client, ScopePermissionRepresentation permission, Response.Status expected) {
        PermissionTestUtils.createPermission(client, permission, expected);
    }

    protected static class PermissionBuilder {
        private final ScopePermissionRepresentation permission;

        static PermissionBuilder create() {
            ScopePermissionRepresentation rep = new ScopePermissionRepresentation();
            rep.setName(KeycloakModelUtils.generateId());
            return new PermissionBuilder(rep);
        }

        private PermissionBuilder(ScopePermissionRepresentation rep) {
            this.permission = rep;
        }
        ScopePermissionRepresentation build() {
            return permission;
        }
        PermissionBuilder logic(Logic logic) {
            permission.setLogic(logic);
            return this;
        }
        PermissionBuilder resourceType(String resourceType) {
            permission.setResourceType(resourceType);
            return this;
        }
        PermissionBuilder scopes(Set<String> scopes) {
            permission.setScopes(scopes);
            return this;
        }
        PermissionBuilder resources(Set<String> resources) {
            permission.setResources(resources);
            return this;
        }
        PermissionBuilder addPolicies(List<String> policies) {
            policies.forEach(policy -> permission.addPolicy(policy));
            return this;
        }
        PermissionBuilder decisionStrategy(DecisionStrategy decisionStrategy) {
            permission.setDecisionStrategy(decisionStrategy);
            return this;
        }
    }

    protected UserPolicyRepresentation createUserPolicy(ManagedRealm realm, ClientResource client, String name, String... userIds) {
        return PermissionTestUtils.createUserPolicy(realm, client, name, userIds);
    }

    protected UserPolicyRepresentation createUserPolicy(Logic logic, ManagedRealm realm, ClientResource client, String name, String... userIds) {
        return PermissionTestUtils.createUserPolicy(logic, realm, client, name, userIds);
    }

    protected GroupPolicyRepresentation createGroupPolicy(ManagedRealm realm, ClientResource client, String name, Logic logic, String... groupIds) {
        GroupPolicyRepresentation policy = new GroupPolicyRepresentation();
        policy.setName(name);
        policy.addGroup(groupIds);
        policy.setLogic(logic);
        try (Response response = client.authorization().policies().group().create(policy)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            realm.cleanup().add(r -> {
                String policyId = r.clients().get(client.toRepresentation().getId()).authorization().policies().group().findByName(name).getId();
                r.clients().get(client.toRepresentation().getId()).authorization().policies().group().findById(policyId).remove();
            });
        }
        return policy;
    }

    protected RolePolicyRepresentation createRolePolicy(ManagedRealm realm, ClientResource client, String name, String roleId, Logic logic) {
        RolePolicyRepresentation policy = new RolePolicyRepresentation();
        policy.setName(name);
        policy.addRole(roleId);
        policy.setLogic(logic);
        try (Response response = client.authorization().policies().role().create(policy)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            realm.cleanup().add(r -> {
                String policyId = r.clients().get(client.toRepresentation().getId()).authorization().policies().group().findByName(name).getId();
                r.clients().get(client.toRepresentation().getId()).authorization().policies().group().findById(policyId).remove();
            });
        }
        return policy;
    }

    protected ClientPolicyRepresentation createClientPolicy(ManagedRealm realm, ClientResource client, String name, String... clientIds) {
        ClientPolicyRepresentation policy = new ClientPolicyRepresentation();
        policy.setName(name);
        for (String clientId : clientIds) {
            policy.addClient(clientId);
        }
        policy.setLogic(Logic.POSITIVE);
        try (Response response = client.authorization().policies().client().create(policy)) {
            assertThat(response.getStatus(), equalTo(Response.Status.CREATED.getStatusCode()));
            realm.cleanup().add(r -> {
                ClientPolicyRepresentation clientPolicy = r.clients().get(client.toRepresentation().getId()).authorization().policies().client().findByName(name);
                if (clientPolicy != null) {
                    r.clients().get(client.toRepresentation().getId()).authorization().policies().client().findById(clientPolicy.getId()).remove();
                }
            });
        }
        return policy;
    }

    protected AggregatePolicyRepresentation createAggregatedPolicy(ClientResource client, String name, Logic logic, DecisionStrategy decisionStrategy, String... policies) {
        AggregatePolicyRepresentation aggregatedPolicy = new AggregatePolicyRepresentation();
        aggregatedPolicy.setName(name);
        aggregatedPolicy.setLogic(logic);
        aggregatedPolicy.setDecisionStrategy(decisionStrategy);
        aggregatedPolicy.setPolicies(Set.of(policies));
        try (Response response = client.authorization().policies().aggregate().create(aggregatedPolicy)) {
            return response.readEntity(AggregatePolicyRepresentation.class);
        }
    }

    protected ScopePermissionRepresentation createAllPermission(ClientResource client, String resourceType, AbstractPolicyRepresentation policy, Set<String> scopes) {
        return PermissionTestUtils.createAllPermission(client, resourceType, policy, scopes);
    }

    protected ScopePermissionRepresentation createPermission(ClientResource client, String resourceId, String resourceType, Set<String> scopes, AbstractPolicyRepresentation... policies) {
        return PermissionTestUtils.createPermission(client, resourceId, resourceType, scopes, policies);
    }

    protected ScopePermissionRepresentation createPermission(ClientResource client, Set<String> resourceIds, String resourceType, Set<String> scopes, AbstractPolicyRepresentation... policies) {
        return PermissionTestUtils.createPermission(client, resourceIds, resourceType, scopes, policies);
    }

    protected ScopePermissionRepresentation createGroupPermission(GroupRepresentation group, Set<String> scopes, AbstractPolicyRepresentation... policies) {
        return createGroupPermission(Set.of(group), scopes, policies);
    }
    protected ScopePermissionRepresentation createGroupPermission(Set<GroupRepresentation> groups, Set<String> scopes, AbstractPolicyRepresentation... policies) {
        return createPermission(adminPermissionsClient, groups.stream().map(GroupRepresentation::getId).collect(Collectors.toSet()), AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, scopes, policies);
    }

    protected ScopePermissionRepresentation createGroupPermission(GroupRepresentation group, Set<String> scopes, boolean extendChildren, AbstractPolicyRepresentation... policies) {
        return createGroupPermission(Set.of(group), scopes, extendChildren, policies);
    }

    protected ScopePermissionRepresentation createGroupPermission(Set<GroupRepresentation> groups, Set<String> scopes, boolean extendChildren, AbstractPolicyRepresentation... policies) {
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName(KeycloakModelUtils.generateId());
        permission.setResourceType(AdminPermissionsSchema.GROUPS_RESOURCE_TYPE);
        permission.setScopes(scopes);
        permission.setResources(groups.stream().map(GroupRepresentation::getId).collect(Collectors.toSet()));
        permission.setConfig(Map.of(AdminPermissionsSchema.EXTEND_CHILDREN, String.valueOf(extendChildren)));
        for (AbstractPolicyRepresentation policy : policies) {
            permission.addPolicy(policy.getName());
        }
        createPermission(adminPermissionsClient, permission);
        return permission;
    }

    protected UserRepresentation createUser(String username) {
        UserRepresentation user = UserBuilder.create()
                .username(username)
                .build();

        return createUser(user);
    }

    protected UserRepresentation createUser(String username, String password) {
        UserRepresentation user = UserBuilder.create()
                .username(username)
                .firstName(username)
                .lastName(username)
                .email(username + "@test")
                .password(password)
                .build();
        return createUser(user);
    }

    private UserRepresentation createUser(UserRepresentation user) {
        try (Response response = realm.admin().users().create(user)) {
            user.setId(ApiUtil.getCreatedId(response));
            return user;
        }
    }

    protected GroupRepresentation createGroup(String name) {
        GroupRepresentation group = new GroupRepresentation();

        group.setName(name);

        try (Response response = realm.admin().groups().add(group)) {
            group.setId(ApiUtil.getCreatedId(response));
            return group;
        }
    }
}
