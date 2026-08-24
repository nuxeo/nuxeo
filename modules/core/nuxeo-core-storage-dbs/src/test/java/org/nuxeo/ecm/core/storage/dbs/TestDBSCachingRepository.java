/*
 * (C) Copyright 2016-2025 Nuxeo (http://nuxeo.com/) and others.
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_ID;
import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_NAME;
import static org.nuxeo.ecm.core.storage.dbs.DBSDocument.KEY_PARENT_ID;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.ecm.core.storage.State;
import org.nuxeo.ecm.core.storage.State.StateDiff;
import org.nuxeo.runtime.cluster.ClusterFeature;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;

@RunWith(FeaturesRunner.class)
@Features(ClusterFeature.class)
public class TestDBSCachingRepository {

    private DBSCachingRepository repository;

    private DBSCachingConnection connection;

    private DBSConnection subConnection;

    @Before
    @SuppressWarnings("unchecked")
    public void before() {
        subConnection = mock(DBSConnection.class);
        when(subConnection.readState(any())).then(invocation -> newState(invocation.getArguments()[0].toString()));
        when(subConnection.readStates(anyList())).then(
                invocation -> ((List<String>) invocation.getArguments()[0]).stream().map(id -> {
                    State state = new State();
                    state.setSingle(KEY_ID, id);
                    return state;
                }).collect(Collectors.toList()));
        when(subConnection.readChildState(any(), any(), any())).then(invocation -> {
            Object parentId = invocation.getArguments()[0];
            Object name = invocation.getArguments()[1];
            State state = newState(parentId.toString() + "_" + name);
            state.setSingle(KEY_PARENT_ID, parentId);
            state.setSingle(KEY_NAME, name);
            return state;
        });
        DBSRepositoryDescriptor descriptor = newDBSRepositoryDescriptor();
        DBSRepository subRepository = mock(DBSRepository.class);
        when(subRepository.getName()).thenReturn("test");
        repository = new DBSCachingRepository(subRepository, descriptor);
        connection = new DBSCachingConnection(subConnection, repository);
    }

    @After
    public void after() {
        // Used to remove metrics
        repository.shutdown();
    }

    @Test
    public void testReadState() {
        String id = "ID";

        // First read - call sub repository
        State dbState = connection.readState(id);
        verify(subConnection, times(1)).readState(eq(id));

        // Second read - call cache
        State cachedState = connection.readState(id);
        verify(subConnection, times(1)).readState(eq(id));

        assertEquals(dbState, cachedState);
    }

    @Test
    public void testReadStates() {
        String id1 = "ID1";
        String id2 = "ID2";

        // First read - call sub repository
        List<State> dbStates = connection.readStates(Collections.singletonList(id1));
        verify(subConnection, times(1)).readStates(eq(Collections.singletonList(id1)));

        // Second read - call cache for id1 and repository for id2
        List<State> cachedStates = connection.readStates(Arrays.asList(id1, id2));
        verify(subConnection, times(1)).readStates(eq(Collections.singletonList(id2)));

        assertEquals(1, dbStates.size());
        assertEquals(2, cachedStates.size());
        assertTrue(cachedStates.contains(dbStates.getFirst()));
    }

    @Test
    public void testUpdateState() {
        String id = "ID";

        // First add a state in cache
        connection.readState(id);
        connection.readState(id);
        verify(subConnection, times(1)).readState(eq(id));

        // Second update this state
        connection.updateState(id, mock(StateDiff.class), null);
        verify(subConnection, times(1)).updateState(eq(id), any(), any());

        // Check state is no longer in cache
        connection.readState(id);
        verify(subConnection, times(2)).readState(eq(id));
    }

    @Test
    public void testDeleteStates() {
        String id = "ID";

        // First add a state in cache
        connection.readState(id);
        connection.readState(id);
        verify(subConnection, times(1)).readState(eq(id));

        // Second delete this state
        connection.deleteStates(Collections.singleton(id));
        verify(subConnection, times(1)).deleteStates(eq(Collections.singleton(id)));

        // Check state is no longer in cache
        connection.readState(id);
        verify(subConnection, times(2)).readState(eq(id));
    }

    @Test
    public void testReadChildState() {
        String parentId = "PARENT-ID";
        String name = "NAME";
        String id = parentId + "_" + name;

        // First read - call sub repository
        State dbState = connection.readChildState(parentId, name, Collections.emptySet());
        verify(subConnection, times(1)).readChildState(eq(parentId), eq(name), any());

        // Second read - call cache
        State cachedState = connection.readChildState(parentId, name, Collections.emptySet());
        verify(subConnection, times(1)).readChildState(eq(parentId), eq(name), any());

        assertEquals(dbState, cachedState);

        // Third read cached state from cache with readState
        cachedState = connection.readState(id);
        assertEquals(dbState, cachedState);
    }

    // Investigation aids, NOT a validation of the fix nor a proof the cache can be corrupted. The DBS cache
    // (MongoDB) returns the *same* State instance on a hit, without deep copy. The next two tests only show
    // that shared-instance behaviour: an in-place mutation is visible to another holder. We could not
    // reproduce an actual corruption through the higher-level API. The real regression coverage is the last
    // test (testConcurrentReadDoesNotRepopulateStaleAfterInvalidate). See NXP-33853.

    private static final String TITLE = "dc:title";

    private static final String DESC = "dc:description";

    /** A cache hit hands out the very same State instance, not a copy. */
    @Test
    public void testCacheReturnsSharedInstance() {
        String id = "ID";
        State first = connection.readState(id);
        State second = connection.readState(id);
        // only one repository read: the second came from the cache
        verify(subConnection, times(1)).readState(eq(id));
        // and it is the exact same object, shared across callers/threads
        assertSame("cache must be returning the shared instance for this hazard to exist", first, second);
    }

    /**
     * Reader-sees-later-mutation hazard, deterministic version of the scenario:
     * <ul>
     * <li>t2 reads the doc and observes title = v1;</li>
     * <li>another caller mutates the *same* cached State in place to v2 (title + description);</li>
     * <li>t2, still holding its reference, now observes the v2 description it never should have seen.</li>
     * </ul>
     * This proves the cache exposes shared mutable state: a snapshot taken field-by-field across such a mutation is
     * internally inconsistent (title from one version, another field from another) - exactly the mixed
     * dc:title/ecm:sys_change_token payload captured on the benchmark cluster.
     */
    @Test
    public void testReaderSeesInPlaceMutationOfSharedState() {
        String id = "ID";
        // first read populates the cache; seed v1 on the shared cached instance
        State v1 = connection.readState(id);
        v1.setSingle(TITLE, "title-v1");
        v1.setSingle(DESC, "desc-v1");

        // t2 reads the shared cached instance and observes v1
        State readerView = connection.readState(id);
        assertSame(v1, readerView);
        assertEquals("title-v1", readerView.get(TITLE));

        // another caller mutates the SAME cached instance in place to v2 (as an in-place writer would)
        State cached = connection.readState(id);
        assertSame(readerView, cached);
        cached.setSingle(TITLE, "title-v2");
        cached.setSingle(DESC, "desc-v2");

        // t2 never re-read, yet its own reference now reflects v2: shared mutable state leaked across readers
        assertEquals("reader observed a mutation it never asked for", "title-v2", readerView.get(TITLE));
        assertEquals("desc-v2", readerView.get(DESC));
    }

    /**
     * Read-repopulates-stale race, deterministic version. A concurrent reader (t1) reads V1 from the repository
     * <em>before</em> a committing update (t2) writes V2 and evicts the cache; t1's {@code putInCache(V1)} then lands
     * <em>after</em> t2's eviction, so the stale V1 sticks in the shared cache and every later reader (e.g. the async
     * indexing loader) reads it.
     * <p>
     * The interleaving is forced with two latches so no thread-timing luck is needed:
     * <ol>
     * <li>t1 enters {@code readState}, misses the cache, and blocks inside the repository read holding V1;</li>
     * <li>t2 runs {@code updateState} (writes V2 + evicts the cache) to completion;</li>
     * <li>t1 is released and finishes its {@code putInCache(V1)}.</li>
     * </ol>
     * With the generation guard, t1 must detect that an invalidation happened since it started reading and must
     * <em>not</em> repopulate the cache with V1; the next read must then miss and load fresh V2. Without the guard the
     * assertion fails: the cache serves the stale V1.
     */
    @Test
    public void testConcurrentReadDoesNotRepopulateStaleAfterInvalidate() throws InterruptedException {
        String id = "ID";

        CountDownLatch readerHoldsV1 = new CountDownLatch(1);
        CountDownLatch updateDone = new CountDownLatch(1);
        AtomicReference<String> title = new AtomicReference<>("title-v1");

        // the repository serves V1 while t1 holds it (blocked until the update evicts), then V2 afterwards; t1's
        // read blocks until t2 has committed V2 and evicted the cache to force the put-after-evict interleaving
        doAnswer(invocation -> {
            State state = newState(id);
            state.setSingle(TITLE, title.get());
            if (readerHoldsV1.getCount() > 0) {
                readerHoldsV1.countDown();
                await(updateDone);
            }
            return state;
        }).when(subConnection).readState(eq(id));

        Thread t1 = new Thread(() -> connection.readState(id));
        t1.start();

        // wait until t1 is inside the repository read holding V1, then commit V2 and evict
        readerHoldsV1.await();
        title.set("title-v2");
        connection.updateState(id, mock(StateDiff.class), null);
        updateDone.countDown();

        t1.join();

        // next reader must NOT see the stale V1: t1's putInCache must have been denied by the generation guard,
        // so this read misses the cache and reloads fresh V2 from the repository
        State afterRace = connection.readState(id);
        assertEquals("stale V1 repopulated the cache after the invalidate (read-repopulates-stale race)", "title-v2",
                afterRace.get(TITLE));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private State newState(String id) {
        State state = new State();
        state.setSingle(KEY_ID, id);
        return state;
    }

    // A causality marker carries the repository that produced it plus the invalidation offset, so a marker from
    // another repository can be told apart and is not this repository's constraint. See NXP-33853.
    @Test
    public void testCausalityMarkerIsRepositoryScoped() {
        // markers this connection produces carry its repository name and decode back to their offset
        assertEquals("test|s:42", connection.markerSeen(42L));
        assertEquals("test|t:7", connection.markerTx(7L));
        assertEquals(42L, DBSCachingConnection.offsetOf("test|s:42"));
        assertEquals("test", DBSCachingConnection.repositoryOf("test|s:42"));

        // a marker produced by another repository is recognized as foreign (the gate skips the wait for those)
        assertEquals("other", DBSCachingConnection.repositoryOf("other|s:99"));
        assertEquals(99L, DBSCachingConnection.offsetOf("other|s:99"));

        // negative offset yields no marker; blank/untagged markers decode safely
        assertNull(connection.markerSeen(-1L));
        assertNull(DBSCachingConnection.repositoryOf("s:5"));
        assertEquals(-1L, DBSCachingConnection.offsetOf(""));
    }

    private DBSRepositoryDescriptor newDBSRepositoryDescriptor() {
        DBSRepositoryDescriptor descriptor = new DBSRepositoryDescriptor();
        descriptor.setCacheEnabled(true);
        descriptor.cacheTTL = 10L;
        descriptor.cacheMaxSize = 1000L;
        descriptor.cacheConcurrencyLevel = 1000;
        return descriptor;
    }

}
