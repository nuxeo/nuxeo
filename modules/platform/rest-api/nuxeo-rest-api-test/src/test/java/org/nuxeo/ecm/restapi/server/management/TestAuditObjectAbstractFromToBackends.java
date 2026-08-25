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
 *     Kevin Leturc <kevin.leturc@hyland.com>
 */
package org.nuxeo.ecm.restapi.server.management;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.nuxeo.audit.api.LogEntryConstants.LOG_EVENT_ID;
import static org.nuxeo.audit.service.AuditComponent.DEFAULT_AUDIT_BACKEND;
import static org.nuxeo.audit.test.MultiAuditFeature.OTHER_AUDIT_BACKEND;
import static org.nuxeo.ecm.core.api.event.DocumentEventTypes.DOCUMENT_CREATED;

import java.util.Map;

import jakarta.inject.Inject;

import org.junit.Test;
import org.nuxeo.audit.api.AuditQueryBuilder;
import org.nuxeo.audit.service.AuditService;
import org.nuxeo.audit.test.MultiAuditFeature;
import org.nuxeo.ecm.core.query.sql.model.Predicates;
import org.nuxeo.ecm.restapi.test.BulkStatusJsonAssert;
import org.nuxeo.ecm.restapi.test.ManagementBaseTest;
import org.nuxeo.http.test.handler.JsonNodeHandler;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.TransactionalFeature;

/**
 * @since 2025.19
 */
@Features(MultiAuditFeature.class)
@Deploy("org.nuxeo.ecm.platform.restapi.test.test:test-multi-audit-disable-loginSuccess-event.xml")
public abstract class TestAuditObjectAbstractFromToBackends extends ManagementBaseTest {

    protected final String fromBackendName;

    protected final String targetBackendName;

    @Inject
    protected AuditService auditService;

    @Inject
    protected TransactionalFeature transactionalFeature;

    protected TestAuditObjectAbstractFromToBackends(String fromBackendName, String targetBackendName) {
        this.fromBackendName = fromBackendName;
        this.targetBackendName = targetBackendName;
    }

    // --------------
    // /copy endpoint
    // --------------

    @Test
    public void testCopyFromTo() {
        var fromBackend = auditService.getAuditBackend(fromBackendName);
        var targetBackend = auditService.getAuditBackend(targetBackendName);
        // save the number of logs in the origin backend (repository init)
        var countTotalQuery = new AuditQueryBuilder().countTotal(true).limit(1);
        long count = fromBackend.queryLogs(countTotalQuery).getTotalSize();
        // assert other backend is empty
        assertEquals(0, targetBackend.queryLogs(countTotalQuery).getTotalSize());

        var commandId = httpClient.buildPostRequest("/management/audit/copy")
                                  .entity(Map.of("from", fromBackendName, "to", targetBackendName))
                                  .executeAndThen(new JsonNodeHandler(), node -> {
                                      assertBulkStatusScheduled(node);
                                      return getBulkCommandId(node);
                                  });
        transactionalFeature.nextTransaction(); // wait for copy

        assertBulkStatus(commandId, count);

        assertEquals(count, fromBackend.queryLogs(countTotalQuery).getTotalSize());
        assertEquals(count, targetBackend.queryLogs(countTotalQuery).getTotalSize());

        assertCheckSearch(count, count);
    }

