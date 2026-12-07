package app.hermob.core.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.OffsetDateTime

/** What a live chat is doing, from the status word of `session.active_list`. Contract section 18. */
enum class LiveState { WAITING, WORKING, IDLE, UNKNOWN }

/**
 * One row of `session.active_list`: a chat loaded in the gateway process right now. `id` is the
 * same value `session.list` calls `session_id` (LIVE 2026-11-27).
 */
data class LiveChat(
    val sessionId: String,
    val title: String?,
    val source: String?,
    /** The raw word, kept so a new one can be logged instead of guessed at. */
    val status: String,
    val lastActiveAt: Double?,
    val messageCount: Long,
) {
    /**
     * `waiting`: blocked on an approval or a question (SRC `session_registry.py` `_session_live_status`).
     * `starting`, `working`, `streaming`, `resuming` all mean the agent is busy. A word this app
     * does not know is [LiveState.UNKNOWN], never a made-up state.
     */
    val state: LiveState
        get() = when (status) {
            "waiting" -> LiveState.WAITING
            "working", "starting", "streaming", "resuming" -> LiveState.WORKING
            "idle" -> LiveState.IDLE
            else -> LiveState.UNKNOWN
        }

    fun toSessionRow() = SessionRow(
        sessionId = sessionId, title = title, source = source, preview = null,
        messageCount = messageCount, running = state == LiveState.WORKING || state == LiveState.WAITING, lastActiveAt = lastActiveAt,
    )

    companion object {
        fun listFromResult(result: JsonObject): List<LiveChat> =
            result.array("sessions")?.mapNotNull { row ->
                val o = row as? JsonObject ?: return@mapNotNull null
                val id = o.string("id") ?: return@mapNotNull null
                LiveChat(
                    sessionId = id,
                    title = o.string("title")?.takeIf { it.isNotBlank() },
                    source = o.string("source"),
                    status = o.string("status").orEmpty(),
                    lastActiveAt = o.double("last_active") ?: o.double("started_at"),
                    messageCount = o.long("message_count") ?: 0,
                )
            }.orEmpty()
    }
}

/** One subscription window of a provider login, e.g. the 5-hour session or the week. */
data class UsageWindow(val label: String, val usedPercent: Double, val resetsAt: String?, val scope: String?) {
    /** For a bar. The gateway's number is shown as is in text; only the bar is clamped. */
    val fraction: Float get() = (usedPercent / 100.0).coerceIn(0.0, 1.0).toFloat()

    fun resetsAtEpochSeconds(): Long? = resetsAt?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }
}

/**
 * The plan usage of the provider a profile currently runs on, from `model.options {refresh: true}`.
 * [windows] is empty when the provider reports no plan limit (API key login, or a credential pool
 * whose accounts carry no numbers). Contract section 18.
 */
data class PlanUsage(val slug: String, val name: String, val windows: List<UsageWindow>) {
    /**
     * Whether two reads are the same login: the same provider, and first windows that reset at
     * the same moment. The gateway's reset time wobbles by a second or so between reads (LIVE:
     * 08:19:59.7 and 08:20:00.4 for one login), so "same moment" has a tolerance, and the
     * percentages are not compared at all.
     */
    fun sameLogin(other: PlanUsage): Boolean {
        if (slug != other.slug) return false
        val a = windows.firstOrNull()?.resetsAtEpochSeconds()
        val b = other.windows.firstOrNull()?.resetsAtEpochSeconds()
        return if (a == null || b == null) a == b else kotlin.math.abs(a - b) <= SAME_RESET_SECONDS
    }

    companion object {
        /** Two logins whose windows reset within this many seconds of each other would be merged. Unlikely, and harmless next to a split card. */
        const val SAME_RESET_SECONDS = 120L

        /** Null when the reply names no current provider. */
        fun fromModelOptions(result: JsonObject): PlanUsage? {
            val providers = result.array("providers")?.mapNotNull { it as? JsonObject } ?: return null
            val current = providers.firstOrNull { it.bool("is_current") == true }
                ?: result.string("provider")?.takeIf { it.isNotBlank() }?.let { slug -> providers.firstOrNull { it.string("slug") == slug } }
                ?: return null
            val slug = current.string("slug") ?: return null
            val windows = current.obj("usage").array("windows")?.mapNotNull { w ->
                val o = w as? JsonObject ?: return@mapNotNull null
                val label = o.string("label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val used = o.double("used_percent") ?: return@mapNotNull null
                UsageWindow(label, used, o.string("resets_at"), o.string("scope"))
            }.orEmpty()
            return PlanUsage(slug, current.string("name")?.takeIf { it.isNotBlank() } ?: slug, windows)
        }
    }
}

/** Pure rules of the home page, kept here so they are unit tested. */
object HomeRules {
    /** The one dot of an agent tile. A chat that waits for the owner outranks a busy one. Null: no dot. */
    fun dot(states: List<LiveState>): LiveState? = when {
        LiveState.WAITING in states -> LiveState.WAITING
        LiveState.WORKING in states -> LiveState.WORKING
        else -> null
    }

    /** The owner's order, with agents that are new on the gateway at the end and gone ones dropped. */
    fun mergeOrder(saved: List<String>, current: List<String>): List<String> {
        val kept = saved.distinct().filter { it in current }
        return kept + current.filter { it !in kept }
    }

    /** Reads grouped by login, in first-seen order. See [PlanUsage.sameLogin]. */
    fun <T> groupByLogin(items: List<T>, usage: (T) -> PlanUsage): List<List<T>> {
        val groups = ArrayList<MutableList<T>>()
        for (item in items) {
            val home = groups.firstOrNull { usage(it.first()).sameLogin(usage(item)) }
            if (home != null) home += item else groups += mutableListOf(item)
        }
        return groups
    }

    fun move(order: List<String>, from: Int, to: Int): List<String> {
        if (from !in order.indices || to !in order.indices || from == to) return order
        return order.toMutableList().apply { add(to, removeAt(from)) }
    }
}

/** `model.options` with a refresh, the only form that returned usage numbers (LIVE 2026-11-27). */
fun Requests.modelOptionsRefresh(): JsonObject = buildJsonObject { put("refresh", true) }

/** `session.active_list` takes no params the app needs. */
fun Requests.activeList(): JsonObject = buildJsonObject { }
