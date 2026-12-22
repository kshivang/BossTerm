package ai.rever.bossterm.compose.daemon

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import io.ktor.server.cio.CIO as ServerCIO
import io.ktor.server.websocket.webSocket as serverWebSocket

/**
 * Test clients for the daemon's challenge-response ([DaemonProof]). They CLAIM a secret: they answer
 * the daemon's challenge with it and do not check the daemon's own proof, so a test can present a
 * wrong secret and observe the daemon's refusal. The production clients are covered through
 * [DaemonClient], [DaemonSessionBridge] and [DaemonGuiBridge].
 */

/** Attach to [url] claiming [secret]; [block] runs after the exchange, with only attach frames left to read. */
internal suspend fun HttpClient.attach(
    url: String,
    secret: String,
    block: suspend DefaultClientWebSocketSession.() -> Unit,
) = webSocket(url) {
    // A daemon that refuses the connection earlier (Host, version) closes before its nonce.
    val daemonNonce = (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText() ?: return@webSocket
    val clientNonce = DaemonProof.nonce()
    send(Frame.Text(clientNonce))
    incoming.receiveCatching().getOrNull() ?: return@webSocket // the daemon's proof
    send(Frame.Text(DaemonProof.clientProof(secret, daemonNonce, clientNonce)))
    block()
}

/** One control request claiming [secret]; the response line, or null when the daemon closed without one. */
internal fun controlRequest(port: Int, secret: String, request: String): String? =
    runCatching {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val clientNonce = DaemonProof.nonce()
            socket.send("$clientNonce\n")
            val daemonNonce = reader.readLine()?.substringBefore(' ') ?: return@use null // then the daemon's proof
            socket.send(DaemonProof.clientProof(secret, daemonNonce, clientNonce) + " $request\n")
            reader.readLine()?.trim()
        }
    }.getOrNull()

/** Send [payload] as-is, as the first thing on the connection; the daemon's answer line, or null when none. */
internal fun rawControl(port: Int, payload: String): String? =
    runCatching {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 1500
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            socket.send(payload)
            reader.readLine()?.trim()
        }
    }.getOrNull()

internal fun Socket.send(text: String) = getOutputStream().apply { write(text.toByteArray(StandardCharsets.UTF_8)); flush() }

/**
 * A loopback TCP relay to [targetPort] that keeps every byte of both directions: what anyone able to
 * read the connection would see.
 */
internal class RecordingRelay(private val targetPort: Int) : AutoCloseable {
    private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val captured = ByteArrayOutputStream()
    val port: Int get() = server.localPort

    init {
        thread(name = "test-recording-relay", isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                val target = runCatching { Socket(InetAddress.getLoopbackAddress(), targetPort) }.getOrNull()
                if (target == null) { client.close(); continue }
                sockets += client
                sockets += target
                pump(client.getInputStream(), target.getOutputStream(), target)
                pump(target.getInputStream(), client.getOutputStream(), client)
            }
        }
    }

    private fun pump(from: InputStream, to: OutputStream, peer: Socket) =
        thread(name = "test-recording-relay-pump", isDaemon = true) {
            val buffer = ByteArray(8192)
            runCatching {
                while (true) {
                    val read = from.read(buffer)
                    if (read < 0) break
                    synchronized(captured) { captured.write(buffer, 0, read) }
                    to.write(buffer, 0, read)
                    to.flush()
                }
            }
            runCatching { peer.close() }
        }

    /** Everything relayed so far, both directions, as ISO-8859-1 so every byte survives the search. */
    fun traffic(): String = synchronized(captured) { captured.toString(StandardCharsets.ISO_8859_1) }

    override fun close() {
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
    }
}

/**
 * What another local process on a dead daemon's attach port can do: accept, play the daemon's part
 * with a made-up proof, and push [forged] as if the client had been accepted. Records every text
 * frame and header the client sends.
 */
internal class ImpostorAttachListener(port: Int, forged: DaemonAttachProtocol.Server) : AutoCloseable {
    val received = CopyOnWriteArrayList<String>()
    val headers = CopyOnWriteArrayList<String>()
    val connections = AtomicInteger()
    private val server = embeddedServer(ServerCIO, host = "127.0.0.1", port = port) {
        install(WebSockets)
        routing {
            serverWebSocket("/attach") {
                connections.incrementAndGet()
                call.request.headers.forEach { name, values -> headers += "$name: $values" }
                send(Frame.Text(DaemonProof.nonce()))
                (incoming.receiveCatching().getOrNull() as? Frame.Text)?.let { received += it.readText() }
                send(Frame.Text("0".repeat(64)))
                send(Frame.Text(DaemonAttachProtocol.encodeServer(forged)))
                for (frame in incoming) if (frame is Frame.Text) received += frame.readText()
            }
        }
    }

    fun start() = apply { server.start(wait = false) }

    override fun close() = server.stop(0, 500)
}
