package org.keycloak.tests.ssf.subject;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.keycloak.common.Profile;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.ssf.Ssf;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.annotations.TestSetup;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.DefaultKeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.userprofile.Attributes;
import org.keycloak.userprofile.UserProfile;
import org.keycloak.userprofile.UserProfileConstants;
import org.keycloak.userprofile.UserProfileContext;
import org.keycloak.userprofile.UserProfileProvider;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@KeycloakIntegrationTest(config = SsfNotifyProfileTests.SsfServerConfig.class)
public class SsfNotifyProfileTests {

    private static final String USERNAME = "ssf-profile-user";
    private static final String NOTIFY_KEY = "ssf.notify.receiver";
    private static final String REMOVED_AT_KEY = "ssf.notifyRemovedAt.receiver";
    private static final String UNMANAGED_NOTIFY_KEY = "SsF.notify.unmanaged";
    private static final String UNMANAGED_REMOVED_AT_KEY = "ssf.notifyRemovedAt.unmanaged";

    @InjectRealm(config = ProfileRealm.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @TestSetup
    public void configureUserProfile() {
        UPConfig config = realm.admin().users().userProfile().getConfiguration();
        config.setUnmanagedAttributePolicy(UPConfig.UnmanagedAttributePolicy.ENABLED);

        UPAttributePermissions permissions = new UPAttributePermissions(Set.of(UserProfileConstants.ROLE_USER),
                Set.of(UserProfileConstants.ROLE_USER, UserProfileConstants.ROLE_ADMIN));
        UPAttribute notifyAttribute = new UPAttribute(NOTIFY_KEY, permissions);
        notifyAttribute.setMultivalued(true);
        UPAttribute removedAtAttribute = new UPAttribute(REMOVED_AT_KEY, permissions);
        removedAtAttribute.setMultivalued(true);
        config.addOrReplaceAttribute(notifyAttribute);
        config.addOrReplaceAttribute(removedAtAttribute);

        realm.admin().users().userProfile().update(config);
    }

    @ParameterizedTest
    @EnumSource(value = UserProfileContext.class, names = {"ACCOUNT", "UPDATE_PROFILE", "IDP_REVIEW", "REGISTRATION", "UPDATE_EMAIL"})
    public void selfServiceContextOmitsReservedInput(UserProfileContext context) {
        runOnServer.run(session -> {
            // given
            RealmModel serverRealm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(serverRealm, USERNAME);
            Map<String, Object> input = Map.of(
                    "user.attributes.SSF.NOTIFY.receiver", List.of("false", "alias"),
                    NOTIFY_KEY, List.of("false", "changed"),
                    REMOVED_AT_KEY, List.of("456", "changed"),
                    UNMANAGED_NOTIFY_KEY, List.of("false", "alias"),
                    UNMANAGED_REMOVED_AT_KEY, List.of("456", "alias"));

            // when
            UserProfile profile = session.getProvider(UserProfileProvider.class).create(context, input, user);

            // then
            Attributes attributes = profile.getAttributes();
            Assertions.assertFalse(attributes.contains(NOTIFY_KEY));
            Assertions.assertFalse(attributes.contains("SSF.NOTIFY.receiver"));
            Assertions.assertFalse(attributes.contains(REMOVED_AT_KEY));
            Assertions.assertFalse(attributes.contains(UNMANAGED_NOTIFY_KEY));
            Assertions.assertFalse(attributes.contains(UNMANAGED_REMOVED_AT_KEY));
            Assertions.assertFalse(attributes.getUnmanagedAttributes().containsKey(UNMANAGED_NOTIFY_KEY));
            Assertions.assertFalse(attributes.getUnmanagedAttributes().containsKey(UNMANAGED_REMOVED_AT_KEY));
            Assertions.assertTrue(attributes.isReadOnly(NOTIFY_KEY));
            Assertions.assertTrue(attributes.isReadOnly("user.attributes.SSF.NOTIFY.receiver"));
            Assertions.assertNull(attributes.getMetadata(NOTIFY_KEY));
            Assertions.assertNull(attributes.getMetadata(REMOVED_AT_KEY));
        });
    }

    @Test
    public void accountUpdatePreservesReservedValuesAndAllowsOrdinaryEdit() {
        runOnServer.run(session -> {
            // given
            RealmModel serverRealm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(serverRealm, USERNAME);
            Map<String, Object> input = Map.of(
                    NOTIFY_KEY, List.of("false", "changed"),
                    REMOVED_AT_KEY, List.of("456", "changed"),
                    UNMANAGED_NOTIFY_KEY, "attacker",
                    "username", USERNAME,
                    "email", "profile@local.test",
                    "firstName", "Updated",
                    "lastName", "Profile");

            // when
            UserProfile profile = session.getProvider(UserProfileProvider.class).create(UserProfileContext.ACCOUNT, input, user);
            profile.update();

            // then
            Assertions.assertEquals("true", user.getFirstAttribute(NOTIFY_KEY));
            Assertions.assertEquals("123", user.getFirstAttribute(REMOVED_AT_KEY));
            Assertions.assertNull(user.getFirstAttribute(UNMANAGED_NOTIFY_KEY));
            Assertions.assertEquals("Updated", user.getFirstName());
        });
    }

    @Test
    public void adminCanWriteReservedAttributes() {
        runOnServer.run(session -> {
            // given
            RealmModel serverRealm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(serverRealm, USERNAME);
            Map<String, Object> input = Map.of(
                    NOTIFY_KEY, List.of("false", "second"),
                    REMOVED_AT_KEY, List.of("456", "second"));

            // when
            UserProfile profile = session.getProvider(UserProfileProvider.class).create(UserProfileContext.USER_API, input, user);
            profile.update();

            // then
            Assertions.assertEquals(List.of("false", "second"), user.getAttributeStream(NOTIFY_KEY).toList());
            Assertions.assertEquals(List.of("456", "second"), user.getAttributeStream(REMOVED_AT_KEY).toList());
        });
    }

    @Test
    public void registrationCreationOmitsReservedAttributes() {
        runOnServer.run(session -> {
            // given
            Map<String, Object> input = Map.of(
                    "username", "ssf-profile-created",
                    "email", "created@local.test",
                    "firstName", "Created",
                    "lastName", "Profile",
                    NOTIFY_KEY, "false",
                    REMOVED_AT_KEY, "123");

            // when
            UserProfile profile = session.getProvider(UserProfileProvider.class).create(UserProfileContext.REGISTRATION, input, null);
            UserModel created = profile.create();

            // then
            Assertions.assertTrue(created.getAttributeStream(NOTIFY_KEY).findAny().isEmpty());
            Assertions.assertTrue(created.getAttributeStream(REMOVED_AT_KEY).findAny().isEmpty());
        });
    }

    public static class SsfServerConfig extends DefaultKeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return super.configure(config).features(Profile.Feature.SSF);
        }
    }

    public static class ProfileRealm implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.name("ssf-notify-profile")
                    .attribute(Ssf.SSF_TRANSMITTER_ENABLED_KEY, "true")
                    .users(UserBuilder.create(USERNAME).email("profile@local.test").firstName("Profile")
                            .lastName("User").password("password")
                            .attribute(NOTIFY_KEY, "true")
                            .attribute(REMOVED_AT_KEY, "123")
                            .build());
        }
    }
}
