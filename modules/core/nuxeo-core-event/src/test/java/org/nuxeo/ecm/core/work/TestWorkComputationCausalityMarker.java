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
package org.nuxeo.ecm.core.work;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.ecm.core.event.CoreEventFeature;
import org.nuxeo.lib.stream.CausalityContext;
import org.nuxeo.lib.stream.computation.ComputationMetadataMapping;
import org.nuxeo.lib.stream.computation.Record;
import org.nuxeo.lib.stream.computation.internals.ComputationContextImpl;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;
import org.nuxeo.runtime.transaction.TransactionHelper;

/**
 * Verifies that {@link WorkComputation} exposes the record's causality marker as the required marker while the work
 * runs, so every transaction the work opens gates its first read on it, and clears it afterward.
 *
 * @since 2025.25
 */
@RunWith(FeaturesRunner.class)
@Features(CoreEventFeature.class)
public class TestWorkComputationCausalityMarker {

    protected static final String MARKER = "t:4242";

    /** A work that captures the required causality marker visible on its running thread. */
    protected static class MarkerCapturingWork extends AbstractWork {

        private static final long serialVersionUID = 1L;

        protected static volatile String capturedMarker;

        protected static volatile boolean ran;

        @Override
        public String getCategory() {
            return "test";
        }

        @Override
        public String getTitle() {
            return "MarkerCapturingWork";
        }

        @Override
        public void work() {
            ran = true;
            capturedMarker = CausalityContext.getRequired();
        }
    }

    protected ComputationContextImpl newContext(WorkComputation comp) {
        return new ComputationContextImpl(new ComputationMetadataMapping(comp.metadata(), Collections.emptyMap()));
    }

    /**
     * The work opens and commits its own transaction; run it outside the test's ambient transaction to avoid a nested
     * transaction, restoring the ambient one for the feature teardown.
     */
    protected void processOutsideTransaction(WorkComputation comp, Record record) {
        TransactionHelper.commitOrRollbackTransaction();
        try {
            comp.processRecord(newContext(comp), "i1", record);
        } finally {
            TransactionHelper.startTransaction();
        }
    }

    @Test
    public void testMarkerIsRequiredDuringWorkAndClearedAfter() {
        MarkerCapturingWork.ran = false;
        MarkerCapturingWork.capturedMarker = null;
        assertNull(CausalityContext.getRequired());

        WorkComputation comp = new WorkComputation("test");
        Record record = Record.of("wc", WorkComputation.serialize(new MarkerCapturingWork()));
        record.setCausalityMarker(MARKER);

        processOutsideTransaction(comp, record);

        // the work ran and saw the record marker as its required marker
        assertTrue(MarkerCapturingWork.ran);
        assertEquals(MARKER, MarkerCapturingWork.capturedMarker);
        // and the marker is cleared once processRecord returns, so it does not leak onto the next record
        assertNull(CausalityContext.getRequired());
    }

    @Test
    public void testNoMarkerLeavesRequiredNull() {
        MarkerCapturingWork.ran = false;
        MarkerCapturingWork.capturedMarker = "sentinel";
        assertNull(CausalityContext.getRequired());

        WorkComputation comp = new WorkComputation("test");
        // a record built outside a DBS transaction carries no marker
        Record record = Record.of("wc", WorkComputation.serialize(new MarkerCapturingWork()));

        processOutsideTransaction(comp, record);

        assertTrue(MarkerCapturingWork.ran);
        assertNull(MarkerCapturingWork.capturedMarker);
        assertNull(CausalityContext.getRequired());
    }
}
