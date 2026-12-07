package app.hermob.core.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// Lenient readers. A missing key, a null and a value of the wrong type all read as null,
// so a server that adds or changes a field never crashes the decoder.

internal fun JsonObject?.string(key: String): String? {
    val v = this?.get(key) as? JsonPrimitive ?: return null
    return if (v is JsonNull || !v.isString) null else v.content
}

internal fun JsonObject?.long(key: String): Long? {
    val v = this?.get(key) as? JsonPrimitive ?: return null
    return if (v.isString) null else v.longOrNull
}

internal fun JsonObject?.double(key: String): Double? {
    val v = this?.get(key) as? JsonPrimitive ?: return null
    return if (v.isString) null else v.doubleOrNull
}

internal fun JsonObject?.bool(key: String): Boolean? {
    val v = this?.get(key) as? JsonPrimitive ?: return null
    return if (v.isString) null else v.booleanOrNull
}

internal fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject

internal fun JsonObject?.array(key: String): JsonArray? = this?.get(key) as? JsonArray

internal fun JsonObject?.strings(key: String): List<String> =
    array(key)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
