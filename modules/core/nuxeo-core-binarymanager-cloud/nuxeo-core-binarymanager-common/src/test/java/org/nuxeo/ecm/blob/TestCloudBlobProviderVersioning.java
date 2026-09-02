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
 *     Guillaume Renard
 */
package org.nuxeo.ecm.blob;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.inject.Inject;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.ecm.core.blob.BlobManager;
import org.nuxeo.ecm.core.blob.BlobProvider;
import org.nuxeo.ecm.core.blob.KeyStrategyDocId;
import org.nuxeo.ecm.core.test.CoreFeature;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;
import org.nuxeo.runtime.test.runner.LogCaptureFeature;
import org.nuxeo.runtime.test.runner.LoggerLevel;

/**
 * Exercises {@link CloudBlobProvider} versioning validation through the full {@link BlobManager} initialization path.
 * <p>
 * On this branch the mismatch only logs a warning (it does not fail initialization), so the test asserts the captured
 * log rather than an exception.
 *
 * @since 2025.25
 */
@RunWith(FeaturesRunner.class)
@Features({ CoreFeature.class, LogCaptureFeature.class })
@LogCaptureFeature.FilterOn(loggerClass = CloudBlobProvider.class, logLevel = "WARN")
@LoggerLevel(klass = CloudBlobProvider.class, level = "WARN")
@Deploy("org.nuxeo.ecm.core.storage.binarymanager.common.tests:OSGI-INF/test-blob-provider-dummy.xml")
public class TestCloudBlobProviderVersioning {

    @Inject
    protected BlobManager blobManager;

    @Inject
    protected LogCaptureFeature.Result logResult;

    @Test
    public void testDocIdWithoutVersioningWarns() {
        BlobProvider provider = blobManager.getBlobProvider("dummy-noversioning");
        assertNotNull(provider);
        assertTrue(((DummyCloudBlobProvider) provider).getKeyStrategy() instanceof KeyStrategyDocId);
        logResult.assertHasEvent();
        var message = logResult.getCaughtEventMessages().getFirst();
        assertTrue(message.contains("versioning must be enabled"));
        assertTrue(message.contains("dummy-noversioning"));
    }

    @Test
    public void testDocIdWithVersioningDoesNotWarn() {
        BlobProvider provider = blobManager.getBlobProvider("dummy-versioning");
        assertNotNull(provider);
        assertTrue(((DummyCloudBlobProvider) provider).getKeyStrategy() instanceof KeyStrategyDocId);
        assertTrue(((DummyCloudBlobProvider) provider).config.isVersioningEnabled());
        assertTrue(logResult.getCaughtEvents().isEmpty());
    }
}
