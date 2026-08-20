/*
 * (C) Copyright 2026 Nuxeo (http://nuxeo.com/) and contributors.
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
package org.nuxeo.cap.bench

import io.gatling.core.Predef._
import io.gatling.http.Predef._

import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.duration.FiniteDuration

/**
 * NXP-33853 desync reproduction load.
 *
 * Concurrent users create a fresh document and then update it several times (see -Dupdates). By default indexing is
 * asynchronous (widest desync race window); pass -Dsync=true to send the nx-es-sync header for synchronous indexing.
 * Several updates per document widen the cache-invalidation vs async-indexing race: a document already cached in a
 * worker's per-connection DBS cache gets re-updated on the front node, so a worker may index a stale cached version.
 * Documents use a per-run marker (dc:title) so reruns stay isolated.
 *
 * This simulation only generates the load; Sim45CheckDesync verifies repository/index convergence after
 * Sim25WaitForAsync.
 */
object ScnCreateUpdateDocuments {

  // Process-unique suffix source so concurrent virtual users never generate the same document name.
  val seq = new AtomicLong(0)

  def get = (runId: String, updates: Integer, sync: Boolean, duration: FiniteDuration, pause: FiniteDuration) => {
    val createdMarker = Constants.desyncCreatedMarker(runId)
    scenario("CreateUpdateDocuments").exec(
      during(duration, "counterName") {
        feed(Feeders.users)
          .exec(session => session.set("desyncName", "desync-" + runId + "-" + seq.incrementAndGet()))
          .exec(NuxeoRest.createDesyncDocument(createdMarker, sync))
          .repeat(updates.intValue(), "updateIndex") {
            exec(NuxeoRest.updateDesyncDocument(runId, sync))
          }
          .pause(pause)
      }
    ).feed(Feeders.admins)
  }

}

class Sim40CreateUpdateDocuments extends Simulation {

  val httpProtocol = http
    .baseUrl(Parameters.getBaseUrl())
    .disableWarmUp
    .acceptEncodingHeader("gzip, deflate")
    .connectionHeader("keep-alive")

  val runId = Parameters.getRunId()
  val sync = Parameters.isSyncIndexing()
  println("XXX desync run.id=" + runId + " updates=" + Parameters.getUpdates() + " sync=" + sync)
  val scn = ScnCreateUpdateDocuments.get(runId, Parameters.getUpdates(), sync, Parameters.getSimulationDuration(),
    Parameters.getPause())
  setUp(scn.inject(rampUsers(Parameters.getConcurrentUsers()).during(Parameters.getRampDuration())))
    .protocols(httpProtocol).exponentialPauses
    .assertions(global.successfulRequests.percent.gte(90))
}
