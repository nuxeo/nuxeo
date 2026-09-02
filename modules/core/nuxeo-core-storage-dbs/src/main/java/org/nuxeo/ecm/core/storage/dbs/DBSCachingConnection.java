/*
 * (C) Copyright 2016-2020 Nuxeo (http://nuxeo.com/) and others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Contributors:
 *     Kevin Leturc
 */
package org.nuxeo.ecm.core.storage.dbs;

import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_ID;
import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_NAME;
import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_PARENT_ID;

import java.io.Serializable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.ecm.core.api.Lock;
import org.nuxeo.ecm.core.api.PartialList;
import org.nuxeo.ecm.core.api.ScrollResult;
import org.nuxeo.ecm.core.query.sql.model.OrderByClause;
import org.nuxeo.ecm.core.storage.State;
import org.nuxeo.ecm.core.storage.State.StateDiff;
import org.nuxeo.ecm.core.storage.dbs.DBSTransactionState.ConditionalUpdates;
import org.nuxeo.lib.stream.CausalityContext;

import com.google.common.cache.Cache;
import com.google.common.collect.ImmutableMap;

/**
 * The DBS Cache layer used to cache some method call of real repository
 *
 * @since 11.1 (introduced in 8.10 as DBSCachingRepository)
 */
public class DBSCachingConnection implements DBSConnection {

    private static final Logger log = LogManager.getLogger(DBSCachingConnection.class);

    /**
     * Maximum time a consumer transaction waits at {@code begin()} for the triggering transaction's cache invalidation
     * to be received before reading. On timeout it proceeds with a normal (drained) read.
     *
     * @since 2025.25
     */
    protected static final Duration WAIT_INVALIDATIONS_TIMEOUT = Duration.ofSeconds(2);

    /** Separator between the repository name and the offset payload in a causality marker. */
    protected static final String MARKER_REPOSITORY_SEP = "|";

    /** Prefix for a marker holding the offset a transaction itself published. */
    protected static final String MARKER_TX = "t:";

    /** Prefix for a marker holding the highest offset the node had already applied (its visibility floor). */
    protected static final String MARKER_SEEN = "s:";

    protected final DBSConnection connection;

    /** Name of the repository this connection targets; used to scope the causality marker to its own invalidations. */
    private final String repositoryName;

    private final Cache<String, State> cache;

    private final Cache<String, String> childCache;

    /**
     * Monotonic write clock guarding {@link #putInCache} against the read-repopulates-stale race: a reader that
     * repopulates the cache with a value written concurrently drops its own put. Bumped by every write and received
     * invalidation. Global (not per-id): coarser but strictly safe. Same scope as {@link #cache}: repository-wide for a
     * non-transactional backend (MongoDB), connection-local otherwise.
     *
     * @since 2025.25
     */
    private final AtomicLong writeClock;

    /**
     * The local invalidations, due to writes to this connection, that should be propagated to other connections (and
     * other cluster nodes) at post-commit time.
     * <p>
     * {@code null} if the repository is not transactional and there is no cluster.
     */
    private final DBSInvalidations invalidations;

    /**
     * The cluster invalidator, sending invalidations to other cluster nodes.
     * <p>
     * {@code null} if there is no cluster.
     */
    private final DBSClusterInvalidator clusterInvalidator;

    /**
     * The queue of invalidations received from other connections, to be processed at pre-transaction time.
     * <p>
     * {@code null} if the repository is not transactional.
     */
    private final DBSInvalidationsQueue invalidationsQueue;

    /**
     * The propagator of invalidations to other connections.
     * <p>
     * {@code null} if the repository is not transactional.
     */
    private final DBSInvalidationsPropagator invalidationsPropagator;

