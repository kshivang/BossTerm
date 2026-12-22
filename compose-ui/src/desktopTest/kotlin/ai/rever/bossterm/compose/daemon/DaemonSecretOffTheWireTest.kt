package ai.rever.bossterm.compose.daemon

import ai.rever.bossterm.compose.settings.TerminalSettings
import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole daemon surface a GUI uses, end to end, with every byte between GUI and daemon recorded:
 * discovery through `daemon.port`, the control verbs, the GUI activation connection and a terminal
 * attached to a real PTY. All of it has to work, and the daemon's secret must appear nowhere in the
 * traffic — which is what keeps it from a process that took over a dead daemon's port.
 */
class DaemonSecretOffTheWireTest {
    @Test
    fun `discovery, control, activation and a live terminal work without the secret crossing a socket`() = runBlocking {
        if (ShellCustomizationUtils.isWindows()) return@runBlocking
        val settingsDir = java.nio.file.Files.createTempDirectory("bossterm-off-the-wire").toFile()
        val previous = System.getProperty(BossTermPaths.SETTINGS_DIR_PROPERTY)
        System.setProperty(BossTermPaths.SETTINGS_DIR_PROPERTY, settingsDir.absolutePath)

        val host = SessionHost(TerminalSettings.DEFAULT)
        val opens = AtomicInteger()
        var attachRelayPort = -1
        val handler = DaemonControlHandler(
            sessionHost = host,
            version = "1.2.3",
            protocolVersion = DaemonControlChannel.PROTOCOL_VERSION,
            uptimeMs = { 0L },
            mcpPort = { null },
            attachPort = { attachRelayPort },
            onShutdown = {},
        )
        val control = DaemonControlChannel("1.2.3", DaemonControlChannel.PROTOCOL_VERSION, handler::handle)
        val controlPort = control.start()
        val secret = control.secretValue
        val attach = DaemonAttachServer(host, secret, activateGui = {})
        val attachPort = attach.start(java.net.ServerSocket(0).use { it.localPort })
        assertTrue(attachPort > 0)
        val controlRelay = RecordingRelay(controlPort)
        val attachRelay = RecordingRelay(attachPort)
        attachRelayPort = attachRelay.port
        val http = HttpClient(CIO) { install(WebSockets) }
        try {
            // The GUI finds the daemon through its port file; here that leads through the recorder.
            BossTermPaths.daemonPortFile().writeText(
                "${controlRelay.port}\n$secret\n1.2.3 ${DaemonControlChannel.PROTOCOL_VERSION}\n",
                StandardCharsets.UTF_8,
            )

            val client = DaemonClient()
            val endpoint = assertNotNull(client.ensureConnected(spawnIfAbsent = false), "the GUI must find the daemon")
            assertEquals("PONG", client.request(DaemonProtocol.PING))
            val status = DaemonProtocol.json.decodeFromString(
                DaemonProtocol.Status.serializer(),
                assertNotNull(client.request(DaemonProtocol.STATUS)).removePrefix("OK ").trim(),
            )
            assertEquals(attachRelay.port, status.attachPort)

            // GUI activation connection (production client).
            val activation = DaemonGuiBridge(status.attachPort!!, endpoint.secret, this, { opens.incrementAndGet() }, Dispatchers.Unconfined).start()
            try {
                await { attach.guiClientCount == 1 }
                assertEquals(1, attach.focusClients())
                await { opens.get() == 1 }
            } finally {
                activation.cancelAndJoin()
            }

            // A terminal: input typed in the GUI comes back from the PTY.
            val id = host.openSession(command = "/bin/cat", arguments = emptyList())
            val marker = "OFF_THE_WIRE_4711"
            var echoed = false
            withTimeout(10_000) {
                http.webSocket("ws://127.0.0.1:${status.attachPort}/attach?v=${DaemonAttachProtocol.PROTOCOL_VERSION}") {
                    assertTrue(DaemonProof.connect(this, endpoint.secret), "the daemon must prove itself to the GUI")
                    var sent = false
                    for (frame in incoming) {
                        val message = when (frame) {
                            is Frame.Text -> runCatching { DaemonAttachProtocol.decodeServer(frame.readText()) }.getOrNull()
                            is Frame.Binary -> DaemonAttachProtocol.BinaryFrame.decode(frame.data)
                            else -> null
                        } ?: continue
                        if (!sent && message is DaemonAttachProtocol.Server.SessionList && message.sessions.any { it.id == id }) {
                            sent = true
                            send(Frame.Text(DaemonAttachProtocol.encodeClient(DaemonAttachProtocol.Client.Input(id, "$marker\n"))))
                        }
                        val text = when (message) {
                            is DaemonAttachProtocol.Server.Snapshot -> message.data
                            is DaemonAttachProtocol.Server.Output -> message.data
                            else -> ""
                        }
                        if (text.contains(marker)) { echoed = true; break }
                    }
                }
            }
            assertTrue(echoed, "the terminal must echo the GUI's input")

            // The recorder saw real traffic on both endpoints, and the secret in none of it.
            assertTrue(controlRelay.traffic().contains("PONG"))
            assertTrue(attachRelay.traffic().contains(marker))
            assertFalse(controlRelay.traffic().contains(secret), "the secret crossed the control socket")
            assertFalse(attachRelay.traffic().contains(secret), "the secret crossed the attach socket")
        } finally {
            http.close()
            controlRelay.close()
            attachRelay.close()
            attach.stop()
            control.stop()
            host.shutdownAll()
            if (previous == null) System.clearProperty(BossTermPaths.SETTINGS_DIR_PROPERTY)
            else System.setProperty(BossTermPaths.SETTINGS_DIR_PROPERTY, previous)
            settingsDir.deleteRecursively()
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5000) {
        while (!predicate()) delay(10)
    }
}
