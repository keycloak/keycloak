package org.keycloak.tests.model;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.credential.CredentialModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.models.credential.RecoveryAuthnCodesCredentialModel;
import org.keycloak.models.jpa.JpaUserCredentialStore;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.managers.RealmManager;
import org.keycloak.storage.UserStorageUtil;
import org.keycloak.storage.federated.UserFederatedStorageProvider;
import org.keycloak.storage.jpa.entity.FederatedUserCredentialEntity;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;

import org.junit.jupiter.api.Assertions;

/**
 * Tests the order of credentials of federated users, which are kept in the federated storage. The federated storage
 * is addressed by user id, so no user storage provider is needed for these tests.
 */
@KeycloakIntegrationTest
public class FederatedCredentialModelTest {

    private static final String USER_ID = "f:dummy-provider:thor";

    @InjectRealm(config = CredentialModelTest.CredentialModelRealm.class, lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @TestOnServer
    public void testRecoveryCodesKeptLast(KeycloakSession session) {
        AtomicReference<String> passwordId = new AtomicReference<>();
        AtomicReference<String> otp1Id = new AtomicReference<>();
        AtomicReference<String> otp2Id = new AtomicReference<>();
        AtomicReference<String> recoveryId = new AtomicReference<>();

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserFederatedStorageProvider storage = UserStorageUtil.userFederatedStorage(currentSession);
            Assertions.assertEquals(0, storage.getStoredCredentialsStream(realm, USER_ID).count());

            CredentialModel password = PasswordCredentialModel.createFromValues("my-algorithm", "theSalt".getBytes(), 22, "ABC");
            passwordId.set(storage.createCredential(realm, USER_ID, password).getId());

            // Recovery codes are set up as first second factor
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            recoveryId.set(storage.createCredential(realm, USER_ID, recovery).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserFederatedStorageProvider storage = UserStorageUtil.userFederatedStorage(currentSession);

            // Assert priorities: password, recovery
            assertOrder(storage.getStoredCredentialsStream(realm, USER_ID).collect(Collectors.toList()), passwordId.get(), recoveryId.get());

            // OTP set up after recovery codes must be inserted before them
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            otp1Id.set(storage.createCredential(realm, USER_ID, otp1).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserFederatedStorageProvider storage = UserStorageUtil.userFederatedStorage(currentSession);

            // Assert priorities: password, otp1, recovery
            assertOrder(storage.getStoredCredentialsStream(realm, USER_ID).collect(Collectors.toList()), passwordId.get(), otp1Id.get(), recoveryId.get());

            // Even if recovery codes were explicitly moved to the top, new credentials go before them
            Assertions.assertTrue(storage.moveCredentialTo(realm, USER_ID, recoveryId.get(), null));
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            otp2Id.set(storage.createCredential(realm, USER_ID, otp2).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserFederatedStorageProvider storage = UserStorageUtil.userFederatedStorage(currentSession);

            // Assert priorities: otp2, recovery, password, otp1
            List<CredentialModel> list = storage.getStoredCredentialsStream(realm, USER_ID).collect(Collectors.toList());
            assertOrder(list, otp2Id.get(), recoveryId.get(), passwordId.get(), otp1Id.get());
            assertPrioritiesConsecutive(currentSession, list);

            // Regenerated recovery codes end up last again
            Assertions.assertTrue(storage.removeStoredCredential(realm, USER_ID, recoveryId.get()));
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code3", "code4"),
                    System.currentTimeMillis(), "recovery");
            recoveryId.set(storage.createCredential(realm, USER_ID, recovery).getId());
        });

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);
            UserFederatedStorageProvider storage = UserStorageUtil.userFederatedStorage(currentSession);

            // Assert priorities: otp2, password, otp1, recovery
            List<CredentialModel> list = storage.getStoredCredentialsStream(realm, USER_ID).collect(Collectors.toList());
            assertOrder(list, otp2Id.get(), passwordId.get(), otp1Id.get(), recoveryId.get());
            assertPrioritiesConsecutive(currentSession, list);
        });
    }

    @TestOnServer
    public void testRealmImportKeepsCredentialOrder(KeycloakSession session) {
        // Federated users are imported in batch mode as well, see CredentialModelTest.testRealmImportKeepsCredentialOrder
        String importedUserId = "f:dummy-provider:imported";

        KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
            RealmModel realm = currentSession.realms().getRealmByName("test");
            currentSession.getContext().setRealm(realm);

            // Import recovery codes before OTP, which is the opposite of the order the store would choose on its own
            CredentialModel recovery = RecoveryAuthnCodesCredentialModel.createFromValues(List.of("code1", "code2"),
                    System.currentTimeMillis(), "recovery");
            CredentialModel otp1 = OTPCredentialModel.createFromPolicy(realm, "secret1", "label1");
            CredentialModel otp2 = OTPCredentialModel.createFromPolicy(realm, "secret2", "label2");
            UserRepresentation userRep = new UserRepresentation();
            userRep.setId(importedUserId);
            userRep.setCredentials(List.of(ModelToRepresentation.toRepresentation(recovery),
                    ModelToRepresentation.toRepresentation(otp1), ModelToRepresentation.toRepresentation(otp2)));
            RealmRepresentation realmRep = new RealmRepresentation();
            realmRep.setRealm("fed-import-test");
            realmRep.setEnabled(true);
            realmRep.setFederatedUsers(List.of(userRep));
            new RealmManager(currentSession).importRealm(realmRep);
        });

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("fed-import-test");
                currentSession.getContext().setRealm(realm);

                // Assert the imported order was kept: recovery, otp1, otp2
                List<CredentialModel> list = UserStorageUtil.userFederatedStorage(currentSession)
                        .getStoredCredentialsStream(realm, importedUserId).collect(Collectors.toList());
                Assertions.assertEquals(List.of("recovery", "label1", "label2"),
                        list.stream().map(CredentialModel::getUserLabel).collect(Collectors.toList()));
                assertPrioritiesConsecutive(currentSession, list);
            });
        } finally {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession currentSession) -> {
                RealmModel realm = currentSession.realms().getRealmByName("fed-import-test");
                if (realm != null) {
                    currentSession.getContext().setRealm(realm);
                    new RealmManager(currentSession).removeRealm(realm);
                }
            });
        }
    }

    private static void assertOrder(List<CredentialModel> creds, String... expectedIds) {
        Assertions.assertEquals(List.of(expectedIds), creds.stream().map(CredentialModel::getId).collect(Collectors.toList()));
    }

    private static void assertPrioritiesConsecutive(KeycloakSession session, List<CredentialModel> creds) {
        EntityManager em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
        for (int i = 0; i < creds.size(); i++) {
            FederatedUserCredentialEntity entity = em.find(FederatedUserCredentialEntity.class, creds.get(i).getId());
            Assertions.assertEquals((i + 1) * JpaUserCredentialStore.PRIORITY_DIFFERENCE, entity.getPriority(), "priority of credential " + creds.get(i).getId());
        }
    }
}