    public DBSCachingConnection(DBSConnection connection, DBSCachingRepository repository) {
        this.connection = connection;
        this.repositoryName = repository.getName();
        // Init caches
        if (repository.supportsTransactions()) {
            // connection-local cache
            cache = repository.newCache(false);
            childCache = repository.newChildCache(false);
            writeClock = new AtomicLong();
        } else {
            // no transaction, use a repository-wide cache
            cache = repository.getCache();
            childCache = repository.getChildCache();
            writeClock = repository.getWriteClock();
        }
        // local invalidations
        invalidationsPropagator = repository.getInvalidationsPropagator();
        if (invalidationsPropagator == null) {
            invalidationsQueue = null;
        } else {
            invalidationsQueue = new DBSInvalidationsQueue("dbs-" + this);
            invalidationsPropagator.addQueue(invalidationsQueue);
        }
        // cluster invalidations
        clusterInvalidator = repository.getClusterInvalidator();
        // collected invalidations
        if (invalidationsPropagator == null && clusterInvalidator == null) {
            // no transactional backend and no cluster
            invalidations = null;
        } else {
            invalidations = new DBSInvalidations();
        }
    }

    @Override
    public void close() {
        connection.close();
        if (invalidationsPropagator != null) {
            invalidationsPropagator.removeQueue(invalidationsQueue);
        }
        if (cache != null) {
            // Clear caches
            cache.invalidateAll();
            childCache.invalidateAll();
        }
        // Send invalidations
        if (clusterInvalidator != null) {
            clusterInvalidator.sendInvalidations(new DBSInvalidations(true));
        }
    }

    @Override
    public void begin() {
        connection.begin();
        // if this thread is an async consumer processing a record that requires a causality marker, wait until this
        // node has locally applied the invalidations of the triggering transaction before draining, so this
        // transaction's first read sees the just-committed state instead of a stale cached one. On timeout we proceed
        // with a best-effort drained read.
        if (!waitForCausalityMarker(CausalityContext.getRequired(), WAIT_INVALIDATIONS_TIMEOUT)) {
            log.warn("Timed out after {} waiting for cache invalidation to be applied at transaction begin;"
                    + " proceeding, a read may return a stale document", WAIT_INVALIDATIONS_TIMEOUT);
        }
        processReceivedInvalidations();
        // publish this thread's current visibility floor (the highest invalidation offset this node has applied) as
        // the causality marker any record built during this transaction will carry; overwritten by commit() if this
        // transaction sends its own invalidations
        if (clusterInvalidator != null) {
            CausalityContext.putCurrent(markerSeen(clusterInvalidator.getLastConsumedOffset()));
        }
    }

    @Override
    public void commit() {
        connection.commit();
        sendInvalidationsToOthers();
        processReceivedInvalidations();
    }

    @Override
    public void rollback() {
        connection.rollback();
    }

    @Override
    public State readState(String id) {
        State state = cache.getIfPresent(id);
        if (state == null) {
            // snapshot the write clock BEFORE reading committed state, so a write concurrent with the read makes
            // putInCache drop the possibly-stale value instead of poisoning the shared cache
            long stamp = writeClock.get();
            state = connection.readState(id);
            if (state != null) {
                putInCache(state, stamp);
            }
        }
        return state;
    }

    @Override
    public State readPartialState(String id, Collection<String> keys) {
        // bypass caches, as the goal of this method is to not trash caches for one-shot reads
        return connection.readPartialState(id, keys);
    }

    @Override
    public List<State> readStates(List<String> ids) {
        ImmutableMap<String, State> statesMap = cache.getAllPresent(ids);
        List<String> idsToRetrieve = new ArrayList<>(ids);
        idsToRetrieve.removeAll(statesMap.keySet());
        // snapshot the write clock BEFORE reading committed state (see readState)
        long stamp = writeClock.get();
        // Read missing states from repository
        List<State> states = connection.readStates(idsToRetrieve);
        // Cache them
        states.forEach(state -> putInCache(state, stamp));
        // Add previous cached one
        states.addAll(statesMap.values());
        return states;
    }

    @Override
    public void createState(State state) {
        connection.createState(state);
        // don't cache new state, it is inefficient on mass import
    }

