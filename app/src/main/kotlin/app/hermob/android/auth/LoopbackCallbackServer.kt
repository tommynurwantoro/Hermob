package app.hermob.android.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * The RFC 8252 loopback redirect target. The gateway only accepts `http://127.0.0.1:<port>`
 * as a native redirect (contract 3.1). Bound to loopback only, serves exactly one path, and
 * lives for one sign-in attempt.
 */
class LoopbackCallbackServer(private val donePage: String) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))

    val redirectUri: String = "http://127.0.0.1:${server.localPort}$PATH"

    /** Query parameters of the first request to the callback path, or null on timeout or close. */
    suspend fun awaitCallback(timeoutMs: Long): Map<String, String>? = withContext(Dispatchers.IO) {
        // accept() ignores coroutine cancellation, so poll with a short socket timeout.
        server.soTimeout = 500
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        try {
            while (isActive && System.nanoTime() < deadline) {
                val socket = try {
                    server.accept()
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val params = socket.use(::serve)
                if (params != null) return@withContext params
            }
            null
        } catch (e: IOException) {
            null
        } finally {
            close()
        }
    }

    private fun serve(socket: Socket): Map<String, String>? {
        socket.soTimeout = 5_000
        val requestLine = try {
            socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine()
        } catch (e: IOException) {
            null
        } ?: return null
        val target = requestLine.split(' ').getOrNull(1).orEmpty()
        val isCallback = requestLine.startsWith("GET ") && (target == PATH || target.startsWith("$PATH?"))
        val body = (if (isCallback) donePage else "").toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 ${if (isCallback) "200 OK" else "404 Not Found"}\r\n" +
            "Content-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        try {
            socket.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); write(body); flush() }
        } catch (e: IOException) {
            // The browser went away. The parameters are still good.
        }
        if (!isCallback) return null
        return target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            val key = it.substringBefore('=')
            val value = it.substringAfter('=', "")
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }

    override fun close() {
        try {
            server.close()
        } catch (e: IOException) {
            // already closed
        }
    }

    private companion object {
        const val PATH = "/callback"
    }
}
