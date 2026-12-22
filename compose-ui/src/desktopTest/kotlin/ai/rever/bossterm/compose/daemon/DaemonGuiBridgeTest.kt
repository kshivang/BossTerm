package ai.rever.bossterm.compose.daemon

import ai.rever.bossterm.compose.settings.TerminalSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DaemonGuiBridgeTest {
    @Test
    fun `tray activation survives zero terminal windows and reconnects after server restart`() = runBlocking {
        val host = SessionHost(TerminalSettings.DEFAULT)
        val opens = AtomicInteger()
        val activations = AtomicInteger()
        val server = DaemonAttachServer(host, "activation", activateGui = { activations.incrementAndGet() })
        val port = server.start(freePort())
        assertTrue(port > 0)
        val bridge = DaemonGuiBridge(port, "activation", this, { opens.incrementAndGet() }, Dispatchers.Unconfined).start()
        try {
            await { server.guiClientCount == 1 }
            assertEquals(0, server.clientCount)
            assertEquals(0, host.count())
            assertEquals(1, server.focusClients())
            await { opens.get() == 1 }
            assertEquals(1, activations.get())

            server.stop()
            await { server.guiClientCount == 0 }
            assertEquals(port, server.start(port))
            await { server.guiClientCount == 1 }
            assertEquals(1, server.focusClients())
            await { opens.get() == 2 }
            assertEquals(0, host.count(), "activation must not create a terminal session on the daemon")

            bridge.cancelAndJoin()
            await { server.guiClientCount == 0 }
            assertEquals(0, server.focusClients())
        } finally {
            bridge.cancelAndJoin()
            server.stop()
            host.close()
        }
    }

    @Test
    fun `app activation takes precedence over window mirrors`() = runBlocking {
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, "activation", activateGui = {})
        val port = server.start(freePort())
        val opens = AtomicInteger()
        val windowFocus = AtomicInteger()
        val client = HttpClient(CIO) { install(WebSockets) }
        val window = launch(Dispatchers.IO) {
            client.attach("ws://127.0.0.1:$port/attach", "activation") {
                for (frame in incoming) {
                    if (frame is Frame.Text && DaemonAttachProtocol.decodeServer(frame.readText()) is DaemonAttachProtocol.Server.Focus) {
                        windowFocus.incrementAndGet()
                    }
                }
            }
        }
        val bridge = DaemonGuiBridge(port, "activation", this, { opens.incrementAndGet() }, Dispatchers.Unconfined).start()
        try {
            await { server.guiClientCount == 1 && server.clientCount == 1 }
            assertEquals(1, server.focusClients(), "one activation per app, not one per window")
            await { opens.get() == 1 }
            assertEquals(0, windowFocus.get())
            bridge.cancelAndJoin()
            await { server.guiClientCount == 0 }
            assertEquals(1, server.focusClients())
            await { windowFocus.get() == 1 }
        } finally {
            bridge.cancelAndJoin()
            window.cancelAndJoin()
            client.close()
            server.stop()
            host.close()
        }
    }

    @Test
    fun `lifecycle registration requires the same token and protocol as terminal attach`() = runBlocking {
        val host = SessionHost(TerminalSettings.DEFAULT)
        val server = DaemonAttachServer(host, "activation", activateGui = {})
        val port = server.start(freePort())
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            for ((token, version) in listOf("wrong" to DaemonAttachProtocol.PROTOCOL_VERSION, "activation" to -1)) {
                withTimeout(5000) {
                    client.attach("ws://127.0.0.1:$port/attach?lifecycle=1&v=$version", token) {
                        for (frame in incoming) {
                            assertTrue(frame !is Frame.Text, "rejected registration must not receive application messages")
                        }
                    }
                }
                assertEquals(0, server.guiClientCount)
                assertEquals(0, server.focusClients())
            }
        } finally {
            client.close()
            server.stop()
            host.close()
        }
    }

    @Test
    fun `a listener without the secret gets no proof and cannot activate the GUI`() = runBlocking {
        val port = freePort()
        val opens = AtomicInteger()
        val listener = ImpostorAttachListener(port, DaemonAttachProtocol.Server.Focus).start()
        val secret = "gui-bridge-secret"
        val bridge = DaemonGuiBridge(port, secret, this, { opens.incrementAndGet() }, Dispatchers.Unconfined).start()
        try {
            // Two connections: the bridge retries, and every attempt must hold back the same way.
            await { listener.connections.get() >= 2 && listener.received.size >= 2 }
            assertEquals(0, opens.get(), "an unproven listener must not drive the GUI")
            assertTrue(listener.received.all(DaemonProof::isNonce), "only nonces may reach an unproven listener, got ${listener.received}")
            assertTrue((listener.received + listener.headers).none { it.contains(secret) }, "the secret must not be sent")
        } finally {
            bridge.cancelAndJoin()
            listener.close()
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5000) {
        while (!predicate()) delay(10)
    }
}
