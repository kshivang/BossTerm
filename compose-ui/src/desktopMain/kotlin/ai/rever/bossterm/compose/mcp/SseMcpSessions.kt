package ai.rever.bossterm.compose.mcp

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.sse.ServerSSESession
import io.ktor.server.sse.heartbeat
import io.ktor.server.sse.sse
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.SseServerTransport
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * MCP over the legacy SSE transport (GET opens the event stream, POST `?sessionId=` carries
 * client messages), with a session lifecycle the SDK's own `Route.mcp { }` does not give us.
 *
 * Why not `Route.mcp { }` (kotlin-sdk 0.15.0): its SSE handler parks in `awaitCancellation()`
 * and nothing ever cancels it for a client that goes away quietly. Ktor only learns that an
 * SSE peer is gone when a write to it fails, and an idle MCP stream writes nothing after the
 * initial `endpoint` event. Each client that connected and left (every Claude Code session,
 * every reconnect) therefore kept its handler coroutine, its half-closed socket, its
 * `SseServerTransport` in the SDK's transport map and its `ServerSession` in the server's
 * registry for the life of the process; the map entry is only dropped from `Server.onClose`,
 * which for a long-lived shared server means never. A host that ran for 12 days held 759 of
 * them.
 *
 * This class fixes both halves:
 *  - A periodic SSE comment ([heartbeatPeriod]) makes the dead peer observable: the write
 *    after the peer's FIN/RST fails, Ktor cancels the handler, and the handler's `finally`
 *    runs. SSE comments are ignored by spec-compliant clients, so live clients see nothing.
 *  - The `finally` drops the transport from [transports] and closes it, which cascades to
 *    `ServerSession.onClose` and removal from the server's session registry. It runs for
 *    every way a handler can end: peer gone, engine stop, or a failed handshake.
 *
 * [serverFor] is asked for the [Server] of each new connection: a shared instance (the
 * in-process manager) or a fresh one per connection (the daemon). Either way nothing here
 * keeps it reachable once its connection is cleaned up.
 */
internal class SseMcpSessions(
    private val postEndpoint: String = "",
    private val heartbeatPeriod: Duration = DEFAULT_HEARTBEAT_PERIOD,
    private val serverFor: () -> Server,
) {

    private val log = LoggerFactory.getLogger(SseMcpSessions::class.java)

    private val transports = ConcurrentHashMap<String, SseServerTransport>()

    /** Live SSE connections; observability for tests and diagnostics. */
    val sessionCount: Int
        get() = transports.size

    /** Body of the `sse { }` handler: serve one client until its connection ends. */
    suspend fun serve(session: ServerSSESession) {
        val transport = SseServerTransport(postEndpoint, session)
        val id = transport.sessionId
        transports[id] = transport
        try {
            // createSession starts the transport, which sends the `endpoint` event the client
            // needs before it can POST; the heartbeat starts after it so that event goes first.
            serverFor().createSession(transport)
            session.heartbeat { period = heartbeatPeriod }
            awaitCancellation()
        } finally {
            transports.remove(id, transport)
            transport.closeQuietly()
        }
    }

    /** Body of the POST route: hand a client message to the transport its `sessionId` names. */
    suspend fun handlePost(call: ApplicationCall) {
        val id = call.request.queryParameters[SESSION_ID_PARAM] ?: return call.respondText(
            "$SESSION_ID_PARAM query parameter is not provided",
            status = HttpStatusCode.BadRequest
        )
        val transport = transports[id] ?: return call.respondText(
            "Session not found",
            status = HttpStatusCode.NotFound
        )
        transport.handlePostMessage(call)
    }

    /** Engine stop: close every transport so nothing outlives the bind. */
    suspend fun closeAll() {
        for ((id, transport) in transports) {
            if (transports.remove(id, transport)) transport.closeQuietly()
        }
    }

    /**
     * NonCancellable because every caller runs on a job that is already cancelled (a handler
     * whose peer vanished, an engine stopping). Failures are logged, not thrown: the map entry
     * is already gone, and a bad transport must not mask the handler's own exception.
     */
    private suspend fun SseServerTransport.closeQuietly() {
        try {
            withContext(NonCancellable) { close() }
        } catch (e: Throwable) {
            log.warn("Failed to close SSE MCP transport (session {}): {}", sessionId, e.message)
        }
    }

    companion object {
        /** Query parameter the SDK's SSE transport tells clients to POST with. */
        const val SESSION_ID_PARAM = "sessionId"

        /**
         * A vanished client is noticed on the second write after it left (the first one
         * usually lands in the socket buffer and draws the RST), so cleanup takes up to about
         * two periods. One short comment line per client per period is negligible.
         */
        val DEFAULT_HEARTBEAT_PERIOD: Duration = 15.seconds
    }
}

/**
 * Mount the SSE MCP endpoint (GET stream + POST messages) on this route.
 *
 * Precondition: the application has `install(SSE)`.
 *
 * Keeps the DNS-rebinding guard the SDK's `Route.mcp { }` installed, with the same defaults:
 * a loopback `Host`, and a loopback `Origin` when one is sent. The hosts' own app-level
 * intercepts check only `Host`, and a rebinding page sends a loopback Host with a hostile Origin.
 */
internal fun Route.mountSseMcp(sessions: SseMcpSessions) {
    install(DnsRebindingProtection) {
        allowedHosts = LOOPBACK_HOSTS
        allowedOrigins = LOOPBACK_ORIGINS
    }
    sse { sessions.serve(this) }
    post { sessions.handlePost(call) }
}

/** The SDK's localhost defaults (internal there), restated for [mountSseMcp]. */
private val LOOPBACK_HOSTS = listOf("localhost", "127.0.0.1", "[::1]")
private val LOOPBACK_ORIGINS = listOf("http://localhost", "http://127.0.0.1", "http://[::1]")
