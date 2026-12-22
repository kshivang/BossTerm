package ai.rever.bossterm.compose.daemon

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [DaemonProof]: the proofs themselves, and the WebSocket exchange between a daemon side and a
 * client side over a real loopback socket — including the peer the exchange exists for, a listener
 * that does not know the secret.
 */
class DaemonProofTest {
    private val clientNonce = "c".repeat(64)
    private val daemonNonce = "d".repeat(64)

    @Test
    fun `nonces are 32 fresh random bytes in lowercase hex`() {
        val nonces = List(100) { DaemonProof.nonce() }
        assertTrue(nonces.all(DaemonProof::isNonce))
        assertEquals(100, nonces.toSet().size, "a repeated nonce would make a proof replayable")
    }

    @Test
    fun `only the nonce shape is accepted from a peer`() {
        for (bad in listOf("", "abc", "c".repeat(63), "c".repeat(65), "C".repeat(64), "g".repeat(64), "c".repeat(63) + "|", "c".repeat(63) + "\n")) {
            assertFalse(DaemonProof.isNonce(bad), "'$bad' must not be accepted as a nonce")
        }
    }

    @Test
    fun `proofs are HMAC-SHA256 over the role and both nonces`() {
        // Fixed vectors, computed independently: a changed label, order or algorithm breaks interop.
        assertEquals(
            "bf41ee9967817c6a65347f58d4cd3dcb8ee732df28d03a272562856d4bebf90b",
            DaemonProof.daemonProof("secret", clientNonce, daemonNonce),
        )
        assertEquals(
            "a9f1a53135c2da3adb91d819a593028189ccc86d8b96d7e0de8cf317101856ba",
            DaemonProof.clientProof("secret", daemonNonce, clientNonce),
        )
    }

    @Test
    fun `a proof depends on the secret, both nonces and the role`() {
        val proof = DaemonProof.daemonProof("secret", clientNonce, daemonNonce)
        assertNotEquals(proof, DaemonProof.daemonProof("other", clientNonce, daemonNonce))
        assertNotEquals(proof, DaemonProof.daemonProof("secret", "e".repeat(64), daemonNonce))
        assertNotEquals(proof, DaemonProof.daemonProof("secret", clientNonce, "e".repeat(64)))
        // The daemon's proof cannot be handed back as the client's, even with the nonces swapped.
        assertNotEquals(proof, DaemonProof.clientProof("secret", daemonNonce, clientNonce))
        assertNotEquals(proof, DaemonProof.clientProof("secret", clientNonce, daemonNonce))
    }

    @Test
    fun `matches compares whole proofs`() {
        val proof = DaemonProof.clientProof("secret", daemonNonce, clientNonce)
        assertTrue(DaemonProof.matches(proof, proof))
        assertFalse(DaemonProof.matches(proof.dropLast(1), proof))
        assertFalse(DaemonProof.matches("", proof))
        assertFalse(DaemonProof.matches(proof.uppercase(), proof))
    }

    @Test
    fun `both sides accept each other when they share the secret`() = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        val connected = exchange(daemon = { accepted.complete(DaemonProof.accept(this, "shared")) }) {
            DaemonProof.connect(this, "shared")
        }
        assertTrue(connected)
        assertTrue(withTimeout(5000) { accepted.await() })
    }

    @Test
    fun `the daemon refuses a client with another secret`() = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        exchange(daemon = { accepted.complete(DaemonProof.accept(this, "right")) }) {
            // A client that skips checking the daemon and answers with what it has.
            val nonce = (incoming.receive() as Frame.Text).readText()
            send(Frame.Text(clientNonce))
            incoming.receive()
            send(Frame.Text(DaemonProof.clientProof("wrong", nonce, clientNonce)))
            true
        }
        assertFalse(withTimeout(5000) { accepted.await() })
    }

    @Test
    fun `the daemon refuses a nonce that is not one`() = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        exchange(daemon = { accepted.complete(DaemonProof.accept(this, "right")) }) {
            incoming.receive()
            // What a client from before the exchange has to offer: the secret itself.
            send(Frame.Text("right"))
            true
        }
        assertFalse(withTimeout(5000) { accepted.await() })
    }

    @Test
    fun `a client sends a listener without the secret nothing but its nonce`() = runBlocking {
        val received = CopyOnWriteArrayList<String>()
        val listenerDone = CompletableDeferred<Unit>()
        val connected = exchange(daemon = {
            // Everything a listener on the daemon's port can do without the secret: play the daemon's part.
            send(Frame.Text(DaemonProof.nonce()))
            received += (incoming.receive() as Frame.Text).readText()
            send(Frame.Text(DaemonProof.daemonProof("guessed", received.single(), daemonNonce)))
            for (frame in incoming) if (frame is Frame.Text) received += frame.readText()
            listenerDone.complete(Unit)
        }) {
            DaemonProof.connect(this, "the-secret")
        }
        assertFalse(connected)
        withTimeout(5000) { listenerDone.await() }
        assertEquals(1, received.size, "only the client's nonce may reach an unproven peer")
        assertTrue(DaemonProof.isNonce(received.single()))
        assertFalse(received.single().contains("the-secret"))
    }

    @Test
    fun `a client refuses a daemon whose opening is not a nonce`() = runBlocking {
        val connected = exchange(daemon = { send(Frame.Text("{\"t\":\"SessionList\"}")); for (frame in incoming) Unit }) {
            DaemonProof.connect(this, "s")
        }
        assertFalse(connected)
    }

    @Test
    fun `a silent peer ends the exchange instead of holding it`() = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        val connected = exchange(daemon = { accepted.complete(DaemonProof.accept(this, "s", stepTimeoutMs = 100)) }) {
            // Says nothing; its own wait for the daemon's proof is bounded too.
            incoming.receive()
            DaemonProof.connect(this, "s", stepTimeoutMs = 100)
        }
        assertFalse(connected)
        assertFalse(withTimeout(5000) { accepted.await() })
    }

    /** Run [daemon] on a loopback WebSocket server and [client] against it; the client's result. */
    private suspend fun exchange(
        daemon: suspend DefaultWebSocketServerSession.() -> Unit,
        client: suspend io.ktor.client.plugins.websocket.DefaultClientWebSocketSession.() -> Boolean,
    ): Boolean {
        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(io.ktor.server.cio.CIO, host = "127.0.0.1", port = port) {
            install(io.ktor.server.websocket.WebSockets)
            routing { webSocket("/attach") { daemon() } }
        }
        val http = HttpClient(CIO) { install(WebSockets) }
        try {
            server.start(wait = false)
            var result = false
            withTimeout(10_000) { http.webSocket("ws://127.0.0.1:$port/attach") { result = client() } }
            return result
        } finally {
            http.close()
            server.stop(0, 500)
        }
    }
}
