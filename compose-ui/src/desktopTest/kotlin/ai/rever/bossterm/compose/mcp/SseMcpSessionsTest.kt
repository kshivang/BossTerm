package ai.rever.bossterm.compose.mcp

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.ktor.server.sse.sse
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/**
 * Lifecycle test for the SSE MCP endpoint ([SseMcpSessions] via [mountSseMcp]) over a REAL
 * CIO server and REAL sockets. The leak this guards against only exists on a real socket: a
 * client that disconnects without anything being written to it. The in-memory test engine
 * cannot produce that, so these tests bind 127.0.0.1 on an ephemeral port.
 */
class SseMcpSessionsTest {

    private val factoryCalls = AtomicInteger()
    private val server = Server(
        serverInfo = Implementation(name = "test-server", version = "0.0.1"),
        options = ServerOptions(
            capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true))
        )
    )
    private val sessions = SseMcpSessions(heartbeatPeriod = 100.milliseconds) {
        factoryCalls.incrementAndGet()
        server
    }
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private val openSockets = mutableListOf<Socket>()

    @AfterTest
    fun tearDown() {
        openSockets.forEach { runCatching { it.close() } }
        engine?.stop(0, 500)
    }

    private fun startServer(): Int {
        val srv = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(SSE)
            routing { mountSseMcp(sessions) }
        }
        srv.start(wait = false)
        engine = srv
        return runBlocking { srv.engine.resolvedConnectors().first().port }
    }

    /** Open the SSE stream on a raw socket and return it with the session id from `endpoint`. */
    private fun openStream(port: Int): Pair<Socket, String> {
        val socket = Socket("127.0.0.1", port).also { openSockets += it }
        socket.soTimeout = 5_000
        socket.getOutputStream().apply {
            write(
                ("GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAccept: text/event-stream\r\n\r\n")
                    .toByteArray()
            )
            flush()
        }
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        while (true) {
            val line = reader.readLine() ?: fail("stream ended before the endpoint event")
            val marker = "${SseMcpSessions.SESSION_ID_PARAM}="
            val at = line.indexOf(marker)
            if (at >= 0) return socket to line.substring(at + marker.length).trim()
        }
    }

    private fun post(port: Int, query: String, body: String): Int {
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/$query"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
        fail("timed out waiting for: $what")
    }

    @Test
    fun `a connected client gets a session in both registries`() {
        val port = startServer()

        openStream(port)

        awaitTrue("session registered") { sessions.sessionCount == 1 && server.sessions.size == 1 }
        assertEquals(1, factoryCalls.get())
    }

    @Test
    fun `a client that disconnects quietly is released everywhere`() {
        val port = startServer()
        val (socket, _) = openStream(port)
        awaitTrue("session registered") { sessions.sessionCount == 1 && server.sessions.size == 1 }

        // The leak's exact trigger: the client goes away and nothing else is ever sent to it.
        socket.close()

        awaitTrue("session released") { sessions.sessionCount == 0 && server.sessions.isEmpty() }
    }

    @Test
    fun `repeated connect and disconnect does not accumulate sessions`() {
        val port = startServer()

        repeat(5) { openStream(port).first.close() }

        awaitTrue("all sessions released") { sessions.sessionCount == 0 && server.sessions.isEmpty() }
        assertEquals(5, factoryCalls.get())
    }

    @Test
    fun `a live client survives many heartbeat periods`() {
        val port = startServer()
        openStream(port)
        awaitTrue("session registered") { sessions.sessionCount == 1 }

        Thread.sleep(600)

        assertEquals(1, sessions.sessionCount)
        assertEquals(1, server.sessions.size)
    }

    @Test
    fun `post to a live session is accepted`() {
        val port = startServer()
        val (_, id) = openStream(port)

        val status = post(port, "?${SseMcpSessions.SESSION_ID_PARAM}=$id", INITIALIZE)

        assertEquals(202, status)
    }

    @Test
    fun `post to an unknown session is a 404 and without one a 400`() {
        val port = startServer()

        assertEquals(404, post(port, "?${SseMcpSessions.SESSION_ID_PARAM}=nope", INITIALIZE))
        assertEquals(400, post(port, "", INITIALIZE))
    }

    @Test
    fun `post to a session whose client left is a 404`() {
        val port = startServer()
        val (socket, id) = openStream(port)
        socket.close()
        awaitTrue("session released") { sessions.sessionCount == 0 }

        assertEquals(404, post(port, "?${SseMcpSessions.SESSION_ID_PARAM}=$id", INITIALIZE))
    }

    @Test
    fun `a stream request from a hostile origin is refused and mints no session`() {
        val port = startServer()
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/"))
            .header("Accept", "text/event-stream")
            .header("Origin", "http://attacker.example")
            .GET()
            .build()

        val status = HttpClient.newHttpClient()
            .send(request, HttpResponse.BodyHandlers.discarding()).statusCode()

        assertEquals(403, status)
        assertEquals(0, sessions.sessionCount)
        assertEquals(0, factoryCalls.get())
    }

    @Test
    fun `closeAll empties both registries`() {
        val port = startServer()
        openStream(port)
        openStream(port)
        awaitTrue("sessions registered") { sessions.sessionCount == 2 }

        runBlocking { sessions.closeAll() }

        assertEquals(0, sessions.sessionCount)
        awaitTrue("server registry emptied") { server.sessions.isEmpty() }
        assertTrue(factoryCalls.get() >= 2)
    }

    @Test
    fun `closeAll ends the connection without waiting for a heartbeat`() {
        // A heartbeat far beyond the test's horizon: only closeAll itself can end the stream.
        val slow = SseMcpSessions(heartbeatPeriod = 1.hours) { server }
        val handlerDone = CountDownLatch(1)
        val srv = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(SSE)
            // mountSseMcp's stream route, with the handler wrapped so the test can see it end.
            routing {
                sse {
                    try {
                        slow.serve(this)
                    } finally {
                        handlerDone.countDown()
                    }
                }
            }
        }
        srv.start(wait = false)
        engine = srv
        val port = runBlocking { srv.engine.resolvedConnectors().first().port }
        val socket = Socket("127.0.0.1", port).also { openSockets += it }
        socket.soTimeout = 5_000
        socket.getOutputStream().apply {
            write("GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAccept: text/event-stream\r\n\r\n".toByteArray())
            flush()
        }
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        while (reader.readLine()?.contains(SseMcpSessions.SESSION_ID_PARAM) == false) Unit
        awaitTrue("session registered") { slow.sessionCount == 1 }

        runBlocking { slow.closeAll() }

        // The response must actually finish: the stream reaches EOF instead of hanging open.
        while (true) {
            val line = try {
                reader.readLine()
            } catch (_: java.net.SocketTimeoutException) {
                fail("stream still open after closeAll")
            } ?: break
            if (line == "0") break // last chunk of the chunked response
        }
        assertEquals(0, slow.sessionCount)
        awaitTrue("server registry emptied") { server.sessions.isEmpty() }
        // And the handler coroutine itself is gone, not parked on its closed transport.
        assertTrue(handlerDone.await(5, TimeUnit.SECONDS), "SSE handler still running after closeAll")
    }

    private companion object {
        const val INITIALIZE = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":""" +
            """{"protocolVersion":"2025-03-26","capabilities":{},""" +
            """"clientInfo":{"name":"test","version":"0"}}}"""
    }
}
