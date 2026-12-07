package app.hermob.android.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert

// Every row carries (connectionId, profile, sessionId). Session ids are only unique inside one
// profile of one gateway, so no query may ever match on a session id alone.

/**
 * A prompt the user sent whose durable admission is not confirmed yet. Written before the first
 * network call and removed only on a receipt or a definite refusal. This row is what lets a
 * killed app finish the same submission instead of losing it or sending it twice.
 */
@Entity(tableName = "pending_submission")
data class PendingSubmissionEntity(
    @PrimaryKey val submissionId: String,
    val connectionId: String,
    val profile: String,
    /** Null while the chat itself does not exist on the gateway yet. */
    val sessionId: String?,
    /** `request_id` of the `session.create` for a new chat. Reusing it yields the same session. */
    val createRequestId: String?,
    /** The exact `text` of the `prompt.submit`. A retry must send the same payload or the gateway refuses it. */
    val text: String,
    val createdAt: Long,
    /** The exact `attachments` of the `prompt.submit` as a JSON array of `{path, mime}`, or null. */
    val attachmentsJson: String? = null,
    /** What the bubble shows when it differs from [text] (file references, slash commands). */
    val displayText: String? = null,
    /** File names shown on the bubble, one per line. */
    val attachmentNames: String? = null,
)

@Entity(tableName = "draft", primaryKeys = ["connectionId", "profile", "sessionKey"])
data class DraftEntity(
    val connectionId: String,
    val profile: String,
    /** The session id, or [NEW_CHAT] for the not yet created chat of this profile. */
    val sessionKey: String,
    val text: String,
) {
    companion object {
        const val NEW_CHAT = "\u0000new"
    }
}

@Entity(tableName = "cached_session", primaryKeys = ["connectionId", "profile", "sessionId"])
data class CachedSessionEntity(
    val connectionId: String,
    val profile: String,
    val sessionId: String,
    val title: String?,
    val source: String?,
    val preview: String?,
    val messageCount: Long,
    val lastActiveAt: Double?,
)

/** The newest transcript page of a chat as last seen, for reading while offline. */
@Entity(tableName = "cached_transcript", primaryKeys = ["connectionId", "profile", "sessionId"])
data class CachedTranscriptEntity(
    val connectionId: String,
    val profile: String,
    val sessionId: String,
    val rowsJson: String,
    val olderCursor: String?,
    val savedAt: Long,
)

/** The profile list of a gateway as last seen, so saved chats can be reached while offline. */
@Entity(tableName = "cached_profiles")
data class CachedProfilesEntity(@PrimaryKey val connectionId: String, val rowsJson: String)

@Dao
interface HermobDao {
    @Upsert suspend fun putProfiles(row: CachedProfilesEntity)

    @Query("SELECT rowsJson FROM cached_profiles WHERE connectionId = :connectionId")
    suspend fun profiles(connectionId: String): String?

    @Query("DELETE FROM cached_profiles WHERE connectionId = :connectionId") suspend fun wipeProfiles(connectionId: String)

    @Upsert suspend fun putPending(row: PendingSubmissionEntity)

    @Query("DELETE FROM pending_submission WHERE submissionId = :submissionId")
    suspend fun deletePending(submissionId: String)

    @Query("UPDATE pending_submission SET sessionId = :sessionId WHERE connectionId = :connectionId AND profile = :profile AND createRequestId = :createRequestId")
    suspend fun attachPendingToSession(connectionId: String, profile: String, createRequestId: String, sessionId: String)

    @Query("SELECT * FROM pending_submission WHERE connectionId = :connectionId AND profile = :profile AND sessionId = :sessionId ORDER BY createdAt")
    suspend fun pendingForSession(connectionId: String, profile: String, sessionId: String): List<PendingSubmissionEntity>

    @Query("SELECT * FROM pending_submission WHERE connectionId = :connectionId AND profile = :profile AND sessionId IS NULL ORDER BY createdAt")
    suspend fun pendingWithoutSession(connectionId: String, profile: String): List<PendingSubmissionEntity>

    @Upsert suspend fun putDraft(row: DraftEntity)

    @Query("DELETE FROM draft WHERE connectionId = :connectionId AND profile = :profile AND sessionKey = :sessionKey")
    suspend fun deleteDraft(connectionId: String, profile: String, sessionKey: String)

    @Query("SELECT text FROM draft WHERE connectionId = :connectionId AND profile = :profile AND sessionKey = :sessionKey")
    suspend fun draft(connectionId: String, profile: String, sessionKey: String): String?

    @Upsert suspend fun putSessions(rows: List<CachedSessionEntity>)

    @Query("DELETE FROM cached_session WHERE connectionId = :connectionId AND profile = :profile")
    suspend fun clearSessions(connectionId: String, profile: String)

    /** One commit for the whole list, so a reader never sees it half written. */
    @Transaction
    suspend fun replaceSessions(connectionId: String, profile: String, rows: List<CachedSessionEntity>) {
        clearSessions(connectionId, profile)
        putSessions(rows)
    }

    @Query("SELECT * FROM cached_session WHERE connectionId = :connectionId AND profile = :profile ORDER BY lastActiveAt DESC")
    suspend fun sessions(connectionId: String, profile: String): List<CachedSessionEntity>

    @Upsert suspend fun putTranscript(row: CachedTranscriptEntity)

    @Query("SELECT * FROM cached_transcript WHERE connectionId = :connectionId AND profile = :profile AND sessionId = :sessionId")
    suspend fun transcript(connectionId: String, profile: String, sessionId: String): CachedTranscriptEntity?

    @Query("DELETE FROM cached_transcript") suspend fun clearAllTranscripts()
    @Query("DELETE FROM cached_session") suspend fun clearAllSessions()

    @Query("DELETE FROM pending_submission WHERE connectionId = :connectionId") suspend fun wipePending(connectionId: String)
    @Query("DELETE FROM draft WHERE connectionId = :connectionId") suspend fun wipeDrafts(connectionId: String)
    @Query("DELETE FROM cached_session WHERE connectionId = :connectionId") suspend fun wipeSessions(connectionId: String)
    @Query("DELETE FROM cached_transcript WHERE connectionId = :connectionId") suspend fun wipeTranscripts(connectionId: String)
}

@Database(
    entities = [
        PendingSubmissionEntity::class, DraftEntity::class, CachedSessionEntity::class,
        CachedTranscriptEntity::class, CachedProfilesEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class HermobDatabase : RoomDatabase() {
    abstract fun dao(): HermobDao
}
