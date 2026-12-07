package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.model.ProfileId
import app.hermob.core.model.RefusalReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import javax.net.ssl.SSLException

/** `GET /api/status`. Public, no credential. Contract section 3. */
data class ServerStatus(
    val version: String?,
    val authRequired: Boolean,
    val providers: List<String>,
    val flows: List<String>,
    val gatewayRunning: Boolean,
) {
    val supportsNativeSignIn: Boolean get() = NATIVE_PKCE in flows

    companion object {
        const val NATIVE_PKCE = "native_pkce"
    }
}

/** Full remote-control credentials for the host. Keystore only, never logged. */
class Tokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSeconds: Long,
    val provider: String,
    val userId: String?,
) {
    override fun toString(): String = "Tokens(provider=$provider, expiresAt=$expiresAtEpochSeconds, redacted)"
}

/** The REST calls the app makes before a socket exists. Contract sections 3 and 4. */
class HermesHttp(private val client: OkHttpClient, private val baseUrl: BaseUrl) {

    suspend fun status(): HermesResult<ServerStatus> = execute(get("/api/status")) { code, body ->
        if (code != 200 || body == null) return@execute protocol("status HTTP $code")
        HermesResult.Ok(
            ServerStatus(
                version = body.str("version"),
                authRequired = body.flag("auth_required") ?: true,
                providers = body.strs("auth_providers"),
                flows = body.strs("auth_flows"),
                gatewayRunning = body.flag("gateway_running") ?: false,
            )
        )
    }

    /** Page to open in a Custom Tab. [redirectUri] must be `http://127.0.0.1:<port>/callback`. */
    fun authorizeUrl(pkce: Pkce, redirectUri: String, provider: String?): HttpUrl =
        baseUrl.resolve("/auth/native/authorize")
            .addQueryParameter("code_challenge", pkce.challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("state", pkce.state)
            .apply { if (provider != null) addQueryParameter("provider", provider) }
            .build()

    suspend fun exchangeCode(code: String, pkce: Pkce): HermesResult<Tokens> =
        execute(post("/auth/native/token", buildJsonObject { put("code", code); put("code_verifier", pkce.verifier) })) { status, body ->
            // The server answers every failure here with a generic 400.
            if (status == 200 && body != null) tokens(body) else HermesResult.Failed(HermesFailure.AuthRequired)
        }

    suspend fun refresh(refreshToken: String, provider: String): HermesResult<Tokens> =
        execute(post("/auth/native/refresh", buildJsonObject { put("refresh_token", refreshToken); put("provider", provider) })) { status, body ->
            when {
                status == 200 && body != null -> tokens(body)
                status == 401 || status == 400 -> HermesResult.Failed(HermesFailure.AuthRequired)
                else -> HermesResult.Failed(HermesFailure.ServerError(status, "refresh", retryable = status >= 500))
            }
        }

    /** A 30 second, single use ticket for one dial of `/api/ws`, bound to [profile]. */
    suspend fun mintGatewayTicket(accessToken: String, profile: ProfileId): HermesResult<String> {
        val url = baseUrl.resolve("/api/webapp/socket-ticket")
            .addQueryParameter("socket", "gateway")
            .addQueryParameter("profile", profile.value)
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $accessToken")
            .post(ByteArray(0).toRequestBody()).build()
        return execute(request) { status, body ->
            val ticket = body?.str("ticket")
            when {
                status == 200 && !ticket.isNullOrEmpty() -> HermesResult.Ok(ticket)
                status == 401 -> HermesResult.Failed(HermesFailure.AuthRequired)
                status == 404 || status == 400 ->
                    HermesResult.Failed(HermesFailure.Refused(RefusalReason.NOT_FOUND, "profile_unavailable"))
                else -> HermesResult.Failed(HermesFailure.ServerError(status, "ticket", retryable = status >= 500))
            }
        }
    }

    /**
     * `POST /api/chat/file-upload` (contract 9.1, V4). Streams [body] as multipart, nothing is
     * held in memory. Returns the server's `staged_upload` object, to be passed unchanged to
     * `file.attach`. [profile] must be the profile of the socket that will attach it.
     */
    suspend fun uploadFile(accessToken: String, profile: ProfileId, fileName: String, body: RequestBody): HermesResult<JsonObject> {
        val url = baseUrl.resolve("/api/chat/file-upload").addQueryParameter("profile", profile.value).build()
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", fileName, body).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $accessToken").post(multipart).build()
        return execute(request, cancellable = true) { status, json ->
            val staged = json?.get("staged_upload") as? JsonObject
            when {
                status == 200 && staged != null -> HermesResult.Ok(staged)
                else -> httpFailure(status, "file-upload")
            }
        }
    }

    /**
     * `POST /api/gateway/restart` (contract section 19). Hermes starts `hermes gateway restart --interrupt`
     * in the background and answers `{ok, pid, name}` at once. No `profile`: on a multi-profile host
     * the one gateway that serves every profile restarts. Running turns are cut off.
     */
    suspend fun restartGateway(accessToken: String): HermesResult<Unit> {
        val request = Request.Builder().url(baseUrl.resolve("/api/gateway/restart").build())
            .header("Authorization", "Bearer $accessToken").post(ByteArray(0).toRequestBody()).build()
        return execute(request) { status, json ->
            if (status == 200 && json?.flag("ok") == true) HermesResult.Ok(Unit) else httpFailure(status, "gateway-restart")
        }
    }

    data class Transcript(val text: String, val provider: String?)

