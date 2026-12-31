package org.keycloak.tests.broker;

import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.broker.saml.SAMLIdentityProviderConfig;
import org.keycloak.broker.saml.SAMLIdentityProviderFactory;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.IdentityProviderMapperSyncMode;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.protocol.saml.SamlConfigAttributes;
import org.keycloak.protocol.saml.SamlProtocol;
import org.keycloak.protocol.saml.mappers.AttributeStatementHelper;
import org.keycloak.protocol.saml.mappers.UserPropertyAttributeStatementMapper;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.IdentityProviderMapperRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.IdentityProviderMapperBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ProtocolMapperBuilder;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;
import org.keycloak.testsuite.util.AccountHelper;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies the runtime (broker-login) enforcement of the identity provider {@code allowAdminRoleMapping}
 * switch, implemented in {@link org.keycloak.broker.provider.AbstractIdentityProviderMapper#isAdminRoleGrantAllowed}.
 * <p>
 * The admin REST tests in {@code RealmAdminAccessTest} only cover the creation-time guard (a mapper granting
 * an admin role is rejected with 403 while the switch is off). This test covers the second, independent
 * layer: even when such a mapper already exists on the identity provider, an actual broker login must not
 * grant the admin role while the switch is disabled, and must grant it once the switch is enabled.
 * <p>
 * Because the creation-time guard blocks creating an admin-role mapper while the switch is off, the mapper is
 * added while the switch is on and the switch is then toggled - mirroring the real defense-in-depth scenario
 * where a mapper created under an enabled switch must stop granting once an administrator disables it.
 * <p>
 * The switch only restricts granting: a mapper that no longer applies must still revoke the admin role or the
 * membership in a group carrying admin roles, for both OIDC and SAML identity providers.
 */
@KeycloakIntegrationTest
public class IdentityProviderMapperAdminRoleBrokerLoginTest {

    private static final String IDP_ALIAS = "kc-oidc-idp";
    private static final String SAML_IDP_ALIAS = "kc-saml-idp";
    private static final String CLIENT_ID = "broker-client";
    private static final String SAML_CLIENT_ID = "saml-broker-client";
    private static final String CLIENT_SECRET = "broker-secret";
    private static final String USER_LOGIN = "testuser";
    private static final String USER_PASSWORD = "password";
    private static final String ADMIN_FIRST_NAME = "Test";
    private static final String OTHER_FIRST_NAME = "Other";
    private static final String ADMIN_GROUP = "admins";

    @InjectRealm(ref = "provider", config = ProviderRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm providerRealm;

    @InjectRealm(ref = "consumer", config = ConsumerRealmConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm consumerRealm;

    @InjectOAuthClient(realmRef = "consumer")
    OAuthClient oauth;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectPage
    LoginPage loginPage;

    @Test
    public void adminRoleNotGrantedDuringLoginWhenAllowAdminRoleMappingDisabled() {
        // The mapper can only be created while the switch is on (creation-time guard); disable it afterwards
        // so the login-time check is the only thing standing between the mapper and the admin-role grant.
        setAllowAdminRoleMapping(IDP_ALIAS, true);
        addHardcodedManageRealmRoleMapper();
        setAllowAdminRoleMapping(IDP_ALIAS, false);

        loginThroughBroker(IDP_ALIAS);

        Assertions.assertFalse(consumerUserHasManageRealmRole(),
                "The runtime check must block the admin-role grant during broker login when allowAdminRoleMapping is disabled");
    }

    @Test
    public void adminRoleGrantedDuringLoginWhenAllowAdminRoleMappingEnabled() {
        setAllowAdminRoleMapping(IDP_ALIAS, true);
        addHardcodedManageRealmRoleMapper();

        loginThroughBroker(IDP_ALIAS);

        Assertions.assertTrue(consumerUserHasManageRealmRole(),
                "The admin-role mapper must grant the admin role during broker login when allowAdminRoleMapping is enabled");
    }

    @ParameterizedTest
    @CsvSource({
            IDP_ALIAS + ", Nobody, " + ADMIN_FIRST_NAME,
            IDP_ALIAS + ", " + ADMIN_FIRST_NAME + ", Nobody",
            SAML_IDP_ALIAS + ", Nobody, " + ADMIN_FIRST_NAME,
            SAML_IDP_ALIAS + ", " + ADMIN_FIRST_NAME + ", Nobody"
    })
    public void adminRoleAndGroupRevokedDuringLoginWhenAllowAdminRoleMappingDisabled(String alias, String firstName0, String firstName1) {
        setAllowAdminRoleMapping(alias, true);
        // Mappers are evaluated ordered by id: the ones that never apply must not cancel the others, whichever come first.
        addFirstNameMappers(alias, "0", firstName0);
        addFirstNameMappers(alias, "1", firstName1);
        loginThroughBroker(alias);
        assertConsumerUserAdminRoleAndGroup(true, "The mappers must grant while allowAdminRoleMapping is enabled");

        setAllowAdminRoleMapping(alias, false);
        logout();
        loginThroughBroker(alias);
        assertConsumerUserAdminRoleAndGroup(true, "Existing assignments must be kept while the mappers still apply");

        setProviderUserFirstName(OTHER_FIRST_NAME);
        logout();
        loginThroughBroker(alias);
        assertConsumerUserAdminRoleAndGroup(false,
                "Mappers that no longer apply must revoke the assignments even when allowAdminRoleMapping is disabled");
    }

    @Test
    public void adminRoleRevokedDuringLoginWithLegacySyncModeWhenAllowAdminRoleMappingDisabled() {
        setAllowAdminRoleMapping(IDP_ALIAS, true);
        addMapper(IDP_ALIAS, "0-role", "oidc-advanced-role-idp-mapper", IdentityProviderMapperSyncMode.LEGACY, ADMIN_FIRST_NAME);
        loginThroughBroker(IDP_ALIAS);
        Assertions.assertTrue(consumerUserHasManageRealmRole(), "The mapper must grant while allowAdminRoleMapping is enabled");

        setAllowAdminRoleMapping(IDP_ALIAS, false);
        setProviderUserFirstName(OTHER_FIRST_NAME);
        logout();
        loginThroughBroker(IDP_ALIAS);
        Assertions.assertFalse(consumerUserHasManageRealmRole(),
                "A LEGACY mapper that no longer applies must revoke the role even when allowAdminRoleMapping is disabled");
    }

    @ParameterizedTest
    @ValueSource(strings = {IDP_ALIAS, SAML_IDP_ALIAS})
    public void adminRoleAndGroupNotGrantedDuringLoginWhenAllowAdminRoleMappingDisabled(String alias) {
        setAllowAdminRoleMapping(alias, true);
        // The mappers that never apply come first: they have nothing to revoke, so the others must have nothing to give back.
        addFirstNameMappers(alias, "0", "Nobody");
        addFirstNameMappers(alias, "1", ADMIN_FIRST_NAME);
        setAllowAdminRoleMapping(alias, false);

        loginThroughBroker(alias);
        assertConsumerUserAdminRoleAndGroup(false, "Mappers must not grant anything to a new user");

        logout();
        loginThroughBroker(alias);
        assertConsumerUserAdminRoleAndGroup(false, "Mappers must not grant anything to an existing user");
    }

    @ParameterizedTest
    @CsvSource({
            "oidc-advanced-role-idp-mapper, LEGACY, Nobody, oidc-advanced-role-idp-mapper, FORCE, " + ADMIN_FIRST_NAME,
            "oidc-advanced-role-idp-mapper, FORCE, " + ADMIN_FIRST_NAME + ", oidc-advanced-role-idp-mapper, LEGACY, Nobody",
            "oidc-advanced-role-idp-mapper, FORCE, Nobody, oidc-hardcoded-role-idp-mapper, FORCE, " + ADMIN_FIRST_NAME,
            "oidc-hardcoded-role-idp-mapper, FORCE, " + ADMIN_FIRST_NAME + ", oidc-advanced-role-idp-mapper, FORCE, Nobody"
    })
    public void adminRoleKeptDuringLoginWhileOneOfTheMappersApplies(String mapper0, IdentityProviderMapperSyncMode syncMode0, String firstName0,
            String mapper1, IdentityProviderMapperSyncMode syncMode1, String firstName1) {
        setAllowAdminRoleMapping(IDP_ALIAS, true);
        addMapper(IDP_ALIAS, "0-role", mapper0, syncMode0, firstName0);
        addMapper(IDP_ALIAS, "1-role", mapper1, syncMode1, firstName1);
        loginThroughBroker(IDP_ALIAS);
        Assertions.assertTrue(consumerUserHasManageRealmRole(), "The role must be granted while allowAdminRoleMapping is enabled");

        setAllowAdminRoleMapping(IDP_ALIAS, false);
        logout();
        loginThroughBroker(IDP_ALIAS);
        Assertions.assertTrue(consumerUserHasManageRealmRole(),
                "A mapper that does not apply must not take away the role while another mapper applies");
    }

    private void setAllowAdminRoleMapping(String alias, boolean allow) {
        IdentityProviderRepresentation idp = consumerRealm.admin().identityProviders().get(alias).toRepresentation();
        idp.getConfig().put(IdentityProviderModel.ALLOW_ADMIN_ROLE_MAPPING, String.valueOf(allow));
        consumerRealm.admin().identityProviders().get(alias).update(idp);
    }

    /**
     * Adds a role mapper and a group mapper that apply only while the provider user has the given first name.
     */
    private void addFirstNameMappers(String alias, String idPrefix, String firstName) {
        String type = SAML_IDP_ALIAS.equals(alias) ? "saml" : "oidc";
        addMapper(alias, idPrefix + "-role", type + "-advanced-role-idp-mapper", IdentityProviderMapperSyncMode.FORCE, firstName);
        addMapper(alias, idPrefix + "-group", type + "-advanced-group-idp-mapper", IdentityProviderMapperSyncMode.FORCE, firstName);
    }

    private void addMapper(String alias, String id, String providerId, IdentityProviderMapperSyncMode syncMode, String firstName) {
        boolean groupMapper = providerId.contains("group");
        IdentityProviderMapperRepresentation mapper = IdentityProviderMapperBuilder.create()
                .name(id)
                .identityProviderAlias(alias)
                .identityProviderMapper(providerId)
                // the condition of the OIDC mappers and of the SAML mappers
                .attribute("claims", "[{\"key\":\"given_name\",\"value\":\"" + firstName + "\"}]")
                .attribute("attributes", "[{\"key\":\"firstName\",\"value\":\"" + firstName + "\"}]")
                .attribute(IdentityProviderModel.SYNC_MODE, syncMode.toString())
                .attribute(groupMapper ? "group" : "role", groupMapper
                        ? "/" + ADMIN_GROUP : Constants.REALM_MANAGEMENT_CLIENT_ID + "." + AdminRoles.MANAGE_REALM)
                .build();
        mapper.setId(id + "-" + alias);
        try (Response response = consumerRealm.admin().identityProviders().get(alias).addMapper(mapper)) {
            Assertions.assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    private void setProviderUserFirstName(String firstName) {
        UserRepresentation user = AccountHelper.getUserRepresentation(providerRealm.admin(), USER_LOGIN);
        user.setFirstName(firstName);
        providerRealm.admin().users().get(user.getId()).update(user);
    }

    private void logout() {
        AccountHelper.logout(consumerRealm.admin(), USER_LOGIN);
        AccountHelper.logout(providerRealm.admin(), USER_LOGIN);
    }

    private void assertConsumerUserAdminRoleAndGroup(boolean expected, String message) {
        Assertions.assertEquals(expected, consumerUserHasManageRealmRole(), message + " (role)");
        UserResource user = consumerRealm.admin().users()
                .get(AccountHelper.getUserRepresentation(consumerRealm.admin(), USER_LOGIN).getId());
        Assertions.assertEquals(expected, user.groups().stream().anyMatch(g -> ADMIN_GROUP.equals(g.getName())),
                message + " (group)");
    }

    private void addHardcodedManageRealmRoleMapper() {
        IdentityProviderMapperRepresentation mapper = new IdentityProviderMapperRepresentation();
        mapper.setName("grant-realm-admin");
        mapper.setIdentityProviderAlias(IDP_ALIAS);
        mapper.setIdentityProviderMapper("oidc-hardcoded-role-idp-mapper");
        mapper.setConfig(Map.of(
                "role", Constants.REALM_MANAGEMENT_CLIENT_ID + "." + AdminRoles.MANAGE_REALM,
                "syncMode", "INHERIT"));
        try (Response response = consumerRealm.admin().identityProviders().get(IDP_ALIAS).addMapper(mapper)) {
            Assertions.assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus(),
                    "Adding the admin-role mapper must succeed while allowAdminRoleMapping is enabled");
        }
    }

    private void loginThroughBroker(String alias) {
        oauth.openLoginForm();
        loginPage.clickSocial(alias);
        // Now on the provider realm's login page (same page object, different realm).
        loginPage.fillLogin(USER_LOGIN, USER_PASSWORD);
        loginPage.submit();
        Assertions.assertTrue(oauth.parseLoginResponse().isSuccess(), "Broker login must succeed");
    }

    private boolean consumerUserHasManageRealmRole() {
        List<UserRepresentation> users = consumerRealm.admin().users().search(USER_LOGIN, true);
        Assertions.assertEquals(1, users.size(), "Brokered user should exist in the consumer realm after login");
        String userId = users.get(0).getId();
        ClientRepresentation realmManagement = consumerRealm.admin().clients()
                .findByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID).get(0);
        return consumerRealm.admin().users().get(userId).roles()
                .clientLevel(realmManagement.getId()).listAll().stream()
                .anyMatch(role -> AdminRoles.MANAGE_REALM.equals(role.getName()));
    }

    public static class ProviderRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm
                    .clients(
                            ClientBuilder.create(CLIENT_ID)
                                    .secret(CLIENT_SECRET)
                                    .redirectUris("*"),
                            ClientBuilder.create(SAML_CLIENT_ID)
                                    .protocol(SamlProtocol.LOGIN_PROTOCOL)
                                    .redirectUris("*")
                                    .attribute(SamlConfigAttributes.SAML_CLIENT_SIGNATURE_ATTRIBUTE, "false")
                                    .attribute(SamlConfigAttributes.SAML_SERVER_SIGNATURE, "true")
                                    .attribute(SamlConfigAttributes.SAML_ASSERTION_SIGNATURE, "true")
                                    .attribute(SamlConfigAttributes.SAML_FORCE_NAME_ID_FORMAT_ATTRIBUTE, "true")
                                    .attribute(SamlConfigAttributes.SAML_NAME_ID_FORMAT_ATTRIBUTE, "username")
                                    .protocolMappers(
                                            samlPropertyMapper("email"),
                                            samlPropertyMapper("firstName"),
                                            samlPropertyMapper("lastName")))
                    // The provider user is complete (first/last name, verified email) so the consumer's
                    // first-broker-login review-profile page does not interrupt the redirect back.
                    .users(UserBuilder.create(USER_LOGIN)
                            .password(USER_PASSWORD)
                            .email(USER_LOGIN + "@example.com")
                            .emailVerified(true)
                            .firstName("Test")
                            .lastName("User")
                            .enabled(true));
        }

        private static ProtocolMapperRepresentation samlPropertyMapper(String property) {
            return ProtocolMapperBuilder.create()
                    .name(property)
                    .protocol(SamlProtocol.LOGIN_PROTOCOL)
                    .protocolMapper(UserPropertyAttributeStatementMapper.PROVIDER_ID)
                    .config("user.attribute", property)
                    .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAME, property)
                    .config(AttributeStatementHelper.SAML_ATTRIBUTE_NAMEFORMAT, AttributeStatementHelper.BASIC)
                    .build();
        }
    }

    public static class ConsumerRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            String providerBase = "http://localhost:8080/realms/provider";

            IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
            idp.setAlias(IDP_ALIAS);
            idp.setProviderId(OIDCIdentityProviderFactory.PROVIDER_ID);
            idp.setEnabled(true);
            idp.setTrustEmail(true);
            idp.setConfig(Map.of(
                    "clientId", CLIENT_ID,
                    "clientSecret", CLIENT_SECRET,
                    "authorizationUrl", providerBase + "/protocol/openid-connect/auth",
                    "tokenUrl", providerBase + "/protocol/openid-connect/token",
                    "userInfoUrl", providerBase + "/protocol/openid-connect/userinfo",
                    "jwksUrl", providerBase + "/protocol/openid-connect/certs",
                    "defaultScope", "openid email profile",
                    IdentityProviderModel.SYNC_MODE, "IMPORT"));

            IdentityProviderRepresentation samlIdp = IdentityProviderBuilder.create()
                    .alias(SAML_IDP_ALIAS)
                    .providerId(SAMLIdentityProviderFactory.PROVIDER_ID)
                    .enabled(true)
                    .trustEmail(true)
                    .attribute(SAMLIdentityProviderConfig.ENTITY_ID, SAML_CLIENT_ID)
                    .attribute(SAMLIdentityProviderConfig.SINGLE_SIGN_ON_SERVICE_URL, providerBase + "/protocol/saml")
                    .attribute(SAMLIdentityProviderConfig.POST_BINDING_RESPONSE, "true")
                    .attribute(SAMLIdentityProviderConfig.POST_BINDING_AUTHN_REQUEST, "true")
                    .attribute(SAMLIdentityProviderConfig.VALIDATE_SIGNATURE, "true")
                    .attribute(SAMLIdentityProviderConfig.USE_METADATA_DESCRIPTOR_URL, "true")
                    .attribute(SAMLIdentityProviderConfig.METADATA_DESCRIPTOR_URL, providerBase + "/protocol/saml/descriptor")
                    .attribute(IdentityProviderModel.SYNC_MODE, "IMPORT")
                    .build();

            return realm.identityProviders(idp, samlIdp)
                    .identityProviderMappers(
                            samlAttributeMapper("email"),
                            samlAttributeMapper("firstName"),
                            samlAttributeMapper("lastName"))
                    .groups(GroupBuilder.create(ADMIN_GROUP)
                            .clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.MANAGE_USERS));
        }

        private static IdentityProviderMapperBuilder samlAttributeMapper(String attribute) {
            return IdentityProviderMapperBuilder.create()
                    .name(attribute)
                    .identityProviderAlias(SAML_IDP_ALIAS)
                    .identityProviderMapper("saml-user-attribute-idp-mapper")
                    .attribute("attribute.name", attribute)
                    .attribute("user.attribute", attribute)
                    .attribute(IdentityProviderModel.SYNC_MODE, "INHERIT");
        }
    }
}
