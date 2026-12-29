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
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.GroupMemberDecision;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.idm.authorization.AbstractPolicyRepresentation;
import org.keycloak.representations.idm.authorization.ClientScopePolicyRepresentation;
import org.keycloak.representations.idm.authorization.DecisionEffect;
import org.keycloak.representations.idm.authorization.DecisionStrategy;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.PolicyEvaluationRequest;
import org.keycloak.representations.idm.authorization.PolicyRepresentation;
import org.keycloak.representations.idm.authorization.RegexPolicyRepresentation;
import org.keycloak.representations.idm.authorization.RolePolicyRepresentation;
import org.keycloak.representations.idm.authorization.TimePolicyRepresentation;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.authz.services.config.DeployedScriptPolicyServerConfig;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.USERS_RESOURCE_TYPE;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW;
import static org.keycloak.authorization.fgap.AdminPermissionsSchema.VIEW_MEMBERS;
import static org.keycloak.representations.idm.authorization.DecisionStrategy.UNANIMOUS;
import static org.keycloak.representations.idm.authorization.Logic.NEGATIVE;
import static org.keycloak.representations.idm.authorization.Logic.POSITIVE;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A grant exposes both members of the group under test. An implicit denial exposes only the member
 * who has a grant through a second group. An explicit denial hides both members.
 */
@Disabled("option-1+caveat variant: context conditions (time, client, script, regex) are not evaluated during "
        + "partial evaluation. The partial evaluator applies a logic-aware fallback instead (positive condition -> miss, "
        + "negative condition -> fail closed), so this suite's per-condition search/count assertions no longer hold. "
        + "Kept for comparison with the capability-based branch.")
@KeycloakIntegrationTest(config = DeployedScriptPolicyServerConfig.class)
public class GroupMemberPolicyTypeTest extends AbstractPermissionTest {

    enum Outcome {
        GRANT, IMPLICIT_DENIAL, EXPLICIT_DENIAL
    }

    enum PolicyType {
        USER, GROUP, ROLE, TIME, JS, REGEX
    }

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    Keycloak delegatedAdmin;

    @InjectRunOnServer(permittedPackages = "org.keycloak.tests")
    RunOnServerClient runOnServer;

    private GroupRepresentation groupUnderTest;
    private UserRepresentation member;
    private UserRepresentation shared;
    private UserRepresentation independentMember;
    private String adminId;

    @BeforeEach
    public void setUpMemberships() {
        adminId = realm.admin().users().searchByUsername("myadmin", true).get(0).getId();
        groupUnderTest = createGroup("group-under-test");
        GroupRepresentation independent = createGroup("independent");
        member = createUser("member");
        shared = createUser("shared");
        independentMember = createUser("independent-member");
        realm.admin().users().get(member.getId()).joinGroup(groupUnderTest.getId());
        realm.admin().users().get(shared.getId()).joinGroup(groupUnderTest.getId());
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
    public void individualPolicy(PolicyType type, Logic logic, boolean matches, Outcome expected) {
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
    @CsvSource({", false", "'', false", "email, false", "email profile, true"})
    public void clientScopePolicyRequiresMatchingScopeClaim(String scope, boolean visible) {
        var policy = new ClientScopePolicyRepresentation();
        policy.setName("Require profile");
        policy.addClientScope("profile", true);
        try (Response response = getPolicies().clientScope().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), policy);

        // Evaluate directly because the Admin REST API normally requires its own scope before checking permissions.
        runOnServer.run(new CheckClientScopePolicy(realm.getName(), adminId, member.getId(), scope, visible));
    }

    private record CheckClientScopePolicy(String realmName, String subjectId, String memberId, String scope, boolean visible) implements RunOnServer {
        @Override
        public void run(KeycloakSession session) {
            var realmModel = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realmModel);
            var admin = session.users().getUserById(realmModel, subjectId);
            var target = session.users().getUserById(realmModel, memberId);
            var token = new AccessToken();
            token.setScope(scope);
            var auth = new AdminAuth(session, realmModel, token, admin, realmModel.getClientByClientId("myclient"));
            var users = AdminPermissions.evaluator(session, realmModel, auth).users();
            var filter = Map.of(UserModel.USERNAME, target.getUsername(), UserModel.EXACT, "true");
            assertAll(
                    () -> assertEquals(visible, users.canView(target)),
                    () -> assertEquals(visible ? List.of(memberId) : List.of(),
                            session.users().searchForUserStream(realmModel, filter).map(UserModel::getId).toList()),
                    () -> assertEquals(visible ? 1 : 0, session.users().getUsersCount(realmModel, filter)));
        }
    }