    @Override
    public void createStates(List<State> states) {
        connection.createStates(states);
        // don't cache new states, it is inefficient on mass import
    }

    @Override
    public void updateState(String id, StateDiff diff, ConditionalUpdates conditionalUpdates) {
        connection.updateState(id, diff, conditionalUpdates);
        invalidate(id);
    }

    @Override
    public void deleteStates(Set<String> ids) {
        connection.deleteStates(ids);
        invalidate(ids);
    }

    @Override
    public State readChildState(String parentId, String name, Set<String> ignored) {
        processReceivedInvalidations();

        String childCacheKey = computeChildCacheKey(parentId, name);
        String stateId = childCache.getIfPresent(childCacheKey);
        if (stateId != null) {
            State state = cache.getIfPresent(stateId);
            if (state != null) {
                // As we don't have invalidation for childCache we need to check if retrieved state is the right one
                // and not a previous document which was moved or renamed
                if (parentId.equals(state.get(KEY_PARENT_ID)) && name.equals(state.get(KEY_NAME))) {
                    return state;
                } else {
                    // We can invalidate the entry in cache as the document seemed to be moved or renamed
                    childCache.invalidate(childCacheKey);
                }
            }
        }
        // snapshot the write clock BEFORE reading committed state, so a write concurrent with the read makes
        // putInCache drop the possibly-stale value instead of poisoning the shared cache (see readState)
        long stamp = writeClock.get();
        State state = connection.readChildState(parentId, name, ignored);
        putInCache(state, stamp);
        return state;
    }

    /**
     * Puts a state read from the backend into the cache, then drops it again if a write happened during the read, so a
     * concurrent write is never masked by a stale repopulated entry (the read-repopulates-stale race). The state is
     * still returned to the caller; only the shared cache is protected.
     * <p>
     * Correctness relies on {@link #evictAndBumpWriteClock} evicting <em>before</em> bumping the clock, so a put that
     * lands after a concurrent eviction observes the moved clock and removes its entry.
     *
     * @param state the state to cache, may be {@code null}
     * @param readStamp the write clock snapshotted before the backend read
     */
    private void putInCache(State state, long readStamp) {
        if (state == null) {
            return;
        }
        String stateId = state.get(KEY_ID).toString();
        doPutInCache(stateId, state);
        long current = writeClock.get();
        if (current != readStamp) {
            // a write occurred during the read: drop both cache entries to avoid serving a stale value
            doEvictFromCache(stateId, state);
            log.debug("Write eviction detected between read and putInCache for id={}, dropping possibly "
                    + "stale cache entry (readStamp={}, writeClock={})", stateId, readStamp, current);
        }
    }

    private void doPutInCache(String stateId, State state) {
        cache.put(stateId, state);
        Object stateParentId = state.get(KEY_PARENT_ID);
        if (stateParentId != null) {
            childCache.put(computeChildCacheKey(stateParentId.toString(), state.get(KEY_NAME).toString()), stateId);
        }
    }

    private void doEvictFromCache(String stateId, State state) {
        cache.invalidate(stateId);
        Object stateParentId = state.get(KEY_PARENT_ID);
        if (stateParentId != null) {
            childCache.invalidate(computeChildCacheKey(stateParentId.toString(), state.get(KEY_NAME).toString()));
        }
    }

    private String computeChildCacheKey(String parentId, String name) {
        return parentId + '_' + name;
    }

    private void invalidate(String id) {
        invalidate(List.of(id));
    }

    private void invalidate(Collection<String> ids) {
        evictAndBumpWriteClock(ids);
        if (invalidations != null) {
            invalidations.addAll(ids);
        }
    }

    /** Evicts the given ids from the cache and bumps the write clock, closing the read-repopulates-stale race. */
    private void evictAndBumpWriteClock(Collection<String> ids) {
        // evict BEFORE bumping so a putInCache landing after this eviction observes the higher clock and drops its
        // entry
        cache.invalidateAll(ids);
        bumpWriteClock();
    }

