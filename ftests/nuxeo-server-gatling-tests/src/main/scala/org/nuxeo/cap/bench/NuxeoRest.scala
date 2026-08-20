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

import io.gatling.core.Predef._
import io.gatling.http.Predef._

import scala.util.Random

object NuxeoRest {

  def encodePath = (path: String) => {
    java.net.URLEncoder.encode(path, "UTF-8")
  }

  /**
   * Derive a deterministic W3C traceparent from a document name (ecm:name) so a document's trace can be
   * recovered later: ecm:name -> md5 -> a 32-hex trace-id -> Jaeger. The span-id reuses the first 16 hex; the sampled
   * flag (01) forces sampling. Example: name "doc-42" -> md5 "3f2b...c1" -> traceparent
   * "00-3f2b...c1-3f2b...-01".
   */
  def desyncTraceParent(name: String): String = {
    val md5 = java.security.MessageDigest.getInstance("MD5").digest(name.getBytes("UTF-8"))
    val hex = md5.map("%02x".format(_)).mkString // 32 hex chars = 16 bytes = W3C trace-id
    val spanId = hex.substring(0, 16) // 8 bytes span-id
    "00-" + hex + "-" + spanId + "-01"
  }

  /** Create a document ins the gatling workspace  */
  def createDocument() = {
    doIf("#{blobPath.isUndefined()}") (
      http("Create #{type}")
        .post(Constants.GAT_API_PATH + "/#{parentPath}")
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .body(StringBody("#{payload}"))
        .check(status.saveAs("status"))
        .check(status.is(201)),
    ).doIf("#{blobPath.exists()}") (
      http("Upload Get a batch id")
        .post("/api/v1/upload")
        .headers(Headers.base)
        .basicAuth("#{user}", "#{password}")
        .asJson.check(jsonPath("$.batchId").saveAs("batchId")),
      http("Upload File #{type}")
        .post("/api/v1/upload/#{batchId}/0")
        .headers(Headers.base)
        .header("X-File-Name", "#{blobFilename}")
        .header("Content-Type", "#{blobMimeType}")
        .basicAuth("#{user}", "#{password}")
        .body(RawFileBody("#{blobPath}")),
      http("Upload Create #{type} document")
        .post(Constants.GAT_API_PATH + "/#{parentPath}")
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .body(StringBody(session => session("payload").as[String].replaceAll("_BATCH_ID_", session("batchId").as[String])))
        .check(status.saveAs("status"))
        .check(status.in(201)),
    )
  }

  /**
   * Create a File document in the gatling workspace for the indexing desync reproduction.
   *
   * dc:title is set to the created marker. When sync is true the
   * nx-es-sync header is sent to request synchronous indexing; otherwise indexing is asynchronous (the widest desync
   * race window). The document name is unique per virtual user and iteration so concurrent users never collide. The
   * created path is saved in the session for the subsequent update.
   */
  def createDesyncDocument(createdMarker: String, sync: Boolean) = {
    val req = http("Create desync doc")
      .post(Constants.GAT_API_PATH)
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .header("traceparent", session => desyncTraceParent(session("desyncName").as[String]))
      .body(StringBody(
        """{"entity-type":"document","name":"#{desyncName}","type":"File","properties":{"dc:title":"""" +
          createdMarker + """"}}"""))
      .check(status.is(201))
      .check(jsonPath("$.path").saveAs("desyncPath"))
    if (sync) req.header(Headers.SEARCH_SYNC_HEADER, "true") else req
  }

