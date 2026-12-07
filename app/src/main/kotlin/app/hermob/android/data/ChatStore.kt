package app.hermob.android.data

import app.hermob.android.data.db.CachedProfilesEntity
import app.hermob.android.data.db.CachedSessionEntity
import app.hermob.core.protocol.ProfileRow
import app.hermob.android.data.db.CachedTranscriptEntity
import app.hermob.android.data.db.DraftEntity
import app.hermob.android.data.db.HermobDao
import app.hermob.android.data.db.PendingSubmissionEntity
import app.hermob.core.model.ConnectionId
import app.hermob.core.protocol.ImageRef
import app.hermob.core.protocol.SessionRow
import app.hermob.core.protocol.TranscriptRow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local storage for one profile of one gateway. The scope is fixed at construction, so a caller
 * cannot read or write another profile's rows by passing the wrong id.
 */
class ChatStore(private val dao: HermobDao, connectionId: ConnectionId, private val profile: String) {
    private val connection = connectionId.value

    /** One message still owed to the gateway, with the exact payload to resend. */
    data class Pending(
        val submissionId: String,
        val text: String,
        val createRequestId: String?,
        val images: List<ImageRef> = emptyList(),
        val displayText: String? = null,
        val attachmentNames: List<String> = emptyList(),
    )

    suspend fun addPending(pending: Pending, sessionId: String?) {
        val images = if (pending.images.isEmpty()) null else JSONArray().also { array ->
            pending.images.forEach { array.put(JSONObject().put("path", it.path).put("mime", it.mime)) }
        }.toString()
        dao.putPending(
            PendingSubmissionEntity(
                pending.submissionId, connection, profile, sessionId, pending.createRequestId, pending.text, System.currentTimeMillis(),
                images, pending.displayText, pending.attachmentNames.takeIf { it.isNotEmpty() }?.joinToString("\n"),
            )
        )
    }

    suspend fun removePending(submissionId: String) = dao.deletePending(submissionId)

    suspend fun attachPending(createRequestId: String, sessionId: String) =
        dao.attachPendingToSession(connection, profile, createRequestId, sessionId)

    suspend fun pending(sessionId: String?): List<Pending> =
        (if (sessionId == null) dao.pendingWithoutSession(connection, profile) else dao.pendingForSession(connection, profile, sessionId))
            .map { row ->
                val images = try {
                    row.attachmentsJson?.let { raw ->
                        val array = JSONArray(raw)
                        (0 until array.length()).map { i -> array.getJSONObject(i).let { ImageRef(it.getString("path"), it.getString("mime")) } }
                    }.orEmpty()
                } catch (e: JSONException) {
                    emptyList()
                }
                Pending(row.submissionId, row.text, row.createRequestId, images, row.displayText, row.attachmentNames?.split('\n').orEmpty())
            }

    suspend fun draft(sessionId: String?): String = dao.draft(connection, profile, sessionId ?: DraftEntity.NEW_CHAT).orEmpty()

    suspend fun saveDraft(sessionId: String?, text: String) {
        val key = sessionId ?: DraftEntity.NEW_CHAT
        if (text.isBlank()) dao.deleteDraft(connection, profile, key) else dao.putDraft(DraftEntity(connection, profile, key, text))
    }

    suspend fun saveSessions(rows: List<SessionRow>) {
        dao.replaceSessions(connection, profile, rows.map {
            CachedSessionEntity(connection, profile, it.sessionId, it.title, it.source, it.preview, it.messageCount, it.lastActiveAt)
        })
    }

    suspend fun cachedSessions(): List<SessionRow> = dao.sessions(connection, profile).map {
        SessionRow(it.sessionId, it.title, it.source, it.preview, it.messageCount, running = false, lastActiveAt = it.lastActiveAt)
    }

    suspend fun saveTranscript(sessionId: String, rows: List<TranscriptRow>, olderCursor: String?) {
        val json = JSONArray()
        for (row in rows) {
            json.put(
                JSONObject().put("role", row.role).put("text", row.text)
                    .put("row_id", row.rowId ?: JSONObject.NULL)
                    .put("submission_id", row.submissionId ?: JSONObject.NULL)
                    .put("tool_name", row.toolName ?: JSONObject.NULL)
                    .put("tool_context", row.toolContext ?: JSONObject.NULL)
                    .put("tool_call_id", row.toolCallId ?: JSONObject.NULL)
            )
        }
        dao.putTranscript(CachedTranscriptEntity(connection, profile, sessionId, json.toString(), olderCursor, System.currentTimeMillis()))
    }

    suspend fun cachedTranscript(sessionId: String): List<TranscriptRow>? {
        val cached = dao.transcript(connection, profile, sessionId) ?: return null
        return try {
            val json = JSONArray(cached.rowsJson)
            (0 until json.length()).map { i ->
                val o = json.getJSONObject(i)
                fun text(key: String) = if (o.isNull(key)) null else o.getString(key)
                TranscriptRow(
                    role = o.getString("role"),
                    text = o.getString("text"),
                    rowId = if (o.isNull("row_id")) null else o.getLong("row_id"),
                    submissionId = text("submission_id"),
                    toolName = text("tool_name"),
                    toolContext = text("tool_context"),
                    toolCallId = text("tool_call_id"),
                )
            }
        } catch (e: JSONException) {
            null
        }
    }

    companion object {
        suspend fun saveProfiles(dao: HermobDao, connectionId: ConnectionId, rows: List<ProfileRow>) {
            val json = JSONArray()
            for (row in rows) {
                json.put(
                    JSONObject().put("name", row.name).put("path", row.path ?: JSONObject.NULL).put("is_default", row.isDefault)
                        .put("display_name", row.displayName ?: JSONObject.NULL)
                        .put("description", row.description ?: JSONObject.NULL)
                        .put("model", row.model ?: JSONObject.NULL)
                )
            }
            dao.putProfiles(CachedProfilesEntity(connectionId.value, json.toString()))
        }

        suspend fun cachedProfiles(dao: HermobDao, connectionId: ConnectionId): List<ProfileRow> {
            val raw = dao.profiles(connectionId.value) ?: return emptyList()
            return try {
                val json = JSONArray(raw)
                (0 until json.length()).map { i ->
                    val o = json.getJSONObject(i)
                    fun text(key: String) = if (o.isNull(key)) null else o.getString(key)
                    ProfileRow(o.getString("name"), text("path"), o.optBoolean("is_default"), text("display_name"), text("description"), text("model"), null)
                }
            } catch (e: JSONException) {
                emptyList()
            }
        }

        /** Removing a gateway erases everything cached from it. */
        suspend fun wipe(dao: HermobDao, connectionId: ConnectionId) {
            dao.wipeProfiles(connectionId.value)
            dao.wipePending(connectionId.value)
            dao.wipeDrafts(connectionId.value)
            dao.wipeSessions(connectionId.value)
            dao.wipeTranscripts(connectionId.value)
        }
    }
}
