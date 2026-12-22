package ai.rever.bossterm.compose.daemon

import ai.rever.bossterm.compose.settings.TerminalSettings
import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Headless WS-client test of [DaemonAttachServer] (the GUI-independent half of the thin-client):
 * token auth, the initial SessionList + styled Snapshot, live Output, and Input round-trip — all
 * against a real PTY-backed [SessionHost]. The GUI bridge needs Compose's Main dispatcher and is
 * exercised at app runtime instead.
 */
class DaemonAttachServerTest {

    /** v3 transport: Output/Snapshot arrive as binary frames, everything else as JSON text. */
    private fun decodeAny(frame: Frame): DaemonAttachProtocol.Server? = when (frame) {
        is Frame.Text -> runCatching { DaemonAttachProtocol.decodeServer(frame.readText()) }.getOrNull()
        is Frame.Binary -> DaemonAttachProtocol.BinaryFrame.decode(frame.data)
        else -> null
    }

    @Test
    fun `attach streams snapshot + output and accepts input`() {
        if (ShellCustomizationUtils.isWindows()) return
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "s3cr3t-attach")
        val marker = "ATTACH_OK_3030"
        try {
            val port = server.start(desiredPort = 7720)
            assertTrue(port > 0, "attach server should bind")
            // A cat session so we can also test input echo.
            val id = host.openSession(command = "/bin/cat", arguments = emptyList())

            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                var markerCameAsBinary = false
                val sawSession = runBlocking {
                    var ok = false
                    runCatching {
                        withTimeout(10_000) {
                            client.attach("ws://127.0.0.1:$port/attach", "s3cr3t-attach") {
                                // wait until the session is alive, then send input to cat
                                var sentInput = false
                                for (frame in incoming) {
                                    val msg = decodeAny(frame) ?: continue
                                    if (msg is DaemonAttachProtocol.Server.SessionList && msg.sessions.any { it.id == id }) {
                                        ok = true
                                        if (!sentInput) {
                                            sentInput = true
                                            send(Frame.Text(DaemonAttachProtocol.encodeClient(
                                                DaemonAttachProtocol.Client.Input(id, "$marker\n")
                                            )))
                                        }
                                    }
                                    val text = when (msg) {
                                        is DaemonAttachProtocol.Server.Snapshot -> msg.data
                                        is DaemonAttachProtocol.Server.Output -> msg.data
                                        else -> ""
                                    }
                                    if (text.contains(marker)) { // echoed back → done
                                        markerCameAsBinary = frame is Frame.Binary
                                        return@attach
                                    }
                                }
                            }
                        }
                    }
                    ok
                }
                assertTrue(sawSession, "client should receive a SessionList naming the session (and the input echo)")
                assertTrue(markerCameAsBinary, "session bytes (Output/Snapshot) must ride binary frames in v3")
            } finally {
                client.close()
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach echoes a client resize back as Resized`() {
        if (ShellCustomizationUtils.isWindows()) return
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "rz")
        try {
            val port = server.start(desiredPort = 7760)
            assertTrue(port > 0)
            val id = host.openSession(command = "/bin/cat", arguments = emptyList())
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                val resized = runBlocking {
                    var ok = false
                    runCatching {
                        withTimeout(10_000) {
                            client.attach("ws://127.0.0.1:$port/attach", "rz") {
                                var sent = false
                                for (frame in incoming) {
                                    if (frame !is Frame.Text) continue
                                    val msg = DaemonAttachProtocol.decodeServer(frame.readText())
                                    if (!sent && msg is DaemonAttachProtocol.Server.SessionList && msg.sessions.any { it.id == id }) {
                                        sent = true
                                        send(Frame.Text(DaemonAttachProtocol.encodeClient(
                                            DaemonAttachProtocol.Client.Resize(id, 100, 40)
                                        )))
                                    }
                                    if (msg is DaemonAttachProtocol.Server.Resized && msg.id == id && msg.cols == 100 && msg.rows == 40) {
                                        ok = true; return@attach
                                    }
                                }
                            }
                        }
                    }
                    ok
                }
                assertTrue(resized, "a client Resize should drive the session and echo back as Resized(100,40)")
            } finally {
                client.close()
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach rejects an incompatible protocol version`() {
        if (ShellCustomizationUtils.isWindows()) return
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "ver")
        try {
            val port = server.start(desiredPort = 7770)
            assertTrue(port > 0)
            val client = HttpClient(CIO) { install(WebSockets) }
            val gotData = try {
                runBlocking {
                    var received = false
                    runCatching {
                        withTimeout(2500) {
                            // Correct token, but a present-but-mismatched ?v= must be refused (wire-skew).
                            client.attach("ws://127.0.0.1:$port/attach?v=999999", "ver") {
                                for (frame in incoming) { received = true; break }
                            }
                        }
                    }
                    received
                }
            } finally {
                client.close()
            }
            assertTrue(!gotData, "an incompatible protocol version must not receive any session frames")
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach survives malformed and unknown client frames`() {
        if (ShellCustomizationUtils.isWindows()) return
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "mal")
        val marker = "STILL_ALIVE_5151"
        try {
            val port = server.start(desiredPort = 7775)
            assertTrue(port > 0)
            val id = host.openSession(command = "/bin/cat", arguments = emptyList())
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                val echoed = runBlocking {
                    var ok = false
                    runCatching {
                        withTimeout(10_000) {
                            client.attach("ws://127.0.0.1:$port/attach", "mal") {
                                var poked = false
                                for (frame in incoming) {
                                    val msg = decodeAny(frame) ?: continue
                                    if (!poked && msg is DaemonAttachProtocol.Server.SessionList && msg.sessions.any { it.id == id }) {
                                        poked = true
                                        // Garbage + unknown discriminator must be skipped, not crash the loop…
                                        send(Frame.Text("this is not valid json at all"))
                                        send(Frame.Text("{\"t\":\"NoSuchClientMessage\",\"x\":1}"))
                                        // …and a valid Input right after must still drive the session.
                                        send(Frame.Text(DaemonAttachProtocol.encodeClient(
                                            DaemonAttachProtocol.Client.Input(id, "$marker\n")
                                        )))
                                    }
                                    val text = when (msg) {
                                        is DaemonAttachProtocol.Server.Snapshot -> msg.data
                                        is DaemonAttachProtocol.Server.Output -> msg.data
                                        else -> ""
                                    }
                                    if (text.contains(marker)) { ok = true; return@attach }
                                }
                            }
                        }
                    }
                    ok
                }
                assertTrue(echoed, "connection must survive malformed/unknown frames and still echo a later valid Input")
            } finally {
                client.close()
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `disconnect removes the attached client`() {
        if (ShellCustomizationUtils.isWindows()) return
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "dc")
        try {
            val port = server.start(desiredPort = 7780)
            assertTrue(port > 0)
            host.openSession(command = "/bin/cat", arguments = emptyList())
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                runBlocking {
                    withTimeout(10_000) {
                        client.attach("ws://127.0.0.1:$port/attach", "dc") {
                            for (frame in incoming) {
                                if (frame !is Frame.Text) continue
                                val msg = DaemonAttachProtocol.decodeServer(frame.readText())
                                if (msg is DaemonAttachProtocol.Server.SessionList) {
                                    assertTrue(server.clientCount >= 1, "client must be registered while attached")
                                    return@attach // closes the socket → server finally runs
                                }
                            }
                        }
                    }
                }
                // The finally block (clients.remove) runs shortly after the socket closes.
                val cleared = runBlocking {
                    withTimeoutOrNull(5_000) { while (server.clientCount != 0) kotlinx.coroutines.delay(20); true } ?: false
                }
                assertTrue(cleared, "client count must return to 0 after disconnect (was ${server.clientCount})")
            } finally {
                client.close()
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach ignores the secret in the retired token header`() {
        // A client from before the challenge-response: it presents the right secret the old way and
        // answers no challenge. It must get nothing but the daemon's nonce.
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "right")
        try {
            val port = server.start(desiredPort = 7745)
            assertTrue(port > 0)
            val client = HttpClient(CIO) { install(WebSockets) }
            val frames = try {
                runBlocking {
                    val texts = mutableListOf<String>()
                    runCatching {
                        withTimeout(2500) {
                            client.webSocket("ws://127.0.0.1:$port/attach", request = { header("X-BossTerm-Token", "right") }) {
                                for (frame in incoming) if (frame is Frame.Text) texts += frame.readText()
                            }
                        }
                    }
                    texts
                }
            } finally {
                client.close()
            }
            assertTrue(frames.size <= 1 && frames.all(DaemonProof::isNonce), "only the daemon's nonce may be sent, got $frames")
            assertTrue(server.clientCount == 0, "an unproven connection is not a client")
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `a peer without the secret cannot probe the attach protocol version`() {
        // Every version gets the same opening (a nonce) and the same end (closed after a bad proof):
        // the version is checked only once the client proved it knows the secret.
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "right")
        try {
            val port = server.start(desiredPort = 7755)
            assertTrue(port > 0)
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                for (version in listOf(DaemonAttachProtocol.PROTOCOL_VERSION, 1, 999999)) {
                    val opening = runBlocking {
                        var first: String? = null
                        runCatching {
                            withTimeout(2500) {
                                client.webSocket("ws://127.0.0.1:$port/attach?v=$version") {
                                    first = (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText()
                                }
                            }
                        }
                        first
                    }
                    assertTrue(opening != null && DaemonProof.isNonce(opening), "v=$version must get the same nonce, got $opening")
                }
            } finally {
                client.close()
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach proves the daemon's secret to the client and never sends it`() {
        val host = SessionHost(TerminalSettings.DEFAULT)
        val secret = "attach-secret-never-on-the-wire"
        val server = DaemonAttachServer(host, secret = secret)
        try {
            val port = server.start(desiredPort = 7750)
            assertTrue(port > 0)
            RecordingRelay(port).use { relay ->
                val client = HttpClient(CIO) { install(WebSockets) }
                try {
                    val proved = runBlocking {
                        var ok = false
                        withTimeout(5000) {
                            client.webSocket("ws://127.0.0.1:${relay.port}/attach") {
                                ok = DaemonProof.connect(this, secret)
                                // The first attach frame arrives only once the daemon accepted the client's proof.
                                for (frame in incoming) if (frame is Frame.Text) break
                            }
                        }
                        ok
                    }
                    assertTrue(proved, "the daemon must prove it knows the secret")
                    assertTrue(!relay.traffic().contains(secret), "the secret must not cross the socket")
                } finally {
                    client.close()
                }
            }
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }

    @Test
    fun `attach rejects a bad token`() {
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, secret = "right")
        try {
            val port = server.start(desiredPort = 7740)
            assertTrue(port > 0)
            val client = HttpClient(CIO) { install(WebSockets) }
            val gotData = try {
                runBlocking {
                    var received = false
                    runCatching {
                        withTimeout(2500) {
                            client.attach("ws://127.0.0.1:$port/attach", "wrong") {
                                for (frame in incoming) { received = true; break }
                            }
                        }
                    }
                    received
                }
            } finally {
                client.close()
            }
            assertTrue(!gotData, "a bad token must not receive any session frames")
        } finally {
            server.stop()
            host.shutdownAll()
        }
    }
}
