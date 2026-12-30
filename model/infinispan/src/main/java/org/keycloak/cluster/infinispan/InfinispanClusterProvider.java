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

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.keycloak.cluster.ClusterEvent;
import org.keycloak.cluster.ClusterListener;
import org.keycloak.cluster.ClusterProvider;
import org.keycloak.cluster.ExecutionResult;
import org.keycloak.common.util.ConcurrentMultivaluedHashMap;
import org.keycloak.common.util.Retry;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.Time;
import org.keycloak.connections.infinispan.DefaultInfinispanConnectionProviderFactory;
import org.keycloak.connections.infinispan.NodeInfo;
import org.keycloak.models.cache.infinispan.ClearCacheEvent;
import org.keycloak.models.cache.infinispan.events.InvalidationEvent;
import org.keycloak.models.sessions.infinispan.CacheDecorators;
import org.keycloak.spi.infinispan.impl.embedded.CacheConfigurator;

import org.infinispan.Cache;
import org.infinispan.lifecycle.ComponentStatus;
import org.infinispan.notifications.Listener;
import org.infinispan.notifications.cachelistener.annotation.CacheEntryCreated;
import org.infinispan.notifications.cachelistener.annotation.CacheEntryModified;
import org.infinispan.notifications.cachelistener.annotation.CacheEntryRemoved;
import org.infinispan.notifications.cachelistener.event.CacheEntryCreatedEvent;
import org.infinispan.notifications.cachelistener.event.CacheEntryModifiedEvent;
import org.infinispan.notifications.cachelistener.event.CacheEntryRemovedEvent;
import org.jboss.logging.Logger;

