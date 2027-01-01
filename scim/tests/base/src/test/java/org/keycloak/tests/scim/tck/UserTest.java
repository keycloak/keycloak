package org.keycloak.tests.scim.tck;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.resource.GroupResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserModel.UserRemovedEvent;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.provider.ProviderEvent;
import org.keycloak.provider.ProviderEventListener;
import org.keycloak.representations.AccessTokenResponse;
import org.keycloak.representations.idm.AdminEventRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.OrganizationDomainRepresentation;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPAttributeRequired;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.scim.client.ResourceFilter;
import org.keycloak.scim.client.ScimClient;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.protocol.request.PatchRequest;
import org.keycloak.scim.protocol.response.ErrorResponse;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.user.Email;
import org.keycloak.scim.resource.user.EnterpriseUser;
import org.keycloak.scim.resource.user.EnterpriseUser.Manager;
import org.keycloak.scim.resource.user.GroupMembership;
import org.keycloak.scim.resource.user.Name;
import org.keycloak.scim.resource.user.User;
import org.keycloak.testframework.annotations.InjectHttpClient;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.GroupBuilder;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.scim.client.annotations.InjectScimClient;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.userprofile.UserProfileConstants;
import org.keycloak.userprofile.config.UPConfigUtils;
import org.keycloak.util.JsonSerialization;
import org.keycloak.validate.validators.LengthValidator;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.apache.http.client.HttpClient;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static java.util.Optional.ofNullable;

import static org.keycloak.scim.model.user.AbstractUserModelSchema.ANNOTATION_SCIM_SCHEMA_ATTRIBUTE;
import static org.keycloak.scim.model.user.UserExtensionModelSchema.KEYCLOAK_USER_SCHEMA;
import static org.keycloak.scim.resource.Scim.ENTERPRISE_USER_SCHEMA;
import static org.keycloak.scim.resource.Scim.USER_RESOURCE_TYPE;
import static org.keycloak.scim.resource.Scim.getCoreSchema;
import static org.keycloak.scim.resource.spi.AbstractScimResourceTypeProvider.MAX_PATCH_OPERATIONS;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@KeycloakIntegrationTest
public class UserTest extends AbstractScimTest {

    @InjectScimClient(clientId = "noaccess-scim-client", clientSecret = "secret", attachTo = "noaccess-scim-client")
    ScimClient noAccessClient;

