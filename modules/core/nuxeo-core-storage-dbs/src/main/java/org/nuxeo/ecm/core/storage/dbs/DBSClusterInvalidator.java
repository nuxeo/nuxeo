/*
 * (C) Copyright 2006-2011 Nuxeo SA (http://nuxeo.com/) and others.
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

package org.nuxeo.ecm.core.storage.dbs;

import java.time.Duration;

import org.nuxeo.ecm.core.storage.ClusterInvalidator;

/**
 * Encapsulates cluster node DBS invalidations management.
 * <p>
 * There is one cluster invalidator per cluster node (repository).
 *
 * @since 8.10
 */
public interface DBSClusterInvalidator extends ClusterInvalidator<DBSInvalidations> {

    /** Offset value meaning "no positional offset available". @since 2025.25 */
    long NO_OFFSET = -1L;

    /**
     * Initializes the cluster invalidator.
     *
     * @param nodeId the cluster node id
     * @param repositoryName the repository name
     */
    void initialize(String nodeId, String repositoryName);

    /**
     * Sends invalidations to other nodes and returns the transport offset at which they were published, or
     * {@link #NO_OFFSET} if this invalidator does not expose positional offsets. A consumer can carry this offset and
     * later {@link #waitForConsumedOffset wait} for it before reading, to avoid a stale cached read.
     *
     * @since 2025.25
     */
    default long sendInvalidationsAndGetOffset(DBSInvalidations invalidations) {
        sendInvalidations(invalidations);
        return NO_OFFSET;
    }

    /**
     * Waits until this node has consumed (applied to its local buffer) invalidations up to at least the given offset,
     * or the timeout elapses. Returns {@code true} if the offset has been reached (or offsets are not tracked),
     * {@code false} on timeout.
     *
     * @since 2025.25
     */
    default boolean waitForConsumedOffset(long offset, Duration timeout) {
        return true;
    }

    /**
     * Returns the highest invalidation offset this node has locally applied, or {@link #NO_OFFSET} if offsets are not
     * tracked. A consumer carries this as its current visibility floor.
     *
     * @since 2025.25
     */
    default long getLastConsumedOffset() {
        return NO_OFFSET;
    }

}
