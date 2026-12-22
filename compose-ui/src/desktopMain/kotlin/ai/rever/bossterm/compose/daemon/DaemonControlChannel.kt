package ai.rever.bossterm.compose.daemon

import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * The daemon's loopback control socket — how the GUI discovers, authenticates to, and
 * issues lifecycle commands to a running daemon. Modeled on the single-instance deep-link
 * forwarder: a `ServerSocket` bound to loopback on an ephemeral port, gated by a per-launch
 * secret written (owner-only) to [BossTermPaths.daemonPortFile].
 *
 * Wire protocol (one request per connection, newline-framed UTF-8). The secret is never sent; both
 * sides prove they know it, the daemon first ([DaemonProof]):
 *   client →  `<client nonce>\n`
 *   server →  `<daemon nonce> <daemon proof>\n`
 *   client →  `<client proof> <VERB> [arg]\n`
 *   server →  `<response line>\n`  (then the connection closes)
 *
 * The client speaks first so that a client from before the exchange (control protocol 1, which sends
 * `<secret> <VERB>` and reads one line) still gets a one-line answer: `HELLO` and `PING` are answered
 * for it, so it sees a live daemon of another protocol and leaves it and its `daemon.port` alone.
 * Nothing else is served that way, and only to a sender that already has the secret.
 *
 * High-bandwidth terminal I/O does NOT ride this socket — later phases mint share tokens and
 * stream over the existing share WebSocket. This channel stays small: handshake + lifecycle.
 *
 * `HELLO` and `PING` are answered here (the channel knows version + pid); every other verb is
 * delegated to [onRequest]. Unknown/!auth'd requests are dropped.
 */
