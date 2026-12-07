package app.hermob.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A validated gateway origin, e.g. `https://host.tailnet.ts.net`. */
class BaseUrl private constructor(val url: HttpUrl) {
    val isSecure: Boolean get() = url.isHttps

    fun resolve(path: String): HttpUrl.Builder = checkNotNull(url.newBuilder(path)) { "bad path $path" }

    /** `wss://host/api/ws` (or `ws://` for a cleartext debug origin). */
    fun webSocketUrl(): String = resolve("/api/ws").build().toString().replaceFirst("http", "ws")

    override fun toString(): String = url.toString().trimEnd('/')
    override fun equals(other: Any?): Boolean = other is BaseUrl && other.url == url
    override fun hashCode(): Int = url.hashCode()

    sealed interface Parsed {
        data class Ok(val baseUrl: BaseUrl) : Parsed
        data object Invalid : Parsed
        /** `http://` where only HTTPS is allowed (always, in a release build). */
        data object CleartextRefused : Parsed
        /** Credentials, a path, a query or a fragment. The app stores an origin only. */
        data object NotAnOrigin : Parsed
    }

    companion object {
        fun parse(input: String, allowCleartext: Boolean): Parsed {
            val text = input.trim().let { if ("://" in it) it else "https://$it" }
            val url = text.toHttpUrlOrNull() ?: return Parsed.Invalid
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
                url.encodedPath != "/"
            ) return Parsed.NotAnOrigin
            if (!url.isHttps && !allowCleartext) return Parsed.CleartextRefused
            return Parsed.Ok(BaseUrl(url))
        }
    }
}
