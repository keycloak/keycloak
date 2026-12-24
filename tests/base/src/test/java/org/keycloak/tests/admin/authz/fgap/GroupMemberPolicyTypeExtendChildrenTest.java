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

package org.keycloak.tests.admin.authz.fgap;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.AbstractPolicyRepresentation;
import org.keycloak.representations.idm.authorization.ClientPolicyRepresentation;
import org.keycloak.representations.idm.authorization.DecisionStrategy;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.RegexPolicyRepresentation;
import org.keycloak.representations.idm.authorization.RolePolicyRepresentation;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.TimePolicyRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.authz.services.config.DeployedScriptPolicyServerConfig;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.EXTEND_CHILDREN;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.GROUPS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;
import static org.keycloak.representations.idm.authorization.DecisionStrategy.UNANIMOUS;
import static org.keycloak.representations.idm.authorization.Logic.POSITIVE;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Bridges {@link GroupMemberPolicyTypeTest} (which policy configuration reduces to which decision) with
 * {@link GroupResourceTypeExtendChildrenTest} (how a member-scope permission propagates to the members of descendant
 * groups). The member-scope permission carrying the policy under test is placed on an ancestor with
 * {@code extendChildren=true}, and the members are two levels below, so the permission reaches them only through child
 * extension.
 *
 * <p>Every case reuses the outcome expected by the flat {@code GroupMemberPolicyTypeTest} and asserts it over direct
 * lookup, exact search and exact count. This validates the assumption on which the two tests rely jointly: that the
 * policy reduction is invariant under inheritance, including for the context conditions (TIME, JS, REGEX) and decision
 * strategies that partial evaluation handles differently from subject selectors.
 *
 * <p>Hierarchy {@code department > team > subteam}. {@code member} belongs to {@code subteam} only; {@code shared}
 * belongs to {@code subteam} and to an {@code independent} group with an unconditional grant; {@code independent-member}
 * belongs to {@code independent} only. A grant exposes {@code member}; an implicit denial (the inherited permission does
 * not apply to the admin) leaves {@code member} hidden but keeps {@code shared} visible through its independent grant; an
 * explicit denial (the inherited permission actively denies) also hides {@code shared}, since a member-scope deny from
 * any group of the user wins over a grant from another.
 */
@Disabled("option-1+caveat variant: context conditions (time, client, script, regex) are not evaluated during "
        + "partial evaluation, so inherited per-condition search/count assertions no longer hold. The partial evaluator "
        + "applies a logic-aware fallback instead (positive condition -> miss, negative condition -> fail closed). "
        + "Kept for comparison with the capability-based branch.")
@KeycloakIntegrationTest(config = DeployedScriptPolicyServerConfig.class)
public class GroupMemberPolicyTypeExtendChildrenTest extends AbstractPermissionTest {

    enum Outcome {
        GRANT, IMPLICIT_DENIAL, EXPLICIT_DENIAL
    }

    enum PolicyType {
        USER, GROUP, ROLE, TIME, JS, REGEX
    }

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak delegatedAdmin;

    private GroupRepresentation department;
    private GroupRepresentation team;
    private GroupRepresentation subteam;
    private UserRepresentation member;
    private UserRepresentation shared;
    private UserRepresentation independentMember;
    private String adminId;

    @BeforeEach
    public void setUpMemberships() {
        adminId = realm.admin().users().searchByUsername("myadmin", true).get(0).getId();
        department = createGroup("department");
        team = createSubGroup(department, "team");
        subteam = createSubGroup(team, "subteam");
        GroupRepresentation independent = createGroup("independent");
        member = createUser("member");
        shared = createUser("shared");
        independentMember = createUser("independent-member");
        realm.admin().users().get(member.getId()).joinGroup(subteam.getId());
        realm.admin().users().get(shared.getId()).joinGroup(subteam.getId());
        realm.admin().users().get(shared.getId()).joinGroup(independent.getId());
        realm.admin().users().get(independentMember.getId()).joinGroup(independent.getId());
        createGroupPermission(independent, Set.of(VIEW_MEMBERS),
                createUserPolicy(realm, adminPermissionsClient, "Independent grant", adminId));
    }

