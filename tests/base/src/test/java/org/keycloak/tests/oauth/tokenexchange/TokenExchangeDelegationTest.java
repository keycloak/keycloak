package org.keycloak.tests.oauth.tokenexchange;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import jakarta.ws.rs.core.Response;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.common.Profile;
import org.keycloak.common.constants.ServiceAccountConstants;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.CibaConfig;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.Constants;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.grants.ciba.CibaGrantTypeFactory;
import org.keycloak.protocol.oidc.grants.ciba.channel.AuthenticationChannelResponse;
import org.keycloak.protocol.oidc.grants.ciba.endpoints.ClientNotificationEndpointRequest;
import org.keycloak.protocol.oidc.mappers.AudienceProtocolMapper;
import org.keycloak.protocol.oidc.mappers.HardcodedClaim;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.protocol.oidc.mappers.ParameterizedScopeUserPropertyMapper;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.EventRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.authorization.ClientPolicyRepresentation;
import org.keycloak.representations.idm.authorization.Logic;
import org.keycloak.representations.idm.authorization.ScopePermissionRepresentation;
import org.keycloak.representations.idm.authorization.UserPolicyRepresentation;
import org.keycloak.representations.oidc.TokenMetadataRepresentation;
import org.keycloak.services.clientpolicy.condition.AnyClientConditionFactory;
import org.keycloak.services.clientpolicy.executor.RejectMayActClaimExecutor;
import org.keycloak.services.clientpolicy.executor.RejectMayActClaimExecutorFactory;
import org.keycloak.testframework.annotations.InjectClient;
import org.keycloak.testframework.annotations.InjectEvents;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.events.Events;
import org.keycloak.testframework.oauth.CibaProvider;
import org.keycloak.testframework.oauth.DefaultOAuthClientConfiguration;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectCibaProvider;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ClientConfig;
import org.keycloak.testframework.realm.ClientPolicyBuilder;
import org.keycloak.testframework.realm.ClientProfileBuilder;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.page.OAuthGrantPage;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.admin.authz.fgap.PermissionTestUtils;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.AccountHelper;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;
import org.keycloak.testsuite.util.oauth.AuthorizationEndpointResponse;
import org.keycloak.testsuite.util.oauth.IntrospectionResponse;
import org.keycloak.testsuite.util.oauth.LogoutResponse;
import org.keycloak.testsuite.util.oauth.ciba.AuthenticationRequestAcknowledgement;

import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.keycloak.representations.IDToken.ACT;
import static org.keycloak.representations.IDToken.MAY_ACT;
import static org.keycloak.representations.IDToken.PREFERRED_USERNAME;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertActPresent;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertMayActNotPresent;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertMayActPresent;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertScopeContains;
import static org.keycloak.tests.oauth.tokenexchange.DelegationAssertions.assertScopeNotContains;

/**
 *
 * @author rmartinc
 */
@KeycloakIntegrationTest(config = TokenExchangeDelegationTest.TokenExchangeDelegationServerConfig.class)
public class TokenExchangeDelegationTest {

    private static final String USERNAME = "test-user@localhost";
    private static final String PASSWORD = "password";

    @InjectRealm(config = TokenExchangeDelegationRealmConfig.class)
    ManagedRealm realm;

    @InjectOAuthClient(config = TestOAuthClientConfig.class)
    OAuthClient oauth;

    @InjectUser(config = AdministratorUserConfig.class)
    ManagedUser administrator;

    @InjectClient(config = AdminClientConfig.class, ref = "adminApp")
    ManagedClient adminApp;

    @InjectClient(config = ServiceAccountClientConfig.class, ref = "serviceAccountApp")
    ManagedClient serviceAccountApp;

    @InjectEvents
    protected Events events;

    @InjectCibaProvider
    protected CibaProvider ciba;

    @InjectPage
    protected OAuthGrantPage grantPage;

    @AfterEach
    public void afterEach() {
        AccountHelper.logout(realm.admin(), USERNAME);
        List<Map<String, Object>> consents = AccountHelper.getUserConsents(realm.admin(), USERNAME);
        if (consents.stream().anyMatch(m -> oauth.getClientId().equals(m.get("clientId")))) {
            AccountHelper.revokeConsents(realm.admin(), USERNAME, oauth.getClientId());
        }
        oauth.responseType(OAuth2Constants.CODE);
    }

    @Test
    public void delegationWithoutFGAPEnabled() {
        // disable FGAP V2 - delegation requires it, so the scope should be silently dropped
        realm.updateWithCleanup(r -> r.adminPermissionsEnabled(false));

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationNoDelegatePermission() {
        // request delegation with a user that has no delegate permission
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void userDelegationRejectsServiceAccountUsername() {
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        ClientPolicyRepresentation clientPolicy = PermissionTestUtils.createClientPolicy(realm, adminPerms,
                "SA Client Policy", serviceAccountApp.getClientId());
        PermissionTestUtils.createAllPermission(adminPerms, AdminPermissionsSchema.USERS_RESOURCE_TYPE,
                clientPolicy, Set.of(AdminPermissionsSchema.DELEGATE));

        String serviceAccountUsername = ServiceAccountConstants.SERVICE_ACCOUNT_USER_PREFIX + serviceAccountApp.getClientId();

        // user-delegation with a service-account username is rejected even with delegation permission
        final String userScope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + serviceAccountUsername;
        AccessTokenResponse res = loginWithDelegation(userScope, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), userScope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
        EventAssertion.assertSuccess(events.poll()).type(EventType.LOGOUT);

        // client-delegation with the same client works
        final String clientScope = OIDCLoginProtocolFactory.CLIENT_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + serviceAccountApp.getClientId();
        res = loginWithDelegation(clientScope, grants -> MatcherAssert.assertThat(grants,
                Matchers.hasItem("Allow " + serviceAccountApp.getClientId() + " to act on your behalf?")));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), clientScope);

        logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegation() {
        ScopePermissionRepresentation permission = addDelegationPermission();

        // request the delegation to administrator and accept the delegation
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // refresh the token
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // perform the token exchange with delegation
        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken());

        // remove the delegation permission and refresh the token
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(permission.getId()).remove();
        res = oauth.doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // token exchange does not work without "may_act" claim
        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE).send();
        assertExchangeError(tokenExchangeRes, Errors.INVALID_TOKEN,
                "The subject_token carries no may_act claim, so the user did not consent to this delegation");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationFGAP() throws Exception {

        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation policy = PermissionTestUtils.createUserPolicy(realm, adminPerms, "Administrator Policy", administrator.getId());
        String subjectUserId = AdminApiUtil.findUserByUsername(realm.admin(), USERNAME).getId();
        ScopePermissionRepresentation permission = PermissionTestUtils.createPermission(adminPerms, subjectUserId,
                AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(AdminPermissionsSchema.DELEGATE), policy);

        // request the delegation to administrator and accept the delegation
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // refresh the token
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // perform the token exchange with delegation
        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken());

