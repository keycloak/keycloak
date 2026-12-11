package org.keycloak.tests.model;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.credential.CredentialModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.models.credential.RecoveryAuthnCodesCredentialModel;
import org.keycloak.models.credential.dto.RecoveryAuthnCodesCredentialData;
import org.keycloak.models.jpa.JpaUserCredentialStore;
import org.keycloak.models.jpa.entities.CredentialEntity;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.RepresentationToModel;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.RealmManager;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.Assertions;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest
public class CredentialModelTest {

    // every test starts with a fresh realm and user, as the tests change the credentials of the shared user
    @InjectRealm(config = CredentialModelRealm.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @TestOnServer
    public void testCredentialCRUD(KeycloakSession session) throws Exception {
        AtomicReference<String> passwordId = new AtomicReference<>();
        AtomicReference<String> otp1Id = new AtomicReference<>();
        AtomicReference<String> otp2Id = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            Assertions.assertEquals(1, list.size());
            passwordId.set(list.get(0).getId());

            // Create 2 OTP credentials (password was already created)
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            otp1 = user.credentialManager().createStoredCredential(otp1);
            otp2 = user.credentialManager().createStoredCredential(otp2);
            otp1Id.set(otp1.getId());
            otp2Id.set(otp2.getId());
        });

        try {

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: password, otp1, otp2
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, passwordId.get(), otp1Id.get(), otp2Id.get());

