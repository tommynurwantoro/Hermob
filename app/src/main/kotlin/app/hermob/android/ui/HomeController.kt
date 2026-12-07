package app.hermob.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermob.android.AppContainer
import app.hermob.android.data.ChatStore
import app.hermob.android.data.GatewayRepository
import app.hermob.android.data.ProfileLink
import app.hermob.core.model.ConnectionId
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.HomeRules
import app.hermob.core.protocol.LiveChat
import app.hermob.core.protocol.LiveState
import app.hermob.core.protocol.PlanUsage
import app.hermob.core.protocol.ProfileRow
import app.hermob.core.protocol.Requests
import app.hermob.core.protocol.SessionRow
import app.hermob.core.protocol.activeList
import app.hermob.core.protocol.modelOptionsRefresh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject

/** What the phone knows about an agent's permanent chat (contract section 17). */
sealed interface MainChat {
    data object Unknown : MainChat
    data object Loading : MainChat
    /** The gateway answered and the agent has none. The phone never creates one. */
    data object None : MainChat
    data class Known(val row: SessionRow) : MainChat
    /** The lookup failed and nothing is saved on the phone. */
    data object Failed : MainChat
}

data class AgentState(
    /** `null` while the link is still connecting: no claim either way. */
    val connected: Boolean? = null,
    val live: List<LiveChat> = emptyList(),
    val main: MainChat = MainChat.Unknown,
    val recent: List<SessionRow> = emptyList(),
    /** The tile was tapped and is waiting for the main chat lookup. */
    val opening: Boolean = false,
    /** The last tap could not reach the agent. */
    val tapError: Boolean = false,
)

/** [stale]: a later read failed, so these are the last numbers the gateway gave. */
data class LimitRead(val usage: PlanUsage, val atMillis: Long, val stale: Boolean)

/**
 * Everything the home page of one gateway shows. Holds one retained link per profile while the
 * page is visible (and for a short while after), and fills each part in on its own, so the page
 * never waits for the slowest agent. Reads only: nothing here changes a chat. Contract section 18.
 */