    @Test
    public void testCopyQueryTo() {
        var fromBackend = auditService.getAuditBackend(fromBackendName);
        var targetBackend = auditService.getAuditBackend(targetBackendName);
        // save the number of logs in the origin backend (repository init)
        var countTotalQuery = new AuditQueryBuilder().countTotal(true).limit(1);
        long count = fromBackend.queryLogs(countTotalQuery).getTotalSize();
        // save the number of DOCUMENT_CREATED logs in the origin backend (repository init)
        var countEventIdQuery = new AuditQueryBuilder().predicate(Predicates.eq(LOG_EVENT_ID, DOCUMENT_CREATED))
                                                       .countTotal(true)
                                                       .limit(1);
        long countEventId = fromBackend.queryLogs(countEventIdQuery).getTotalSize();
        // assert origin backend has DOCUMENT_CREATED logs
        assertTrue(0 < countEventId);

        // assert other backend is empty
        assertEquals(0, targetBackend.queryLogs(countTotalQuery).getTotalSize());

        var query = "SELECT * FROM %s WHERE %s = '%s'".formatted(fromBackendName, LOG_EVENT_ID, DOCUMENT_CREATED);
        var commandId = httpClient.buildPostRequest("/management/audit/copy")
                                  .entity(Map.of("query", query, "to", targetBackendName))
                                  .executeAndThen(new JsonNodeHandler(), node -> {
                                      assertBulkStatusScheduled(node);
                                      return getBulkCommandId(node);
                                  });
        transactionalFeature.nextTransaction(); // wait for copy

        assertBulkStatus(commandId, countEventId);

        assertEquals(count, fromBackend.queryLogs(countTotalQuery).getTotalSize());
        assertEquals(countEventId, targetBackend.queryLogs(countTotalQuery).getTotalSize());

        assertCheckSearch(count, countEventId);
    }

    protected void assertBulkStatus(String commandId, long expectedCount) {
        httpClient.buildGetRequest("/management/bulk/" + commandId)
                  .executeAndConsume(new JsonNodeHandler(),
                          node -> BulkStatusJsonAssert.on(node)
                                                      .isCompleted()
                                                      .hasNoError()
                                                      .hasProcessed(expectedCount)
                                                      .hasSkip(0)
                                                      .hasTotal(expectedCount));
    }

    protected void assertCheckSearch(long countFrom, long countTo) {
        httpClient.buildGetRequest("/management/audit/checkSearch")
                  .addQueryParameter("backend", fromBackendName)
                  .addQueryParameter("backend", targetBackendName)
                  .executeAndConsume(new JsonNodeHandler(), node -> {
                      assertEquals("audit_check_nxql", node.get("pageProvider").asText());
                      assertEquals("id DESC", node.get("orders").get(0).asText());

                      var executions = node.get("executions");
                      assertNotNull(executions);

                      var executionFrom = executions.get(fromBackendName);
                      assertNotNull(executionFrom);
                      assertTrue(executionFrom.get("duration").isTextual());
                      assertEquals(countFrom, executionFrom.get("resultsCount").asInt());
                      assertEquals(0, executionFrom.get("resultsCountLimit").asInt());
                      var executionFromResults = executionFrom.get("results");
                      assertTrue(executionFromResults.isArray());

                      var executionTarget = executions.get(targetBackendName);
                      assertNotNull(executionTarget);
                      assertTrue(executionTarget.get("duration").isTextual());
                      assertEquals(countTo, executionTarget.get("resultsCount").asInt());
                      assertEquals(0, executionTarget.get("resultsCountLimit").asInt());
                      var executionTargetResults = executionTarget.get("results");
                      assertTrue(executionTargetResults.isArray());
                  });
    }

    // testing copy from default allows to test that we can scroll from any backend implementation
    public static class TestAuditObjectFromDefaultToOther extends TestAuditObjectAbstractFromToBackends {

        public TestAuditObjectFromDefaultToOther() {
            super(DEFAULT_AUDIT_BACKEND, OTHER_AUDIT_BACKEND);
        }
    }

    // testing copy to default allows to test that we can insert to any backend implementation
    // the route below switch the audit routing to other backend instead of default
    @Deploy("org.nuxeo.ecm.platform.restapi.test.test:test-multi-audit-default-to-other-route.xml")
    public static class TestAuditObjectFromOtherToDefault extends TestAuditObjectAbstractFromToBackends {

        public TestAuditObjectFromOtherToDefault() {
            super(OTHER_AUDIT_BACKEND, DEFAULT_AUDIT_BACKEND);
        }
    }
}
