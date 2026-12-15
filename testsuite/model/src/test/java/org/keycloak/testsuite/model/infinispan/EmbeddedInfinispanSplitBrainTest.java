package org.keycloak.testsuite.model.infinispan;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.keycloak.common.Profile;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.cache.CacheRealmProvider;
import org.keycloak.models.sessions.infinispan.InfinispanSingleUseObjectProviderFactory;
import org.keycloak.models.sessions.infinispan.entities.SingleUseObjectValueEntity;
import org.keycloak.testsuite.model.KeycloakModelTest;
import org.keycloak.testsuite.model.RequireProvider;

import org.infinispan.manager.EmbeddedCacheManager;
import org.junit.Assume;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TestRule;

import static org.awaitility.Awaitility.await;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

/**
  Tests to ensure that Keycloak correctly handles various split-brain scenarios when an Embedded Infinispan instance
  is used for clustering.
 */
@RequireProvider(CacheRealmProvider.class)
@RequireProvider(InfinispanConnectionProvider.class)
public class EmbeddedInfinispanSplitBrainTest extends KeycloakModelTest {

   private String realmId;

   @ClassRule
   public static final TestRule SKIPPED_PROFILES = (base, description) -> {
      // We skip split-brain tests for the REMOTE_CACHE and MULTI_SITE features as neither of these architectures
      // utilise embedded distributed/replicated caches
      Assume.assumeFalse(Profile.isFeatureEnabled(Profile.Feature.CLUSTERLESS));
      Assume.assumeFalse(Profile.isFeatureEnabled(Profile.Feature.MULTI_SITE));
      return base;
   };

   @Override
   public void createEnvironment(KeycloakSession s) {
      RealmModel realm = createRealm(s, "test");
      s.getContext().setRealm(realm);
      realm.setDefaultRole(s.roles().addRealmRole(realm, Constants.DEFAULT_ROLES_ROLE_PREFIX + "-" + realm.getName()));
      this.realmId = realm.getId();
      s.users().addUser(realm, "user1").setEmail("user1@localhost");
   }

   /**
    * A Test to ensure that when Infinispan recovers from a split-brain event, all Keycloak local caches are cleared
    * and subsequent user requests read from the DB.
    * <p>
    * <a href="https://github.com/keycloak/keycloak/issues/25837" />
    */
   @Test
   public void testLocalCacheClearedOnMergeEvent() throws InterruptedException {
      var numFactories = 2;
      var partitionManager = new PartitionManager(numFactories);
      var factoryIndex = new AtomicInteger(0);
      var barrier = new CyclicBarrier(numFactories);
      closeKeycloakSessionFactory();
      inIndependentFactories(numFactories, 60, () -> {
         var customDisplayName = "custom-value";
         var index = factoryIndex.getAndIncrement();

         // Init PartitionManager
         withRealmConsumer(realmId, (session, realm) -> {
            var cm = session.getProvider(InfinispanConnectionProvider.class)
                  .getCache(InfinispanConnectionProvider.USER_CACHE_NAME)
                  .getCacheManager();
            partitionManager.addManager(index, cm);
         });
         awaitBarrier(barrier);

         // Split the cluster and update the realm on the 1st partition
         if (index == 0) {
            partitionManager.splitCluster(new int[]{0}, new int[]{1});
            withRealmConsumer(realmId, (session, realm) -> realm.setDisplayNameHtml(customDisplayName));
         }
         awaitBarrier(barrier);

         // Assert that the display name has not been updated on the 2nd partition
         if (index == 1) {
            withRealmConsumer(realmId, (session, realm) -> assertNotEquals(customDisplayName, realm.getDisplayNameHtml()));
         }
         awaitBarrier(barrier);

         // Heal the cluster by merging the two partitions
         if (index == 0) {
            partitionManager.merge(0, 1);
         }
         awaitBarrier(barrier);

         // Ensure that both nodes see the updated realm entity after merge
         withRealmConsumer(realmId, (session, realm) -> assertEquals(customDisplayName, realm.getDisplayNameHtml()));
      });
   }

