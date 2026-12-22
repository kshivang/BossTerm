package ai.rever.bossterm.compose.daemon

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [DaemonControlChannel] request handling: the HELLO/PING handshake, and — the key safety property —
 * a request line that exceeds the cap with no newline is dropped WITHOUT first buffering the whole
 * thing into memory (a local pre-auth peer must not be able to OOM the daemon), while the channel
 * stays responsive to legitimate requests afterward.
 */
class DaemonControlChannelTest {

    @Test
    fun `answers PING with the secret and stays responsive after an over-cap line`() = withSettingsDir {
        val channel = DaemonControlChannel("1.0.0", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        val port = channel.start()
        val secret = channel.secretValue
        try {
            assertEquals("PONG", controlRequest(port, secret, "PING"), "valid PING should PONG")

            // Over-cap line with NO newline: the server must shed it (no response) without OOM.
            val flood = "x".repeat(200_000) // >> MAX_REQUEST_CHARS, no '\n'
            assertNull(rawControl(port, flood), "an over-cap newline-less line must get no response")

            // The daemon is still alive and serving (it didn't OOM or wedge the accept loop).
            assertEquals("PONG", controlRequest(port, secret, "PING"), "channel must stay responsive after the flood")
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `rejects a bad secret without invoking the handler`() = withSettingsDir {
        val handlerCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val channel = DaemonControlChannel("1.0.0", DaemonControlChannel.PROTOCOL_VERSION) { _, _ ->
            handlerCalls.incrementAndGet(); "OK"
        }
        val port = channel.start()
        try {
            assertNull(controlRequest(port, "wrong-secret", "STATUS"), "bad secret → no response")
            Thread.sleep(200)
            assertEquals(0, handlerCalls.get(), "the handler must not run for an unauthenticated request")
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `answers a client from before the proof with HELLO and PING only`() = withSettingsDir {
        // A GUI from before the challenge-response sends `<secret> VERB` and reads one line. It must see
        // a live daemon of another protocol — not a dead one, whose daemon.port it would delete.
        val handlerCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val channel = DaemonControlChannel("1.0.0", DaemonControlChannel.PROTOCOL_VERSION) { _, _ ->
            handlerCalls.incrementAndGet(); "OK"
        }
        val port = channel.start()
        val secret = channel.secretValue
        try {
            assertEquals(
                "OK 1.0.0 ${DaemonControlChannel.PROTOCOL_VERSION} ${ProcessHandle.current().pid()}",
                rawControl(port, "$secret HELLO\n"),
                "an old client must learn the protocol, so it refuses this daemon and keeps its file",
            )
            assertEquals("PONG", rawControl(port, "$secret PING\n"))
            assertNull(rawControl(port, "$secret STATUS\n"), "nothing else is served without the challenge-response")
            assertNull(rawControl(port, "$secret SHUTDOWN\n"))
            assertNull(rawControl(port, "wrong-secret HELLO\n"), "and nothing at all without the secret")
            Thread.sleep(200)
            assertEquals(0, handlerCalls.get())
            assertTrue(BossTermPaths.daemonPortFile().exists())
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `proves the secret to the client before any request and never sends it`() = withSettingsDir {
        val channel = DaemonControlChannel("1.0.0", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        val port = channel.start()
        val secret = channel.secretValue
        try {
            RecordingRelay(port).use { relay ->
                Socket(InetAddress.getLoopbackAddress(), relay.port).use { socket ->
                    socket.soTimeout = 3000
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                    val clientNonce = DaemonProof.nonce()
                    socket.send("$clientNonce\n")
                    val (daemonNonce, daemonProof) = reader.readLine().split(' ')
                    assertTrue(DaemonProof.isNonce(daemonNonce), "the daemon answers with its nonce")
                    assertEquals(DaemonProof.daemonProof(secret, clientNonce, daemonNonce), daemonProof, "and proves itself first")
                    val proof = DaemonProof.clientProof(secret, daemonNonce, clientNonce)
                    socket.send("$proof PING\n")
                    assertEquals("PONG", reader.readLine())
                }
                assertTrue(!relay.traffic().contains(secret), "the secret must not cross the socket")
            }
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `a proof is good for one connection only`() = withSettingsDir {
        val handlerCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val channel = DaemonControlChannel("1.0.0", DaemonControlChannel.PROTOCOL_VERSION) { _, _ ->
            handlerCalls.incrementAndGet(); "OK"
        }
        val port = channel.start()
        val secret = channel.secretValue
        try {
            // A request line as an eavesdropper would have recorded it, for nonces of an earlier connection.
            val clientNonce = DaemonProof.nonce()
            val recorded = DaemonProof.clientProof(secret, DaemonProof.nonce(), clientNonce) + " STATUS"
            val answer = runCatching {
                Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                    socket.soTimeout = 1500
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                    socket.send("$clientNonce\n")
                    reader.readLine()
                    socket.send("$recorded\n")
                    reader.readLine()
                }
            }.getOrNull()
            assertNull(answer, "a replayed proof must be refused: this connection has its own daemon nonce")
            Thread.sleep(200)
            assertEquals(0, handlerCalls.get())
            assertEquals("OK", controlRequest(port, secret, "STATUS"), "the channel still serves a fresh proof")
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `readiness publication is deferred until explicitly requested`() = withSettingsDir {
        val channel = DaemonControlChannel("1", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        channel.start(publishEndpoint = false)
        try {
            assertNull(DaemonControlChannel.readEndpoint())
            channel.publishEndpoint()
            assertEquals(channel.port, DaemonControlChannel.readEndpoint()?.port)
        } finally { channel.stop() }
    }

    @Test
    fun `stopping an unpublished channel preserves another daemon marker`() = withSettingsDir {
        val file = BossTermPaths.daemonPortFile()
        val content = "12345\nother-secret\n1 1\n"
        file.writeText(content)
        val channel = DaemonControlChannel("1", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        channel.stop()
        assertEquals(content, file.readText())
    }

    private fun newTempDir(): String =
        java.nio.file.Files.createTempDirectory("bossterm-control").toFile().absolutePath

    private fun <T> withSettingsDir(block: () -> T): T {
        val prev = System.getProperty(BossTermPaths.SETTINGS_DIR_PROPERTY)
        System.setProperty(BossTermPaths.SETTINGS_DIR_PROPERTY, newTempDir())
        try {
            return block()
        } finally {
            if (prev != null) System.setProperty(BossTermPaths.SETTINGS_DIR_PROPERTY, prev)
            else System.clearProperty(BossTermPaths.SETTINGS_DIR_PROPERTY)
        }
    }
}
