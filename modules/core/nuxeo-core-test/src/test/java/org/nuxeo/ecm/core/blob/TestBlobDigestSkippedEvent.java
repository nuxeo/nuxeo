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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.nuxeo.ecm.core.api.event.CoreEventConstants.BLOB_DIGEST_SKIPPED_BLOB_PROVIDER_ID;
import static org.nuxeo.ecm.core.api.event.CoreEventConstants.BLOB_DIGEST_SKIPPED_KEY;
import static org.nuxeo.ecm.core.api.event.DocumentEventTypes.BLOB_DIGEST_SKIPPED;

import java.io.Serializable;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.ecm.core.api.CoreSession;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.api.impl.blob.StringBlob;
import org.nuxeo.ecm.core.event.Event;
import org.nuxeo.ecm.core.event.impl.DocumentEventContext;
import org.nuxeo.ecm.core.event.test.CapturingEventListener;
import org.nuxeo.ecm.core.test.CoreFeature;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;
import org.nuxeo.runtime.test.runner.TransactionalFeature;

/**
 * Checks that a {@code blobDigestSkipped} event is fired when the digest computation is skipped because of the
 * {@code digest.maxSize} threshold.
 *
 * @since 2025.25
 */
@RunWith(FeaturesRunner.class)
@Features(CoreFeature.class)
@Deploy("org.nuxeo.ecm.core.test:OSGI-INF/test-storage-blobstore-contrib.xml")
@Deploy("org.nuxeo.ecm.core.test.tests:OSGI-INF/test-blobstore-digest-threshold.xml")
public class TestBlobDigestSkippedEvent {

    @Inject
    protected CoreSession session;

    @Inject
    protected TransactionalFeature txFeature;

    @Test
    public void testEventFiredForBlobAboveThreshold() {
        try (var listener = new CapturingEventListener(BLOB_DIGEST_SKIPPED)) {
            DocumentModel doc = createDocumentWithBlob("above", "0123456789abcdef"); // 16 bytes > 10
            txFeature.nextTransaction();

            List<Event> events = listener.getCapturedEvents();
            assertEquals(1, events.size());
            var ctx = (DocumentEventContext) events.get(0).getContext();
            assertEquals(doc.getId(), ctx.getSourceDocument().getId());
            String key = (String) ctx.getProperty(BLOB_DIGEST_SKIPPED_KEY);
            assertTrue(key, KeyStrategyDigest.isUUIDv7(key));
            assertEquals("test", ctx.getProperty(BLOB_DIGEST_SKIPPED_BLOB_PROVIDER_ID));
        }
    }

    @Test
    public void testNoEventForBlobBelowThreshold() {
        try (var listener = new CapturingEventListener(BLOB_DIGEST_SKIPPED)) {
            createDocumentWithBlob("below", "small"); // 5 bytes <= 10
            txFeature.nextTransaction();

            assertTrue(listener.getCapturedEvents().isEmpty());
        }
    }

    protected DocumentModel createDocumentWithBlob(String name, String content) {
        DocumentModel doc = session.createDocumentModel("/", name, "File");
        doc.setPropertyValue("file:content", (Serializable) new StringBlob(content));
        doc = session.createDocument(doc);
        session.save();
        return doc;
    }

}