    @ParameterizedTest
    @EnumSource(DecisionStrategy.class)
    public void noMatchingSubjectEvenWhenBothContextConditionsGrant(DecisionStrategy strategy) {
        assertMemberDecision(aggregate(POSITIVE, strategy, userPolicy(POSITIVE, false),
                timePolicy(POSITIVE, true), regexPolicy(POSITIVE, true)), Outcome.IMPLICIT_DENIAL);
    }

    @ParameterizedTest
    @EnumSource(DecisionStrategy.class)
    public void noMatchingSubjectEvenWhenContextDenies(DecisionStrategy strategy) {
        assertMemberDecision(aggregate(POSITIVE, strategy, userPolicy(POSITIVE, false),
                timePolicy(POSITIVE, false)), Outcome.IMPLICIT_DENIAL);
    }

    @ParameterizedTest
    @CsvSource({
            "AFFIRMATIVE, false, false, GRANT",
            "UNANIMOUS,   true,  true,  GRANT",
            "UNANIMOUS,   true,  false, EXPLICIT_DENIAL",
            "CONSENSUS,   true,  false, GRANT",
            "CONSENSUS,   false, false, EXPLICIT_DENIAL"
    })
    public void matchingSubjectUsesAggregateStrategy(DecisionStrategy strategy, boolean timeMatches, boolean regexMatches, Outcome expected) {
        assertMemberDecision(aggregate(POSITIVE, strategy, userPolicy(POSITIVE, true),
                timePolicy(POSITIVE, timeMatches), regexPolicy(POSITIVE, regexMatches)), expected);
    }

    @Test
    public void memberAggregateUsesSimulatedContextAttributes() {
        RegexPolicyRepresentation condition = new RegexPolicyRepresentation();
        condition.setName("Simulated department");
        condition.setTargetContextAttributes(true);
        condition.setTargetClaim("department");
        condition.setPattern("Accounting");
        try (Response response = getPolicies().regex().create(condition)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        var aggregate = createAggregatedPolicy(adminPermissionsClient, "Department requirement", POSITIVE, UNANIMOUS, condition.getName());
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), aggregate);

