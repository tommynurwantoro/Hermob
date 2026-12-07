package app.hermob.core.protocol

import kotlinx.serialization.json.JsonObject

/** One row of `profiles.list`. Contract sections 6.1 and 11. */
data class ProfileRow(
    val name: String,
    /** The profile's home directory on the host. Equals `runtime.describe.profile_id` of its socket. */
    val path: String?,
    val isDefault: Boolean,
    val displayName: String?,
    val description: String?,
    val model: String?,
    val provider: String?,
) {
    companion object {
        fun listFromResult(result: JsonObject): List<ProfileRow> =
            result.array("profiles")?.mapNotNull { row ->
                val obj = row as? JsonObject ?: return@mapNotNull null
                val name = obj.string("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ProfileRow(
                    name = name,
                    path = obj.string("path"),
                    isDefault = obj.bool("is_default") == true,
                    displayName = obj.string("display_name")?.takeIf { it.isNotBlank() },
                    description = obj.string("description")?.takeIf { it.isNotBlank() },
                    model = obj.string("model")?.takeIf { it.isNotBlank() },
                    provider = obj.string("provider")?.takeIf { it.isNotBlank() },
                )
            }.orEmpty()
    }
}

/** The part of `runtime.describe` the app acts on. */
data class RuntimeDescription(val profileId: String?, val capabilities: Set<String>) {
    companion object {
        fun fromResult(result: JsonObject) =
            RuntimeDescription(result.string("profile_id"), result.strings("capabilities").toSet())
    }
}