  /**
   * Update the desync document, setting dc:title to a marker distinct for each update (modified_<runId>_<n>). Distinct
   * per-update titles make a document stuck at an earlier update detectable by Sim45, which asserts only the final
   * marker. When sync is true the nx-es-sync header requests synchronous indexing; otherwise indexing is asynchronous
   * (the widest desync race window).
   */
  def updateDesyncDocument(runId: String, sync: Boolean) = {
    val req = http("Update desync doc")
      .put(Constants.API_PATH + "#{desyncPath}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .header("traceparent", session => desyncTraceParent(session("desyncName").as[String]))
      .body(StringBody(session => {
        // updateIndex is 0-based in Gatling's repeat counter; use 1-based for the marker
        val n = session("updateIndex").as[Int] + 1
        val marker = Constants.desyncModifiedMarker(runId, n)
        """{"entity-type":"document","properties":{"dc:title":"""" + marker + """"}}"""
      }))
      .check(status.is(200))
    if (sync) req.header(Headers.SEARCH_SYNC_HEADER, "true") else req
  }

  /**
   * Check search desynchronisation for the documents whose dc:title equals the given marker, using the management
   * checkSearch endpoint. That endpoint runs the same NXQL on every repository index (the repository backend and its
   * enhanced OpenSearch index) and returns a resultsCount for each, so a single call gives both sides. The repository
   * and index counts are saved under repoSaveAs and indexSaveAs; a desync is when they differ.
   */
  def checkDesync(marker: String, repoSaveAs: String, indexSaveAs: String) = {
    http("checkSearch " + marker)
      .get(Constants.API_MANAGEMENT + "/search/checkSearch")
      .headers(Headers.base)
      .basicAuth("#{adminId}", "#{adminPassword}")
      .queryParam("nxql", "SELECT * FROM Document WHERE dc:title = '" + marker + "'")
      .queryParam("pageSize", 1)
      .check(status.is(200))
      .check(jsonPath("$['repository/repository'].resultsCount").ofType[Long].saveAs(repoSaveAs))
      .check(jsonPath("$['opensearch/enhanced'].resultsCount").ofType[Long].saveAs(indexSaveAs))
  }

  /** Add a user preference on the parent document  */
  def addPreferencesOnParent() = {
    http("Add user preferences")
      .put(Constants.GAT_API_PATH + "/#{parentPath}/@preferences")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .body(StringBody("""{ "entity-type": "userPreferences","preferences": {"#{user}Key": "#{user}Value"}}"""))
      .check(status.saveAs("status"))
      .check(status.in(200, 201))
  }

  /** Create a document that may already exists, in this case Nuxeo will change the doc name */
  def createAgainDocument() = {
    createDocument()
  }

  /** Update the description of a document in the gatling workspace */
  def updateDocument() = {
    http("Update #{type}")
      .put(Constants.GAT_API_PATH + "/#{url}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .body(StringBody( """{ "entity-type": "document","properties": {"dc:source":"nxgatudpate_#{counterName}"}}"""))
      .check(status.in(200))
  }

  def getDocument(comment: String = "Get #{type}", schemas: String = "*", enrichers: String = "", parts: String = "nxp-19581") = {
    http(comment)
      .get(Constants.GAT_API_PATH + "/#{url}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .header("X-NXproperties", schemas)
      .header("X-NXenrichers.document", enrichers)
      .header("X-NXfetch.document", parts)
      .basicAuth("#{user}", "#{password}")
      .check(status.in(200))
  }

  def downloadBlob(comment: String = "Download #{type} file") = {
    doIf("#{blobPath.exists()}") (
      http(comment)
//            .get("http://localhost:18080/api/download?url=" + Parameters.getBaseUrl() + Constants.GAT_API_PATH + "/#{url}/@blob/blobholder:0")
        .get(Constants.GAT_API_PATH + "/#{url}/@blob/file:content")
        .headers(Headers.base)
        .basicAuth("#{user}", "#{password}")
        .check(status.in(200, 404)),
    )
  }

  def directS3DownloadBlob(comment: String = "Download: ") = {
    doIf("#{blobPath.exists()}") (
        http(comment + "Ask S3 url")
        .post(Constants.GAT_API_PATH + "/#{url}/@op/Blob.Get")
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .body(StringBody("""{"params":{}}"""))
        .disableFollowRedirect
        .check(status.in(302)).check(header("Location").saveAs("s3url")),
      http(comment + "S3 Download #{type}").get("#{s3url}").check(status.in(200)),
    )
  }

  def deleteDocument() = {
    http("Delete #{type}")
      .delete(Constants.GAT_API_PATH + "/#{url}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .check(status.in(204))
  }

  def search(nxql: String, sortBy: String = "", sortOrder: String = "", comment: String = "Search with NXQL", pageSize: Int = 10, maxResults: Int = 100,
             currentPageIndex: Int = 0, schemas: String = "*", enrichers: String = "", parts: String = "nxp-19581") = {
    http(comment)
      .get(Constants.API_QUERY)
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .header("X-NXproperties", schemas)
      .header("X-NXenrichers.document", enrichers)
      .header("X-NXfetch.document", parts)
      .basicAuth("#{user}", "#{password}")
      .queryParam("query", nxql)
      .queryParam("pageSize", pageSize)
      .queryParam("maxResults", maxResults)
      .queryParam("currentPageIndex", currentPageIndex)
      .queryParam("sortBy", sortBy)
      .queryParam("sortOrder", sortOrder)
      .check(status.in(200))
  }

  def getParentFolderOfCurrentDocument(comment: String = "Get Parent Folder", schemas: String = "*", enrichers: String = "", parts: String = "") = {
    http(comment)
      .get(Constants.GAT_API_PATH + "/#{parentPath}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .header("X-NXproperties", schemas)
      .header("X-NXenrichers.document", enrichers)
      .basicAuth("#{user}", "#{password}")
      .check(status.in(200))
  }

  // When status is 200 it already exists, 201 otherwhise
  def createDocumentIfNotExists = (parent: String, name: String, docType: String) => {
    exec(
      http("Check if document exists")
        .get(Constants.API_PATH + parent + "/" + name)
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .check(status.in(200, 404).saveAs("status")))
      .doIf(session => session("status").as[Int].equals(404)) {
        http("Create " + docType)
          .post(Constants.API_PATH + parent)
          .headers(Headers.base)
          .header("Content-Type", "application/json")
          .basicAuth("#{user}", "#{password}")
          .body(StringBody(
            """{ "entity-type": "document", "name":"""" + name + """", "type": """" + docType +
              """","properties": {"dc:title":"""" + name +
              """", "dc:description": "Gatling bench """ +
              docType +
              """"}}"""))
          .check(status.in(201).saveAs("status"))
      }
  }

