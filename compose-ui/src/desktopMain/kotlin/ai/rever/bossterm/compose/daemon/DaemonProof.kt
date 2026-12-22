package ai.rever.bossterm.compose.daemon

import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Mutual challenge-response for the daemon's two loopback endpoints (the control socket and the
 * attach WebSocket). The per-launch secret is never sent: each side proves it knows the secret with
 * an HMAC over both sides' fresh nonces, and the daemon proves itself FIRST.
 *
 * Loopback binding keeps remote hosts out, but not other local users: once a daemon is gone, anyone
 * on the machine can bind its port. With the secret on the wire that listener received it, and then
 * the client's input. With this exchange it learns nothing it can replay, and the client sends
 * nothing else to a peer that failed the proof.
 *
 * Attach WebSocket, one text frame each:
 * ```
 * daemon -> client   <n_d>
 * client -> daemon   <n_c>
 * daemon -> client   HMAC(secret, "daemon|n_c|n_d")     client verifies, else disconnects
 * client -> daemon   HMAC(secret, "client|n_d|n_c")     daemon verifies, else disconnects
 * ```
 * The control socket carries the same values in one round trip less, the client speaking first so
 * a client from before the exchange still gets a one-line answer (see [DaemonControlChannel]).
 *
 * Nonces are 32 random bytes in hex. The role label keeps one side's proof from being reflected
 * back as the other's.
 *
 * The nonce and proof functions are public for embedders that speak either protocol with their own
 * socket or WebSocket client; the exchange over this library's Ktor sessions stays internal.
 */
object DaemonProof {
    /** Bound on each step of the WebSocket exchange, so a silent peer cannot hold a connection. */
    private const val STEP_TIMEOUT_MS = 5_000L
    private const val NONCE_BYTES = 32
    private const val HMAC = "HmacSHA256"
    private val random = SecureRandom()
    private val hex = java.util.HexFormat.of()

    fun nonce(): String = hex.formatHex(ByteArray(NONCE_BYTES).also(random::nextBytes))

    /** Exactly the shape [nonce] produces: a peer cannot feed anything else into the HMAC input. */
    fun isNonce(value: String): Boolean =
        value.length == NONCE_BYTES * 2 && value.all { it in '0'..'9' || it in 'a'..'f' }

    fun daemonProof(secret: String, clientNonce: String, daemonNonce: String): String =
        hmac(secret, "daemon|$clientNonce|$daemonNonce")

    fun clientProof(secret: String, daemonNonce: String, clientNonce: String): String =
        hmac(secret, "client|$daemonNonce|$clientNonce")

    /** Constant-time comparison of a presented proof with the expected one. */
    fun matches(presented: String, expected: String): Boolean =
        MessageDigest.isEqual(presented.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))

    private fun hmac(secret: String, message: String): String {
        val mac = Mac.getInstance(HMAC)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), HMAC))
        return hex.formatHex(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }

    /** Daemon side of the WebSocket exchange. True once the client has proved it knows [secret]. */
    internal suspend fun accept(ws: DefaultWebSocketSession, secret: String, stepTimeoutMs: Long = STEP_TIMEOUT_MS): Boolean {
        val daemonNonce = nonce()
        ws.send(Frame.Text(daemonNonce))
        val clientNonce = ws.receiveText(stepTimeoutMs)?.takeIf(::isNonce) ?: return false
        ws.send(Frame.Text(daemonProof(secret, clientNonce, daemonNonce)))
        val presented = ws.receiveText(stepTimeoutMs) ?: return false
        return matches(presented, clientProof(secret, daemonNonce, clientNonce))
    }

    /**
     * Client side of the WebSocket exchange. True once the daemon has proved it knows [secret]; the
     * client's own proof is sent only then.
     */
    internal suspend fun connect(ws: DefaultWebSocketSession, secret: String, stepTimeoutMs: Long = STEP_TIMEOUT_MS): Boolean {
        val daemonNonce = ws.receiveText(stepTimeoutMs)?.takeIf(::isNonce) ?: return false
        val clientNonce = nonce()
        ws.send(Frame.Text(clientNonce))
        val presented = ws.receiveText(stepTimeoutMs) ?: return false
        if (!matches(presented, daemonProof(secret, clientNonce, daemonNonce))) return false
        ws.send(Frame.Text(clientProof(secret, daemonNonce, clientNonce)))
        return true
    }

    private suspend fun DefaultWebSocketSession.receiveText(timeoutMs: Long): String? =
        withTimeoutOrNull(timeoutMs) { (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText() }
}
