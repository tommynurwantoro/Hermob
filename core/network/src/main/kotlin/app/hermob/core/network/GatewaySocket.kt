package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.protocol.EventEnvelope
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.JsonRpc
import app.hermob.core.protocol.JsonRpcFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException

data class ClientInfo(val name: String, val version: String) {
    val kind: String get() = "mobile"
}

/**
 * One dial of `/api/ws` for one profile. Single use: after it closes, mint a new ticket and
 * build a new instance. Contract sections 4 and 5.
 *
 * Nothing here logs. Frames can carry prompts, file paths and command lines.
 */
class GatewaySocket(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val clientInfo: ClientInfo,
    private val timing: Timing = Timing(),
) {
    data class Timing(
        val readyTimeoutMs: Long = 15_000,
        val callTimeoutMs: Long = 30_000,
        val pingIntervalMs: Long = 15_000,
        val livenessTimeoutMs: Long = 45_000,
    )

    data class Ready(val sessionAuthority: Boolean)

    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<HermesResult<JsonElement>>>()
    private val inbound = Channel<EventEnvelope>(Channel.UNLIMITED)
    private val ready = CompletableDeferred<HermesResult<Ready>>()
    private val closed = CompletableDeferred<HermesFailure>()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var lastInboundAt = System.nanoTime()
    private var heartbeat: Job? = null

    /** Session and global events in arrival order. Completes when the socket closes. */
    val events: Flow<EventEnvelope> = inbound.receiveAsFlow()

    /** Completes once, with the reason this socket ended. */
    suspend fun awaitClosed(): HermesFailure = closed.await()

    val isClosed: Boolean get() = closed.isCompleted

    /**
     * Dials, waits for `gateway.ready`, then declares capabilities and identity.
     * The ticket travels as a subprotocol entry so it never appears in a URL.
     */
    suspend fun open(webSocketUrl: String, ticket: String): HermesResult<Ready> {
        check(socket == null) { "GatewaySocket is single use" }
        val request = Request.Builder().url(webSocketUrl)
            .header("Sec-WebSocket-Protocol", "$SUBPROTOCOL, $TICKET_PREFIX$ticket")
            .build()
        socket = client.newWebSocket(request, Listener())
        val result = withTimeoutOrNull(timing.readyTimeoutMs) { ready.await() }
            ?: HermesResult.Failed(HermesFailure.Offline).also { shutdown(HermesFailure.Offline) }
        if (result !is HermesResult.Ok) return result
        if (!result.value.sessionAuthority) {
            // Not the gateway's own listener: the canonical wire and durable admission are absent.
            val failure = HermesFailure.Unsupported("this server has no session authority")
            shutdown(failure)
            return HermesResult.Failed(failure)
        }
        for (params in listOf(
            buildJsonObject { put("server_requests", true) },
            buildJsonObject { putJsonObject("client") { put("name", clientInfo.name); put("version", clientInfo.version); put("kind", clientInfo.kind) } },
        )) {
            val declared = call("client.capabilities", params)
            if (declared is HermesResult.Failed) {
                shutdown(declared.failure)
                return declared
            }
        }
        heartbeat = scope.launch { heartbeatLoop() }
        return result
    }

    /** [timeoutMs] overrides the default wait, for the few calls that carry a large frame. */
    suspend fun call(method: String, params: JsonObject = EMPTY, timeoutMs: Long? = null): HermesResult<JsonElement> {
        val ws = socket
        if (ws == null || closed.isCompleted) return HermesResult.Failed(HermesFailure.Offline)
        val id = "m-${ids.incrementAndGet()}"
        val frame = JsonRpc.request(id, method, params)
        val reply = CompletableDeferred<HermesResult<JsonElement>>()
        pending[id] = reply
        if (!ws.send(frame)) {
            pending.remove(id)
            return HermesResult.Failed(HermesFailure.Offline)
        }
        // From here the request may have reached the server, so silence is "unknown", not "failed".
        return withTimeoutOrNull(timeoutMs ?: timing.callTimeoutMs) { reply.await() }
            ?: HermesResult.Failed(HermesFailure.UnknownOutcome).also { pending.remove(id) }
    }

    fun close() = shutdown(HermesFailure.Offline, code = 1000)

    private suspend fun heartbeatLoop() {
        while (scope.isActive && !closed.isCompleted) {
            delay(timing.pingIntervalMs)
            val silentMs = (System.nanoTime() - lastInboundAt) / 1_000_000
            // The ping only exists to make the server say something. A frame that just arrived already proved it alive.
            if (silentMs >= timing.pingIntervalMs) scope.launch { call("gateway.ping") }
            if (silentMs > timing.livenessTimeoutMs) {
                shutdown(HermesFailure.Offline)
                return
            }
        }
    }

    private fun shutdown(reason: HermesFailure, code: Int? = null) {
        if (!closed.complete(reason)) return
        heartbeat?.cancel()
        ready.complete(HermesResult.Failed(reason))
        socket?.let { if (code != null) it.close(code, null) else it.cancel() }
        // A request already written may have been applied. Only the caller can reconcile it.
        val unknown = HermesResult.Failed(HermesFailure.UnknownOutcome)
        pending.values.forEach { it.complete(unknown) }
        pending.clear()
        inbound.close()
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            lastInboundAt = System.nanoTime()
            when (val frame = JsonRpc.decode(text)) {
                is JsonRpcFrame.Response -> pending.remove(frame.id)?.complete(HermesResult.Ok(frame.result))
                is JsonRpcFrame.Error -> frame.id?.let { pending.remove(it) }?.complete(HermesResult.Failed(frame.toFailure()))
                is JsonRpcFrame.Event -> {
                    val event = frame.envelope.event
                    if (event is GatewayEvent.GatewayReady && !ready.isCompleted) {
                        ready.complete(HermesResult.Ok(Ready(event.sessionAuthority)))
                    } else {
                        inbound.trySend(frame.envelope)
                    }
                }
                // sudo, secret and Desktop-only requests are never collected on the phone.
                is JsonRpcFrame.ServerRequest -> webSocket.send(JsonRpc.methodNotFound(frame.id))
                is JsonRpcFrame.Malformed -> Unit
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
            shutdown(HermesFailure.Offline)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = shutdown(HermesFailure.Offline)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // The gateway rejects a bad ticket or Host before the upgrade, as plain HTTP 403/401.
            val reason = when {
                response?.code == 401 -> HermesFailure.AuthRequired
                response?.code == 403 -> HermesFailure.Refused(app.hermob.core.model.RefusalReason.PERMISSION_DENIED, "upgrade_rejected")
                t is SSLException -> HermesFailure.Tls(t.javaClass.simpleName)
                else -> HermesFailure.Offline
            }
            shutdown(reason)
        }
    }

    companion object {
        const val SUBPROTOCOL = "hermes-gateway-v1"
        const val TICKET_PREFIX = "hermes-gateway-ticket."
        private val EMPTY = JsonObject(emptyMap())
    }
}
