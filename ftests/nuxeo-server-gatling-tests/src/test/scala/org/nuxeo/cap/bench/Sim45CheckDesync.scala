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

/**
 * NXP-33853 desync check. Run after Sim40CreateUpdateDocuments and Sim25WaitForAsync (async indexing drained). Each
 * document ends with dc:title = modified_<runId>_<updates>; this calls the management checkSearch endpoint for that
 * final marker and compares the repository and index result counts. A desync is when the index count is lower: the
 * async indexer version-locked a stale earlier title, so a document holding the final title in the repository is
 * missing it in the index. The scenario fails when index != repository.
 */
object ScnCheckDesync {

  def get = (runId: String, updates: Integer) => {
    val finalMarker = Constants.desyncModifiedMarker(runId, updates.intValue())
    scenario("CheckDesync")
      .feed(Feeders.admins)
      .exec(NuxeoRest.checkDesync(finalMarker, "finalRepo", "finalIndex"))
      .exec(session => {
        println("XXX desync final marker " + finalMarker + ": repository=" + session("finalRepo").as[Long]
          + " index=" + session("finalIndex").as[Long])
        session
      })
      // Fail if the index has fewer documents at the final title than the repository: those documents are indexed
      // with a stale earlier title (the desync).
      .exec(
        http("Assert final title repository == index")
          .get(Constants.API_MANAGEMENT + "/search/checkSearch")
          .headers(Headers.base)
          .basicAuth("#{adminId}", "#{adminPassword}")
          .queryParam("nxql", "SELECT * FROM Document WHERE dc:title = '" + finalMarker + "'")
          .queryParam("pageSize", 1)
          .check(status.is(200))
          .check(jsonPath("$['opensearch/enhanced'].resultsCount").ofType[Long]
            .is(session => session("finalRepo").as[Long])))
  }

}

class Sim45CheckDesync extends Simulation {

  val httpProtocol = http
    .baseUrl(Parameters.getBaseUrl())
    .disableWarmUp
    .acceptEncodingHeader("gzip, deflate")
    .connectionHeader("keep-alive")

  val runId = Parameters.getRunId()
  val updates = Parameters.getUpdates()
  println("XXX desync run.id=" + runId + " updates=" + updates)

  val scn = ScnCheckDesync.get(runId, updates)
  setUp(scn.inject(atOnceUsers(1)))
    .protocols(httpProtocol)
    .assertions(global.successfulRequests.percent.is(100))
}