  // When status is 200 it already exists, 201 otherwhise
  def createDocumentIfNotExistsAsAdmin = (parent: String, name: String, docType: String) => {
    exec(
      http("Check if document exists")
        .get(Constants.API_PATH + parent + "/" + name)
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{adminId}", "#{adminPassword}")
        .check(status.in(200, 404).saveAs("status")))
      .doIf(session => session("status").as[Int].equals(404)) {
        http("Create " + docType + " as admin")
          .post(Constants.API_PATH + parent)
          .headers(Headers.base)
          .header("Content-Type", "application/json")
          .basicAuth("#{adminId}", "#{adminPassword}")
          .body(StringBody(
            """{ "entity-type": "document", "name":"""" + name + """", "type": """" + docType +
              """","properties": {"dc:title":"""" + name +
              """", "dc:description": "Gatling bench folder"}}""".stripMargin))
          .check(status.in(201).saveAs("status"))
      }
  }

  def createFileDocument = (parent: String, name: String) => {
    val filename = name + ".txt"
    exec(
      http("Initialize upload batch")
        .post("/api/v1/upload")
        .headers(Headers.base)
        .basicAuth("#{user}", "#{password}")
        .asJson.check(jsonPath("$.batchId").saveAs("batchId"))
    ).exec(
      http("Create server file Upload")
        .post("/api/v1/upload/#{batchId}/0")
        .headers(Headers.base)
        .header("X-File-Name", filename)
        .basicAuth("#{user}", "#{password}")
        .body(StringBody("You know content file"))
    ).exec(
      http("Create server File")
        .post(Constants.API_PATH + parent)
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .body(StringBody(
          """{ "entity-type": "document", "name":"""" + name + """", "type": "File","properties": {"dc:title":"""" +
            name +
            """", "dc:description": "Gatling bench file", "file:content": {"upload-batch":"#{batchId}"""" +
            ""","upload-fileId":"0"}}}""".stripMargin))
        .check(status.in(201)))
  }

  def updateFileDocument = (parent: String, name: String) => {
    val filename = name + "txt"
    exec(
      http("Initialize upload batch")
        .post("/api/v1/upload")
        .headers(Headers.base)
        .basicAuth("#{user}", "#{password}")
        .asJson.check(jsonPath("$.batchId").saveAs("batchId"))
    ).exec(
      http("Update server file Upload")
        .post("/api/v1/upload/{batchId}/0")
        .headers(Headers.base)
        .header("X-File-Name", filename)
        .basicAuth("#{user}", "#{password}")
        .body(StringBody("You know content file " + Random.alphanumeric.take(2)))
    ).exec(
      http("Update server File")
        .put(Constants.API_PATH + parent + "/" + name)
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{user}", "#{password}")
        .body(StringBody(
          """{ "entity-type": "document", "name":"""" + name + """", "type": "File","properties": {"file:content": {"upload-batch":"#{batchId}"""" +
            ""","upload-fileId":"0"}}}""".stripMargin))
        .check(status.in(200)))
  }

  def deleteFileDocument = (path: String) => {
    http("Delete server File")
      .delete(Constants.API_PATH + path)
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{user}", "#{password}")
      .check(status.in(204))
  }

