/*
 * (C) Copyright 2019-2025 Nuxeo (http://nuxeo.com/) and others.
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

import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.common.utils.ByteSize;
import org.nuxeo.common.utils.DurationUtils;
import org.nuxeo.lib.stream.computation.Record;
import org.nuxeo.lib.stream.computation.RecordFilter;
import org.nuxeo.lib.stream.log.LogOffset;

/**
 * Base for filter that saves long record's value in an alternate storage. The record is then marked with an internal
 * flag and contains an empty value.
 *
 * @since 11.1
 */
public abstract class BaseOverflowRecordFilter implements RecordFilter {
    private static final Logger log = LogManager.getLogger(BaseOverflowRecordFilter.class);

    public static final String STORE_NAME_OPTION = "storeName";

    public static final String DEFAULT_STORE_NAME = "default";

    public static final String STORE_TTL_OPTION = "storeTTL";

    public static final String DEFAULT_STORE_TTL = "1h";

    public static final String THRESHOLD_SIZE_OPTION = "thresholdSize";

    /**
     * Maximum size allowed for a record in Kafka is 1MiB, take a bit less to leave room for metadata.
     * 
     * @since 2025.11
     */
    public static final ByteSize DEFAULT_THRESHOLD_BYTE_SIZE = ByteSize.ofKibibytes(976);

    /** @deprecated since 2025.11, use {@link #DEFAULT_THRESHOLD_BYTE_SIZE} instead */
    @Deprecated(since = "2025.11", forRemoval = true)
    public static final int DEFAULT_THRESHOLD_SIZE = (int) DEFAULT_THRESHOLD_BYTE_SIZE.toBytes();

    public static final String PREFIX_OPTION = "prefix";

    public static final String DEFAULT_PREFIX = "bigRecord:";

    protected String prefix;

    protected int thresholdSize;

    protected Duration storeTTL;

    protected String storeName;

    /**
     * Sets the value associated to the key.
     */
    protected abstract void storeValue(String key, byte[] data);

    /**
     * Fetches a value previously stored by {@link #storeValue(String, byte[])}
     *
     * @return the value, or {@code null} if there is no value
     */
    protected abstract byte[] fetchValue(String key);

    @Override
    public void init(Map<String, String> options) {
        storeName = options.getOrDefault(STORE_NAME_OPTION, DEFAULT_STORE_NAME);
        prefix = options.getOrDefault(PREFIX_OPTION, DEFAULT_PREFIX);
        thresholdSize = retrieveThresholdSize(options);
        storeTTL = DurationUtils.parse(options.getOrDefault(STORE_TTL_OPTION, DEFAULT_STORE_TTL));
    }

    protected int retrieveThresholdSize(Map<String, String> options) {
        ByteSize byteSize = DEFAULT_THRESHOLD_BYTE_SIZE;
        String valueAsString = options.get(THRESHOLD_SIZE_OPTION);
        if (StringUtils.isNotBlank(valueAsString)) {
            try {
                byteSize = ByteSize.parse(valueAsString);
            } catch (NumberFormatException e) {
                log.error("Invalid byte size for RecordFilter option: {}", valueAsString, e);
            }
        }
        return (int) byteSize.toBytes();
    }

    /** @deprecated since 2025.11, not used anymore */
    @Deprecated(since = "2025.11", forRemoval = true)
    protected int parseIntOrDefault(String valueAsString, int defaultValue) {
        if (StringUtils.isEmpty(valueAsString)) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(valueAsString);
        } catch (NumberFormatException e) {
            log.error("Invalid number for RecordFilter option: " + valueAsString, e);
            return defaultValue;
        }
    }

    @Override
    public Record beforeAppend(Record record) {
        if (record.getData().length <= getThresholdSize()) {
            return record;
        }
        if (log.isWarnEnabled()) {
            log.warn(String.format("Record: %s overflow value of size: %d", record.getKey(), record.getData().length));
        }
        EnumSet<Record.Flag> flags = EnumSet.copyOf(record.getFlags());
        flags.add(Record.Flag.EXTERNAL_VALUE);
        storeValue(getUniqRecordKey(record), record.getData());
        Record overflow = new Record(record.getKey(), null, record.getWatermark(), flags);
        // the Record constructor captures the current thread's marker, not the record's one
        overflow.setCausalityMarker(record.getCausalityMarker());
        return overflow;
    }

    protected String getUniqRecordKey(Record record) {
        // this is needed to support different records using an identical key
        return String.format("%s:%d", record.getKey(), record.getWatermark());
    }

    @Override
    public Record afterRead(Record record, LogOffset offset) {
        if (record.getFlags().contains(Record.Flag.EXTERNAL_VALUE) && record.getData().length == 0) {
            byte[] value = fetchValue(getUniqRecordKey(record));
            if (log.isDebugEnabled()) {
                log.debug(String.format("Record: %s retrieve value of size: %d", record.getKey(),
                        record.getData().length));
            }
            if (value == null || value.length == 0) {
                log.error(String.format("Record %s offset %s value not found, the record is lost, skipping",
                        record.toString(), offset));
                return null;
            }
            EnumSet<Record.Flag> flags = record.getFlags();
            flags.remove(Record.Flag.EXTERNAL_VALUE);
            Record restored = new Record(record.getKey(), value, record.getWatermark(), flags);
            // the Record constructor captures the current thread's marker, not the record's one
            restored.setCausalityMarker(record.getCausalityMarker());
            return restored;
        }
        return record;
    }

    public int getThresholdSize() {
        return thresholdSize;
    }

    public void setThresholdSize(int thresholdSize) {
        this.thresholdSize = thresholdSize;
    }

    public String getStoreName() {
        return storeName;
    }

    public void setStoreName(String storeName) {
        this.storeName = storeName;
    }

    public Duration getStoreTTL() {
        return storeTTL;
    }

    public void setStoreTTL(Duration storeTTL) {
        this.storeTTL = storeTTL;
    }

    public String getPrefix() {
        return prefix;
    }

    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }

    protected String getPrefixedKey(String recordKey) {
        return getPrefix() + recordKey;
    }
}