                // Assert can't move password when newPreviousCredential not found
                Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(passwordId.get(), "not-known"));

                // Assert can't move credential when not found
                Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), "not-known"));

                // Move otp2 up 1 position
                Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), passwordId.get()));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: password, otp2, otp1
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, passwordId.get(), otp2Id.get(), otp1Id.get());

                // Move otp2 to the top
                Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), null));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: otp2, password, otp1
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, otp2Id.get(), passwordId.get(), otp1Id.get());

                // Move password down
                Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(passwordId.get(), otp1Id.get()));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: otp2, otp1, password
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, otp2Id.get(), otp1Id.get(), passwordId.get());

                // Remove otp2 down two positions
                Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), passwordId.get()));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: otp2, otp1, password
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, otp1Id.get(), passwordId.get(), otp2Id.get());

                // Remove password
                Assertions.assertTrue(user.credentialManager().removeStoredCredentialById(passwordId.get()));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

                // Assert priorities: otp2, password
                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                        .collect(Collectors.toList());
                assertOrder(list, otp1Id.get(), otp2Id.get());
            });

        } finally {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
                user.credentialManager().removeStoredCredentialById(otp1Id.get());
                user.credentialManager().removeStoredCredentialById(otp2Id.get());
            });
        }
    }

    @TestOnServer
    public void testCredentialUpdateWithDuplicateLabel(KeycloakSession session) {
        AtomicReference<String> otp1Id = new AtomicReference<>();
        AtomicReference<String> otp2Id = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Create 2 OTP credentials with the same label (as it was in pre-26.3)
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            otp1 = user.credentialManager().createStoredCredential(otp1);
            otp2 = user.credentialManager().createStoredCredential(otp2);
            otp1Id.set(otp1.getId());
            otp2Id.set(otp2.getId());

            // Fake a duplicate label by setting the label directly on the JPA level
            EntityManager em = currentSession.getProvider(JpaConnectionProvider.class).getEntityManager();
            CredentialEntity credentialEntity = em.find(CredentialEntity.class, otp2.getId());
            credentialEntity.setUserLabel("label1");
        });

        try {

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
                CredentialModel credential = user.credentialManager().getStoredCredentialById(otp1Id.get());

                // must not throw an exception even when the two labels are the same
                credential.setSecretData("newsecret");
                user.credentialManager().updateStoredCredential(credential);
            });

        } finally {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
                user.credentialManager().removeStoredCredentialById(otp1Id.get());
                user.credentialManager().removeStoredCredentialById(otp2Id.get());
            });
        }

    }

    @TestOnServer
    public void testRecoveryCodesKeptLast(KeycloakSession session) {
        AtomicReference<String> passwordId = new AtomicReference<>();
        AtomicReference<String> otp1Id = new AtomicReference<>();
        AtomicReference<String> otp2Id = new AtomicReference<>();
        AtomicReference<String> recoveryId = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            Assertions.assertEquals(1, list.size());
            passwordId.set(list.get(0).getId());

            // Recovery codes are set up as first second factor
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            recovery = user.credentialManager().createStoredCredential(recovery);
            recoveryId.set(recovery.getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Assert priorities: password, recovery
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            assertOrder(list, passwordId.get(), recoveryId.get());

            // OTP set up after recovery codes must be inserted before them
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            otp1Id.set(user.credentialManager().createStoredCredential(otp1).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Assert priorities: password, otp1, recovery
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            assertOrder(list, passwordId.get(), otp1Id.get(), recoveryId.get());

            // Even if recovery codes were explicitly moved to the top, new credentials go before them
            Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(recoveryId.get(), null));
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            otp2Id.set(user.credentialManager().createStoredCredential(otp2).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Assert priorities: otp2, recovery, password, otp1
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            assertOrder(list, otp2Id.get(), recoveryId.get(), passwordId.get(), otp1Id.get());
            assertPrioritiesConsecutive(currentSession, list);

            // Regenerated recovery codes end up last again
            Assertions.assertTrue(user.credentialManager().removeStoredCredentialById(recoveryId.get()));
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code3", "code4"),
                    System.currentTimeMillis(), "recovery");
            recoveryId.set(user.credentialManager().createStoredCredential(recovery).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Assert priorities: otp2, password, otp1, recovery
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream()
                    .collect(Collectors.toList());
            assertOrder(list, otp2Id.get(), passwordId.get(), otp1Id.get(), recoveryId.get());
            assertPrioritiesConsecutive(currentSession, list);
        });
    }

    @TestOnServer
    public void testRenameDoesNotWriteBackStaleCredential(KeycloakSession session) {
        AtomicReference<String> recoveryId = new AtomicReference<>();
        AtomicReference<CredentialModel> staleCopy = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            recoveryId.set(user.credentialManager().createStoredCredential(recovery).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            // a copy of the credential as read before a concurrent change
            staleCopy.set(user.credentialManager().getStoredCredentialById(recoveryId.get()));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            // a recovery code is consumed concurrently
            CredentialModel current = user.credentialManager().getStoredCredentialById(recoveryId.get());
            RecoveryAuthnCodesCredentialModel consumed = RecoveryAuthnCodesCredentialModel.createFromCredentialModel(current);
            consumed.removeRecoveryAuthnCode();
            Assertions.assertTrue(user.credentialManager().updateStoredCredential(current, consumed));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // writing the stale copy back must be refused ...
            CredentialModel renamedCurrent = user.credentialManager().getStoredCredentialById(recoveryId.get());
            renamedCurrent.setUserLabel("stale");
            Assertions.assertFalse(user.credentialManager().updateStoredCredential(staleCopy.get(), renamedCurrent));

            // ... while a rename reads the current state and succeeds
            user.credentialManager().updateCredentialLabel(recoveryId.get(), "renamed");
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            CredentialModel current = user.credentialManager().getStoredCredentialById(recoveryId.get());
            Assertions.assertEquals("renamed", current.getUserLabel());
            // the consumed code stayed consumed
            try {
                Assertions.assertEquals(1, JsonSerialization.readValue(current.getCredentialData(), RecoveryAuthnCodesCredentialData.class).getRemainingCodes());
            } catch (IOException e) {
                Assertions.fail(e);
            }
        });
    }

    @TestOnServer
    public void testRemoveRefreshesStaleCredential(KeycloakSession session) {
        AtomicReference<String> passwordId = new AtomicReference<>();
        AtomicReference<String> otpId = new AtomicReference<>();
        AtomicReference<String> recoveryId = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            passwordId.set(user.credentialManager().getStoredCredentialsStream().findFirst().get().getId());
            recoveryId.set(user.credentialManager().createStoredCredential(RecoveryAuthnCodesCredentialModel.createFromValues(
                    List.of("code1", "code2"), System.currentTimeMillis(), "recovery")).getId());
            otpId.set(user.credentialManager().createStoredCredential(OTPCredentialModel.createFromPolicy(realm, "secret1", "label1")).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // read the credential before another transaction changes it (as regenerating recovery codes does)
            Assertions.assertNotNull(user.credentialManager().getStoredCredentialById(recoveryId.get()));
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession otherSession) -> {
                RealmModel otherRealm = otherSession.realms().getRealmByName("test");
                otherSession.getContext().setRealm(otherRealm);
                UserModel otherUser = otherSession.users().getUserByUsername(otherRealm, "test-user@localhost");
                // changes priority and version of the recovery codes credential
                Assertions.assertTrue(otherUser.credentialManager().moveStoredCredentialTo(recoveryId.get(), null));
            });

            // removing the credential read before must not fail because of the concurrent change
            Assertions.assertTrue(user.credentialManager().removeStoredCredentialById(recoveryId.get()));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream().collect(Collectors.toList());
            assertOrder(list, passwordId.get(), otpId.get());
            assertPrioritiesConsecutive(currentSession, list);
        });
    }

    @TestOnServer
    public void testMoveEdgeCases(KeycloakSession session) {
        AtomicReference<String> passwordId = new AtomicReference<>();
        AtomicReference<String> otp1Id = new AtomicReference<>();
        AtomicReference<String> otp2Id = new AtomicReference<>();
        AtomicReference<String> otherUsersCredentialId = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            passwordId.set(user.credentialManager().getStoredCredentialsStream().findFirst().get().getId());
            otp1Id.set(user.credentialManager().createStoredCredential(OTPCredentialModel.createFromPolicy(realm, "secret1", "label1")).getId());
            otp2Id.set(user.credentialManager().createStoredCredential(OTPCredentialModel.createFromPolicy(realm, "secret2", "label2")).getId());

            UserModel other = currentSession.users().addUser(realm, "other-user");
            otherUsersCredentialId.set(other.credentialManager().createStoredCredential(OTPCredentialModel.createFromPolicy(realm, "secret3", "label3")).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // unknown ids, a credential of another user and moving a credential after itself are rejected
            Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo("unknown", null));
            Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(otp1Id.get(), "unknown"));
            Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(otherUsersCredentialId.get(), null));
            Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(otp1Id.get(), otherUsersCredentialId.get()));
            Assertions.assertFalse(user.credentialManager().moveStoredCredentialTo(otp1Id.get(), otp1Id.get()));

            // a move which does not change the order leaves consecutive priorities alone ...
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream().collect(Collectors.toList());
            assertOrder(list, passwordId.get(), otp1Id.get(), otp2Id.get());
            Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), otp1Id.get()));
            assertPrioritiesConsecutive(currentSession, list);

            // ... but renumbers priorities which are not consecutive
            EntityManager em = currentSession.getProvider(JpaConnectionProvider.class).getEntityManager();
            em.find(CredentialEntity.class, otp2Id.get()).setPriority(45);
            em.flush();
            Assertions.assertTrue(user.credentialManager().moveStoredCredentialTo(otp2Id.get(), otp1Id.get()));
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");
            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream().collect(Collectors.toList());
            assertOrder(list, passwordId.get(), otp1Id.get(), otp2Id.get());
            assertPrioritiesConsecutive(currentSession, list);
        });
    }

    @TestOnServer
    public void testImportKeepsCredentialOrder(KeycloakSession session) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Import recovery codes before OTP, which is the opposite of the order the store would choose on its own
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            CredentialModel otp = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            UserRepresentation rep = new UserRepresentation();
            rep.setCredentials(List.of(toRepresentation(recovery), toRepresentation(otp)));
            RepresentationToModel.createCredentials(rep, currentSession, realm, user, false);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Assert the imported order was kept: password, recovery, otp
            List<String> types = user.credentialManager().getStoredCredentialsStream()
                    .map(CredentialModel::getType).collect(Collectors.toList());
            Assertions.assertEquals(List.of("password", RecoveryAuthnCodesCredentialModel.TYPE, OTPCredentialModel.TYPE), types);
        });
    }

    @TestOnServer
    public void testImportDoesNotMoveExistingCredentials(KeycloakSession session) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // Admin update of an existing user: a new OTP followed by a password reset. The password already exists
            // and is updated in place, so it must keep its position in front of the OTP.
            CredentialModel otp = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialRepresentation password = new CredentialRepresentation();
            password.setType(CredentialRepresentation.PASSWORD);
            password.setValue("new-password");
            UserRepresentation rep = new UserRepresentation();
            rep.setCredentials(List.of(toRepresentation(otp), password));
            RepresentationToModel.createCredentials(rep, currentSession, realm, user, true);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            List<String> types = user.credentialManager().getStoredCredentialsStream()
                    .map(CredentialModel::getType).collect(Collectors.toList());
            Assertions.assertEquals(List.of("password", OTPCredentialModel.TYPE), types);
        });
    }

    @TestOnServer
    public void testImportIntoUserWithRecoveryCodes(KeycloakSession session) {
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            // The user already has recovery codes
            user.credentialManager().createStoredCredential(RecoveryAuthnCodesCredentialModel.createFromValues(
                    List.of("code1", "code2"), System.currentTimeMillis(), "recovery"));

            // Two OTP credentials are imported: they keep their order relative to each other and are placed where
            // the store puts new credentials, before the recovery codes
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            UserRepresentation rep = new UserRepresentation();
            rep.setCredentials(List.of(toRepresentation(otp1), toRepresentation(otp2)));
            RepresentationToModel.createCredentials(rep, currentSession, realm, user, false);
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserModel user = currentSession.users().getUserByUsername(realm, "test-user@localhost");

            List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream().collect(Collectors.toList());
            Assertions.assertEquals(List.of("password", OTPCredentialModel.TYPE, OTPCredentialModel.TYPE, RecoveryAuthnCodesCredentialModel.TYPE),
                    list.stream().map(CredentialModel::getType).collect(Collectors.toList()));
            Assertions.assertEquals(List.of("label1", "label2"),
                    list.stream().filter(c -> OTPCredentialModel.TYPE.equals(c.getType())).map(CredentialModel::getUserLabel).collect(Collectors.toList()));
            assertPrioritiesConsecutive(currentSession, list);
        });
    }

    @TestOnServer
    public void testRealmImportKeepsCredentialOrder(KeycloakSession session) {
        // A realm import creates users in batch mode, where queries do not see rows which were not flushed yet.
        // The credential order must still be computed and restored correctly.
        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            UserRepresentation userRep = new UserRepresentation();
            userRep.setUsername("imported");
            userRep.setEnabled(true);
            userRep.setCredentials(List.of(toRepresentation(recovery), toRepresentation(otp1), toRepresentation(otp2)));
            RealmRepresentation realmRep = new RealmRepresentation();
            realmRep.setRealm("import-test");
            realmRep.setEnabled(true);
            realmRep.setUsers(List.of(userRep));
            new RealmManager(currentSession).importRealm(realmRep);
        });

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("import-test");
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserByUsername(realm, "imported");

                List<CredentialModel> list = user.credentialManager().getStoredCredentialsStream().collect(Collectors.toList());
                Assertions.assertEquals(List.of(RecoveryAuthnCodesCredentialModel.TYPE, OTPCredentialModel.TYPE, OTPCredentialModel.TYPE),
                        list.stream().map(CredentialModel::getType).collect(Collectors.toList()));
                Assertions.assertEquals(List.of("recovery", "label1", "label2"),
                        list.stream().map(CredentialModel::getUserLabel).collect(Collectors.toList()));
                assertPrioritiesConsecutive(currentSession, list);
            });
        } finally {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("import-test");
                if (realm != null) {
                    currentSession.getContext().setRealm(realm);
                    new RealmManager(currentSession).removeRealm(realm);
                }
            });
        }
    }

    private static CredentialRepresentation toRepresentation(CredentialModel model) {
        CredentialRepresentation rep = new CredentialRepresentation();
        rep.setType(model.getType());
        rep.setUserLabel(model.getUserLabel());
        rep.setCredentialData(model.getCredentialData());
        rep.setSecretData(model.getSecretData());
        return rep;
    }

    private void assertPrioritiesConsecutive(KeycloakSession session, List<CredentialModel> creds) {
        EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        for (int i = 0; i < creds.size(); i++) {
            CredentialEntity entity = em.find(CredentialEntity.class, creds.get(i).getId());
            Assertions.assertEquals((i + 1) * JpaUserCredentialStore.PRIORITY_DIFFERENCE, entity.getPriority(), "priority of credential " + creds.get(i).getId());
        }
    }

    private void assertOrder(List<CredentialModel> creds, String... expectedIds) {
        Assertions.assertEquals(expectedIds.length, creds.size());

        if (creds.isEmpty()) return;

        for (int i=0 ; i<expectedIds.length ; i++) {
            Assertions.assertEquals(creds.get(i).getId(), expectedIds[i]);
        }
    }

    public static class CredentialModelRealm implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.name("test");
            realm.users(UserBuilder.create("test-user@localhost").password("password"));
            return realm;
        }
    }

}