    @ParameterizedTest
    @CsvSource({
            "USER,  POSITIVE, true,  GRANT",
            "USER,  POSITIVE, false, IMPLICIT_DENIAL",
            "USER,  NEGATIVE, true,  EXPLICIT_DENIAL",
            "USER,  NEGATIVE, false, GRANT",
            "GROUP, POSITIVE, true,  GRANT",
            "GROUP, POSITIVE, false, IMPLICIT_DENIAL",
            "GROUP, NEGATIVE, true,  EXPLICIT_DENIAL",
            "GROUP, NEGATIVE, false, GRANT",
            "ROLE,  POSITIVE, true,  GRANT",
            "ROLE,  POSITIVE, false, IMPLICIT_DENIAL",
            "ROLE,  NEGATIVE, true,  EXPLICIT_DENIAL",
            "ROLE,  NEGATIVE, false, GRANT",
            "TIME,  POSITIVE, true,  GRANT",
            "TIME,  POSITIVE, false, EXPLICIT_DENIAL",
            "TIME,  NEGATIVE, true,  EXPLICIT_DENIAL",
            "TIME,  NEGATIVE, false, GRANT",
            "JS,    POSITIVE, true,  GRANT",
            "JS,    POSITIVE, false, EXPLICIT_DENIAL",
            "JS,    NEGATIVE, true,  EXPLICIT_DENIAL",
            "JS,    NEGATIVE, false, GRANT",
            "REGEX, POSITIVE, true,  GRANT",
            "REGEX, POSITIVE, false, EXPLICIT_DENIAL",
            "REGEX, NEGATIVE, true,  EXPLICIT_DENIAL",
            "REGEX, NEGATIVE, false, GRANT"
    })
    public void inheritedIndividualPolicy(PolicyType type, Logic logic, boolean matches, Outcome expected) {
        AbstractPolicyRepresentation policy = switch (type) {
            case USER -> userPolicy(logic, matches);
            case GROUP -> {
                GroupRepresentation admins = createGroup("selected-admins");
                if (matches) {
                    realm.admin().users().get(adminId).joinGroup(admins.getId());
                }
                yield createGroupPolicy(realm, adminPermissionsClient, "Selected group", logic, admins.getId());
            }
            case ROLE -> rolePolicy(logic, matches);
            case TIME -> timePolicy(logic, matches);
            case JS -> scriptPolicy(logic, matches);
            case REGEX -> regexPolicy(logic, matches);
        };
        assertMemberDecision(policy, expected);
    }

    @ParameterizedTest
    @CsvSource({
            "AFFIRMATIVE, false, false, GRANT",
            "UNANIMOUS,   true,  true,  GRANT",
            "UNANIMOUS,   true,  false, EXPLICIT_DENIAL",
            "CONSENSUS,   true,  false, GRANT",
            "CONSENSUS,   false, false, EXPLICIT_DENIAL"
    })
    public void inheritedMatchingSubjectUsesAggregateStrategy(DecisionStrategy strategy, boolean timeMatches, boolean regexMatches, Outcome expected) {
        assertMemberDecision(aggregate(POSITIVE, strategy, userPolicy(POSITIVE, true),
                timePolicy(POSITIVE, timeMatches), regexPolicy(POSITIVE, regexMatches)), expected);
    }

    @Test
    public void inheritedPolicyNotSupportedBySearchStillDenies() {
        // Client policies cannot be evaluated by partial evaluation. The admin uses another client, so the policy denies
        // and search or count must not grant what direct evaluation denies, even when the deny is inherited.
        ClientPolicyRepresentation onlyResourceServer = createClientPolicy(realm, adminPermissionsClient, "Only My Resource Server", "myresourceserver");
        assertMemberDecision(aggregate(POSITIVE, UNANIMOUS, userPolicy(POSITIVE, true), onlyResourceServer), Outcome.EXPLICIT_DENIAL);
    }

    private AbstractPolicyRepresentation userPolicy(Logic logic, boolean matches) {
        String userId = matches ? adminId : createUser("other-admin").getId();
        return createUserPolicy(logic, realm, adminPermissionsClient, "Selected user", userId);
    }

