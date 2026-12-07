package app.hermob.core.protocol

import app.hermob.core.model.HermesFailure
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Hostile and broken input. These frames are not gateway captures, they are what a bad peer could send. */
class JsonRpcDecodeTest {
    @Test
    fun `garbage never throws`() {
        for (bad in listOf("", "   ", "not json", "[1,2]", "42", "null", "{", "{\"jsonrpc\":\"2.0\"}", "{\"method\":\"event\"}",
            "{\"method\":\"event\",\"params\":{}}", "{\"method\":\"event\",\"params\":[]}", "{\"id\":{},\"result\":1}")) {
            assertIs<JsonRpcFrame.Malformed>(JsonRpc.decode(bad), bad)
        }
    }

    @Test
    fun `wrong field types read as absent`() {
        val frame = JsonRpc.decode(
            """{"method":"event","params":{"type":"message.delta","seq":"7","session_id":5,"payload":{"text":12,"offset":"x"}}}"""
        )
        val envelope = assertIs<JsonRpcFrame.Event>(frame).envelope
        assertEquals(null, envelope.seq)
        assertEquals(null, envelope.sessionId)
        assertEquals(GatewayEvent.MessageDelta(null, null, null, null), envelope.event)
    }

    @Test
    fun `server request is recognised and declined with method not found`() {
        val frame = assertIs<JsonRpcFrame.ServerRequest>(JsonRpc.decode("""{"jsonrpc":"2.0","id":"srq-1","method":"sudo","params":{}}"""))
        assertEquals("sudo", frame.method)
        val reply = assertIs<JsonRpcFrame.Error>(JsonRpc.decode(JsonRpc.methodNotFound(frame.id)))
        assertEquals("srq-1", reply.id)
        assertIs<HermesFailure.Unsupported>(reply.toFailure())
    }

    @Test
    fun `a request can never name another profile`() {
        val params = kotlinx.serialization.json.buildJsonObject {
            put("scope", kotlinx.serialization.json.JsonPrimitive("live"))
            put("profile", kotlinx.serialization.json.JsonPrimitive("gamu"))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> { JsonRpc.request("1", "session.list", params) }
    }

    @Test
    fun `internal error is not retried blindly`() {
        val error = assertIs<JsonRpcFrame.Error>(JsonRpc.decode("""{"id":"1","error":{"code":-32603,"message":"internal error"}}"""))
        assertEquals(HermesFailure.ServerError(-32603, "internal error", retryable = false), error.toFailure())
    }
}
