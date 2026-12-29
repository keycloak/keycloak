package org.keycloak.models.cache.infinispan;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;

import org.keycloak.cluster.ClusterEvent;
import org.keycloak.cluster.ClusterProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.cache.infinispan.entities.Revisioned;
import org.keycloak.models.cache.infinispan.events.InvalidationEvent;

import org.infinispan.Cache;
import org.jboss.logging.Logger;

/**
 *
 * Some notes on how this works:

 * This implementation manages optimistic locking and version checks itself.  The reason is Infinispan just does behave
 * the way we need it to.  Not saying Infinispan is bad, just that we have specific caching requirements!
 *
 * This is an invalidation cache implementation and requires to caches:
 * Cache 1 is an Invalidation Cache
 * Cache 2 is a local-only revision number cache.
 *
 *
 * Each node in the cluster maintains its own revision number cache for each entry in the main invalidation cache.  This revision
 * cache holds the version counter for each cached entity.
 *
 * Cache listeners do not receive a @CacheEntryInvalidated event if that node does not have an entry for that item.  So, consider the following.

 1. Node 1 gets current counter for user.  There currently isn't one as this user isn't cached.
 2. Node 1 reads user from DB
 3. Node 2 updates user
 4. Node 2 calls cache.remove(user).  This does not result in an invalidation listener event to node 1!
 5. node 1 checks version counter, checks pass. Stale entry is cached.

 The issue is that Node 1 doesn't have an entry for the user, so it never receives an invalidation listener event from Node 2 thus it can't bump the version.  So, when node 1 goes to cache the user it is stale as the version number was never bumped.

 How is this issue fixed with the current implementation?

 1. Node 1 starts a transaction and records the current revision of the user
    (getCurrentRevision(); if no revision exists yet, it uses the current value of the node's local counter).
 2. Node 1 reads the user from the DB.
 3. Node 2 updates the user in the DB.
 4. Node 2 calls invalidateObject(userId). This removes the entry from the local cache.
 5. Node 2 then bumps the user's revision in its local revision cache.
 6. Node 2 sends an InvalidationEvent to the cluster.
 7. Node 1 receives the InvalidationEvent and calls invalidateObject(userId).
    This removes the entry from its local cache if one exists.
    It also bumps the user's revision in its local revision cache, even if there was no entry:
    the revision is set to the next value of the node's local counter, which is higher than any value that node has used before.
    Revisions are only compared on the same node, so they don't need to match across nodes.
 8. Node 1 tries to cache the user it read in step 2.
    addRevisioned() skips caching if the user's current revision is newer than the revision of the transaction start,
    or newer than the revision recorded in step 1.
    The stale entry is therefore not stored.

 The revision cache is local and bounded, so a user's revision entry can be evicted at any time.
 In that case addRevisioned() falls back to the node's current counter.
 That counter is newer than the transaction start if any invalidation happened on this node since then, so caching is skipped.
 This can skip caching unnecessarily, but it never caches a stale entry.

 No extra marker key is added to the invalidation cache.
 The revision bump on every node, whether or not it cached the entry, prevents the stale entry from being cached.
 *
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public abstract class CacheManager {

    protected final Cache<String, Long> revisions;
    protected final Cache<String, Revisioned> cache;
    protected final UpdateCounter counter = new UpdateCounter();

    // Publishing a revision or inserting an entry (read lock) must not interleave with clear() (write lock).
    // Otherwise an in-flight operation could restore an old revision after the clear and make stale data readable.
    private final ReentrantReadWriteLock clearLock = new ReentrantReadWriteLock();

    public CacheManager(Cache<String, Revisioned> cache, Cache<String, Long> revisions) {
        this.cache = cache;
        this.revisions = revisions;
    }

    protected abstract Logger getLogger();

    public Cache<String, Revisioned> getCache() {
        return cache;
    }

    public long getCurrentCounter() {
        return counter.current();
    }

    public long getCurrentRevision(String id) {
        Long revision = revisions.get(id);
        if (revision == null) {
            revision = counter.current();
        }

        return revision;
    }

    public void endRevisionBatch() {
        try {
            revisions.endBatch(true);
        } catch (Exception e) {
        }

    }

    public <T extends Revisioned> T get(String id, Class<T> type) {
        Revisioned o = cache.get(id);
        if (o == null) {
            return null;
        }
        Long rev = revisions.get(id);
        if (rev == null) {
            if (getLogger().isTraceEnabled()) {
                getLogger().tracev("get() missing rev {0}", id);
            }
            /* id is no longer in this.revisions
             ** => remove it also from this.cache
             ** to come back to a consistent state
             ** this allows caching the current version again
             */
            cache.remove(id);
            return null;
        }
        long oRev = o.getRevision();
        if (rev > oRev) {
            if (getLogger().isTraceEnabled()) {
                getLogger().tracev("get() rev: {0} o.rev: {1}", rev, oRev);
            }
            // the object in this.cache is outdated => remove it
            cache.remove(id);
            return null;
        }
        return type.isInstance(o) ? type.cast(o) : null;
    }

    public void invalidateObject(String id) {
        cache.remove(id);

        if (getLogger().isTraceEnabled()) {
            getLogger().tracef("Removed key='%s' from cache", id);
        }

        bumpVersion(id);
    }

    protected void bumpVersion(String id) {
        clearLock.readLock().lock();
        try {
            long next = counter.next();
            // never lower the revision, concurrent bumps for the same id can complete out of order
            revisions.merge(id, next, Math::max);
        } finally {
            clearLock.readLock().unlock();
        }
    }

    public void addRevisioned(Revisioned object, long startupRevision) {
        addRevisioned(object, startupRevision, -1);
    }

    public void addRevisioned(Revisioned object, long startupRevision, long lifespan) {
        //startRevisionBatch();
        String id = object.getId();
        clearLock.readLock().lock();
        try {
            //revisions.getAdvancedCache().lock(id);
            Long rev = revisions.get(id);
            if (rev == null) {
                long current = counter.current();
                Long existing = revisions.putIfAbsent(id, current);
                if (existing == null && counter.current() > startupRevision) {
                    // an invalidation or clear happened since the transaction start; raise the revision just written
                    // to the current counter so other in-flight loads from before that point are fenced as well
                    revisions.merge(id, counter.current(), Math::max);
                    return;
                }
            }
            revisions.startBatch();
            if (!revisions.getAdvancedCache().lock(id)) {
                if (getLogger().isTraceEnabled()) {
                    getLogger().tracev("Could not obtain version lock: {0}", id);
                }
                return;
            }
            rev = revisions.get(id);
            if (rev == null) {
                return;
            }
            if (rev > startupRevision) { // revision is ahead transaction start. Other transaction updated in the meantime. Don't cache
                if (getLogger().isTraceEnabled()) {
                    getLogger().tracev("Skipped cache. Current revision {0}, Transaction start revision {1}", object.getRevision(), startupRevision);
                }
                return;
            }
            if (rev.equals(object.getRevision())) {
                put(id, object, lifespan);
                return;
            }
            if (rev > object.getRevision()) { // revision is ahead, don't cache
                if (getLogger().isTraceEnabled()) getLogger().tracev("Skipped cache. Object revision {0}, Cache revision {1}", object.getRevision(), rev);
                return;
            }
            // revisions cache has a lower value than the object.revision, so update revision and add it to cache
            revisions.put(id, object.getRevision());
            put(id, object, lifespan);
        } finally {
            endRevisionBatch();
            clearLock.readLock().unlock();
        }

    }

    public void clear() {
        clearLock.writeLock().lock();
        try {
            // Advance the counter first so that any addRevisioned() that has loaded its data before this point
            // sees a counter higher than its startupRevision and is fenced out once it creates a new revision entry.
            counter.next();
            cache.clear();
            revisions.clear();
        } finally {
            clearLock.writeLock().unlock();
        }
    }

    public void addInvalidations(Predicate<Map.Entry<String, Revisioned>> predicate, Set<String> invalidations) {
        Iterator<Map.Entry<String, Revisioned>> it = getEntryIterator(predicate);
        while (it.hasNext()) {
            invalidations.add(it.next().getKey());
        }
    }

    private void put(String id, Revisioned object, long lifespan) {
        if (lifespan < 0) {
            cache.putForExternalRead(id, object);
        } else if (lifespan > 0) {
            cache.putForExternalRead(id, object, lifespan, TimeUnit.MILLISECONDS);
        }
    }

    private Iterator<Map.Entry<String, Revisioned>> getEntryIterator(Predicate<Map.Entry<String, Revisioned>> predicate) {
        return cache
                .entrySet()
                .stream()
                .filter(predicate).iterator();
    }


    public void sendInvalidationEvents(KeycloakSession session, Collection<InvalidationEvent> invalidationEvents, String eventKey) {
        session.getProvider(ClusterProvider.class)
                .notify(eventKey, invalidationEvents, true);
    }


    public void invalidationEventReceived(InvalidationEvent event) {
        Set<String> invalidations = new HashSet<>();

        addInvalidationsFromEvent(event, invalidations);

        getLogger().debugf("[%s] Invalidating %d cache items after received event %s", cache.getCacheManager().getAddress(), invalidations.size(), event);

        for (String invalidation : invalidations) {
            invalidateObject(invalidation);
        }
    }

    protected abstract void addInvalidationsFromEvent(InvalidationEvent event, Set<String> invalidations);

    public void invalidateCacheKey(String key, Set<String> invalidations) {
        invalidations.add(key);
    }

    /**
     * Handles a cluster-wide cache clear event by clearing all entries from this cache manager.
     *
     * @param ignored The cluster event (unused).
     */
    public void onClearEvent(ClusterEvent ignored) {
        clear();
    }

    /**
     * Handles a cluster-wide invalidation event by delegating to {@link #invalidationEventReceived(InvalidationEvent)}.
     *
     * @param event The cluster event, which must be an {@link InvalidationEvent}.
     */
    public void onInvalidateEvent(ClusterEvent event) {
        assert event instanceof InvalidationEvent;
        invalidationEventReceived((InvalidationEvent) event);
    }
}
