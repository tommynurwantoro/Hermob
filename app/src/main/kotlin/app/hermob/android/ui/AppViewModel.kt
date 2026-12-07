package app.hermob.android.ui

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.hermob.android.BuildConfig
import app.hermob.android.HermobApplication
import app.hermob.android.MainActivity
import app.hermob.android.R
import app.hermob.android.auth.LoopbackCallbackServer
import app.hermob.android.auth.SignInKeepAliveService
import app.hermob.android.data.AppSettings
import app.hermob.android.data.ChatStore
import app.hermob.android.data.GatewayRepository
import app.hermob.android.data.ProfileLink
import app.hermob.core.model.ConnectionId
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.network.BaseUrl
import app.hermob.core.network.Pkce
import app.hermob.core.network.ServerStatus
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.ProfileRow
import app.hermob.core.protocol.Requests
import app.hermob.core.protocol.SessionRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

sealed interface Screen {
    /** The dashboard of one gateway, or the first-run page when none is saved. */
    data object Home : Screen
    data object AddConnection : Screen
    data object Settings : Screen
    /** One gateway's page: its agents, sign in again, remove. Reached from Settings. */
    data class Profiles(val connectionId: ConnectionId) : Screen
    data class Sessions(val connectionId: ConnectionId, val profile: ProfileRow) : Screen
    /** [fromList]: opened from the agent's chat list, so back returns there. Otherwise back goes home. */
    data class Chat(val connectionId: ConnectionId, val profile: ProfileRow, val fromList: Boolean) : Screen
}

sealed interface SessionsState {
    data object Loading : SessionsState
    /** [offline] set: these rows are the saved copy and the gateway could not be reached. */
    data class Loaded(val rows: List<SessionRow>, val refreshing: Boolean = false, val offline: UiError? = null) : SessionsState
    data class Failed(val error: UiError) : SessionsState
}

/** Why something did not work, as a string resource. Each cause has its own wording (CON-02). */
data class UiError(val messageRes: Int, val needsSignIn: Boolean = false, val arg: String? = null)

data class AddState(
    val url: String = "",
    val busy: Boolean = false,
    val checked: Pair<BaseUrl, ServerStatus>? = null,
    val waitingForBrowser: Boolean = false,
    val error: UiError? = null,
)

sealed interface ProfilesState {
    data object Loading : ProfilesState
    data class Loaded(val rows: List<ProfileRow>, val offline: UiError? = null) : ProfilesState
    data class Failed(val error: UiError) : ProfilesState
}

/** What the diagnostics page shows for one gateway. No token, ticket or message text. */
sealed interface RestartState {
    data object Asking : RestartState
    data object Restarting : RestartState
    data object Back : RestartState
    data class Failed(val error: UiError) : RestartState
}

