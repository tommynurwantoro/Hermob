package app.hermob.core.network

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** One RFC 7636 S256 attempt. Lives in memory for the length of a sign-in, never persisted. */
class Pkce private constructor(val verifier: String, val challenge: String, val state: String) {
    override fun toString(): String = "Pkce(redacted)"

    companion object {
        private val encoder = Base64.getUrlEncoder().withoutPadding()

        fun create(random: SecureRandom = SecureRandom()): Pkce {
            val verifier = token(random, 48)
            return Pkce(verifier, challengeOf(verifier), token(random, 16))
        }

        fun challengeOf(verifier: String): String =
            encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private fun token(random: SecureRandom, bytes: Int): String =
            encoder.encodeToString(ByteArray(bytes).also(random::nextBytes))
    }
}
