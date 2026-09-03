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

import java.util.Map;

import org.nuxeo.ecm.core.work.api.WorkManager;
import org.nuxeo.runtime.api.Framework;
import org.nuxeo.runtime.services.event.Event;
import org.nuxeo.runtime.services.event.EventListener;

/**
 * Schedules the work notifying that a blob digest computation was skipped because of the size threshold.
 *
 * @since 2025.25
 */
public class DigestSkippedListener implements EventListener {

    @Override
    public void handleEvent(Event event) {
        @SuppressWarnings("unchecked")
        Map<String, String> data = (Map<String, String>) event.getData();
        var work = new NotifyDigestSkippedWork(data.get("blobProviderId"), data.get("key"), data.get("repositoryName"),
                data.get("docId"));
        // the work runs after commit, when the document holding the blob is visible
        Framework.getService(WorkManager.class).schedule(work, true);
    }

}
