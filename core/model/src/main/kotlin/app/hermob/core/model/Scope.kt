package app.hermob.core.model

/** Local id of one saved gateway connection (base URL + credentials). */
@JvmInline
value class ConnectionId(val value: String)

/** Hermes profile name as `profiles.list` returns it (`default`, `gamu`, ...). */
@JvmInline
value class ProfileId(val value: String)

/** Opaque gateway session id. Unique only inside one profile of one gateway. Never parsed. */
@JvmInline
value class SessionId(val value: String)

/**
 * Where a socket, a session list or an upload belongs. Captured when the work is created
 * and carried with it. Code must never look up "the current profile" later.
 */
data class ProfileScope(
    val connectionId: ConnectionId,
    val profileId: ProfileId,
)

/** Full key of a session and of everything that hangs off it. */
data class SessionScope(
    val connectionId: ConnectionId,
    val profileId: ProfileId,
    val sessionId: SessionId,
) {
    val profile: ProfileScope get() = ProfileScope(connectionId, profileId)
}
