package app.hermob.core.chat

import app.hermob.core.protocol.EventEnvelope
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.MediaReferenceParser
import app.hermob.core.protocol.TranscriptRow

sealed interface TimelineItem {
    val key: String

    enum class Delivery { SENDING, SENT, UNCERTAIN, FAILED }

    data class User(
        override val key: String,
        val text: String,
        val delivery: Delivery,
        val submissionId: String?,
        /** Names of files sent with this message, known only for messages sent from this phone. */
        val attachments: List<String> = emptyList(),
    ) : TimelineItem

    data class Assistant(
        override val key: String,
        val text: String,
        val streaming: Boolean,
        /** Absolute host paths from `MEDIA:` lines. The only paths a download may ever use. */
        val media: List<String> = emptyList(),
        val failed: Boolean = false,
    ) : TimelineItem

    /** [PAST] is a tool call read from history: the transcript does not say how it ended. */
    enum class ToolState { RUNNING, DONE, FAILED, PAST }

    data class Tool(override val key: String, val name: String, val context: String?, val state: ToolState) : TimelineItem

    enum class ApprovalState { PENDING, RESPONDING, SETTLED }

    data class Approval(
        override val key: String,
        val promptId: String,
        val executionGeneration: Long?,
        val command: String,
        val description: String?,
        val choices: List<String>,
        val state: ApprovalState,
    ) : TimelineItem

    /** A question from the agent. Answered with free text, one choice, or several when [multiSelect]. */
    data class Clarify(
        override val key: String,
        val promptId: String,
        val executionGeneration: Long?,
        val question: String,
        val choices: List<String>,
        val multiSelect: Boolean,
        val state: ApprovalState,
    ) : TimelineItem

    /** Output of a command that ran on the gateway without a model turn. Shown on this phone only. */
    data class Note(override val key: String, val text: String) : TimelineItem
}

/**
 * What one chat screen shows. Changed only by the pure functions below, so duplicate, late and
 * out-of-order frames can be unit tested against real captures.
 */