        // remove the delegation permission and refresh the token
        adminPerms.authorization().permissions().scope().findById(permission.getId()).remove();
        res = oauth.doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // token exchange does not work without "may_act" claim
        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE).send();
        assertExchangeError(tokenExchangeRes, Errors.INVALID_TOKEN,
                "The subject_token carries no may_act claim, so the user did not consent to this delegation");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationFGAPDelegateMembersViaGroup() throws Exception {

        // create a group and add the subject user as member
        GroupRepresentation group = new GroupRepresentation();
        group.setName("delegation-group");
        try (Response response = realm.admin().groups().add(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }
        String subjectUserId = AdminApiUtil.findUserByUsername(realm.admin(), USERNAME).getId();
        realm.admin().users().get(subjectUserId).joinGroup(group.getId());

        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation policy = PermissionTestUtils.createUserPolicy(realm, adminPerms, "Administrator Policy", administrator.getId());
        ScopePermissionRepresentation permission = PermissionTestUtils.createPermission(adminPerms, group.getId(),
                AdminPermissionsSchema.GROUPS_RESOURCE_TYPE, Set.of(AdminPermissionsSchema.DELEGATE_MEMBERS), policy);

        // request the delegation to administrator and accept the delegation
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // perform the token exchange with delegation
        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken());

        // remove the permission and verify delegation stops working on refresh
        adminPerms.authorization().permissions().scope().findById(permission.getId()).remove();
        res = oauth.doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationFGAPImpersonateDoesNotGrantDelegation() throws Exception {

        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation policy = PermissionTestUtils.createUserPolicy(realm, adminPerms, "Administrator Policy", administrator.getId());
        String subjectUserId = AdminApiUtil.findUserByUsername(realm.admin(), USERNAME).getId();
        PermissionTestUtils.createPermission(adminPerms, subjectUserId,
                AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(AdminPermissionsSchema.IMPERSONATE), policy);

        // delegation scope should be silently dropped since only impersonate is granted, not delegate
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationFGAPDeniedByNegativePolicy() throws Exception {

        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation allowPolicy = PermissionTestUtils.createUserPolicy(realm, adminPerms, "Allow Administrator Policy", administrator.getId());
        UserPolicyRepresentation denyPolicy = PermissionTestUtils.createUserPolicy(Logic.NEGATIVE, realm, adminPerms, "Deny Administrator Policy", administrator.getId());

        // grant delegate on all users
        PermissionTestUtils.createAllPermission(adminPerms, AdminPermissionsSchema.USERS_RESOURCE_TYPE, allowPolicy, Set.of(AdminPermissionsSchema.DELEGATE));

        // deny delegate on the specific user
        String subjectUserId = AdminApiUtil.findUserByUsername(realm.admin(), USERNAME).getId();
        PermissionTestUtils.createPermission(adminPerms, subjectUserId,
                AdminPermissionsSchema.USERS_RESOURCE_TYPE, Set.of(AdminPermissionsSchema.DELEGATE), denyPolicy);

        // delegation scope should be silently dropped due to negative policy on the specific user
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationImplicit() {
        ScopePermissionRepresentation permission = addDelegationPermission();

        // enable implicit flow for the client
        ClientRepresentation clientRep = oauth.clientResource().toRepresentation();
        clientRep.setImplicitFlowEnabled(Boolean.TRUE);
        oauth.clientResource().update(clientRep);
        realm.cleanup().add(r -> {
            clientRep.setImplicitFlowEnabled(Boolean.FALSE);
            r.clients().get(clientRep.getId()).update(clientRep);
        });

        // request the delegation to administrator and accept the delegation using implicit
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        oauth.scope(scope).responseType(OAuth2Constants.TOKEN).openLoginForm();
        oauth.fillLoginForm(USERNAME, PASSWORD);
        grantPage.assertCurrent();
        List<String> grants = grantPage.getDisplayedGrants();
        MatcherAssert.assertThat(grants, Matchers.hasItem("Delegate token to administrator administrator?"));
        grantPage.accept();

        AuthorizationEndpointResponse res = new AuthorizationEndpointResponse(oauth);

        Assertions.assertTrue(res.isRedirected());
        Assertions.assertNotNull(res.getAccessToken());
        AccessToken token = oauth.verifyToken(res.getAccessToken());
        assertScopeContains(token.getScope(), scope);
        assertMayActPresent(token, administrator.getId());

        // logout
        AdminApiUtil.findUserByUsernameId(realm.admin(), USERNAME).logout();

        // remove the delegation permission and try again
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(permission.getId()).remove();

        oauth.scope(scope).responseType(OAuth2Constants.TOKEN).openLoginForm();
        oauth.fillLoginForm(USERNAME, PASSWORD);
        res = new AuthorizationEndpointResponse(oauth);

        Assertions.assertTrue(res.isRedirected());
        Assertions.assertNotNull(res.getAccessToken());
        token = oauth.verifyToken(res.getAccessToken());
        assertScopeNotContains(token.getScope(), scope);
        assertMayActNotPresent(token);

        // logout
        AdminApiUtil.findUserByUsernameId(realm.admin(), USERNAME).logout();
    }

    @Test
    public void introspectionMapperCannotOverwriteDelegationActor() {
        addDelegationPermission();

        ProtocolMapperModel actorMapper = HardcodedClaim.create(
                "introspection-act-sub-mapper", "act.sub", "mapper-actor", "String", false, false, true);

        String clientId = oauth.getClientId();
        String mapperId;
        try (Response response = oauth.clientResource().getProtocolMappers()
                .createMapper(ModelToRepresentation.toRepresentation(actorMapper))) {
            Assertions.assertEquals(201, response.getStatus(), "Mapper creation should succeed");
            mapperId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> AdminApiUtil.findClientByClientId(r, clientId).getProtocolMappers().delete(mapperId));

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());

        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken());

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationWithPreferredUsernameMapper() {
        addDelegationPermission();

        String delegationScopeId = findDelegationScopeId();
        ProtocolMapperModel preferredUsernameMapper = ParameterizedScopeUserPropertyMapper.create(
                "may_act preferred_username", "username",
                MAY_ACT + "." + PREFERRED_USERNAME, "String",
                true, true, true);

        try (var response = realm.admin().clientScopes().get(delegationScopeId).getProtocolMappers()
                .createMapper(ModelToRepresentation.toRepresentation(preferredUsernameMapper))) {
            Assertions.assertEquals(201, response.getStatus(), "Mapper creation should succeed");
        }
        realm.cleanup().add(r -> {
            r.clientScopes().get(delegationScopeId).getProtocolMappers()
                    .getMappers().stream()
                    .filter(m -> "may_act preferred_username".equals(m.getName()))
                    .findFirst()
                    .ifPresent(m -> r.clientScopes().get(delegationScopeId).getProtocolMappers().delete(m.getId()));
        });

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);

        AccessToken token = oauth.verifyToken(res.getAccessToken());
        assertMayActPresent(token, administrator.getId(), null, administrator.getUsername());

        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);

        AccessToken refreshedToken = oauth.verifyToken(res.getAccessToken());
        assertMayActPresent(refreshedToken, administrator.getId(), null, administrator.getUsername());

        // perform the token exchange with delegation
        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken(),
                teToken -> assertActPresent(teToken, administrator.getId(), null, administrator.getUsername()));

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationDroppedWhenTargetUserRecreated() {
        String tempUsername = "temp-delegate";

        String tempUserId = createUser(tempUsername);
        ScopePermissionRepresentation oldPermission = addDelegationPermission(tempUserId, "Temp Delegate Policy");

        // login with delegation to temp user and accept consent
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + tempUsername;
        AccessTokenResponse res = loginWithDelegation(scope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))));

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), tempUserId);

        // refresh with the original user still in place - should succeed
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), tempUserId);

        // remove stale permission, delete the temp user and recreate with the same username (new UUID)
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(oldPermission.getId()).remove();
        realm.admin().users().get(tempUserId).remove();
        String newUserId = recreateUserWithDelegation(tempUsername);

        // refresh - FGAP passes but identity pinning detects the mismatch, scope dropped
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // revoke consent and re-authorize within the same SSO session;
        // fresh auth clears the stale pin, so re-consent works with the new identity
        AccountHelper.revokeConsents(realm.admin(), USERNAME, oauth.getClientId());
        res = loginWithDelegation(scope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))), false);

        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), newUserId);

        // refresh with the re-pinned identity should succeed
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), newUserId);

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationDroppedWhenTargetUserRecreatedBeforeCodeExchange() {
        String tempUsername = "temp-delegate-code";

        String tempUserId = createUser(tempUsername);
        ScopePermissionRepresentation oldPermission = addDelegationPermission(tempUserId, "Temp Delegate Policy Code");

        // authorize with delegation to the temp user, but hold on to the code without redeeming it yet
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + tempUsername;
        oauth.scope(scope).openLoginForm();
        oauth.fillLoginForm(USERNAME, PASSWORD);
        grantPage.assertCurrent();
        MatcherAssert.assertThat(grantPage.getDisplayedGrants(), Matchers.hasItem(Matchers.containsString("Delegate token")));
        grantPage.accept();
        events.poll();
        String code = oauth.parseLoginResponse().getCode();

        // attacker window: target user is deleted and recreated with the same username before the code is redeemed
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(oldPermission.getId()).remove();
        realm.admin().users().get(tempUserId).remove();
        recreateUserWithDelegation(tempUsername);

        // redeem the code - identity pinning must reject the scope for the recreated identity even on first issuance
        AccessTokenResponse res = oauth.doAccessTokenRequest(code);
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationDroppedOnCrossClientIntrospectionAfterTargetUserRecreated() {
        String tempUsername = "temp-delegate-introspect";
        String tempUserId = createUser(tempUsername);
        ScopePermissionRepresentation oldPermission = addDelegationPermission(tempUserId, "Temp Delegate Policy Introspect");

        // login with delegation to the temp user and accept consent
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + tempUsername;
        AccessTokenResponse res = loginWithDelegation(scope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))));
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), tempUserId);

        // remove stale permission, delete the temp user and recreate with the same username (new UUID)
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(oldPermission.getId()).remove();
        realm.admin().users().get(tempUserId).remove();
        recreateUserWithDelegation(tempUsername);

        // a different client (not the one the token was issued to) introspects the already-issued access token;
        // identity pinning must be enforced using the token's own client session, not the introspecting client
        createIntrospectingClient("cross-client-introspector", "cross-client-secret");
        IntrospectionResponse introspectRes;
        try {
            introspectRes = oauth.client("cross-client-introspector", "cross-client-secret")
                    .doIntrospectionAccessTokenRequest(res.getAccessToken());
        } finally {
            oauth.client("test-app", "test-secret");
        }
        Assertions.assertTrue(introspectRes.isSuccess());
        try {
            // introspection's "scope" field is copied verbatim from the original token and isn't re-validated;
            // may_act is added by a mapper driven by the freshly re-resolved scopes, so it reflects the pin check
            TokenMetadataRepresentation rep = introspectRes.asTokenMetadata();
            Assertions.assertTrue(rep.isActive(), "Token must still be reported as active");
            assertMayActNotPresent(rep);
        } catch (IOException e) {
            Assertions.fail(e);
        }

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void delegationOfflineSessionPinSyncedOnReauthorization() {
        // offline tokens need both the client scope and the user role, granted at runtime to not replace the defaults
        String offlineScopeId = AdminApiUtil.findClientScopeByName(realm.admin(), OAuth2Constants.OFFLINE_ACCESS).toRepresentation().getId();
        AdminApiUtil.findClientByClientId(realm.admin(), oauth.getClientId()).addOptionalClientScope(offlineScopeId);
        realm.cleanup().add(r -> AdminApiUtil.findClientByClientId(r, oauth.getClientId()).removeOptionalClientScope(offlineScopeId));

        RoleRepresentation offlineRole = AdminApiUtil.findRealmRoleByName(realm.admin(), Constants.OFFLINE_ACCESS_ROLE).toRepresentation();
        AdminApiUtil.findUserByUsernameId(realm.admin(), USERNAME).roles().realmLevel().add(List.of(offlineRole));
        realm.cleanup().add(r -> AdminApiUtil.findUserByUsernameId(r, USERNAME).roles().realmLevel().remove(List.of(offlineRole)));

        String tempUsername = "temp-delegate-offline";
        String tempUserId = createUser(tempUsername);
        ScopePermissionRepresentation oldPermission = addDelegationPermission(tempUserId, "Temp Delegate Policy Offline");

        final String delegationScope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + tempUsername;
        final String scope = delegationScope + " " + OAuth2Constants.OFFLINE_ACCESS;

        // plain login first - an SSO session created by the offline request itself is removed again right away
        loginWithDelegation(delegationScope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))));

        // offline_access in the existing SSO session creates the offline client session
        AccessTokenResponse res = loginWithDelegation(scope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))), false);
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), delegationScope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), tempUserId);

        // remove stale permission, delete the temp user and recreate with the same username (new UUID)
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(oldPermission.getId()).remove();
        realm.admin().users().get(tempUserId).remove();
        String newUserId = recreateUserWithDelegation(tempUsername);

        // stale pin on the offline session - delegation is dropped, not followed to the recreated user
        AccessTokenResponse staleRefresh = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(staleRefresh.isSuccess(), staleRefresh.getError() + " - " + staleRefresh.getErrorDescription());
        assertScopeNotContains(staleRefresh.getScope(), delegationScope);
        assertMayActNotPresent(oauth.verifyToken(staleRefresh.getAccessToken()));

        // refreshing again must not clear the pin
        staleRefresh = oauth.scope(null).doRefreshTokenRequest(staleRefresh.getRefreshToken());
        Assertions.assertTrue(staleRefresh.isSuccess(), staleRefresh.getError() + " - " + staleRefresh.getErrorDescription());
        assertScopeNotContains(staleRefresh.getScope(), delegationScope);
        assertMayActNotPresent(oauth.verifyToken(staleRefresh.getAccessToken()));

        // an authorization without the delegation scope has no pin to sync and must not clear the existing one
        oauth.scope(OAuth2Constants.OFFLINE_ACCESS).openLoginForm();
        events.poll();
        oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        events.poll();

        staleRefresh = oauth.scope(null).doRefreshTokenRequest(staleRefresh.getRefreshToken());
        Assertions.assertTrue(staleRefresh.isSuccess(), staleRefresh.getError() + " - " + staleRefresh.getErrorDescription());
        assertScopeNotContains(staleRefresh.getScope(), delegationScope);
        assertMayActNotPresent(oauth.verifyToken(staleRefresh.getAccessToken()));

        // re-authorize in the same SSO session - fresh auth re-pins to the recreated identity
        AccessTokenResponse res2 = loginWithDelegation(scope, grants ->
                MatcherAssert.assertThat(grants, Matchers.hasItem(Matchers.containsString("Delegate token"))), false);
        Assertions.assertTrue(res2.isSuccess(), res2.getError() + " - " + res2.getErrorDescription());
        assertScopeContains(res2.getScope(), delegationScope);
        assertMayActPresent(oauth.verifyToken(res2.getAccessToken()), newUserId);

        // the reused offline client session must have picked up the new pin
        AccessTokenResponse offlineRefresh = oauth.scope(null).doRefreshTokenRequest(staleRefresh.getRefreshToken());
        Assertions.assertTrue(offlineRefresh.isSuccess(), offlineRefresh.getError() + " - " + offlineRefresh.getErrorDescription());
        assertScopeContains(offlineRefresh.getScope(), delegationScope);
        assertMayActPresent(oauth.verifyToken(offlineRefresh.getAccessToken()), newUserId);

        LogoutResponse logout = oauth.doLogout(res2.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void cibaDelegationNoDelegatePermission() throws Exception {

        // request delegation with a user that has no delegate permission
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        oauth.scope(scope);
        AuthenticationRequestAcknowledgement response = oauth.ciba().backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("asdfghjkl")
                .clientNotificationToken("client-notification-token")
                .additionalParams(Map.of("user_device", "mobile"))
                .send();
        Assertions.assertTrue(response.isSuccess());
        Assertions.assertNotNull(response.getAuthReqId());

        CibaProvider.CibaAuthenticationChannelRequest clientAuthenticationChannelReq = ciba.getAuthChannel("asdfghjkl");
        Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                oauth.ciba().doAuthenticationChannelCallback(clientAuthenticationChannelReq.getBearerToken(), AuthenticationChannelResponse.Status.SUCCEED));

        ClientNotificationEndpointRequest pushedClientNotification = ciba.getPushedCibaClientNotification("client-notification-token");
        Assertions.assertEquals(pushedClientNotification.getAuthReqId(), response.getAuthReqId());

        // delegation scope should not be present as user has no delegate permission
        AccessTokenResponse res = oauth.ciba().doBackchannelAuthenticationTokenRequest(response.getAuthReqId());
        Assertions.assertTrue(res.isSuccess());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void cibaDelegation() throws Exception {
        ScopePermissionRepresentation permission = addDelegationPermission();

        // client Backchannel Authentication Request
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        oauth.scope(scope);
        AuthenticationRequestAcknowledgement response = oauth.ciba().backchannelAuthenticationRequest(USERNAME)
                .bindingMessage("asdfghjkl")
                .clientNotificationToken("client-notification-token")
                .additionalParams(Map.of("user_device", "mobile"))
                .send();
        Assertions.assertTrue(response.isSuccess());
        Assertions.assertNotNull(response.getAuthReqId());

        // client Authentication Channel Request
        CibaProvider.CibaAuthenticationChannelRequest clientAuthenticationChannelReq = ciba.getAuthChannel("asdfghjkl");
        Assertions.assertTrue(clientAuthenticationChannelReq.getRequest().getConsentRequired());
        assertScopeContains(clientAuthenticationChannelReq.getRequest().getScope(), scope);

        // client Authentication Channel completed
        Assertions.assertEquals(Response.Status.OK.getStatusCode(),
                oauth.ciba().doAuthenticationChannelCallback(clientAuthenticationChannelReq.getBearerToken(), AuthenticationChannelResponse.Status.SUCCEED));

        // Check clientNotification exists now for our authReqId
        ClientNotificationEndpointRequest pushedClientNotification = ciba.getPushedCibaClientNotification("client-notification-token");
        Assertions.assertEquals(pushedClientNotification.getAuthReqId(), response.getAuthReqId());

        // client Token Request should be OK now
        AccessTokenResponse res = oauth.ciba().doBackchannelAuthenticationTokenRequest(response.getAuthReqId());
        Assertions.assertTrue(res.isSuccess());
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.AUTHREQID_TO_TOKEN)
                .hasSessionId()
                .hasIpAddress()
                .hasCodeId()
                .hasUserId()
                .clientId(oauth.getClientId())
                .hasTokenId(Details.REFRESH_TOKEN_ID)
                .hasAccessTokenId(CibaGrantTypeFactory.GRANT_SHORTCUT)
                .details(Details.USERNAME, USERNAME)
                .details(Details.CONSENT, Details.CONSENT_VALUE_CONSENT_GRANTED);
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // refresh the token
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId());

        // perform the token exchange with delegation
        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken());

        // remove the delegation permission and refresh the token
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        adminPerms.authorization().permissions().scope().findById(permission.getId()).remove();
        res = oauth.doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeNotContains(res.getScope(), scope);
        assertMayActNotPresent(oauth.verifyToken(res.getAccessToken()));

        // token exchange does not work without "may_act" claim
        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE).send();
        assertExchangeError(tokenExchangeRes, Errors.INVALID_TOKEN,
                "The subject_token carries no may_act claim, so the user did not consent to this delegation");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void failIfDisabledActor() {
        addDelegationPermission();

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        ProtocolMapperRepresentation audienceMapper = adminApp.admin().getProtocolMappers().getMappers().iterator().next();
        adminApp.admin().getProtocolMappers().delete(audienceMapper.getId());
        adminApp.cleanup().add(c -> c.getProtocolMappers().createMapper(List.of(audienceMapper)));

        String actorToken = getActorToken();
        administrator.updateWithCleanup(user -> user.enabled(false));
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE).send();
        assertExchangeError(tokenExchangeRes, null, Errors.INVALID_TOKEN, "actor_token validation failure");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void failIfInvalidAudienceInActorToken() {
        addDelegationPermission();

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        ProtocolMapperRepresentation audienceMapper = adminApp.admin().getProtocolMappers().getMappers().iterator().next();
        adminApp.admin().getProtocolMappers().delete(audienceMapper.getId());
        adminApp.cleanup().add(c -> c.getProtocolMappers().createMapper(List.of(audienceMapper)));

        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE).send();
        assertExchangeError(tokenExchangeRes, Errors.NOT_ALLOWED, "client is not within the token audience");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void failIfNoAccessTokenRequested() {
        addDelegationPermission();

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE)
                .requestedTokenType(OAuth2Constants.REFRESH_TOKEN_TYPE) // request refresh which is not valid
                .send();
        assertExchangeError(tokenExchangeRes, Errors.INVALID_REQUEST, "requested_token_type unsupported");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void failIfOtherAdminInMayAct() {
        addDelegationPermission();

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);

        String actorToken = getActorToken("otheruser", PASSWORD);
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE)
                .send();
        assertExchangeError(tokenExchangeRes, "otheruser", Errors.INVALID_TOKEN,
                "Actor user is not allowed by the may_act claim inside the subject_token");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void issuerInMayAct() {
        addDelegationPermission();

        // create a hardcoded claim to add the iss of the realm
        ProtocolMapperRepresentation issMapper = new ProtocolMapperRepresentation();
        issMapper.setName("iss-may-act-mapper");
        issMapper.setProtocol("openid-connect");
        issMapper.setProtocolMapper("oidc-hardcoded-claim-mapper");
        Map<String, String> config = new HashMap<>();
        config.put(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "may_act.iss");
        config.put(HardcodedClaim.CLAIM_VALUE, realm.getBaseUrl());
        config.put(OIDCAttributeMapperHelper.JSON_TYPE, "String");
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, Boolean.TRUE.toString());
        issMapper.setConfig(config);
        ClientScopeResource delegationScope = AdminApiUtil.findClientScopeByName(realm.admin(), OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE);
        String issMapperId = ApiUtil.getCreatedId(delegationScope.getProtocolMappers().createMapper(issMapper));
        issMapper.setId(issMapperId);
        realm.cleanup().add(r -> AdminApiUtil.findClientScopeByName(r, OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE)
                .getProtocolMappers().delete(issMapperId));

        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), realm.getBaseUrl(), null);

        tokenExchangeDelegationSuccess(res.getAccessToken(), getActorToken(),
                token -> assertActPresent(token, administrator.getId(), realm.getBaseUrl(), null));

        // change the iss to other url
        issMapper.getConfig().put(HardcodedClaim.CLAIM_VALUE, "http://otheriss");
        delegationScope.getProtocolMappers().update(issMapperId, issMapper);

        // refresh the token
        res = oauth.scope(null).doRefreshTokenRequest(res.getRefreshToken());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertScopeContains(res.getScope(), scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), "http://otheriss", null);

        // check iss is wrong now
        String actorToken = getActorToken();
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(res.getAccessToken())
                .actorToken(actorToken).actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE)
                .send();
        assertExchangeError(tokenExchangeRes, Errors.INVALID_TOKEN, "Invalid issuer in the may_act claim of the subject_token");

        // logout
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void rejectMayActClientPolicySuccess() {
        addDelegationPermission();

        realm.updateWithCleanup(r -> r.clientProfile(ClientProfileBuilder.create().name("executor").executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, null).build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        // normal request should be OK when using common client scopes
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegation(scope);
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), null, null);
        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void rejectMayActClientPolicyConsentParameterForms() {
        addDelegationPermission();

        realm.updateWithCleanup(r -> r.clientProfile(ClientProfileBuilder.create().name("executor").executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, null).build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        // username and email lookups are case insensitive, but the consent note keeps each parameter verbatim
        for (String parameter : List.of(administrator.getEmail(), administrator.getEmail().toUpperCase(),
                administrator.getUsername().toUpperCase())) {
            final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + parameter;
            AccessTokenResponse res = loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                    Matchers.hasItem("Delegate token to administrator " + parameter + "?")));
            Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
            assertScopeContains(res.getScope(), scope);
            assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), null, null);

            LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
            Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
            EventAssertion.assertSuccess(events.poll()).type(EventType.LOGOUT);
        }
    }

    @Test
    public void rejectMayActClientPolicyRejectAny() {
        addDelegationPermission();

        realm.updateWithCleanup(r -> r
                .clientProfile(ClientProfileBuilder.create().name("executor")
                        .executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, new RejectMayActClaimExecutor.Configuration(true, false, false))
                        .build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        // normal request should be rejected as may_act is not allowed by the policy
        final String scope = OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE + ClientScopeModel.VALUE_SEPARATOR + administrator.getUsername();
        AccessTokenResponse res = loginWithDelegationNoEvent(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.hasItem("Delegate token to administrator administrator?")));
        Assertions.assertEquals(Errors.INVALID_REQUEST, res.getError());
        Assertions.assertEquals("The may_act claim is rejected for this client", res.getErrorDescription());
        EventAssertion.assertError(events.poll())
                .type(EventType.CODE_TO_TOKEN_ERROR)
                .clientId("test-app")
                .hasUserId()
                .error(Errors.INVALID_REQUEST)
                .details(Details.REASON, Details.CLIENT_POLICY_ERROR)
                .details(Details.CLIENT_POLICY_ERROR_DETAIL, "The may_act claim is rejected for this client");

        AccountHelper.logout(realm.admin(), USERNAME);
    }

    @Test
    public void rejectMayActClientPolicyPermission() {
        createHardcodedSubMapperForAdministrator();

        // default config checks permission is not granted
        realm.updateWithCleanup(r -> r.clientProfile(ClientProfileBuilder.create().name("executor").executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, null).build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        AccessTokenResponse res = loginWithDelegationNoEvent(null, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertEquals(Errors.INVALID_REQUEST, res.getError());
        Assertions.assertEquals("Invalid may_act sub in the token", res.getErrorDescription());

        AccountHelper.logout(realm.admin(), USERNAME);

        // explicitly do not check permissions and consents
        realm.updateWithCleanup(r -> r.resetClientProfiles().resetClientPolicies()
                .clientProfile(ClientProfileBuilder.create().name("executor")
                        .executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, new RejectMayActClaimExecutor.Configuration(false, true, true))
                        .build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        oauth.scope(null).openLoginForm();
        oauth.fillLoginForm(USERNAME, PASSWORD);
        res = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), null, null);

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    @Test
    public void rejectMayActClientPolicyConsent() {
        addDelegationPermission();
        createHardcodedSubMapperForAdministrator();

        // default config checks consent is not granted
        realm.updateWithCleanup(r -> r.clientProfile(ClientProfileBuilder.create().name("executor").executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, null).build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        AccessTokenResponse res = loginWithDelegationNoEvent(null, grants -> MatcherAssert.assertThat(grants,
                Matchers.not(Matchers.hasItem(Matchers.containsString("Delegate token")))));
        Assertions.assertEquals(Errors.INVALID_REQUEST, res.getError());
        Assertions.assertEquals("Invalid may_act sub in the token", res.getErrorDescription());

        AccountHelper.logout(realm.admin(), USERNAME);

        // explicitly do not check consents
        realm.updateWithCleanup(r -> r.resetClientProfiles().resetClientPolicies()
                .clientProfile(ClientProfileBuilder.create().name("executor")
                        .executor(RejectMayActClaimExecutorFactory.PROVIDER_ID, new RejectMayActClaimExecutor.Configuration(false, false, true))
                        .build())
                .clientPolicy(ClientPolicyBuilder.create().name("policy").condition(AnyClientConditionFactory.PROVIDER_ID, null).profile("executor").build()));

        oauth.scope(null).openLoginForm();
        oauth.fillLoginForm(USERNAME, PASSWORD);
        res = oauth.doAccessTokenRequest(oauth.parseLoginResponse().getCode());
        Assertions.assertTrue(res.isSuccess(), res.getError() + " - " + res.getErrorDescription());
        assertMayActPresent(oauth.verifyToken(res.getAccessToken()), administrator.getId(), null, null);

        LogoutResponse logout = oauth.doLogout(res.getRefreshToken());
        Assertions.assertTrue(logout.isSuccess(), logout.getError() + " - " + logout.getErrorDescription());
    }

    private ScopePermissionRepresentation addDelegationPermission() {
        return addDelegationPermission(administrator.getId(), "Administrator Policy");
    }

    private ScopePermissionRepresentation addDelegationPermission(String userId, String policyName) {
        ClientResource adminPerms = AdminApiUtil.findClientByClientId(realm.admin(), Constants.ADMIN_PERMISSIONS_CLIENT_ID);
        UserPolicyRepresentation policy = PermissionTestUtils.createUserPolicy(realm, adminPerms, policyName, userId);
        return PermissionTestUtils.createAllPermission(adminPerms, AdminPermissionsSchema.USERS_RESOURCE_TYPE, policy, Set.of(AdminPermissionsSchema.DELEGATE));
    }

    private String recreateUserWithDelegation(String username) {
        String newUserId = createUser(username);
        addDelegationPermission(newUserId, "Recreated " + username + " Policy");
        return newUserId;
    }

    private String createUser(String username) {
        String userId;
        try (Response response = realm.admin().users().create(
                UserBuilder.create(username).email(username + "@localhost").build())) {
            userId = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.users().search(username).stream()
                .findFirst().ifPresent(u -> r.users().get(u.getId()).remove()));
        return userId;
    }

    private String createIntrospectingClient(String clientId, String secret) {
        ClientRepresentation clientRep = new ClientRepresentation();
        clientRep.setClientId(clientId);
        clientRep.setSecret(secret);
        clientRep.setEnabled(true);
        clientRep.setPublicClient(false);
        String clientUuid;
        try (Response response = realm.admin().clients().create(clientRep)) {
            clientUuid = ApiUtil.getCreatedId(response);
        }
        realm.cleanup().add(r -> r.clients().get(clientUuid).remove());
        return clientUuid;
    }

    private void assertExchangeError(AccessTokenResponse tokenExchangeRes, String error, String reason) {
        assertExchangeError(tokenExchangeRes, administrator.getUsername(), error, reason);
    }

    private void assertExchangeError(AccessTokenResponse tokenExchangeRes, String actor, String error, String reason) {
        Assertions.assertFalse(tokenExchangeRes.isSuccess());
        EventAssertion.assertError(events.poll())
                .type(EventType.TOKEN_EXCHANGE_ERROR)
                .clientId("test-app")
                .hasUserId()
                .details(Details.USERNAME, USERNAME)
                .details(Details.ACTOR, actor)
                .error(error)
                .details(Details.REASON, reason)
                .details(Details.SUBJECT_TOKEN_CLIENT_ID, "test-app");
    }

    private void tokenExchangeDelegationSuccess(String subjectToken, String actorToken) {
        tokenExchangeDelegationSuccess(subjectToken, actorToken,
                token -> assertActPresent(token, administrator.getId(), null, null));
    }

    private void tokenExchangeDelegationSuccess(String subjectToken, String actorToken, Consumer<AccessToken> actValidator) {
        AccessTokenResponse tokenExchangeRes = oauth.client("test-app", "test-secret").tokenExchangeRequest(subjectToken)
                .actorToken(actorToken)
                .actorTokenType(OAuth2Constants.ACCESS_TOKEN_TYPE)
                .send();
        Assertions.assertTrue(tokenExchangeRes.isSuccess());
        EventAssertion.assertSuccess(events.poll())
                .type(EventType.TOKEN_EXCHANGE)
                .clientId("test-app")
                .hasUserId()
                .details(Details.USERNAME, USERNAME)
                .details(Details.ACTOR_TYPE, Details.ACTOR_TYPE_USER)
                .details(Details.ACTOR, administrator.getUsername())
                .details(Details.ACTOR_ID, administrator.getId())
                .details(Details.REQUESTED_TOKEN_TYPE, OAuth2Constants.ACCESS_TOKEN_TYPE)
                .details(Details.SUBJECT_TOKEN_CLIENT_ID, "test-app");

        AccessToken teToken = oauth.verifyToken(tokenExchangeRes.getAccessToken());
        Assertions.assertEquals(USERNAME, teToken.getPreferredUsername());
        actValidator.accept(teToken);
        Assertions.assertNull(teToken.getSessionId(), "Session is not transient");

        IntrospectionResponse introspectRes = oauth.doIntrospectionAccessTokenRequest(tokenExchangeRes.getAccessToken());
        Assertions.assertTrue(introspectRes.isSuccess());
        try {
            TokenMetadataRepresentation rep = introspectRes.asTokenMetadata();
            Assertions.assertTrue(rep.isActive());
            Assertions.assertEquals(USERNAME, rep.getUserName());
            actValidator.accept(rep);
            Assertions.assertEquals(teToken.getOtherClaims().get(ACT), rep.getOtherClaims().get(ACT),
                    "Introspection should preserve the complete act claim");
        } catch (IOException e) {
            Assertions.fail(e);
        }
    }

    private AccessTokenResponse loginWithDelegation(String scope) {
        return loginWithDelegation(scope, grants -> MatcherAssert.assertThat(grants,
                Matchers.hasItem("Delegate token to administrator administrator?")));
    }

    private AccessTokenResponse loginWithDelegation(String scope, Consumer<List<String>> grantsValidator) {
        return loginWithDelegation(scope, grantsValidator, true);
    }

    private AccessTokenResponse loginWithDelegation(String scope, Consumer<List<String>> grantsValidator, boolean fillLoginForm) {
        AccessTokenResponse res = loginWithDelegationNoEvent(scope, grantsValidator, fillLoginForm);
        EventAssertion.assertSuccess(events.poll()).type(EventType.CODE_TO_TOKEN);
        return res;
    }

    private AccessTokenResponse loginWithDelegationNoEvent(String scope, Consumer<List<String>> grantsValidator) {
        return loginWithDelegationNoEvent(scope, grantsValidator, true);
    }

    private AccessTokenResponse loginWithDelegationNoEvent(String scope, Consumer<List<String>> grantsValidator, boolean fillLoginForm) {
        oauth.scope(scope).openLoginForm();
        if (fillLoginForm) {
            oauth.fillLoginForm(USERNAME, PASSWORD);
        }
        grantPage.assertCurrent();
        List<String> grants = grantPage.getDisplayedGrants();
        grantsValidator.accept(grants);
        grantPage.accept();

        EventRepresentation loginEvent = events.poll();
        EventAssertion.assertSuccess(loginEvent).type(EventType.LOGIN)
                .clientId("test-app")
                .details(Details.REDIRECT_URI, oauth.getRedirectUri())
                .details(Details.USERNAME, USERNAME)
                .details(Details.CONSENT, Details.CONSENT_VALUE_CONSENT_GRANTED);

        String code = oauth.parseLoginResponse().getCode();
        return oauth.doAccessTokenRequest(code);
    }

    private String getActorToken() {
        return getActorToken(administrator.getUsername(), administrator.getPassword());
    }

    private String getActorToken(String username, String password) {
        String actorToken = oauth.client(adminApp.getClientId(), adminApp.getSecret()).scope(null)
                .doPasswordGrantRequest(username, password).getAccessToken();
        EventAssertion.assertSuccess(events.poll()).type(EventType.LOGIN).details(Details.USERNAME, username);
        return actorToken;
    }

    private String findDelegationScopeId() {
        return realm.admin().clientScopes().findAll().stream()
                .filter(cs -> OIDCLoginProtocolFactory.USER_DELEGATION_SCOPE.equals(cs.getName()))
                .map(ClientScopeRepresentation::getId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("delegation client scope not found"));
    }

    private void createHardcodedSubMapperForAdministrator() {
        ProtocolMapperRepresentation subMapper = new ProtocolMapperRepresentation();
        subMapper.setName("may-act-sub-mapper");
        subMapper.setProtocol("openid-connect");
        subMapper.setProtocolMapper("oidc-hardcoded-claim-mapper");
        Map<String, String> config = new HashMap<>();
        config.put(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, "may_act.sub");
        config.put(HardcodedClaim.CLAIM_VALUE, administrator.getId());
        config.put(OIDCAttributeMapperHelper.JSON_TYPE, "String");
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, Boolean.TRUE.toString());
        subMapper.setConfig(config);
        try (Response response = oauth.clientResource().getProtocolMappers().createMapper(subMapper)) {
            subMapper.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(r -> AdminApiUtil.findClientByClientId(r, oauth.getClientId()).getProtocolMappers().delete(subMapper.getId()));
    }

    static class TokenExchangeDelegationServerConfig implements KeycloakServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.PARAMETERIZED_SCOPES, Profile.Feature.TOKEN_EXCHANGE_DELEGATION)
                    .option("spi-ciba-auth-channel-ciba-http-auth-channel-http-authentication-channel-uri",
                            "http://localhost:8500/ciba/request-authentication-channel");
        }
    }

    static class TokenExchangeDelegationRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.adminPermissionsEnabled(true)
                    .users(
                    UserBuilder.create(USERNAME).password(PASSWORD)
                            .email("test@localhost").firstName("Test").lastName("User"),
                    UserBuilder.create("otheruser").password(PASSWORD)
                            .email("otheruser@localhost").firstName("Other").lastName("User"));
        }
    }

    static class TestOAuthClientConfig extends DefaultOAuthClientConfiguration {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return super.configure(client)
                    .consentRequired(true)
                    .attribute(OIDCConfigAttributes.STANDARD_TOKEN_EXCHANGE_ENABLED, Boolean.TRUE.toString())
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_TOKEN_DELIVERY_MODE_PER_CLIENT, "ping")
                    .attribute(CibaConfig.CIBA_BACKCHANNEL_CLIENT_NOTIFICATION_ENDPOINT, "http://localhost:8500/ciba/push-ciba-client-notification")
                    .attribute(CibaConfig.OIDC_CIBA_GRANT_ENABLED, Boolean.TRUE.toString())
                    // Custom audience so "cross-client-introspector" (created in delegationDroppedOnCrossClientIntrospectionAfterTargetUserRecreated,
                    // after this client's tokens are already issued) can legitimately introspect a token issued to this client
                    .protocolMappers(ModelToRepresentation.toRepresentation(
                            AudienceProtocolMapper.createClaimMapper("audience-cross-client-introspector", null, "cross-client-introspector", true, false, true)));
        }
    }

    static class AdministratorUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("administrator").password(PASSWORD)
                    .email("administrator@localhost").firstName("Administrator").lastName("User");
        }
    }

    static class AdminClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            ProtocolMapperRepresentation audienceMapper = new ProtocolMapperRepresentation();
            audienceMapper.setName("audience-mapper");
            audienceMapper.setProtocol("openid-connect");
            audienceMapper.setProtocolMapper("oidc-audience-mapper");
            Map<String, String> config = new HashMap<>();
            config.put("included.client.audience", "test-app");
            config.put("id.token.claim", "false");
            config.put("lightweight.claim", "false");
            config.put("access.token.claim", "true");
            config.put("introspection.token.claim", "true");
            audienceMapper.setConfig(config);

            return client.clientId("admin-app").name("admin-app").secret("secret")
                    .directAccessGrantsEnabled()
                    .protocolMappers(audienceMapper);
        }
    }

    static class ServiceAccountClientConfig implements ClientConfig {

        @Override
        public ClientBuilder configure(ClientBuilder client) {
            return client.clientId("sa-app").name("Service Account App").secret("sa-secret")
                    .serviceAccountsEnabled(true);
        }
    }

}
