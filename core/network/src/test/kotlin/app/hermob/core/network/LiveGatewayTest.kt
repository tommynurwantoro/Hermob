package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Read-only check of [GatewaySocket] against the real local gateway. Creates nothing, costs nothing.
 * Skipped unless HERMOB_LIVE_HERMES points at the hermes binary:
 *
 *     HERMOB_LIVE_HERMES=~/.local/bin/hermes tools/gw.sh :core:network:test --tests '*LiveGatewayTest*' --rerun
 *
 * It uses a native loopback ticket from `hermes gateway attach --json`, which is never printed.
 */
class LiveGatewayTest {
    private val hermes: String? = System.getenv("HERMOB_LIVE_HERMES")

    private fun attach(): Pair<String, String> {
        val process = ProcessBuilder(hermes, "gateway", "attach", "--json").redirectErrorStream(false).start()
        val line = process.inputStream.bufferedReader().readLines().last { it.isNotBlank() }
        check(process.waitFor() == 0) { "gateway attach failed" }
        val data = Json.parseToJsonElement(line).jsonObject
        val url = (data["url"] ?: data.getValue("ws_url")).jsonPrimitive.content
        return url to data.getValue("ticket").jsonPrimitive.content
    }

    @Test
    fun `handshake, discovery and session list on the real gateway`() = runBlocking<Unit> {
        assumeTrue("HERMOB_LIVE_HERMES not set", !hermes.isNullOrBlank())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val socket = GatewaySocket(OkHttpClient(), scope, ClientInfo("hermes-mobile-probe", "0"))
        try {
            val (url, ticket) = attach()
            val ready = assertIs<HermesResult.Ok<GatewaySocket.Ready>>(socket.open(url, ticket)).value
            assertTrue(ready.sessionAuthority)

            val describe = assertIs<HermesResult.Ok<*>>(socket.call("runtime.describe")).value as JsonObject
            val capabilities = describe.getValue("capabilities").jsonArray.map { it.jsonPrimitive.content }
            assertTrue(capabilities.containsAll(listOf("durable-admission-v1", "event-replay-v1", "session-transcript-v1")), capabilities.toString())

            val profiles = assertIs<HermesResult.Ok<*>>(socket.call("profiles.list", buildJsonObject { put("include_sessions", false) })).value as JsonObject
            val names = profiles.getValue("profiles").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertTrue("default" in names, names.toString())
            // The socket's own profile is identified by its home path, which is how the app verifies the binding.
            val rows = app.hermob.core.protocol.ProfileRow.listFromResult(profiles)
            val runtime = app.hermob.core.protocol.RuntimeDescription.fromResult(describe)
            assertEquals(names, rows.map { it.name })
            assertEquals(rows.single { it.isDefault }.path, runtime.profileId)

            val live = assertIs<HermesResult.Ok<*>>(socket.call("session.list", buildJsonObject { put("scope", "live"); put("limit", 5); put("picker", true) })).value as JsonObject
            assertTrue("sessions" in live)

            val unknown = assertIs<HermesResult.Failed>(socket.call("no.such.method")).failure
            assertIs<HermesFailure.Unsupported>(unknown)
            assertEquals(HermesResult.Ok(Json.parseToJsonElement("""{"ok":true}""")), socket.call("gateway.ping"))
        } finally {
            socket.close()
            scope.cancel()
        }
    }
}