data class ChatTimeline(
    val items: List<TimelineItem> = emptyList(),
    val running: Boolean = false,
    val thinking: Boolean = false,
    val executionGeneration: Long? = null,
    val lastSeq: Long? = null,
    /** The session's replay epoch, needed for `session.events.since`. */
    val replayEpoch: String? = null,
    val olderCursor: String? = null,
) {
    /**
     * Start of a rebuild from the server snapshot: forget everything built from live events
     * (it may have gaps) and accept only events newer than the snapshot.
     */
    fun resetToSnapshot(lastSequence: Long?, replayEpoch: String?): ChatTimeline = copy(
        items = items.filter { it.key.startsWith("row:") || it is TimelineItem.User },
        lastSeq = lastSequence,
        replayEpoch = replayEpoch,
        thinking = false,
    )

    private val counter: Int get() = items.size

    /** Replaces history with server rows (oldest first) and keeps local messages the server does not have yet. */
    fun withTranscript(rows: List<TranscriptRow>, olderCursor: String?): ChatTimeline {
        val fromServer = uniqueKeys(rows.mapIndexedNotNull(::itemOf), emptySet())
        val known = rows.mapNotNull { it.submissionId }.toSet()
        val serverKeys = fromServer.map { it.key }.toSet()
        // Kept after the server rows: local messages the server does not have yet, and whatever
        // live events built since the last snapshot (a turn that is still running).
        val local = items.filter { item ->
            when {
                item.key in serverKeys || item.key.startsWith("row:") -> false
                item is TimelineItem.User -> item.submissionId != null && item.submissionId !in known
                else -> true
            }
        }
        return copy(items = fromServer + local, olderCursor = olderCursor)
    }

    fun withOlder(rows: List<TranscriptRow>, olderCursor: String?): ChatTimeline {
        val existing = items.map { it.key }.toSet()
        val older = uniqueKeys(rows.mapIndexedNotNull { i, r -> itemOf(-1 - i, r) }.filter { it.key !in existing }, existing)
        return copy(items = older + items, olderCursor = olderCursor)
    }

    /**
     * Keys must be unique: the list on screen crashes on a repeated one. A real transcript can
     * hold the same `tool_call_id` on two rows (seen live in a long, compressed chat), so a
     * repeat keeps its row and gets a numbered key.
     */
    private fun uniqueKeys(rows: List<TimelineItem>, taken: Set<String>): List<TimelineItem> {
        val seen = HashSet(taken)
        return rows.map { item ->
            if (seen.add(item.key)) return@map item
            var n = 2
            while (!seen.add("${item.key}#$n")) n++
            val key = "${item.key}#$n"
            when (item) {
                is TimelineItem.Tool -> item.copy(key = key)
                is TimelineItem.User -> item.copy(key = key)
                is TimelineItem.Assistant -> item.copy(key = key)
                is TimelineItem.Approval -> item.copy(key = key)
                is TimelineItem.Clarify -> item.copy(key = key)
                is TimelineItem.Note -> item.copy(key = key)
            }
        }
    }

    /** Approvals that were already waiting when the client (re)subscribed. */
    fun withPendingPrompts(prompts: List<GatewayEvent>, running: Boolean, executionGeneration: Long?): ChatTimeline {
        var next = copy(running = running, executionGeneration = executionGeneration ?: this.executionGeneration)
        // Anything still marked pending that the server no longer lists was settled while we were away.
        val open = prompts.mapNotNull {
            when (it) {
                is GatewayEvent.ApprovalRequest -> it.promptId
                is GatewayEvent.ClarifyRequest -> it.promptId
                else -> null
            }
        }.toSet()
        next = next.copy(items = next.items.map {
            when {
                it is TimelineItem.Approval && it.state != TimelineItem.ApprovalState.SETTLED && it.promptId !in open -> it.copy(state = TimelineItem.ApprovalState.SETTLED)
                it is TimelineItem.Clarify && it.state != TimelineItem.ApprovalState.SETTLED && it.promptId !in open -> it.copy(state = TimelineItem.ApprovalState.SETTLED)
                else -> it
            }
        }.map { if (it is TimelineItem.Assistant && it.streaming && !running) it.copy(streaming = false) else it })
        prompts.forEach { next = next.reduce(it) }
        return next
    }

    fun withLocalMessage(text: String, submissionId: String, attachments: List<String> = emptyList()): ChatTimeline =
        copy(items = items + TimelineItem.User("sub:$submissionId", text, TimelineItem.Delivery.SENDING, submissionId, attachments), running = true)

    fun withNote(text: String): ChatTimeline = copy(items = items + TimelineItem.Note("note:$counter:${text.hashCode()}", text))

    fun withDelivery(submissionId: String, delivery: TimelineItem.Delivery): ChatTimeline =
        copy(items = items.map { if (it is TimelineItem.User && it.submissionId == submissionId) it.copy(delivery = delivery) else it })

    /** Sets the state of the approval or clarify card with this prompt id. */
    fun withApprovalState(promptId: String, state: TimelineItem.ApprovalState): ChatTimeline =
        copy(items = items.map {
            when {
                it is TimelineItem.Approval && it.promptId == promptId -> it.copy(state = state)
                it is TimelineItem.Clarify && it.promptId == promptId -> it.copy(state = state)
                else -> it
            }
        })

    /** Applies one session event. A frame at or below the last applied `seq` is a duplicate and changes nothing. */
    fun apply(envelope: EventEnvelope): ChatTimeline {
        val seq = envelope.seq
        if (seq != null && lastSeq != null && seq <= lastSeq) return this
        val base = copy(
            lastSeq = seq ?: lastSeq,
            replayEpoch = envelope.replayEpoch ?: replayEpoch,
            executionGeneration = envelope.executionGeneration ?: executionGeneration,
        )
        return base.reduce(envelope.event)
    }

    private fun reduce(event: GatewayEvent): ChatTimeline = when (event) {
        is GatewayEvent.MessageStart -> closeStreaming().copy(running = true)
        is GatewayEvent.ThinkingDelta -> copy(thinking = true, running = true)
        is GatewayEvent.MessageDelta ->
            if (event.text == null) closeStreaming() else appendText(event.text).copy(thinking = false, running = true)
        is GatewayEvent.MessageComplete -> complete(event)
        is GatewayEvent.ToolGenerating -> copy(thinking = true)
        is GatewayEvent.ToolStart -> closeStreaming().upsert(
            TimelineItem.Tool("tool:${event.toolId}", event.name, event.context, TimelineItem.ToolState.RUNNING)
        ).copy(thinking = false)
        is GatewayEvent.ToolComplete -> upsert(
            TimelineItem.Tool(
                "tool:${event.toolId}", event.name,
                (items.firstOrNull { it.key == "tool:${event.toolId}" } as? TimelineItem.Tool)?.context,
                if (event.isError) TimelineItem.ToolState.FAILED else TimelineItem.ToolState.DONE,
            )
        )
        is GatewayEvent.ApprovalRequest -> closeStreaming().upsert(
            TimelineItem.Approval(
                "approval:${event.promptId}", event.promptId, event.executionGeneration ?: executionGeneration,
                event.command, event.description, event.choices, TimelineItem.ApprovalState.PENDING,
            )
        ).copy(thinking = false)
        is GatewayEvent.ClarifyRequest -> closeStreaming().upsert(
            TimelineItem.Clarify(
                "clarify:${event.promptId}", event.promptId, event.executionGeneration ?: executionGeneration,
                event.question, event.choices, event.multiSelect, TimelineItem.ApprovalState.PENDING,
            )
        ).copy(thinking = false)
        is GatewayEvent.PromptSettled -> withApprovalState(event.promptId, TimelineItem.ApprovalState.SETTLED)
        is GatewayEvent.SessionInfo -> copy(
            running = event.running ?: running,
            executionGeneration = event.executionGeneration ?: executionGeneration,
        ).let { if (event.running == false) it.closeStreaming().copy(thinking = false) else it }
        is GatewayEvent.Notice ->
            if (event.isError && event.message.isNotBlank()) copy(items = items + TimelineItem.Assistant("notice:$counter", event.message, streaming = false, failed = true)) else this
        else -> this
    }

    private fun complete(event: GatewayEvent.MessageComplete): ChatTimeline {
        val failed = event.status == "error"
        val streamingIndex = items.indexOfLast { it is TimelineItem.Assistant && it.streaming }
        var next = this
        if (streamingIndex >= 0) {
            val current = items[streamingIndex] as TimelineItem.Assistant
            next = copy(items = items.toMutableList().also { it[streamingIndex] = finalize(current.copy(streaming = false, failed = failed)) })
        } else {
            val text = event.text.ifBlank { event.error.orEmpty() }
            val last = items.lastOrNull()
            // Nothing was streamed for this turn (joined late, or a non-streaming reply): show the final text once.
            val alreadyShown = last is TimelineItem.Assistant && last.text.trim() == MediaReferenceParser.parse(text).text.trim()
            if (text.isNotBlank() && !alreadyShown) {
                next = copy(items = items + finalize(TimelineItem.Assistant("done:${lastSeq ?: counter}", text, streaming = false, failed = failed)))
            }
        }
        val submission = event.submissionId
        if (submission != null) next = next.withDelivery(submission, TimelineItem.Delivery.SENT)
        return next.copy(running = false, thinking = false)
    }

    private fun finalize(item: TimelineItem.Assistant): TimelineItem.Assistant {
        val parsed = MediaReferenceParser.parse(item.text)
        // Text after a tool call arrives with leading blank lines.
        return item.copy(text = parsed.text.trim('\n', '\r'), media = parsed.references)
    }

    private fun appendText(text: String): ChatTimeline {
        val last = items.lastOrNull()
        return if (last is TimelineItem.Assistant && last.streaming) {
            copy(items = items.dropLast(1) + last.copy(text = last.text + text))
        } else {
            copy(items = items + TimelineItem.Assistant("live:${lastSeq ?: counter}", text, streaming = true))
        }
    }

    private fun closeStreaming(): ChatTimeline =
        if (items.none { it is TimelineItem.Assistant && it.streaming }) this
        else copy(items = items.map { if (it is TimelineItem.Assistant && it.streaming) finalize(it.copy(streaming = false)) else it })

    private fun upsert(item: TimelineItem): ChatTimeline {
        val index = items.indexOfFirst { it.key == item.key }
        return if (index < 0) copy(items = items + item) else copy(items = items.toMutableList().also { it[index] = item })
    }

    private fun itemOf(index: Int, row: TranscriptRow): TimelineItem? = when (row.role) {
        "user" -> TimelineItem.User("row:${row.rowId ?: "u$index"}", row.text, TimelineItem.Delivery.SENT, row.submissionId)
        "assistant" -> if (row.text.isBlank()) null else {
            val parsed = MediaReferenceParser.parse(row.text)
            TimelineItem.Assistant("row:${row.rowId ?: "a$index"}", parsed.text, streaming = false, media = parsed.references)
        }
        "tool" -> TimelineItem.Tool("tool:${row.toolCallId ?: "t$index"}", row.toolName ?: "tool", row.toolContext, TimelineItem.ToolState.PAST)
        else -> null
    }
}
