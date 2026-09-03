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
 *     Benoit Delbosc
 */
package org.nuxeo.ecm.core.blob;

import static org.nuxeo.ecm.core.api.event.CoreEventConstants.BLOB_DIGEST_SKIPPED_BLOB_PROVIDER_ID;
import static org.nuxeo.ecm.core.api.event.CoreEventConstants.BLOB_DIGEST_SKIPPED_KEY;
import static org.nuxeo.ecm.core.api.event.DocumentEventTypes.BLOB_DIGEST_SKIPPED;

import java.util.ArrayList;
import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.ecm.core.api.CoreInstance;
import org.nuxeo.ecm.core.api.CoreSession;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.api.DocumentNotFoundException;
import org.nuxeo.ecm.core.api.IdRef;
import org.nuxeo.ecm.core.api.IterableQueryResult;
import org.nuxeo.ecm.core.api.repository.RepositoryManager;
import org.nuxeo.ecm.core.event.EventService;
import org.nuxeo.ecm.core.event.impl.DocumentEventContext;
import org.nuxeo.ecm.core.query.sql.NXQL;
import org.nuxeo.ecm.core.work.AbstractWork;
import org.nuxeo.runtime.api.Framework;
import org.nuxeo.runtime.transaction.TransactionHelper;

/**
 * Work firing a {@code blobDigestSkipped} document event for the documents holding a blob whose digest computation was
 * skipped because of the blob provider size threshold.
 * <p>
 * Runs after commit so that the documents holding the blob are visible.
 *
 * @since 2025.25
 */
public class NotifyDigestSkippedWork extends AbstractWork {

    private static final long serialVersionUID = 1L;

    private static final Logger log = LogManager.getLogger(NotifyDigestSkippedWork.class);

    public final String blobProviderId;

    public final String key;

    /**
     * @param repositoryName may be {@code null}, in which case all repositories are searched for the key
     * @param docId may be {@code null}, in which case the documents are searched by blob key
     */
    public NotifyDigestSkippedWork(String blobProviderId, String key, String repositoryName, String docId) {
        this.blobProviderId = blobProviderId;
        this.key = key;
        setDocument(repositoryName, docId);
    }

    @Override
    public String getTitle() {
        return "Notify digest skipped work";
    }

    @Override
    public String getCategory() {
        return "computeDigest";
    }

    @Override
    public void work() {
        if (StringUtils.isNotBlank(repositoryName)) {
            notifyRepository(repositoryName);
            return;
        }
        RepositoryManager repositoryManager = Framework.getService(RepositoryManager.class);
        if (repositoryManager == null) {
            // happens in tests
            return;
        }
        repositoryManager.getRepositoryNames().forEach(this::notifyRepository);
    }

    protected void notifyRepository(String repository) {
        TransactionHelper.runInTransaction(
                () -> CoreInstance.doPrivileged(repository, (CoreSession session) -> notify(session)));
    }

    protected void notify(CoreSession session) {
        findDocuments(session).forEach(doc -> fireEvent(session, doc));
    }

    protected List<DocumentModel> findDocuments(CoreSession session) {
        if (StringUtils.isNotBlank(docId)) {
            try {
                return List.of(session.getDocument(new IdRef(docId)));
            } catch (DocumentNotFoundException e) {
                // document creation was rolled back
                log.debug("Document: {} not found for skipped digest key: {}", docId, key);
                return List.of();
            }
        }
        // we assume there's a small number of impacted documents (usually 1), so no paging/batching is done
        // we need a variant with the prefixed key if a blob dispatcher is used
        String prefixedKey = blobProviderId + ':' + key;
        String query = "SELECT " + NXQL.ECM_UUID + " FROM Document, Relation WHERE " + NXQL.ECM_ISPROXY + " = 0 AND "
                + NXQL.ECM_BLOBKEYS + " IN (" + NXQL.escapeString(key) + ", " + NXQL.escapeString(prefixedKey) + ")";
        List<DocumentModel> docs = new ArrayList<>();
        try (IterableQueryResult it = session.queryAndFetch(query, NXQL.NXQL)) {
            it.forEach(map -> docs.add(session.getDocument(new IdRef(map.get(NXQL.ECM_UUID).toString()))));
        }
        return docs;
    }

    protected void fireEvent(CoreSession session, DocumentModel doc) {
        log.debug("Firing {} for doc: {} and key: {}", BLOB_DIGEST_SKIPPED, doc.getId(), key);
        var ctx = new DocumentEventContext(session, session.getPrincipal(), doc);
        ctx.setProperty(BLOB_DIGEST_SKIPPED_KEY, key);
        ctx.setProperty(BLOB_DIGEST_SKIPPED_BLOB_PROVIDER_ID, blobProviderId);
        Framework.getService(EventService.class).fireEvent(ctx.newEvent(BLOB_DIGEST_SKIPPED));
    }

}
