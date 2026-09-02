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

import java.io.IOException;
import java.util.Map;

import org.nuxeo.ecm.core.blob.BlobStore;
import org.nuxeo.ecm.core.blob.InMemoryBlobStore;
import org.nuxeo.ecm.core.blob.KeyStrategy;

/**
 * In-memory backed {@link CloudBlobProvider} used to exercise the versioning configuration check in a real runtime
 * stack.
 *
 * @since 2025.25
 */
public class DummyCloudBlobProvider extends CloudBlobProvider<DummyCloudBlobProvider.DummyCloudBlobStoreConfiguration> {

    @Override
    protected BlobStore getBlobStore(String blobProviderId, Map<String, String> properties) throws IOException {
        KeyStrategy keyStrategy = getKeyStrategy();
        return new InMemoryBlobStore("dummy", config, keyStrategy);
    }

    @Override
    public void close() {
    }

    @Override
    public String getStoreScrollName() {
        return "dummyCloudBlobScroll";
    }

    /**
     * @since 2025.25
     */
    public static class DummyCloudBlobStoreConfiguration extends CloudBlobStoreConfiguration {

        public DummyCloudBlobStoreConfiguration(Map<String, String> properties) throws IOException {
            super(null, properties);
        }

        @Override
        protected boolean isVersioningEnabled() {
            return getBooleanProperty("emulateVersioning");
        }
    }
}
