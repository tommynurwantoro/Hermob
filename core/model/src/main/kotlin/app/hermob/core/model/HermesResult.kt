package app.hermob.core.model

sealed interface HermesResult<out T> {
    data class Ok<T>(val value: T) : HermesResult<T>
    data class Failed(val failure: HermesFailure) : HermesResult<Nothing>
}

sealed interface HermesFailure {
    /** The server does not offer this, or the app deliberately does not implement it. */
    data class Unsupported(val what: String) : HermesFailure

    /** Sign-in is needed again. Reconnect loops must stop on this. */
    data object AuthRequired : HermesFailure

    /** No route to the gateway right now. */
    data object Offline : HermesFailure

    /** The TLS handshake or certificate check failed. Never retried with weaker checks. */
    data class Tls(val detail: String) : HermesFailure

    /** The request left the device and no answer came back. It may or may not have been applied. */
    data object UnknownOutcome : HermesFailure

    /** The gateway understood the request and said no (JSON-RPC error 4001). */
    data class Refused(
        val reason: RefusalReason,
        val rawReason: String,
        val field: String? = null,
        val revision: Long? = null,
        val executionGeneration: Long? = null,
    ) : HermesFailure

    /** The gateway failed internally (-32603) or storage was unavailable (5001). Not applied as far as known. */
    data class ServerError(val code: Int, val message: String, val retryable: Boolean) : HermesFailure

    /** A frame that does not match the integration contract. */
    data class Protocol(val detail: String) : HermesFailure
}

/** Refusal reasons from `docs/integration-contract.md` section 5. Anything else maps to [UNKNOWN]. */
enum class RefusalReason(val wire: String) {
    ADMISSION_CONFLICT("admission_conflict"),
    ADMISSION_STARTED("admission_started"),
    INVALID_PARAMS("invalid_params"),
    NOT_FOUND("not_found"),
    OWNERSHIP_CONFLICT("ownership_conflict"),
    PERMISSION_DENIED("permission_denied"),
    QUEUE_FULL("queue_full"),
    REVISION_CONFLICT("revision_conflict"),
    RUNTIME_DRAINING("runtime_draining"),
    SESSION_BUSY("session_busy"),
    SESSION_IDLE("session_idle"),
    STALE_EPOCH("stale_epoch"),
    STALE_GENERATION("stale_generation"),
    STORAGE_UNAVAILABLE("storage_unavailable"),
    UNKNOWN_EXECUTION("unknown_execution"),
    PROFILE_MISMATCH("profile_mismatch"),
    UNSUPPORTED_CONTROL("unsupported_control"),
    UNKNOWN("");

    companion object {
        fun fromWire(value: String?): RefusalReason =
            entries.firstOrNull { it.wire.isNotEmpty() && it.wire == value } ?: UNKNOWN
    }
}