/**
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class InfinispanClusterProvider implements ClusterProvider {

    protected static final Logger logger = Logger.getLogger(InfinispanClusterProvider.class);

    public static final String CLUSTER_STARTUP_TIME_KEY = "cluster-start-time";
    public static final String TASK_KEY_PREFIX = "task::";

    private final int clusterStartupTime;
    private final NodeInfo nodeInfo;
    private final Cache<String, Object> workCache;
    private final ConcurrentMultivaluedHashMap<String, ClusterListener> listeners = new ConcurrentMultivaluedHashMap<>();
    private final ConcurrentMap<String, TaskCallback> taskCallbacks = new ConcurrentHashMap<>();

    private final ExecutorService localExecutor;

    private final long clockSkewThresholdMillis;
    private static final int EVENT_LIFESPAN_SECONDS = 120;

    public InfinispanClusterProvider(int clusterStartupTime, NodeInfo nodeInfo, Cache<String, Object> workCache,
                                      ExecutorService localExecutor, long clockSkewThresholdMillis) {
        this.nodeInfo = nodeInfo;
        this.clusterStartupTime = clusterStartupTime;
        this.workCache = workCache;
        this.localExecutor = localExecutor;
        this.clockSkewThresholdMillis = clockSkewThresholdMillis;
    }


    @Override
    public int getClusterStartupTime() {
        return clusterStartupTime;
    }


    @Override
    public void close() {
    }


    @Override
    public <T> ExecutionResult<T> executeIfNotExecuted(String taskKey, int taskTimeoutInSeconds, Callable<T> task) {
        String cacheKey = TASK_KEY_PREFIX + taskKey;
        boolean locked = tryLock(cacheKey, taskTimeoutInSeconds);
        if (locked) {
            try {
                try {
                    T result = task.call();
                    return ExecutionResult.executed(result);
                } catch (RuntimeException re) {
                    throw re;
                } catch (Exception e) {
                    throw new RuntimeException("Unexpected exception when executed task " + taskKey, e);
                }
            } finally {
                removeFromCache(cacheKey);
            }
        } else {
            return ExecutionResult.notExecuted();
        }
    }


    @Override
    public Future<Boolean> executeIfNotExecutedAsync(String taskKey, int taskTimeoutInSeconds, Callable task) {
        TaskCallback newCallback = new TaskCallback();
        TaskCallback callback = registerTaskCallback(TASK_KEY_PREFIX + taskKey, newCallback);

        // We successfully submitted our task
        if (newCallback == callback) {
            Callable<Boolean> wrappedTask = () -> {
                boolean executed = executeIfNotExecuted(taskKey, taskTimeoutInSeconds, task).isExecuted();

                if (!executed) {
                    logger.infof("Task already in progress on other cluster node. Will wait until it's finished");
                }

                callback.getTaskCompletedLatch().await(taskTimeoutInSeconds, TimeUnit.SECONDS);
                return callback.isSuccess();
            };

            Future<Boolean> future = localExecutor.submit(wrappedTask);
            callback.setFuture(future);
        } else {
            logger.infof("Task already in progress on this cluster node. Will wait until it's finished");
        }

        return callback.getFuture();
    }

    TaskCallback registerTaskCallback(String taskKey, TaskCallback callback) {
        TaskCallback existing = taskCallbacks.putIfAbsent(taskKey, callback);
        return existing == null ? callback : existing;
    }

    private boolean tryLock(String cacheKey, int taskTimeoutInSeconds) {
        LockEntry myLock = new LockEntry(nodeInfo.nodeName());

        LockEntry existingLock = (LockEntry) workCache.putIfAbsent(cacheKey, myLock, Time.toMillis(taskTimeoutInSeconds), TimeUnit.MILLISECONDS);
        if (existingLock != null) {
            if (logger.isTraceEnabled()) {
                logger.tracef("Task %s in progress already by node %s. Ignoring task.", cacheKey, existingLock.node());
            }
            return false;
        } else {
            if (logger.isTraceEnabled()) {
                logger.tracef("Successfully acquired lock for task %s. Our node is %s", cacheKey, myLock.node());
            }
            return true;
        }
    }

    private void removeFromCache(String cacheKey) {
        // More attempts to send the message (it may fail if some node fails in the meantime)
        Retry.executeWithBackoff((int iteration) -> {

            CacheDecorators.ignoreReturnValues(workCache).remove(cacheKey);
            if (logger.isTraceEnabled()) {
                logger.tracef("Task %s removed from the cache", cacheKey);
            }

        }, 10, 10);
    }

    @Override
    public void registerListener(String taskKey, ClusterListener task) {
        this.listeners.add(taskKey, task);
    }

    /**
     * Delivers an event only to the listeners registered on this node, without sending it to the cluster.
     */
    public void notifyLocally(String taskKey, ClusterEvent event) {
        List<ClusterListener> myListeners = listeners.get(taskKey);
        if (myListeners != null) {
            myListeners.forEach(listener -> listener.eventReceived(event));
        }
    }

    @Override
    public void notify(String taskKey, ClusterEvent event, boolean ignoreSender) {
        notify(taskKey, Collections.singleton(event), ignoreSender);
    }

    @Override
    public void notify(String taskKey, Collection<? extends ClusterEvent> events, boolean ignoreSender) {
        if (events == null || events.isEmpty()) {
            return;
        }
        var wrappedEvent = WrapperClusterEvent.wrap(taskKey, events, nodeInfo.nodeName(), ignoreSender);

        String eventKey = SecretGenerator.getInstance().generateSecureID();

        if (logger.isTraceEnabled()) {
            logger.tracef("Sending event with key %s: %s", eventKey, events);
        }

        try {
            sendEvent(eventKey, wrappedEvent);
        } catch (RuntimeException e) {
            // Other events, for example session removals or scheduled tasks, are not necessarily safe to deliver twice.
            if (events.stream().allMatch(InfinispanClusterProvider::isCacheEvent)) {
                // The event is lost for nodes that did not acknowledge it in time, and they would keep serving stale data.
                // The failure is still reported to the caller, additionally retry once asynchronously on a best-effort basis.
                logger.warnf(e, "Failed to send event with key %s, retrying once asynchronously", eventKey);
                retryEvent(eventKey, wrappedEvent);
            }
            // The event is lost for nodes that did not acknowledge it in time, and they would keep serving stale data.
            // The failure is still reported to the caller, but no retry is attempted.
            throw e;
        }
    }

    private static boolean isCacheEvent(ClusterEvent event) {
        return event instanceof InvalidationEvent || event instanceof ClearCacheEvent;
    }

    private void sendEvent(String eventKey, WrapperClusterEvent wrappedEvent) {
        CacheDecorators.ignoreReturnValues(workCache)
              .put(eventKey, wrappedEvent, EVENT_LIFESPAN_SECONDS, TimeUnit.SECONDS);
    }

    private void retryEvent(String eventKey, WrapperClusterEvent wrappedEvent) {
        // skipped if the node is stopping, as there is nothing left to deliver
        runIfRunning(() -> CacheDecorators.ignoreReturnValues(workCache)
                .putAsync(eventKey, wrappedEvent, EVENT_LIFESPAN_SECONDS, TimeUnit.SECONDS)
                .whenComplete((ignored, throwable) -> {
                    if (throwable != null) {
                        logger.errorf(throwable, "Giving up sending event with key %s after a retry. Other nodes might serve stale cached data until the cache entries expire. Lifespan of local caches: %s", eventKey,
                                CacheConfigurator.describeLocalCachesLifespan(workCache.getCacheManager()));
                    }
                }));
    }

    @Listener(observation = Listener.Observation.POST)
    public class CacheEntryListener {

        @CacheEntryCreated
        public void cacheEntryCreated(CacheEntryCreatedEvent<String, Object> event) {
            runIfRunning(() -> eventReceived(event.getKey(), event.getValue()));
        }

        @CacheEntryModified
        public void cacheEntryModified(CacheEntryModifiedEvent<String, Object> event) {
            runIfRunning(() -> eventReceived(event.getKey(), event.getNewValue()));
        }

        @CacheEntryRemoved
        public void cacheEntryRemoved(CacheEntryRemovedEvent<String, Object> event) {
            taskFinished(event.getKey());
        }
    }

    // A remote node can still deliver events while this node is stopping. The handlers access other caches of the
    // same cache manager, which fail with IllegalLifecycleStateException once terminated, and that failure would
    // be reported back to the writing node. The read lock prevents the cache manager from stopping meanwhile.
    private void runIfRunning(Runnable task) {
        DefaultInfinispanConnectionProviderFactory.runWithReadLockOnCacheManager(() -> {
            if (workCache.getCacheManager().getStatus() != ComponentStatus.RUNNING) {
                logger.debug("Cache manager is not running, ignoring cluster event");
                return;
            }
            task.run();
        });
    }

    private void eventReceived(String key, Object obj) {
        if (obj instanceof WrapperClusterEvent event) {
            handleWrapperClusterEvent(event);
        } else if (obj instanceof ClockSkewTimestampSample sample) {
            handleClockSkewSample(sample);
        } else {
            // Items with the TASK_KEY_PREFIX might be gone fast once the locking is complete, therefore, don't log them.
            // It is still good to have the warning in case of real events return null because they have been, for example, expired
            if (obj == null && !key.startsWith(TASK_KEY_PREFIX) && !key.startsWith(ClockSkewDetectionTask.CLOCK_SKEW_SAMPLE_KEY_PREFIX)) {
                logger.warnf("Event object wasn't available in remote cache after event was received. Event key: %s", key);
            }
        }
    }

    private void handleWrapperClusterEvent(WrapperClusterEvent event) {
        if (event.rejectEvent(nodeInfo.nodeName())) {
            return;
        }

        String eventKey = event.getEventKey();

        if (logger.isTraceEnabled()) {
            logger.tracef("Received event: %s", event);
        }

        List<ClusterListener> myListeners = listeners.get(eventKey);
        if (myListeners != null) {
            for (var e : event.getDelegateEvents()) {
                myListeners.forEach(e);
            }
        }
    }

    private void handleClockSkewSample(ClockSkewTimestampSample sample) {
        // Ignore samples from this node
        if (sample.nodeName().equals(nodeInfo.nodeName())) {
            return;
        }

        long localTime = Time.currentTimeMillis();
        long remoteTime = sample.timestampMillis();
        long skew = remoteTime - localTime;

        if (logger.isTraceEnabled()) {
            logger.tracef("Received clock skew sample from node %s: remote=%d, local=%d, skew=%d ms",
                    sample.nodeName(), remoteTime, localTime, skew);
        }

        // Only warn if the remote node is ahead by more than the threshold
        if (skew > clockSkewThresholdMillis) {
            logger.warnf("Clock skew detected: node '%s' is ahead by %d ms (threshold: %d ms). " +
                            "This node's time may be behind. Ensure NTP is properly configured on all cluster nodes.",
                    sample.nodeName(), skew, clockSkewThresholdMillis);
        }
    }


    void taskFinished(String taskKey) {
        TaskCallback callback = taskCallbacks.remove(taskKey);

        if (callback != null) {
            if (logger.isDebugEnabled()) {
                logger.debugf("Finished task '%s' with '%b'", taskKey, true);
            }
            callback.setSuccess(true);
            callback.getTaskCompletedLatch().countDown();
        }
    }
}