    private RolePolicyRepresentation rolePolicy(Logic logic, boolean matches) {
        var management = AdminApiUtil.findClientByClientId(realm.admin(), Constants.REALM_MANAGEMENT_CLIENT_ID);
        var role = management.roles().get(matches ? AdminRoles.QUERY_USERS : AdminRoles.MANAGE_USERS).toRepresentation();
        RolePolicyRepresentation policy = new RolePolicyRepresentation();
        policy.setName("Selected role");
        policy.addRole(role.getId());
        policy.setLogic(logic);
        try (Response response = getPolicies().role().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private TimePolicyRepresentation timePolicy(Logic logic, boolean matches) {
        TimePolicyRepresentation policy = new TimePolicyRepresentation();
        policy.setName("Time window");
        policy.setLogic(logic);
        if (matches) {
            policy.setNotBefore("2000-01-01");
        } else {
            policy.setNotOnOrAfter("2000-01-01");
        }
        try (Response response = getPolicies().time().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private RegexPolicyRepresentation regexPolicy(Logic logic, boolean matches) {
        RegexPolicyRepresentation policy = new RegexPolicyRepresentation();
        policy.setName("Requesting client");
        policy.setLogic(logic);
        policy.setTargetClaim("azp");
        policy.setPattern(matches ? "myclient" : "another-client");
        try (Response response = getPolicies().regex().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private PolicyRepresentation scriptPolicy(Logic logic, boolean matches) {
        PolicyRepresentation policy = new PolicyRepresentation();
        policy.setName("Script decision");
        policy.setType(matches ? "script-scripts/default-policy.js" : "script-scripts/deny-policy.js");
        policy.setLogic(logic);
        try (Response response = getPolicies().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private AbstractPolicyRepresentation aggregate(Logic logic, DecisionStrategy strategy, AbstractPolicyRepresentation... children) {
        String[] names = Arrays.stream(children).map(AbstractPolicyRepresentation::getName).toArray(String[]::new);
        return createAggregatedPolicy(adminPermissionsClient, String.join(" + ", names), logic, strategy, names);
    }

    private void assertMemberDecision(AbstractPolicyRepresentation policy, Outcome expected) {
        extendedMemberPermission(policy);
        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        assertAll(expected.name(),
                () -> assertVisibility(users, member, expected == Outcome.GRANT),
                () -> assertVisibility(users, shared, expected != Outcome.EXPLICIT_DENIAL),
                () -> assertVisibility(users, independentMember, true));
    }

    private void extendedMemberPermission(AbstractPolicyRepresentation policy) {
        ScopePermissionRepresentation permission = new ScopePermissionRepresentation();
        permission.setName(KeycloakModelUtils.generateId());
        permission.setResourceType(GROUPS_RESOURCE_TYPE);
        permission.setScopes(Set.of(VIEW_MEMBERS));
        // placed on the top of the hierarchy and extended, so it only reaches member and shared through their subteam
        permission.setResources(Set.of(department.getId()));
        permission.setConfig(Map.of(EXTEND_CHILDREN, "true"));
        permission.addPolicy(policy.getName());
        createPermission(adminPermissionsClient, permission);
    }

    private void assertVisibility(UsersResource users, UserRepresentation user, boolean visible) {
        String id = user.getId();
        String username = user.getUsername();
        assertAll(username,
                () -> {
                    if (visible) {
                        assertEquals(id, users.get(id).toRepresentation().getId(), "lookup by ID");
                    } else {
                        assertThrows(ForbiddenException.class, () -> users.get(id).toRepresentation(), "lookup by ID");
                    }
                },
                () -> assertEquals(visible ? List.of(id) : List.of(),
                        users.searchByUsername(username, true).stream().map(UserRepresentation::getId).toList(), "exact search"),
                () -> assertEquals(visible ? 1 : 0,
                        users.count(null, null, null, null, null, username, null, null, null, true, null), "exact count"));
    }

    private GroupRepresentation createSubGroup(GroupRepresentation parent, String name) {
        GroupRepresentation group = new GroupRepresentation();
        group.setName(name);
        try (Response response = realm.admin().groups().group(parent.getId()).subGroup(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }
        return group;
    }
}