    /** Bumps the write clock so in-flight reads that snapshotted an earlier value drop their put. */
    private void bumpWriteClock() {
        writeClock.incrementAndGet();
    }

    protected void sendInvalidationsToOthers() {
        if (invalidations != null && !invalidations.isEmpty()) {
            if (clusterInvalidator != null) {
                // record the invalidation publish offset as a causality marker so async work triggered by this
                // transaction can wait until this offset has been locally applied before its first read
                long offset = clusterInvalidator.sendInvalidationsAndGetOffset(invalidations);
                CausalityContext.putCurrent(markerTx(offset));
                // trace the published offset + ids so a WAIT-INVAL can be traced back to its EMIT (grep EMIT ->
                // RECEIVED -> DRAIN across nodes)
                log.trace("EMIT-OFFSET offset={} ids={}", () -> offset,
                        () -> invalidations.ids == null ? "all" : String.join(",", invalidations.ids));
            }
            if (invalidationsPropagator != null) {
                // send to other connections
                invalidationsPropagator.propagateInvalidations(invalidations, invalidationsQueue);
            }
            invalidations.clear();
        }
    }

    /**
     * Waits until this node has locally applied the invalidations up to the given causality marker. Skips the wait for
     * a blank marker, without a cluster invalidator, or for a marker from another repository. Note: a record holds a
     * single marker, so a multi-repository transaction only carries the last repository's marker; the others are left
     * without one and are not gated.
     */
    protected boolean waitForCausalityMarker(String marker, java.time.Duration timeout) {
        if (StringUtils.isBlank(marker) || clusterInvalidator == null) {
            return true;
        }
        // The marker carries the repository that produced it; its offset only constrains that repository's own
        // invalidation topic. A marker from another repository (a cross-repository transaction) is not our constraint.
        if (!repositoryName.equals(repositoryOf(marker))) {
            return true;
        }
        return clusterInvalidator.waitForConsumedOffset(offsetOf(marker), timeout);
    }

    /** Encodes the offset a transaction published as an opaque causality marker (repository + diagnostic prefix). */
    protected String markerTx(long offset) {
        return offset < 0 ? null : repositoryName + MARKER_REPOSITORY_SEP + MARKER_TX + offset;
    }

    /** Encodes the node's applied-offset floor as an opaque causality marker (repository + diagnostic prefix). */
    protected String markerSeen(long offset) {
        return offset < 0 ? null : repositoryName + MARKER_REPOSITORY_SEP + MARKER_SEEN + offset;
    }

    /** Decodes the repository a causality marker was produced by, or {@code null} if blank/untagged. */
    protected static String repositoryOf(String marker) {
        if (StringUtils.isBlank(marker)) {
            return null;
        }
        int sep = marker.indexOf(MARKER_REPOSITORY_SEP);
        return sep < 0 ? null : marker.substring(0, sep);
    }