   /**
    * Tests that user state cached during the window between a JGroups view merge and work-cache topology
    * convergence is cleared once the topology converges.
    * <p>
    * <a href="https://github.com/keycloak/keycloak/issues/56185" />
    */
   @Test
   public void testStaleUserStateClearedAfterTopologyConvergence() throws InterruptedException {
      var numFactories = 2;
      var partitionManager = new PartitionManager(numFactories);
      var factoryIndex = new AtomicInteger(0);
      var barrier = new CyclicBarrier(numFactories);
      var cacheManagers = new EmbeddedCacheManager[numFactories];
      closeKeycloakSessionFactory();
      inIndependentFactories(numFactories, 60, () -> {
         var index = factoryIndex.getAndIncrement();

         // Init PartitionManager and disable user1 on both nodes
         withRealmConsumer(realmId, (session, realm) -> {
            var cm = session.getProvider(InfinispanConnectionProvider.class)
                  .getCache(InfinispanConnectionProvider.USER_CACHE_NAME)
                  .getCacheManager();
            cacheManagers[index] = cm;
            partitionManager.addManager(index, cm);
            session.users().getUserByUsername(realm, "user1").setEnabled(false);
         });
         awaitBarrier(barrier);

         withRealmConsumer(realmId, (session, realm) ->
               assertFalse(session.users().getUserByUsername(realm, "user1").isEnabled())
         );
         awaitBarrier(barrier);

         // Split the cluster
         if (index == 0) {
            partitionManager.splitCluster(new int[]{0}, new int[]{1});
         }
         awaitBarrier(barrier);

         // Merge the JGroups view without waiting for work-cache topology convergence.
         // The first cache clear fires here; topology convergence is asynchronous.
         if (index == 0) {
            partitionManager.mergeViewOnly(0, 1);
         }
         awaitBarrier(barrier);

         // The first clear runs asynchronously; wait for it before re-populating the user cache on node 1,
         // otherwise it could also remove the stale entry and hide the lack of a second clear.
         if (index == 1) {
            await("First cache clear on node 1")
                  .atMost(Duration.ofSeconds(30))
                  .pollInterval(Duration.ofMillis(50))
                  .until(() -> cacheManagers[1].getCache(InfinispanConnectionProvider.USER_CACHE_NAME).isEmpty());
         }
         awaitBarrier(barrier);

         // Re-populate user cache on node 1 (user is disabled in DB)
         if (index == 1) {
            withRealmConsumer(realmId, (session, realm) ->
                  assertFalse(session.users().getUserByUsername(realm, "user1").isEnabled())
            );
         }
         awaitBarrier(barrier);

         // Enable user on node 0. If the work-cache topology has not yet converged,
         // the invalidation only reaches nodes in the sender's pre-merge topology.
         if (index == 0) {
            withRealmConsumer(realmId, (session, realm) ->
                  session.users().getUserByUsername(realm, "user1").setEnabled(true)
            );
         }
         awaitBarrier(barrier);

         // Wait for topology convergence, triggering the second cache clear
         if (index == 0) {
            partitionManager.waitForRebalance();
         }
         awaitBarrier(barrier);

         // The second cache clear is submitted asynchronously to localExecutor.
         // Poll until both nodes see the enabled state to account for async clearing.
         await("User should be enabled on node " + index + " after topology convergence")
               .atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(100))
               .pollInSameThread()
               .until(() -> withRealm(realmId, (session, realm) ->
                     session.users().getUserByUsername(realm, "user1").isEnabled()
               ));
      });
   }

   @Test
   public void testRevokedTokensReloadedOnMergeEvent() throws InterruptedException {
      // The actionTokens cache does not exist when STATELESS is enabled
      Assume.assumeFalse(Profile.isFeatureEnabled(Profile.Feature.STATELESS));
      var numFactories = 2;
      var partitionManager = new PartitionManager(numFactories);
      var factoryIndex = new AtomicInteger(0);
      var barrier = new CyclicBarrier(numFactories);
      var tokenId = UUID.randomUUID().toString();
      closeKeycloakSessionFactory();

      inIndependentFactories(numFactories, 60, () -> {
         var index = factoryIndex.getAndIncrement();

         var cacheManager = inComittedTransaction(session -> {
            var cm = session.getProvider(InfinispanConnectionProvider.class)
                  .getCache(InfinispanConnectionProvider.ACTION_TOKEN_CACHE)
                  .getCacheManager();
            partitionManager.addManager(index, cm);

            if (index == 0) {
               session.revokedTokens().put(tokenId, 60);
            }
            return cm;
         });
         awaitBarrier(barrier);

         // Splitting before both nodes have joined, or with a leaked node of a previous test in the cluster, would test nothing.
         await("Cluster did not form with exactly the test nodes")
               .atMost(Duration.ofSeconds(10))
               .untilAsserted(() -> assertEquals("Unexpected cluster members: " + cacheManager.getMembers(),
                     numFactories, cacheManager.getMembers().size()));
         // Neither node may split before both have confirmed the precondition.
         awaitBarrier(barrier);

         if (index == 0) {
            partitionManager.splitCluster(new int[]{0}, new int[]{1});
         }
         awaitBarrier(barrier);

         // Simulate both partitions losing the cached entry while the database and cluster-wide startup marker survive.
         inComittedTransaction(session -> {
            var cache = session.getProvider(InfinispanConnectionProvider.class)
                  .<String, SingleUseObjectValueEntity>getCache(InfinispanConnectionProvider.ACTION_TOKEN_CACHE);
            cache.remove(tokenId + SingleUseObjectProvider.REVOKED_KEY);
            assertNotNull(cache.get(InfinispanSingleUseObjectProviderFactory.LOADED));
            assertFalse(session.revokedTokens().contains(tokenId));
         });
         awaitBarrier(barrier);

         if (index == 0) {
            partitionManager.merge(0, 1);
         }
         awaitBarrier(barrier);

         // The reload runs asynchronously after the merge view is installed.
         await("Persisted revocation was not restored after the view merge")
               .atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(100))
               // the session factory is bound to the thread running inIndependentFactories
               .pollInSameThread()
               .until(() -> {
                  Function<KeycloakSession, Boolean> contains = session -> session.revokedTokens().contains(tokenId);
                  return inComittedTransaction(contains);
               });
      });
   }

   private void awaitBarrier(CyclicBarrier barrier) {
      try {
         barrier.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
         log.error("Interrupted while waiting in barrier");
         Thread.currentThread().interrupt();
         fail("Interrupted while waiting in barrier");
      } catch (BrokenBarrierException | TimeoutException e) {
         log.error("Exception while waiting in barrier", e);
         fail("Exception while waiting in barrier");
      }
   }
}
