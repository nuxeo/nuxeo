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
package org.nuxeo.lib.stream;

import org.apache.commons.lang3.StringUtils;

/**
 * Thread-scoped carrier for a causality marker, captured onto {@link org.nuxeo.lib.stream.computation.Record} at
 * construction time (like the async trace context).
 * <p>
 * The marker expresses a causal constraint: a unit of work triggering async processing records a marker the triggered
 * work must observe before it starts, so it sees the state produced by the triggering work. The marker is an
 * <b>opaque</b> {@code String}: this class never interprets, parses or compares it; its meaning and ordering are owned
 * entirely by the application that produces and consumes it. A blank value means "no marker".
 * <p>
 * Two independent thread-scoped slots are held: the <b>current</b> marker ({@link #putCurrent}/{@link #getCurrent}) a
 * producer captures onto the records it builds, and the <b>required</b> marker
 * ({@link #setRequired}/{@link #getRequired}/{@link #clearRequired}) an async consumer carries while processing a
 * record so the work it performs waits for the required marker first.
 *
 * @since 2025.25
 */
public class CausalityContext {

    // Deliberately not an InheritableThreadLocal: the marker is meaningful only on the thread that produced it and
    // builds the resulting records; child threads must start with no marker. Not cleared on a completion boundary: the
    // producer always overwrites it (a DBS transaction refreshes it at begin() with the node's current visibility
    // floor), so a record built on a pooled thread carries at worst this node's own floor - a safe lower bound, never
    // a stale read (the gate is driven by REQUIRED, always cleared in finally).
    protected static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    // Consumer-side required marker: set by an async consumer while it processes a record carrying a causality marker,
    // so the work it performs on this thread waits for the required marker first. Also not inheritable, for the same
    // reason.
    protected static final ThreadLocal<String> REQUIRED = new ThreadLocal<>();

    private CausalityContext() {
        // utility class
    }

    /**
     * Records the causality marker for the current thread's produced records. A blank value is ignored. The producer
     * refreshes it (so a later value overwrites the previous one); the last one set wins.
     */
    public static void putCurrent(String marker) {
        if (StringUtils.isNotBlank(marker)) {
            CURRENT.set(marker);
        }
    }

    /** Returns the current thread's produced causality marker, or {@code null} if none was set. */
    public static String getCurrent() {
        return CURRENT.get();
    }

    /**
     * Sets the causality marker the current thread's async processing must wait for before it starts. A blank value
     * clears it. Set by a stream consumer around the processing of a record.
     */
    public static void setRequired(String marker) {
        if (StringUtils.isBlank(marker)) {
            REQUIRED.remove();
        } else {
            REQUIRED.set(marker);
        }
    }

    /** Returns the causality marker the current thread must wait for before processing, or {@code null} if none. */
    public static String getRequired() {
        return REQUIRED.get();
    }

    /**
     * Clears the current thread's required causality marker. Must be called once the record processing is done, so a
     * pooled thread does not leak the marker into an unrelated later unit of work.
     */
    public static void clearRequired() {
        REQUIRED.remove();
    }
}