    /**
     * Decodes a causality marker back to its offset, ignoring the repository and diagnostic prefixes, or {@code -1} if
     * blank/malformed.
     */
    protected static long offsetOf(String marker) {
        if (StringUtils.isBlank(marker)) {
            return -1L;
        }
        String value = marker.trim();
        // strip the repository segment, then the diagnostic prefix, keeping only the numeric offset
        int repoSep = value.indexOf(MARKER_REPOSITORY_SEP);
        if (repoSep >= 0) {
            value = value.substring(repoSep + 1);
        }
        int sep = value.indexOf(':');
        if (sep >= 0) {
            value = value.substring(sep + 1);
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /**
     * Drains the invalidations received from other connections and cluster nodes and evicts them from the cache.
     */
    protected void processReceivedInvalidations() {
        // serialize claim+apply against other drainers on the cache monitor: without it a drainer could claim ids from
        // the buffer, be descheduled before evicting, and another drainer find the buffer empty and never evict them.
        // This does NOT make the drain atomic against readers (lock-free getIfPresent/getAllPresent); that reader race
        // is handled by the write-clock guard in putInCache.
        synchronized (cache) {
            DBSInvalidations invals;
            // invalidations from other cluster nodes
            if (clusterInvalidator != null) {
                invals = clusterInvalidator.receiveInvalidations();
                // send cluster invalidations to all other connections
                if (invals != null && !invals.isEmpty() && invalidationsPropagator != null) {
                    invalidationsPropagator.propagateInvalidations(invals, invalidationsQueue);
                }
            } else {
                invals = null;
            }
            // invalidations from other connections
            if (invalidationsQueue != null) {
                DBSInvalidations inv = invalidationsQueue.getInvalidations();
                if (invals == null) {
                    invals = inv;
                } else {
                    invals.add(inv);
                }
            }
            // apply invalidations to the cache (connection-local or repository-wide)
            if (invals != null && !invals.isEmpty()) {
                if (invals.all) {
                    cache.invalidateAll();
                    // childCache is unguarded by the cache monitor on purpose: Guava's invalidateAll is thread-safe
                    childCache.invalidateAll();
                    // bump so any in-flight read that snapshotted an earlier clock drops its put
                    bumpWriteClock();
                } else if (invals.ids != null) {
                    evictAndBumpWriteClock(invals.ids);
                }
                DBSInvalidations drained = invals;
                log.trace("DRAIN invalidations all={} ids={}", () -> drained.all,
                        () -> drained.ids == null ? "" : String.join(",", drained.ids));
            }
        }
    }

    @Override
    public String getRootId() {
        return connection.getRootId();
    }

    @Override
    public String generateNewId() {
        return connection.generateNewId();
    }

    @Override
    public boolean hasChild(String parentId, String name, Set<String> ignored) {
        return connection.hasChild(parentId, name, ignored);
    }

    @Override
    public List<State> queryKeyValue(String key, Object value, Set<String> ignored) {
        return connection.queryKeyValue(key, value, ignored);
    }

    @Override
    public List<State> queryKeyValue(String key1, Object value1, String key2, Object value2, Set<String> ignored) {
        return connection.queryKeyValue(key1, value1, key2, value2, ignored);
    }

    @Override
    public Stream<State> getDescendants(String id, Set<String> keys) {
        return connection.getDescendants(id, keys);
    }

    @Override
    public Stream<State> getDescendants(String id, Set<String> keys, int limit) {
        return connection.getDescendants(id, keys, limit);
    }

    @Override
    public boolean queryKeyValuePresence(String key, String value, Set<String> ignored) {
        return connection.queryKeyValuePresence(key, value, ignored);
    }

    @Override
    public PartialList<Map<String, Serializable>> queryAndFetch(DBSExpressionEvaluator evaluator,
            OrderByClause orderByClause, boolean distinctDocuments, int limit, int offset, int countUpTo) {
        return connection.queryAndFetch(evaluator, orderByClause, distinctDocuments, limit, offset, countUpTo);
    }

    @Override
    public ScrollResult<String> scroll(DBSExpressionEvaluator evaluator, int batchSize, int keepAliveSeconds) {
        return connection.scroll(evaluator, batchSize, keepAliveSeconds);
    }

    @Override
    public ScrollResult<String> scroll(String scrollId) {
        return connection.scroll(scrollId);
    }

    @Override
    public Lock getLock(String id) {
        return connection.getLock(id);
    }

    @Override
    public Lock setLock(String id, Lock lock) {
        return connection.setLock(id, lock);
    }

    @Override
    public Lock removeLock(String id, String owner) {
        return connection.removeLock(id, owner);
    }

    @Override
    public List<State> queryKeyValueWithOperator(String key1, Object value1, String key2, DBSQueryOperator operator,
            Object value2, Set<String> ignored) {
        return connection.queryKeyValueWithOperator(key1, value1, key2, operator, value2, ignored);
    }

}
