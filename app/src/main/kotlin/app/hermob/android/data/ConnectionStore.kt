package app.hermob.android.data

import app.hermob.android.security.SecretBox
import app.hermob.core.model.ConnectionId
import app.hermob.core.network.BaseUrl
import app.hermob.core.network.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A gateway the user signed in to. Holds full remote-control credentials for that host. */
class SavedConnection(
    val id: ConnectionId,
    val baseUrl: BaseUrl,
    val serverVersion: String?,
    val tokens: Tokens,
) {
    override fun toString(): String = "SavedConnection(id=${id.value}, redacted)"
}

/**
 * Connections and their tokens in one Keystore-encrypted file under `noBackupFilesDir`.
 * Nothing here is written to logs, preferences or backups.
 */
class ConnectionStore(private val file: File, private val box: SecretBox) {
    private val state = MutableStateFlow(load())
    val connections: StateFlow<List<SavedConnection>> = state.asStateFlow()

    fun get(id: ConnectionId): SavedConnection? = state.value.firstOrNull { it.id == id }

    /** Signing in again to a known origin replaces its tokens instead of adding a duplicate. */
    @Synchronized
    fun save(baseUrl: BaseUrl, serverVersion: String?, tokens: Tokens): SavedConnection {
        val existing = state.value.firstOrNull { it.baseUrl == baseUrl }
        val saved = SavedConnection(existing?.id ?: ConnectionId(UUID.randomUUID().toString()), baseUrl, serverVersion, tokens)
        persist(state.value.filterNot { it.id == saved.id } + saved)
        return saved
    }

    @Synchronized
    fun updateTokens(id: ConnectionId, tokens: Tokens) {
        val current = get(id) ?: return
        persist(state.value.map { if (it.id == id) SavedConnection(id, current.baseUrl, current.serverVersion, tokens) else it })
    }

    @Synchronized
    fun remove(id: ConnectionId) = persist(state.value.filterNot { it.id == id })

    private fun persist(list: List<SavedConnection>) {
        val json = JSONArray()
        for (c in list) {
            json.put(
                JSONObject()
                    .put("id", c.id.value)
                    .put("base_url", c.baseUrl.toString())
                    .put("server_version", c.serverVersion ?: JSONObject.NULL)
                    .put("access_token", c.tokens.accessToken)
                    .put("refresh_token", c.tokens.refreshToken)
                    .put("expires_at", c.tokens.expiresAtEpochSeconds)
                    .put("provider", c.tokens.provider)
                    .put("user_id", c.tokens.userId ?: JSONObject.NULL)
            )
        }
        if (list.isEmpty()) {
            file.delete()
        } else {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(box.encrypt(json.toString().toByteArray(Charsets.UTF_8)))
            if (!tmp.renameTo(file)) {
                file.delete()
                check(tmp.renameTo(file)) { "could not store connections" }
            }
        }
        state.value = list
    }

    private fun load(): List<SavedConnection> {
        if (!file.isFile) return emptyList()
        val plain = box.decrypt(file.readBytes())
        if (plain == null) {
            // Key is gone (reinstall or restored data). The tokens are unreadable, so start clean.
            file.delete()
            return emptyList()
        }
        return try {
            val json = JSONArray(String(plain, Charsets.UTF_8))
            (0 until json.length()).mapNotNull { index ->
                val o = json.getJSONObject(index)
                val base = (BaseUrl.parse(o.getString("base_url"), allowCleartext = false) as? BaseUrl.Parsed.Ok)?.baseUrl
                    ?: return@mapNotNull null
                SavedConnection(
                    id = ConnectionId(o.getString("id")),
                    baseUrl = base,
                    serverVersion = o.optString("server_version").takeIf { !o.isNull("server_version") },
                    tokens = Tokens(
                        accessToken = o.getString("access_token"),
                        refreshToken = o.getString("refresh_token"),
                        expiresAtEpochSeconds = o.getLong("expires_at"),
                        provider = o.getString("provider"),
                        userId = o.optString("user_id").takeIf { !o.isNull("user_id") },
                    ),
                )
            }
        } catch (e: JSONException) {
            file.delete()
            emptyList()
        }
    }
}