        PolicyEvaluationRequest request = new PolicyEvaluationRequest();
        request.setUserId(adminId);
        request.setResourceType(USERS_RESOURCE_TYPE);
        request.addResource(member.getId(), VIEW);
        request.setContext(Map.of("attributes", Map.of("department", "Engineering")));
        assertEquals(DecisionEffect.DENY, getPolicies().evaluate(request).getStatus());
        request.setContext(Map.of("attributes", Map.of("department", "Accounting")));
        assertEquals(DecisionEffect.PERMIT, getPolicies().evaluate(request).getStatus());
    }

    @ParameterizedTest
    @CsvSource({"POSITIVE, true, GRANT", "NEGATIVE, true, EXPLICIT_DENY", "POSITIVE, false, NO_GRANT"})
    public void memberPermissionUsesTheFinalDecisionOfEachPolicy(Logic scriptLogic, boolean userMatches, GroupMemberDecision expected) {
        var script = scriptPolicy(scriptLogic, "last-decision-policy.js");
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), script, userPolicy(POSITIVE, userMatches));

        PolicyEvaluationRequest request = new PolicyEvaluationRequest();
        request.setUserId(adminId);
        request.setResourceType(USERS_RESOURCE_TYPE);
        request.addResource(member.getId(), VIEW);
        var result = getPolicies().evaluate(request).getResults().get(0);
        var decisions = result.getPolicies().stream().map(policy -> policy.getMemberScopeDecision()).toList();
        assertEquals(List.of(expected.name()), decisions);

        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        assertVisibility(users, member, expected == GroupMemberDecision.GRANT);
        assertVisibility(users, shared, !expected.blocksOtherGrants());
    }

    @ParameterizedTest
    @CsvSource({
            "true,  POSITIVE, true,  true",
            "true,  POSITIVE, false, false",
            "true,  NEGATIVE, false, true",
            "false, POSITIVE, true,  false"
    })
    public void directUserPermissionRequiresBothSelectorAndTime(boolean selected, Logic logic, boolean active, boolean visible) {
        var selector = userPolicy(POSITIVE, selected);
        var time = timePolicy(logic, active);
        createPermission(adminPermissionsClient, Set.of(member.getId(), shared.getId()), USERS_RESOURCE_TYPE, Set.of(VIEW), selector, time);

        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        assertVisibility(users, member, visible);
        assertVisibility(users, shared, visible);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void failedUserSelectorStillRestrictsAnIndependentGroupGrant(boolean requiresTarget) {
        var otherAdmin = createAggregatedPolicy(adminPermissionsClient, "Other administrator", POSITIVE, UNANIMOUS, userPolicy(POSITIVE, false).getName());
        var condition = requiresTarget ? resourcePolicy() : timePolicy(POSITIVE, true);
        createPermission(adminPermissionsClient, shared.getId(), USERS_RESOURCE_TYPE, Set.of(VIEW), otherAdmin, condition);

        assertVisibility(delegatedAdmin.realm(realm.getName()).users(), shared, false);
    }

    @Test
    public void negativeUserAggregateAccountsForMatchingTime() {
        var group = createGroupPolicy(realm, adminPermissionsClient, "Unmatched group", POSITIVE, groupUnderTest.getId());
        var exclude = aggregate(NEGATIVE, DecisionStrategy.AFFIRMATIVE, group, timePolicy(POSITIVE, true));
        createPermission(adminPermissionsClient, member.getId(), USERS_RESOURCE_TYPE, Set.of(VIEW), exclude);

        assertVisibility(delegatedAdmin.realm(realm.getName()).users(), member, false);
    }

    @Test
    public void negativeUserAggregateCannotInvertAnUnknownCondition() {
        var exclude = aggregate(NEGATIVE, DecisionStrategy.AFFIRMATIVE, userPolicy(POSITIVE, false), resourcePolicy());
        createPermission(adminPermissionsClient, adminId, USERS_RESOURCE_TYPE, Set.of(VIEW), exclude);

        var admin = realm.admin().users().get(adminId).toRepresentation();
        assertVisibility(delegatedAdmin.realm(realm.getName()).users(), admin, false);
    }

    @Test
    public void resourceDependentPolicyRequiresATargetDuringPartialEvaluation() {
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), resourcePolicy());

        runOnServer.run(new CheckResourcePolicy(realm.getName(), adminId));
    }

    @ParameterizedTest
    @EnumSource(Logic.class)
    public void nestedResourcePolicyUsesTheTargetForDirectChecksOnly(Logic outerLogic) {
        realm.admin().users().get(adminId).joinGroup(groupUnderTest.getId());
        var inner = createAggregatedPolicy(adminPermissionsClient, "Self access", POSITIVE, UNANIMOUS, resourcePolicy().getName());
        var outer = createAggregatedPolicy(adminPermissionsClient, "Nested self access", outerLogic, UNANIMOUS, inner.getName());
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), outer);

        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        String permitted = outerLogic == POSITIVE ? adminId : member.getId();
        String denied = outerLogic == POSITIVE ? member.getId() : adminId;
        assertAll(
                () -> assertEquals(permitted, users.get(permitted).toRepresentation().getId()),
                () -> assertThrows(ForbiddenException.class, () -> users.get(denied).toRepresentation()),
                () -> assertEquals(List.of(independentMember.getId()), users.list().stream().map(UserRepresentation::getId).toList()),
                () -> assertEquals(1, users.count()));
    }

    private PolicyRepresentation resourcePolicy() {
        PolicyRepresentation policy = new PolicyRepresentation();
        policy.setName("Requires a resource");
        policy.setType("script-scripts/resource-policy.js");
        try (Response response = getPolicies().create(policy)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        return policy;
    }

    private record CheckResourcePolicy(String realmName, String subjectId) implements RunOnServer {
        @Override
        public void run(KeycloakSession session) {
            var realmModel = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realmModel);
            var subject = session.users().getUserById(realmModel, subjectId);
            AdminPermissionsSchema.setAdminUser(session, subject);

            assertTrue(AdminPermissionsSchema.SCHEMA.isPartialEvaluationActive(session, AdminPermissionsSchema.USERS));
            session.users().getUsersCount(realmModel);
            assertNull(session.getAttribute("test.resource-policy.missing-resource"), "Resource-dependent policy ran without a target resource");
        }
    }

    @Test
    public void consensusTieDeniesTargetedAdmin() {
        assertMemberDecision(aggregate(POSITIVE, DecisionStrategy.CONSENSUS,
                userPolicy(POSITIVE, true), timePolicy(POSITIVE, false)), Outcome.EXPLICIT_DENIAL);
    }

    @ParameterizedTest
    @CsvSource({"true, GRANT", "false, EXPLICIT_DENIAL"})
    public void contextOnlyAggregateAppliesWithoutSubjectSelectors(boolean matches, Outcome expected) {
        assertMemberDecision(aggregate(POSITIVE, UNANIMOUS, timePolicy(POSITIVE, matches), regexPolicy(POSITIVE, true)), expected);
    }

    @ParameterizedTest
    @CsvSource({
            "true,  UNANIMOUS,   EXPLICIT_DENIAL",
            "true,  AFFIRMATIVE, GRANT",
            "true,  CONSENSUS,   EXPLICIT_DENIAL",
            "false, UNANIMOUS,   IMPLICIT_DENIAL"
    })
    public void negativeSubjectSelectionUsesTheRoleMatchBeforeInversion(boolean holdsRole, DecisionStrategy strategy, Outcome expected) {
        assertMemberDecision(aggregate(POSITIVE, strategy,
                rolePolicy(NEGATIVE, holdsRole), timePolicy(POSITIVE, true)), expected);
    }

    @ParameterizedTest
    @CsvSource({"UNANIMOUS, EXPLICIT_DENIAL", "AFFIRMATIVE, GRANT", "CONSENSUS, EXPLICIT_DENIAL"})
    public void oneOfTwoSubjectSelectorsMatches(DecisionStrategy strategy, Outcome expected) {
        assertMemberDecision(aggregate(POSITIVE, strategy,
                userPolicy(POSITIVE, true), rolePolicy(POSITIVE, false)), expected);
    }

    @ParameterizedTest
    @CsvSource({"false, false, IMPLICIT_DENIAL", "true, false, GRANT", "true, true, EXPLICIT_DENIAL"})
    public void negativeAggregateInvertsOnlyAnApplicableDecision(boolean subjectMatches, boolean contextMatches, Outcome expected) {
        assertMemberDecision(aggregate(NEGATIVE, UNANIMOUS,
                userPolicy(POSITIVE, subjectMatches), timePolicy(POSITIVE, contextMatches)), expected);
    }

    @Test
    public void unmatchedNestedSubjectDoesNotTargetTheAdmin() {
        var inner = aggregate(POSITIVE, UNANIMOUS, userPolicy(POSITIVE, false), timePolicy(POSITIVE, false));
        var outer = aggregate(POSITIVE, DecisionStrategy.AFFIRMATIVE, inner, regexPolicy(POSITIVE, true));
        assertMemberDecision(outer, Outcome.IMPLICIT_DENIAL);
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
        return scriptPolicy(logic, matches ? "default-policy.js" : "deny-policy.js");
    }

    private PolicyRepresentation scriptPolicy(Logic logic, String fileName) {
        PolicyRepresentation policy = new PolicyRepresentation();
        policy.setName("Script decision");
        policy.setType("script-scripts/" + fileName);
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
        createGroupPermission(groupUnderTest, Set.of(VIEW_MEMBERS), policy);
        UsersResource users = delegatedAdmin.realm(realm.getName()).users();
        assertAll(expected.name(),
                () -> assertVisibility(users, member, expected == Outcome.GRANT),
                () -> assertVisibility(users, shared, expected != Outcome.EXPLICIT_DENIAL),
                () -> assertVisibility(users, independentMember, true));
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
}
