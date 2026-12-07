package app.hermob.core.network

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * SEC-02: a server whose certificate the device does not trust is refused, for REST and for the
 * socket, and nothing is sent to it. The client here is built like the app's: default trust only.
 */
class TlsRejectionTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun startWithSelfSignedCertificate(): BaseUrl {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.start()
        return assertIs<BaseUrl.Parsed.Ok>(BaseUrl.parse("https://localhost:${server.port}", allowCleartext = false)).baseUrl
    }

    @Test
    fun `status probe of an untrusted certificate is a tls failure`() = runBlocking<Unit> {
        val base = startWithSelfSignedCertificate()
        server.enqueue(MockResponse.Builder().code(200).body("""{"version":"x"}""").build())
        assertIs<HermesFailure.Tls>(assertIs<HermesResult.Failed>(HermesHttp(client, base).status()).failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a bearer is never sent to an untrusted certificate`() = runBlocking<Unit> {
        val base = startWithSelfSignedCertificate()
        val out = java.io.ByteArrayOutputStream()
        val result = HermesHttp(client, base).download("SECRET", app.hermob.core.model.ProfileId("default"), "s", "/tmp/a", 10, out)
        assertIs<HermesFailure.Tls>(assertIs<HermesResult.Failed>(result).failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `socket dial to an untrusted certificate is a tls failure`() = runBlocking<Unit> {
        val base = startWithSelfSignedCertificate()
        val socket = GatewaySocket(client, scope, ClientInfo("hermob-test", "0"))
        val opened = socket.open(base.webSocketUrl(), "ticket")
        assertIs<HermesFailure.Tls>(assertIs<HermesResult.Failed>(opened).failure)
        assertEquals(0, server.requestCount)
    }
}
