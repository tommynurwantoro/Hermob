package app.hermob.core.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One row of `session.list` with `picker: true`. Contract 6.2. */
data class SessionRow(
    val sessionId: String,
    val title: String?,
    val source: String?,
    val preview: String?,
    val messageCount: Long,
    val running: Boolean,
    val lastActiveAt: Double?,
) {
    /**
     * Conversations that belong to a messaging platform. Posting into them from a gateway
     * client is unverified (V10 was skipped), so the app only reads them.
     */
    val isReadOnly: Boolean get() = source !in WRITABLE_SOURCES

    /**
     * The profile's one permanent chat, the one the Desktop "Bots" list opens. The gateway keeps
     * it hidden from every chat listing and finds it by this exact title (contract section 17).
     * Its title is its identity, so the app never renames or archives it.
     */
    val isBotChat: Boolean get() = title == BOT_CHAT_TITLE

    companion object {
        const val BOT_CHAT_TITLE = "Bot Chat"

        /**
         * The Bot Chat in the reply to [Requests.sessionByTitle], or null. Desktop's rule
         * (`canonical-chat.ts` `isCanonicalBotChatHistory`): `root_title` is the identity, and
         * `title` only counts when there is no `root_title`. A long chat is compressed into a
         * newer segment whose own title differs, so the row is given the canonical title here.
         */
        fun botChatFromResult(result: JsonObject): SessionRow? {
            val canonical = result.array("sessions")?.mapNotNull { it as? JsonObject }?.firstOrNull { o ->
                val root = o.string("root_title")?.trim().orEmpty()
                root == BOT_CHAT_TITLE || (root.isEmpty() && o.string("title")?.trim() == BOT_CHAT_TITLE)
            } ?: return null
            val id = canonical.string("session_id") ?: return null
            // `running` in this reply only means "loaded on the gateway" (SRC `session_controls.py:651`), not "working".
            return listFromResult(result).firstOrNull { it.sessionId == id }?.copy(title = BOT_CHAT_TITLE, running = false)
        }

        private val WRITABLE_SOURCES = setOf("gui", "cli", "tui", "desktop", "local")

        fun listFromResult(result: JsonObject): List<SessionRow> =
            result.array("sessions")?.mapNotNull { row ->
                val o = row as? JsonObject ?: return@mapNotNull null
                val id = o.string("session_id") ?: return@mapNotNull null
                SessionRow(
                    sessionId = id,
                    title = o.string("title")?.takeIf { it.isNotBlank() },
                    source = o.string("source"),
                    preview = (o.string("last_reply") ?: o.string("preview"))?.takeIf { it.isNotBlank() },
                    messageCount = o.long("message_count") ?: 0,
                    running = o.bool("running") == true,
                    lastActiveAt = o.double("last_active_at") ?: o.double("started_at"),
                )
            }.orEmpty()
    }
}

/** An approval or clarify that is waiting for an answer. Same fields as the request event payload. */
data class PendingPrompt(val kind: String?, val event: GatewayEvent)

/** The parts of a `CanonicalSnapshot` (`session.create`, `session.resume`) the app uses. */
data class SessionSnapshot(
    val sessionId: String,
    val running: Boolean,
    val revision: Long?,
    val executionGeneration: Long?,
    val replayEpoch: String?,
    val lastSequence: Long?,
    val title: String?,
    val source: String?,
    val profileName: String?,
    val prompts: List<GatewayEvent>,
) {
    companion object {
        fun fromResult(result: JsonObject): SessionSnapshot? {
            val id = result.string("session_id") ?: return null
            val info = result.obj("info")
            return SessionSnapshot(
                sessionId = id,
                running = result.bool("running") == true,
                revision = result.long("revision"),
                executionGeneration = result.long("execution_generation"),
                replayEpoch = result.string("replay_epoch"),
                lastSequence = result.long("last_sequence"),
                // Only named fields are read. `info` also holds the system prompt and a credential hint.
                title = info.string("title"),
                source = info.string("source"),
                profileName = info.string("profile_name"),
                prompts = result.array("prompts")?.mapNotNull { p ->
                    val o = p as? JsonObject ?: return@mapNotNull null
                    when (o.string("kind")) {
                        "approval" -> GatewayEvent.decode("approval.request", o)
                        "clarify" -> GatewayEvent.decode("clarify.request", o)
                        else -> null
                    }.takeIf { it !is GatewayEvent.Ignored }
                }.orEmpty(),
            )
        }
    }
}

/** One row of `session.transcript`. Tool rows have no `row_id`. Contract section 15. */
data class TranscriptRow(
    val role: String,
    val text: String,
    val rowId: Long?,
    val submissionId: String?,
    val toolName: String?,
    val toolContext: String?,
    val toolCallId: String?,
)

/**
 * A page of `session.transcript`. With `order: "latest"` the first page holds the newest rows,
 * each page is oldest-first inside, and `next_cursor` leads to older rows (LIVE 2026-11-26).
 */
data class TranscriptPage(val rows: List<TranscriptRow>, val nextCursor: String?) {
    companion object {
        fun fromResult(result: JsonObject): TranscriptPage = TranscriptPage(
            rows = result.array("rows")?.mapNotNull { row ->
                val o = row as? JsonObject ?: return@mapNotNull null
                val role = o.string("role") ?: return@mapNotNull null
                TranscriptRow(
                    role = role,
                    text = o.string("text") ?: o.string("content").orEmpty(),
                    rowId = o.long("row_id"),
                    submissionId = o.obj("display_metadata").string("submission_id"),
                    toolName = o.string("name"),
                    toolContext = o.string("context"),
                    toolCallId = o.string("tool_call_id"),
                )
            }.orEmpty(),
            nextCursor = result.string("next_cursor"),
        )
    }
}