data class GatewayDiagnostics(
    val id: ConnectionId,
    val host: String,
    val serverVersion: String?,
    val signInExpiresAtEpochSeconds: Long,
    val links: List<Pair<String, ProfileLink.Status>>,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as HermobApplication).container
    private val repository = container.repository
    private val store = container.store

    val connections = store.connections
    val theme = container.settings.theme
    val notificationsEnabled = container.settings.notifications
    val online = container.network.online
    val appVersion: String = BuildConfig.VERSION_NAME

    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    /** The dashboard of the gateway on the home page. Null while no gateway is saved. */
    var home by mutableStateOf<HomeController?>(null)
        private set
    var add by mutableStateOf(AddState())
        private set
    var profiles by mutableStateOf<ProfilesState>(ProfilesState.Loading)
        private set
    var sessions by mutableStateOf<SessionsState>(SessionsState.Loading)
        private set
    /** Filters the chat list of the profile on screen. Never searches another profile. */
    var sessionQuery by mutableStateOf("")
        private set
    var chat by mutableStateOf<ChatController?>(null)
        private set
    /** A first message of a new chat in this profile is still owed to the gateway. Opening "New chat" finishes it. */
    var owedNewChat by mutableStateOf(false)
        private set
    var cacheBytes by mutableStateOf<Long?>(null)
        private set

    /** Faces the user picked, by "gateway|profile". A profile without an entry gets one from its name. */
    private val avatars = androidx.compose.runtime.mutableStateMapOf<String, AvatarSpec>().apply {
        container.settings.avatars().forEach { (key, value) -> AvatarSpec.decode(value)?.let { put(key, it) } }
    }

    private fun avatarKey(id: ConnectionId, profileName: String) = "${id.value}|$profileName"

    fun avatarFor(id: ConnectionId, profileName: String): AvatarSpec = avatars[avatarKey(id, profileName)] ?: AvatarSpec.forName(profileName)

    /** `null` goes back to the face made from the name. */
    fun setAvatar(id: ConnectionId, profileName: String, spec: AvatarSpec?) {
        val key = avatarKey(id, profileName)
        if (spec == null) avatars.remove(key) else avatars[key] = spec
        container.settings.setAvatar(key, spec?.encode())
    }

    private val browserRequests = Channel<String>(Channel.BUFFERED)
    /** Sign-in pages for the activity to open in a Custom Tab. */
    val openInBrowser = browserRequests.receiveAsFlow()

    private var signInJob: Job? = null

    /** True while a browser sign-in is under way. The activity keeps its browser binding for that long only. */
    val signingIn: Boolean get() = signInJob?.isActive == true
    private val signInEnds = Channel<Unit>(Channel.CONFLATED)
    val signInEnded = signInEnds.receiveAsFlow()

    private var profilesJob: Job? = null
    private val sessionsJobs = ArrayList<Job>()
    private var sessionsLink: ProfileLink? = null
    /** The chat list last written to the phone's cache for the list on screen, to skip writing it again unchanged. */
    private var savedSessions: List<SessionRow>? = null

    private fun leaveSessions() {
        sessionsJobs.forEach { it.cancel() }
        sessionsJobs.clear()
        sessionsLink?.release()
        sessionsLink = null
        savedSessions = null
    }

    private fun closeChat() {
        chat?.dispose()
        chat = null
    }

    init {
        ensureHome(null)
    }

    /**
     * Makes [home] match the gateway to show: [wanted] when given, else the one shown last, else
     * the first saved one. A gateway that is no longer saved is never shown.
     */
    private fun ensureHome(wanted: ConnectionId?) {
        val saved = store.connections.value
        val target = wanted?.takeIf { id -> saved.any { it.id == id } }
            ?: home?.connectionId?.takeIf { id -> saved.any { it.id == id } }
            ?: container.settings.lastGateway()?.let { last -> saved.firstOrNull { it.id.value == last }?.id }
            ?: saved.firstOrNull()?.id
        if (home?.connectionId == target) return
        home?.dispose()
        home = target?.let { id ->
            HomeController(
                scope = viewModelScope,
                container = container,
                connectionId = id,
                onOpenChat = { profile, row -> openChat(id, profile, row.sessionId, row.title, row.isReadOnly, row.isBotChat, fromList = false) },
                onOpenList = { profile -> showSessions(id, profile) },
            )
        }
        container.settings.setLastGateway(target?.value)
    }

    fun showHome(gateway: ConnectionId? = null) {
        cancelSignIn()
        leaveSessions()
        closeChat()
        ensureHome(gateway)
        screen = Screen.Home
    }

    fun showAddConnection() {
        add = AddState()
        screen = Screen.AddConnection
    }

    fun showSettings() {
        screen = Screen.Settings
        refreshCacheSize()
    }

    fun showProfiles(id: ConnectionId) {
        leaveSessions()
        closeChat()
        screen = Screen.Profiles(id)
        loadProfiles(id)
    }

    /** The profile is captured here and travels with the screen. Nothing later asks "which profile is current". */
    fun showSessions(id: ConnectionId, profile: ProfileRow) {
        val sameProfile = when (val s = screen) {
            is Screen.Sessions -> s.connectionId == id && s.profile.name == profile.name
            is Screen.Chat -> s.connectionId == id && s.profile.name == profile.name
            else -> false
        }
        closeChat()
        leaveSessions()
        // A search typed for one profile never carries over to another.
        if (!sameProfile) sessionQuery = ""
        screen = Screen.Sessions(id, profile)
        owedNewChat = false
        sessions = SessionsState.Loading
        val link = repository.link(id, profile).also { it.retain() }
        sessionsLink = link
        sessionsJobs += viewModelScope.launch { loadSessions(id, profile, link, initial = true) }
        sessionsJobs += viewModelScope.launch {
            // The gateway says "some chat list changed" about every 2 s while an agent works. The list
            // is reloaded at most once per wait, and once more when a change arrived during a reload.
            var pending: Job? = null
            var again = false
            link.events.collect { envelope ->
                if (envelope.event is GatewayEvent.SessionsChanged) {
                    if (pending?.isActive == true) again = true
                    else pending = launch {
                        do {
                            delay(SESSIONS_REFRESH_DELAY_MS)
                            again = false
                            loadSessions(id, profile, link, initial = false)
                        } while (again)
                    }
                }
            }
        }
        sessionsJobs += viewModelScope.launch {
            // Also after a reconnect, which may have missed changes.
            var seen = link.generation.value
            link.generation.collect { generation ->
                if (generation > seen) {
                    val first = seen == 0
                    seen = generation
                    if (!first) loadSessions(id, profile, link, initial = false)
                }
            }
        }
    }

    fun refreshSessions() {
        val s = screen as? Screen.Sessions ?: return
        val link = sessionsLink ?: return
        (sessions as? SessionsState.Loaded)?.let { sessions = it.copy(refreshing = true) }
        sessionsJobs += viewModelScope.launch { loadSessions(s.connectionId, s.profile, link, initial = false) }
    }

    private suspend fun loadSessions(id: ConnectionId, profile: ProfileRow, link: ProfileLink, initial: Boolean) {
        val cache = container.chatStore(id, profile.name)
        if (initial) owedNewChat = cache.pending(null).isNotEmpty()
        val cached = if (initial) cache.cachedSessions().sortedByDescending { it.isBotChat } else (sessions as? SessionsState.Loaded)?.rows.orEmpty()
        // Show what the phone saw last time at once, then replace it with the live list.
        if (initial && cached.isNotEmpty()) sessions = SessionsState.Loaded(cached, refreshing = true)
        val merged = LinkedHashMap<String, SessionRow>()
        for (scope in listOf("live", "stored")) {
            when (val r = link.call("session.list", Requests.sessionList(scope, 100))) {
                is HermesResult.Ok -> (r.value as? JsonObject)?.let(SessionRow::listFromResult)?.forEach { merged.putIfAbsent(it.sessionId, it) }
                is HermesResult.Failed -> {
                    if (sessionsLink !== link) return
                    val error = r.failure.toUiError(probing = false)
                    sessions = if (cached.isEmpty()) SessionsState.Failed(error) else SessionsState.Loaded(cached, offline = error)
                    return
                }
            }
        }
        // The profile's permanent "Bot Chat" is hidden from both listings. Desktop finds it by its
        // exact title, so does this. Only an existing one is shown: the phone never creates it.
        val botChat = when (val r = link.call("session.list", Requests.sessionByTitle(SessionRow.BOT_CHAT_TITLE))) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(SessionRow::botChatFromResult)
            // A failed lookup must not drop a Bot Chat this phone already knows about.
            is HermesResult.Failed -> cached.firstOrNull { it.isBotChat }
        }
        if (sessionsLink !== link) return
        merged.values.removeAll { it.isBotChat || it.sessionId == botChat?.sessionId }
        val fresh = listOfNotNull(botChat) + merged.values.sortedByDescending { it.lastActiveAt ?: 0.0 }
        // Only what the saved copy holds is compared: "running" is not stored.
        val stored = fresh.map { it.copy(running = false) }
        if (stored != savedSessions) {
            cache.saveSessions(fresh)
            savedSessions = stored
        }
        sessions = SessionsState.Loaded(fresh)
    }

    fun onSessionQueryChange(text: String) {
        sessionQuery = text
    }

    /** From the agent's chat list. */
    fun openChat(id: ConnectionId, profile: ProfileRow, session: SessionRow?) =
        openChat(id, profile, session?.sessionId, session?.title, session?.isReadOnly == true, session?.isBotChat == true, fromList = true)

    private fun openChat(id: ConnectionId, profile: ProfileRow, sessionId: String?, title: String?, readOnly: Boolean, botChat: Boolean, fromList: Boolean) {
        closeChat()
        leaveSessions()
        chat = ChatController(
            scope = viewModelScope,
            link = repository.link(id, profile),
            store = container.chatStore(id, profile.name),
            repository = repository,
            mediaFiles = container.media,
            outgoing = container.outgoing,
            notifier = container.notifier,
            existingSessionId = sessionId,
            initialTitle = title,
            readOnly = readOnly,
            botChat = botChat,
            client = repository.identity,
        )
        screen = Screen.Chat(id, profile, fromList)
    }

    /**
     * A tap on a notification. The chat is opened only if the gateway is still saved and the
     * profile is still one this phone knows, with the exact scope the notification was made for.
     */
    fun openFromNotification(connectionId: String, profileName: String, sessionId: String, readOnly: Boolean) {
        val id = ConnectionId(connectionId)
        if (store.get(id) == null) return
        viewModelScope.launch {
            val profile = ChatStore.cachedProfiles(container.database.dao(), id).firstOrNull { it.name == profileName }
            if (profile == null) {
                showProfiles(id)
                return@launch
            }
            val current = chat
            if (screen is Screen.Chat && current != null && current.sessionId == sessionId && current.profileName == profileName) return@launch
            val known = container.chatStore(id, profileName).cachedSessions().firstOrNull { it.sessionId == sessionId }
            ensureHome(id)
            openChat(id, profile, sessionId, known?.title, known?.isReadOnly ?: readOnly, known?.isBotChat == true, fromList = false)
        }
    }

    fun onUrlChange(text: String) {
        add = AddState(url = text)
    }

    fun checkServer() {
        if (add.busy) return
        val base = when (val parsed = BaseUrl.parse(add.url, allowCleartext = false)) {
            is BaseUrl.Parsed.Ok -> parsed.baseUrl
            BaseUrl.Parsed.CleartextRefused -> return fail(R.string.error_cleartext)
            BaseUrl.Parsed.NotAnOrigin -> return fail(R.string.error_not_origin)
            BaseUrl.Parsed.Invalid -> return fail(R.string.error_invalid_url)
        }
        add = add.copy(busy = true, error = null, checked = null)
        viewModelScope.launch {
            add = when (val status = repository.http(base).status()) {
                is HermesResult.Ok -> when {
                    !status.value.authRequired -> add.copy(busy = false, error = UiError(R.string.error_no_sign_in_gate))
                    !status.value.supportsNativeSignIn -> add.copy(busy = false, error = UiError(R.string.error_no_native_flow))
                    else -> add.copy(busy = false, checked = base to status.value)
                }
                is HermesResult.Failed -> add.copy(busy = false, error = status.failure.toUiError(probing = true))
            }
        }
    }

    /** Starts browser sign-in for the origin just checked on the add screen. */
    fun signInChecked() {
        val (base, status) = add.checked ?: return
        startSignIn(base, status) { error -> add = add.copy(busy = false, waitingForBrowser = false, error = error) }
        add = add.copy(busy = true, waitingForBrowser = true, error = null)
    }

    /** Signs in again to a saved connection whose tokens expired. */
    fun signInAgain(id: ConnectionId) {
        val connection = store.get(id) ?: return
        profiles = ProfilesState.Loading
        viewModelScope.launch {
            when (val status = repository.http(connection.baseUrl).status()) {
                is HermesResult.Ok -> startSignIn(connection.baseUrl, status.value) { profiles = ProfilesState.Failed(it) }
                is HermesResult.Failed -> profiles = ProfilesState.Failed(status.failure.toUiError(probing = true))
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        signInJob = null
        if (add.waitingForBrowser) add = add.copy(busy = false, waitingForBrowser = false)
    }

    /** The activity could not open a browser tab that keeps this app awake. */
    fun signInUnavailable() {
        signInJob?.cancel()
        signInJob = null
        val error = UiError(R.string.error_no_browser)
        if (screen is Screen.Profiles) profiles = ProfilesState.Failed(error)
        else add = add.copy(busy = false, waitingForBrowser = false, error = error)
    }

    fun retryProfiles() {
        (screen as? Screen.Profiles)?.let { loadProfiles(it.connectionId) }
    }

    /** Local removal only. Nothing on the computer changes. */
    fun removeConnection(id: ConnectionId) {
        profilesJob?.cancel()
        leaveSessions()
        closeChat()
        repository.closeLinks(id)
        store.remove(id)
        container.notifier.forget(id)
        avatars.keys.filter { it.startsWith("${id.value}|") }.forEach(avatars::remove)
        container.settings.forgetAvatars("${id.value}|")
        container.settings.forgetAgentOrder(id.value)
        container.appScope.launch {
            ChatStore.wipe(container.database.dao(), id)
            // Cached files are keyed by a hash, so they cannot be picked out per gateway. All go.
            container.media.clear()
            container.outgoing.clear()
        }
        // The dashboard moves to another saved gateway, or to the first-run page.
        ensureHome(null)
        screen = Screen.Home
    }

    // ---- settings ----

    fun setTheme(theme: AppSettings.Theme) = container.settings.setTheme(theme)

    fun setNotifications(enabled: Boolean) = container.settings.setNotifications(enabled)

    private fun refreshCacheSize() {
        viewModelScope.launch { cacheBytes = withContext(Dispatchers.IO) { container.media.cacheBytes() } }
    }

    /** Downloaded files and saved chat copies. Drafts and messages still owed to a gateway are kept. */
    fun clearCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.media.clear()
                container.database.dao().clearAllTranscripts()
                container.database.dao().clearAllSessions()
            }
            refreshCacheSize()
        }
    }

    /** A restart the user asked for, per gateway. Kept while the app lives so leaving Settings does not lose it. */
    val restarts = androidx.compose.runtime.mutableStateMapOf<ConnectionId, RestartState>()

    fun restartGateway(id: ConnectionId) {
        if (restarts[id] == RestartState.Asking || restarts[id] == RestartState.Restarting) return
        restarts[id] = RestartState.Asking
        viewModelScope.launch {
            restarts[id] = when (val asked = repository.restartGateway(id)) {
                is HermesResult.Failed -> RestartState.Failed(asked.failure.toUiError(probing = false))
                is HermesResult.Ok -> {
                    restarts[id] = RestartState.Restarting
                    when (repository.awaitRestart(id)) {
                        GatewayRepository.RestartOutcome.BACK -> RestartState.Back
                        GatewayRepository.RestartOutcome.NOT_SEEN -> RestartState.Failed(UiError(R.string.restart_not_seen))
                        GatewayRepository.RestartOutcome.TIMEOUT -> RestartState.Failed(UiError(R.string.restart_timeout))
                    }
                }
            }
        }
    }

    fun diagnostics(): List<GatewayDiagnostics> = store.connections.value.map {
        GatewayDiagnostics(it.id, it.baseUrl.url.host, it.serverVersion, it.tokens.expiresAtEpochSeconds, repository.linkStates(it.id))
    }

    private fun startSignIn(base: BaseUrl, status: ServerStatus, onError: (UiError) -> Unit) {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val pkce = Pkce.create()
            val callback = LoopbackCallbackServer(donePage(app.getString(R.string.sign_in_done_page)))
            val http = repository.http(base)
            // Started while this app is still on screen, stopped as soon as the redirect arrives.
            SignInKeepAliveService.start(app)
            val params = try {
                browserRequests.send(http.authorizeUrl(pkce, callback.redirectUri, status.providers.singleOrNull()).toString())
                callback.awaitCallback(SignInKeepAliveService.MAX_WAIT_MS)
            } finally {
                callback.close()
                SignInKeepAliveService.stop(app)
                signInEnds.trySend(Unit)
            }
            bringAppToFront()
            val code = params?.get("code")
            when {
                params == null -> return@launch onError(UiError(R.string.error_sign_in_timeout))
                // A callback this app did not start, or a tampered one. Never exchange it.
                params["state"] != pkce.state || code.isNullOrEmpty() -> return@launch onError(UiError(R.string.error_sign_in_rejected))
            }
            when (val tokens = http.exchangeCode(code!!, pkce)) {
                is HermesResult.Ok -> {
                    val saved = store.save(base, status.version, tokens.value)
                    add = AddState()
                    // A fresh sign-in also revives links that stopped on an expired one.
                    if (home?.connectionId == saved.id) {
                        home?.dispose()
                        home = null
                    }
                    showHome(saved.id)
                }
                is HermesResult.Failed -> onError(
                    if (tokens.failure == HermesFailure.AuthRequired) UiError(R.string.error_sign_in_rejected)
                    else tokens.failure.toUiError(probing = false)
                )
            }
        }
    }

    private fun loadProfiles(id: ConnectionId) {
        profilesJob?.cancel()
        profiles = ProfilesState.Loading
        profilesJob = viewModelScope.launch {
            val dao = container.database.dao()
            val cached = ChatStore.cachedProfiles(dao, id)
            if (cached.isNotEmpty()) profiles = ProfilesState.Loaded(cached)
            val root = cached.firstOrNull { it.name == app.hermob.android.data.GatewayRepository.DISCOVERY_PROFILE.value }
            profiles = when (val result = repository.loadProfiles(id, root)) {
                is HermesResult.Ok -> {
                    ChatStore.saveProfiles(dao, id, result.value)
                    ProfilesState.Loaded(result.value)
                }
                is HermesResult.Failed -> {
                    val error = result.failure.toUiError(probing = false)
                    // An expired sign-in must be shown as such, not hidden behind the saved copy.
                    if (cached.isEmpty() || error.needsSignIn) ProfilesState.Failed(error) else ProfilesState.Loaded(cached, offline = error)
                }
            }
        }
    }

    private fun fail(messageRes: Int) {
        add = add.copy(busy = false, checked = null, error = UiError(messageRes))
    }

    private fun bringAppToFront() {
        val app = getApplication<Application>()
        app.startActivity(
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private fun donePage(message: String): String {
        val safe = message.replace("&", "&amp;").replace("<", "&lt;")
        return "<!doctype html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Hermob</title></head>" +
            "<body style=\"font-family:sans-serif;margin:2rem\"><p>$safe</p></body></html>"
    }

    override fun onCleared() {
        signInJob?.cancel()
        leaveSessions()
        closeChat()
        home?.dispose()
    }

    private companion object {
        const val SESSIONS_REFRESH_DELAY_MS = 3_000L
    }
}

internal fun HermesFailure.toUiError(probing: Boolean): UiError = when (this) {
    HermesFailure.AuthRequired -> UiError(R.string.error_auth_required, needsSignIn = true)
    HermesFailure.Offline -> UiError(R.string.error_offline)
    is HermesFailure.Tls -> UiError(R.string.error_tls)
    HermesFailure.UnknownOutcome -> UiError(R.string.error_no_answer)
    is HermesFailure.Unsupported -> UiError(R.string.error_unsupported_server)
    is HermesFailure.Refused -> UiError(
        when (rawReason) {
            "upgrade_rejected" -> R.string.error_upgrade_rejected
            "profile_unavailable" -> R.string.error_profile_unavailable
            else -> R.string.error_refused
        }
    )
    is HermesFailure.ServerError -> UiError(R.string.error_server)
    is HermesFailure.Protocol -> UiError(if (probing) R.string.error_not_hermes else R.string.error_protocol)
}
