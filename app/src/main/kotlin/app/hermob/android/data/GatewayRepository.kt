package app.hermob.android.data

import app.hermob.core.model.ConnectionId
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.model.ProfileId
import app.hermob.core.network.BaseUrl
import app.hermob.core.network.ClientInfo
import app.hermob.core.network.GatewaySocket
import app.hermob.core.network.HermesHttp
import app.hermob.core.protocol.ProfileRow
import app.hermob.core.protocol.RuntimeDescription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import java.io.OutputStream

class GatewayRepository(
    private val client: OkHttpClient,
    private val store: ConnectionStore,
    private val scope: CoroutineScope,
    private val clientInfo: ClientInfo,
    private val network: NetworkMonitor,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val refreshLock = Mutex()

    fun http(baseUrl: BaseUrl) = HermesHttp(client, baseUrl)

    /**
     * A bearer that is good for at least a minute. The gateway never refreshes a bearer itself,
     * so the app does it ahead of expiry, one refresh at a time.
     */
    suspend fun accessToken(id: ConnectionId): HermesResult<String> = refreshLock.withLock {
        val connection = store.get(id) ?: return@withLock HermesResult.Failed(HermesFailure.AuthRequired)
        val tokens = connection.tokens
        if (tokens.expiresAtEpochSeconds - nowEpochSeconds() > REFRESH_LEAD_SECONDS) {
            return@withLock HermesResult.Ok(tokens.accessToken)
        }
        when (val refreshed = http(connection.baseUrl).refresh(tokens.refreshToken, tokens.provider)) {
            is HermesResult.Ok -> {
                store.updateTokens(id, refreshed.value)
                HermesResult.Ok(refreshed.value.accessToken)
            }
            is HermesResult.Failed -> refreshed
        }
    }

    /**
     * Opens a short-lived socket bound to [DISCOVERY_PROFILE], lists profiles, closes it.
     * Verifies the socket really answers for that profile before trusting the list.
     */
    suspend fun loadProfiles(id: ConnectionId, knownDefault: ProfileRow? = null): HermesResult<List<ProfileRow>> {
        val connection = store.get(id) ?: return HermesResult.Failed(HermesFailure.AuthRequired)
        // When the root profile is already known, its shared link answers. That link proved its
        // binding when it opened, and the home page keeps it open anyway, so no extra socket is dialled.
        if (knownDefault != null && knownDefault.name == DISCOVERY_PROFILE.value && knownDefault.path != null) {
            val shared = link(id, knownDefault)
            when (val r = shared.call("profiles.list", buildJsonObject { put("include_sessions", false) })) {
                is HermesResult.Ok -> {
                    val rows = (r.value as? JsonObject)?.let(ProfileRow::listFromResult)
                    val bound = rows?.firstOrNull { it.name == DISCOVERY_PROFILE.value }
                    if (rows != null && bound?.path != null && bound.path == shared.profile.path) return HermesResult.Ok(rows)
                    // The root profile is not what this phone remembers: ask again on a fresh, checked socket.
                }
                // A protocol failure can mean the remembered root profile is out of date. Anything else would fail below too.
                is HermesResult.Failed -> if (r.failure !is HermesFailure.Protocol) return r
            }
        }
        val socket = when (val opened = openSocket(connection, DISCOVERY_PROFILE)) {
            is HermesResult.Ok -> opened.value
            is HermesResult.Failed -> return opened
        }
        try {
            val runtime = when (val r = socket.call("runtime.describe")) {
                is HermesResult.Ok -> RuntimeDescription.fromResult(r.value as? JsonObject ?: return protocol("runtime.describe"))
                is HermesResult.Failed -> return r
            }
            val rows = when (val r = socket.call("profiles.list", buildJsonObject { put("include_sessions", false) })) {
                is HermesResult.Ok -> ProfileRow.listFromResult(r.value as? JsonObject ?: return protocol("profiles.list"))
                is HermesResult.Failed -> return r
            }
            val bound = rows.firstOrNull { it.name == DISCOVERY_PROFILE.value }
            if (bound == null || bound.path == null || bound.path != runtime.profileId) {
                return protocol("socket is not bound to the requested profile")
            }
            return HermesResult.Ok(rows)
        } finally {
            socket.close()
        }
    }

    val identity: ClientInfo get() = clientInfo

    private val links = HashMap<Pair<ConnectionId, String>, ProfileLink>()

    /** The shared link for one profile. Created once, reconnects on demand. */
    /** Called once for each new link, before anything is sent on it. */
    var onLinkCreated: ((ProfileLink) -> Unit)? = null

    @Synchronized
    fun link(id: ConnectionId, profile: ProfileRow): ProfileLink =
        links.getOrPut(id to profile.name) { ProfileLink(this, id, profile, scope, network).also { onLinkCreated?.invoke(it) } }

    /** Live state of every link opened in this run, for the diagnostics page. */
    @Synchronized
    fun linkStates(id: ConnectionId): List<Pair<String, ProfileLink.Status>> =
        links.filterKeys { it.first == id }.map { it.key.second to it.value.status.value }

    @Synchronized
    fun closeLinks(id: ConnectionId) {
        links.keys.filter { it.first == id }.forEach { links.remove(it)?.close() }
    }

    /** A socket for [profile] that has proven it answers for that profile and no other. */
    suspend fun openBoundSocket(id: ConnectionId, profile: ProfileRow): HermesResult<GatewaySocket> {
        val connection = store.get(id) ?: return HermesResult.Failed(HermesFailure.AuthRequired)
        val socket = when (val opened = openSocket(connection, ProfileId(profile.name))) {
            is HermesResult.Ok -> opened.value
            is HermesResult.Failed -> return opened
        }
        val runtime = when (val r = socket.call("runtime.describe")) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(RuntimeDescription::fromResult)
            is HermesResult.Failed -> {
                socket.close()
                return r
            }
        }
        if (runtime == null || profile.path == null || runtime.profileId != profile.path) {
            socket.close()
            return protocol("socket is not bound to profile ${profile.name}")
        }
        return HermesResult.Ok(socket)
    }

    private suspend fun openSocket(connection: SavedConnection, profile: ProfileId): HermesResult<GatewaySocket> {
        var last: HermesResult.Failed = HermesResult.Failed(HermesFailure.Offline)
        // A ticket is single use and lives 30 s. A rejected upgrade gets one fresh ticket, not a loop.
        repeat(2) {
            val bearer = when (val t = accessToken(connection.id)) {
                is HermesResult.Ok -> t.value
                is HermesResult.Failed -> return t
            }
            val ticket = when (val t = http(connection.baseUrl).mintGatewayTicket(bearer, profile)) {
                is HermesResult.Ok -> t.value
                is HermesResult.Failed -> return t
            }
            val socket = GatewaySocket(client, scope, clientInfo)
            when (val opened = socket.open(connection.baseUrl.webSocketUrl(), ticket)) {
                is HermesResult.Ok -> return HermesResult.Ok(socket)
                is HermesResult.Failed -> {
                    last = opened
                    val rejected = (opened.failure as? HermesFailure.Refused)?.rawReason == "upgrade_rejected"
                    if (!rejected) return opened
                }
            }
        }
        return last
    }

    // REST calls that name a profile. The caller passes the profile of the socket (or transcript)
    // the reference came from, captured when the chat was opened. Contract section 11.

    private suspend fun <T> withBearer(id: ConnectionId, block: suspend (HermesHttp, String) -> HermesResult<T>): HermesResult<T> {
        val connection = store.get(id) ?: return HermesResult.Failed(HermesFailure.AuthRequired)
        return when (val bearer = accessToken(id)) {
            is HermesResult.Ok -> block(http(connection.baseUrl), bearer.value)
            is HermesResult.Failed -> bearer
        }
    }

    suspend fun download(
        id: ConnectionId, profile: String, sessionId: String, path: String, maxBytes: Long,
        sink: OutputStream, onProgress: (Long, Long?) -> Unit,
    ): HermesResult<HermesHttp.Downloaded> =
        withBearer(id) { http, bearer -> http.download(bearer, ProfileId(profile), sessionId, path, maxBytes, sink, onProgress) }

    suspend fun uploadFile(id: ConnectionId, profile: String, fileName: String, body: RequestBody): HermesResult<JsonObject> =
        withBearer(id) { http, bearer -> http.uploadFile(bearer, ProfileId(profile), fileName, body) }

    suspend fun transcribe(id: ConnectionId, dataUrl: String, mime: String): HermesResult<HermesHttp.Transcript> =
        withBearer(id) { http, bearer -> http.transcribe(bearer, dataUrl, mime) }

    suspend fun restartGateway(id: ConnectionId): HermesResult<Unit> =
        withBearer(id) { http, bearer -> http.restartGateway(bearer) }

    enum class RestartOutcome { BACK, NOT_SEEN, TIMEOUT }

    /**
     * Watches the public status page after a restart was accepted. The page is served by the gateway
     * itself, so it stops answering while the gateway is down. BACK: it went away and answers again.
     * NOT_SEEN: it never stopped answering. TIMEOUT: it went away and did not return in time.
     */
    suspend fun awaitRestart(id: ConnectionId): RestartOutcome {
        val connection = store.get(id) ?: return RestartOutcome.TIMEOUT
        val http = http(connection.baseUrl)
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        var wentDown = false
        while (started.elapsedNow().inWholeMilliseconds < RESTART_WAIT_MS) {
            kotlinx.coroutines.delay(RESTART_POLL_MS)
            val up = http.status() is HermesResult.Ok
            when {
                !up -> wentDown = true
                wentDown -> return RestartOutcome.BACK
                started.elapsedNow().inWholeMilliseconds > RESTART_GO_DOWN_MS -> return RestartOutcome.NOT_SEEN
            }
        }
        return RestartOutcome.TIMEOUT
    }

    private fun protocol(detail: String) = HermesResult.Failed(HermesFailure.Protocol(detail))

    companion object {
        const val RESTART_POLL_MS = 1_500L
        /** How long the gateway may take to stop answering after it accepted a restart. */
        const val RESTART_GO_DOWN_MS = 45_000L
        const val RESTART_WAIT_MS = 180_000L
        const val REFRESH_LEAD_SECONDS = 60L
        /** Every Hermes install has the root profile `default`. Used only to ask for the profile list. */
        val DISCOVERY_PROFILE = ProfileId("default")
    }
}
