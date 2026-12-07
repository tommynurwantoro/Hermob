package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.protocol.GatewayEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A scripted peer that speaks the handshake observed on the real gateway (contract section 4). */
class GatewaySocketTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val received = CopyOnWriteArrayList<JsonObject>()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun wsUrl() = server.url("/api/ws").toString().replaceFirst("http", "ws")

    private fun socket(timing: GatewaySocket.Timing = GatewaySocket.Timing(readyTimeoutMs = 3000, callTimeoutMs = 1500)) =
        GatewaySocket(client, scope, ClientInfo("hermob-test", "0"), timing)

    /** Sends gateway.ready, answers every request through [answer] (null means stay silent). */
    private fun peer(sessionAuthority: Boolean = true, answer: (WebSocket, JsonObject) -> String? = { _, req -> ok(req) }) =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"change_events":true,"heartbeat":true,"replay_epoch":"e1","session_authority":$sessionAuthority}}}""")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val frame = Json.parseToJsonElement(text).jsonObject
                received += frame
                if ("method" in frame) answer(webSocket, frame)?.let(webSocket::send)
            }
        }).build()

    private fun ok(req: JsonObject, result: String = """{"ok":true}""") =
        """{"jsonrpc":"2.0","id":"${req.getValue("id").jsonPrimitive.content}","result":$result}"""

    @Test
    fun `handshake declares server requests then a mobile identity, ticket rides in the subprotocol`() = runBlocking<Unit> {
        server.enqueue(peer())
        val s = socket()
        val ready = assertIs<HermesResult.Ok<GatewaySocket.Ready>>(s.open(wsUrl(), "TICKET-1")).value
        assertTrue(ready.sessionAuthority)

        val upgrade = server.takeRequest()
        assertEquals("hermes-gateway-v1, hermes-gateway-ticket.TICKET-1", upgrade.headers["Sec-WebSocket-Protocol"])
        assertEquals(null, upgrade.headers["Origin"])
        assertTrue("TICKET-1" !in upgrade.url.toString())

        assertEquals(listOf("client.capabilities", "client.capabilities"), received.map { it.getValue("method").jsonPrimitive.content })
        assertEquals("true", received[0].getValue("params").jsonObject.getValue("server_requests").toString())
        assertEquals("mobile", received[1].getValue("params").jsonObject.getValue("client").jsonObject.getValue("kind").jsonPrimitive.content)
        s.close()
    }

    @Test
    fun `call returns the result and a refusal maps to a typed failure`() = runBlocking<Unit> {
        server.enqueue(peer { _, req ->
            when (req.getValue("method").jsonPrimitive.content) {
                "session.interrupt" -> """{"jsonrpc":"2.0","id":"${req.getValue("id").jsonPrimitive.content}","error":{"code":4001,"message":"stale_generation","data":{"reason":"stale_generation"}}}"""
                else -> ok(req)
            }
        })
        val s = socket()
        assertIs<HermesResult.Ok<*>>(s.open(wsUrl(), "t"))
        assertIs<HermesResult.Ok<*>>(s.call("gateway.ping"))
        val refused = assertIs<HermesFailure.Refused>(assertIs<HermesResult.Failed>(s.call("session.interrupt")).failure)
        assertEquals("stale_generation", refused.rawReason)
        s.close()
    }

    @Test
    fun `events are delivered in order and server requests are declined`() = runBlocking<Unit> {
        server.enqueue(peer { ws, req ->
            if (req.getValue("method").jsonPrimitive.content == "gateway.ping") {
                ws.send("""{"jsonrpc":"2.0","id":"srq-9","method":"sudo","params":{}}""")
                ws.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"message.delta","session_id":"s","seq":1,"payload":{"text":"a"}}}""")
            }
            ok(req)
        })
        val s = socket()
        assertIs<HermesResult.Ok<*>>(s.open(wsUrl(), "t"))
        assertIs<HermesResult.Ok<*>>(s.call("gateway.ping"))
        val event = withTimeout(3000) { s.events.first() }
        assertEquals(GatewayEvent.MessageDelta("a", null, null, null), event.event)
        withTimeout(3000) { while (received.none { it["id"]?.jsonPrimitive?.content == "srq-9" }) kotlinx.coroutines.delay(20) }
        val declined = received.first { it["id"]?.jsonPrimitive?.content == "srq-9" }
        assertEquals("-32601", declined.getValue("error").jsonObject.getValue("code").toString())
        s.close()
    }

    @Test
    fun `a rejected upgrade is a refusal, as the real gateway answers a bad ticket with 403`() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(403).build())
        val failure = assertIs<HermesResult.Failed>(socket().open(wsUrl(), "stale")).failure
        assertEquals("upgrade_rejected", assertIs<HermesFailure.Refused>(failure).rawReason)
    }

    @Test
    fun `a 401 on the upgrade means sign in again`() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(socket().open(wsUrl(), "t")).failure)
    }

    @Test
    fun `a server without session authority is refused`() = runBlocking<Unit> {
        server.enqueue(peer(sessionAuthority = false))
        assertIs<HermesFailure.Unsupported>(assertIs<HermesResult.Failed>(socket().open(wsUrl(), "t")).failure)
    }

    @Test
    fun `no answer is an unknown outcome, never a silent failure`() = runBlocking<Unit> {
        server.enqueue(peer { _, req ->
            if (req.getValue("method").jsonPrimitive.content == "prompt.submit") null else ok(req)
        })
        val s = socket()
        assertIs<HermesResult.Ok<*>>(s.open(wsUrl(), "t"))
        assertEquals(HermesFailure.UnknownOutcome, assertIs<HermesResult.Failed>(s.call("prompt.submit")).failure)
        s.close()
    }

    @Test
    fun `socket loss fails in-flight calls as unknown and later calls as offline`() = runBlocking<Unit> {
        server.enqueue(peer { ws, req ->
            if (req.getValue("method").jsonPrimitive.content == "prompt.submit") { ws.cancel(); null } else ok(req)
        })
        val s = socket(GatewaySocket.Timing(readyTimeoutMs = 3000, callTimeoutMs = 10_000))
        assertIs<HermesResult.Ok<*>>(s.open(wsUrl(), "t"))
        assertEquals(HermesFailure.UnknownOutcome, assertIs<HermesResult.Failed>(s.call("prompt.submit")).failure)
        withTimeout(3000) { s.awaitClosed() }
        assertEquals(HermesFailure.Offline, assertIs<HermesResult.Failed>(s.call("gateway.ping")).failure)
    }

    @Test
    fun `silence past the liveness window closes the socket`() = runBlocking<Unit> {
        server.enqueue(peer { _, req ->
            if (req.getValue("method").jsonPrimitive.content == "gateway.ping") null else ok(req)
        })
        val s = socket(GatewaySocket.Timing(readyTimeoutMs = 3000, callTimeoutMs = 300, pingIntervalMs = 150, livenessTimeoutMs = 400))
        assertIs<HermesResult.Ok<*>>(s.open(wsUrl(), "t"))
        assertEquals(HermesFailure.Offline, withTimeout(5000) { s.awaitClosed() })
    }
}
