package org.codeperch.analysis.idea

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpCallInfoOrNull
import com.intellij.openapi.project.Project
import kotlinx.serialization.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.coroutines.coroutineContext

/** IDEA 提供真正的调用路由。客户端传入的路径只作比对，不能用来打开项目或文件。 */
class ReviewTools : McpToolset {
    private suspend fun routed(vararg fields: String, optional: Set<String> = emptySet(), numbers: Set<String> = emptySet(), call: suspend (Project) -> JsonObject): String {
        val info = coroutineContext.mcpCallInfoOrNull
        val project = info?.project
        val args = info?.rawArguments
        val path = args?.get("projectPath") as? JsonPrimitive
        if (project == null || project.isDisposed || path?.isString != true || path.content.length > 4096 ||
            project.basePath == null) return error("WRONG_PROJECT")
        val matches = try {
            val requested = Path.of(path.content)
            requested.isAbsolute && requested.normalize() == Path.of(project.basePath!!).normalize()
        } catch (_: InvalidPathException) { false }
        if (!matches) return error("WRONG_PROJECT")
        val required = setOf("projectPath", *fields)
        if (!args.keys.containsAll(required) || args.keys.any { it !in required && it !in optional }) return error("UNSUPPORTED")
        for ((name, value) in args) {
            val scalar = value as? JsonPrimitive ?: return error("INVALID_REQUEST")
            if (name in numbers) {
                if (scalar.isString || scalar.intOrNull == null) return error("INVALID_REQUEST")
            } else if (!scalar.isString) return error("INVALID_REQUEST")
        }
        return call(project).toString()
    }

    private fun error(code: String) = buildJsonObject { put("error", code) }.toString()

    @McpTool
    @McpDescription("Read CodePerch protocol and file versions and implemented operations for the routed project.")
    suspend fun codeperch_analysis_capabilities(): String = routed {
        buildJsonObject {
            put("protocolVersion", "1.0")
            put("schemaVersion", 1)
            val supported = GrantSelection.supportsSelectionSharing()
            putJsonArray("operations") {
                add("codeperch_analysis_capabilities")
                if (supported) {
                    add("codeperch_analysis_context")
                    add("codeperch_analysis_create")
                    add("codeperch_analysis_list")
                    add("codeperch_analysis_read")
                    add("codeperch_analysis_requests")
                    add("codeperch_analysis_claim")
                    add("codeperch_analysis_apply")
                }
            }
            putJsonArray("sources") { if (supported) add("WORKTREE_LOCATION") }
            if (supported) put("selectionTtlSeconds", 120)
            else put("missing", "RESTRICTED_TOOL_CATALOG_UNVERIFIED")
        }
    }

    @McpTool
    @McpDescription("Read only the versioned source location explicitly shared by the user in this project.")
    suspend fun codeperch_analysis_context(): String = routed { project ->
        if (!GrantSelection.supportsSelectionSharing()) return@routed buildJsonObject { put("error", "UNSUPPORTED") }
        val grant = project.getService(AnalysisSession::class.java).grant.current()
        buildJsonObject {
            if (grant == null) {
                put("error", "STALE_SELECTION")
            } else {
                val source = grant.source()
                put("selectionId", grant.selectionId())
                put("expiresAt", grant.expiresAt().toString())
                put("contentBasis", "DOCUMENT_UTF8")
                put("path", source.path())
                put("sha256", source.sha256())
                put("fromLine", source.fromLine())
                put("toLine", source.toLine())
            }
        }
    }

    @McpTool
    @McpDescription("Save one local review question with a creation-enabled selection and an idempotency key.")
    suspend fun codeperch_analysis_create(selectionId: String, question: String, clientRequestId: String): String =
        routed("selectionId", "question", "clientRequestId") { project ->
            if (!GrantSelection.supportsSelectionSharing()) return@routed buildJsonObject { put("error", "UNSUPPORTED") }
            val session = project.getService(AnalysisSession::class.java)
            try {
                val receipt = withContext(Dispatchers.IO) {
                    session.store().create(session.grant, selectionId, question, clientRequestId)
                }
                session.createdInBackground(receipt.analysisId())
                buildJsonObject {
                    put("analysisId", receipt.analysisId())
                    put("revision", receipt.revision())
                }
            } catch (failure: IOException) {
                val exposed = setOf("INVALID_REQUEST", "WRITE_NOT_GRANTED", "STALE_SELECTION", "GRANT_CONSUMED",
                    "REQUEST_CONFLICT", "BUSY")
                buildJsonObject { put("error", failure.message?.takeIf { it in exposed } ?: "READ_WRITE_ERROR") }
            }
        }

    @McpTool
    @McpDescription("List only the redacted reviews currently shared in this project. Pass the returned cursor for the next page.")
    suspend fun codeperch_analysis_list(cursor: String = ""): String = routed(optional = setOf("cursor")) { project ->
        if (!GrantSelection.supportsSelectionSharing()) return@routed buildJsonObject { put("error", "UNSUPPORTED") }
        try {
            val page = project.getService(AnalysisSession::class.java).shared.list(cursor)
            buildJsonObject {
                putJsonArray("items") {
                    page.items().forEach { item -> addJsonObject {
                        put("analysisId", item.analysisId())
                        put("revision", item.revision())
                        put("expiresAt", item.expiresAt().toString())
                    } }
                }
                page.nextCursor()?.let { put("nextCursor", it) }
            }
        } catch (stale: IOException) {
            buildJsonObject { put("error", "STALE_CURSOR") }
        }
    }

