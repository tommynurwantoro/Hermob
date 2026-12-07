package app.hermob.core.protocol

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.RefusalReason
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One inbound text frame on `/api/ws` (subprotocol `hermes-gateway-v1`). Contract section 5. */
sealed interface JsonRpcFrame {
    data class Response(val id: String, val result: JsonElement) : JsonRpcFrame

    data class Error(val id: String?, val code: Int, val message: String, val data: JsonObject?) : JsonRpcFrame {
        fun toFailure(): HermesFailure = when (code) {
            CODE_REFUSAL -> {
                val raw = data.string("reason") ?: message
                HermesFailure.Refused(
                    reason = RefusalReason.fromWire(raw),
                    rawReason = raw,
                    field = data.string("field"),
                    revision = data.long("revision"),
                    executionGeneration = data.long("execution_generation"),
                )
            }
            CODE_METHOD_NOT_FOUND -> HermesFailure.Unsupported(message)
            CODE_STORAGE_UNAVAILABLE -> HermesFailure.ServerError(code, message, retryable = true)
            else -> HermesFailure.ServerError(code, message, retryable = false)
        }
    }

    /** Notification with `method: "event"`. The event name is `params.type`. */
    data class Event(val envelope: EventEnvelope) : JsonRpcFrame

    /** Server to client request (`srq-...`). Must be answered, `-32601` when not implemented. */
    data class ServerRequest(val id: String, val method: String, val params: JsonObject?) : JsonRpcFrame

    /** Not valid JSON-RPC. Dropped by the caller, never fatal. */
    data class Malformed(val reason: String) : JsonRpcFrame

    companion object {
        const val CODE_METHOD_NOT_FOUND = -32601
        const val CODE_INTERNAL = -32603
        const val CODE_REFUSAL = 4001
        const val CODE_STORAGE_UNAVAILABLE = 5001
    }
}

object JsonRpc {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(text: String): JsonRpcFrame {
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return JsonRpcFrame.Malformed("not json")
        }
        return decode(root)
    }

    fun decode(root: JsonElement): JsonRpcFrame {
        if (root !is JsonObject) return JsonRpcFrame.Malformed("not an object")
        val id = root["id"].idString()
        val method = root.string("method")
        return when {
            method == "event" -> {
                val params = root["params"] as? JsonObject ?: return JsonRpcFrame.Malformed("event without params")
                val envelope = EventEnvelope.fromParams(params) ?: return JsonRpcFrame.Malformed("event without type")
                JsonRpcFrame.Event(envelope)
            }
            method != null && id != null -> JsonRpcFrame.ServerRequest(id, method, root["params"] as? JsonObject)
            method != null -> JsonRpcFrame.Malformed("notification with unknown method")
            root["error"] is JsonObject -> {
                val err = root["error"] as JsonObject
                JsonRpcFrame.Error(
                    id = id,
                    code = err.long("code")?.toInt() ?: JsonRpcFrame.CODE_INTERNAL,
                    message = err.string("message").orEmpty(),
                    data = err["data"] as? JsonObject,
                )
            }
            id != null && "result" in root -> JsonRpcFrame.Response(id, root.getValue("result"))
            else -> JsonRpcFrame.Malformed("neither request, response nor event")
        }
    }

    /**
     * Encodes a client request. Refuses a `profile` param: on a signed-in socket the gateway
     * would route that request to any served profile (contract section 11), so the only safe
     * request is one that names no profile and is answered for the socket's own.
     */
    fun request(id: String, method: String, params: JsonObject): String {
        require(PROFILE_PARAM !in params) { "$method: per-request profile routing is forbidden" }
        return encodeRequest(id, method, params)
    }

    private const val PROFILE_PARAM = "profile"

    private fun encodeRequest(id: String, method: String, params: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        put("params", params)
    }.toString()

    /** Answer to a server request the app does not implement. */
    fun methodNotFound(id: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject {
            put("code", JsonRpcFrame.CODE_METHOD_NOT_FOUND)
            put("message", "Method not found")
        })
    }.toString()

    private fun JsonElement?.idString(): String? = when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> content
        else -> null
    }
}
