/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.tests.model;

import java.sql.Connection;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientProvider;
import org.keycloak.models.Constants;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.annotations.TestOnServer;
import org.keycloak.tests.suites.DatabaseTest;

import org.hibernate.Session;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
@KeycloakIntegrationTest
@DatabaseTest
public class ConcurrentTransactionsTest {

    private static final int LATCH_TIMEOUT_MS = 30000;

    private static final Logger logger = Logger.getLogger(ConcurrentTransactionsTest.class);

    @InjectRealm(attachTo = "master")
    ManagedRealm realm;

    @TestOnServer
    public void persistClient(KeycloakSession session) {
        final ClientModel[] client = {null};
        AtomicReference<String> clientDBIdAtomic = new AtomicReference<>();
        AtomicReference<Exception> exceptionHolder = new AtomicReference<>();

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), (KeycloakSession sessionSetup) -> {

                RealmModel realm = sessionSetup.realms().createRealm("original");
                RoleModel defaultRole = sessionSetup.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName());
                realm.setDefaultRole(defaultRole);

                client[0] = sessionSetup.clients().addClient(realm, "client");
                client[0].setSecret("old");
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession session1) -> {
                String clientDBId = client[0].getId();
                clientDBIdAtomic.set(clientDBId);

                final KeycloakSessionFactory sessionFactory = session1.getKeycloakSessionFactory();

                final CountDownLatch transactionsCounter = new CountDownLatch(2);
                final CountDownLatch readLatch = new CountDownLatch(1);
                final CountDownLatch updateLatch = new CountDownLatch(1);

                Thread thread1 = new Thread(() -> {
                    KeycloakModelUtils.runJobInTransaction(sessionFactory, session11 -> {
                        try {
                            KeycloakSession currentSession = session11;
                            // Wait until transaction in both threads started
                            transactionsCounter.countDown();
                            logger.info("transaction1 started");
                            if (!transactionsCounter.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                                throw new IllegalStateException("Timeout when waiting for transactionsCounter latch in thread1");
                            }

                            // Read client
                            RealmModel realm1 = currentSession.realms().getRealmByName("original");
                            ClientModel client1 = currentSession.clients().getClientByClientId(realm1, "client");
                            logger.info("transaction1: Read client finished");
                            readLatch.countDown();

                            // Wait until thread2 updates client and commits
                            if (!updateLatch.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                                throw new IllegalStateException("Timeout when waiting for updateLatch");
                            }

                            // the behavior upon reading client information would depend on the store:
                            // * it might return the new values if this really touches the store and it using read committed and not repeatable read
                            // * it might return the old values if the information is cached within the current session (either explicitly, or implicitly using the JPA persistence context), or using repeatable read
                            // * it might throw an exception if a concurrent modification exception occurred when reading additional data from the store and read committed is used

                            // logger.info("transaction1: Going to read client again");
                            // client1 = currentSession.clients().getClientByClientId(realm1, "client");
                            // logger.info("transaction1: secret: " + client1.getSecret());

                        } catch (Exception e) {
                            exceptionHolder.set(e);
                            throw new RuntimeException(e);
                        }
                    });
                });

                Thread thread2 = new Thread(() -> {
                    KeycloakModelUtils.runJobInTransaction(sessionFactory, session22 -> {
                        try {
                            KeycloakSession currentSession = session22;
                            // Wait until transaction in both threads started
                            transactionsCounter.countDown();
                            logger.info("transaction2 started");
                            if (!transactionsCounter.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                                throw new IllegalStateException("Timeout when waiting for transactionsCounter latch in thread2");
                            }

                            // Wait until reader thread reads the client
                            if (!readLatch.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                                throw new IllegalStateException("Timeout when waiting for readLatch");
                            }

                            logger.info("transaction2: Going to update client secret");

                            RealmModel realm12 = currentSession.realms().getRealmByName("original");
                            ClientModel client12 = currentSession.clients().getClientByClientId(realm12, "client");
                            client12.setSecret("new");
                        } catch (Exception e) {
                            exceptionHolder.set(e);
                            throw new RuntimeException(e);
                        }
                    });
                    logger.info("transaction2: commited");
                    updateLatch.countDown();
                });

                thread1.start();
                thread2.start();

                try {
                    thread1.join();
                    thread2.join();
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }

                if (exceptionHolder.get() != null) {
                    Assertions.fail("Some thread thrown an exception. See the log for the details");
                }

                logger.info("after thread join");
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession session2) -> {
                RealmModel realm = session2.realms().getRealmByName("original");
                String clientDBId = clientDBIdAtomic.get();

                ClientModel clientFromCache = session2.clients().getClientById(realm, clientDBId);
                ClientModel clientFromDB = session2.getProvider(ClientProvider.class).getClientById(realm, clientDBId);

                logger.info("SECRET FROM DB : " + clientFromDB.getSecret());
                logger.info("SECRET FROM CACHE : " + clientFromCache.getSecret());

                Assertions.assertEquals("new", clientFromDB.getSecret());
                Assertions.assertEquals("new", clientFromCache.getSecret());

                session2.sessions().removeUserSessions(realm);

            });
        } finally {
            tearDownRealm(session, "original");
        }
    }

    @TestOnServer
    public void addFederatedIdentitySerializesConcurrentLinks(KeycloakSession session) throws Exception {
        String realmName = "federated-identity-lock";
        String firstProvider = "first-provider";
        String secondProvider = "second-provider";
        AtomicReference<String> userId = new AtomicReference<>();
        KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();

        try {
            KeycloakModelUtils.runJobInTransaction(sessionFactory, session.getContext(), setupSession -> {
                RealmModel realm = setupSession.realms().createRealm(realmName);
                setupSession.getContext().setRealm(realm);
                realm.setDefaultRole(setupSession.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName()));
                realm.setOrganizationsEnabled(true);

                OrganizationProvider organizations = setupSession.getProvider(OrganizationProvider.class);
                OrganizationModel organization = organizations.create("test-org", "test-org");
                UserModel member = setupSession.users().addUser(realm, "member");
                Assertions.assertTrue(organizations.addManagedMember(organization, member));
                userId.set(member.getId());

                for (String alias : List.of(firstProvider, secondProvider)) {
                    IdentityProviderModel idp = new IdentityProviderModel();
                    idp.setAlias(alias);
                    idp.setProviderId(OIDCIdentityProviderFactory.PROVIDER_ID);
                    idp.setEnabled(true);
                    Assertions.assertTrue(organizations.addIdentityProvider(organization, setupSession.identityProviders().create(idp)));
                }
            });

            CountDownLatch firstLinkAdded = new CountDownLatch(1);
            CountDownLatch allowFirstCommit = new CountDownLatch(1);
            CountDownLatch secondAddAttempted = new CountDownLatch(1);
            CountDownLatch secondAttemptFinished = new CountDownLatch(1);
            AtomicReference<Throwable> exceptionHolder = new AtomicReference<>();

            Thread first = new Thread(() -> {
                try {
                    KeycloakModelUtils.runJobInTransaction(sessionFactory, currentSession -> {
                        RealmModel realm = currentSession.realms().getRealmByName(realmName);
                        currentSession.getContext().setRealm(realm);
                        UserModel user = currentSession.users().getUserById(realm, userId.get());
                        currentSession.users().addFederatedIdentity(realm, user,
                                new FederatedIdentityModel(firstProvider, "first-subject", "first-user"));
                        firstLinkAdded.countDown();
                        await(allowFirstCommit);
                    });
                } catch (Throwable t) {
                    exceptionHolder.compareAndSet(null, t);
                } finally {
                    firstLinkAdded.countDown();
                }
            });

            Thread second = new Thread(() -> {
                try {
                    await(firstLinkAdded);
                    Assertions.assertThrows(ModelValidationException.class,
                            () -> KeycloakModelUtils.runJobInTransaction(sessionFactory, currentSession -> {
                                RealmModel realm = currentSession.realms().getRealmByName(realmName);
                                currentSession.getContext().setRealm(realm);
                                UserModel user = currentSession.users().getUserById(realm, userId.get());
                                secondAddAttempted.countDown();
                                currentSession.users().addFederatedIdentity(realm, user,
                                        new FederatedIdentityModel(secondProvider, "second-subject", "second-user"));
                            }), "The second link must be rejected for the managed member");
                } catch (Throwable t) {
                    exceptionHolder.compareAndSet(null, t);
                } finally {
                    secondAttemptFinished.countDown();
                }
            });

            first.start();
            second.start();
            try {
                Assertions.assertTrue(firstLinkAdded.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS));
                Assertions.assertTrue(secondAddAttempted.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS));
                Assertions.assertFalse(secondAttemptFinished.await(200, TimeUnit.MILLISECONDS),
                        "The second link validation must wait for the first transaction's user lock");
            } finally {
                allowFirstCommit.countDown();
                first.join(LATCH_TIMEOUT_MS);
                second.join(LATCH_TIMEOUT_MS);
            }

            Assertions.assertFalse(first.isAlive(), "First transaction did not complete");
            Assertions.assertFalse(second.isAlive(), "Second transaction did not complete");
            Assertions.assertNull(exceptionHolder.get(), "Concurrent link transaction failed");

            KeycloakModelUtils.runJobInTransaction(sessionFactory, currentSession -> {
                RealmModel realm = currentSession.realms().getRealmByName(realmName);
                currentSession.getContext().setRealm(realm);
                UserModel user = currentSession.users().getUserById(realm, userId.get());
                try (var identities = currentSession.users().getFederatedIdentitiesStream(realm, user)) {
                    Assertions.assertEquals(List.of(firstProvider), identities.map(FederatedIdentityModel::getIdentityProvider).toList());
                }
            });
        } finally {
            tearDownRealm(session, realmName);
        }
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("Timed out waiting for concurrent transaction");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    // KEYCLOAK-3296 , KEYCLOAK-3494
    @TestOnServer
    public void removeUserAttribute(KeycloakSession session) throws Exception {
        assumeConcurrentAttributeUpdatesSupported(session);

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionSet) -> {

                RealmModel realm = sessionSet.realms().createRealm("original");
                sessionSet.getContext().setRealm(realm);
                realm.setDefaultRole(sessionSet.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName()));

                UserModel john = sessionSet.users().addUser(realm, "john");
                john.setSingleAttribute("foo", "val1");

                UserModel john2 = sessionSet.users().addUser(realm, "john2");
                john2.setAttribute("foo", Arrays.asList("val1", "val2"));
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession session2) -> {

                final KeycloakSessionFactory sessionFactory = session2.getKeycloakSessionFactory();

                AtomicReference<Exception> reference = new AtomicReference<>();

                final CountDownLatch readAttrLatch = new CountDownLatch(2);

                Runnable runnable = () -> {
                    try {
                        KeycloakModelUtils.runJobInTransaction(sessionFactory, session1 -> {
                            try {
                                // Read user attribute
                                RealmModel realm = session1.realms().getRealmByName("original");
                                session1.getContext().setRealm(realm);
                                UserModel john = session1.users().getUserByUsername(realm, "john");
                                String attrVal = john.getFirstAttribute("foo");

                                UserModel john2 = session1.users().getUserByUsername(realm, "john2");
                                String attrVal2 = john2.getFirstAttribute("foo");

                                // Wait until it's read in both threads
                                readAttrLatch.countDown();
                                readAttrLatch.await();

                                // KEYCLOAK-3296 : Remove user attribute in both threads
                                john.removeAttribute("foo");

                                // KEYCLOAK-3494 : Set single attribute in both threads
                                john2.setSingleAttribute("foo", "bar");
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
                    } catch (Exception e) {
                        reference.set(e);
                        throw new RuntimeException(e);
                    } finally {
                        readAttrLatch.countDown();
                    }
                };

                Thread thread1 = new Thread(runnable);
                Thread thread2 = new Thread(runnable);

                thread1.start();
                thread2.start();

                try {
                    thread1.join();
                    thread2.join();
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }

                logger.info("removeUserAttribute: after thread join");
                if (reference.get() != null) {
                    Assertions.fail("Exception happened in some of threads. Details: " + reference.get().getMessage());
                }
            });
        } finally {
            tearDownRealm(session, "original");
        }
    }


    @TestOnServer
    public void setRoleSingleAttribute(KeycloakSession session) throws Exception {
        assumeConcurrentAttributeUpdatesSupported(session);

        try {
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionSet) -> {

                RealmModel realm = sessionSet.realms().createRealm("original");
                sessionSet.getContext().setRealm(realm);
                realm.setDefaultRole(sessionSet.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName()));
                RoleModel roleModel = realm.getDefaultRole();
                roleModel.setSingleAttribute("foo", String.valueOf(System.currentTimeMillis()));

            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession session2) -> {

                final KeycloakSessionFactory sessionFactory = session2.getKeycloakSessionFactory();

                AtomicReference<Exception> reference = new AtomicReference<>();

                final CountDownLatch readAttrLatch = new CountDownLatch(2);

                Runnable runnable = () -> {
                    try {
                        KeycloakModelUtils.runJobInTransaction(sessionFactory, session1 -> {
                            try {
                                // Read user attribute
                                RealmModel realm = session1.realms().getRealmByName("original");
                                session1.getContext().setRealm(realm);
                                RoleModel roleModel = realm.getDefaultRole();
                                roleModel.getFirstAttribute("foo");
                                // Wait until it's read in both threads
                                readAttrLatch.countDown();
                                readAttrLatch.await();
                                roleModel.setSingleAttribute("foo", String.valueOf(System.currentTimeMillis()));
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
                    } catch (Exception e) {
                        reference.set(e);
                        throw new RuntimeException(e);
                    } finally {
                        readAttrLatch.countDown();
                    }
                };

                Thread thread1 = new Thread(runnable);
                Thread thread2 = new Thread(runnable);

                thread1.start();
                thread2.start();

                try {
                    thread1.join();
                    thread2.join();
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }

                logger.info("removeUserAttribute: after thread join");
                if (reference.get() != null) {
                    Assertions.fail("Exception happened in some of threads. Details: " + reference.get().getMessage());
                }
            });

            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), (KeycloakSession sessionSet) -> {

                RealmModel realm = sessionSet.realms().getRealmByName("original");
                sessionSet.getContext().setRealm(realm);
                RoleModel roleModel = realm.getDefaultRole();
                int size = roleModel.getAttributes().get("foo").size();
                Assertions.assertEquals(1, size);

            });

        } finally {
            tearDownRealm(session, "original");
        }
    }

    private void assumeConcurrentAttributeUpdatesSupported(KeycloakSession session) {
        boolean mariaDbRepeatableRead = session.getProvider(JpaConnectionProvider.class).getEntityManager()
                .unwrap(Session.class).doReturningWork(connection ->
                        "MariaDB".equals(connection.getMetaData().getDatabaseProductName())
                                && connection.getTransactionIsolation() == Connection.TRANSACTION_REPEATABLE_READ);
        Assumptions.assumeFalse(mariaDbRepeatableRead,
                "MariaDB snapshot isolation rejects concurrent attribute updates under REPEATABLE READ; "
                        + "switch to READ COMMITTED: https://github.com/keycloak/keycloak/issues/54133");
    }

    private void tearDownRealm(KeycloakSession session, String realmName) {
        RealmModel realm = session.realms().getRealmByName(realmName);
        if (realm != null) {
            RealmModel previousRealm = session.getContext().getRealm();
            try {
                session.getContext().setRealm(realm);
                session.realms().removeRealm(realm.getId());
            } finally {
                session.getContext().setRealm(previousRealm);
            }
        }
    }

}