class HomeController(
    private val scope: CoroutineScope,
    private val container: AppContainer,
    val connectionId: ConnectionId,
    private val onOpenChat: (ProfileRow, SessionRow) -> Unit,
    private val onOpenList: (ProfileRow) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val repository = container.repository

    /** In the owner's order. */
    var profiles by mutableStateOf<List<ProfileRow>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var refreshing by mutableStateOf(false)
        private set
    /** Why the profile list (or a link) could not be reached. The saved copy stays on screen. */
    var error by mutableStateOf<UiError?>(null)
        private set

    val agents = mutableStateMapOf<String, AgentState>()
    val limits = mutableStateMapOf<String, LimitRead>()
    /** Agents whose limit has been asked for at least once, answered or not. */
    val limitAsked = mutableStateMapOf<String, Boolean>()

    private val limitAttempts = HashMap<String, Long>()
    /** When each agent was last the one asked for its login, so the asking rotates. */
    private val limitTurn = HashMap<String, Long>()
    /** Quick re-asks already spent per provider that reported no numbers. */
    private val limitQuickTries = HashMap<String, Int>()
    private val limitGate = kotlinx.coroutines.sync.Semaphore(LIMIT_PARALLEL)
    private var pendingTap: String? = null

    private var profilesJob: Job? = null
    private val linkJobs = ArrayList<Job>()
    private val held = ArrayList<ProfileLink>()
    private var ticker: Job? = null
    private var releaseJob: Job? = null
    private var visible = false
    private var disposed = false

    init {
        loadProfiles(showBusy = false)
    }

    private fun agent(name: String) = agents[name] ?: AgentState()

    private inline fun update(name: String, change: (AgentState) -> AgentState) {
        agents[name] = change(agent(name))
    }

    private fun ordered(rows: List<ProfileRow>): List<ProfileRow> {
        val order = HomeRules.mergeOrder(container.settings.agentOrder(connectionId.value), rows.map { it.name })
        val byName = rows.associateBy { it.name }
        return order.mapNotNull(byName::get)
    }

    private fun loadProfiles(showBusy: Boolean): Job {
        profilesJob?.cancel()
        return scope.launch {
            if (showBusy) refreshing = true
            val dao = container.database.dao()
            val cached = ChatStore.cachedProfiles(dao, connectionId)
            if (profiles.isEmpty() && cached.isNotEmpty()) applyProfiles(ordered(cached))
            val root = (profiles.ifEmpty { cached }).firstOrNull { it.name == GatewayRepository.DISCOVERY_PROFILE.value }
            when (val result = repository.loadProfiles(connectionId, root)) {
                is HermesResult.Ok -> {
                    ChatStore.saveProfiles(dao, connectionId, result.value)
                    error = null
                    applyProfiles(ordered(result.value))
                }
                is HermesResult.Failed -> error = result.failure.toUiError(probing = false)
            }
            loading = false
            if (showBusy) refreshing = false
        }.also { profilesJob = it }
    }

    private fun applyProfiles(rows: List<ProfileRow>) {
        val changed = rows.map { it.name to it.path } != profiles.map { it.name to it.path }
        profiles = rows
        agents.keys.filter { name -> rows.none { it.name == name } }.forEach(agents::remove)
        limits.keys.filter { name -> rows.none { it.name == name } }.forEach(limits::remove)
        if (changed && visible) {
            detach()
            attach()
        }
    }

    /** The page calls this when it appears and when it goes away (another screen, or the app in the background). */
    fun setVisible(nowVisible: Boolean) {
        if (disposed || visible == nowVisible) return
        visible = nowVisible
        if (nowVisible) {
            releaseJob?.cancel()
            releaseJob = null
            // Back within the grace time: the sockets are still up, so nothing else would refresh the tiles.
            if (held.isEmpty()) attach() else profiles.forEach { p -> scope.launch { refreshLive(p) } }
            ticker = scope.launch {
                var tick = 0
                while (isActive) {
                    delay(LIVE_POLL_MS)
                    tick++
                    // A busy or waiting agent is watched closely. An idle one is asked rarely: the
                    // gateway's "chats changed" event already triggers a refresh of its own.
                    val everyone = tick % IDLE_POLL_TICKS == 0
                    profiles.forEach { p -> if (everyone || dot(p.name) != null) launch { refreshLive(p) } }
                    refreshLimitsDue()
                }
            }
        } else {
            ticker?.cancel()
            ticker = null
            // A quick look at a chat and back should not reconnect every agent.
            releaseJob = scope.launch {
                delay(RELEASE_GRACE_MS)
                detach()
            }
        }
    }

    private fun attach() {
        profiles.forEach { profile ->
            val link = repository.link(connectionId, profile).also { it.retain() }
            held += link
            val name = profile.name
            linkJobs += scope.launch {
                link.status.collect { status ->
                    update(name) {
                        it.copy(
                            connected = when (status) {
                                ProfileLink.Status.Ready -> true
                                ProfileLink.Status.Connecting, ProfileLink.Status.Idle -> it.connected
                                is ProfileLink.Status.Down -> false
                            },
                            // What was live before the link dropped is no longer known.
                            live = if (status is ProfileLink.Status.Down) emptyList() else it.live,
                        )
                    }
                    if (status is ProfileLink.Status.Down && status.failure == HermesFailure.AuthRequired) error = status.failure.toUiError(probing = false)
                    // The gateway is reachable again: an old "cannot reach" must not stay on screen.
                    if (status == ProfileLink.Status.Ready && error != null && profilesJob?.isActive != true) loadProfiles(showBusy = false)
                }
            }
            linkJobs += scope.launch {
                // Every new socket, and the one already open when the page comes back.
                link.generation.collect { generation -> if (generation > 0) refreshAgent(profile, forceLimit = limits[name] == null) }
            }
            linkJobs += scope.launch {
                var pending: Job? = null
                link.events.collect { envelope ->
                    if (envelope.event is GatewayEvent.SessionsChanged) {
                        pending?.cancel()
                        pending = launch {
                            delay(CHANGED_DEBOUNCE_MS)
                            launch { refreshLive(profile) }
                            launch { refreshRecent(profile) }
                        }
                    }
                }
            }
            // No socket yet (offline start): the saved main chat still makes the tile useful.
            if (agent(name).main == MainChat.Unknown) linkJobs += scope.launch {
                val saved = container.chatStore(connectionId, name).cachedSessions()
                saved.firstOrNull { it.isBotChat }?.let { row -> update(name) { if (it.main == MainChat.Unknown) it.copy(main = MainChat.Known(row)) else it } }
                update(name) { if (it.recent.isEmpty()) it.copy(recent = saved.filterNot(SessionRow::isBotChat).take(RECENT_LIMIT)) else it }
            }
        }
    }

    private fun detach() {
        linkJobs.forEach { it.cancel() }
        linkJobs.clear()
        held.forEach { it.release() }
        held.clear()
    }

    private fun refreshAgent(profile: ProfileRow, forceLimit: Boolean) {
        scope.launch { refreshLive(profile) }
        scope.launch { refreshMain(profile) }
        scope.launch { refreshRecent(profile) }
        if (forceLimit) scope.launch { refreshLimit(profile, force = true) } else refreshLimitsDue()
    }

    /**
     * The limit reads that are due. Agents on one login share one answer, so only one of them
     * is asked per round (each `model.options` refresh makes the gateway call the provider), and
     * the asking rotates so every agent's login is checked again in time.
     */
    private fun refreshLimitsDue() {
        val carded = profiles.filter { limits[it.name]?.usage?.windows?.isNotEmpty() == true }
        val cardedSlugs = carded.map { limits.getValue(it.name).usage.slug }.toSet()
        profiles.filter { it !in carded }.groupBy { limits[it.name]?.usage?.slug }.forEach { (slug, group) ->
            when {
                // Never answered: each is asked on its own.
                slug == null -> group.forEach { p -> scope.launch { refreshLimit(p, force = false) } }
                // No numbers, on a provider that already has a card: asking again would show nothing new.
                slug in cardedSlugs -> Unit
                // A provider nobody got numbers for. The gateway sometimes answers a burst of asks
                // without numbers (LIVE), so one agent asks again soon, a couple of times, then rarely.
                else -> {
                    val tries = limitQuickTries[slug] ?: 0
                    val wait = if (tries < LIMIT_QUICK_TRIES) LIMIT_RETRY_MS else LIMIT_EVERY_MS
                    if (now() - group.maxOf { limitAttempts[it.name] ?: 0L } < wait) return@forEach
                    limitQuickTries[slug] = tries + 1
                    val asked = group.minBy { limitTurn[it.name] ?: 0L }
                    limitAttempts[asked.name] = now()
                    scope.launch { refreshLimit(asked, force = true) }
                }
            }
        }
        HomeRules.groupByLogin(carded) { limits.getValue(it.name).usage }.forEach { group ->
            if (now() - group.maxOf { limitAttempts[it.name] ?: 0L } < LIMIT_EVERY_MS) return@forEach
            val asked = group.minBy { limitTurn[it.name] ?: 0L }
            limitAttempts[asked.name] = now()
            scope.launch { refreshLimit(asked, force = true, shareWith = group) }
        }
    }

    private fun link(profile: ProfileRow) = repository.link(connectionId, profile)

    private suspend fun refreshLive(profile: ProfileRow) {
        when (val r = link(profile).call("session.active_list", Requests.activeList())) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let { result -> update(profile.name) { it.copy(live = LiveChat.listFromResult(result)) } }
            is HermesResult.Failed -> update(profile.name) { it.copy(live = emptyList()) }
        }
    }

    private suspend fun refreshMain(profile: ProfileRow) {
        val name = profile.name
        update(name) { if (it.main is MainChat.Known) it else it.copy(main = MainChat.Loading) }
        val found = when (val r = link(profile).call("session.list", Requests.sessionByTitle(SessionRow.BOT_CHAT_TITLE))) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(SessionRow::botChatFromResult)?.let(MainChat::Known) ?: MainChat.None
            // A failed lookup must not drop a main chat this phone already knows about.
            is HermesResult.Failed -> (agent(name).main as? MainChat.Known)
                ?: container.chatStore(connectionId, name).cachedSessions().firstOrNull { it.isBotChat }?.let(MainChat::Known)
                ?: MainChat.Failed
        }
        update(name) { it.copy(main = found) }
        if (pendingTap == name) {
            pendingTap = null
            open(profile, found)
        }
    }

    private suspend fun refreshRecent(profile: ProfileRow) {
        val r = link(profile).call("session.list", Requests.sessionList("stored", RECENT_LIMIT))
        if (r is HermesResult.Ok) (r.value as? JsonObject)?.let { result ->
            update(profile.name) { it.copy(recent = SessionRow.listFromResult(result).filterNot(SessionRow::isBotChat)) }
        }
    }

    private suspend fun refreshLimit(profile: ProfileRow, force: Boolean, shareWith: List<ProfileRow> = emptyList()) {
        val name = profile.name
        val last = limitAttempts[name]
        if (!force && last != null && now() - last < LIMIT_EVERY_MS) return
        limitAttempts[name] = now()
        limitTurn[name] = now()
        // The gateway asks the provider, which can take a while. It answers from this call only when asked to refresh.
        // A few agents at a time: a burst of these would be a burst of calls to the provider.
        when (val r = limitGate.withPermit { link(profile).call("model.options", Requests.modelOptionsRefresh(), LIMIT_TIMEOUT_MS) }) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(PlanUsage::fromModelOptions).let { usage ->
                when {
                    usage == null -> limits.remove(name)
                    // The gateway sometimes answers without numbers. That must not push this agent off its login's card.
                    usage.windows.isEmpty() && shareWith.isNotEmpty() -> limitAttempts[name] = now() - LIMIT_EVERY_MS + LIMIT_RETRY_MS
                    else -> {
                        val read = LimitRead(usage, now(), stale = false)
                        limits[name] = read
                        if (usage.windows.isNotEmpty()) limitQuickTries.remove(usage.slug)
                        // The same login, so the same numbers. An agent that moved to another provider keeps its own.
                        if (usage.windows.isNotEmpty()) shareWith.forEach { other ->
                            if (other.name != name && limits[other.name]?.usage?.slug == usage.slug) {
                                limits[other.name] = read
                                limitAttempts[other.name] = now()
                            }
                        }
                    }
                }
            }
            is HermesResult.Failed -> {
                limits[name]?.let { limits[name] = it.copy(stale = true) }
                // A failed read is tried again soon, not after the full wait.
                limitAttempts[name] = now() - LIMIT_EVERY_MS + LIMIT_RETRY_MS
            }
        }
        limitAsked[name] = true
    }

    /** Pull to refresh: everything, including the limit. */
    fun refresh() {
        if (refreshing) return
        scope.launch {
            loadProfiles(showBusy = true).join()
            profiles.forEach { refreshAgent(it, forceLimit = true) }
        }
    }

    /** A tap on a tile: the agent's main chat, or its chat list when it has none. Only the last tap counts. */
    fun tap(profile: ProfileRow) {
        agents.keys.toList().forEach { name -> update(name) { it.copy(opening = false, tapError = false) } }
        pendingTap = null
        when (val main = agent(profile.name).main) {
            is MainChat.Known, MainChat.None -> open(profile, main)
            MainChat.Loading -> {
                pendingTap = profile.name
                update(profile.name) { it.copy(opening = true) }
            }
            MainChat.Unknown, MainChat.Failed -> {
                pendingTap = profile.name
                update(profile.name) { it.copy(opening = true) }
                scope.launch { refreshMain(profile) }
            }
        }
    }

    private fun open(profile: ProfileRow, main: MainChat) {
        update(profile.name) { it.copy(opening = false) }
        when (main) {
            is MainChat.Known -> onOpenChat(profile, main.row)
            MainChat.None -> onOpenList(profile)
            else -> update(profile.name) { it.copy(tapError = true) }
        }
    }

    /** A chat from "Needs you" or "Continue". The agent's main chat opens as the main chat. */
    fun openChat(profile: ProfileRow, row: SessionRow) {
        val main = (agent(profile.name).main as? MainChat.Known)?.row
        onOpenChat(profile, if (main != null && main.sessionId == row.sessionId) main else row)
    }

    fun move(from: Int, to: Int) {
        val names = HomeRules.move(profiles.map { it.name }, from, to)
        if (names == profiles.map { it.name }) return
        val byName = profiles.associateBy { it.name }
        profiles = names.mapNotNull(byName::get)
        container.settings.setAgentOrder(connectionId.value, names)
    }

    /** The dot of one tile. */
    fun dot(profileName: String): LiveState? = HomeRules.dot(agent(profileName).live.map { it.state })

    fun dispose() {
        disposed = true
        visible = false
        profilesJob?.cancel()
        ticker?.cancel()
        releaseJob?.cancel()
        detach()
    }

    private companion object {
        const val LIVE_POLL_MS = 15_000L
        /** An idle agent is polled on every fourth tick: once a minute. */
        const val IDLE_POLL_TICKS = 4
        const val CHANGED_DEBOUNCE_MS = 1_000L
        const val RELEASE_GRACE_MS = 30_000L
        const val LIMIT_EVERY_MS = 5 * 60_000L
        const val LIMIT_TIMEOUT_MS = 40_000L
        const val LIMIT_PARALLEL = 3
        const val LIMIT_RETRY_MS = 60_000L
        const val LIMIT_QUICK_TRIES = 2
        const val RECENT_LIMIT = 20
    }
}
