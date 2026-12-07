package app.hermob.android.data

import app.hermob.core.model.ConnectionId
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.network.GatewaySocket
import app.hermob.core.protocol.EventEnvelope
import app.hermob.core.protocol.ProfileRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.random.Random

/**
 * The one live socket for one profile of one gateway. App scoped, so leaving a screen does not
 * drop the subscription or disturb a running turn. Everything sent through it is answered for
 * [profile] only, because requests never name a profile (contract section 11).
 */
class ProfileLink(
    private val repository: GatewayRepository,
    val connectionId: ConnectionId,
    val profile: ProfileRow,
    private val scope: CoroutineScope,
    private val network: NetworkMonitor,
) {
    sealed interface Status {
        data object Connecting : Status
        data object Ready : Status
        data class Down(val failure: HermesFailure) : Status
        /** Nobody uses the link, so its socket was closed on purpose. The next holder or call reopens it. */
        data object Idle : Status
    }

    private val mutex = Mutex()
    private var socket: GatewaySocket? = null

    private val statusFlow = MutableStateFlow<Status>(Status.Connecting)
    val status: StateFlow<Status> = statusFlow

    /** Goes up by one each time a new socket is ready. Subscribers must resubscribe their sessions then. */
    private val generationFlow = MutableStateFlow(0)
    val generation: StateFlow<Int> = generationFlow

    private val eventFlow = MutableSharedFlow<EventEnvelope>(extraBufferCapacity = 4096)
    val events: SharedFlow<EventEnvelope> = eventFlow

    private var holders = 0
    private var keeper: Job? = null
    private var idleJob: Job? = null

    /** While at least one holder exists the link reconnects by itself. Pair every call with [release]. */
    @Synchronized
    fun retain() {
        holders++
        idleJob?.cancel()
        idleJob = null
        if (statusFlow.value == Status.Idle) statusFlow.value = Status.Connecting
        if (keeper == null) keeper = scope.launch { keepConnected() }
    }

    @Synchronized
    fun release() {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0) {
            keeper?.cancel()
            keeper = null
            closeWhenIdle()
        }
    }

    /**
     * A socket nobody holds still pings every 15 s and keeps the radio awake, so it is closed a
     * little after the last holder left. The wait covers moving from one screen to the next.
     */
    @Synchronized
    private fun closeWhenIdle() {
        if (holders > 0 || idleJob?.isActive == true) return
        idleJob = scope.launch {
            delay(IDLE_CLOSE_MS)
            mutex.withLock {
                // Checked under the lock: a holder that arrived meanwhile either got here first or reopens after.
                if (synchronized(this@ProfileLink) { holders } > 0) return@withLock
                val open = socket ?: return@withLock
                socket = null
                open.close()
                statusFlow.value = Status.Idle
            }
        }
    }

    /**
     * Backoff 1 to 30 s with jitter, paused while Android reports no network, and cut short the
     * moment a network appears. A plain loop, not `collect`: two failures in a row are the same
     * StateFlow value, so a collector would never see the second one.
     */
    private suspend fun keepConnected() {
        var attempt = 0
        connect()
        while (scope.isActive) {
            val down = status.first { it is Status.Down } as Status.Down
            // An expired sign-in is not retried. A later call (after signing in again) reopens the link.
            if (down.failure == HermesFailure.AuthRequired) {
                status.first { it !is Status.Down }
                continue
            }
            if (!network.online.value) {
                network.online.first { it }
                attempt = 0
            } else {
                val wait = BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)] + Random.nextLong(0, 400)
                if (withTimeoutOrNull(wait) { network.available.first() } != null) attempt = 0
            }
            if (connect() is HermesResult.Ok) attempt = 0 else attempt++
        }
    }

    suspend fun connect(): HermesResult<Unit> = when (val opened = ensureOpen()) {
        is HermesResult.Ok -> HermesResult.Ok(Unit)
        is HermesResult.Failed -> opened
    }

    suspend fun call(method: String, params: JsonObject, timeoutMs: Long? = null): HermesResult<JsonElement> = when (val opened = ensureOpen()) {
        is HermesResult.Ok -> opened.value.call(method, params, timeoutMs)
        is HermesResult.Failed -> opened
    }

    private suspend fun ensureOpen(): HermesResult<GatewaySocket> = mutex.withLock {
        socket?.takeIf { !it.isClosed }?.let { return@withLock HermesResult.Ok(it) }
        statusFlow.value = Status.Connecting
        when (val opened = repository.openBoundSocket(connectionId, profile)) {
            is HermesResult.Ok -> {
                val fresh = opened.value
                socket = fresh
                scope.launch {
                    fresh.events.collect { eventFlow.emit(it) }
                    if (socket === fresh) statusFlow.value = Status.Down(fresh.awaitClosed())
                }
                statusFlow.value = Status.Ready
                generationFlow.value += 1
                // Opened by a call on a link nobody holds: it must not stay open for good.
                closeWhenIdle()
                opened
            }
            is HermesResult.Failed -> {
                statusFlow.value = Status.Down(opened.failure)
                opened
            }
        }
    }

    fun close() {
        synchronized(this) {
            keeper?.cancel()
            keeper = null
            idleJob?.cancel()
            idleJob = null
            holders = 0
        }
        socket?.close()
    }

    private companion object {
        val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 16_000, 30_000)
        const val IDLE_CLOSE_MS = 10_000L
    }
}