    /** `POST /api/audio/transcribe` (contract 9.3, V9). [dataUrl] is `data:<mime>;base64,...`. */
    suspend fun transcribe(accessToken: String, dataUrl: String, mime: String): HermesResult<Transcript> {
        val request = Request.Builder().url(baseUrl.resolve("/api/audio/transcribe").build())
            .header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("data_url", dataUrl); put("mime_type", mime) }.toString().toRequestBody(JSON)).build()
        // Local speech to text on the host can take a while.
        return execute(request, cancellable = true, readTimeoutSeconds = 180) { status, json ->
            val text = json?.str("transcript")
            when {
                status == 200 && text != null -> HermesResult.Ok(Transcript(text, json.str("provider")))
                else -> httpFailure(status, "transcribe")
            }
        }
    }

    data class Downloaded(val bytes: Long, val contentType: String?)

    /**
     * `GET /api/fs/download` (contract 9.2, V8). [path] must be a `MEDIA:` reference from a
     * transcript of this same profile and session: the server serves almost any readable path,
     * so the caller is the only guard. Stops with a refusal once [maxBytes] is exceeded.
     */
    suspend fun download(
        accessToken: String,
        profile: ProfileId,
        sessionId: String,
        path: String,
        maxBytes: Long,
        sink: OutputStream,
        onProgress: (received: Long, total: Long?) -> Unit = { _, _ -> },
    ): HermesResult<Downloaded> {
        val url = baseUrl.resolve("/api/fs/download")
            .addQueryParameter("path", path)
            .addQueryParameter("profile", profile.value)
            .addQueryParameter("session_id", sessionId)
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $accessToken").get().build()
        return withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            val watcher = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { response ->
                    if (response.code != 200) return@use httpFailure(response.code, "download")
                    val total = response.body.contentLength().takeIf { it >= 0 }
                    if (total != null && total > maxBytes) return@use tooLarge()
                    val source = response.body.source()
                    val buffer = ByteArray(64 * 1024)
                    var received = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        received += n
                        if (received > maxBytes) return@use tooLarge()
                        sink.write(buffer, 0, n)
                        onProgress(received, total)
                    }
                    sink.flush()
                    HermesResult.Ok(Downloaded(received, response.header("Content-Type")))
                }
            } catch (e: SSLException) {
                HermesResult.Failed(HermesFailure.Tls(e.javaClass.simpleName))
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                HermesResult.Failed(HermesFailure.Offline)
            } finally {
                watcher?.dispose()
            }
        }
    }

    private fun tooLarge() = HermesResult.Failed(HermesFailure.Refused(RefusalReason.UNKNOWN, TOO_LARGE))

    /** REST failures that are not a JSON-RPC refusal. The raw reason is the HTTP status, e.g. `http_413`. */
    private fun httpFailure(status: Int, what: String): HermesResult.Failed = HermesResult.Failed(
        when (status) {
            401 -> HermesFailure.AuthRequired
            404 -> HermesFailure.Refused(RefusalReason.NOT_FOUND, "http_404")
            413 -> HermesFailure.Refused(RefusalReason.UNKNOWN, TOO_LARGE)
            in 400..499 -> HermesFailure.Refused(RefusalReason.UNKNOWN, "http_$status")
            in 500..599 -> HermesFailure.ServerError(status, what, retryable = true)
            else -> HermesFailure.Protocol("$what HTTP $status")
        }
    )

    private fun get(path: String) = Request.Builder().url(baseUrl.resolve(path).build()).get().build()

    private fun post(path: String, body: JsonObject) = Request.Builder().url(baseUrl.resolve(path).build())
        .post(body.toString().toRequestBody(JSON)).build()

    private fun tokens(body: JsonObject): HermesResult<Tokens> {
        val access = body.str("access_token")
        val refresh = body.str("refresh_token")
        val expires = (body["expires_at"] as? JsonPrimitive)?.doubleOrNull
        val provider = body.str("provider")
        if (access.isNullOrEmpty() || refresh.isNullOrEmpty() || expires == null || provider == null) {
            return protocol("token response is missing fields")
        }
        return HermesResult.Ok(Tokens(access, refresh, expires.toLong(), provider, body.str("user_id")))
    }

    private suspend fun <T> execute(
        request: Request,
        cancellable: Boolean = false,
        readTimeoutSeconds: Long? = null,
        read: (Int, JsonObject?) -> HermesResult<T>,
    ): HermesResult<T> =
        withContext(Dispatchers.IO) {
            val call = (if (readTimeoutSeconds == null) client else client.newBuilder().readTimeout(readTimeoutSeconds, TimeUnit.SECONDS).build())
                .newCall(request)
            // A cancelled coroutine aborts the transfer instead of letting it finish unseen.
            val watcher = if (cancellable) coroutineContext[Job]?.invokeOnCompletion { call.cancel() } else null
            try {
                call.execute().use { response ->
                    val source = response.body.source()
                    source.request(MAX_BODY + 1)
                    val text = if (source.buffer.size > MAX_BODY) null else source.buffer.readUtf8()
                    val json = text?.let {
                        try { parser.parseToJsonElement(it) as? JsonObject } catch (e: SerializationException) { null }
                    }
                    read(response.code, json)
                }
            } catch (e: SSLException) {
                HermesResult.Failed(HermesFailure.Tls(e.javaClass.simpleName))
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                HermesResult.Failed(HermesFailure.Offline)
            } finally {
                watcher?.dispose()
            }
        }

    private fun protocol(detail: String) = HermesResult.Failed(HermesFailure.Protocol(detail))

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    private fun JsonObject.strs(key: String) =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()

    companion object {
        private val JSON = "application/json".toMediaType()
        private val parser = Json { ignoreUnknownKeys = true }
        private const val MAX_BODY = 1L shl 20

        /** `rawReason` of a refusal caused by a size limit, on either side. */
        const val TOO_LARGE = "too_large"
    }
}
