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

package org.keycloak.cluster.infinispan;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.keycloak.Config;
import org.keycloak.cluster.ClusterProvider;
import org.keycloak.cluster.ClusterProviderFactory;
import org.keycloak.common.Profile;
import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.DefaultInfinispanConnectionProviderFactory;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.infinispan.util.InfinispanUtils;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.cache.infinispan.ClearCacheEvent;
import org.keycloak.models.cache.infinispan.InfinispanCacheRealmProviderFactory;
import org.keycloak.models.cache.infinispan.InfinispanUserCacheProviderFactory;
import org.keycloak.models.cache.infinispan.authorization.InfinispanCacheStoreFactoryProviderFactory;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.provider.Provider;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.timer.TimerProvider;

import org.infinispan.Cache;
import org.infinispan.configuration.cache.CacheMode;
import org.infinispan.context.Flag;
import org.infinispan.distribution.ch.ConsistentHash;
import org.infinispan.lifecycle.ComponentStatus;
import org.infinispan.notifications.Listener;
import org.infinispan.notifications.cachelistener.annotation.TopologyChanged;
import org.infinispan.notifications.cachelistener.event.TopologyChangedEvent;
import org.infinispan.notifications.cachemanagerlistener.annotation.Merged;
import org.infinispan.notifications.cachemanagerlistener.annotation.ViewChanged;
import org.infinispan.notifications.cachemanagerlistener.event.MergeEvent;
import org.infinispan.notifications.cachemanagerlistener.event.ViewChangedEvent;
import org.infinispan.remoting.transport.Address;
import org.jboss.logging.Logger;

import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.AUTHORIZATION_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.AUTHORIZATION_REVISIONS_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.LOCAL_CACHE_NAMES;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.REALM_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.REALM_REVISIONS_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.USER_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.USER_REVISIONS_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.WORK_CACHE_NAME;

