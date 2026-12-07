package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.model.ProfileId
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Response bodies below copy the shapes observed on the real gateway (contract sections 3, 4, 13).
 * Token values are placeholders.
 */
class HermesHttpTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private lateinit var http: HermesHttp

    @Before
    fun setUp() {
        server.start()
        val base = assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse(server.url("/").toString(), allowCleartext = true)).baseUrl
        http = HermesHttp(client, base)
    }

    @After
    fun tearDown() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test
    fun `status reports the native sign-in flow`() = runBlocking<Unit> {
        server.enqueue(json(200, """{"version":"0.23.4","gateway_running":true,"auth_required":true,
            "auth_providers":["basic"],"auth_flows":["cookie","native_pkce"],"components":{}}"""))
        val status = assertIs<HermesResult.Ok<ServerStatus>>(http.status()).value
        assertEquals("0.23.4", status.version)
        assertTrue(status.authRequired && status.supportsNativeSignIn && status.gatewayRunning)
        assertEquals(listOf("basic"), status.providers)
        assertEquals("/api/status", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `status that is not the expected json is a protocol failure, not a crash`() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).body("<html>router login</html>").build())
        assertIs<HermesFailure.Protocol>(assertIs<HermesResult.Failed>(http.status()).failure)
    }

    @Test
    fun `authorize url carries S256 challenge, state and loopback redirect`() {
        val pkce = Pkce.create()
        val url = http.authorizeUrl(pkce, "http://127.0.0.1:41000/callback", "basic")
        assertEquals("/auth/native/authorize", url.encodedPath)
        assertEquals(Pkce.challengeOf(pkce.verifier), url.queryParameter("code_challenge"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(pkce.state, url.queryParameter("state"))
        assertEquals("http://127.0.0.1:41000/callback", url.queryParameter("redirect_uri"))
        assertTrue(pkce.verifier !in url.toString())
    }

    @Test
    fun `pkce challenge matches the RFC 7636 appendix B vector`() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun `code exchange sends the verifier and returns tokens that do not print`() = runBlocking<Unit> {
        server.enqueue(json(200, """{"access_token":"AT-secret","refresh_token":"RT-secret","token_type":"Bearer",
            "expires_at":1795740000.5,"provider":"basic","user_id":"owner"}"""))
        val pkce = Pkce.create()
        val tokens = assertIs<HermesResult.Ok<Tokens>>(http.exchangeCode("the-code", pkce)).value
        assertEquals("AT-secret", tokens.accessToken)
        assertEquals(1795740000L, tokens.expiresAtEpochSeconds)
        assertTrue("secret" !in tokens.toString() && "secret" !in pkce.toString())
        val sent = server.takeRequest()
        assertEquals("/auth/native/token", sent.url.encodedPath)
        val body = sent.body!!.utf8()
        assertTrue("\"code\":\"the-code\"" in body && pkce.verifier in body)
    }

    @Test
    fun `failed exchange means sign in again`() = runBlocking<Unit> {
        server.enqueue(json(400, """{"detail":"invalid"}"""))
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(http.exchangeCode("used", Pkce.create())).failure)
    }

    @Test
    fun `refresh maps expiry and outage differently`() = runBlocking<Unit> {
        server.enqueue(json(401, """{"error":"session_expired","detail":"Refresh token expired or invalid; start a new sign-in."}"""))
        server.enqueue(json(503, """{"detail":"provider down"}"""))
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(http.refresh("rt", "basic")).failure)
        val outage = assertIs<HermesFailure.ServerError>(assertIs<HermesResult.Failed>(http.refresh("rt", "basic")).failure)
        assertTrue(outage.retryable)
    }

    @Test
    fun `ticket mint is a bearer POST bound to the profile`() = runBlocking<Unit> {
        server.enqueue(json(200, """{"ticket":"T123","ttl_seconds":30}"""))
        assertEquals("T123", assertIs<HermesResult.Ok<String>>(http.mintGatewayTicket("AT", ProfileId("gamu"))).value)
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/api/webapp/socket-ticket", sent.url.encodedPath)
        assertEquals("gateway", sent.url.queryParameter("socket"))
        assertEquals("gamu", sent.url.queryParameter("profile"))
        assertEquals("Bearer AT", sent.headers["Authorization"])
    }

    @Test
    fun `gateway restart is a bearer POST without a profile, and only ok true counts`() = runBlocking<Unit> {
        server.enqueue(json(200, """{"ok":true,"pid":4242,"name":"gateway-restart"}"""))
        server.enqueue(json(200, """{"ok":false}"""))
        server.enqueue(json(401, """{"error":"unauthenticated"}"""))
        server.enqueue(json(500, """{"detail":"Failed to restart gateway"}"""))
        assertIs<HermesResult.Ok<Unit>>(http.restartGateway("AT"))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/api/gateway/restart", sent.url.encodedPath)
        assertEquals(null, sent.url.query)
        assertEquals("Bearer AT", sent.headers["Authorization"])
        assertIs<HermesFailure.Protocol>(assertIs<HermesResult.Failed>(http.restartGateway("AT")).failure)
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(http.restartGateway("AT")).failure)
        assertIs<HermesFailure.ServerError>(assertIs<HermesResult.Failed>(http.restartGateway("AT")).failure)
    }

    @Test
    fun `ticket for a missing profile and an expired bearer are distinct`() = runBlocking<Unit> {
        server.enqueue(json(404, """{"detail":"Profile 'x' does not exist."}"""))
        server.enqueue(json(401, """{"error":"unauthenticated","detail":"Unauthorized","reason":"no_cookie","login_url":"/login"}"""))
        assertIs<HermesFailure.Refused>(assertIs<HermesResult.Failed>(http.mintGatewayTicket("AT", ProfileId("x"))).failure)
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(http.mintGatewayTicket("AT", ProfileId("x"))).failure)
    }

    @Test
    fun `upload sends multipart with bearer and profile and returns the staged object unchanged`() = runBlocking<Unit> {
        // Shape from V4: {ok, path, size, staged_upload:{...}}. Values are placeholders.
        server.enqueue(json(200, """{"ok":true,"path":"/x/web-ab-note.txt","size":5,"staged_upload":{"token":"t","name":"note.txt"}}"""))
        val body = "hello".toByteArray().toRequestBody("text/plain".toMediaType())
        val staged = assertIs<HermesResult.Ok<kotlinx.serialization.json.JsonObject>>(
            http.uploadFile("AT", ProfileId("gamu"), "note.txt", body)
        ).value
        assertEquals("""{"token":"t","name":"note.txt"}""", staged.toString())
        val request = server.takeRequest()
        assertEquals("/api/chat/file-upload", request.url.encodedPath)
        assertEquals("gamu", request.url.queryParameter("profile"))
        assertEquals("Bearer AT", request.headers["Authorization"])
        assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/form-data"))
        assertTrue(request.body!!.utf8().contains("filename=\"note.txt\""))
    }

    @Test
    fun `upload refused for size is a refusal, expired bearer asks for sign-in`() = runBlocking<Unit> {
        val body = "x".toByteArray().toRequestBody("text/plain".toMediaType())
        server.enqueue(json(413, """{"detail":"too large"}"""))
        val refused = assertIs<HermesFailure.Refused>(assertIs<HermesResult.Failed>(http.uploadFile("AT", ProfileId("default"), "a", body)).failure)
        assertEquals(HermesHttp.TOO_LARGE, refused.rawReason)
        server.enqueue(json(401, """{"detail":"Unauthorized"}"""))
        assertEquals(HermesFailure.AuthRequired, assertIs<HermesResult.Failed>(http.uploadFile("AT", ProfileId("default"), "a", body)).failure)
    }

    @Test
    fun `download writes the exact bytes and names profile and session`() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/plain").body("hermob-media-ok").build())
        val out = java.io.ByteArrayOutputStream()
        val done = assertIs<HermesResult.Ok<HermesHttp.Downloaded>>(
            http.download("AT", ProfileId("default"), "local-1", "/tmp/hermob-media-test.txt", 1024, out)
        ).value
        assertEquals("hermob-media-ok", out.toString("UTF-8"))
        assertEquals(15L, done.bytes)
        val request = server.takeRequest()
        assertEquals("/api/fs/download", request.url.encodedPath)
        assertEquals("/tmp/hermob-media-test.txt", request.url.queryParameter("path"))
        assertEquals("default", request.url.queryParameter("profile"))
        assertEquals("local-1", request.url.queryParameter("session_id"))
        assertEquals("Bearer AT", request.headers["Authorization"])
    }

    @Test
    fun `download stops at the size limit and reports a session of another profile as not found`() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).body("0123456789").build())
        val out = java.io.ByteArrayOutputStream()
        val big = assertIs<HermesFailure.Refused>(
            assertIs<HermesResult.Failed>(http.download("AT", ProfileId("default"), "s", "/tmp/a", 4, out)).failure
        )
        assertEquals(HermesHttp.TOO_LARGE, big.rawReason)
        // V8: the same request with another profile answered 404 "Session not found".
        server.enqueue(json(404, """{"detail":"Session not found"}"""))
        val missing = assertIs<HermesFailure.Refused>(
            assertIs<HermesResult.Failed>(http.download("AT", ProfileId("gamu"), "s", "/tmp/a", 4, out)).failure
        )
        assertEquals(app.hermob.core.model.RefusalReason.NOT_FOUND, missing.reason)
    }

    @Test
    fun `download does not follow a redirect to another origin`() = runBlocking<Unit> {
        val noRedirects = HermesHttp(
            client.newBuilder().followRedirects(false).followSslRedirects(false).build(),
            assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse(server.url("/").toString(), allowCleartext = true)).baseUrl,
        )
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://evil.invalid/steal").build())
        val out = java.io.ByteArrayOutputStream()
        assertIs<HermesResult.Failed>(noRedirects.download("AT", ProfileId("default"), "s", "/tmp/a", 10, out))
        assertEquals(0, out.size())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `transcribe returns the text and the provider`() = runBlocking<Unit> {
        // Shape from V9: {ok, transcript, provider}.
        server.enqueue(json(200, """{"ok":true,"transcript":"Hermob verification","provider":"local_command"}"""))
        val t = assertIs<HermesResult.Ok<HermesHttp.Transcript>>(http.transcribe("AT", "data:audio/mp4;base64,AAAA", "audio/mp4")).value
        assertEquals("Hermob verification", t.text)
        assertEquals("local_command", t.provider)
        val request = server.takeRequest()
        assertEquals("/api/audio/transcribe", request.url.encodedPath)
        assertTrue(request.body!!.utf8().contains("\"mime_type\":\"audio/mp4\""))
    }

    @Test
    fun `unreachable server is offline`() = runBlocking<Unit> {
        server.close()
        assertEquals(HermesFailure.Offline, assertIs<HermesResult.Failed>(http.status()).failure)
    }

    @Test
    fun `base url rules`() {
        assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse("host.tailnet.ts.net", allowCleartext = false))
        assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse(" https://host.tailnet.ts.net/ ", allowCleartext = false))
        assertEquals(BaseUrl.Parsed.CleartextRefused, BaseUrl.parse("http://192.168.1.9:9120", allowCleartext = false))
        assertEquals(BaseUrl.Parsed.NotAnOrigin, BaseUrl.parse("https://user:pw@host", allowCleartext = false))
        assertEquals(BaseUrl.Parsed.NotAnOrigin, BaseUrl.parse("https://host/path?x=1", allowCleartext = false))
        assertEquals(BaseUrl.Parsed.Invalid, BaseUrl.parse("https://", allowCleartext = false))
        val ok = assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse("https://host.ts.net", allowCleartext = false)).baseUrl
        assertEquals("wss://host.ts.net/api/ws", ok.webSocketUrl())
    }
}