    @McpTool
    @McpDescription("List pending request identifiers from user-approved, current review snapshots in this project.")
    suspend fun codeperch_analysis_requests(analysisId: String = "", cursor: String = ""): String =
        routed(optional = setOf("analysisId", "cursor")) { project ->
            if (!GrantSelection.supportsSelectionSharing()) return@routed buildJsonObject { put("error", "UNSUPPORTED") }
            val session = project.getService(AnalysisSession::class.java)
            try {
                val page = withContext(Dispatchers.IO) { session.shared.requests(session.store(), analysisId, cursor) }
                buildJsonObject {
                    putJsonArray("items") {
                        page.items().forEach { item -> addJsonObject {
                            put("analysisId", item.analysisId())
                            put("revision", item.revision())
                            put("requestId", item.requestId())
                            put("questionId", item.questionId())
                        } }
                    }
                    page.nextCursor()?.let { put("nextCursor", it) }
                }
            } catch (failure: IOException) {
                val code = failure.message?.takeIf { it == "STALE_CURSOR" || it == "INVALID_REQUEST" } ?: "READ_WRITE_ERROR"
                buildJsonObject { put("error", code) }
            }
        }

    private suspend fun changeRequest(project: Project, analysisId: String, change: (AnalysisSession) -> JsonObject): JsonObject {
        if (!GrantSelection.supportsSelectionSharing()) return buildJsonObject { put("error", "UNSUPPORTED") }
        val session = project.getService(AnalysisSession::class.java)
        return try {
            val result = withContext(Dispatchers.IO) { change(session) }
            session.changedInBackground(analysisId)
            result
        } catch (failure: IOException) {
            val exposed = setOf("INVALID_REQUEST", "INVALID_REFERENCE", "WRITE_NOT_GRANTED", "BUSY", "REVISION_CONFLICT",
                "REQUEST_NOT_PENDING", "REQUEST_CONFLICT", "LEASE_EXPIRED", "LIMIT_EXCEEDED")
            buildJsonObject { put("error", failure.message?.takeIf { it in exposed } ?: "READ_WRITE_ERROR") }
        }
    }

    @McpTool
    @McpDescription("Claim the single request explicitly approved for a cited reply. Keep the returned token private.")
    suspend fun codeperch_analysis_claim(analysisId: String, requestId: String, clientId: String): String =
        routed("analysisId", "requestId", "clientId") { project ->
            changeRequest(project, analysisId) { session ->
                val lease = session.store().claim(session.shared, analysisId, requestId, clientId)
                buildJsonObject {
                    put("leaseToken", lease.leaseToken())
                    put("baseRevision", lease.baseRevision())
                    put("expiresAt", java.time.Instant.ofEpochMilli(lease.expiresAt()).toString())
                }
            }
        }

    @McpTool
    @McpDescription("Submit one cited interpretation (kind=finding) or follow-up (kind=followUp) for the leased question.")
    suspend fun codeperch_analysis_apply(analysisId: String, requestId: String, leaseToken: String, baseRevision: Int,
                                         proposalId: String, kind: String, evidenceId: String, text: String): String =
        routed("analysisId", "requestId", "leaseToken", "baseRevision", "proposalId", "kind", "evidenceId", "text",
            numbers = setOf("baseRevision")) { project ->
            changeRequest(project, analysisId) { session ->
                val ack = session.store().apply(session.shared, analysisId, requestId, leaseToken, baseRevision,
                    proposalId, kind, evidenceId, text)
                buildJsonObject {
                    put("receiptId", ack.receiptId())
                    put("resultId", ack.resultId())
                    put("revision", ack.revision())
                }
            }
        }

    @McpTool
    @McpDescription("Read the exact approved review snapshot, or its cited evidence and findings for one question.")
    suspend fun codeperch_analysis_read(analysisId: String, questionId: String = ""): String =
        routed("analysisId", optional = setOf("questionId")) { project ->
            if (!GrantSelection.supportsSelectionSharing()) return@routed buildJsonObject { put("error", "UNSUPPORTED") }
            if (analysisId.length !in 1..96 || questionId.length > 96)
                return@routed buildJsonObject { put("error", "INVALID_REQUEST") }
            val snapshot = try {
                project.getService(AnalysisSession::class.java).shared.read(analysisId)
            } catch (unshared: IOException) {
                return@routed buildJsonObject { put("error", "REVIEW_NOT_SHARED") }
            }
            val doc = Json.parseToJsonElement(snapshot.json()).jsonObject
            if (questionId.isEmpty()) return@routed buildJsonObject {
                put("review", doc)
                put("truncated", false)
            }
            val q = doc.getValue("questions").jsonArray.firstOrNull { it.jsonObject["id"]?.jsonPrimitive?.content == questionId }
                ?: return@routed buildJsonObject { put("error", "INVALID_REFERENCE") }
            buildJsonObject {
                put("analysisId", snapshot.analysisId())
                put("revision", snapshot.revision())
                put("question", q)
                put("anchors", doc.getValue("anchors"))
                put("evidence", doc.getValue("evidence"))
                put("findings", JsonArray(doc.getValue("findings").jsonArray.filter {
                    it.jsonObject["questionId"]?.jsonPrimitive?.content == questionId
                }))
                put("truncated", false)
            }
        }
}
