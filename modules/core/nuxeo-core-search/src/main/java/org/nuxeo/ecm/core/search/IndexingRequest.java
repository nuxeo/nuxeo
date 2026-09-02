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

import static org.apache.commons.lang3.StringUtils.isEmpty;

import java.io.Serial;
import java.io.Serializable;

import jakarta.annotation.Nullable;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * @since 2025.0
 */
public class IndexingRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 20240617L;

    private static final Logger log = LogManager.getLogger(IndexingRequest.class);

    protected final boolean delete;

    protected final boolean recurse;

    protected final String documentId;

    protected final String documentPath;

    protected String source;

    /**
     * Revision-monotonic OpenSearch external {@code _version} for this document, or {@link #NO_VERSION} when not set
     * (the caller then falls back to the batch version).
     *
     * @since 2025.25
     */
    protected long version = NO_VERSION;

    /**
     * Sentinel meaning no per-document version was computed; consumers fall back to
     * {@link BulkIndexingRequest#getVersion()}.
     *
     * @since 2025.25
     */
    public static final long NO_VERSION = -1L;

    /**
     * Additive base keeping every token-derived version above the legacy timestamp space (µs, ~1.79×10¹⁵ in 2026), so a
     * document still carrying an old timestamp {@code _version} is accepted on its first new write without a reindex.
     *
     * @since 2025.25
     */
    public static final long VERSION_BASE = 2_000_000_000_000_000L;

    private IndexingRequest(boolean delete, boolean recurse, String documentId, String documentPath, String source) {
        this.delete = delete;
        this.recurse = recurse;
        if (recurse && !delete) {
            throw new IllegalArgumentException("Only delete request can be recursive");
        }
        if (recurse && delete && isEmpty(documentPath)) {
            throw new IllegalArgumentException("For recursive delete a document path is required");
        }
        if (isEmpty(documentId)) {
            throw new IllegalArgumentException("No documentId provided");
        }
        this.documentId = documentId;
        this.documentPath = documentPath;
        this.source = source;
    }

    public static IndexingRequest upsert(String documentId) {
        return new IndexingRequest(false, false, documentId, null, null);
    }

    public static IndexingRequest upsertWithSource(String documentId, String source) {
        return new IndexingRequest(false, false, documentId, null, source);
    }

    /**
     * Builds an upsert carrying its revision-monotonic external {@code _version} (see {@link #computeVersion}).
     *
     * @since 2025.25
     */
    public static IndexingRequest upsertWithSourceAndVersion(String documentId, String source, long version) {
        var request = new IndexingRequest(false, false, documentId, null, source);
        request.setVersion(version);
        return request;
    }

    public static IndexingRequest delete(String documentId) {
        return new IndexingRequest(true, false, documentId, null, null);
    }

    public static IndexingRequest deleteRecursive(String documentId, String documentPath) {
        return new IndexingRequest(true, true, documentId, documentPath, null);
    }

    public boolean isDelete() {
        return delete;
    }

    public boolean isDeleteRecursive() {
        return delete && recurse;
    }

    public boolean isUpsert() {
        return !delete;
    }

    public String getDocumentId() {
        return documentId;
    }

    public String getDocumentPath() {
        return documentPath;
    }

    protected void setSource(String source) {
        this.source = source;
    }

    public boolean hasSource() {
        return this.source != null;
    }

    @Nullable
    public String getSource() {
        return source;
    }

    /**
     * Sets the revision-monotonic external {@code _version} for this document.
     *
     * @since 2025.25
     */
    protected void setVersion(long version) {
        this.version = version;
    }

    /**
     * Returns the per-document revision-monotonic external {@code _version}, or {@link #NO_VERSION} when none was
     * computed (the caller then falls back to the batch version).
     *
     * @since 2025.25
     */
    public long getVersion() {
        return version;
    }

    /**
     * Whether a per-document version was computed for this request.
     *
     * @since 2025.25
     */
    public boolean hasVersion() {
        return version != NO_VERSION;
    }

    /**
     * Computes the revision-monotonic external {@code _version} from a document's system change token:
     * {@code VERSION_BASE + token}. The token is strictly monotonic per document, so a higher revision yields a higher
     * version regardless of stamp order; combined with {@code external_gte} versioning a stale bulk is rejected while a
     * same-revision reindex still overwrites. Returns {@link #NO_VERSION} when the token is {@code null} (change tokens
     * disabled or non-persistent document), so the caller keeps the legacy timestamp version.
     *
     * @since 2025.25
     */
    public static long computeVersion(@Nullable Long systemChangeToken) {
        if (systemChangeToken == null) {
            return NO_VERSION;
        }
        return VERSION_BASE + systemChangeToken;
    }

    @Override
    public String toString() {
        return ToStringBuilder.reflectionToString(this);
    }
}
