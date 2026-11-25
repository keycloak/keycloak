/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.testsuite.model.singleUseObject;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.requiredactions.util.EmailCooldownManager;
import org.keycloak.common.ClientConnection;
import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.events.EventBuilder;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.infinispan.util.InfinispanUtils;
import org.keycloak.models.Constants;
import org.keycloak.models.DefaultActionTokenKey;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RequiredActionConfigModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.UserModel;
import org.keycloak.models.sessions.infinispan.InfinispanSingleUseObjectProviderFactory;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.revoketokens.jpa.RevokedTokenExpirationAction;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.testsuite.model.KeycloakModelTest;
import org.keycloak.testsuite.model.RequireProvider;

import org.hamcrest.Matchers;
import org.infinispan.client.hotrod.RemoteCache;
import org.junit.Assert;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertThrows;

@RequireProvider(SingleUseObjectProvider.class)
public class SingleUseObjectModelTest extends KeycloakModelTest {

    private String realmId;

    private String userId;

    @Override
    public void createEnvironment(KeycloakSession s) {
        RealmModel realm = createRealm(s, "realm");
        s.getContext().setRealm(realm);
        realm.setDefaultRole(s.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName()));
        realmId = realm.getId();
        UserModel user = s.users().addUser(realm, "user");
        userId = user.getId();
    }

    @Override
    public void cleanEnvironment(KeycloakSession s) {
        RealmModel realm = s.realms().getRealm(realmId);
        s.getContext().setRealm(realm);
        s.realms().removeRealm(realmId);
    }

    @Test
    public void testActionTokens() {
        DefaultActionTokenKey key = withRealm(realmId, (session, realm) -> {
            SingleUseObjectProvider singleUseObjectProvider = session.singleUseObjects();
            int time = Time.currentTime();
            DefaultActionTokenKey actionTokenKey = new DefaultActionTokenKey(userId, UUID.randomUUID().toString(), time + 60, null);
            Map<String, String> notes = new HashMap<>();
            notes.put("foo", "bar");
            singleUseObjectProvider.put(actionTokenKey.serializeKey(), actionTokenKey.getExp() - time, notes);
            return actionTokenKey;
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseObjectProvider = session.singleUseObjects();
            Map<String, String> notes = singleUseObjectProvider.get(key.serializeKey());
            Assert.assertNotNull(notes);
            Assert.assertEquals("bar", notes.get("foo"));

            notes = singleUseObjectProvider.remove(key.serializeKey());
            Assert.assertNotNull(notes);
            Assert.assertEquals("bar", notes.get("foo"));
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseObjectProvider = session.singleUseObjects();
            Map<String, String> notes = singleUseObjectProvider.get(key.serializeKey());
            Assert.assertNull(notes);

            notes = new HashMap<>();
            notes.put("foo", "bar");
            singleUseObjectProvider.put(key.serializeKey(), key.getExp() - Time.currentTime(), notes);
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseObjectProvider = session.singleUseObjects();
            Map<String, String> notes = singleUseObjectProvider.get(key.serializeKey());
            Assert.assertNotNull(notes);
            Assert.assertEquals("bar", notes.get("foo"));
        });

        setTimeOffset(70);

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseObjectProvider = session.singleUseObjects();
            Map<String, String> notes = singleUseObjectProvider.get(key.serializeKey());
            notes = singleUseObjectProvider.get(key.serializeKey());
            Assert.assertNull(notes);
        });
    }

    @Test
    public void testSingleUseStore() {
        String key = UUID.randomUUID().toString();
        Map<String, String> notes = new HashMap<>();
        notes.put("foo", "bar");

        Map<String, String> notes2 = new HashMap<>();
        notes2.put("baf", "meow");

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Assert.assertFalse(singleUseStore.replace(key, notes2));

            singleUseStore.put(key,  60, notes);
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Map<String, String> actualNotes = singleUseStore.get(key);
            Assert.assertEquals(notes, actualNotes);

            Assert.assertTrue(singleUseStore.replace(key, notes2));
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Map<String, String> actualNotes = singleUseStore.get(key);
            Assert.assertEquals(notes2, actualNotes);

            Assert.assertFalse(singleUseStore.putIfAbsent(key, 60));

            Assert.assertEquals(notes2, singleUseStore.remove(key));
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Assert.assertTrue(singleUseStore.putIfAbsent(key, 60));
        });

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Map<String, String> actualNotes = singleUseStore.get(key);
            assertThat(actualNotes, Matchers.anEmptyMap());
        });

        setTimeOffset(70);

        inComittedTransaction(session -> {
            SingleUseObjectProvider singleUseStore = session.singleUseObjects();
            Assert.assertNull(singleUseStore.get(key));
        });
    }

    @Test
    public void testRevokedTokenIsPresentAfterRestartAndEventuallyExpires() {
        String revokedKey = UUID.randomUUID().toString();

        inComittedTransaction(session -> {
            session.revokedTokens().put(revokedKey,  60);
        });

        // Run again to ensure revocation can happen multiple times
        inComittedTransaction(session -> {
            session.revokedTokens().put(revokedKey,  60);
        });

        // simulate restart
        removeRevokedTokenFromRemoteCache(revokedKey);
        reinitializeKeycloakSessionFactory();

        inComittedTransaction(session -> {
            assertThat(session.revokedTokens().contains(revokedKey), Matchers.is(true));
        });

        setTimeOffset(120);

        // simulate restart
        removeRevokedTokenFromRemoteCache(revokedKey);
        reinitializeKeycloakSessionFactory();

        inComittedTransaction(session -> {
            // not loaded as it is too old
            assertThat(session.revokedTokens().contains(revokedKey), Matchers.is(false));

            // remove it from the database
            RevokedTokenExpirationAction.INSTANCE.removeExpired(session, null, Time.currentTime(), 128, value -> {});
        });

        setTimeOffset(0);

        inComittedTransaction(session -> {
            // not loaded as it has been removed from the database
            assertThat(session.revokedTokens().contains(revokedKey), Matchers.is(false));
        });

    }

    @Test
    public void testNullKey() {
        inComittedTransaction(session -> {
            var singleUseStore = session.singleUseObjects();
            assertThrows(NullPointerException.class, () -> singleUseStore.put(null, 60, Map.of()));
            assertThrows(NullPointerException.class, () -> singleUseStore.get(null));
            assertThrows(NullPointerException.class, () -> singleUseStore.remove(null));
            assertThrows(NullPointerException.class, () -> singleUseStore.replace(null, Map.of()));
            assertThrows(NullPointerException.class, () -> singleUseStore.putIfAbsent(null, 60));
            assertThrows(NullPointerException.class, () -> singleUseStore.contains(null));
        });
    }

    @Test
    public void testNonPositiveLifespan() {
        inComittedTransaction(session -> {
            var singleUseStore = session.singleUseObjects();
            var key = UUID.randomUUID().toString();
            assertThrows(IllegalArgumentException.class, () -> singleUseStore.put(key, 0, Map.of()));
            assertThrows(IllegalArgumentException.class, () -> singleUseStore.put(key, -1, Map.of()));
            assertThrows(IllegalArgumentException.class, () -> singleUseStore.putIfAbsent(key, 0));
            assertThrows(IllegalArgumentException.class, () -> singleUseStore.putIfAbsent(key, -1));
        });
    }

    @Test
    public void testConcurrentCooldownAdmitsSingleSend() {
        // Issue 55405: of several concurrent verify-email requests for the same user, only one may be admitted
        // to send within the cooldown window. This drives EmailCooldownManager.addCooldownEntryIfAbsent, the
        // method VerifyEmail relies on, rather than the putIfAbsent primitive directly, so a regression in the
        // manager (a non-atomic check-then-write, or a write deferred to transaction commit) is caught: either
        // would let more than one caller through here.
        KeycloakSessionFactory factory = getFactory();
        String keyPrefix = "test-verify-email-cooldown-" + UUID.randomUUID() + "-";

        long admitted = IntStream.range(0, 20).parallel()
                .filter(i -> KeycloakModelUtils.runJobInTransactionWithResult(factory,
                        session -> EmailCooldownManager.addCooldownEntryIfAbsent(cooldownContext(session), keyPrefix)))
                .count();
        Assert.assertEquals(1, admitted);

        // While the window is still open, a further request is rejected and the remaining cooldown is reported.
        KeycloakModelUtils.runJobInTransaction(factory, session -> {
            RequiredActionContext context = cooldownContext(session);
            Assert.assertFalse(EmailCooldownManager.addCooldownEntryIfAbsent(context, keyPrefix));
            Assert.assertNotNull(EmailCooldownManager.retrieveCooldownEntry(context, keyPrefix));
        });

        // Once the cooldown lifespan has elapsed, the entry is gone and a new request is admitted again.
        setTimeOffset(EmailCooldownManager.EMAIL_RESEND_COOLDOWN_DEFAULT_SECONDS + 10);
        try {
            KeycloakModelUtils.runJobInTransaction(factory, session -> {
                RequiredActionContext context = cooldownContext(session);
                Assert.assertNull(EmailCooldownManager.retrieveCooldownEntry(context, keyPrefix));
                Assert.assertTrue(EmailCooldownManager.addCooldownEntryIfAbsent(context, keyPrefix));
            });
        } finally {
            setTimeOffset(0);
        }
    }

    private RequiredActionContext cooldownContext(KeycloakSession session) {
        RealmModel realm = session.realms().getRealm(realmId);
        session.getContext().setRealm(realm);
        UserModel user = session.users().getUserById(realm, userId);
        return new CooldownRequiredActionContext(session, realm, user);
    }

    /**
     * Minimal {@link RequiredActionContext} that exposes only what {@link EmailCooldownManager} reads: the
     * session (for the single-use store), the realm and action (for the configured cooldown) and the user
     * (for the cache key). Everything else is unused by the cooldown methods and therefore unsupported.
     */
    private static final class CooldownRequiredActionContext implements RequiredActionContext {

        private final KeycloakSession session;
        private final RealmModel realm;
        private final UserModel user;

        private CooldownRequiredActionContext(KeycloakSession session, RealmModel realm, UserModel user) {
            this.session = session;
            this.realm = realm;
            this.user = user;
        }

        @Override
        public KeycloakSession getSession() {
            return session;
        }

        @Override
        public RealmModel getRealm() {
            return realm;
        }

        @Override
        public UserModel getUser() {
            return user;
        }

        @Override
        public String getAction() {
            return UserModel.RequiredAction.VERIFY_EMAIL.name();
        }

        @Override
        public URI getActionUrl(String code) {
            throw new UnsupportedOperationException();
        }

        @Override
        public URI getActionUrl() {
            throw new UnsupportedOperationException();
        }

        @Override
        public LoginFormsProvider form() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Response getChallenge() {
            throw new UnsupportedOperationException();
        }

        @Override
        public EventBuilder getEvent() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthenticationSessionModel getAuthenticationSession() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ClientConnection getConnection() {
            throw new UnsupportedOperationException();
        }

        @Override
        public UriInfo getUriInfo() {
            throw new UnsupportedOperationException();
        }

        @Override
        public HttpRequest getHttpRequest() {
            throw new UnsupportedOperationException();
        }

        @Override
        public RequiredActionConfigModel getConfig() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String generateCode() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Status getStatus() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getErrorMessage() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void challenge(Response response) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void failure(String errorMessage) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void success() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void cancel() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void ignore() {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    public void testCluster() throws InterruptedException {
        AtomicInteger index = new AtomicInteger();
        CountDownLatch afterFirstNodeLatch = new CountDownLatch(1);
        CountDownLatch afterDeleteLatch = new CountDownLatch(1);
        CountDownLatch clusterJoined = new CountDownLatch(4);
        CountDownLatch replicationDone = new CountDownLatch(4);

        String key = UUID.randomUUID().toString();
        AtomicReference<String> actionTokenKey = new AtomicReference<>();
        Map<String, String> notes = new HashMap<>();
        notes.put("foo", "bar");

        inIndependentFactories(4, 60, () -> {
            log.debug("Joining the cluster");
            clusterJoined.countDown();
            awaitLatch(clusterJoined);
            log.debug("Cluster joined");

            if (index.incrementAndGet() == 1) {
                actionTokenKey.set(withRealm(realmId, (session, realm) -> {
                    SingleUseObjectProvider singleUseStore = session.singleUseObjects();
                    singleUseStore.put(key, 60, notes);

                    int time = Time.currentTime();
                    DefaultActionTokenKey atk = new DefaultActionTokenKey(userId, UUID.randomUUID().toString(), time + 60, null);
                    singleUseStore.put(atk.serializeKey(), atk.getExp() - time, notes);

                    return atk.serializeKey();
                }));

                afterFirstNodeLatch.countDown();
            }
            awaitLatch(afterFirstNodeLatch);

            // check if single-use object/action token is available on all nodes
            inComittedTransaction(session -> {
                SingleUseObjectProvider singleUseStore = session.singleUseObjects();
                eventually(() -> "key not found: " + key, () -> singleUseStore.get(key) != null);
                eventually(() -> "key not found: " + actionTokenKey.get(), () -> singleUseStore.get(actionTokenKey.get()) != null);
                replicationDone.countDown();
            });

            awaitLatch(replicationDone);

            // remove objects on one node
            if (index.incrementAndGet() == 5) {
                inComittedTransaction(session -> {
                    SingleUseObjectProvider singleUseStore = session.singleUseObjects();
                    singleUseStore.remove(key);
                    singleUseStore.remove(actionTokenKey.get());
                });

                afterDeleteLatch.countDown();
            }

            awaitLatch(afterDeleteLatch);

            // check if single-use object/action token is removed
            inComittedTransaction(session -> {
                SingleUseObjectProvider singleUseStore = session.singleUseObjects();

                eventually(() -> "key found: " + key, () -> singleUseStore.get(key) == null);
                eventually(() -> "key found: " + actionTokenKey.get(), () -> singleUseStore.get(actionTokenKey.get()) == null);
            });
        });
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private void removeRevokedTokenFromRemoteCache(String revokedKey) {
        if (!InfinispanUtils.isRemoteInfinispan()) {
            return;
        }
        inComittedTransaction(session -> {
            RemoteCache<String, SingleUseObjectValueEntity> cache = session.getProvider(InfinispanConnectionProvider.class).getRemoteCache(InfinispanConnectionProvider.ACTION_TOKEN_CACHE);
            // remove loaded key to enable preloading from database
            cache.remove(InfinispanSingleUseObjectProviderFactory.LOADED);
            // remote the token
            cache.remove(revokedKey);
        });
    }
}
