package app.hermob.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One line of a sanitized capture from `tools/phase0/captures`. */
data class Captured(val conn: String, val inbound: Boolean, val frame: JsonObject) {
    val method: String? get() = frame["method"]?.jsonPrimitive?.content
    val id: String? get() = frame["id"]?.jsonPrimitive?.content
    val params: JsonObject? get() = frame["params"] as? JsonObject
}

object Fixtures {
    val all = listOf("v5_default.jsonl", "v6_default.jsonl", "v7_default.jsonl", "v8_default.jsonl")

    fun load(name: String): List<Captured> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/$name")) { "fixture $name missing" }
        return stream.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map {
                val rec = Json.parseToJsonElement(it).jsonObject
                Captured(
                    conn = rec.getValue("conn").jsonPrimitive.content,
                    inbound = rec.getValue("dir").jsonPrimitive.content == "in",
                    frame = rec.getValue("frame").jsonObject,
                )
            }.toList()
        }
    }

    fun List<Captured>.decodedInbound(): List<JsonRpcFrame> = filter { it.inbound }.map { JsonRpc.decode(it.frame) }

    fun List<Captured>.events(): List<EventEnvelope> =
        decodedInbound().filterIsInstance<JsonRpcFrame.Event>().map { it.envelope }

    /** The response to the first outbound request with [method], optionally on one connection. */
    fun List<Captured>.responseTo(method: String, conn: String? = null, nth: Int = 0): JsonRpcFrame {
        val request = filter { !it.inbound && it.method == method && (conn == null || it.conn == conn) }[nth]
        val reply = first { it.inbound && it.method == null && it.id == request.id && it.conn == request.conn }
        return JsonRpc.decode(reply.frame)
    }
}