class DaemonControlChannel(
    private val version: String,
    private val protocolVersion: Int,
    /** Handles verbs beyond HELLO/PING; returns the single response line. */
    private val onRequest: (verb: String, arg: String) -> String,
) {
    private val log = LoggerFactory.getLogger(DaemonControlChannel::class.java)

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var secret: String = ""
    @Volatile private var running = false
    private val clients = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private var publishedFile: java.io.File? = null

    // Bounded worker pool for per-connection request handling — caps concurrent threads so a local
    // actor can't spawn unbounded short-lived threads ahead of the bad-secret rejection. SynchronousQueue
    // + the default AbortPolicy: past the max, execute() throws and we close the socket (shed the flood).
    private val requestPool = java.util.concurrent.ThreadPoolExecutor(
        2, 16, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(),
    ) { r -> Thread(r, "bossterm-daemon-control-req").apply { isDaemon = true } }

    /** Bound port, or -1 before [start]. */
    val port: Int get() = serverSocket?.localPort ?: -1

    /** The per-launch secret (also written to daemon.port). Shared with the attach WS for auth. */
    val secretValue: String get() = secret

    /**
     * Bind the loopback socket, write [BossTermPaths.daemonPortFile], and start accepting.
     * Idempotent-ish: throws if already started. Returns the bound port.
     */
    @Synchronized
    fun start(publishEndpoint: Boolean = true): Int {
        check(serverSocket == null) { "DaemonControlChannel already started" }
        check(!requestPool.isShutdown) { "DaemonControlChannel has been stopped" }
        secret = newSecret()
        val socket = ServerSocket(0, 64, InetAddress.getLoopbackAddress())
        serverSocket = socket
        running = true
        try {
            if (publishEndpoint) publishEndpoint()
        } catch (e: Exception) {
            running = false
            serverSocket = null
            socket.close()
            throw e
        }
        thread(name = "bossterm-daemon-control", isDaemon = true) { acceptLoop(socket) }
        log.info("Daemon control channel on 127.0.0.1:{} (v{} proto{})", socket.localPort, version, protocolVersion)
        return socket.localPort
    }

    /** Publish readiness only once all daemon services (especially GUI attach) are listening. */
    @Synchronized
    fun publishEndpoint() {
        check(running) { "DaemonControlChannel is not running" }
        writePortFile(port, secret)
        publishedFile = BossTermPaths.daemonPortFile()
    }

    /** Stop accepting and remove the port file (only if it's still ours). Safe to call more than once. */
    @Synchronized
    fun stop() {
        running = false
        runCatching { requestPool.shutdownNow() }
        runCatching { serverSocket?.close() }
        clients.forEach { runCatching { it.close() } }
        serverSocket = null
        // Only delete daemon.port if it still belongs to THIS instance. Under a shutdown/start race,
        // another daemon may already have overwritten it with its own port+secret — deleting that would
        // strand a live daemon with no discovery file (and the GUI would spawn yet another).
        val mySecret = secret
        runCatching {
            val file = publishedFile
            if (file != null && readEndpoint(file)?.secret == mySecret) file.delete()
        }
        // daemon.pid is diagnostics-only; delete it only if it still records OUR pid, so the same
        // shutdown/start race can't blow away a newer daemon's pid marker.
        runCatching {
            val pidFile = publishedFile?.parentFile?.let { java.io.File(it, "daemon.pid") } ?: return@runCatching
            if (pidFile.readText(StandardCharsets.UTF_8).trim().toLongOrNull() == currentPid()) pidFile.delete()
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (running) log.debug("control accept ended: {}", e.message)
                break
            }
            // One short-lived request per connection; handle on a bounded worker pool so a slow/hung
            // client never blocks the accept loop and a flood can't spawn unbounded threads.
            try {
                clients.add(client)
                requestPool.execute {
                    try { handle(client) } finally { clients.remove(client) }
                }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                if (running) log.warn("control: request pool saturated; rejecting connection")
                runCatching { client.close() }
                clients.remove(client)
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 2000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
            val rest = try {
                // Bounded reads: do NOT use readLine().take(MAX) — readLine() materializes the ENTIRE line
                // before take() trims it, so a local pre-auth peer (can open the loopback port but can't
                // read the 0600 secret) could stream gigabytes with no newline and OOM the daemon. Read
                // char-by-char and bail past the cap so memory is actually bounded.
                val clientNonce = readLineBounded(reader, MAX_REQUEST_CHARS) ?: return
                if (!DaemonProof.isNonce(clientNonce)) {
                    answerPreProofClient(clientNonce, writer)
                    return
                }
                val daemonNonce = DaemonProof.nonce()
                writer.write("$daemonNonce ${DaemonProof.daemonProof(secret, clientNonce, daemonNonce)}\n"); writer.flush()
                val request = readLineBounded(reader, MAX_REQUEST_CHARS) ?: return
                val sp = request.indexOf(' ')
                if (sp <= 0) return
                if (!DaemonProof.matches(request.substring(0, sp), DaemonProof.clientProof(secret, daemonNonce, clientNonce))) {
                    log.warn("Daemon control: rejected request with a bad proof")
                    return
                }
                request.substring(sp + 1).trim()
            } catch (e: Exception) {
                return
            }
            val vsp = rest.indexOf(' ')
            val verb = (if (vsp < 0) rest else rest.substring(0, vsp)).uppercase()
            val arg = if (vsp < 0) "" else rest.substring(vsp + 1).trim()
            val response = try {
                dispatch(verb, arg)
            } catch (e: Exception) {
                log.warn("Daemon control: verb {} failed: {}", verb, e.message)
                "ERR ${e.message}"
            }
            runCatching {
                writer.write(response.replace('\r', ' ').replace('\n', ' '))
                writer.write("\n")
                writer.flush()
            }
        }
    }

    /**
     * A client from before the challenge-response sends `<secret> <VERB>`. To one that has the secret,
     * answer `HELLO` and `PING` only: it then sees a live daemon of another protocol and keeps away from
     * it (the alternative, no answer, makes it delete this daemon's `daemon.port` and spawn another).
     */
    private fun answerPreProofClient(line: String, writer: OutputStreamWriter) {
        val sp = line.indexOf(' ')
        if (sp <= 0 || !DaemonProof.matches(line.substring(0, sp), secret)) {
            log.warn("Daemon control: rejected request without a proof")
            return
        }
        val verb = line.substring(sp + 1).trim().uppercase()
        if (verb != "HELLO" && verb != "PING") {
            log.warn("Daemon control: refused {} from a client without the challenge-response", verb)
            return
        }
        writer.write(dispatch(verb, "") + "\n"); writer.flush()
    }

    private fun dispatch(verb: String, arg: String): String = when (verb) {
        "HELLO" -> "OK $version $protocolVersion ${currentPid()}"
        "PING" -> "PONG"
        else -> onRequest(verb, arg)
    }

    private fun writePortFile(port: Int, secret: String) {
        val file = BossTermPaths.daemonPortFile()
        // Write to a temp file made owner-only BEFORE the secret touches it, then atomically rename
        // in: closes both the "secret briefly world-readable on a fresh file" window and the
        // "reader sees a half-written file" race (readEndpoint is polled every 50–400ms by the GUI).
        // Unique temp name (not a fixed ".daemon.port.tmp") so two daemons racing on shutdown/start —
        // which this code explicitly anticipates — can't collide on it before the atomic rename.
        val tmp = java.io.File.createTempFile(".daemon.port", ".tmp", file.parentFile)
        restrictToOwner(tmp)
        tmp.writeText("$port\n$secret\n$version $protocolVersion\n", StandardCharsets.UTF_8)
        try {
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        restrictToOwner(file)
        // Deliberately NO deleteOnExit() here: the JVM exit hook deletes unconditionally, which under a
        // shutdown/start race would let THIS daemon's exit delete a newer daemon's freshly-written
        // discovery file (leaving it live but undiscoverable). Cleanup is the ownership-guarded [stop]
        // instead (and a stale file from a hard crash is harmless — the GUI PINGs before trusting it).
        runCatching {
            val pidFile = BossTermPaths.daemonPidFile()
            BossTermPaths.createOwnerOnly(pidFile) // owner-only like daemon.port/daemon.log (consistency)
            pidFile.writeText(currentPid().toString(), StandardCharsets.UTF_8)
        }
    }

    companion object {
        /**
         * Read a single line of at most [max] chars WITHOUT first materializing an unbounded line (the OOM
         * hazard of readLine().take(max), since the proof check happens after the read). Returns the line
         * (newline stripped, CR tolerated), null on EOF before any char, or null if [max] is reached with no
         * newline — in which case the caller drops the connection. The socket's soTimeout bounds idle reads.
         */
        internal fun readLineBounded(reader: java.io.Reader, max: Int): String? {
            val sb = StringBuilder()
            var consumed = 0
            while (true) {
                val c = reader.read()
                if (c == -1) return if (sb.isEmpty()) null else sb.toString()
                // Bound TOTAL chars consumed — including the ignored '\r' — not just appended content.
                // Otherwise a peer streaming endless '\r' (which we tolerate but never append) never trips
                // the cap and pins the worker thread forever (soTimeout only bounds IDLE reads, not a steady
                // byte stream); 16 such connections wedge the bounded pool. +1 headroom lets a full-length
                // line's terminating '\n' still complete it.
                if (++consumed > max + 1) return null // over cap → shed the connection
                val ch = c.toChar()
                when {
                    ch == '\n' -> return sb.toString()
                    ch == '\r' -> {} // tolerate CRLF (counted above)
                    sb.length >= max -> return null // content over cap with no newline → shed
                    else -> sb.append(ch)
                }
            }
        }

        /**
         * Control-protocol version — the ONLY cross-update compatibility signal between GUI and daemon
         * (the app version is informational; see [DaemonClient.isCompatibleLiveDaemon]). MUST be bumped
         * on any incompatible change to the verb set / framing OR to daemon behavior the GUI depends on,
         * so the HELLO handshake refuses a stale daemon left running across an app update instead of
         * attaching to old code. Phase 0: 1.
         * 2: mutual challenge-response, the secret is no longer sent ([DaemonProof]). Later versions
         *    must keep answering `HELLO` and `PING` through that exchange: it is how [DaemonClient] tells a
         *    live daemon from a dead one's port.
         */
        const val PROTOCOL_VERSION = 2

        /** Cap a control request so a misbehaving peer can't stream unbounded input. */
        private const val MAX_REQUEST_CHARS = 8192

        private val rng = SecureRandom()

        private fun newSecret(): String {
            val bytes = ByteArray(32)
            rng.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun currentPid(): Long = ProcessHandle.current().pid()

        /** chmod 600 on POSIX; no-op (best effort) where unsupported — token never group/world readable. */
        private fun restrictToOwner(file: java.io.File) = BossTermPaths.restrictToOwner(file)

        /**
         * Parsed contents of [BossTermPaths.daemonPortFile]. Null when absent or malformed.
         * Used by the GUI-side client to discover and authenticate to a running daemon.
         */
        data class Endpoint(val port: Int, val secret: String, val version: String, val protocolVersion: Int)

        fun readEndpoint(): Endpoint? = readEndpoint(BossTermPaths.daemonPortFile())

        private fun readEndpoint(file: java.io.File): Endpoint? {
            if (!file.exists()) return null
            return runCatching {
                if (file.length() > 8192) return null
                val lines = file.readText(StandardCharsets.UTF_8).lines()
                val port = lines.getOrNull(0)?.trim()?.toInt() ?: return null
                if (port !in 1..65535) return null
                val secret = lines.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                if (secret.any { it.isWhitespace() }) return null
                val verParts = lines.getOrNull(2)?.trim()?.split(' ') ?: emptyList()
                val ver = verParts.getOrNull(0) ?: "0.0.0"
                val proto = verParts.getOrNull(1)?.toIntOrNull() ?: 0
                Endpoint(port, secret, ver, proto)
            }.getOrNull()
        }
    }
}
