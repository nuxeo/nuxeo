/*
 * (C) Copyright 2024 Nuxeo (http://nuxeo.com/) and others.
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
 *     bdelbosc
 */
package org.nuxeo.ecm.core.search;

import static org.awaitility.Awaitility.await;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.Duration;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.ecm.core.api.CoreSession;
import org.nuxeo.ecm.core.bulk.CoreBulkFeature;
import org.nuxeo.ecm.core.event.CoreEventFeature;
import org.nuxeo.ecm.core.search.index.commands.ThreadLocalIndexingCommandsStacker;
import org.nuxeo.runtime.api.Framework;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;
import org.nuxeo.runtime.test.runner.RunnerFeature;
import org.nuxeo.runtime.test.runner.TransactionalFeature;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * @since 2025.0
 */
@Deploy("org.nuxeo.ecm.core.search")
@Deploy("org.nuxeo.ecm.core.search.test")
@Features({ CoreBulkFeature.class, CoreEventFeature.class })
public class BaseCoreSearchFeature implements RunnerFeature {

    private static final Logger log = LogManager.getLogger(BaseCoreSearchFeature.class);

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public void initialize(FeaturesRunner runner) {
        runner.getFeature(TransactionalFeature.class).addWaiter(this::awaitIndexing);
        // make sure we are refreshing sync
        ThreadLocalIndexingCommandsStacker.useSyncIndexing.set(true);
    }

    protected boolean awaitIndexing(Duration duration) throws InterruptedException {
        boolean await = Framework.getService(SearchIndexingService.class).await(duration);
        if (await) {
            forceRefresh();
        }
        return await;
    }

    // --------------
    // Helper methods
    // --------------

    public static void forceRefresh() {
        var searchService = Framework.getService(SearchService.class);
        searchService.getRepositoryNames()
                     .stream()
                     .map(searchService::getDefaultIndexName)
                     .map(searchService::getSearchIndex)
                     .forEach(Framework.getService(SearchIndexingService.class)::refresh);
    }

    public static void assertNotIndexed(String documentId) {
        assertNotIndexed(Framework.getService(SearchService.class).getDefaultIndexName(), documentId);
    }

    public static void assertNotIndexed(String index, String documentId) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        String doc = client.getDocument(searchIndex.index(), documentId);
        if (doc != null) {
            log.warn("Failure doc is not null, try to wait a bit before checking again");
            await("need to wait more").atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                var d = client.getDocument(searchIndex.index(), documentId);
                assertNull("Doc: " + documentId + " found in index: " + searchIndex + ", version in index:\n"
                        + formatJson(d), d);
            });
        }
    }

    /**
     * Asserts the document was not reindexed with a <em>strictly higher</em> revision than {@code referenceVersion}.
     * <p>
     * Limitation: index versioning uses {@code external_gte}, so a same-token reindex (path/ancestor denormalization
     * does not bump the token) is accepted and leaves {@code _version == referenceVersion}, which this assertion still
     * passes. It therefore proves "no newer revision was indexed", not "no indexing happened at all". For the latter,
     * assert on an observable side effect of the payload instead.
     */
    public static void assertIndexedBefore(String documentId, long referenceVersion) {
        assertIndexedBefore(Framework.getService(SearchService.class).getDefaultIndexName(), documentId,
                referenceVersion);
    }

    public static void assertIndexedBefore(String index, String documentId, long referenceVersion) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        Long version = client.getDocumentVersion(searchIndex.index(), documentId);
        assertNotNull("Doc: " + documentId + " not found in index: " + searchIndex, version);
        if (referenceVersion < version) {
            fail("Doc: " + documentId + " was reindexed after the reference version on: " + searchIndex
                    + ", reference version: " + referenceVersion + ", version in index:\n"
                    + formatJson(client.getDocument(searchIndex.index(), documentId)));
        }
    }

    public static void assertIndexedSince(String documentId, long referenceVersion) {
        assertIndexedSince(Framework.getService(SearchService.class).getDefaultIndexName(), documentId,
                referenceVersion);
    }

    public static void assertIndexedSince(String index, String documentId, long referenceVersion) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        Long version = client.getDocumentVersion(searchIndex.index(), documentId);
        assertNotNull("Doc: " + documentId + " not found in index: " + searchIndex, version);
        if (referenceVersion > version) {
            fail("Doc: " + documentId + " in index is older than the reference version on: " + searchIndex
                    + ", reference version: " + referenceVersion + ", version in index:\n"
                    + formatJson(client.getDocument(searchIndex.index(), documentId)));
        }
    }

    /**
     * Returns the current external {@code _version} of an indexed document, as a reference for
     * {@link #assertIndexedSince} / {@link #assertIndexedBefore}. Index versions are monotonic non-decreasing across
     * indexings, so comparing later indexings against a captured version is version-scheme-agnostic. Returns {@code 0}
     * when not indexed.
     */
    public static long indexedVersion(String documentId) {
        return indexedVersion(Framework.getService(SearchService.class).getDefaultIndexName(), documentId);
    }

    public static long indexedVersion(String index, String documentId) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        Long version = client.getDocumentVersion(searchIndex.index(), documentId);
        return version == null ? 0L : version;
    }

    public static void assertIndexedContains(String documentId, String match) {
        assertIndexedContains(Framework.getService(SearchService.class).getDefaultIndexName(), documentId, match);
    }

    public static void assertIndexedContains(String index, String documentId, String match) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        String doc = client.getDocument(searchIndex.index(), documentId);
        assertNotNull("Doc: " + documentId + " not found in index: " + searchIndex, doc);
        assertTrue("Match for: \"" + match + "\" in doc:\n" + formatJson(doc), doc.contains(match));
    }

    public static void assertIndexedNotContains(String documentId, String match) {
        assertIndexedNotContains(Framework.getService(SearchService.class).getDefaultIndexName(), documentId, match);
    }

    public static void assertIndexedNotContains(String index, String documentId, String match) {
        var searchIndex = Framework.getService(SearchService.class).getSearchIndex(index);
        SearchClient client = Framework.getService(SearchIndexingService.class).getClient(searchIndex.client());
        String doc = client.getDocument(searchIndex.index(), documentId);
        assertNotNull("Doc: " + documentId + " not found in index: " + searchIndex, doc);
        assertFalse("Match for: \"" + match + "\" in doc:\n" + formatJson(doc), doc.contains(match));
    }

    protected static String formatJson(String doc) {
        try {
            return MAPPER.readTree(doc).toPrettyString();
        } catch (IllegalArgumentException | JsonProcessingException e) {
            return doc;
        }
    }

    public static SearchQuery newSearchQuery(CoreSession session, String nxql) {
        return SearchQuery.builder(nxql, session).limit(1_000).build();
    }
}
