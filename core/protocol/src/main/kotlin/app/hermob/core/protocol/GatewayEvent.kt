package app.hermob.core.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * `params` of an event frame, and also one entry of `session.events.since.events`.
 * Global events (`sessions.changed`, `gateway.ready`, ...) have no session id and no seq.
 */
data class EventEnvelope(
    val type: String,
    val sessionId: String?,
    val seq: Long?,
    val replayEpoch: String?,
    val authorityEpoch: Long?,
    val executionGeneration: Long?,
    val admissionId: String?,
    val payload: JsonObject,
) {
    val event: GatewayEvent by lazy(LazyThreadSafetyMode.NONE) { GatewayEvent.decode(type, payload) }

    companion object {
        fun fromParams(params: JsonObject): EventEnvelope? {
            val type = params.string("type") ?: return null
            return EventEnvelope(
                type = type,
                sessionId = params.string("session_id"),
                seq = params.long("seq"),
                replayEpoch = params.string("replay_epoch"),
                authorityEpoch = params.long("authority_epoch"),
                executionGeneration = params.long("execution_generation"),
                admissionId = params.string("admission_id"),
                payload = params.obj("payload") ?: JsonObject(emptyMap()),
            )
        }
    }
}

/** Typed payloads for the events the app acts on. Field lists: contract sections 7 and 15. */
sealed interface GatewayEvent {
    data class GatewayReady(val sessionAuthority: Boolean, val replayEpoch: String?) : GatewayEvent

    data class MessageStart(val turnId: String?) : GatewayEvent

    /** [text] null marks a segment boundary. [offset] counts UTF-16 units. */
    data class MessageDelta(val text: String?, val turnId: String?, val segment: Long?, val offset: Long?) : GatewayEvent

    data class MessageComplete(
        val text: String,
        val status: String?,
        val outcome: String?,
        val error: String?,
        val submissionId: String?,
        val rowIds: List<Long>,
    ) : GatewayEvent

    data class ThinkingDelta(val text: String?) : GatewayEvent

    data class ToolGenerating(val name: String?) : GatewayEvent

    data class ToolStart(val toolId: String, val name: String, val context: String?, val args: JsonObject?) : GatewayEvent

    data class ToolProgress(val toolId: String?, val name: String?, val message: String?, val percent: Double?) : GatewayEvent

    data class ToolComplete(
        val toolId: String,
        val name: String,
        val isError: Boolean,
        val result: String?,
        val durationSeconds: Double?,
        val imagePath: String?,
    ) : GatewayEvent

    data class ApprovalRequest(
        val promptId: String,
        val executionGeneration: Long?,
        val command: String,
        val description: String?,
        val choices: List<String>,
        val timeoutSeconds: Long?,
    ) : GatewayEvent

    data class ClarifyRequest(
        val promptId: String,
        val executionGeneration: Long?,
        val question: String,
        val choices: List<String>,
        val multiSelect: Boolean,
        val timeoutSeconds: Long?,
    ) : GatewayEvent

    /** `approval.settled` or `clarify.settled`: answered here or by another client. */
    data class PromptSettled(val promptId: String) : GatewayEvent

    data class SessionInfo(val running: Boolean?, val revision: Long?, val executionGeneration: Long?) : GatewayEvent

    /** [sessionId] is the payload's own copy. The envelope does not always carry one for this event. */
    data class SessionTitle(val title: String, val sessionId: String? = null) : GatewayEvent

    /** The replay ring no longer holds what this client missed. Rebuild from the transcript. */
    data class ReplayGap(val replayEpoch: String?, val latestSeq: Long?) : GatewayEvent

    data class Notice(val isError: Boolean, val message: String) : GatewayEvent

    /** Global hint that some session list changed. Carries nothing the app trusts. */
    data object SessionsChanged : GatewayEvent

    /** Known to exist but unused, or newer than this app. Always safe to drop. */
    data class Ignored(val type: String) : GatewayEvent

    companion object {
        fun decode(type: String, p: JsonObject): GatewayEvent = when (type) {
            "gateway.ready" -> GatewayReady(p.bool("session_authority") == true, p.string("replay_epoch"))
            "message.start" -> MessageStart(p.string("turn_id"))
            "message.delta" -> MessageDelta(p.string("text"), p.string("turn_id"), p.long("segment"), p.long("offset"))
            "message.complete" -> {
                val turn = p.obj("persisted_turn")
                MessageComplete(
                    text = p.string("text") ?: p.string("content").orEmpty(),
                    status = p.string("status"),
                    outcome = p.string("outcome"),
                    error = p.string("error"),
                    submissionId = turn.string("submission_id"),
                    rowIds = turn.array("row_ids").longs(),
                )
            }
            "thinking.delta", "reasoning.delta" -> ThinkingDelta(p.string("text"))
            "tool.generating" -> ToolGenerating(p.string("name"))
            "tool.start" -> required(type, p.string("tool_id"), p.string("name")) { id, name ->
                ToolStart(id, name, p.string("context"), p.obj("args"))
            }
            "tool.progress" -> ToolProgress(p.string("tool_id"), p.string("name"), p.string("message"), p.double("percent"))
            "tool.complete" -> required(type, p.string("tool_id"), p.string("name")) { id, name ->
                ToolComplete(id, name, p.bool("is_error") == true, p.string("result"), p.double("duration_s"), p.string("image_path"))
            }
            "approval.request" -> required(type, p.string("prompt_id"), p.string("command")) { id, command ->
                ApprovalRequest(id, p.long("execution_generation"), command, p.string("description"), p.strings("choices"), p.long("timeout_s"))
            }
            "clarify.request" -> required(type, p.string("prompt_id"), p.string("question")) { id, question ->
                ClarifyRequest(id, p.long("execution_generation"), question, p.strings("choices"), p.bool("multi_select") == true, p.long("timeout_s"))
            }
            "approval.settled", "clarify.settled" -> p.string("prompt_id")?.let(::PromptSettled) ?: Ignored(type)
            "session.info" -> SessionInfo(p.bool("running"), p.long("revision"), p.long("execution_generation"))
            "session.title" -> p.string("title")?.let { SessionTitle(it, p.string("session_id")) } ?: Ignored(type)
            "session.replay_gap" -> ReplayGap(p.string("replay_epoch"), p.long("latest_seq"))
            "error" -> Notice(true, p.string("message").orEmpty())
            "notice" -> Notice(false, p.string("message").orEmpty())
            "sessions.changed" -> SessionsChanged
            else -> Ignored(type)
        }

        private inline fun required(type: String, a: String?, b: String?, build: (String, String) -> GatewayEvent): GatewayEvent =
            if (a == null || b == null) Ignored(type) else build(a, b)

        private fun JsonArray?.longs(): List<Long> =
            this?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() }.orEmpty()
    }
}

/** Result of `session.events.since`. Contract sections 10 and 15. */
data class ReplayBatch(
    val events: List<EventEnvelope>,
    val latestSeq: Long?,
    val replayEpoch: String?,
    val truncated: Boolean,
    val snapshotRequired: Boolean,
) {
    companion object {
        fun fromResult(result: JsonObject): ReplayBatch = ReplayBatch(
            events = result.array("events")?.mapNotNull { (it as? JsonObject)?.let(EventEnvelope::fromParams) }.orEmpty(),
            latestSeq = result.long("latest_seq"),
            replayEpoch = result.string("replay_epoch"),
            truncated = result.bool("truncated") == true,
            // Missing flag on an unexpected shape is treated as "rebuild", the safe side.
            snapshotRequired = result.bool("snapshot_required") ?: true,
        )
    }
}
