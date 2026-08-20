/*
 * (C) Copyright 2015-2019 Nuxeo (http://nuxeo.com/) and contributors.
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
 *     Delbosc Benoit
 */
package org.nuxeo.cap.bench

import scala.concurrent.duration.FiniteDuration

object Parameters {

  def getBaseUrl(default: String = "http://localhost:8080/nuxeo"): String = {
    System.getProperty("url", default)
  }

  def getConcurrentUsers(default: Integer = 8, prefix: String = ""): Integer = {
    Integer.getInteger(prefix + "users", default)
  }

  def getPause(defaultMs: Integer = 0, prefix: String = ""): FiniteDuration = {
    val pauseMs: Long = 0L + Integer.getInteger(prefix + "pause_ms", defaultMs)
    FiniteDuration(pauseMs, "millisecond")
  }

  def getSimulationDuration(default: Integer = 120): FiniteDuration = {
    val duration: Long = 0L + Integer.getInteger("duration", default)
    FiniteDuration(duration, "second")
  }

  def getRampDuration(default: Integer = 2, prefix: String = ""): FiniteDuration = {
    val ramp: Long = 0L + Integer.getInteger(prefix + "ramp", default)
    FiniteDuration(ramp, "second")
  }

  def getNbNodes(default: Integer = 100000): Integer = {
    Integer.getInteger("nbNodes", default)
  }

  /**
   * Run identifier making the desync markers unique per run, so reruns against the same repository do not accumulate
   * and pollute the Sim45 count assertions. Sim40 (load) and Sim45 (check) run in separate JVMs, so the same value must
   * be passed to both via -Drun.id; when unset it defaults to the current time.
   */
  def getRunId(default: String = System.currentTimeMillis().toString): String = {
    System.getProperty("run.id", default)
  }

  /**
   * Number of times each document is updated after creation in Sim40CreateUpdateDocuments (default 2). Each update
   * writes a distinct dc:title so a document stuck at an earlier update is detectable; more updates widen the
   * cache-invalidation vs async-indexing race.
   */
  def getUpdates(default: Integer = 2): Integer = {
    Integer.getInteger("updates", default)
  }

  /**
   * Whether Sim40CreateUpdateDocuments requests synchronous indexing (nx-es-sync header). Defaults to false: the
   * asynchronous indexing path has the widest cache-invalidation vs indexing race window. Set -Dsync=true for
   * synchronous indexing.
   */
  def isSyncIndexing(default: Boolean = false): Boolean = {
    java.lang.Boolean.parseBoolean(System.getProperty("sync", default.toString))
  }

}
