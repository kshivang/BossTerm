package ai.rever.bossterm.compose.daemon

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import ai.rever.bossterm.compose.server.cioServerScope
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
import org.slf4j.LoggerFactory
import java.security.MessageDigest

/**
 * Serves the daemon's [SessionHost] sessions to attached GUI clients over a loopback WebSocket,
 * so the GUI can render and steer daemon-hosted terminals as if they were local. Each GUI mirrors
 * a session as a tab (`TabController.createRemoteSession`) fed by [DaemonAttachProtocol.Server.Output].
 *
 * Loopback + secret-gated (the daemon's control secret, presented in an authenticated header), so no E2E/approval
 * is needed — that's only for untrusted remote viewers ([ai.rever.bossterm.compose.share.MirrorShare]).
 * Output is pushed via each session's raw-output tap into a per-connection bounded drop-oldest
 * outbox, so a stalled GUI never blocks the PTY; a drop schedules a healing re-snapshot of the
 * affected session. Output/Snapshot travel as binary frames (raw UTF-8, no JSON escaping — see
 * [DaemonAttachProtocol.BinaryFrame]); everything else is JSON text.
 */
class DaemonAttachServer(
    private val host: SessionHost,
    private val secret: String,
    /** When sharing is enabled, the daemon's public-share server — the GUI starts/stops/approves
     *  shares over this attach socket and observes them via [DaemonAttachProtocol.Server.ShareState]. */
    private val shareServer: DaemonShareServer? = null,
    /** Starts/stops the daemon's MCP server live (GUI MCP toggle); returns the bound port or null. */
    private val setMcpEnabled: ((Boolean) -> Int?)? = null,
    private val activateGui: (Long) -> Unit = DaemonLauncher::activatePid,
) {
    private val log = LoggerFactory.getLogger(DaemonAttachServer::class.java)

    @Volatile private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    @Volatile var boundPort: Int = -1
        private set

    // Attached GUIs: a push channel (for the Focus message) + the GUI's OS pid (for activation).
    private class Client(val pid: Long?, val send: (DaemonAttachProtocol.Server) -> Unit)
    private val clients = java.util.concurrent.CopyOnWriteArrayList<Client>()
    private val guiClients = java.util.concurrent.CopyOnWriteArrayList<Client>()

    /** Number of currently-attached GUI clients (diagnostics + tests assert this drops on disconnect). */
    val clientCount: Int get() = clients.size
    /** App-lifetime registrations stay connected when there are no terminal windows. */
    val guiClientCount: Int get() = guiClients.size

    /**
     * Bring attached GUIs forward. Sends a Focus message (the GUI tries alwaysOnTop — no permission)
     * AND, on macOS, activates the GUI process by pid via [DaemonLauncher.activatePid] (a background
     * app can't self-activate on modern macOS, but the daemon activating *another* process works —
     * may prompt for Accessibility once). Returns the number of attached clients.
     */
    fun focusClients(): Int {
        // ApplicationWindowLifecycle decides whether to restore a window or create one. A
        // window-only Focus cannot reopen an app whose last terminal mirror was disposed.
        val targets = guiClients.toList().ifEmpty { clients.toList() }
        targets.forEach { c ->
            runCatching { c.send(DaemonAttachProtocol.Server.Focus) }
            c.pid?.let { activateGui(it) }
        }
        return targets.size
    }

    /** Push the daemon's MCP state (bound port, or null = off) to every attached GUI. */
    private fun broadcastMcpState(port: Int?) {
        val msg = DaemonAttachProtocol.Server.McpState(port)
        clients.forEach { c -> runCatching { c.send(msg) } }
    }

    /** Bind on loopback, trying [desiredPort]..+9. Returns the bound port or -1. */
    @Synchronized
    fun start(desiredPort: Int = ai.rever.bossterm.compose.mcp.StandalonePorts.ATTACH): Int {
        if (engine != null) return boundPort
        if (desiredPort !in 0..65535) {
            log.error("attach: invalid port {}", desiredPort)
            return -1
        }
        // Refuse to start without a real secret — constantTimeEquals("", "") is true, so an empty
        // secret would accept every (token-less) client. Not reachable today (secret is 32-byte
        // SecureRandom), but fail loud rather than serve unauthenticated.
        if (secret.isEmpty()) {
            log.error("attach: refusing to start with an empty secret")
            return -1
        }
        for (offset in 0 until if (desiredPort == 0) 1 else 10) {
            val port = desiredPort + offset
            if (port > 65535) break
            val srv = cioServerScope.embeddedServer(CIO, host = HOST, port = port) {
                install(WebSockets)
                routing { webSocket("/attach") { serve(this) } }
            }
            try {
                // Bind directly. A separate non-reusing probe rejects sockets in TIME_WAIT
                // on macOS, and selecting a free port before binding races other listeners.
                srv.start(wait = false)
                val actualPort = runBlocking { withTimeout(5000) { srv.engine.resolvedConnectors().first().port } }
                engine = srv
                boundPort = actualPort
                log.info("Daemon attach server on ws://{}:{}/attach", HOST, actualPort)
                return actualPort
            } catch (e: Throwable) {
                runCatching { srv.stop(0, 0) }
                log.warn("attach bind {}:{} failed: {}", HOST, port, e.message)
            }
        }
        log.error("Daemon attach server could not bind in [{},{}]", desiredPort, desiredPort + 9)
        return -1
    }

    @Synchronized
    fun stop() {
        runCatching { engine?.stop(200, 600) }
        engine = null
        boundPort = -1
    }

    @OptIn(FlowPreview::class) // Flow.debounce (stable behavior; still annotated preview in this version)
    private suspend fun serve(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) {
        // DNS-rebinding defense (parity with the MCP server): only accept Host headers naming a
        // loopback target, so a browser pointed at a name resolving to 127.0.0.1 can't connect. A
        // legitimate WS client always sends a loopback Host, so treat an absent/empty Host as untrusted.
        val hostHeader = (ws.call.request.headers["Host"] ?: "").substringBefore(':').lowercase()
        if (hostHeader != "127.0.0.1" && hostHeader != "localhost") {
            log.warn("attach: rejected connection with non-loopback Host '{}'", hostHeader)
            runCatching { ws.close() }
            return
        }
        // Secret presented via a header (not a ?query= param) so it doesn't leak into request-line
        // logging / proxies / the daemon's redirected stdout. Loopback-only either way.
        val presented = ws.call.request.headers[DaemonAttachProtocol.TOKEN_HEADER] ?: ""
        if (!constantTimeEquals(presented, secret)) {
            log.warn("attach: rejected connection with bad token")
            runCatching { ws.close() }
            return
        }
        // Attach-protocol skew check: a client sends ?v=<version>. A mismatched version means the GUI and daemon disagree on the wire shape — refuse
        // rather than silently mis-render (the control channel has its own HELLO version handshake).
        // Unversioned diagnostic clients are accepted; shipped GUIs always provide their version.
        val attachVer = ws.call.request.queryParameters["v"]
        if (attachVer != null && attachVer != DaemonAttachProtocol.PROTOCOL_VERSION.toString()) {
            log.warn("attach: rejected connection with incompatible protocol v{} (want {})", attachVer, DaemonAttachProtocol.PROTOCOL_VERSION)
            runCatching { ws.close() }
            return
        }

        if (ws.call.request.queryParameters["lifecycle"] == "1") {
            serveGui(ws)
            return
        }

        // Per-connection outbox: taps + layout pushes enqueue; this coroutine drains to the socket.
        // Two lanes — control frames (snapshot/list/closed/resized/shareState) are guaranteed; only
        // incremental Output is droppable under back-pressure (healed by a re-snapshot, see below).
        val outbox = FrameOutbox()
        // sessionId → its output tap + size-collector job. Mutated from BOTH the incoming-frame
        // coroutine and the SessionHost change listener (arbitrary threads), so guarded by [lock].
        val attachments = HashMap<String, Attachment>()
        val lock = Any()
        // Set under [lock] in the finally. removeChangeListener (CopyOnWriteArrayList.remove) does NOT
        // wait for an in-flight resync already dispatched on the notify thread; without this flag that
        // late resync could beginLocked() again AFTER teardown, re-registering an output tap (which
        // fires forever capturing the dead connection's send) with no pairing endLocked.
        var closed = false

        // First-line guard for binary framing's 1-byte id length: a session id that can't fit
        // (impossible for today's 36-char UUIDs) is rejected HERE, loudly, instead of encode's
        // require() throwing later inside the writer coroutine, where it reads as a bare
        // connection drop. Cheap char-length check only — the exact UTF-8 count is encode's job.
        fun idFitsBinaryFrame(id: String): Boolean =
            (id.toByteArray(Charsets.UTF_8).size in 1..255).also { if (!it) log.error("session id too long for binary framing ({} chars); frame dropped", id.length) }

        fun send(m: DaemonAttachProtocol.Server) {
            when (m) {
                // Only incremental Output rides the droppable lane; every other frame is guaranteed.
                // Output + Snapshot travel as binary frames (v3): raw UTF-8 payload, no JSON
                // string-escaping of an escape-dense stream on the hot path.
                is DaemonAttachProtocol.Server.Output ->
                    if (idFitsBinaryFrame(m.id)) outbox.sendOutput(m.id, m.data)
                is DaemonAttachProtocol.Server.Resized ->
                    outbox.sendOrderedControl(m.id, FrameOutbox.Frame.Text(DaemonAttachProtocol.encodeServer(m)))
                is DaemonAttachProtocol.Server.Snapshot ->
                    if (idFitsBinaryFrame(m.id)) outbox.sendSnapshot(m.id, FrameOutbox.Frame.Binary(
                        DaemonAttachProtocol.BinaryFrame.encodeSnapshot(m.id, m.cols, m.rows, m.data),
                    ))
                else -> outbox.sendControl(FrameOutbox.Frame.Text(DaemonAttachProtocol.encodeServer(m)))
            }
        }
        val client = Client(ws.call.request.queryParameters["pid"]?.toLongOrNull(), { send(it) })
        clients.add(client)

        fun sessionList(): DaemonAttachProtocol.Server.SessionList =
            DaemonAttachProtocol.Server.SessionList(host.list().map { info ->
                val sz = host.get(info.id)?.display?.termSizeFlow?.value
                DaemonAttachProtocol.SessionMeta(info.id, info.title, info.cwd, sz?.columns ?: 80, sz?.rows ?: 24)
            })

        fun groupList(): DaemonAttachProtocol.Server.GroupList =
            DaemonAttachProtocol.Server.GroupList(host.listGroups().map { GroupView(it.groupId, it.tree) })

        // Attach output tap + size collector + send the initial snapshot. Caller holds [lock].
        fun beginLocked(core: TerminalSessionCore) {
            if (attachments.containsKey(core.id)) return
            val tap: (String) -> Unit = { data -> send(DaemonAttachProtocol.Server.Output(core.id, data)) }
            val sizeTap: (Int, Int) -> Unit = { cols, rows -> send(DaemonAttachProtocol.Server.Resized(core.id, cols, rows)) }
            try {
                core.attachOutputListener(tap) {
                    // Purge inside the parsed-output lock: an in-flight callback from a just-
                    // removed listener can finish before this capture, but never after it.
                    outbox.dropQueuedOutput(core.id)
                    val cols = core.textBuffer.width
                    val rows = core.textBuffer.height
                    send(DaemonAttachProtocol.Server.Snapshot(
                        core.id,
                        DaemonTerminalSnapshot.encode(core),
                        cols, rows,
                    ))
                    // Register under the same lock as the baseline; resizes are ordered with
                    // parsed bytes, rather than observed later from an asynchronous StateFlow.
                    core.addResizeListener(sizeTap)
                }
                // Push an updated SessionList when this session's cwd or title changes (OSC 7 / OSC 0,2),
                // so the attached client's tab name + secondary cwd update live. drop(1) skips the
                // initial combined emit already conveyed by the SessionList/Snapshot above.
                val metaJob = ws.launch {
                    combine(core.workingDirectory, core.iconTitle) { cwd, title -> cwd to title }
                        .drop(1)
                        // Debounce: a TUI that sets its title to the running command (shells, vim, htop,
                        // progress spinners) churns this rapidly, and each emit rebuilds the WHOLE session
                        // list + per-session sizes and pushes it on the control lane. Coalesce bursts so we
                        // send at most one refresh per quiet window instead of flooding control (see #4).
                        .debounce(META_DEBOUNCE_MS)
                        .collect { send(sessionList()) }
                }
                attachments[core.id] = Attachment(core, tap, sizeTap, listOf(metaJob))
            } catch (e: Throwable) {
                core.removeRawOutputListener(tap)
                core.removeResizeListener(sizeTap)
                log.warn("beginLocked({}) failed before recording the attachment: {}", core.id, e.message)
                // Reconnect retries the atomic baseline once an incomplete escape finishes.
                outbox.close()
            }
        }

        // Detach a session's tap + collector jobs. Caller holds [lock].
        fun endLocked(id: String) {
            attachments.remove(id)?.let { a ->
                // Remove the tap from the core DIRECTLY — host.get(id) is already null once a session
                // has exited and been reaped, which would otherwise skip the removal.
                a.core.removeRawOutputListener(a.tap)
                a.core.removeResizeListener(a.sizeTap)
                a.jobs.forEach { it.cancel() }
            }
        }

        // Re-sync the client's session set to the host's: announce the list, begin new ones,
        // close vanished ones.
        fun resync() {
            // All sends for one resync happen under the lock so concurrent resyncs (WS coroutine vs
            // SessionHost.notifyChanged from an exit/control thread) can't interleave their
            // SessionList/Snapshot/Closed frames.
            synchronized(lock) {
                if (closed) return // connection torn down — don't re-attach taps/jobs after endLocked
                send(sessionList())
                send(groupList())
                val liveIds = host.list().map { it.id }.toSet()
                (attachments.keys - liveIds).toList().forEach { id ->
                    endLocked(id)
                    send(DaemonAttachProtocol.Server.Closed(id))
                }
                host.list().forEach { info -> host.get(info.id)?.let { beginLocked(it) } }
            }
        }

        // Heal a mirror whose incremental output was evicted under back-pressure: without this, a
        // drop silently corrupts the client's render of that session until the socket reconnects
        // (resync() no-ops for already-attached sessions). Re-snapshot the affected session (end +
        // begin) after a short quiet delay; one pending heal per session bounds a sustained flood
        // to a re-snapshot per delay window, and the last drop always schedules a final heal.
        // Wired BEFORE the change listener below and the initial resync(), so no tap can produce a
        // drop that goes unreported.
        val resnapshotPending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        outbox.onOutputDropped = { sid ->
            if (resnapshotPending.add(sid)) {
                ws.launch {
                    kotlinx.coroutines.delay(RESNAPSHOT_DELAY_MS)
                    resnapshotPending.remove(sid) // before healing: drops during the heal re-arm it
                    synchronized(lock) {
                        if (!closed) {
                            endLocked(sid)
                            // Tap is detached — purge the session's still-queued output so the fresh
                            // snapshot (priority control lane) isn't followed by older chunks it
                            // already contains, replaying as duplicates below the repaint.
                            outbox.dropQueuedOutput(sid)
                            host.get(sid)?.let { beginLocked(it) }
                        }
                    }
                }
            }
        }

        val onChange: () -> Unit = { resync() }
        host.addChangeListener(onChange)

        // Drain outbox to the socket (control frames first, then coalesced output).
        val writer = ws.launch {
            try {
                outbox.drainTo { f ->
                    when (f) {
                        is FrameOutbox.Frame.Text -> ws.send(Frame.Text(f.text))
                        is FrameOutbox.Frame.Binary -> ws.send(Frame.Binary(true, f.bytes))
                        is FrameOutbox.Frame.Output -> ws.send(Frame.Binary(
                            true, DaemonAttachProtocol.BinaryFrame.encodeOutput(f.sessionId, f.data),
                        ))
                    }
                }
            } catch (e: Exception) {
                // Socket teardown lands here routinely (debug), but so would an encode failure —
                // don't let a real bug read as a bare connection drop.
                if (e !is kotlinx.coroutines.CancellationException) log.debug("attach writer ended: {}", e.toString())
            }
            // drainTo returns when the outbox closes — including the control-lane-saturation hard close
            // for a read-wedged client. Closing the socket here unblocks the `for (frame in incoming)`
            // loop below so serve()'s finally runs the cleanup promptly, instead of the client + taps +
            // change-listener lingering until the socket-level timeout.
            runCatching { ws.close() }
        }

        // Forward daemon-share state to this GUI (Phase 2): the StateFlow emits the current value
        // immediately (initial paint) and every change (share start/stop, viewer join/leave, remote
        // status, pending approvals). No-op when sharing is disabled (shareServer == null).
        val shareJob = shareServer?.let { ss ->
            ws.launch {
                ss.state.collect { snap ->
                    send(DaemonAttachProtocol.Server.ShareState(snap.shares, snap.pending))
                }
            }
        }

        try {
            resync() // initial paint
            for (frame in ws.incoming) {
                if (frame !is Frame.Text) continue
                val msg = runCatching { DaemonAttachProtocol.decodeClient(frame.readText()) }.getOrNull() ?: continue
                try {
                when (msg) {
                    is DaemonAttachProtocol.Client.Input -> host.get(msg.id)?.writeInput(msg.data)
                    is DaemonAttachProtocol.Client.Resize -> host.get(msg.id)?.resize(msg.cols, msg.rows)
                    // openWindow() additionally registers a fresh single-pane group — every
                    // GUI-attach session is grouped, even alone, so reconcile logic never needs a
                    // grouped-vs-flat distinction. Return value (sessionId, groupId) was already
                    // discarded for openSession() too; the GUI learns the result via SessionList/
                    // GroupList, not a reply.
                    is DaemonAttachProtocol.Client.Open -> {
                        val (id, _) = host.openWindow(cwd = msg.cwd, cols = msg.cols, rows = msg.rows,
                            command = msg.command, arguments = msg.arguments,
                            initialCommand = msg.initialCommand ?: if (msg.command == null && msg.arguments.isEmpty()) host.defaultInitialCommand() else null,
                            requestedId = msg.id, requestId = msg.requestId)
                        send(DaemonAttachProtocol.Server.Opened(id))
                        resync()
                        if (host.get(id) == null) send(DaemonAttachProtocol.Server.Closed(id))
                    }
                    is DaemonAttachProtocol.Client.Close -> host.closeSession(msg.id)
                    is DaemonAttachProtocol.Client.SplitPane -> {
                        val id = host.splitPane(
                            sessionId = msg.sessionId,
                            orientation = if (msg.orientation == "h") SplitOrientation.HORIZONTAL else SplitOrientation.VERTICAL,
                            cwd = msg.cwd, ratio = msg.ratio, requestedId = msg.id, initialCommand = msg.initialCommand,
                        )
                        msg.id?.let { localId ->
                            val pane = host.sessionIdFor(localId)
                            send(DaemonAttachProtocol.Server.Opened(pane))
                            resync()
                            if (id == null || host.get(pane) == null) send(DaemonAttachProtocol.Server.Closed(pane))
                        }
                    }
                    is DaemonAttachProtocol.Client.ClosePane -> host.closeGroupedSession(msg.sessionId)
                    is DaemonAttachProtocol.Client.CloseGroup -> host.closeGroup(msg.groupId)
                    is DaemonAttachProtocol.Client.UpdateSplitRatio -> host.updateSplitRatio(msg.groupId, msg.splitId, msg.ratio)
                    // Phase 2 share management — delegate to the daemon's public-share server (no-op
                    // if sharing is disabled). startShare is non-blocking; results arrive via ShareState.
                    is DaemonAttachProtocol.Client.StartShare -> {
                        // Only ALL may span hosts. Check scoped targets on this attach endpoint
                        // before handing them to the pool-wide sharing server.
                        val local = when (msg.scope) {
                            DaemonAttachProtocol.ShareScopeKind.SESSION -> msg.sessionId?.let(host::get) != null
                            DaemonAttachProtocol.ShareScopeKind.GROUP -> host.listGroups().any { it.groupId == msg.groupId }
                            else -> msg.scope == DaemonAttachProtocol.ShareScopeKind.ALL
                        }
                        if (local) shareServer?.startShare(msg.scope, msg.sessionId, msg.remoteMode, msg.groupId)
                    }
                    is DaemonAttachProtocol.Client.StopShare -> shareServer?.stopShare(msg.token)
                    is DaemonAttachProtocol.Client.SetShareRemoteMode -> shareServer?.setRemoteMode(msg.token, msg.mode)
                    is DaemonAttachProtocol.Client.SetShareName -> shareServer?.setName(msg.token, msg.name)
                    is DaemonAttachProtocol.Client.ApproveViewer -> shareServer?.approveViewer(msg.token, msg.clientId, msg.control)
                    is DaemonAttachProtocol.Client.DenyViewer -> shareServer?.denyViewer(msg.token, msg.clientId)
                    // Live MCP enable/disable from the GUI's settings toggle; broadcast the new state
                    // so every attached GUI's MCP indicator updates (no-op if no controller wired).
                    is DaemonAttachProtocol.Client.SetMcpEnabled ->
                        setMcpEnabled?.let { broadcastMcpState(it.invoke(msg.enabled)) }
                }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("attach request {} failed: {}", msg::class.simpleName, e.message)
                }
            }
        } catch (e: Exception) {
            log.debug("attach connection ended: {}", e.message)
        } finally {
            clients.remove(client)
            shareJob?.cancel()
            host.removeChangeListener(onChange)
            // Flip `closed` and tear down under the same lock resync() takes, so a resync already
            // dispatched on the notify thread either ran fully before this (its taps get ended here)
            // or sees `closed` and no-ops — it can never re-attach after teardown.
            synchronized(lock) {
                closed = true
                attachments.keys.toList().forEach { endLocked(it) }
            }
            outbox.close()
            writer.cancel()
        }
    }

    /** Activation-only registration: no PTY taps, models, sharing state, or window ownership. */
    private suspend fun serveGui(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) {
        val messages = Channel<DaemonAttachProtocol.Server>(Channel.CONFLATED)
        val gui = Client(ws.call.request.queryParameters["pid"]?.toLongOrNull()) { messages.trySend(it) }
        guiClients.add(gui)
        val writer = ws.launch {
            try {
                for (message in messages) ws.send(Frame.Text(DaemonAttachProtocol.encodeServer(message)))
            } finally { runCatching { ws.close() } }
        }
        try {
            // The activation channel is server-to-GUI only. Drain incoming close frames.
            for (frame in ws.incoming) { if (frame is Frame.Close) break }
        } finally {
            guiClients.remove(gui)
            messages.close()
            writer.cancel()
        }
    }

    /** Per-connection, per-session attachment: the core, its output tap + collector jobs (size, meta). */
    private class Attachment(val core: TerminalSessionCore, val tap: (String) -> Unit, val sizeTap: (Int, Int) -> Unit, val jobs: List<kotlinx.coroutines.Job>)

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private companion object {
        const val HOST = "127.0.0.1"
        /** Quiet window for coalescing title/cwd-driven session-list refreshes (ms). */
        const val META_DEBOUNCE_MS = 200L
        /** Delay before re-snapshotting a session whose output was dropped under back-pressure —
         *  long enough to coalesce a burst of drops into one heal, short enough to feel instant. */
        const val RESNAPSHOT_DELAY_MS = 500L
    }
}
