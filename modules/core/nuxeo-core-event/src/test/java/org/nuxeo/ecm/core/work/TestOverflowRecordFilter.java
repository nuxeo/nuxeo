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
package org.nuxeo.ecm.core.work;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;
import org.nuxeo.lib.stream.computation.Record;

/**
 * Verifies that the overflow filter restores the whole record across the store/fetch round trip. The {@link Record}
 * constructor recaptures the current thread's causality marker, so the filter must copy back the marker carried by the
 * record; {@link Record#equals} ignores that marker and cannot detect its loss, hence the explicit assertion.
 *
 * @since 2025.25
 */
public class TestOverflowRecordFilter {

    /** In-memory overflow filter, storing values in a map instead of an external store. */
    protected static class MemOverflowRecordFilter extends BaseOverflowRecordFilter {

        protected final Map<String, byte[]> store = new HashMap<>();

        @Override
        protected void storeValue(String key, byte[] data) {
            store.put(key, data);
        }

        @Override
        protected byte[] fetchValue(String key) {
            return store.get(key);
        }
    }

    @Test
    public void testOverflowRestoresRecord() {
        MemOverflowRecordFilter filter = new MemOverflowRecordFilter();
        filter.init(Map.of(BaseOverflowRecordFilter.THRESHOLD_SIZE_OPTION, "1K"));

        // a value larger than the threshold so the record overflows to the store
        byte[] data = new String(new char[4_000]).replace('\0', 'X').getBytes(UTF_8);
        Record record = new Record("key", data, 123L, EnumSet.of(Record.Flag.COMMIT, Record.Flag.USER1));
        record.setCausalityMarker("t:42");

        // beforeAppend externalizes the value, afterRead restores it
        Record overflow = filter.beforeAppend(record);
        assertTrue(overflow.getFlags().contains(Record.Flag.EXTERNAL_VALUE));
        Record restored = filter.afterRead(overflow, null);

        // the restored record is identical to the original, including the marker Record.equals does not compare
        assertRecordEquals(record, restored);
    }

    protected void assertRecordEquals(Record expected, Record actual) {
        assertEquals(expected.getKey(), actual.getKey());
        assertEquals(expected.getWatermark(), actual.getWatermark());
        assertEquals(expected.getFlags(), actual.getFlags());
        assertArrayEquals(expected.getData(), actual.getData());
        // marker is excluded from Record.equals, asserted explicitly
        assertEquals(expected.getCausalityMarker(), actual.getCausalityMarker());
    }
}