    @InjectHttpClient
    HttpClient httpClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @BeforeEach
    public void onBefore() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        upConfig.setUnmanagedAttributePolicy(null);
        upConfig.getAttribute(UserModel.FIRST_NAME).setRequired(null);
        upConfig.getAttribute(UserModel.LAST_NAME).setRequired(null);
        upConfig.getAttribute(UserModel.EMAIL).setRequired(null);
        upConfig.getAttribute(UserModel.USERNAME).setRequired(null);
        upConfig.getAttribute(UserModel.USERNAME).setPermissions(null);
        Iterator<UPAttribute> iterator = upConfig.getAttributes().iterator();
        while (iterator.hasNext()) {
            UPAttribute attribute = iterator.next();
            if (Set.of(UserModel.USERNAME, UserModel.FIRST_NAME, UserModel.LAST_NAME, UserModel.EMAIL).contains(attribute.getName())) {
                continue;
            }
            iterator.remove();
        }
        realm.admin().users().userProfile().update(upConfig);
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(false);
        realmRep.setEditUsernameAllowed(false);
        realm.admin().update(realmRep);
        adminEvents.clear();
    }

    @AfterEach
    public void onAfterEach() {
        unregisterProviderEventListener();
    }

    @Test
    public void testCreateWithMinimalRepresentation() {
        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        User actual = client.users().create(expected);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.CREATE)
                .resourceType(ResourceType.USER)
                .representation(Map.of("userName", expected.getUserName()));

        actual = client.users().get(actual.getId());
        assertEquals(1, actual.getSchemas().size());
        assertRootAttributes(actual, expected);
    }

    @Test
    public void testCreateWithSingleEmail() {
        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        expected.setEmail(expected.getUserName() + "@keycloak.org");
        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertEquals(1, actual.getSchemas().size());
        assertRootAttributes(actual, expected);
    }

    @Test
    public void testCreateWithExternalId() {
        UPConfig configuration = realm.admin().users().userProfile().getConfiguration();
        UPAttribute externalIdAttr = new UPAttribute("myExternalId", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "externalId"));
        externalIdAttr.setPermissions(new UPAttributePermissions(
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER),
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER)));
        configuration.addOrReplaceAttribute(externalIdAttr);
        realm.admin().users().userProfile().update(configuration);

        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        expected.setExternalId(KeycloakModelUtils.generateId());
        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertRootAttributes(actual, expected);
        assertEquals(expected.getExternalId(), actual.getExternalId());
    }

    @Test
    public void testCreateWithFullNameAttributes() {
        UPConfig configuration = realm.admin().users().userProfile().getConfiguration();
        UPAttributePermissions scimPermissions = new UPAttributePermissions(
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER),
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER));
        for (String[] attr : new String[][] {
                {"middleName", "name.middleName"},
                {"honorificPrefix", "name.honorificPrefix"},
                {"honorificSuffix", "name.honorificSuffix"}
        }) {
            UPAttribute upAttr = new UPAttribute(attr[0], Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, attr[1]));
            upAttr.setPermissions(scimPermissions);
            configuration.addOrReplaceAttribute(upAttr);
        }
        realm.admin().users().userProfile().update(configuration);

        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        Name name = new Name();
        name.setGivenName("John");
        name.setFamilyName("Doe");
        name.setMiddleName("M");
        name.setHonorificPrefix("Mr.");
        name.setHonorificSuffix("Jr.");
        expected.setName(name);
        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertRootAttributes(actual, expected);
        Name actualName = actual.getName();
        assertNotNull(actualName);
        assertEquals(name.getMiddleName(), actualName.getMiddleName());
        assertEquals(name.getHonorificPrefix(), actualName.getHonorificPrefix());
        assertEquals(name.getHonorificSuffix(), actualName.getHonorificSuffix());
        assertEquals("Mr. John M Doe Jr.", actualName.getFormatted());
    }

    @Test
    public void testCreateWithRequiredCoreSchemaAttribute() {
        // Regression test for #52207: required core-schema attributes must be validated on create
        UPConfig configuration = realm.admin().users().userProfile().getConfiguration();
        UPAttribute upAttr = new UPAttribute("middleName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "name.middleName"));
        upAttr.setRequired(new UPAttributeRequired());
        UPAttributePermissions scimPermissions = new UPAttributePermissions(
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER),
                Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER));
        upAttr.setPermissions(scimPermissions);
        configuration.addOrReplaceAttribute(upAttr);
        realm.admin().users().userProfile().update(configuration);

        // Attempt to create without providing the required core-schema attribute
        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        Name name = new Name();
        name.setGivenName("John");
        name.setFamilyName("Doe");
        // Intentionally omit: name.setMiddleName(...)
        user.setName(name);

        try {
            client.users().create(user);
            fail("should fail because middleName is required");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertNotNull(error.getDetail());
        }

        // Create with the required core-schema attribute provided
        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        Name nameWithMiddle = new Name();
        nameWithMiddle.setGivenName("John");
        nameWithMiddle.setFamilyName("Doe");
        nameWithMiddle.setMiddleName("M");
        expected.setName(nameWithMiddle);

        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertRootAttributes(actual, expected);
        Name actualName = actual.getName();
        assertNotNull(actualName);
        assertEquals(nameWithMiddle.getMiddleName(), actualName.getMiddleName());

        // PATCH: Attempt to remove the required core-schema attribute
        try {
            client.users().patch(actual.getId(), PatchRequest.create()
                    .remove("name.middleName")
                    .build());
            fail("PATCH remove should fail because middleName is required");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
        }

        // PATCH: Replace the required core-schema attribute with a new value
        client.users().patch(actual.getId(), PatchRequest.create()
                .replace("name.middleName", "Updated")
                .build());
        actual = client.users().get(actual.getId());
        assertEquals("Updated", actual.getName().getMiddleName());

        // PUT: Attempt to update without providing the required core-schema attribute
        actual.getName().setMiddleName("");
        client.users().update(actual);
        actual = client.users().get(actual.getId());
        assertEquals("Updated", actual.getName().getMiddleName());

        // PUT: Update with the required core-schema attribute provided
        User toUpdate = client.users().get(actual.getId());
        toUpdate.getName().setMiddleName("Final");
        User updated = client.users().update(toUpdate);
        assertEquals("Final", updated.getName().getMiddleName());
    }

    @Test
    public void testCreateWithRegularNameFormatted() {
        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        Name name = new Name();
        name.setGivenName("John");
        name.setFamilyName("Doe");
        expected.setName(name);

        User actual = client.users().create(expected);
        actual = client.users().get(actual.getId());

        assertRootAttributes(actual, expected);
        assertNotNull(actual.getName());
        assertEquals("John Doe", actual.getName().getFormatted());
    }

    @Test
    public void testLocale() {
        RealmRepresentation realm = this.realm.admin().toRepresentation();
        realm.setInternationalizationEnabled(true);
        this.realm.admin().update(realm);

        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        expected.setLocale("en");
        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertRootAttributes(actual, expected);
        assertNotNull(actual.getLocale());
        assertEquals(expected.getLocale(), actual.getLocale());
    }

    @Test
    public void testLocaleInternationalizationDisabled() {
        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());
        expected.setLocale("en");
        User actual = client.users().create(expected);

        actual = client.users().get(actual.getId());
        assertRootAttributes(actual, expected);
        assertNull(actual.getLocale());
    }

    @Test
    @Disabled
    public void testDisplayName() {
        // TODO: The displayName attribute is currently not supported by the SCIM User resource. We need to decide how to map it to the Keycloak user model and implement support for it.
        //       Accordingly to the specs, the displayName can map to the username, the name of the user, or some other attribute that represents "the primary textual
        //       label by which this User is normally displayed by the service provider when presenting it to end-users".
        //       That means that the value of the displayName can be derived from other attributes, but it can also be a separate attribute that can be set independently of the others.
        //       We probably need to support both scenarios by allowing to configure how the value should be derived by providing "resource type" settings.
    }

    @Test
    public void testCreateEnterpriseUser() {
        addEnterpriseUserUserProfileAttributes();

        User expected = createUser();
        EnterpriseUser enterpriseUser = new EnterpriseUser();
        enterpriseUser.setCostCenter("c");
        enterpriseUser.setDepartment("dp");
        enterpriseUser.setDivision("dv");
        enterpriseUser.setOrganization("o");
        enterpriseUser.setEmployeeNumber("en");
        Manager manager = new Manager();
        manager.setValue("m");
        manager.setDisplayName("mdn");
        enterpriseUser.setManager(manager);
        expected.setEnterpriseUser(enterpriseUser);
        User actual = client.users().create(expected);
        actual = client.users().get(actual.getId());
        assertEquals(2, actual.getSchemas().size());
        assertRootAttributes(actual, expected);
        assertNotNull(actual.getEnterpriseUser());
        assertEquals(enterpriseUser.getDivision(), actual.getEnterpriseUser().getDivision());
        assertEquals(enterpriseUser.getDepartment(), actual.getEnterpriseUser().getDepartment());
        assertEquals(enterpriseUser.getCostCenter(), actual.getEnterpriseUser().getCostCenter());
        assertEquals(enterpriseUser.getOrganization(), actual.getEnterpriseUser().getOrganization());
        assertEquals(enterpriseUser.getEmployeeNumber(), actual.getEnterpriseUser().getEmployeeNumber());
    }

    @Test
    public void testGetById() {
        User expected = createUser();
        String id = client.users().create(expected).getId();
        User actual = client.users().get(id);
        assertRootAttributes(actual, expected);
    }

    @Test
    public void testGetByIdServiceAccount() {
        String clientId = "service-account-target-" + KeycloakModelUtils.generateId();
        ClientRepresentation targetClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        try (Response response = realm.admin().clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.clients().get(targetClient.getId()).remove());

        String serviceAccountUserId = realm.admin().clients().get(targetClient.getId()).toRepresentation().getServiceAccountUserId();
        User actual = client.users().get(serviceAccountUserId);

        assertNull(actual);
    }

    @Test
    public void testQueryByIdServiceAccount() {
        String clientId = "service-account-target-" + KeycloakModelUtils.generateId();
        ClientRepresentation targetClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        try (Response response = realm.admin().clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.clients().get(targetClient.getId()).remove());

        String serviceAccountUserId = realm.admin().clients().get(targetClient.getId()).toRepresentation().getServiceAccountUserId();
        ListResponse<User> response = client.users().getAll(ResourceFilter.filter().eq("id", serviceAccountUserId).build());

        assertEquals(0, response.getTotalResults());
    }

    @Test
    public void testUpdateServiceAccountIsRejected() {
        String clientId = "service-account-update-" + KeycloakModelUtils.generateId();
        ClientRepresentation targetClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        try (Response response = realm.admin().clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.clients().get(targetClient.getId()).remove());

        String serviceAccountUserId = realm.admin().clients().get(targetClient.getId()).toRepresentation().getServiceAccountUserId();
        UserRepresentation serviceAccount = realm.admin().users().get(serviceAccountUserId).toRepresentation();
        User update = new User();
        update.setId(serviceAccount.getId());
        update.setUserName(serviceAccount.getUsername());

        try {
            client.users().update(serviceAccount.getId(), update);
            fail("Should not be able to update a service account via SCIM");
        } catch (ScimClientException sce) {
            assertEquals(Status.NOT_FOUND.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testDeleteServiceAccountIsRejected() {
        String clientId = "service-account-delete-" + KeycloakModelUtils.generateId();
        ClientRepresentation targetClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        try (Response response = realm.admin().clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.clients().get(targetClient.getId()).remove());

        String serviceAccountUserId = realm.admin().clients().get(targetClient.getId()).toRepresentation().getServiceAccountUserId();

        try {
            client.users().delete(serviceAccountUserId);
            fail("Should not be able to delete a service account via SCIM");
        } catch (ScimClientException sce) {
            assertEquals(Status.NOT_FOUND.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchServiceAccountIsRejected() {
        String clientId = "service-account-patch-" + KeycloakModelUtils.generateId();
        ClientRepresentation targetClient = ClientBuilder.create()
                .clientId(clientId)
                .secret("secret")
                .serviceAccountsEnabled(true)
                .enabled(true)
                .build();
        try (Response response = realm.admin().clients().create(targetClient)) {
            targetClient.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.clients().get(targetClient.getId()).remove());

        String serviceAccountUserId = realm.admin().clients().get(targetClient.getId()).toRepresentation().getServiceAccountUserId();

        try {
            client.users().patch(serviceAccountUserId, PatchRequest.create()
                    .add("name.givenName", "modified")
                    .build());
            fail("Should not be able to patch a service account via SCIM");
        } catch (ScimClientException sce) {
            assertEquals(Status.NOT_FOUND.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testGetExisting() {
        UserRepresentation existing = UserBuilder.create()
                .username(KeycloakModelUtils.generateId())
                .email(KeycloakModelUtils.generateId() + "@keycloak.org")
                .firstName("f")
                .lastName("l")
                .enabled(true)
                .build();
        try (Response response = realm.admin().users().create(existing)) {
            String id = ApiUtil.getCreatedId(response);
            existing.setId(id);
        }

        User actual = client.users().get(existing.getId());
        assertNotNull(actual);
        assertEquals(existing.getUsername(), actual.getUserName());
        assertEquals(existing.getEmail(), actual.getEmail());
        assertEquals(existing.getFirstName(), actual.getFirstName());
        assertEquals(existing.getLastName(), actual.getLastName());
        assertEquals(existing.isEnabled(), actual.getActive());
    }

    @Test
    public void testValidateUserProfileConfigOnCreate() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        upConfig.getAttribute(UserModel.EMAIL).setRequired(new UPAttributeRequired());
        realm.admin().users().userProfile().update(upConfig);

        User expected = new User();
        expected.setUserName(KeycloakModelUtils.generateId());

        try {
            client.users().create(expected);
            fail("should fail because of required fields");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("Please specify email.", error.getDetail());
        }

        expected.setEmail(expected.getUserName() + "@keycloak.org");
        client.users().create(expected);
    }

    @Test
    public void testUpdate() {
        User expected = client.users().create(createUser());
        adminEvents.clear();
        expected.setEmail(expected.getEmail().replace("keycloak.org", "updated.org"));
        User actual = client.users().update(expected);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER)
                .representation(Map.of("userName", expected.getUserName()));

        assertEquals(1, actual.getSchemas().size());
        assertRootAttributes(actual, expected);

        User another = client.users().create(createUser());
        assertNotNull(another.getId());

        try {
            client.users().update(another.getId(), expected);
            fail("should fail because of invalid identifier");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("Invalid reference to resource", error.getDetail());
        }

        try {
            client.users().update(null, expected);
            fail("should fail because identifier not provided");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(404, error.getStatusInt());
        }
    }

    @Test
    public void testCacheInvalidatedOnScimWrite() {
        User created = client.users().create(createUser());
        String userId = created.getId();

        // Populate the user cache through the cache-aware Admin API.
        UserRepresentation cached = realm.admin().users().get(userId).toRepresentation();
        assertTrue(cached.isEnabled());

        // PATCH: disable the user and change an attribute via SCIM.
        client.users().patch(userId, PatchRequest.create()
                .replace("active", "false")
                .replace("name.givenName", "Zed")
                .build());

        UserRepresentation afterPatch = realm.admin().users().get(userId).toRepresentation();
        assertFalse(afterPatch.isEnabled(), "SCIM PATCH active=false must invalidate the user cache");
        assertEquals("Zed", afterPatch.getFirstName());

        // PUT: re-enable the user and change the attribute again via SCIM.
        User toUpdate = client.users().get(userId);
        toUpdate.setActive(true);
        toUpdate.getName().setGivenName("Yan");
        client.users().update(toUpdate);

        UserRepresentation afterPut = realm.admin().users().get(userId).toRepresentation();
        assertTrue(afterPut.isEnabled(), "SCIM PUT active=true must invalidate the user cache");
        assertEquals("Yan", afterPut.getFirstName());
    }

    @Test
    public void testValidateUserProfileOnUpdate() {
        User expected = client.users().create(createUser());

        expected.setEmail("invalid");

        try {
            client.users().update(expected);
        } catch (ScimClientException sce) {
            assertNotNull(sce.getError());
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
            assertEquals("Invalid email address.", sce.getError().getDetail());
        }
    }

    @Test
    public void testAttributeNotWrittenOnUpdateIfNoPermissionSet() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User created = client.users().create(createUser());
        assertNotNull(created.getId());
        assertNull(created.getNickName());

        created.setNickName("SomeValue");
        User updated = client.users().update(created);
        assertNull(updated.getNickName());
        UserRepresentation userRep = realm.admin().users().get(created.getId()).toRepresentation();
        assertNull(userRep.getAttributes() != null ? userRep.getAttributes().get("nickName") : null);

        upConfig = realm.admin().users().userProfile().getConfiguration();
        upConfig.setUnmanagedAttributePolicy(UPConfig.UnmanagedAttributePolicy.ADMIN_EDIT);
        realm.admin().users().userProfile().update(upConfig);
        created.setNickName("OtherValue");
        updated = client.users().update(created);
        assertNull(updated.getNickName());
        userRep = realm.admin().users().get(created.getId()).toRepresentation();
        assertNull(userRep.getAttributes() != null ? userRep.getAttributes().get("nickName") : null);
    }

    @Test
    public void testAttributeNotWrittenOnCreateIfNoPermissionSet() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = createUser();
        user.setNickName("Allie");

        User created = client.users().create(user);
        assertNotNull(created.getId());
        // Read-only attribute sent in request must be ignored and not populated into the model
        assertNull(created.getNickName());
        UserRepresentation userRep = realm.admin().users().get(created.getId()).toRepresentation();
        assertNull(userRep.getAttributes() != null ? userRep.getAttributes().get("nickName") : null);
    }

    @Test
    public void testEnforceUserProfileValidatorsOnCreateAndUpdate() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        nickNameAttr.setPermissions(new UPAttributePermissions(Set.of(), Set.of(UserProfileConstants.ROLE_ADMIN)));
        nickNameAttr.addValidation(LengthValidator.ID, Map.of(LengthValidator.KEY_MIN, "10", LengthValidator.KEY_MAX, "20"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = createUser();
        user.setNickName("Allie"); // 5 characters, violates min length 10

        try {
            client.users().create(user);
            fail("should fail because nickName length validator is violated on create");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(Status.BAD_REQUEST.getStatusCode(), error.getStatusInt());
        }

        user.setNickName("AllieLongerName"); // 15 characters, valid length
        User created = client.users().create(user);
        assertNotNull(created.getId());

        created.setNickName("Short"); // 5 characters, violates min length 10
        try {
            client.users().update(created);
            fail("should fail because nickName length validator is violated on update");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(Status.BAD_REQUEST.getStatusCode(), error.getStatusInt());
        }

        created.setNickName("ValidNickName"); // 13 chars — valid
        User updated = client.users().update(created);
        assertEquals("ValidNickName", updated.getNickName());
    }

    @Test
    public void testValidatorConfiguredOnNoPermissionAttributeDoesNotLeakInvalidValueIntoModel() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        nickNameAttr.addValidation(LengthValidator.ID, Map.of(LengthValidator.KEY_MIN, "10", LengthValidator.KEY_MAX, "20"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = createUser();
        user.setNickName("Allie");

        User created = client.users().create(user);
        assertNotNull(created.getId());
        assertNull(created.getNickName());
        UserRepresentation userRep = realm.admin().users().get(created.getId()).toRepresentation();
        assertNull(userRep.getAttributes() != null ? userRep.getAttributes().get("nickName") : null);
    }

    @Test
    public void testValidatorConfiguredOnNoPermissionAttributeDoesNotLeakInvalidValueIntoModelOnUpdate() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        nickNameAttr.addValidation(LengthValidator.ID, Map.of(LengthValidator.KEY_MIN, "10", LengthValidator.KEY_MAX, "20"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User created = client.users().create(createUser());
        assertNotNull(created.getId());
        assertNull(created.getNickName());

        created.setNickName("Allie"); // 5 chars — violates the min=10 validator
        User updated = client.users().update(created);
        assertNull(updated.getNickName());
        UserRepresentation userRep = realm.admin().users().get(created.getId()).toRepresentation();
        assertNull(userRep.getAttributes() != null ? userRep.getAttributes().get("nickName") : null);
    }

    @Test
    public void testDelete() {
        User expected = createUser();
        String id = client.users().create(expected).getId();
        adminEvents.clear();
        User actual = client.users().get(id);
        client.users().delete(actual.getId());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.DELETE)
                .resourceType(ResourceType.USER)
                .representation(Map.of("id", id, "userName", expected.getUserName()));

        actual = client.users().get(id);
        assertNull(actual);
    }

    @Test
    public void testDeleteFiresUserRemovedEvent() {
        registerProviderEventListener();
        User expected = createUser();
        String id = client.users().create(expected).getId();
        client.users().delete(id);
        assertThrows(NotFoundException.class, () -> realm.admin().users().get(id).toRepresentation());
        runOnServer.run(assertUserRemovedEventFired());
    }

    @Test
    public void testError() {
        User user = client.users().create(createUser());
        try {
            client.users().create(user);
            fail("should fail");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertNotNull(error.getDetail());
        }
    }

    @Test
    public void testNoManagePermission() {
        createScimClient("noaccess-scim-client");

        try {
            noAccessClient.users().create(createUser());
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(Status.FORBIDDEN.getStatusCode(), error.getStatusInt());
        }
    }

    @Test
    public void testPatchAdd() {
        User expected = client.users().create(createUser());
        addOrReplaceUPAttribute("name.middleName");
        addOrReplaceUPAttribute("name.honorificPrefix");
        addOrReplaceUPAttribute("name.honorificSuffix");

        // patch multiple attributes in a single request
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("name", "{\"givenName\": \"PatchedGivenName\"}")
                .add("name.middleName", "MiddleName")
                .add("name.honorificPrefix", "HonorificPrefix")
                .add("name.honorificSuffix", "HonorificSuffix")
                .add("active", "false")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER)
                .representation(Map.of("userName", expected.getUserName()));
        adminEvents.clear();

        User actual = client.users().get(expected.getId());
        expected.setFirstName("PatchedGivenName");
        expected.getName().setMiddleName("MiddleName");
        expected.getName().setHonorificPrefix("HonorificPrefix");
        expected.getName().setHonorificSuffix("HonorificSuffix");
        expected.setActive(false);
        assertRootAttributes(actual, expected);

        // patch a specific attribute by providing its path and the value as a JSON object
        // this is needed to patch complex attributes like "emails" which is a multi-valued attribute with sub-attributes
        // for now, we're only mapping the "value" from a complex attribute as the value to be patched
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("emails", "{\"value\": \"" + expected.getEmail().replace("keycloak.org", "patched.org") + "\", \"type\": \"work\", \"primary\": true}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("keycloak.org", "patched.org"));
        assertRootAttributes(actual, expected);

        // patch a specific attribute by providing its path and the value as a JSON array
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("emails", "[{\"value\": \"" + expected.getEmail().replace("patched.org", "patched2.org") + "\", \"type\": \"work\", \"primary\": true}]")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched.org", "patched2.org"));
        assertRootAttributes(actual, expected);

        // patch a complex attribute by providing only the value as a JSON object without a path.
        // in this case, the path is derived from the structure of the JSON object.
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"emails\": [{\"value\": \"" + expected.getEmail().replace("patched2.org", "patched3.org") + "\", \"type\": \"work\", \"primary\": true}]}")
                .add("{\"name\": {\"givenName\": \"PatchedGivenName2\"}}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched2.org", "patched3.org"));
        expected.setFirstName("PatchedGivenName2");
        assertRootAttributes(actual, expected);

        // patch multiple attributes by providing only the value as a JSON object without a path.
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"emails\": [{\"value\": \"" + expected.getEmail().replace("patched3.org", "patched4.org") + "\", \"type\": \"work\", \"primary\": true}], \"name\": {\"givenName\": \"PatchedGivenName3\"}, \"active\": false}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched3.org", "patched4.org"));
        expected.setFirstName("PatchedGivenName3");
        expected.setActive(false);
        assertRootAttributes(actual, expected);

        // patch a multivalued attribute by using the value subattribute in the path
        expected.setEmail(expected.getEmail().replace("patched4.org", "patched5.org"));
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("emails.value", expected.getEmail())
                .build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // patch a multivalued attribute using a filter in the path, path filtering is not yet supported
        expected.setEmail(expected.getEmail().replace("patched5.org", "patched6.org"));
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("emails[type eq \"work\"].value", expected.getEmail())
                .build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        ScimClientException malformedFilter = assertThrows(ScimClientException.class, () ->
                client.users().patch(expected.getId(), PatchRequest.create()
                        .add("emails[type eq].value", "invalid@example.org")
                        .build()));
        assertEquals(400, malformedFilter.getError().getStatusInt());
        assertEquals("invalidFilter", malformedFilter.getError().getScimType());
        assertRootAttributes(client.users().get(expected.getId()), expected);

        // patch a multivalued attribute using a filter in the path and the primary subattribute, which is not supported yet
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("emails[type eq \"work\"].primary", "false")
                .build());
        actual = client.users().get(expected.getId());
        assertTrue(actual.getEmails().get(0).getPrimary());
        assertRootAttributes(actual, expected);

        // patch a simple attribute by providing only the value as a JSON object without a path.
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"active\": true}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setActive(true);
        assertRootAttributes(actual, expected);

        // patch an attribute from an extension schema
        addOrReplaceUPAttribute(ENTERPRISE_USER_SCHEMA, "employeeNumber");
        assertNull(actual.getEnterpriseUser());
        client.users().patch(expected.getId(), PatchRequest.create()
                .add(ENTERPRISE_USER_SCHEMA + ":" + "employeeNumber", "1234")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        expected.setEnterpriseUser(new EnterpriseUser());
        expected.getEnterpriseUser().setEmployeeNumber("1234");
        assertEquals("1234", actual.getEnterpriseUser().getEmployeeNumber());

        client.users().patch(expected.getId(), PatchRequest.create()
                .add(ENTERPRISE_USER_SCHEMA, "{\"employeeNumber\": \"4321\"}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        expected.setEnterpriseUser(new EnterpriseUser());
        expected.getEnterpriseUser().setEmployeeNumber("4321");
        assertEquals("4321", actual.getEnterpriseUser().getEmployeeNumber());

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"" + ENTERPRISE_USER_SCHEMA + "\":{\"employeeNumber\": \"1234\"}}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertEquals("1234", actual.getEnterpriseUser().getEmployeeNumber());

        // patch attributes from the core schema and an extension schema in a single request by providing the values as a JSON object without a path.
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"name.givenName\": \"Amanda\", \"" + ENTERPRISE_USER_SCHEMA + ":employeeNumber\": \"321\"}}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertEquals("321", actual.getEnterpriseUser().getEmployeeNumber());
        assertEquals("Amanda", actual.getFirstName());

        addOrReplaceUPAttribute(ENTERPRISE_USER_SCHEMA, "manager.value");
        // patch a sub attribute of a complex attribute using a direct path
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"name.givenName\": \"Alice\", \"" + ENTERPRISE_USER_SCHEMA + ":manager\": \"321\"}}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertNotNull(actual.getEnterpriseUser().getManager());
        assertEquals("321", actual.getEnterpriseUser().getManager().getValue());
        assertEquals("Alice", actual.getFirstName());

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("{\"name.givenName\": \"Amanda\", \"" + ENTERPRISE_USER_SCHEMA + "\": {\"manager\": {\"value\": \"567\"}}}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertNotNull(actual.getEnterpriseUser().getManager());
        assertEquals("567", actual.getEnterpriseUser().getManager().getValue());
        assertEquals("Amanda", actual.getFirstName());
    }

    @Test
    public void testPatchWithNullSchemas() throws Exception {
        User expected = client.users().create(createUser());

        SimpleHttp http = SimpleHttp.create(httpClient);
        AccessTokenResponse tokenResponse = http.doPost(keycloakUrls.getToken(realm.getName()))
                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.CLIENT_CREDENTIALS)
                .param(OAuth2Constants.CLIENT_ID, "scim-client")
                .param(OAuth2Constants.CLIENT_SECRET, "secret")
                .asJson(AccessTokenResponse.class);

        String url = keycloakUrls.getBase() + "/realms/" + realm.getName() + "/scim/v2/Users/" + expected.getId();
        try (SimpleHttpResponse response = http.doPatch(url)
                .header("Authorization", "Bearer " + tokenResponse.getToken())
                .header("Content-Type", "application/scim+json")
                .entity(new StringEntity(
                        "{\"schemas\": null, \"Operations\": [{\"op\": \"replace\", \"path\": \"active\", \"value\": false}]}",
                        ContentType.create("application/scim+json")))
                .asResponse()) {
            assertEquals(400, response.getStatus());
        }
    }

    @Test
    public void testPatchReplace() {
        User expected = client.users().create(createUser());
        addOrReplaceUPAttribute("name.middleName");
        addOrReplaceUPAttribute("name.honorificPrefix");
        addOrReplaceUPAttribute("name.honorificSuffix");

        // patch multiple attributes in a single request
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("name", "{\"givenName\": \"PatchedGivenName\"}")
                .replace("name.middleName", "MiddleName")
                .replace("name.honorificPrefix", "HonorificPrefix")
                .replace("name.honorificSuffix", "HonorificSuffix")
                .replace("active", "false")
                .build());
        User actual = client.users().get(expected.getId());
        expected.setFirstName("PatchedGivenName");
        expected.getName().setMiddleName("MiddleName");
        expected.getName().setHonorificPrefix("HonorificPrefix");
        expected.getName().setHonorificSuffix("HonorificSuffix");
        expected.setActive(false);
        assertRootAttributes(actual, expected);

        // patch a specific attribute by providing its path and the value as a JSON object
        // this is needed to patch complex attributes like "emails" which is a multi-valued attribute with sub-attributes
        // for now, we're only mapping the "value" from a complex attribute as the value to be patched
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails", "{\"value\": \"" + expected.getEmail().replace("keycloak.org", "patched.org") + "\", \"type\": \"work\", \"primary\": true}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("keycloak.org", "patched.org"));
        assertRootAttributes(actual, expected);

        // patch a specific attribute by providing its path and the value as a JSON array
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails", "[{\"value\": \"" + expected.getEmail().replace("patched.org", "patched2.org") + "\", \"type\": \"work\", \"primary\": true}]")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched.org", "patched2.org"));
        assertRootAttributes(actual, expected);

        // patch a complex attribute by providing only the value as a JSON object without a path.
        // in this case, the path is derived from the structure of the JSON object.
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("{\"emails\": [{\"value\": \"" + expected.getEmail().replace("patched2.org", "patched3.org") + "\", \"type\": \"work\", \"primary\": true}]}")
                .replace("{\"name\": {\"givenName\": \"PatchedGivenName2\"}}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched2.org", "patched3.org"));
        expected.setFirstName("PatchedGivenName2");
        assertRootAttributes(actual, expected);

        // patch a simple attribute by providing only the value as a JSON object without a path.
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("{\"active\": true}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setActive(true);
        assertRootAttributes(actual, expected);

        // patch multiple attributes by providing only the value as a JSON object without a path.
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("{\"emails\": [{\"value\": \"" + expected.getEmail().replace("patched3.org", "patched4.org") + "\", \"type\": \"work\", \"primary\": true}], \"name\": {\"givenName\": \"PatchedGivenName3\"}, \"active\": false}")
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched3.org", "patched4.org"));
        expected.setFirstName("PatchedGivenName3");
        expected.setActive(false);
        assertRootAttributes(actual, expected);

        // patch a multivalued attribute using a filter in the path that matches an existing value
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails[value eq \"patched4.org\"].value", expected.getEmail().replace("patched4.org", "filtered.org"))
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expected.getEmail().replace("patched4.org", "filtered.org"));
        assertRootAttributes(actual, expected);

        // patch a multivalued attribute using a filter in the path that does not resolve to any value, no update should be performed
        String expectedEmail = expected.getEmail();
        expected.setEmail(expected.getEmail().replace("patched4.org", "patched5.org"));
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails[type eq \"work\"].primary", expected.getEmail())
                .build());
        actual = client.users().get(expected.getId());
        expected.setEmail(expectedEmail);
        assertRootAttributes(actual, expected);

        // Microsoft Entra ID changes a user's email with a filter on the email's type (RFC 7644 section 3.5.2):
        // the filter is resolved against the email the user has, which Keycloak reports as type "work"
        expected.setEmail(expected.getEmail().replace("filtered.org", "entra.org"));
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails[type eq \"work\"].value", expected.getEmail())
                .build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // and sends the leaver's switch-off in the same request as a pending email change: all of it applies. The user
        // was switched off above, so switch them on first, for the request below to change both
        expected.setActive(true);
        client.users().patch(expected.getId(), PatchRequest.create().replace("active", "true").build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        expected.setEmail(expected.getEmail().replace("entra.org", "entra2.org"));
        expected.setActive(false);
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("emails[type eq \"work\"].value", expected.getEmail())
                .replace("active", "false")
                .build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // a filter on a sub-attribute emails do not have is still refused
        try {
            client.users().patch(expected.getId(), PatchRequest.create()
                    .replace("emails[kind eq \"work\"].value", "nobody@entra3.org")
                    .build());
            fail("Should have thrown an exception - emails have no 'kind' sub-attribute");
        } catch (ScimClientException e) {
            assertEquals(400, e.getError().getStatusInt());
            assertTrue(e.getError().getDetail().contains("Unknown attribute kind"), e.getError().getDetail());
        }
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // a boolean compared with anything but true or false is refused, also when the value holds a brace that the
        // error message must not treat as a placeholder
        try {
            client.users().patch(expected.getId(), PatchRequest.create()
                    .replace("emails[primary ne \"{\"].value", "nobody@entra3.org")
                    .build());
            fail("Should have thrown an exception - primary is a boolean");
        } catch (ScimClientException e) {
            assertEquals(400, e.getError().getStatusInt());
            assertTrue(e.getError().getDetail().contains("Invalid boolean value {"), e.getError().getDetail());
        }
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // a filter that matches no current email is refused with noTarget (RFC 7644 section 3.12), for a replace and
        // for a remove, and the user's only email is left as it was
        for (PatchRequest noMatch : List.of(
                PatchRequest.create().replace("emails[type eq \"home\"].value", "jane@home.org").build(),
                PatchRequest.create().remove("emails[type eq \"home\"]").build())) {
            try {
                client.users().patch(expected.getId(), noMatch);
                fail("Should have thrown an exception - no email has type 'home'");
            } catch (ScimClientException e) {
                assertEquals(400, e.getError().getStatusInt());
                assertEquals("noTarget", e.getError().getScimType());
            }
            actual = client.users().get(expected.getId());
            assertRootAttributes(actual, expected);
        }

        // the operations of one request apply in sequence (RFC 7644 section 3.5.2), so a filter sees what an earlier
        // operation of the same request did: after the email is removed, a filter on its type matches nothing
        try {
            client.users().patch(expected.getId(), PatchRequest.create()
                    .remove("emails")
                    .replace("emails[type eq \"work\"].value", "jane@entra3.org")
                    .build());
            fail("Should have thrown an exception - the email was removed by the first operation");
        } catch (ScimClientException e) {
            assertEquals(400, e.getError().getStatusInt());
            assertEquals("noTarget", e.getError().getScimType());
        }
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // and after an email is added again, the filter selects the added one
        expected.setEmail(expected.getEmail().replace("entra2.org", "entra4.org"));
        client.users().patch(expected.getId(), PatchRequest.create()
                .remove("emails")
                .add("emails", "[{\"value\": \"" + expected.getEmail().replace("entra4.org", "entra3.org") + "\", \"type\": \"work\", \"primary\": true}]")
                .replace("emails[type eq \"work\"].value", expected.getEmail())
                .build());
        actual = client.users().get(expected.getId());
        assertRootAttributes(actual, expected);

        // patch an attribute from an extension schema
        addOrReplaceUPAttribute(ENTERPRISE_USER_SCHEMA,  "employeeNumber");
        assertNull(actual.getEnterpriseUser());
        client.users().patch(expected.getId(), PatchRequest.create()
                .replace(ENTERPRISE_USER_SCHEMA + ":" + "employeeNumber", "1234")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        expected.setEnterpriseUser(new EnterpriseUser());
        expected.getEnterpriseUser().setEmployeeNumber("1234");
        assertEquals("1234", actual.getEnterpriseUser().getEmployeeNumber());

        client.users().patch(expected.getId(), PatchRequest.create()
                .replace(ENTERPRISE_USER_SCHEMA, "{\"employeeNumber\": \"4321\"}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        expected.setEnterpriseUser(new EnterpriseUser());
        expected.getEnterpriseUser().setEmployeeNumber("4321");
        assertEquals("4321", actual.getEnterpriseUser().getEmployeeNumber());

        client.users().patch(expected.getId(), PatchRequest.create()
                .replace("{\"" + ENTERPRISE_USER_SCHEMA + "\":{\"employeeNumber\": \"1234\"}}")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        expected.setEnterpriseUser(new EnterpriseUser());
        expected.getEnterpriseUser().setEmployeeNumber("1234");
        assertEquals("1234", actual.getEnterpriseUser().getEmployeeNumber());
    }

    @Test
    public void testPatchRemove() {
        User expected = client.users().create(createUser());
        addOrReplaceUPAttribute("name.middleName");
        addOrReplaceUPAttribute("name.honorificPrefix");
        addOrReplaceUPAttribute("name.honorificSuffix");

        // patch multiple attributes in a single request
        client.users().patch(expected.getId(), PatchRequest.create()
                .add("name", "{\"givenName\": \"PatchedGivenName\"}")
                .add("name.middleName", "MiddleName")
                .add("name.honorificPrefix", "HonorificPrefix")
                .add("name.honorificSuffix", "HonorificSuffix")
                .build());
        User actual = client.users().get(expected.getId());
        expected.setFirstName("PatchedGivenName");
        expected.getName().setMiddleName("MiddleName");
        expected.getName().setHonorificPrefix("HonorificPrefix");
        expected.getName().setHonorificSuffix("HonorificSuffix");
        expected.setActive(true);
        assertRootAttributes(actual, expected);

        client.users().patch(expected.getId(), PatchRequest.create()
                .remove("name.honorificPrefix")
                .remove("name.honorificSuffix")
                .build());
        actual = client.users().get(expected.getId());
        expected.getName().setHonorificPrefix(null);
        expected.getName().setHonorificSuffix(null);
        assertRootAttributes(actual, expected);

        assertNull(actual.getEnterpriseUser());
        addOrReplaceUPAttribute(ENTERPRISE_USER_SCHEMA, "employeeNumber");
        addOrReplaceUPAttribute(ENTERPRISE_USER_SCHEMA, "costCenter");
        client.users().patch(expected.getId(), PatchRequest.create()
                .add(ENTERPRISE_USER_SCHEMA + ":" + "employeeNumber", "1234")
                .add(ENTERPRISE_USER_SCHEMA + ":" + "costCenter", "5678")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertEquals("1234", actual.getEnterpriseUser().getEmployeeNumber());
        assertEquals("5678", actual.getEnterpriseUser().getCostCenter());
        client.users().patch(expected.getId(), PatchRequest.create()
                .remove(ENTERPRISE_USER_SCHEMA + ":" + "employeeNumber")
                .build());
        actual = client.users().get(expected.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertNull(actual.getEnterpriseUser().getEmployeeNumber());
        assertEquals("5678", actual.getEnterpriseUser().getCostCenter());
    }

    @Test
    public void testPatchExceedingMaxOperations() {
        User expected = client.users().create(createUser());
        PatchRequest.Builder builder = PatchRequest.create();
        for (int i = 0; i <= MAX_PATCH_OPERATIONS; i++) {
            builder.add("displayName", "name-" + i);
        }
        ScimClientException ce = assertThrows(ScimClientException.class,
                () -> client.users().patch(expected.getId(), builder.build()));
        assertNotNull(ce.getError());
        assertEquals(Status.BAD_REQUEST.getStatusCode(), ce.getError().getStatusInt());
        assertEquals("tooMany", ce.getError().getScimType());
        assertTrue(ce.getError().getDetail().contains("maximum allowed number"));
    }

    @Test
    public void testPatchNonExistentUserError() {
        ScimClientException sce = assertThrows(ScimClientException.class,
                () -> client.users().patch(KeycloakModelUtils.generateId(), PatchRequest.create()
                        .replace("displayName", "whatever")
                        .build()));
        assertEquals(404, sce.getError().getStatusInt(),
                "Expected a 4xx response for patch on non-existent user, got " + sce.getError().getStatusInt());
    }

    @Test
    public void testPatchImmutableMetaCreated() {
        User user = client.users().create(createUser());
        adminEvents.clear();

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace("meta.created", "2020-01-01T00:00:00Z")
                    .build());
            fail("should fail because meta.created is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }
    }

    @Test
    public void testEnforceUserProfileValidatorsOnPatch() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        nickNameAttr.setPermissions(new UPAttributePermissions(Set.of(), Set.of(UserProfileConstants.ROLE_ADMIN)));
        nickNameAttr.addValidation(LengthValidator.ID, Map.of(LengthValidator.KEY_MIN, "10", LengthValidator.KEY_MAX, "20"));
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = client.users().create(createUser());

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .add("nickName", "Allie") // 5 chars — violates min length of 10
                    .build());
            fail("PATCH add should fail because nickName length validator is violated");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace("nickName", "Short") // 5 chars — violates min length of 10
                    .build());
            fail("PATCH replace should fail because nickName length validator is violated");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        client.users().patch(user.getId(), PatchRequest.create()
                .replace("nickName", "ValidNickName") // 13 chars — valid
                .build());
        assertEquals("ValidNickName", client.users().get(user.getId()).getNickName());
    }

    @Test
    public void testAttributeNotWrittenOnPatchIfNoPermissionSet() {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute nickNameAttr = new UPAttribute("nickName", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, "nickName"));
        // No permissions — attribute is read-only for all callers
        upConfig.addOrReplaceAttribute(nickNameAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = client.users().create(createUser());
        assertNull(user.getNickName());

        client.users().patch(user.getId(), PatchRequest.create()
                .add("nickName", "SomeValue")
                .build());
        assertNull(client.users().get(user.getId()).getNickName());

        client.users().patch(user.getId(), PatchRequest.create()
                .replace("nickName", "AnotherValue")
                .build());
        assertNull(client.users().get(user.getId()).getNickName());
    }

    @Test
    public void testRequiredAttributeNotRemovableViaPatch() {
        // userName is writable only when editUsernameAllowed is enabled; otherwise the read-only
        // attribute is silently preserved by the framework and the required validator never fires.
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        try {
            client.users().patch(client.users().create(createUser()).getId(), PatchRequest.create()
                    .remove("userName")
                    .build());
            fail("PATCH remove should fail because userName is required");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute employeeNumberAttr = new UPAttribute("employeeNumber",
                Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, ENTERPRISE_USER_SCHEMA + ":employeeNumber"));
        employeeNumberAttr.setPermissions(new UPAttributePermissions(Set.of(), Set.of(UserProfileConstants.ROLE_ADMIN)));
        employeeNumberAttr.setRequired(new UPAttributeRequired());
        upConfig.addOrReplaceAttribute(employeeNumberAttr);
        realm.admin().users().userProfile().update(upConfig);

        try {
            User user = client.users().create(createUser());
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove(ENTERPRISE_USER_SCHEMA + ":employeeNumber")
                    .build());
            fail("PATCH remove should fail because employeeNumber is required");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        User rep = createUser();
        rep.setEnterpriseUser(new EnterpriseUser());
        rep.getEnterpriseUser().setEmployeeNumber("E54321");
        User user = client.users().create(rep);
        client.users().patch(user.getId(), PatchRequest.create()
                .add(ENTERPRISE_USER_SCHEMA + ":employeeNumber", "E12345")
                .build());
        assertEquals("E12345", client.users().get(user.getId()).getEnterpriseUser().getEmployeeNumber());

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove(ENTERPRISE_USER_SCHEMA + ":employeeNumber")
                    .build());
            fail("PATCH remove should fail because employeeNumber is required");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCannotUpdateUsernameWhenEditDisabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setEditUsernameAllowed(false);
        realm.admin().update(realmRep);

        User user = client.users().create(createUser());

        user.setUserName("newusername");
        try {
            client.users().update(user);
            fail("PUT update should fail because editUsernameAllowed is false");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace("userName", "anotheruser")
                    .build());
            fail("PATCH replace should fail because editUsernameAllowed is false");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testCanUpdateUsernameWhenEditEnabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        User user = client.users().create(createUser());

        String newUserName = KeycloakModelUtils.generateId();
        user.setUserName(newUserName);
        User updated = client.users().update(user);
        assertEquals(newUserName, updated.getUserName());

        String anotherUserName = KeycloakModelUtils.generateId();
        client.users().patch(user.getId(), PatchRequest.create()
                .replace("userName", anotherUserName)
                .build());
        assertEquals(anotherUserName, client.users().get(user.getId()).getUserName());
    }

    @Test
    public void testCannotUpdateUsernameWhenEditPermissionExcludesAdmin() {
        // editUsernameAllowed is enabled at the realm level, but the username User Profile edit
        // permissions exclude admins. Since SCIM is an admin context, the username must stay
        // read-only and any change must be rejected regardless of the realm switch (see #52223).
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        upConfig.getAttribute(UserModel.USERNAME).setPermissions(
                new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER), Set.of(UPConfigUtils.ROLE_USER)));
        realm.admin().users().userProfile().update(upConfig);

        User user = client.users().create(createUser());

        user.setUserName("newusername");
        try {
            client.users().update(user);
            fail("PUT update should fail because the username edit permission excludes admins");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace("userName", "anotheruser")
                    .build());
            fail("PATCH replace should fail because the username edit permission excludes admins");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }

        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove("userName")
                    .build());
            fail("PATCH remove should fail because the username edit permission excludes admins");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testRegistrationEmailAsUsernameEnabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        String testEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = new User();
        user.setEmail(testEmail);
        User created = client.users().create(user);

        assertNotNull(created.getId());
        // When registrationEmailAsUsername is enabled, the userName should be set to email
        assertEquals(testEmail, created.getUserName());
        assertEquals(testEmail, created.getEmail());

        User retrieved = client.users().get(created.getId());
        assertEquals(testEmail, retrieved.getUserName());
        assertEquals(testEmail, retrieved.getEmail());
    }

    @Test
    public void testRegistrationEmailAsUsernameDisabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(false);
        realm.admin().update(realmRep);

        String testEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = createUser();
        user.setEmail(testEmail);
        User created = client.users().create(user);

        assertNotNull(created.getId());
        // When registrationEmailAsUsername is disabled, userName is independent of email
        assertNotEquals(testEmail, created.getUserName());
        assertEquals(testEmail, created.getEmail());

        User retrieved = client.users().get(created.getId());
        assertEquals(created.getUserName(), retrieved.getUserName());
        assertEquals(testEmail, retrieved.getEmail());
    }

    @Test
    public void testEmailUpdatableWhenEmailAsUsernameEnabled() {
        // emailAsUsername=true, editUsername=false (onBefore default): mirrors the Admin API, where an
        // admin can change the email and the derived userName follows it, regardless of editUsernameAllowed.
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";
        String patchEmail = KeycloakModelUtils.generateId() + "@example.com";
        String putEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);
        assertEquals(originalEmail, created.getUserName());
        assertEquals(originalEmail, created.getEmail());

        // PATCH: email change succeeds and the derived userName follows the new email
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("emails", "{\"value\": \"" + patchEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        User patched = client.users().get(created.getId());
        assertEquals(patchEmail, patched.getEmail());
        assertEquals(patchEmail, patched.getUserName());

        // PUT: same behavior
        patched.setEmail(putEmail);
        User updated = client.users().update(patched);
        assertEquals(putEmail, updated.getEmail());
        assertEquals(putEmail, updated.getUserName());
    }

    @Test
    public void testEmailUpdatableWhenEmailAsUsernameAndEditUsernameEnabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);
        assertEquals(originalEmail, created.getUserName());
        assertEquals(originalEmail, created.getEmail());

        // PUT: email is writable when editing the username is allowed, and userName follows the new email
        String putEmail = KeycloakModelUtils.generateId() + "@example.com";
        created.setEmail(putEmail);
        User updated = client.users().update(created);
        assertEquals(putEmail, updated.getEmail());
        assertEquals(putEmail, updated.getUserName());

        // PATCH: same behavior when replacing the email
        String patchEmail = KeycloakModelUtils.generateId() + "@example.com";
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("emails", "{\"value\": \"" + patchEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        User retrieved = client.users().get(created.getId());
        assertEquals(patchEmail, retrieved.getEmail());
        assertEquals(patchEmail, retrieved.getUserName());
    }

    @Test
    public void testPatchUsernameAndEmailWhenEditUsernameDisabled() {
        // emailAsUsername=false, editUsername=false (onBefore defaults): userName is read-only
        User created = client.users().create(createUser());

        String newUsername = KeycloakModelUtils.generateId();
        String newEmail = KeycloakModelUtils.generateId() + "@example.com";

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .replace("userName", newUsername)
                    .replace("emails", "{\"value\": \"" + newEmail + "\", \"type\": \"work\", \"primary\": true}")
                    .build());
            fail("PATCH should fail: userName is read only when editing the username is not allowed");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchRemoveUsernameWhenEditUsernameDisabled() {
        // emailAsUsername=false, editUsername=false (onBefore defaults): userName is required and read-only
        // PATCH remove should fail because userName cannot be removed when editing is disabled
        User created = client.users().create(createUser());

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .remove("userName")
                    .build());
            fail("PATCH remove should fail: userName is required and cannot be removed when editing the username is not allowed");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchRemoveUsernameWhenEmailAsUsernameAndEditUsernameDisabled() {
        // emailAsUsername=true, editUsername=false: userName is derived from email, so it's also read-only
        // PATCH remove should fail because userName cannot be removed when email-as-username is enabled
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";
        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .remove("userName")
                    .build());
            fail("PATCH remove should fail: userName is required and derived from email when email-as-username is enabled");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchAddFirstNameWhenEditUsernameDisabled() {
        // Verify that other attributes can still be modified when editUsernameAllowed=false
        // editUsernameAllowed=false (onBefore default) should only restrict username, not other attributes
        User created = client.users().create(createUser());
        String newFirstName = "NewFirstName";

        client.users().patch(created.getId(), PatchRequest.create()
                .add("name", "{\"givenName\": \"" + newFirstName + "\"}")
                .build());

        User retrieved = client.users().get(created.getId());
        assertEquals(newFirstName, retrieved.getFirstName());
    }

    @Test
    public void testPatchReplaceUsernameWithBlankValueWhenEditUsernameDisabled() {
        // Replacing username with blank/empty value should fail like removal
        // editUsernameAllowed=false (onBefore default)
        User created = client.users().create(createUser());

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .replace("userName", "")
                    .build());
            fail("PATCH replace with blank username should fail when editing is disabled");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchRemoveEmailWhenEmailAsUsernameAndEditUsernameDisabled() {
        // When registrationEmailAsUsername=true, email derives the username
        // Removing email should fail because it would also remove the derived username
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";
        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .remove("emails")
                    .build());
            fail("PATCH remove should fail: email is required when email-as-username is enabled");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchMultipleOperationsWithForbiddenRemovalWhenEditUsernameDisabled() {
        // When a PATCH includes multiple operations and one is forbidden (remove username),
        // the entire PATCH should fail
        User created = client.users().create(createUser());
        String newFirstName = "NewFirstName";

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .remove("userName")
                    .add("name", "{\"givenName\": \"" + newFirstName + "\"}")
                    .build());
            fail("PATCH should fail because userName removal is forbidden, even though firstName modification is allowed");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchRemoveReadOnlyExtensionSchemaAttributeWhenEditUsernameDisabled() {
        // Issue #52208: Verify that removal validation works for extension schema attributes, not just core userName
        // Add a read-only extension attribute and verify PATCH remove fails
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute departmentAttr = new UPAttribute("department",
                Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, ENTERPRISE_USER_SCHEMA + ":department"));
        // Set as read-only for admin context (SCIM is admin context)
        departmentAttr.setPermissions(new UPAttributePermissions(Set.of(), Set.of(UserProfileConstants.ROLE_ADMIN)));
        departmentAttr.setRequired(new UPAttributeRequired());
        upConfig.addOrReplaceAttribute(departmentAttr);
        realm.admin().users().userProfile().update(upConfig);

        User user = createUser();
        user.setEnterpriseUser(new EnterpriseUser());
        user.getEnterpriseUser().setDepartment("Engineering");
        User created = client.users().create(user);

        try {
            client.users().patch(created.getId(), PatchRequest.create()
                    .remove(ENTERPRISE_USER_SCHEMA + ":department")
                    .build());
            fail("PATCH remove should fail: read-only extension schema attribute cannot be removed");
        } catch (ScimClientException sce) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        }
    }

    @Test
    public void testPatchUsernameAndEmailWhenEditUsernameEnabled() {
        // emailAsUsername=false, editUsername=true: userName and email are independent and both editable
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        User created = client.users().create(createUser());

        String newUsername = KeycloakModelUtils.generateId();
        String newEmail = KeycloakModelUtils.generateId() + "@example.com";

        client.users().patch(created.getId(), PatchRequest.create()
                .replace("userName", newUsername)
                .replace("emails", "{\"value\": \"" + newEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        User retrieved = client.users().get(created.getId());
        assertNotEquals(retrieved.getUserName(), retrieved.getEmail());
        assertEquals(newUsername, retrieved.getUserName());
        assertEquals(newEmail, retrieved.getEmail());
    }

    @Test
    public void testPatchUsernameAndEmailWhenEmailAsUsernameAndEditUsernameDisabled() {
        // emailAsUsername=true, editUsername=false: mirrors the Admin API, where the email change
        // succeeds and the derived userName follows it. The supplied userName is ignored.
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";
        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);

        String newEmail = KeycloakModelUtils.generateId() + "@example.com";

        client.users().patch(created.getId(), PatchRequest.create()
                .replace("userName", newEmail)
                .replace("emails", "{\"value\": \"" + newEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        User retrieved = client.users().get(created.getId());
        assertEquals(newEmail, retrieved.getUserName());
        assertEquals(newEmail, retrieved.getEmail());
    }

    @Test
    public void testPatchUsernameAndEmailWhenEmailAsUsernameAndEditUsernameEnabled() {
        // emailAsUsername=true, editUsername=true: userName must follow the email
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realmRep.setEditUsernameAllowed(true);
        realm.admin().update(realmRep);

        String originalEmail = KeycloakModelUtils.generateId() + "@example.com";
        User user = new User();
        user.setEmail(originalEmail);
        User created = client.users().create(user);

        // userName matching the new email is allowed and the userName follows the email
        String newEmail = KeycloakModelUtils.generateId() + "@example.com";
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("userName", newEmail)
                .replace("emails", "{\"value\": \"" + newEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        User retrieved = client.users().get(created.getId());
        assertEquals(newEmail, retrieved.getUserName());
        assertEquals(newEmail, retrieved.getEmail());

        // userName conflicting with the new email is ignored: the derived userName follows the email
        String conflictingUsername = KeycloakModelUtils.generateId() + "@example.com";
        String anotherEmail = KeycloakModelUtils.generateId() + "@example.com";
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("userName", conflictingUsername)
                .replace("emails", "{\"value\": \"" + anotherEmail + "\", \"type\": \"work\", \"primary\": true}")
                .build());

        retrieved = client.users().get(created.getId());
        assertEquals(anotherEmail, retrieved.getUserName());
        assertEquals(anotherEmail, retrieved.getEmail());
    }

    @Test
    public void testCreationWithEmailAsUsernameAndUsernameEditDisabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realmRep.setEditUsernameAllowed(false);
        realm.admin().update(realmRep);

        String newEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = new User();
        user.setEmail(newEmail);
        // Email should be writable on creation even though it will be read-only on existing users
        // (email is derived to userName when emailAsUsername=true and editUsernameAllowed=false)
        User created = client.users().create(user);

        assertNotNull(created.getId());
        assertEquals(newEmail, created.getUserName());
        assertEquals(newEmail, created.getEmail());
    }

    @Test
    public void testCreationWithEmailWhenEditUsernameDisabledButEmailAsUsernameDisabled() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(false);
        realmRep.setEditUsernameAllowed(false);
        realm.admin().update(realmRep);

        String testEmail = KeycloakModelUtils.generateId() + "@example.com";

        User user = createUser();
        user.setEmail(testEmail);
        User created = client.users().create(user);

        assertNotNull(created.getId());
        assertNotEquals(testEmail, created.getUserName());
        assertEquals(testEmail, created.getEmail());

        // Email can be updated (it's not derived from username)
        String updatedEmail = KeycloakModelUtils.generateId() + "@example.com";
        created.setEmail(updatedEmail);
        User updated = client.users().update(created);
        assertEquals(updatedEmail, updated.getEmail());
        assertEquals(created.getUserName(), updated.getUserName()); // userName unchanged
    }

    @Test
    public void testUpdateUnchangedImmutableMetaCreated() {
        User user = client.users().create(createUser());
        adminEvents.clear();

        // PUT round-trip that resubmits the same meta.created should succeed (RFC 7644 §3.5.1)
        user = client.users().get(user.getId());
        user.setEmail(user.getEmail().replace("keycloak.org", "updated.org"));
        client.users().update(user);

        User actual = client.users().get(user.getId());
        assertEquals(user.getEmail(), actual.getEmail());
    }

    @Test
    public void testUpdateImmutableMetaCreated() {
        User user = client.users().create(createUser());
        adminEvents.clear();

        user = client.users().get(user.getId());
        user.getMeta().setCreated(Instant.EPOCH.toString());
        try {
            client.users().update(user);
            fail("should fail because meta.created is immutable");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertEquals("mutability", error.getScimType());
        }
    }

    @Test
    public void testUserMembership() {
        GroupRepresentation groupA = createGroup("Group A");
        GroupRepresentation groupA1 = createSubGroup(groupA, "Group A1");
        GroupRepresentation groupA2 = createSubGroup(groupA, "Group A2");
        GroupRepresentation groupA21 = createSubGroup(groupA2, "Group A21");
        GroupRepresentation groupB = createGroup("Group B");
        GroupRepresentation groupC = createGroup("Group C");
        GroupRepresentation groupC1 = createSubGroup(groupC, "Group C1");

        User user = createUser();

        user.addGroup(groupA.getId());
        user.addGroup(groupA1.getId());
        user.addGroup(groupA2.getId());
        user.addGroup(groupA21.getId());
        user.addGroup(groupB.getId());
        user.addGroup(groupC1.getId());

        User expected = client.users().create(user);
        User actual = client.users().get(expected.getId(), List.of("groups"));

        List<GroupMembership> groups = actual.getGroups();

        assertNotNull(groups);
        assertEquals(7, groups.size());
        assertGroup(groups, groupA, "direct");
        assertGroup(groups, groupC, "indirect");

        client.users().patch(expected.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + groupC1.getId() + "\"]")
                .build());
        actual = client.users().get(expected.getId(), List.of("groups"));
        groups = actual.getGroups();
        assertNotNull(groups);
        assertEquals(5, groups.size());

        client.users().patch(expected.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + groupA1.getId() + "\" or value eq \"" + groupB.getId() + "\"]")
                .build());
        actual = client.users().get(expected.getId(), List.of("groups"));
        groups = actual.getGroups();
        assertNotNull(groups);
        assertEquals(3, groups.size());

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("groups", groupC1.getId())
                .build());
        actual = client.users().get(expected.getId(), List.of("groups"));
        groups = actual.getGroups();
        assertNotNull(groups);
        assertEquals(5, groups.size());

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("groups", groupA1.getId())
                .add("groups", groupB.getId())
                .build());
        actual = client.users().get(expected.getId(), List.of("groups"));
        groups = actual.getGroups();
        assertNotNull(groups);
        assertEquals(7, groups.size());

        expected = actual;
        expected.getGroups().clear();
        expected.addGroup(groupA.getId());
        client.users().update(expected);
        actual = client.users().get(expected.getId(), List.of("groups"));
        groups = actual.getGroups();
        assertNotNull(groups);
        assertEquals(1, groups.size());

        User finalExpected = expected;
        assertNotNull(client.users().search("groups.value eq \"" + groupA.getId() + "\"").getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));
        assertNull(client.users().search("groups.value eq \"" + groupC.getId() + "\"").getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("groups", groupC.getId())
                .build());
        assertNotNull(client.users().search("groups.value eq \"" + groupC.getId() + "\"").getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));
        assertNull(client.users().search("(groups.value eq \"" + groupC.getId() + "\") and (groups.value eq \"" + groupB.getId() + "\")").getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));
        assertNotNull(client.users().search("(groups.value eq \"" + groupC.getId() + "\") or (groups.value eq \"" + groupB.getId() + "\")").getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));

        client.users().patch(expected.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + groupA.getId() + "\"]")
                .remove("groups[value eq \"" + groupC.getId() + "\"]")
                .build());
        User expected1 = client.users().create(createUser());
        client.users().patch(expected1.getId(), PatchRequest.create()
                .add("groups", groupC.getId())
                .add("groups", groupA21.getId())
                .build());
        ListResponse<User> resources = client.users().search("groups.value ne \"" + groupC.getId() + "\"");
        assertEquals(1, resources.getResources().size());
        assertNotNull(resources.getResources().stream()
                .filter(u -> u.getId().equals(expected1.getId()))
                .findFirst().orElse(null));

        client.users().patch(expected.getId(), PatchRequest.create()
                .add("groups", groupC.getId())
                .build());
        resources = client.users().search("groups.value eq \"" + groupC.getId() + "\"");
        assertEquals(2, resources.getResources().size());
        assertNotNull(resources.getResources().stream()
                .filter(u -> u.getId().equals(finalExpected.getId()))
                .findFirst().orElse(null));
        assertNotNull(resources.getResources().stream()
                .filter(u -> u.getId().equals(expected1.getId()))
                .findFirst().orElse(null));
    }

    @Test
    public void testGroupFilterMultivaluedConjunctionAndNegationBugs() {
        // Covers the bugs tracked by https://github.com/keycloak/keycloak/issues/51805: correlated
        // EXISTS subqueries (rather than a shared JOIN) are required to correctly express conjunction
        // across independent values and negation for multivalued attributes (here, groups).
        GroupRepresentation groupA = createGroup("MultiValued Group A");
        GroupRepresentation groupB = createGroup("MultiValued Group B");

        User user = createUser();
        user.addGroup(groupA.getId());
        user.addGroup(groupB.getId());
        User created = client.users().create(user);

        // Conjunction: the user belongs to BOTH groupA and groupB, so a filter requiring
        // "some value = A" AND "some value = B" should match. Each side is evaluated as an
        // independent EXISTS subquery, so a different group membership row can satisfy each side.
        boolean matchesConjunction = client.users().search(
                        "(groups.value eq \"" + groupA.getId() + "\") and (groups.value eq \"" + groupB.getId() + "\")")
                .getResources().stream()
                .anyMatch(u -> u.getId().equals(created.getId()));
        assertTrue(matchesConjunction, "user belongs to both groups and should match the conjunction filter");

        // Negation: the user DOES belong to groupA, so "not (groups.value eq A)" must NOT match.
        // The NOT applies to the correlated EXISTS as a whole (i.e. per resource), not per joined row,
        // so a resource is excluded only if it truly has no group matching groupA.
        User noGroupsUser = client.users().create(createUser());
        ListResponse<User> negationResults = client.users().search(
                "not (groups.value eq \"" + groupA.getId() + "\")");
        assertFalse(negationResults.getResources().stream().anyMatch(u -> u.getId().equals(created.getId())),
                "user belongs to groupA and must not match the negated filter");
        // a resource with no values at all for the attribute must still match the negated filter
        assertTrue(negationResults.getResources().stream().anyMatch(u -> u.getId().equals(noGroupsUser.getId())),
                "user has no groups at all and should match the negated filter");
    }

    @Test
    public void testGroupFilterValuePathAndOperatorRejected() {
        // Unlike "(groups.value eq A) and (groups.value eq B)" above - two independent top-level
        // comparisons, each with its own EXISTS - a bracketed value path requires every condition
        // inside it to be satisfied by the SAME group membership. Since groups only exposes a single
        // "value" sub-attribute, no single membership can equal two different values at once, so this
        // filter shape is rejected with 400 rather than silently evaluated as two independent EXISTS
        // subqueries (which would incorrectly match a user belonging to both groups separately).
        GroupRepresentation groupA = createGroup("ValuePath Group A");
        GroupRepresentation groupB = createGroup("ValuePath Group B");

        User user = createUser();
        user.addGroup(groupA.getId());
        user.addGroup(groupB.getId());
        client.users().create(user);

        try {
            client.users().search(
                    "groups[value eq \"" + groupA.getId() + "\" and value eq \"" + groupB.getId() + "\"]");
            fail("Should have thrown an exception - AND operator is not supported within a value path for multivalued attributes");
        } catch (ScimClientException e) {
            ErrorResponse error = e.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "AND operator within a value path for a multivalued attribute should return 400, got " + error.getStatusInt());
            assertTrue(error.getDetail().contains("'and' operator is not supported within a value path filter for multivalued or non-complex attributes"),
                    "Error should mention 'and' operator not supported within a value path, got: " + error.getDetail());
        }
    }

    @Test
    public void testUserMembershipAdminEventsPatch() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        User user = client.users().create(createUser());
        adminEvents.clear();

        // adding two new groups produces the generic PATCH event followed by one GROUP_MEMBERSHIP CREATE event per group
        client.users().patch(user.getId(), PatchRequest.create()
                .add("groups", groupA.getId())
                .add("groups", groupB.getId())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertMembershipEvents(OperationType.CREATE, user, groupA, groupB);
        assertNull(adminEvents.poll());

        // re-adding an already existing membership is a no-op: no GROUP_MEMBERSHIP event should be emitted
        client.users().patch(user.getId(), PatchRequest.create()
                .add("groups", groupA.getId())
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertNull(adminEvents.poll());

        // removing a group produces the generic PATCH event followed by a GROUP_MEMBERSHIP DELETE event
        client.users().patch(user.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + groupA.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertMembershipEvent(adminEvents.poll(), OperationType.DELETE, groupA, user);
        assertNull(adminEvents.poll());

        // removing a group the user is not a member of is a no-op: no GROUP_MEMBERSHIP event should be emitted
        client.users().patch(user.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + groupA.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testUserMembershipAdminEventsPut() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = client.users().create(user);
        User withGroups = client.users().get(created.getId(), List.of("groups"));
        adminEvents.clear();

        // full replace: drop groupA, add groupB
        withGroups.getGroups().clear();
        withGroups.addGroup(groupB.getId());
        client.users().update(withGroups);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertMembershipEvent(adminEvents.poll(), OperationType.CREATE, groupB, created);
        assertMembershipEvent(adminEvents.poll(), OperationType.DELETE, groupA, created);
        assertNull(adminEvents.poll());

        // replacing with the exact same membership is a no-op: no GROUP_MEMBERSHIP event should be emitted
        User current = client.users().get(created.getId(), List.of("groups"));
        client.users().update(current);

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testPatchRemoveGroupsByValue() {
        // the user-side counterpart of removing group members by value
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupC = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        user.addGroup(groupB.getId());
        user.addGroup(groupC.getId());
        User created = createUserWithCleanup(user);

        client.users().patch(created.getId(), PatchRequest.create()
                .remove("groups", "[{\"value\":\"" + groupA.getId() + "\"},{\"value\":\"" + groupB.getId() + "\"}]")
                .build());
        assertEquals(List.of(groupC.getId()), getGroupIds(created.getId()));

        // an unknown group fails the whole operation, so the listed known group stays
        ScimClientException sce = assertThrows(ScimClientException.class,
                () -> client.users().patch(created.getId(), PatchRequest.create()
                        .remove("groups", "[{\"value\":\"" + groupC.getId() + "\"},{\"value\":\"" + KeycloakModelUtils.generateId() + "\"}]")
                        .build()));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        assertEquals(List.of(groupC.getId()), getGroupIds(created.getId()));

        // a filter and a value together are rejected and change nothing
        sce = assertThrows(ScimClientException.class,
                () -> client.users().patch(created.getId(), PatchRequest.create()
                        .remove("groups[value eq \"" + groupC.getId() + "\"]", "[{\"value\":\"" + groupC.getId() + "\"}]")
                        .build()));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        assertEquals(List.of(groupC.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testPatchReplaceGroups() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupC = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        user.addGroup(groupB.getId());
        User created = createUserWithCleanup(user);
        adminEvents.clear();

        // partial overlap: A,B replaced with B,C drops A and adds C
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", groupsJson(groupB.getId(), groupC.getId()))
                .build());
        assertEquals(sortedIds(groupB.getId(), groupC.getId()), getGroupIds(created.getId()));
        assertReplaceGroupEvents(created, List.of(groupA), List.of(groupC));

        // full swap
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", groupsJson(groupA.getId()))
                .build());
        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
        assertReplaceGroupEvents(created, List.of(groupB, groupC), List.of(groupA));

        // same groups again is a no-op: the generic PATCH event only
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", groupsJson(groupA.getId()))
                .build());
        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertNull(adminEvents.poll());

        // empty replace removes every direct group
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", "[]")
                .build());
        assertEquals(List.of(), getGroupIds(created.getId()));
        assertReplaceGroupEvents(created, List.of(groupA), List.of());
    }

    @Test
    public void testPatchReplaceGroupsRemovesDirectParentAndChild() {
        User user = createUser();
        List<GroupRepresentation> parents = new ArrayList<>();
        List<GroupRepresentation> children = new ArrayList<>();

        // the order in which the user's groups are read is not defined, so use several pairs, with names sorting both
        // ways, to have at least one child read before its parent
        for (int i = 0; i < 6; i++) {
            String parentPrefix = i % 2 == 0 ? "a-" : "z-";
            GroupRepresentation parent = createGroup(parentPrefix + KeycloakModelUtils.generateId());
            GroupRepresentation child = createSubGroup(parent, "m-" + KeycloakModelUtils.generateId());
            parents.add(parent);
            children.add(child);
            user.addGroup(parent.getId());
            user.addGroup(child.getId());
        }
        User created = createUserWithCleanup(user);
        adminEvents.clear();

        // keeping only the children leaves every parent the user joined directly
        String[] childIds = children.stream().map(GroupRepresentation::getId).toArray(String[]::new);
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", groupsJson(childIds))
                .build());
        assertEquals(sortedIds(childIds), getDirectGroupIds(created.getId()));
        assertReplaceGroupEvents(created, parents, List.of());

        for (GroupRepresentation parent : parents) {
            realm.admin().users().get(created.getId()).joinGroup(parent.getId());
        }
        adminEvents.clear();

        // empty replace leaves both the parents and the children
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", "[]")
                .build());
        assertEquals(List.of(), getDirectGroupIds(created.getId()));
        List<GroupRepresentation> removed = new ArrayList<>(parents);
        removed.addAll(children);
        assertReplaceGroupEvents(created, removed, List.of());
    }

    @Test
    public void testPatchReplaceGroupsLeavesOrganizationMembership() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.organizations().get(orgRep.getId()).delete().close());

        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());
        GroupRepresentation orgGroup = new GroupRepresentation();
        orgGroup.setName(KeycloakModelUtils.generateId());
        try (Response response = orgResource.groups().addTopLevelGroup(orgGroup)) {
            orgGroup.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation realmGroup = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation replacement = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(realmGroup.getId());
        User created = createUserWithCleanup(user);
        try (Response response = orgResource.members().addMember(created.getId())) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        orgResource.groups().group(orgGroup.getId()).addMember(created.getId());

        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups", groupsJson(replacement.getId()))
                .build());

        assertEquals(List.of(replacement.getId()), getGroupIds(created.getId()));
        // organization groups are not returned by the realm user groups API; read them from the organization
        assertEquals(created.getId(), orgResource.members().member(created.getId()).toRepresentation().getId());
        List<GroupRepresentation> orgGroups = orgResource.members().member(created.getId()).groups(0, 10, false);
        assertTrue(orgGroups.stream().anyMatch(g -> orgGroup.getId().equals(g.getId())),
                "Organization group membership must stay after a SCIM groups replace");
        List<String> storedGroups = ofNullable(realm.admin().users().get(created.getId()).groups()).orElse(List.of()).stream()
                .map(GroupRepresentation::getId)
                .toList();
        assertTrue(storedGroups.contains(replacement.getId()));
        assertFalse(storedGroups.contains(realmGroup.getId()));
    }

    @Test
    public void testPatchReplaceGroupsPathless() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);
        String userName = created.getUserName();
        adminEvents.clear();

        client.users().patch(created.getId(), PatchRequest.create()
                .replace("{\"groups\":" + groupsJson(groupB.getId()) + "}")
                .build());

        assertEquals(userName, client.users().get(created.getId()).getUserName());
        assertEquals(List.of(groupB.getId()), getGroupIds(created.getId()));
        assertReplaceGroupEvents(created, List.of(groupA), List.of(groupB));
    }

    @Test
    public void testPatchReplaceFilteredGroupKeepsOthers() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupC = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        user.addGroup(groupB.getId());
        User created = createUserWithCleanup(user);

        // a filter selects one value; the rest of the collection stays
        client.users().patch(created.getId(), PatchRequest.create()
                .replace("groups[value eq \"" + groupA.getId() + "\"]", groupC.getId())
                .build());

        assertEquals(sortedIds(groupB.getId(), groupC.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testPatchReplaceGroupsRejectsUnknownGroup() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);

        ScimClientException sce = assertThrows(ScimClientException.class,
                () -> client.users().patch(created.getId(), PatchRequest.create()
                        .replace("groups", groupsJson(KeycloakModelUtils.generateId()))
                        .build()));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        assertTrue(sce.getError().getDetail().contains("not found"), sce.getError().getDetail());
        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testPatchGroupsRejectsEntriesThatAreNotObjects() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);

        // add and remove reject the same malformed entries with 400 instead of failing with 500
        List<PatchRequest> requests = List.of(
                PatchRequest.create().add("groups", "[null]").build(),
                PatchRequest.create().add("groups", "[\"" + groupB.getId() + "\"]").build(),
                PatchRequest.create().remove("groups", "[null]").build(),
                PatchRequest.create().remove("groups", "[\"" + groupA.getId() + "\"]").build());

        for (PatchRequest request : requests) {
            ScimClientException sce = assertThrows(ScimClientException.class, () -> client.users().patch(created.getId(), request));
            assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
            assertTrue(sce.getError().getDetail().contains("Each entry of groups must be an object"), sce.getError().getDetail());
        }

        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testGroupsRejectEntriesWithoutValue() {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);

        // add, remove and PUT reject a group entry without an id with 400, as group members do, instead of failing with 500
        for (String value : List.of("[{}]", "[{\"value\":null}]")) {
            for (PatchRequest request : List.of(PatchRequest.create().add("groups", value).build(),
                    PatchRequest.create().remove("groups", value).build())) {
                ScimClientException sce = assertThrows(ScimClientException.class, () -> client.users().patch(created.getId(), request));
                assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
                assertTrue(sce.getError().getDetail().contains("Group value is required"), sce.getError().getDetail());
            }
        }

        User update = client.users().get(created.getId());
        update.addGroup(groupA.getId());
        update.addGroup(new GroupMembership());
        ScimClientException sce = assertThrows(ScimClientException.class, () -> client.users().update(update));
        assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
        assertTrue(sce.getError().getDetail().contains("Group value is required"), sce.getError().getDetail());

        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testPatchGroupsWithPathInAnotherCase() {
        // attribute names are case insensitive (RFC 7643, section 2.1), so "Groups" with one group object works as "groups" does
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation groupB = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);

        client.users().patch(created.getId(), PatchRequest.create().remove("Groups", "{\"value\":\"" + groupA.getId() + "\"}").build());
        assertEquals(List.of(), getGroupIds(created.getId()));

        client.users().patch(created.getId(), PatchRequest.create().add("Groups", "{\"value\":\"" + groupB.getId() + "\"}").build());
        assertEquals(List.of(groupB.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testGroupsRejectEntriesWithAnInvalidValue() throws Exception {
        GroupRepresentation groupA = createGroup(KeycloakModelUtils.generateId());
        User user = createUser();
        user.addGroup(groupA.getId());
        User created = createUserWithCleanup(user);

        // remove and add reject an id that is not a string, such as an object, with 400 instead of failing with 500
        for (String value : List.of("[{\"value\":{}}]", "{\"value\":{}}")) {
            for (PatchRequest request : List.of(PatchRequest.create().remove("groups", value).build(),
                    PatchRequest.create().add("groups", value).build())) {
                ScimClientException sce = assertThrows(ScimClientException.class, () -> client.users().patch(created.getId(), request));
                assertEquals(Status.BAD_REQUEST.getStatusCode(), sce.getError().getStatusInt());
                assertTrue(sce.getError().getDetail().contains("Invalid value for groups"), sce.getError().getDetail());
            }
        }

        // a PUT fails earlier, when the request body is read, and is rejected with 400 there
        SimpleHttp http = SimpleHttp.create(httpClient);
        AccessTokenResponse tokenResponse = http.doPost(keycloakUrls.getToken(realm.getName()))
                .param(OAuth2Constants.GRANT_TYPE, OAuth2Constants.CLIENT_CREDENTIALS)
                .param(OAuth2Constants.CLIENT_ID, "scim-client")
                .param(OAuth2Constants.CLIENT_SECRET, "secret")
                .asJson(AccessTokenResponse.class);
        String url = keycloakUrls.getBase() + "/realms/" + realm.getName() + "/scim/v2/Users/" + created.getId();
        try (SimpleHttpResponse response = http.doPut(url)
                .header("Authorization", "Bearer " + tokenResponse.getToken())
                .header("Content-Type", "application/scim+json")
                .entity(new StringEntity("{\"schemas\": [\"urn:ietf:params:scim:schemas:core:2.0:User\"], \"userName\": \""
                        + created.getUserName() + "\", \"groups\": [{\"value\": {}}]}", ContentType.create("application/scim+json")))
                .asResponse()) {
            assertEquals(400, response.getStatus());
            assertTrue(response.asString().contains("Unknown error parsing the request"));
        }

        assertEquals(List.of(groupA.getId()), getGroupIds(created.getId()));
    }

    @Test
    public void testUserMembershipAdminEventNotEmittedForInheritedGroupMembership() {
        GroupRepresentation parent = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation child = createSubGroup(parent, KeycloakModelUtils.generateId());

        User user = createUser();
        user.addGroup(child.getId());
        User created = client.users().create(user);
        adminEvents.clear();

        // the user is only a direct member of the child group; membership in the parent is inherited, so removing
        // the parent group id is a no-op (leaveGroup(parent) does nothing) and no GROUP_MEMBERSHIP event should fire
        client.users().patch(created.getId(), PatchRequest.create()
                .remove("groups[value eq \"" + parent.getId() + "\"]")
                .build());

        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        assertNull(adminEvents.poll());
    }

    @Test
    public void testGroupMembershipEventConsistentWithAdminApi() throws Exception {
        GroupRepresentation adminApiGroup = createGroup(KeycloakModelUtils.generateId());
        GroupRepresentation scimGroup = createGroup(KeycloakModelUtils.generateId());
        User user = client.users().create(createUser());
        adminEvents.clear();

        // Admin REST: join a group through the dedicated join endpoint
        realm.admin().users().get(user.getId()).joinGroup(adminApiGroup.getId());
        AdminEventRepresentation adminRestEvent = adminEvents.poll();

        // SCIM: join a different group through the User PATCH "groups" attribute
        client.users().patch(user.getId(), PatchRequest.create()
                .add("groups", scimGroup.getId())
                .build());
        adminEvents.poll(); // discard the generic PATCH/USER event, keep only the membership event
        AdminEventRepresentation scimEvent = adminEvents.poll();

        // both APIs must produce an equivalent GROUP_MEMBERSHIP audit trail for the same kind of change
        assertEquals(ResourceType.GROUP_MEMBERSHIP.name(), adminRestEvent.getResourceType());
        assertEquals(adminRestEvent.getResourceType(), scimEvent.getResourceType());
        assertEquals(adminRestEvent.getOperationType(), scimEvent.getOperationType());
        assertEquals(adminRestEvent.getDetails().keySet(), scimEvent.getDetails().keySet());

        Map<?, ?> adminRestRepresentation = JsonSerialization.readValue(adminRestEvent.getRepresentation(), Map.class);
        Map<?, ?> scimRepresentation = JsonSerialization.readValue(scimEvent.getRepresentation(), Map.class);
        assertEquals(adminRestRepresentation.keySet(), scimRepresentation.keySet());
    }

    private static void assertMembershipEvent(AdminEventRepresentation event, OperationType operationType, GroupRepresentation group, User user) {
        // the resource path is completed with the group id since the request URI (Users/{id}) already carries the
        // user id; the representation is built via the Admin API's GroupRepresentation (field "name"), not the
        // SCIM Group representation (field "displayName")
        AdminEventAssertion.assertSuccess(event)
                .operationType(operationType)
                .resourceType(ResourceType.GROUP_MEMBERSHIP)
                .resourcePath("scim/v2/Users/" + user.getId() + "/" + group.getId())
                .representation(Map.of("id", group.getId(), "name", group.getName()));
        Map<String, String> expectedDetails = user.getEmail() != null
                ? Map.of(UserModel.USERNAME, user.getUserName(), UserModel.EMAIL, user.getEmail())
                : Map.of(UserModel.USERNAME, user.getUserName());
        assertThat(event.getDetails(), is(equalTo(expectedDetails)));
    }

    /**
     * Asserts a GROUP_MEMBERSHIP event was emitted for each of the given {@code groups}, matching each event to its
     * corresponding group by resource path rather than by polling order: multivalued PATCH values are materialized
     * as a {@code Set} internally, so events for a single request are not guaranteed to be emitted in request order.
     */
    private void assertMembershipEvents(OperationType operationType, User user, GroupRepresentation... groups) {
        List<AdminEventRepresentation> events = new ArrayList<>();
        for (int i = 0; i < groups.length; i++) {
            events.add(adminEvents.poll());
        }
        for (GroupRepresentation group : groups) {
            String resourcePathSuffix = "/" + group.getId();
            AdminEventRepresentation event = events.stream()
                    .filter(e -> e.getResourcePath().endsWith(resourcePathSuffix))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No membership event found for group " + group.getId()));
            events.remove(event);
            assertMembershipEvent(event, operationType, group, user);
        }
    }

    private void assertReplaceGroupEvents(User user, List<GroupRepresentation> removed, List<GroupRepresentation> added) {
        AdminEventAssertion.assertSuccess(adminEvents.poll())
                .operationType(OperationType.UPDATE)
                .resourceType(ResourceType.USER);
        List<AdminEventRepresentation> events = new ArrayList<>();
        for (int i = 0; i < removed.size() + added.size(); i++) {
            events.add(adminEvents.poll());
        }
        for (GroupRepresentation group : removed) {
            assertMembershipEvent(takeGroupEvent(events, group.getId()), OperationType.DELETE, group, user);
        }
        for (GroupRepresentation group : added) {
            assertMembershipEvent(takeGroupEvent(events, group.getId()), OperationType.CREATE, group, user);
        }
        assertTrue(events.isEmpty());
        assertNull(adminEvents.poll());
    }

    private static AdminEventRepresentation takeGroupEvent(List<AdminEventRepresentation> events, String groupId) {
        String resourcePathSuffix = "/" + groupId;
        AdminEventRepresentation event = events.stream()
                .filter(e -> e.getResourcePath().endsWith(resourcePathSuffix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No membership event found for group " + groupId));
        events.remove(event);
        return event;
    }

    private static String groupsJson(String... groupIds) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < groupIds.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append("{\"value\":\"").append(groupIds[i]).append("\"}");
        }
        return builder.append(']').toString();
    }

    private static List<String> sortedIds(String... ids) {
        List<String> sorted = new ArrayList<>(List.of(ids));
        sorted.sort(null);
        return sorted;
    }

    @Test
    public void testGetWithAttributes() {
        User expected = client.users().create(createUser());

        // Request only userName
        User actual = client.users().get(expected.getId(), List.of("userName"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNotNull(actual.getSchemas());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getName());
        assertNull(actual.getEmails());
        assertNull(actual.getActive());
        assertNull(actual.getDisplayName());
    }

    @Test
    public void testGetWithParentAttribute() {
        User expected = client.users().create(createUser());

        // Requesting "name" should return all its sub-attributes (givenName, familyName, etc.)
        User actual = client.users().get(expected.getId(), List.of("name"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNotNull(actual.getName());
        assertEquals(expected.getName().getGivenName(), actual.getName().getGivenName());
        assertEquals(expected.getName().getFamilyName(), actual.getName().getFamilyName());
        assertNull(actual.getUserName());
        assertNull(actual.getEmails());
    }

    @Test
    public void testGetWithSubAttribute() {
        User expected = client.users().create(createUser());

        // Request only name.familyName
        User actual = client.users().get(expected.getId(), List.of("name.familyName"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNotNull(actual.getName());
        assertEquals(expected.getName().getFamilyName(), actual.getName().getFamilyName());
        assertNull(actual.getName().getGivenName());
        assertNull(actual.getUserName());
    }

    @Test
    public void testGetWithExcludedAttributes() {
        User expected = client.users().create(createUser());

        // Exclude emails
        User actual = client.users().get(expected.getId(), null, List.of("emails"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getEmails());
        assertNotNull(actual.getName());
    }

    @Test
    public void testGetWithExcludedAttributesCannotExcludeId() {
        User expected = client.users().create(createUser());

        // Attempting to exclude id should have no effect (returned: always)
        User actual = client.users().get(expected.getId(), null, List.of("id"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getId(), actual.getId());
    }

    @Test
    public void testGetAllWithAttributes() {
        User expected = client.users().create(createUser());

        // Request only userName for list
        ListResponse<User> response = client.users().getAll(List.of("userName"), null);
        assertNotNull(response);
        assertThat(response.getTotalResults(), greaterThanOrEqualTo(1));

        User actual = response.getResources().stream()
                .filter(u -> u.getId().equals(expected.getId()))
                .findFirst().orElse(null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getName());
        assertNull(actual.getEmails());
    }

    @Test
    public void testGetAllWithExcludedAttributes() {
        User expected = client.users().create(createUser());

        // Exclude emails from list
        ListResponse<User> response = client.users().getAll(null, List.of("emails"));
        assertNotNull(response);
        assertThat(response.getTotalResults(), greaterThanOrEqualTo(1));

        User actual = response.getResources().stream()
                .filter(u -> u.getId().equals(expected.getId()))
                .findFirst().orElse(null);
        assertNotNull(actual);
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getEmails());
    }

    @Test
    public void testGetWithMultipleAttributes() {
        User expected = client.users().create(createUser());

        // Request userName and emails
        User actual = client.users().get(expected.getId(), List.of("userName", "emails"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNotNull(actual.getEmails());
        assertNull(actual.getName());
        assertNull(actual.getActive());
    }

    @Test
    public void testGetWithBothAttributesAndExcludedAttributes() {
        User expected = client.users().create(createUser());

        // Include userName and emails, then exclude emails
        // Per issue spec: apply inclusion first, then exclusion
        User actual = client.users().get(expected.getId(), List.of("userName", "emails"), List.of("emails"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getEmails());
        assertNull(actual.getName());
    }

    @Test
    public void testGetWithAttributeInBothIncludeAndExclude() {
        User expected = client.users().create(createUser());

        // Same attribute in both lists — inclusion first, then exclusion removes it
        User actual = client.users().get(expected.getId(), List.of("userName"), List.of("userName"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNull(actual.getUserName());
    }

    @Test
    public void testGetWithNonExistingAttribute() {
        User expected = client.users().create(createUser());

        // Non-existing attribute should be silently ignored (best-effort)
        User actual = client.users().get(expected.getId(), List.of("userName", "nonExistingAttr"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getName());
    }

    @Test
    public void testGetWithAttributesCaseInsensitive() {
        User expected = client.users().create(createUser());

        // Attribute names are case insensitive per RFC 7644, Section 3.10
        User actual = client.users().get(expected.getId(), List.of("USERNAME"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertEquals(expected.getUserName(), actual.getUserName());
        assertNull(actual.getName());
        assertNull(actual.getEmails());
    }

    @Test
    public void testGetWithExcludedSubAttribute() {
        User expected = client.users().create(createUser());

        // Exclude a sub-attribute: name.givenName should be excluded but name.familyName kept
        User actual = client.users().get(expected.getId(), null, List.of("name.givenName"));
        assertNotNull(actual);
        assertNotNull(actual.getName());
        assertNull(actual.getName().getGivenName());
        assertEquals(expected.getName().getFamilyName(), actual.getName().getFamilyName());
        assertEquals(expected.getUserName(), actual.getUserName());
    }

    @Test
    public void testGetWithExtensionUrnAttribute() {
        addEnterpriseUserUserProfileAttributes();
        User expected = createUser();
        EnterpriseUser enterpriseUser = new EnterpriseUser();
        enterpriseUser.setEmployeeNumber("12345");
        enterpriseUser.setDepartment("Engineering");
        expected.setEnterpriseUser(enterpriseUser);
        expected = client.users().create(expected);

        // Requesting the extension URN should return all extension attributes
        User actual = client.users().get(expected.getId(),
                List.of("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User"), null);
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNotNull(actual.getEnterpriseUser());
        assertEquals("12345", actual.getEnterpriseUser().getEmployeeNumber());
        assertEquals("Engineering", actual.getEnterpriseUser().getDepartment());
        assertNull(actual.getUserName());
        assertNull(actual.getName());
    }

    @Test
    public void testGetWithExcludedExtensionUrnAttribute() {
        addEnterpriseUserUserProfileAttributes();
        User expected = createUser();
        EnterpriseUser enterpriseUser = new EnterpriseUser();
        enterpriseUser.setEmployeeNumber("12345");
        enterpriseUser.setDepartment("Engineering");
        expected.setEnterpriseUser(enterpriseUser);
        expected = client.users().create(expected);

        // Requesting the extension URN should return all extension attributes
        User actual = client.users().get(expected.getId(),
                null, List.of("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User"));
        assertNotNull(actual);
        assertNotNull(actual.getId());
        assertNull(actual.getEnterpriseUser());
    }

    @Test
    public void testCreateCustomAttribute() {
        String fooSchema = "urn:my:params:scim:schemas:extension:foo:1.0:User";
        addOrReplaceUPAttribute(fooSchema, "memberOf");

        String barSchema = "urn:my:params:scim:schemas:extension:bar:1.0:User";
        addOrReplaceUPAttribute(barSchema, "myattribute");

        User user = new User();

        user.addSchema(fooSchema);
        user.addSchema(barSchema);
        user.setUserName(KeycloakModelUtils.generateId());
        user.setExtensions(new HashMap<>());
        HashMap<Object, Object> keycloakSchema = new HashMap<>();
        keycloakSchema.put("memberOf", "core-iam");
        user.getExtensions().put(fooSchema, keycloakSchema);
        HashMap<Object, Object> customSchemaValues = new HashMap<>();
        customSchemaValues.put("myattribute", "myvalue");
        user.getExtensions().put(barSchema, customSchemaValues);

        try {
            user = client.users().create(user);
            user = client.users().get(user.getId());
            Object value = ofNullable(user.getExtensions()).orElse(Map.of()).get(fooSchema);
            assertInstanceOf(Map.class, value);
            assertTrue(user.getSchemas().contains(fooSchema));
            assertEquals("core-iam", ((Map<?, ?>) value).get("memberOf"));
            value = ofNullable(user.getExtensions()).orElse(Map.of()).get(barSchema);
            assertInstanceOf(Map.class, value);
            assertTrue(user.getSchemas().contains(barSchema));
            assertEquals("myvalue", ((Map<?, ?>) value).get("myattribute"));
        } finally {
            client.users().delete(user.getId());
        }
    }

    @Test
    public void testGetCustomAttribute() {
        UserRepresentation existing = UserBuilder.create()
                .username(KeycloakModelUtils.generateId())
                .email(KeycloakModelUtils.generateId() + "@keycloak.org")
                .firstName("f")
                .lastName("l")
                .enabled(true)
                .build();
        try (Response response = realm.admin().users().create(existing)) {
            String id = ApiUtil.getCreatedId(response);
            existing.setId(id);
        }

        // adds a user profile attribute
        UPAttribute upAttribute = addOrReplaceUPAttribute(KEYCLOAK_USER_SCHEMA, "memberOf");
        existing = realm.admin().users().get(existing.getId()).toRepresentation();
        existing.singleAttribute(upAttribute.getName(), "core-iam");
        realm.admin().users().get(existing.getId()).update(existing);

        String customSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        upAttribute = addOrReplaceUPAttribute(customSchema, "myattribute");
        existing = realm.admin().users().get(existing.getId()).toRepresentation();
        existing.singleAttribute(upAttribute.getName(), "myvalue");
        realm.admin().users().get(existing.getId()).update(existing);

        existing = realm.admin().users().get(existing.getId()).toRepresentation();
        assertNotNull(ofNullable(existing.getAttributes()).orElse(Map.of()).get(upAttribute.getName()));

        User user = client.users().get(existing.getId());
        Object value = ofNullable(user.getExtensions()).orElse(Map.of()).get(KEYCLOAK_USER_SCHEMA);
        assertInstanceOf(Map.class, value);
        assertTrue(user.getSchemas().contains(KEYCLOAK_USER_SCHEMA));
        assertEquals("core-iam", ((Map<?, ?>) value).get("memberOf"));
        value = ofNullable(user.getExtensions()).orElse(Map.of()).get(customSchema);
        assertInstanceOf(Map.class, value);
        assertTrue(user.getSchemas().contains(customSchema));
        assertEquals("myvalue", ((Map<?, ?>) value).get("myattribute"));
    }

    @Test
    public void testSearchCustomAttribute() {
        UserRepresentation existing = UserBuilder.create()
                .username(KeycloakModelUtils.generateId())
                .email(KeycloakModelUtils.generateId() + "@keycloak.org")
                .firstName("f")
                .lastName("l")
                .enabled(true)
                .build();
        try (Response response = realm.admin().users().create(existing)) {
            String id = ApiUtil.getCreatedId(response);
            existing.setId(id);
        }

        // adds a user profile attribute
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute upAttribute = new UPAttribute("keycloak.team", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, KEYCLOAK_USER_SCHEMA + ".memberOf"));
        upAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER), Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER)));
        upConfig.addOrReplaceAttribute(upAttribute);
        realm.admin().users().userProfile().update(upConfig);
        existing = realm.admin().users().get(existing.getId()).toRepresentation();
        existing.singleAttribute(upAttribute.getName(), "core-iam");
        realm.admin().users().get(existing.getId()).update(existing);

        String customSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        upAttribute = new UPAttribute("keycloak.area", Map.of(ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ".myattribute"));
        upAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER), Set.of(UPConfigUtils.ROLE_ADMIN, UPConfigUtils.ROLE_USER)));
        upConfig.addOrReplaceAttribute(upAttribute);
        realm.admin().users().userProfile().update(upConfig);
        existing = realm.admin().users().get(existing.getId()).toRepresentation();
        existing.singleAttribute(upAttribute.getName(), "myvalue");
        realm.admin().users().get(existing.getId()).update(existing);

        ListResponse<User> result = client.users().search(ResourceFilter.filter().eq(KEYCLOAK_USER_SCHEMA + ".memberOf", "core-iam").build());
        assertEquals(1, result.getTotalResults());
        result = client.users().search(ResourceFilter.filter().eq(KEYCLOAK_USER_SCHEMA + ".memberOf", "non-existent").build());
        assertEquals(0, result.getTotalResults());

        result = client.users().search(ResourceFilter.filter().eq(customSchema + ".myattribute", "myvalue").build());
        assertEquals(1, result.getTotalResults());
    }

    @Test
    public void testPatchCustomAttribute() {
        addOrReplaceUPAttribute(KEYCLOAK_USER_SCHEMA, "memberOf");

        String customSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        addOrReplaceUPAttribute(customSchema, "myattribute");

        User user = new User();

        user.addSchema(KEYCLOAK_USER_SCHEMA);
        user.addSchema(customSchema);
        user.setUserName(KeycloakModelUtils.generateId());
        user.setExtensions(new HashMap<>());
        HashMap<Object, Object> keycloakSchema = new HashMap<>();
        keycloakSchema.put("memberOf", "core-iam");
        user.getExtensions().put(KEYCLOAK_USER_SCHEMA, keycloakSchema);
        HashMap<Object, Object> customSchemaValues = new HashMap<>();
        customSchemaValues.put("myattribute", "myvalue");
        user.getExtensions().put(customSchema, customSchemaValues);

        try {
            user = client.users().create(user);
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace(KEYCLOAK_USER_SCHEMA + ":memberOf", "core-iam-updated")
                    .replace(customSchema + ":myattribute", "myvalue-updated")
                    .build());
            user = client.users().get(user.getId());
            Object value = ofNullable(user.getExtensions()).orElse(Map.of()).get(KEYCLOAK_USER_SCHEMA);
            assertInstanceOf(Map.class, value);
            assertTrue(user.getSchemas().contains(KEYCLOAK_USER_SCHEMA));
            assertEquals("core-iam-updated", ((Map<?, ?>) value).get("memberOf"));
            value = ofNullable(user.getExtensions()).orElse(Map.of()).get(customSchema);
            assertInstanceOf(Map.class, value);
            assertTrue(user.getSchemas().contains(customSchema));
            assertEquals("myvalue-updated", ((Map<?, ?>) value).get("myattribute"));
        } finally {
            client.users().delete(user.getId());
        }
    }

    @Test
    public void testPatchRemoveFilteredMultivaluedScalarAttributeWithAndOperator() {
        // Reproducer for issue #51525: AND operator on multivalued scalar attributes
        // AND is not supported because a scalar value cannot satisfy two conditions simultaneously.
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user = client.users().create(user);

        // Add multiple values to the simple scalar multivalued attribute (no .value subattribute)
        client.users().patch(user.getId(), PatchRequest.create()
                .add(customSchema + ":affiliation", "[\"value-a\", \"value-b\", \"value-c\"]")
                .build());

        user = client.users().get(user.getId());
        Map<?, ?> extension = (Map<?, ?>) user.getExtensions().get(customSchema);
        List<?> values = (List<?>) extension.get("affiliation");
        assertNotNull(values, "affiliation attribute should exist");
        assertEquals(3, values.size());

        // PATCH remove with AND filter - should fail with ModelValidationException (400)
        try {
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove(customSchema + ":affiliation[value eq \"value-a\" and value eq \"value-b\"]")
                    .build());
            fail("AND operator should not be supported for multivalued scalar attributes");
        } catch (ScimClientException sce) {
            // Expected: 400 (bad request) because AND is unsupported
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt(),
                    "AND on multivalued attributes should return 400, got " + error.getStatusInt());
            assertTrue(error.getDetail().contains("and operator is not supported for multivalued or non-complex attributes"),
                    "Error should mention AND operator not supported, got: " + error.getDetail());
        }
    }

    @Test
    public void testPatchRemoveFilteredMultivaluedScalarAttributeWithOrOperator() {
        // Reproducer for issue #51525: OR operator on multivalued scalar attributes
        // OR should remove only the matched values, leaving others intact
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user = client.users().create(user);

        // Add multiple values to the simple scalar multivalued attribute (no .value subattribute)
        client.users().patch(user.getId(), PatchRequest.create()
                .add(customSchema + ":affiliation", "[\"value-a\", \"value-b\", \"value-c\"]")
                .build());

        user = client.users().get(user.getId());
        Map<?, ?> extension = (Map<?, ?>) user.getExtensions().get(customSchema);
        List<?> values = (List<?>) extension.get("affiliation");
        assertNotNull(values, "affiliation attribute should exist");
        assertEquals(3, values.size());

        // PATCH remove with OR filter - should remove only matched values
        client.users().patch(user.getId(), PatchRequest.create()
                .remove(customSchema + ":affiliation[value eq \"value-a\" or value eq \"value-b\"]")
                .build());

        user = client.users().get(user.getId());
        extension = (Map<?, ?>) user.getExtensions().get(customSchema);
        values = (List<?>) extension.get("affiliation");
        assertNotNull(values, "affiliation attribute should still exist after filtered remove");

        // Only "value-c" should remain
        assertEquals(1, values.size(),
                "After removing 'value-a' and 'value-b', only 1 value should remain");
        assertTrue(values.contains("value-c"),
                "Only 'value-c' should remain after removing 'value-a' and 'value-b', got: " + values);
    }

    @Test
    public void testOrganizationGroupsNotExposedOnUser() {
        realm.updateWithCleanup(realm -> realm.organizationsEnabled(true));

        OrganizationRepresentation orgRep = new OrganizationRepresentation();
        String orgName = KeycloakModelUtils.generateId();
        orgRep.setName(orgName);
        orgRep.setAlias(orgName);
        orgRep.addDomain(new OrganizationDomainRepresentation(orgName + ".org"));
        try (Response response = realm.admin().organizations().create(orgRep)) {
            orgRep.setId(ApiUtil.getCreatedId(response));
        }
        realm.cleanup().add(realm -> realm.organizations().get(orgRep.getId()).delete().close());

        OrganizationResource orgResource = realm.admin().organizations().get(orgRep.getId());

        GroupRepresentation orgGroup = new GroupRepresentation();
        orgGroup.setName(KeycloakModelUtils.generateId());
        try (Response response = orgResource.groups().addTopLevelGroup(orgGroup)) {
            orgGroup.setId(ApiUtil.getCreatedId(response));
        }

        GroupRepresentation realmGroup = createGroup(KeycloakModelUtils.generateId());

        User user = createUser();
        user.addGroup(realmGroup.getId());
        User expected = client.users().create(user);

        // organization membership is itself a membership in the organization's internal group
        try (Response response = orgResource.members().addMember(expected.getId())) {
            assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
        }
        orgResource.groups().group(orgGroup.getId()).addMember(expected.getId());

        User actual = client.users().get(expected.getId(), List.of("groups"));
        List<GroupMembership> groups = actual.getGroups();

        assertNotNull(groups);
        assertTrue(groups.stream().anyMatch(g -> realmGroup.getId().equals(g.getValue())));
        assertTrue(groups.stream().noneMatch(g -> orgGroup.getId().equals(g.getValue())));
        // neither the organization group nor the organization's internal group are exposed
        assertEquals(1, groups.size());

        // filtering by organization group should not return any users
        String orgGroupFilter = ResourceFilter.filter().eq("groups.value", orgGroup.getId()).build();
        ListResponse<User> orgGroupResponse = client.users().getAll(orgGroupFilter);
        assertNotNull(orgGroupResponse);
        assertEquals(0, orgGroupResponse.getTotalResults());

        // filtering by realm group should return the user
        String realmGroupFilter = ResourceFilter.filter().eq("groups.value", realmGroup.getId()).build();
        ListResponse<User> realmGroupResponse = client.users().getAll(realmGroupFilter);
        assertNotNull(realmGroupResponse);
        assertEquals(1, realmGroupResponse.getTotalResults());
        assertEquals(expected.getId(), realmGroupResponse.getResources().get(0).getId());
    }

    private static void assertGroup(List<GroupMembership> groups, GroupRepresentation group, String type) {
        assertTrue(groups.stream().anyMatch(membership -> {
            boolean found = group.getId().equals(membership.getValue()) && group.getName().equals(membership.getDisplay());

            if (found) {
                return type.equals(membership.getType());
            }

            return false;
        }));
    }

    private GroupRepresentation createGroup(String name) {
        GroupRepresentation group = GroupBuilder.create().name(name).build();
        try (Response response = realm.admin().groups().add(group)) {
            group.setId(ApiUtil.getCreatedId(response));
        }
        return group;
    }

    /**
     * The ids of the groups the user is a member of, read through SCIM, sorted.
     */
    private List<String> getGroupIds(String userId) {
        List<GroupMembership> groups = client.users().get(userId, List.of("groups")).getGroups();
        return groups == null ? List.of() : groups.stream().map(GroupMembership::getValue).sorted().toList();
    }

    /**
     * The ids of the groups the user joined directly, read through the Admin API, sorted.
     */
    private List<String> getDirectGroupIds(String userId) {
        return ofNullable(realm.admin().users().get(userId).groups()).orElse(List.of()).stream()
                .map(GroupRepresentation::getId)
                .sorted()
                .toList();
    }

    /**
     * Creates the user through SCIM and deletes it after the test, so that tests searching the whole realm by group
     * membership do not depend on the order in which the tests run.
     */
    private User createUserWithCleanup(User user) {
        User created = client.users().create(user);
        realm.cleanup().add(realm -> realm.users().get(created.getId()).remove());
        return created;
    }

    private GroupRepresentation createSubGroup(GroupRepresentation parent, String name) {
        GroupResource parentApi = realm.admin().groups().group(parent.getId());
        GroupRepresentation subGroup = GroupBuilder.create().name(name).build();

        try (Response response = parentApi.subGroup(subGroup)) {
            subGroup.setId(ApiUtil.getCreatedId(response));
        }

        return subGroup;
    }

    @Test
    public void testMetaLocationUrl() {
        User user = client.users().create(createUser());
        String id = user.getId();

        // location from create response should end with /Users/{id}
        assertNotNull(user.getMeta());
        assertTrue(user.getMeta().getLocation().endsWith("/Users/" + id),
                "Create location should end with /Users/" + id + " but was: " + user.getMeta().getLocation());
        assertFalse(user.getMeta().getLocation().contains(id + "/" + id),
                "Create location should not contain duplicated ID: " + user.getMeta().getLocation());

        // location from single-resource GET should also be correct
        User fetched = client.users().get(id);
        assertNotNull(fetched.getMeta());
        assertTrue(fetched.getMeta().getLocation().endsWith("/Users/" + id),
                "GET location should end with /Users/" + id + " but was: " + fetched.getMeta().getLocation());
        assertFalse(fetched.getMeta().getLocation().contains(id + "/" + id),
                "GET location should not contain duplicated ID: " + fetched.getMeta().getLocation());

        // location from list response should match
        String filter = ResourceFilter.filter().eq("userName", user.getUserName()).build();
        ListResponse<User> response = client.users().getAll(filter);
        assertFalse(response.getResources().isEmpty());
        User listed = response.getResources().get(0);
        assertNotNull(listed.getMeta());
        assertTrue(listed.getMeta().getLocation().endsWith("/Users/" + id),
                "List location should end with /Users/" + id + " but was: " + listed.getMeta().getLocation());

        // all three locations should be equal
        assertEquals(user.getMeta().getLocation(), fetched.getMeta().getLocation());
        assertEquals(user.getMeta().getLocation(), listed.getMeta().getLocation());
    }

    @Test
    public void testMetaTimestamps() {
        User user = client.users().create(createUser());
        User afterCreate = client.users().get(user.getId());
        assertNotNull(afterCreate.getMeta().getCreated());
        assertNotNull(afterCreate.getMeta().getLastModified());

        Instant createdTimestamp = Instant.parse(afterCreate.getMeta().getCreated());
        Instant lastModifiedAfterCreate = Instant.parse(afterCreate.getMeta().getLastModified());

        // after create, lastModified should be >= created
        assertThat(lastModifiedAfterCreate, greaterThanOrEqualTo(createdTimestamp));

        // update the user
        afterCreate.setEmail(afterCreate.getUserName() + "@updated.org");
        client.users().update(afterCreate);
        User afterUpdate = client.users().get(afterCreate.getId());

        Instant createdAfterUpdate = Instant.parse(afterUpdate.getMeta().getCreated());
        Instant lastModifiedAfterUpdate = Instant.parse(afterUpdate.getMeta().getLastModified());

        // created should not change after update
        assertEquals(createdTimestamp, createdAfterUpdate);
        // lastModified should be >= created after update
        assertThat(lastModifiedAfterUpdate, greaterThanOrEqualTo(createdAfterUpdate));
        // lastModified should have advanced after update
        assertThat(lastModifiedAfterUpdate, greaterThanOrEqualTo(lastModifiedAfterCreate));
    }

    private void assertRootAttributes(User actual, User expected) {
        assertNotNull(actual);
        assertTrue(actual.hasSchema(getCoreSchema(expected.getClass())));
        assertNotNull(actual.getMeta());
        assertEquals(USER_RESOURCE_TYPE, actual.getMeta().getResourceType());
        assertNotNull(actual.getMeta().getCreated());
        assertNotNull(actual.getMeta().getLastModified());
        assertNotNull(actual.getMeta().getLocation());
        assertEquals(expected.getUserName(), actual.getUserName());

        if (expected.getActive() != null) {
            assertEquals(expected.getActive(), actual.getActive());
        }

        if (expected.getEmails() != null) {
            for (Email email : expected.getEmails()) {
                Email actualEmail = actual.getEmails().stream()
                        .filter((e) -> email.getValue() != null && email.getValue().equals(e.getValue()))
                        .findFirst()
                        .orElse(null);
                assertNotNull(actualEmail);
                assertEquals(email.getType(), actualEmail.getType());
                assertEquals(email.getPrimary(), actualEmail.getPrimary());
            }
        }

        Name name = expected.getName();

        if (name != null) {
            assertEquals(name.getFamilyName(), actual.getName().getFamilyName());
            assertEquals(name.getGivenName(), actual.getName().getGivenName());
            assertEquals(name.getMiddleName(), actual.getName().getMiddleName());
//            assertEquals(name.getFormatted(), actual.getName().getFormatted());
            assertEquals(name.getHonorificPrefix(), actual.getName().getHonorificPrefix());
            assertEquals(name.getHonorificSuffix(), actual.getName().getHonorificSuffix());
        }

//        assertEquals(expected.getNickName(), actual.getNickName());
    }

    private User createUser() {
        User user = new User();

        user.setUserName(KeycloakModelUtils.generateId());
        user.setEmail(user.getUserName() + "@keycloak.org");
        user.setExternalId(KeycloakModelUtils.generateId());
        user.setActive(true);

        Name name = new Name();
        name.setGivenName(user.getUserName() + "_Given");
        name.setFamilyName(user.getUserName() + "_Family");
        user.setName(name);

        user.setNickName("mynickname");

        return user;
    }

    @Disabled("Update attribute validation after adding custom attributes")
    @Test
    public void testCreateWithInvalidAttribute() {
        User user = new User() {
            @Override
            public Set<String> getSchemas() {
                return Set.of(Scim.USER_CORE_SCHEMA);
            }

            @JsonProperty("invalidAttribute")
            public String getInvalidAttribute() {
                return "invalidValue";
            }
        };

        try {
            client.users().create(user);
            fail("should fail because of invalid attribute");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertNotNull(error.getDetail());
            assertTrue(error.getDetail().contains("invalidAttribute"));
        }
    }

    @Test
    public void testCreateWithoutUserNameFails() {
        User user = new User();

        try {
            client.users().create(user);
            fail("should fail because userName is required");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertNotNull(error.getDetail());
            assertTrue(error.getDetail().contains("username is required"));
        }
    }

    @Test
    public void testCreateWithoutEmailFailsWhenEmailAsUsername() {
        RealmRepresentation realmRep = realm.admin().toRepresentation();
        realmRep.setRegistrationEmailAsUsername(true);
        realm.admin().update(realmRep);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());

        try {
            client.users().create(user);
            fail("should fail because email is required when registrationEmailAsUsername is enabled");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(400, error.getStatusInt());
            assertNotNull(error.getDetail());
            assertTrue(error.getDetail().contains("email is required"));
        }
    }

    @Test
    public void testPatchAndUpdateRespectEditPermissions() {
        String attributeName = "scim.protectedAttribute";
        String scimAttributePath = KEYCLOAK_USER_SCHEMA + ":protectedAttribute";
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute upAttribute = new UPAttribute(attributeName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, scimAttributePath));
        upAttribute.setPermissions(
                new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of()));
        upConfig.addOrReplaceAttribute(upAttribute);
        realm.admin().users().userProfile().update(upConfig);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        try {
            user = client.users().create(user);

            // PATCH replace should not be able to write a view-only attribute
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace(scimAttributePath, "scim-patch")
                    .build());
            Map<String, List<String>> attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertTrue(attributes == null || !attributes.containsKey(attributeName));

            // PATCH add should not be able to write a view-only attribute
            client.users().patch(user.getId(), PatchRequest.create()
                    .add(scimAttributePath, "scim-add")
                    .build());
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertTrue(attributes == null || !attributes.containsKey(attributeName));

            // temporarily allow admin edits so we can set the attribute value
            upAttribute.setPermissions(
                    new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
            upConfig.addOrReplaceAttribute(upAttribute);
            realm.admin().users().userProfile().update(upConfig);
            UserRepresentation rep = realm.admin().users().get(user.getId()).toRepresentation();
            rep.singleAttribute(attributeName, "admin-set-value");
            realm.admin().users().get(user.getId()).update(rep);
            // restore view-only permissions
            upAttribute.setPermissions(
                    new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of()));
            upConfig.addOrReplaceAttribute(upAttribute);
            realm.admin().users().userProfile().update(upConfig);
            attributes = realm.admin().users().get(user.getId()).toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value"), attributes.get(attributeName));

            // PATCH remove should not be able to remove a view-only attribute
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove(scimAttributePath)
                    .build());
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value"), attributes.get(attributeName));

            // PUT should not be able to write a view-only attribute
            user.addSchema(KEYCLOAK_USER_SCHEMA);
            user.setExtensions(new HashMap<>());
            Map<Object, Object> extensionValues = new HashMap<>();
            extensionValues.put("protectedAttribute", "scim-update");
            user.getExtensions().put(KEYCLOAK_USER_SCHEMA, extensionValues);
            User updated = client.users().update(user.getId(), user);
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value"), attributes.get(attributeName));

            // verify the SCIM response reflects the actual stored value, not the sent value
            Map<String, Object> responseExtensions = updated.getExtensions();
            if (responseExtensions != null && responseExtensions.containsKey(KEYCLOAK_USER_SCHEMA)) {
                Map<String, Object> schemaValues = (Map<String, Object>) responseExtensions.get(KEYCLOAK_USER_SCHEMA);
                assertNotEquals("scim-update", schemaValues.get("protectedAttribute"),
                        "PUT response should not echo back the value that was not persisted");
            }
        } finally {
            if (user.getId() != null) {
                client.users().delete(user.getId());
            }
        }
    }

    @Test
    public void testPatchAndUpdateRespectEditPermissionsMultivalued() {
        String attributeName = "scim.protectedMultiAttribute";
        String scimAttributePath = KEYCLOAK_USER_SCHEMA + ":protectedMultiAttribute";
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();
        UPAttribute upAttribute = new UPAttribute(attributeName, Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, scimAttributePath));
        upAttribute.setMultivalued(true);
        upAttribute.setPermissions(
                new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of()));
        upConfig.addOrReplaceAttribute(upAttribute);
        realm.admin().users().userProfile().update(upConfig);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        try {
            user = client.users().create(user);

            // PATCH replace should not be able to write a view-only attribute (using JSON array)
            client.users().patch(user.getId(), PatchRequest.create()
                    .replace(scimAttributePath, "[\"scim-patch\"]")
                    .build());
            Map<String, List<String>> attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertTrue(attributes == null || !attributes.containsKey(attributeName));

            // PATCH add should not be able to write a view-only attribute (using JSON array)
            client.users().patch(user.getId(), PatchRequest.create()
                    .add(scimAttributePath, "[\"scim-add\"]")
                    .build());
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertTrue(attributes == null || !attributes.containsKey(attributeName));

            // temporarily allow admin edits so we can set the attribute values
            upAttribute.setPermissions(
                    new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
            upConfig.addOrReplaceAttribute(upAttribute);
            realm.admin().users().userProfile().update(upConfig);

            UserRepresentation rep = realm.admin().users().get(user.getId()).toRepresentation();
            if (rep.getAttributes() == null) {
                rep.setAttributes(new HashMap<>());
            }
            // Set multiple values
            rep.getAttributes().put(attributeName, List.of("admin-set-value-1", "admin-set-value-2"));
            realm.admin().users().get(user.getId()).update(rep);

            // restore view-only permissions
            upAttribute.setPermissions(
                    new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of()));
            upConfig.addOrReplaceAttribute(upAttribute);
            realm.admin().users().userProfile().update(upConfig);

            attributes = realm.admin().users().get(user.getId()).toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value-1", "admin-set-value-2"), attributes.get(attributeName));

            // PATCH remove should not be able to remove a view-only attribute
            client.users().patch(user.getId(), PatchRequest.create()
                    .remove(scimAttributePath)
                    .build());
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value-1", "admin-set-value-2"), attributes.get(attributeName));

            // PUT should not be able to write a view-only attribute
            user.addSchema(KEYCLOAK_USER_SCHEMA);
            user.setExtensions(new HashMap<>());
            Map<Object, Object> extensionValues = new HashMap<>();
            // Provide a list for the multivalued extension update attempt
            extensionValues.put("protectedMultiAttribute", List.of("scim-update"));
            user.getExtensions().put(KEYCLOAK_USER_SCHEMA, extensionValues);

            User updated = client.users().update(user.getId(), user);
            attributes = realm.admin().users().get(user.getId())
                    .toRepresentation().getAttributes();
            assertNotNull(attributes);
            assertEquals(List.of("admin-set-value-1", "admin-set-value-2"), attributes.get(attributeName));

            // verify the SCIM response reflects the actual stored values, not the sent values
            Map<String, Object> responseExtensions = updated.getExtensions();
            if (responseExtensions != null && responseExtensions.containsKey(KEYCLOAK_USER_SCHEMA)) {
                Map<String, Object> schemaValues = (Map<String, Object>) responseExtensions.get(KEYCLOAK_USER_SCHEMA);
                Object returnedValue = schemaValues.get("protectedMultiAttribute");
                if (returnedValue instanceof List<?> scimList) {
                    assertFalse(scimList.contains("scim-update"),
                            "PUT response should not echo back the value that was not persisted");
                    assertTrue(scimList.containsAll(List.of("admin-set-value-1", "admin-set-value-2")),
                            "PUT response should reflect the persisted read-only values");
                }
            }
        } finally {
            if (user.getId() != null) {
                client.users().delete(user.getId());
            }
        }
    }

    @Test
    public void testCreateDuplicate() {
        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        client.users().create(user);

        try {
            client.users().create(user);
            fail("should fail because of duplicate user");
        } catch (ScimClientException sce) {
            ErrorResponse error = sce.getError();
            assertNotNull(error);
            assertEquals(409, error.getStatusInt());
            assertEquals("uniqueness", error.getScimType());
            assertNotNull(error.getDetail());
        }
    }

    @Test
    public void testGetMultivaluedCustomAttributesWithAndWithoutValueSubAttribute() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        UserRepresentation existing = UserBuilder.create()
                .username(KeycloakModelUtils.generateId())
                .email(KeycloakModelUtils.generateId() + "@keycloak.org")
                .firstName("f")
                .lastName("l")
                .enabled(true)
                .build();
        Map<String, List<String>> attributes = new HashMap<>();
        List<String> expectedAssuranceValues = List.of(
                "https://refeds.org/assurance/ID/unique",
                "https://refeds.org/assurance/IAP/low",
                "https://aarc-project.eu/policy/authn-assurance/assam");
        List<String> expectedAffiliationValues = List.of("member", "faculty");
        attributes.put("assurance", expectedAssuranceValues);
        attributes.put("affiliation", expectedAffiliationValues);
        existing.setAttributes(attributes);
        try (Response response = realm.admin().users().create(existing)) {
            String id = ApiUtil.getCreatedId(response);
            existing.setId(id);
        }

        User user = client.users().get(existing.getId());
        Object extension = ofNullable(user.getExtensions()).orElse(Map.of()).get(customSchema);
        assertInstanceOf(Map.class, extension);
        assertTrue(user.getSchemas().contains(customSchema));

        Object assurance = ((Map<?, ?>) extension).get("assurance");
        assertInstanceOf(List.class, assurance);
        assertEquals(expectedAssuranceValues.size(), ((List<?>) assurance).size());
        for (int i = 0; i < expectedAssuranceValues.size(); i++) {
            Object valueNode = ((List<?>) assurance).get(i);
            assertInstanceOf(Map.class, valueNode);
            assertEquals(expectedAssuranceValues.get(i), ((Map<?, ?>) valueNode).get("value"));
        }

        Object affiliation = ((Map<?, ?>) extension).get("affiliation");
        assertInstanceOf(List.class, affiliation);
        assertEquals(expectedAffiliationValues, affiliation);
    }

    @Test
    public void testCreateAndPutMultivaluedCustomAttributes() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user.addSchema(customSchema);

        Map<String, Object> customSchemaValues = new HashMap<>();
        customSchemaValues.put("assurance", List.of(
                Map.of("value", "https://refeds.org/assurance/ID/unique"),
                Map.of("value", "https://refeds.org/assurance/IAP/low")
        ));
        customSchemaValues.put("affiliation", List.of("member", "faculty"));

        user.setExtensions(new HashMap<>());
        user.getExtensions().put(customSchema, customSchemaValues);

        user = client.users().create(user);
        User actual = client.users().get(user.getId());

        Map<?, ?> extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        List<?> assurance = (List<?>) extension.get("assurance");
        assertEquals(2, assurance.size());
        List<String> expectedAssuranceValues = List.of("https://refeds.org/assurance/ID/unique", "https://refeds.org/assurance/IAP/low");
        List<String> actualAssuranceValues = assurance.stream().map(valueNode -> assertInstanceOf(Map.class, valueNode)).map(map -> (String) map.get("value")).toList();
        assertTrue(actualAssuranceValues.containsAll(expectedAssuranceValues));

        List<?> affiliation = (List<?>) extension.get("affiliation");
        assertEquals(2, affiliation.size());
        assertTrue(affiliation.containsAll(List.of("member", "faculty")));

        customSchemaValues.put("assurance", List.of(Map.of("value", "https://refeds.org/assurance/IAP/low-updated")));
        customSchemaValues.put("affiliation", List.of("staff"));
        actual.getExtensions().put(customSchema, customSchemaValues);

        actual = client.users().update(actual);

        extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        assurance = (List<?>) extension.get("assurance");
        assertEquals(1, assurance.size());
        assertEquals("https://refeds.org/assurance/IAP/low-updated", ((Map<?, ?>) assurance.get(0)).get("value"));

        affiliation = (List<?>) extension.get("affiliation");
        assertEquals(1, affiliation.size());
        assertEquals("staff", affiliation.get(0));
    }

    @Test
    public void testPatchMultivaluedCustomAttributes() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user = client.users().create(user);

        client.users().patch(user.getId(), PatchRequest.create()
                .add(customSchema + ":assurance", "[{\"value\": \"https://refeds.org/assurance/ID/unique\"}]")
                .add(customSchema + ":affiliation", "[\"member\"]")
                .build());

        User actual = client.users().get(user.getId());
        Map<?, ?> extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        List<?> assurance = (List<?>) extension.get("assurance");
        assertEquals(1, assurance.size());
        assertEquals("https://refeds.org/assurance/ID/unique", ((Map<?, ?>) assurance.get(0)).get("value"));

        List<?> affiliation = (List<?>) extension.get("affiliation");
        assertEquals(1, affiliation.size());
        assertEquals("member", affiliation.get(0));

        client.users().patch(user.getId(), PatchRequest.create()
                .replace(customSchema + ":assurance", "[{\"value\": \"https://refeds.org/assurance/IAP/low\"}, {\"value\": \"https://refeds.org/assurance/IAP/low-updated\"}]")
                .replace(customSchema + ":affiliation", "[\"faculty\", \"staff\"]")
                .build());

        actual = client.users().get(user.getId());
        extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        assurance = (List<?>) extension.get("assurance");
        assertEquals(2, assurance.size());
        List<String> expectedAssuranceValues = List.of("https://refeds.org/assurance/IAP/low", "https://refeds.org/assurance/IAP/low-updated");
        List<String> actualAssuranceValues = assurance.stream().map(valueNode -> assertInstanceOf(Map.class, valueNode)).map(map -> (String) map.get("value")).toList();
        assertTrue(actualAssuranceValues.containsAll(expectedAssuranceValues));

        affiliation = (List<?>) extension.get("affiliation");
        assertEquals(2, affiliation.size());
        assertTrue(affiliation.containsAll(List.of("faculty", "staff")));

        client.users().patch(user.getId(), PatchRequest.create()
                .remove(customSchema + ":assurance")
                .remove(customSchema + ":affiliation")
                .build());

        actual = client.users().get(user.getId());
        assertNull(actual.getExtensions());
    }

    @Test
    public void testPatchRemoveFilteredMultivaluedCustomAttributes() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user = client.users().create(user);

        client.users().patch(user.getId(), PatchRequest.create()
                .add(customSchema + ":assurance", "[{\"value\": \"https://refeds.org/assurance/ID/unique\"}, {\"value\": \"https://refeds.org/assurance/IAP/low\"}]")
                .add(customSchema + ":affiliation", "[\"member\", \"faculty\"]")
                .build());

        client.users().patch(user.getId(), PatchRequest.create()
                .remove(customSchema + ":assurance[value eq \"https://refeds.org/assurance/IAP/low\"]")
                .build());

        User actual = client.users().get(user.getId());
        Map<?, ?> extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        List<?> assurance = (List<?>) extension.get("assurance");
        assertNotNull(assurance, "all values were removed instead of only the filtered one");
        assertEquals(1, assurance.size());
        assertEquals("https://refeds.org/assurance/ID/unique", ((Map<?, ?>) assurance.get(0)).get("value"));

        // a multivalued attribute without the ".value" annotation is filtered the same way
        client.users().patch(user.getId(), PatchRequest.create()
                .remove(customSchema + ":affiliation[value eq \"member\"]")
                .build());

        actual = client.users().get(user.getId());
        extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        List<?> affiliation = (List<?>) extension.get("affiliation");
        assertNotNull(affiliation, "all values were removed instead of only the filtered one");
        assertEquals(1, affiliation.size());
        assertEquals("faculty", affiliation.get(0));

        // SCIM attribute names are case-insensitive
        client.users().patch(user.getId(), PatchRequest.create()
                .remove(customSchema + ":affiliation[VALUE eq \"faculty\"]")
                .build());

        actual = client.users().get(user.getId());
        extension = (Map<?, ?>) actual.getExtensions().get(customSchema);
        assertNull(extension.get("affiliation"));
        assertEquals(1, ((List<?>) extension.get("assurance")).size());
    }

    @Test
    public void testFilterMultivaluedCustomAttributes() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        setupMultivaluedCustomAttributes(customSchema);

        User user = new User();
        user.setUserName(KeycloakModelUtils.generateId());
        user.addSchema(customSchema);
        user.setExtensions(new HashMap<>());

        Map<String, Object> customSchemaValues = new HashMap<>();
        customSchemaValues.put("assurance", List.of(
                Map.of("value", "https://refeds.org/assurance/ID/unique"),
                Map.of("value", "https://refeds.org/assurance/IAP/low")
        ));
        customSchemaValues.put("affiliation", List.of("member", "faculty"));
        user.getExtensions().put(customSchema, customSchemaValues);

        user = client.users().create(user);

        // filter on multivalued .value complex attribute — match one of the values
        ListResponse<User> result = client.users().search(
                ResourceFilter.filter().eq(customSchema + ":assurance.value", "https://refeds.org/assurance/ID/unique").build());
        assertEquals(1, result.getTotalResults());
        assertEquals(user.getId(), result.getResources().get(0).getId());

        // filter on multivalued .value complex attribute — match the other value
        result = client.users().search(
                ResourceFilter.filter().eq(customSchema + ":assurance.value", "https://refeds.org/assurance/IAP/low").build());
        assertEquals(1, result.getTotalResults());

        // filter on multivalued .value complex attribute — no match
        result = client.users().search(
                ResourceFilter.filter().eq(customSchema + ":assurance.value", "non-existent").build());
        assertEquals(0, result.getTotalResults());

        // filter on multivalued flat attribute — match one of the values
        result = client.users().search(
                ResourceFilter.filter().eq(customSchema + ":affiliation", "member").build());
        assertEquals(1, result.getTotalResults());
        assertEquals(user.getId(), result.getResources().get(0).getId());

        // filter on multivalued flat attribute — no match
        result = client.users().search(
                ResourceFilter.filter().eq(customSchema + ":affiliation", "non-existent").build());
        assertEquals(0, result.getTotalResults());
    }

    @Test
    public void testIncompatibleMultivaluedSiblingMapping() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();

        UPAttribute valueAttr = new UPAttribute("assurance", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":assurance.value"));
        valueAttr.setMultivalued(true);
        valueAttr.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(valueAttr);

        UPAttribute siblingAttr = new UPAttribute("assuranceType", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":assurance.type"));
        siblingAttr.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(siblingAttr);

        try {
            realm.admin().users().userProfile().update(upConfig);
            fail("should fail because multivalued '.value' cannot be combined with sibling sub-attributes");
        } catch (BadRequestException e) {
            assertTrue(e.getResponse().getStatus() == 400);
        }
    }

    @Test
    public void testManyToOneScimAttributeMapping() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        String scimAttribute = customSchema + ":mobileNumber";
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();

        UPAttribute mobileAttr = new UPAttribute("mobile", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, scimAttribute));
        mobileAttr.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(mobileAttr);

        UPAttribute phoneAttr = new UPAttribute("phone", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, scimAttribute));
        phoneAttr.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(phoneAttr);

        try {
            realm.admin().users().userProfile().update(upConfig);
            fail("should fail because multiple user profile attributes cannot be mapped to the same SCIM attribute");
        } catch (BadRequestException e) {
            assertTrue(e.getResponse().getStatus() == 400);
        }
    }

    private void setupMultivaluedCustomAttributes(String customSchema) {
        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();

        UPAttribute assuranceAttribute = new UPAttribute("assurance", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":assurance.value"));
        assuranceAttribute.setMultivalued(true);
        assuranceAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(assuranceAttribute);

        UPAttribute affiliationAttribute = new UPAttribute("affiliation", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":affiliation"));
        affiliationAttribute.setMultivalued(true);
        affiliationAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(affiliationAttribute);

        realm.admin().users().userProfile().update(upConfig);
    }

    private void registerProviderEventListener() {
        runOnServer.run(session -> {
            ProviderEventCollector collector = ProviderEventCollector.getInstance();
            session.getKeycloakSessionFactory().register(collector);
            collector.clear();
        });
    }

    private void unregisterProviderEventListener() {
        runOnServer.run(session -> {
            ProviderEventCollector collector = ProviderEventCollector.getInstance();
            session.getKeycloakSessionFactory().unregister(collector);
            collector.clear();
        });
    }

    private static RunOnServer assertUserRemovedEventFired() {
        return session -> assertFalse(ProviderEventCollector.getInstance().getEvents(UserRemovedEvent.class).isEmpty(), "User removed event was not fired");
    }

    private static class ProviderEventCollector implements ProviderEventListener, Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private static final ProviderEventCollector INSTANCE = new ProviderEventCollector();

        private final List<ProviderEvent> events = new CopyOnWriteArrayList<>();

        private ProviderEventCollector() {}

        public static ProviderEventCollector getInstance() {
            return INSTANCE;
        }

        @Override
        public void onEvent(ProviderEvent event) {
            if (event instanceof UserRemovedEvent) {
                events.add(event);
            }
        }

        public <T extends ProviderEvent> List<T> getEvents(Class<T> eventType) {
            return events.stream()
                    .filter(eventType::isInstance)
                    .map(eventType::cast)
                    .toList();
        }

        public void clear() {
            events.clear();
        }
    }
}
