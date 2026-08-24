/*
 * (C) Copyright 2017 Nuxeo (http://nuxeo.com/) and others.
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
 *     Florent Guillaume
 */
package org.nuxeo.runtime.pubsub;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * The SPI of a Publish/Subscribe implementation of the {@link PubSubService}.
 *
 * @since 9.1
 */
public interface PubSubProvider {

    /**
     * Offset value returned by providers that do not expose a positional offset for their messages.
     *
     * @since 2025.25
     */
    long NO_OFFSET = -1L;

    /**
     * Initializes the resources for this provider and registers the local subscribers map.
     * <p>
     * The options are taken from the {@link PubSubProviderDescriptor}.
     * <p>
     * The subscribers map structure is thread-safe. The implementation must not modify the subscribers map in any way.
     */
    void initialize(Map<String, String> options, Map<String, List<BiConsumer<String, byte[]>>> subscribers);

    /**
     * Frees the resources.
     */
    void close();

    /**
     * Publishes a message to the given topic.
     *
     * @param topic the topic
     * @param message the message
     */
    void publish(String topic, byte[] message);

    /**
     * Publishes a message to the given topic and returns the offset at which it was appended, or {@link #NO_OFFSET} if
     * this provider does not expose positional offsets.
     *
     * @since 2025.25
     */
    default long publishAndGetOffset(String topic, byte[] message) {
        publish(topic, message);
        return NO_OFFSET;
    }

    /**
     * Returns the highest offset this node has consumed for the given topic, or {@link #NO_OFFSET} if this provider
     * does not track consumed offsets. Offsets are tracked per topic because each topic uses its name as the partition
     * key, so its messages land on a single partition and their offsets are totally ordered.
     *
     * @since 2025.25
     */
    default long getLastConsumedOffset(String topic) {
        return NO_OFFSET;
    }

    /**
     * Waits until this node has consumed the given topic up to at least the given offset, or the timeout elapses.
     *
     * @param topic the topic to wait on
     * @param offset the offset to wait for; a value {@code < 0} returns immediately
     * @param timeout the maximum time to wait
     * @return {@code true} if the offset has been reached, {@code false} on timeout
     * @since 2025.25
     */
    default boolean waitForConsumedOffset(String topic, long offset, Duration timeout) {
        return true;
    }

}