  def deleteFileDocumentAsAdmin = (path: String) => {
    http("Delete server File")
      .delete(Constants.API_PATH + path)
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .check(status.in(204))
  }

  def permanentlyDelete = (path: String) => {
    http("Permanently delete folder")
      .post(Constants.API_PATH + path + "/@op/Document.Delete")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .headers(Headers.base)
      .header("content-type", "application/json")
      .body(StringBody( """{"params":{},"context":{}}"""))
      .check(status.in(200, 404))
  }

  def move = (source: String, dest: String) => {
    exitBlockOnFail (
      http("Move " + source + " to " + dest)
        .post(Constants.API_PATH + source + "/@op/Document.Move")
        .basicAuth("#{adminId}", "#{adminPassword}")
        .headers(Headers.base)
        .header("content-type", "application/json")
        .body(StringBody("""{"params":{"target":"""" + dest + """"},"context":{}}""".stripMargin))
        .check(status.in(200)),
      waitForAsyncJobs(),
    )
  }

  // When status is 200 it already exists, 201 otherwhise
  def createUserIfNotExists = (groupName: String) => {
    exec(
      http("Check if user exists")
        .get("/api/v1/user/#{user}")
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{adminId}", "#{adminPassword}")
        .check(status.in(200, 404).saveAs("status")))
      .doIf(session => session("status").as[Int].equals(404)) {
        http("Create user")
          .post("/api/v1/user")
          .headers(Headers.default)
          .header("Content-Type", "application/json")
          .basicAuth("#{adminId}", "#{adminPassword}")
          .body(StringBody(
            """{"entity-type":"user","id":"#{user}","properties":{"firstName":null,"lastName":null,"password":"#{password}","groups":["""" +
              groupName +
              """"],"company":null,"email":"devnull@nuxeo.com","username":"#{user}"},"extendedGroups":[{"name":"members","label":"Members group","url":"group/members"}],"isAdministrator":false,"isAnonymous":false}"""))
          .check(status.in(201).saveAs("status"))
      }
  }

  def deleteUser = () => {
    http("Delete user")
      .delete("/api/v1/user/#{user}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .check(status.in(204, 404))
  }

  // When status is 200 it already exists, 201 otherwhise
  def createGroupIfNotExists = (groupName: String) => {
    exec(
      http("Check if group exists")
        .get("/api/v1/group/" + groupName)
        .headers(Headers.base)
        .header("Content-Type", "application/json")
        .basicAuth("#{adminId}", "#{adminPassword}")
        .check(status.in(200, 404).saveAs("status")))
      .doIf(session => session("status").as[Int].equals(404)) {
        http("Create group")
          .post("/api/v1/group")
          .headers(Headers.default)
          .header("Content-Type", "application/json")
          .basicAuth("#{adminId}", "#{adminPassword}")
          .body(StringBody(
            """{"entity-type":"group","groupname":"""" + groupName + """", "groupLabel": "Gatling group"}"""))
          .check(status.in(201).saveAs("status"))
      }
  }

  def deleteGroup = (groupName: String) => {
    http("Delete group")
      .delete("/api/v1/group/" + groupName)
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .check(status.in(204, 404))
  }


  def grantReadWritePermission = (path: String, principal: String) => {
    http("Grant write permission")
      .post(Constants.API_PATH + path + "/@op/Document.SetACE")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .headers(Headers.base)
      .header("Content-Type", "application/json")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .body(StringBody( """{"params":{"permission": "ReadWrite", "user": """" + principal + """"}}""".stripMargin))
      .check(status.in(200))
  }

  def waitForAsyncJobs = () => {
    http("Wait For Async")
      .post(Constants.API_MANAGEMENT + "/search/wait")
      .basicAuth("#{adminId}", "#{adminPassword}")
      .headers(Headers.base)
      .header("content-type", "application/json")
      .queryParam("timeoutSecond", 3600)
      .queryParam("waitForAudit", true)
      .queryParam("waitForBulkService", true)
      .queryParam("refresh", true)
  }

  def reindexAll = () => {
    exitBlockOnFail (
      http("Reindex All repository")
        .post(Constants.AUTOMATION_PATH + "/Search.Index")
        .basicAuth("#{adminId}", "#{adminPassword}")
        .headers(Headers.base)
        .header("content-type", "application/json")
        .body(StringBody( """{"params":{},"context":{}}""")),
      waitForAsyncJobs(),
    )
  }

}
