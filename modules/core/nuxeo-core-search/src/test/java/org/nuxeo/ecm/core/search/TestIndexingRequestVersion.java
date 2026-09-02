/*
 * (C) Copyright 2026 Nuxeo (http://nuxeo.com/) and others.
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.nuxeo.ecm.core.search.IndexingRequest.NO_VERSION;
import static org.nuxeo.ecm.core.search.IndexingRequest.VERSION_BASE;
import static org.nuxeo.ecm.core.search.IndexingRequest.computeVersion;

import org.junit.Test;

/**
 * Unit tests for the revision-monotonic OpenSearch {@code _version} formula.
 *
 * @since 2025.25
 */
public class TestIndexingRequestVersion {

    @Test
    public void testNullTokenFallsBack() {
        assertEquals(NO_VERSION, computeVersion(null));
    }

    @Test
    public void testAboveLegacyTimestampSpace() {
        // legacy versions are µs timestamps (~1.79e15 in 2026); every token-derived version must exceed them so a doc
        // still carrying an old timestamp _version is accepted on its first new write (no reindex).
        long legacyMax = 1_900_000_000_000_000L; // ~year 2030 in µs, above current wall-clock µs
        assertTrue(computeVersion(0L) > legacyMax);
    }

    @Test
    public void testTokenIsMonotonic() {
        // a higher revision always yields a higher version, regardless of stamp order
        assertTrue(computeVersion(6L) > computeVersion(5L));
    }

    @Test
    public void testFormula() {
        long token = 6L;
        assertEquals(VERSION_BASE + token, computeVersion(token));
    }

    @Test
    public void testNoOverflowForRealisticTokens() {
        long hot = 1_000_000_000L; // 1 billion writes
        long v = computeVersion(hot);
        assertTrue("must not overflow to negative", v > 0);
        assertTrue(v > VERSION_BASE);
    }
}