/** `AdmissionStatus` from `prompt.submit` and `prompt.receipt`. */
data class AdmissionStatus(val admissionId: String, val status: String?, val outcome: String?) {
    companion object {
        fun fromResult(result: JsonObject): AdmissionStatus? =
            result.string("admission_id")?.let { AdmissionStatus(it, result.string("status"), result.string("outcome")) }
    }
}

/** Params for the canonical methods the app calls. Only keys listed in the contract. */
object Requests {
    fun sessionList(scope: String, limit: Int, cursor: String? = null): JsonObject = buildJsonObject {
        put("scope", scope)
        put("limit", limit)
        put("picker", true)
        if (cursor != null) put("cursor", cursor)
    }

    fun sessionCreate(requestId: String, clientName: String, clientVersion: String): JsonObject = buildJsonObject {
        put("request_id", requestId)
        // `gui` is the source that makes the agent attach files as MEDIA: lines.
        put("source", "gui")
        putJsonObject("client") { put("name", clientName); put("version", clientVersion); put("kind", "mobile") }
    }

    /**
     * Exact-title lookup, the way Desktop finds a profile's hidden "Bot Chat". The gateway refuses
     * `scope`, `workspace` and `picker` together with `title`, so none is sent.
     */
    fun sessionByTitle(title: String): JsonObject = buildJsonObject {
        put("title", title)
        put("include_hidden", true)
    }

    fun sessionResume(sessionId: String): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("omit_messages", true)
    }

    fun transcript(sessionId: String, limit: Int, cursor: String? = null): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("limit", limit)
        put("order", "latest")
        if (cursor != null) put("cursor", cursor)
    }

    fun interrupt(sessionId: String, executionGeneration: Long): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", executionGeneration)
    }

    fun approvalRespond(sessionId: String, executionGeneration: Long, promptId: String, choice: String): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", executionGeneration)
        put("prompt_id", promptId)
        put("choice", choice)
    }

    /** [attachments] are `{path, mime}` pairs returned by `image.attach_bytes`, at most 10. */
    fun promptSubmit(sessionId: String, text: String, submissionId: String, attachments: List<ImageRef> = emptyList()): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("text", text)
        put("submission_id", submissionId)
        if (attachments.isNotEmpty()) putJsonArray("attachments") {
            attachments.forEach { addJsonObject { put("path", it.path); put("mime", it.mime) } }
        }
    }

    /** Empty [answer] means skip. For a multi-select question it is a JSON array of labels, as a string. */
    fun clarifyRespond(sessionId: String, executionGeneration: Long, promptId: String, answer: String): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", executionGeneration)
        put("prompt_id", promptId)
        put("answer", answer)
    }

    fun multiSelectAnswer(labels: List<String>): String = JsonArray(labels.map(::JsonPrimitive)).toString()

    private fun mutate(sessionId: String, requestId: String, expectedRevision: Long, operation: String, payload: JsonObject) = buildJsonObject {
        put("session_id", sessionId)
        put("request_id", requestId)
        put("expected_revision", expectedRevision)
        put("operation", operation)
        put("payload", payload)
    }

    fun rename(sessionId: String, requestId: String, expectedRevision: Long, title: String): JsonObject =
        mutate(sessionId, requestId, expectedRevision, "rename", buildJsonObject { put("title", title) })

    fun archive(sessionId: String, requestId: String, expectedRevision: Long, archived: Boolean): JsonObject =
        mutate(sessionId, requestId, expectedRevision, "archive", buildJsonObject { put("archived", archived) })

    /** [name] without the leading slash. */
    fun commandDispatch(name: String, arg: String?, sessionId: String?): JsonObject = buildJsonObject {
        put("name", name)
        if (!arg.isNullOrBlank()) put("arg", arg)
        if (sessionId != null) put("session_id", sessionId)
    }

    fun imageAttachBytes(sessionId: String, contentBase64: String, fileName: String): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("content_base64", contentBase64)
        put("filename", fileName)
    }

    /** [stagedUpload] is the object `/api/chat/file-upload` returned, unchanged. */
    fun fileAttach(sessionId: String, name: String, stagedUpload: JsonObject): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("name", name)
        put("staged_upload", stagedUpload)
    }
}

/** An image the gateway stored for a prompt: the `path` and `mime` from `image.attach_bytes`. */
data class ImageRef(val path: String, val mime: String) {
    companion object {
        fun fromResult(result: JsonObject): ImageRef? {
            val path = result.string("path") ?: return null
            val mime = result.string("mime") ?: return null
            return ImageRef(path, mime)
        }
    }
}

/** One entry of `commands.catalog.pairs`: `["/name", "description"]`. */
data class SlashCommand(val name: String, val description: String) {
    companion object {
        fun listFromResult(result: JsonObject): List<SlashCommand> =
            result.array("pairs")?.mapNotNull { pair ->
                val a = pair as? JsonArray ?: return@mapNotNull null
                val name = (a.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                if (!name.startsWith("/") || name.length < 2) return@mapNotNull null
                SlashCommand(name, (a.getOrNull(1) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty())
            }.orEmpty().distinctBy { it.name }
    }
}

/** Result of `command.dispatch`. On this wire [type] is `exec`, `send` or `skill`. */
data class CommandResult(val type: String?, val output: String?, val message: String?, val display: String?, val notice: String?) {
    companion object {
        fun fromResult(result: JsonObject) = CommandResult(
            result.string("type"), result.string("output"), result.string("message"), result.string("display"), result.string("notice"),
        )
    }
}
