/*
 * (C) Copyright 2017 Nuxeo SA (http://nuxeo.com/) and others.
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
package org.nuxeo.runtime.pubsub;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.lib.stream.codec.Codec;
import org.nuxeo.lib.stream.computation.Record;
import org.nuxeo.lib.stream.log.LogAppender;
import org.nuxeo.lib.stream.log.LogOffset;
import org.nuxeo.lib.stream.log.LogRecord;
import org.nuxeo.lib.stream.log.LogTailer;
import org.nuxeo.lib.stream.log.Name;
import org.nuxeo.runtime.api.Framework;
import org.nuxeo.runtime.cluster.ClusterService;
import org.nuxeo.runtime.codec.CodecService;
import org.nuxeo.runtime.stream.StreamService;

/**
 * A Pub/Sub provider based on Nuxeo Stream.
 *
 * @since 10.1
 */
public class StreamPubSubProvider extends AbstractPubSubProvider {

    private static final Logger log = LogManager.getLogger(StreamPubSubProvider.class);

    public static final String GROUP_PREFIX = "pubsub/pubSub-";

    protected static final String LOG_CONFIG_OPT = "logConfig";

    protected static final String DEFAULT_LOG_CONFIG = "default";

    protected static final String LOG_NAME_OPT = "logName";

    protected static final String CODEC_OPT = "codec";

    protected static final String DEFAULT_CODEC = "avroBinary";

    protected static final Random RANDOM = new Random(); // NOSONAR (doesn't need cryptographic strength)

    /** Poll interval while waiting for the consumed offset to reach a target. */
    protected static final Duration WAIT_POLL_INTERVAL = Duration.ofMillis(1);

    protected String logConfig;

    protected Name logName;

    protected LogAppender<Record> appender;

    protected Thread thread;

    protected Codec<Record> codec;

    protected String nodeId;

    /**
     * Highest offset delivered to local subscribers, tracked per topic. Each topic uses its name as the partition key,
     * so a topic's messages land on a single partition and their offsets are totally ordered; a per-topic monotonic
     * value is sufficient. Used by {@link #waitForConsumedOffset} so a consumer can ensure it has applied a topic's
     * messages up to a producer-provided offset before reading.
     */
    protected final Map<String, AtomicLong> lastConsumedOffsetByTopic = new ConcurrentHashMap<>();

    @Override
    public void initialize(Map<String, String> options, Map<String, List<BiConsumer<String, byte[]>>> subscribers) {
        log.debug("Initializing");
        super.initialize(options, subscribers);
        logConfig = options.getOrDefault(LOG_CONFIG_OPT, DEFAULT_LOG_CONFIG);
        logName = Name.ofUrn(options.get(LOG_NAME_OPT));
        String codecName = options.getOrDefault(CODEC_OPT, DEFAULT_CODEC);
        CodecService codecService = Framework.getService(CodecService.class);
        codec = codecService.getCodec(codecName, Record.class);
        appender = Framework.getService(StreamService.class).getLogManager(logConfig).getAppender(logName, codec);
        nodeId = Framework.getService(ClusterService.class).getNodeId();
        startConsumerThread();
        log.debug("Initialized");
    }

    protected void startConsumerThread() {
        Subscriber subscriber = new Subscriber();
        thread = new Thread(subscriber, "Nuxeo-PubSub-Stream");
        thread.setUncaughtExceptionHandler((t, e) -> log.error("Uncaught error on thread: {}", t.getName(), e));
        thread.setPriority(Thread.NORM_PRIORITY);
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void publish(String topic, byte[] message) {
        appender.append(topic, Record.of(topic, message));
    }

    @Override
    public long publishAndGetOffset(String topic, byte[] message) {
        LogOffset offset = appender.append(topic, Record.of(topic, message));
        return offset == null ? NO_OFFSET : offset.offset();
    }

    @Override
    public long getLastConsumedOffset(String topic) {
        AtomicLong consumed = lastConsumedOffsetByTopic.get(topic);
        return consumed == null ? NO_OFFSET : consumed.get();
    }

    @Override
    public boolean waitForConsumedOffset(String topic, long offset, Duration timeout) {
        AtomicLong consumed = lastConsumedOffsetByTopic.computeIfAbsent(topic, k -> new AtomicLong(NO_OFFSET));
        long current = consumed.get();
        if (offset < 0 || current >= offset) {
            // already consumed before the read, no wait needed (the common fast path)
            log.trace("WAIT-INVAL not-needed topic={} offset={} lastConsumed={}", topic, offset, current);
            return true;
        }
        // the read reached the gate before the message was consumed: this is the desync window, the wait below closes
        // it
        long startNanos = System.nanoTime();
        long deadline = startNanos + timeout.toNanos();
        while (consumed.get() < offset) {
            if (System.nanoTime() >= deadline) {
                boolean reached = consumed.get() >= offset;
                log.warn("WAIT-INVAL TIMEOUT topic={} offset={} lastConsumed={} waitedMs={} reached={}", topic, offset,
                        consumed.get(), (System.nanoTime() - startNanos) / 1_000_000, reached);
                return reached;
            }
            try {
                Thread.sleep(WAIT_POLL_INTERVAL.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return consumed.get() >= offset;
            }
        }
        log.trace("WAIT-INVAL blocked-then-reached topic={} offset={} lastConsumed={} waitedMicros={}", topic, offset,
                consumed.get(), (System.nanoTime() - startNanos) / 1_000);
        return true;
    }

    @Override
    public void close() {
        appender = null;
        if (thread != null) {
            thread.interrupt();
            thread = null;
            log.debug("Closed");
        }
    }

    public class Subscriber implements Runnable {

        @Override
        public void run() {
            // using different group name enable fan out
            Name group = Name.ofUrn(GROUP_PREFIX + nodeId);
            log.debug("Starting subscriber thread with group: {}", group);
            try (LogTailer<Record> tailer = Framework.getService(StreamService.class)
                                                     .getLogManager(logConfig)
                                                     .createTailer(group, logName, codec)) {
                // Only interested in new messages
                tailer.toEnd();
                for (;;) {
                    try {
                        LogRecord<Record> logRecord = tailer.read(Duration.ofSeconds(5));
                        if (logRecord == null) {
                            continue;
                        }
                        Record record = logRecord.message();
                        String topic = record.getKey();
                        localPublish(topic, record.getData());
                        // advance the per-topic consumed offset only AFTER local delivery, so a waiter that observes
                        // offset N is guaranteed the corresponding message has been handed to subscribers
                        long consumed = logRecord.offset().offset();
                        lastConsumedOffsetByTopic.computeIfAbsent(topic, k -> new AtomicLong(NO_OFFSET)).set(consumed);
                        log.trace("CONSUMED-OFFSET topic={} offset={}", topic, consumed);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        log.debug("Subscriber thread interrupted, exiting");
                        return;
                    }
                }
            }

        }
    }

}