/**
 * This impl is aware of Cross-Data-Center scenario too
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class InfinispanClusterProviderFactory implements ClusterProviderFactory, EnvironmentDependentProviderFactory {

    public static final String CLEAR_ALL_LOCAL_CACHES_EVENT = "CLEAR_ALL_LOCAL_CACHES_EVENT";

    protected static final Logger logger = Logger.getLogger(InfinispanClusterProviderFactory.class);

    private static final long DEFAULT_CLOCK_SKEW_THRESHOLD_MILLIS = 100;
    private static final long DEFAULT_CLOCK_SKEW_SAMPLE_INTERVAL_SECONDS = 60;
    // TTL is 3x the interval to ensure samples don't expire before other nodes can read them,
    // accounting for network delays, GC pauses, and cluster coordination time
    private static final int SAMPLE_TTL_MULTIPLIER = 3;

    private volatile Cache<String, Object> workCache;
    private volatile InfinispanClusterProvider clusterProvider;

    protected final ExecutorService localExecutor = Executors.newCachedThreadPool(r -> {
        Thread thread = Executors.defaultThreadFactory().newThread(r);
        thread.setName(this.getClass().getName() + "-" + thread.getName());
        return thread;
    });

    private ViewChangeListener workCacheListener;
    private WorkCacheTopologyListener workCacheTopologyListener;
    private Object workCacheEntryListener;
    protected long clockSkewThresholdMillis;
    protected long clockSkewSampleIntervalSeconds;
    protected boolean clockSkewDetectionEnabled;

    private static final Set<String> REVISIONED_CACHE_NAMES = Set.of(
            REALM_CACHE_NAME, REALM_REVISIONS_CACHE_NAME,
            USER_CACHE_NAME, USER_REVISIONS_CACHE_NAME,
            AUTHORIZATION_CACHE_NAME, AUTHORIZATION_REVISIONS_CACHE_NAME);

    private static final List<String> REVISIONED_CLEAR_CACHE_EVENTS = List.of(
            InfinispanCacheRealmProviderFactory.REALM_CLEAR_CACHE_EVENTS,
            InfinispanUserCacheProviderFactory.USER_CLEAR_CACHE_EVENTS,
            InfinispanCacheStoreFactoryProviderFactory.AUTHORIZATION_CLEAR_CACHE_EVENTS);

    // Set when a JGroups merge is seen; cleared once the work cache topology includes every member of the merged view.
    private final AtomicBoolean clearAfterMergePending = new AtomicBoolean();

    @Override
    public ClusterProvider create(KeycloakSession session) {
        return lazyInit(session);
    }

    private ClusterProvider lazyInit(KeycloakSession session) {
        if (clusterProvider != null)
            return clusterProvider;

        synchronized (this) {
            if (clusterProvider != null)
                return clusterProvider;
            InfinispanConnectionProvider ispnConnections = session.getProvider(InfinispanConnectionProvider.class);
            this.workCache = ispnConnections.getCache(WORK_CACHE_NAME);

            workCacheListener = new ViewChangeListener();
            workCache.getCacheManager().addListener(workCacheListener);

            workCacheTopologyListener = new WorkCacheTopologyListener();
            workCache.addListener(workCacheTopologyListener);

            var clusterStartupTime = initClusterStartupTime(session);
            var cp = new InfinispanClusterProvider(clusterStartupTime, ispnConnections.getNodeInfo(), workCache, localExecutor, clockSkewThresholdMillis);

            // We need CacheEntryListener for communication within current DC
            workCacheEntryListener = cp.new CacheEntryListener();
            workCache.addListener(workCacheEntryListener);
            logger.debugf("Added listener for infinispan cache: %s", workCache.getName());

            cp.registerListener(CLEAR_ALL_LOCAL_CACHES_EVENT, event -> localExecutor.execute(() -> clearLocalCachesNow(cp)));

            if (clockSkewDetectionEnabled) {
                scheduleClockSkewDetection(session, ispnConnections);
            }

            this.clusterProvider = cp;
            return clusterProvider;
        }
    }

    protected int initClusterStartupTime(KeycloakSession session) {
        Integer existingClusterStartTime = (Integer) workCache.get(InfinispanClusterProvider.CLUSTER_STARTUP_TIME_KEY);
        if (existingClusterStartTime != null) {
            if (logger.isDebugEnabled()) {
                logger.debugf("Loaded cluster startup time: %s", Time.toDate(existingClusterStartTime).toString());
            }
            return existingClusterStartTime;
        } else {
            // clusterStartTime not yet initialized. Let's try to put our startupTime
            int serverStartTime = (int) (session.getKeycloakSessionFactory().getServerStartupTimestamp() / 1000);

            existingClusterStartTime = (Integer) workCache.putIfAbsent(InfinispanClusterProvider.CLUSTER_STARTUP_TIME_KEY, serverStartTime);
            if (existingClusterStartTime == null) {
                if (logger.isDebugEnabled()) {
                    logger.debugf("Initialized cluster startup time to %s", Time.toDate(serverStartTime).toString());
                }
                return serverStartTime;
            } else {
                if (logger.isDebugEnabled()) {
                    logger.debugf("Loaded cluster startup time: %s", Time.toDate(existingClusterStartTime).toString());
                }
                return existingClusterStartTime;
            }
        }
    }

    @Override
    public void init(Config.Scope config) {
        clockSkewDetectionEnabled = config.getBoolean("clockSkewDetectionEnabled", true);

        // Threshold is fixed at 100ms per issue #54284 (non-configurable)
        clockSkewThresholdMillis = DEFAULT_CLOCK_SKEW_THRESHOLD_MILLIS;

        clockSkewSampleIntervalSeconds = config.getLong("clockSkewSampleIntervalSeconds", DEFAULT_CLOCK_SKEW_SAMPLE_INTERVAL_SECONDS);

        if (clockSkewSampleIntervalSeconds <= 0) {
            throw new IllegalArgumentException("clockSkewSampleIntervalSeconds must be positive, got: " + clockSkewSampleIntervalSeconds);
        }

        if (clockSkewDetectionEnabled) {
            logger.debugf("Clock skew detection enabled: threshold=%d ms, sample interval=%d seconds",
                    clockSkewThresholdMillis, clockSkewSampleIntervalSeconds);
        } else {
            logger.warnf("Clock skew detection has been DISABLED. This removes an important operational safety check.");
        }
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        if (!Profile.isFeatureEnabled(Profile.Feature.STATELESS)) {
            factory.register(event -> {
                if (event instanceof ClusterHealthRestored) {
                    clearLocalCachesAfterRecovery();
                }
            });
        }
    }

    /**
     * Clears potentially stale values after missed invalidations. Quarantine recovery calls this synchronously
     * so the node cannot serve stale cached data when traffic and readiness are restored.
     */
    protected void clearLocalCachesAfterRecovery() {
        Cache<String, Object> cache = workCache;
        if (cache == null) {
            return;
        }
        DefaultInfinispanConnectionProviderFactory.runWithReadLockOnCacheManager(() -> {
            if (cache.getStatus() != ComponentStatus.RUNNING) {
                logger.warn("work cache is not running, ignoring cache clear after recovery");
                return;
            }
            var manager = cache.getCacheManager();
            Arrays.stream(LOCAL_CACHE_NAMES)
                    .filter(manager::cacheExists)
                    .map(manager::getCache)
                    .filter(localCache -> localCache.getCacheConfiguration().clustering().cacheMode() == CacheMode.LOCAL)
                    .forEach(Cache::clear);
            if (Profile.isFeatureEnabled(Profile.Feature.PERSISTENT_USER_SESSIONS)) {
                // These caches are database-backed; discard local copies without clearing healthy peers' session caches.
                Arrays.stream(InfinispanConnectionProvider.USER_AND_CLIENT_SESSION_CACHES)
                        .filter(manager::cacheExists)
                        .map(name -> manager.getCache(name).getAdvancedCache().withFlags(Flag.CACHE_MODE_LOCAL))
                        .forEach(Cache::clear);
            }
        });
    }

    @Override
    public Set<Class<? extends Provider>> dependsOn() {
        return Set.of(InfinispanConnectionProvider.class, TimerProvider.class);
    }

    protected void scheduleClockSkewDetection(KeycloakSession session, InfinispanConnectionProvider ispnConnections) {
        String nodeName = ispnConnections.getNodeInfo().nodeName();

        long sampleTtlSeconds = clockSkewSampleIntervalSeconds * SAMPLE_TTL_MULTIPLIER;

        ClockSkewDetectionTask task = new ClockSkewDetectionTask(nodeName, sampleTtlSeconds);

        logger.debugf("Scheduling clock skew detection task for node '%s': interval=%d seconds, TTL=%d seconds",
                nodeName, clockSkewSampleIntervalSeconds, sampleTtlSeconds);

        org.keycloak.timer.TimerProvider timer = session.getProvider(org.keycloak.timer.TimerProvider.class);
        if (timer != null) {
            timer.scheduleTask(task, clockSkewSampleIntervalSeconds * 1000);
        } else {
            logger.warnf("Clock skew detection is enabled but TimerProvider is not available. Detection will not run.");
        }
    }


    @Override
    public void close() {
        synchronized (this) {
            if (workCache != null && workCacheTopologyListener != null) {
                workCache.removeListener(workCacheTopologyListener);
                workCacheTopologyListener = null;
            }
            if (workCache != null && workCacheListener != null) {
                workCache.getCacheManager().removeListener(workCacheListener);
                workCacheListener = null;
                if (workCacheEntryListener != null) {
                    workCache.removeListener(workCacheEntryListener);
                    workCacheEntryListener = null;
                }
                localExecutor.shutdown();
            }
        }
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                    .name("clockSkewDetectionEnabled")
                    .type("boolean")
                    .helpText("Enable clock skew detection between cluster nodes. When enabled, nodes periodically publish timestamps and warn if other nodes' clocks are significantly ahead. The threshold is fixed at 100ms.")
                    .defaultValue("true")
                    .add()
                .property()
                    .name("clockSkewSampleIntervalSeconds")
                    .type("long")
                    .helpText("Interval in seconds between clock skew samples. Each node publishes its timestamp at this interval for other nodes to compare.")
                    .defaultValue(String.valueOf(DEFAULT_CLOCK_SKEW_SAMPLE_INTERVAL_SECONDS))
                    .add()
                .build();
    }

    @Override
    public String getId() {
        return InfinispanUtils.EMBEDDED_PROVIDER_ID;
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        return InfinispanUtils.isEmbeddedInfinispan() &&
                !Profile.isFeatureEnabled(Profile.Feature.STATELESS);
    }

    @Listener
    public class ViewChangeListener {

        @Merged
        public void mergeEvent(MergeEvent event) {
            // During split-brain only Keycloak instances contained within the same partition will receive updates via
            // the work cache. On split-brain healing, it's necessary for us to clear all local caches so that potentially
            // stale values are invalidated and subsequent requests are forced to read from the DB.
            //
            // The merged JGroups view arrives before the work cache topology is merged. Until every node has installed a
            // work cache topology that contains the other partitions, invalidation events are still replicated only
            // within the old partition, and are lost for the nodes that already cleared here. Clear again once the
            // work cache topology covers the whole merged view (see WorkCacheTopologyListener).
            clearAfterMergePending.set(true);
            clearLocalCaches();
        }

        @ViewChanged
        public void viewChanged(ViewChangedEvent event) {
            Set<String> removedNodesAddresses = convertAddresses(event.getOldMembers());
            Set<String> newAddresses = convertAddresses(event.getNewMembers());

            // Use separate thread to avoid potential deadlock
            localExecutor.execute(() -> {
                try {
                    // Coordinator makes sure that entries for outdated nodes are cleaned up
                    if (workCache.getCacheManager().isCoordinator()) {

                        removedNodesAddresses.removeAll(newAddresses);

                        if (removedNodesAddresses.isEmpty()) {
                            return;
                        }

                        logger.debugf("Nodes %s removed from cluster. Removing tasks locked by this nodes", removedNodesAddresses.toString());
                        DefaultInfinispanConnectionProviderFactory.runWithReadLockOnCacheManager(() -> {
                            if (workCache.getStatus() == ComponentStatus.RUNNING) {
                                workCache.entrySet().removeIf(new LockEntryPredicate(removedNodesAddresses));
                            } else {
                                logger.warn("work cache is not running, ignoring event");
                            }
                        });
                    }
                } catch (Throwable t) {
                    logger.error("caught exception in ViewChangeListener", t);
                }
            });
        }

        private Set<String> convertAddresses(Collection<Address> addresses) {
            return addresses.stream().map(Object::toString).collect(Collectors.toSet());
        }
    }

    private void clearLocalCachesNow(InfinispanClusterProvider cp) {
        Arrays.stream(LOCAL_CACHE_NAMES)
                .filter(name -> !REVISIONED_CACHE_NAMES.contains(name))
                .filter(workCache.getCacheManager()::cacheExists)
                .map(name -> workCache.getCacheManager().getCache(name))
                .filter(cache -> cache.getCacheConfiguration().clustering().cacheMode() == CacheMode.LOCAL)
                .forEach(Cache::clear);

        // The revisioned caches must be cleared via CacheManager.clear() to fence in-flight inserts of stale entries.
        // The listeners that trigger it are registered by the cache providers on this node.
        if (cp != null) {
            for (String eventKey : REVISIONED_CLEAR_CACHE_EVENTS) {
                cp.notifyLocally(eventKey, ClearCacheEvent.getInstance());
            }
        }
    }

    private void clearLocalCaches() {
        localExecutor.execute(() ->
                DefaultInfinispanConnectionProviderFactory.runWithReadLockOnCacheManager(() -> {
                    if (workCache.getStatus() != ComponentStatus.RUNNING) {
                        logger.warn("work cache is not running, ignoring cache clear for local caches");
                        return;
                    }
                    clearLocalCachesNow(clusterProvider);
                })
        );

        if (Profile.isFeatureEnabled(Profile.Feature.PERSISTENT_USER_SESSIONS)) {
            // If persistent user sessions are enabled, the reasoning from above is true for the user and client sessions as well.
            // As the session caches are distributed caches and as this runs on every node, run it locally on each node.
            localExecutor.execute(() ->
                    DefaultInfinispanConnectionProviderFactory.runWithReadLockOnCacheManager(() -> {
                        if (workCache.getStatus() != ComponentStatus.RUNNING) {
                            logger.warn("work cache is not running, ignoring cache clear for session caches");
                            return;
                        }
                        Arrays.stream(InfinispanConnectionProvider.USER_AND_CLIENT_SESSION_CACHES)
                                .filter(workCache.getCacheManager()::cacheExists)
                                .map(name -> workCache.getCacheManager().getCache(name).getAdvancedCache().withFlags(Flag.CACHE_MODE_LOCAL))
                                .forEach(Cache::clear);
                    })
            );
        }
    }

    /**
     * Completes the cache clearing after a merge. The coordinator only moves the work cache rebalance to a phase whose
     * read consistent hash contains the joining nodes after every member has confirmed the previous phase, in which all
     * members already write to all nodes. From then on, every invalidation sent by any node reaches this node, and every
     * invalidation sent earlier in a partition-local topology belongs to a database change that is already committed.
     */
    @Listener(observation = Listener.Observation.POST)
    public class WorkCacheTopologyListener {

        @TopologyChanged
        public void topologyChanged(TopologyChangedEvent<?, ?> event) {
            if (event.isPre() || !clearAfterMergePending.get()) {
                return;
            }
            ConsistentHash readConsistentHash = event.getReadConsistentHashAtEnd();
            List<Address> viewMembers = workCache.getCacheManager().getMembers();
            if (readConsistentHash == null || viewMembers == null || !readConsistentHash.getMembers().containsAll(viewMembers)) {
                return;
            }
            if (clearAfterMergePending.compareAndSet(true, false)) {
                logger.debugf("Work cache topology %d covers the merged cluster view %s. Clearing local caches.", event.getNewTopologyId(), viewMembers);
                clearLocalCaches();
            }
        }
    }
}
