package ai.rever.bossterm.compose.daemon

import java.io.RandomAccessFile
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Guards for [DaemonClient]'s discovery/handshake: it attaches to a live, protocol-compatible daemon;
 * cleans up a stale `daemon.port` left by a `kill -9`'d daemon; refuses an incompatible-proto daemon
 * (without deleting its file); and takes the "another process is spawning — wait" branch when the
 * single-spawn lock is already held, picking up the daemon that the other process brings up.
 */
class DaemonClientTest {

    @Test
    fun `attaches to a live, compatible daemon (no spawn)`() = withSettingsDir {
        val channel = DaemonControlChannel("4.5.6", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        channel.start()
        try {
            val ep = DaemonClient().ensureConnected(spawnIfAbsent = false)
            assertNotNull(ep)
            assertEquals("4.5.6", ep.version)
            assertEquals(DaemonControlChannel.PROTOCOL_VERSION, ep.protocolVersion)
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `stale port file (dead daemon) is deleted, no attach`() = withSettingsDir {
        val deadPort = freeEphemeralPort()
        val file = BossTermPaths.daemonPortFile()
        file.writeText("$deadPort\ndeadbeefsecret\n9.9.9 ${DaemonControlChannel.PROTOCOL_VERSION}\n", StandardCharsets.UTF_8)

        val ep = DaemonClient().ensureConnected(spawnIfAbsent = false)
        assertNull(ep, "nothing is listening, so no attach")
        assertFalse(file.exists(), "stale daemon.port must be cleaned up")
    }

    @Test
    fun `a listener without the secret on a dead daemon's port gets neither secret nor request`() = withSettingsDir {
        // The daemon was killed hard: its port file is still there. Another local process took the port and
        // plays the daemon's part as far as it can without the secret. That must not pass for a live daemon.
        val secret = "0123456789abcdef".repeat(4)
        val received = java.util.concurrent.CopyOnWriteArrayList<String>()
        ServerSocket(0, 16, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            val accepting = thread(name = "test-port-listener", isDaemon = true) {
                while (true) {
                    val socket = runCatching { listener.accept() }.getOrNull() ?: break
                    runCatching {
                        socket.use {
                            it.soTimeout = 2000
                            val reader = it.getInputStream().bufferedReader()
                            reader.readLine()?.let(received::add)
                            it.getOutputStream().apply { write((DaemonProof.nonce() + " " + "0".repeat(64) + "\n").toByteArray()); flush() }
                            while (true) received += reader.readLine() ?: break
                        }
                    }
                }
            }
            val file = BossTermPaths.daemonPortFile()
            file.writeText("${listener.localPort}\n$secret\n9.9.9 ${DaemonControlChannel.PROTOCOL_VERSION}\n", StandardCharsets.UTF_8)

            val client = DaemonClient()
            assertFalse(client.isLive(DaemonControlChannel.readEndpoint()!!), "a listener that cannot prove itself is not live")
            assertNull(client.ensureConnected(spawnIfAbsent = false), "an unproven listener is not a daemon")
            assertNull(client.request(DaemonProtocol.STATUS))
            assertFalse(file.exists(), "the dead daemon's port file is cleaned up, so nothing reconnects to the listener")

            listener.close()
            accepting.join(3000)
            assertTrue(received.isNotEmpty(), "the client did reach the listener")
            assertTrue(received.all(DaemonProof::isNonce), "only nonces may reach an unproven listener, got $received")
            assertTrue(received.none { it.contains(secret) }, "the secret must not be sent")
        }
    }

    @Test
    fun `a running daemon from before the proof is kept and never sent the secret`() = withSettingsDir {
        // A control-protocol-1 daemon waits for `<secret> VERB` and offers no nonce. It holds the instance
        // lock, so its file and sessions stay; the client must not fall back to the old line.
        val secret = "fedcba9876543210".repeat(4)
        val received = silentListener { port ->
            val file = BossTermPaths.daemonPortFile()
            file.writeText("$port\n$secret\n1.0.0 1\n", StandardCharsets.UTF_8)

            holdingInstanceLock {
                val started = System.nanoTime()
                assertNull(DaemonClient().ensureConnected(spawnIfAbsent = true), "no attach, and no second daemon next to a live one")
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue(elapsedMs < 1500, "a daemon that cannot answer the exchange is not waited on (took ${elapsedMs}ms)")
                assertTrue(file.exists(), "a live daemon's port file is kept")
            }
        }
        assertEquals(0, received.size, "nothing is sent to a daemon that has not proved itself")
    }

    @Test
    fun `a protocol-1 port file without the instance lock is stale, even with a listener on its port`() = withSettingsDir {
        // The old daemon is gone (its lock released with it); whoever listens on its port now is not it.
        val received = silentListener { port ->
            val file = BossTermPaths.daemonPortFile()
            file.writeText("$port\n${"0123456789abcdef".repeat(4)}\n1.0.0 1\n", StandardCharsets.UTF_8)
            BossTermPaths.createOwnerOnly(BossTermPaths.daemonInstanceLockFile()) // left behind, not held

            assertFalse(DaemonClient().isLive(DaemonControlChannel.readEndpoint()!!))
            assertNull(DaemonClient().ensureConnected(spawnIfAbsent = false))
            assertFalse(file.exists(), "the dead daemon's port file is cleaned up")
        }
        assertEquals(0, received.size, "nothing is sent to the listener")
    }

    @Test
    fun `incompatible-proto live daemon is refused but its file is kept`() = withSettingsDir {
        val channel = DaemonControlChannel("9.9.9", DaemonControlChannel.PROTOCOL_VERSION + 1) { _, _ -> "OK" }
        channel.start()
        try {
            val ep = DaemonClient().ensureConnected(spawnIfAbsent = false)
            assertNull(ep, "proto mismatch → do not attach")
            // The daemon is alive (ping succeeds), so its port file is NOT treated as stale.
            assertTrue(BossTermPaths.daemonPortFile().exists(), "a live daemon's port file is kept")
        } finally {
            channel.stop()
        }
    }

    @Test
    fun `when the spawn lock is held, waits for the daemon the other process brings up`() = withSettingsDir {
        // Hold the single-spawn lock as if another GUI were mid-spawn. In the same JVM, DaemonClient's
        // own tryLock on this file throws OverlappingFileLockException → it takes the "wait" branch.
        val raf = RandomAccessFile(BossTermPaths.daemonLockFile(), "rw")
        val lock = raf.channel.tryLock()
        assertNotNull(lock, "test must own the spawn lock")

        // Shortly after, the "other process" brings a compatible daemon up (writes a live port file).
        val channel = DaemonControlChannel("1.2.3", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        val spawner = thread(name = "test-daemon-spawner") {
            runCatching { Thread.sleep(300) }
            channel.start()
        }
        try {
            val ep = DaemonClient().ensureConnected(spawnIfAbsent = true)
            assertNotNull(ep, "should pick up the daemon brought up while we held the lock")
            assertEquals("1.2.3", ep.version)
        } finally {
            spawner.join()
            channel.stop()
            runCatching { lock.release() }
            runCatching { raf.close() }
        }
    }

    // ---- helpers ----

    @Test
    fun `failed rediscovery clears the previously cached endpoint`() = withSettingsDir {
        val channel = DaemonControlChannel("1", DaemonControlChannel.PROTOCOL_VERSION) { _, _ -> "OK" }
        channel.start()
        val client = DaemonClient()
        assertNotNull(client.ensureConnected(false))
        channel.stop()
        assertNull(client.ensureConnected(false))
        assertNull(client.current)
        assertNull(client.request(DaemonProtocol.PING))
    }

    /** A currently-free loopback port number (the socket is closed before returning). */
    private fun freeEphemeralPort(): Int = ServerSocket(0).use { it.localPort }

    private fun newTempDir(): String =
        java.nio.file.Files.createTempDirectory("bossterm-client").toFile().absolutePath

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

    /** Run [block] with the port of a listener that accepts and never answers; the bytes it was sent. */
    private fun silentListener(block: (port: Int) -> Unit): ByteArray {
        val received = java.io.ByteArrayOutputStream()
        ServerSocket(0, 16, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            val accepting = thread(name = "test-silent-listener", isDaemon = true) {
                while (true) {
                    val socket = runCatching { listener.accept() }.getOrNull() ?: break
                    runCatching {
                        socket.use {
                            it.soTimeout = 4000
                            val bytes = it.getInputStream().readAllBytes()
                            synchronized(received) { received.write(bytes) }
                        }
                    }
                }
            }
            block(listener.localPort)
            listener.close()
            accepting.join(6000)
        }
        return synchronized(received) { received.toByteArray() }
    }

    /** Run [block] while the instance lock is held, as by a running daemon in another process. */
    private fun holdingInstanceLock(block: () -> Unit) {
        val file = BossTermPaths.daemonInstanceLockFile()
        BossTermPaths.createOwnerOnly(file)
        RandomAccessFile(file, "rw").channel.use { ch ->
            ch.lock().use { block() }
        }
    }
}
