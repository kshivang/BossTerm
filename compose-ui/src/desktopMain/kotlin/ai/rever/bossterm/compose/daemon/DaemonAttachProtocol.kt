package ai.rever.bossterm.compose.daemon

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire protocol for the GUI ↔ daemon **attach** WebSocket — how the thin-client GUI renders and
 * steers daemon-hosted sessions. Loopback + secret-gated (the daemon's control secret), so it skips
 * the E2E/approval handshake the public share protocol needs. Each daemon session is still a flat
 * PTY (a [SessionMeta] entry), but sessions can additionally belong to a group — a split tree of
 * session ids ([GroupList]/[GroupView]/[GroupTreeDto]) the GUI renders as one tab's split layout via
 * `SplitViewState`, so a daemon-hosted split persists/restores the same way a daemon-hosted tab
 * already does. A single-pane group is an ordinary daemon tab.
 *
 * Server→client: [SessionList] (full set on connect/change), [GroupList] (split-tree structure
 * overlay), [Snapshot] (initial styled paint), [Output] (live bytes), [Resized], [Closed].
 * Client→server: [Input], [Open], [Close], [Resize], [SplitPane], [ClosePane], [UpdateSplitRatio].
 *
 * Phase 2 (session sharing in the daemon) adds a share-management lane on this same socket: the GUI
 * starts/stops/approves daemon-hosted public shares ([Client.StartShare]/[Client.StopShare]/
 * [Client.ApproveViewer]/[Client.DenyViewer]/[Client.SetShareRemoteMode]) and observes them via
 * [Server.ShareState]. The daemon owns the actual share server (E2E xterm.js viewer over Ktor), so a
 * share survives the GUI closing; this lane is only the thin GUI control/observation channel.
 */
object DaemonAttachProtocol {
    /**
     * Attach-protocol wire version. Bumped on an incompatible change to the frame set / field
     * semantics. The client sends it as `?v=`; the daemon's attach server checks it in `serve` and
     * refuses a mismatch — so GUI/daemon skew is detected instead of silently mis-rendering (the
     * relaxed [Json.ignoreUnknownKeys] alone can't catch a renamed/re-semantic'd field).
     */
    // v2 adds GroupList/SplitPane/ClosePane/UpdateSplitRatio (daemon-backed split panes) — a new
    // Server sealed-class variant an old client can't deserialize (ignoreUnknownKeys only covers
    // unknown *fields*, not unknown sealed-discriminator values), so the version bump turns that
    // into a clean connect-time reject via the existing ?v= handshake instead of a decode crash.
    // v3 moves Output/Snapshot from JSON text frames to binary websocket frames ([BinaryFrame]) —
    // a v2 client would ignore binary frames entirely and render nothing, so reject at connect.
    // v4 adds atomic CloseGroup and group-scoped share management.
    // v5 adds stable request IDs, spawn options and acknowledgements for embedded clients.
    // v6 distinguishes local runner IDs from surface-scoped session and group IDs.
    // A v5 mirror would miss the prefixed Opened acknowledgement and retain a stale tab.
    const val PROTOCOL_VERSION = 6

    /** Header carrying the daemon control secret on the attach WS handshake (not a ?query= param, so
     *  it doesn't leak into request-line logs / proxies). Shared by the GUI client and the daemon. */
    const val TOKEN_HEADER = "X-BossTerm-Token"

    val json = Json { classDiscriminator = "t"; ignoreUnknownKeys = true; encodeDefaults = true }

    fun encodeServer(m: Server): String = json.encodeToString(Server.serializer(), m)
    fun decodeServer(s: String): Server = json.decodeFromString(Server.serializer(), s)
    fun encodeClient(m: Client): String = json.encodeToString(Client.serializer(), m)
    fun decodeClient(s: String): Client = json.decodeFromString(Client.serializer(), s)

    /**
     * Binary wire framing for the two high-volume server→client messages, [Server.Output] and
     * [Server.Snapshot] (v3). As JSON text frames they paid a string escape of every control
     * character (ESC → the six chars `\u001b`) plus a JSON encode+decode per PTY chunk — pure overhead
     * on the hottest path in the protocol, and terminal output is escape-dense. Binary frames
     * carry the payload as raw UTF-8 instead. Layout (lengths/ints big-endian):
     *
     *     [0]            frame type: [TYPE_OUTPUT] | [TYPE_SNAPSHOT]
     *     [1]            session-id byte length n (session ids are 36-char UUIDs today)
     *     [2 .. 2+n)     session id, UTF-8
     *     Snapshot only: cols (u16), rows (u16)   — grid dims are clamped ≤2000 upstream
     *     [rest]         payload, UTF-8 (always whole graphemes: both producers chunk grapheme-safely)
     *
     * [decode] returns the same [Server.Output]/[Server.Snapshot] types the JSON path used, so
     * client dispatch stays transport-agnostic. Every other message remains a JSON text frame
     * (low-rate, structure-rich — not worth a hand-rolled layout).
     */
    object BinaryFrame {
        const val TYPE_OUTPUT: Byte = 1
        const val TYPE_SNAPSHOT: Byte = 2

        fun encodeOutput(sessionId: String, data: String): ByteArray {
            val id = idBytes(sessionId)
            val payload = data.toByteArray(Charsets.UTF_8)
            val out = ByteArray(2 + id.size + payload.size)
            out[0] = TYPE_OUTPUT
            out[1] = id.size.toByte()
            id.copyInto(out, 2)
            payload.copyInto(out, 2 + id.size)
            return out
        }

        fun encodeSnapshot(sessionId: String, cols: Int, rows: Int, data: String): ByteArray {
            require(cols in 1..2000 && rows in 1..2000) { "invalid snapshot grid: ${cols}x${rows}" }
            val id = idBytes(sessionId)
            val payload = data.toByteArray(Charsets.UTF_8)
            val out = ByteArray(2 + id.size + 4 + payload.size)
            out[0] = TYPE_SNAPSHOT
            out[1] = id.size.toByte()
            id.copyInto(out, 2)
            var p = 2 + id.size
            out[p++] = (cols ushr 8).toByte(); out[p++] = cols.toByte()
            out[p++] = (rows ushr 8).toByte(); out[p++] = rows.toByte()
            payload.copyInto(out, p)
            return out
        }

        /** Decode a binary frame to its [Server] message, or null if malformed / unknown type
         *  (tolerated like an undecodable JSON frame — skipped, not fatal). */
        fun decode(bytes: ByteArray): Server? {
            if (bytes.size < 2) return null
            val idLen = bytes[1].toInt() and 0xFF
            if (idLen == 0) return null
            val idEnd = 2 + idLen
            return when (bytes[0]) {
                TYPE_OUTPUT -> {
                    if (bytes.size < idEnd) return null
                    Server.Output(
                        String(bytes, 2, idLen, Charsets.UTF_8),
                        String(bytes, idEnd, bytes.size - idEnd, Charsets.UTF_8),
                    )
                }
                TYPE_SNAPSHOT -> {
                    if (bytes.size < idEnd + 4) return null
                    val cols = ((bytes[idEnd].toInt() and 0xFF) shl 8) or (bytes[idEnd + 1].toInt() and 0xFF)
                    val rows = ((bytes[idEnd + 2].toInt() and 0xFF) shl 8) or (bytes[idEnd + 3].toInt() and 0xFF)
                    if (cols !in 1..2000 || rows !in 1..2000) return null
                    Server.Snapshot(
                        String(bytes, 2, idLen, Charsets.UTF_8),
                        String(bytes, idEnd + 4, bytes.size - idEnd - 4, Charsets.UTF_8),
                        cols = cols,
                        rows = rows,
                    )
                }
                else -> null
            }
        }

        // The 1-byte id length is deliberate: session ids are 36-char UUIDs (TerminalSessionCore
        // defaults them), so 255 bytes is ~7x headroom. The invariant is enforced here on the
        // encode side only — decode masks the length byte and bounds-checks, so a hostile frame
        // can't overread; only a producer minting a >255-byte id would ever trip this.
        private fun idBytes(sessionId: String): ByteArray =
            sessionId.toByteArray(Charsets.UTF_8).also {
                require(it.size in 1..255) { "session id too long for binary framing: ${it.size} bytes" }
            }
    }

    @Serializable
    data class SessionMeta(val id: String, val title: String, val cwd: String? = null, val cols: Int = 80, val rows: Int = 24)

    /** Scope of a daemon share: every session as tabs, or a single session. */
    object ShareScopeKind {
        const val ALL = "all"
        const val SESSION = "session"
        const val GROUP = "group"
    }

    /**
     * A daemon-hosted share as the GUI sees it (one entry per active share). [scope] is
     * [ShareScopeKind]; [sessionId] is set only for a SESSION-scoped share. [remoteStatus] is one of
     * off|starting|installing|verifying|retrying|active|fellback (mirrors SessionShareManager's
     * RemoteStatus, as a string so the protocol stays decoupled from that enum).
     */
    @Serializable
    data class ShareView(
        val token: String,
        val scope: String = ShareScopeKind.ALL,
        val sessionId: String? = null,
        val url: String,
        val controlUrl: String,
        val secure: Boolean = true,
        val e2eCode: String? = null,
        val viewers: Int = 0,
        val sessionName: String? = null,
        val remoteMode: String = "off",
        val remoteStatus: String = "off",
        val remoteAttempt: Int = 0,
        val remoteMaxAttempts: Int = 0,
        val groupId: String? = null,
    )

    /** A viewer awaiting the host's approval (surfaced to attached GUIs; honors sessionSharingApprovalScope). */
    @Serializable
    data class PendingApproval(
        val token: String,
        val clientId: String,
        val name: String? = null,
        val control: Boolean = false,
    )

    @Serializable
    sealed class Server {
        /** The full set of daemon sessions; sent on connect and whenever it changes. */
        @Serializable @SerialName("sessions")
        data class SessionList(val sessions: List<SessionMeta>) : Server()

        /** The full set of daemon GROUPS (multi-pane windows) + their trees. Sent on connect and on
         *  any group-tree change (split/close/ratio), same full-resend discipline as SessionList.
         *  A plain ungrouped session (none today; every GUI-attach session is grouped) would only
         *  ever arrive via SessionList. Every sessionId in every group's tree also appears in the
         *  latest SessionList. */
        @Serializable @SerialName("groups")
        data class GroupList(val groups: List<GroupView>) : Server()

        /** One-time styled initial paint for a session (scrollback + screen as escapes). */
        @Serializable @SerialName("snapshot")
        data class Snapshot(val id: String, val data: String, val cols: Int, val rows: Int) : Server()

        /** Incremental raw PTY output for a session. */
        @Serializable @SerialName("output")
        data class Output(val id: String, val data: String) : Server()

        /** A session's grid changed (e.g. a TUI resized it). */
        @Serializable @SerialName("resized")
        data class Resized(val id: String, val cols: Int, val rows: Int) : Server()

        /** The requested session exists (or already exited); replay never executes it twice. */
        @Serializable @SerialName("opened")
        data class Opened(val id: String) : Server()

        /** A session exited / was closed. */
        @Serializable @SerialName("closed")
        data class Closed(val id: String) : Server()

        /** Bring the attached GUI's window(s) to the front (menu-bar "Open BossTerm" with a window already open). */
        @Serializable @SerialName("focus")
        data object Focus : Server()

        /**
         * Current daemon-hosted shares + viewers awaiting approval. Sent on connect and whenever a
         * share starts/stops, a viewer connects/leaves, a remote tunnel changes state, or an approval
         * is requested/resolved. The GUI's daemon share UI binds to this.
         */
        @Serializable @SerialName("shareState")
        data class ShareState(
            val shares: List<ShareView> = emptyList(),
            val pending: List<PendingApproval> = emptyList(),
        ) : Server()

        /**
         * The daemon's MCP server state: [port] is the bound loopback port, or null when MCP is off.
         * Broadcast to attached GUIs after a live [Client.SetMcpEnabled] so the MCP status indicator
         * reflects reality (the GUI's in-process manager isn't running in daemon mode).
         */
        @Serializable @SerialName("mcpState")
        data class McpState(val port: Int? = null) : Server()
    }

    @Serializable
    sealed class Client {
        /** Keystrokes / paste for a session. */
        @Serializable @SerialName("input")
        data class Input(val id: String, val data: String) : Client()

        /** Open a new daemon session; the daemon assigns the id and announces it via SessionList. */
        @Serializable @SerialName("open")
        data class Open(
            val cwd: String? = null, val cols: Int = 80, val rows: Int = 24,
            val id: String? = null, val command: String? = null,
            val arguments: List<String> = emptyList(), val initialCommand: String? = null,
            val requestId: String? = null,
        ) : Client()

        /** Close (kill) a session. */
        @Serializable @SerialName("close")
        data class Close(val id: String) : Client()

        /** Resize a session's grid (the GUI's auto-fit drives this). */
        @Serializable @SerialName("resize")
        data class Resize(val id: String, val cols: Int, val rows: Int) : Client()

        /**
         * Start (or update) a daemon-hosted public share. [scope] is [ShareScopeKind]; [sessionId] is
         * required for SESSION scope. [remoteMode] optionally sets the tunnel mode (off|serve|funnel|
         * cloudflare) at creation. The daemon replies asynchronously via [Server.ShareState].
         */
        @Serializable @SerialName("startShare")
        data class StartShare(
            val scope: String = ShareScopeKind.ALL,
            val sessionId: String? = null,
            val remoteMode: String? = null,
            val groupId: String? = null,
        ) : Client()

        /** Stop a daemon-hosted share (kills its tunnel; frees the port if it was the last share). */
        @Serializable @SerialName("stopShare")
        data class StopShare(val token: String) : Client()

        /** Change a share's remote-access mode (off|serve|funnel|cloudflare) — mints a fresh link. */
        @Serializable @SerialName("setShareRemoteMode")
        data class SetShareRemoteMode(val token: String, val mode: String) : Client()

        /** Set the viewer-facing name of a share (defaults to the host's username). */
        @Serializable @SerialName("setShareName")
        data class SetShareName(val token: String, val name: String) : Client()

        /** Approve a pending viewer (grants a 24h rolling access key); [control] also grants typing. */
        @Serializable @SerialName("approveViewer")
        data class ApproveViewer(val token: String, val clientId: String, val control: Boolean = false) : Client()

        /** Deny a pending viewer. */
        @Serializable @SerialName("denyViewer")
        data class DenyViewer(val token: String, val clientId: String) : Client()

        /**
         * Turn the daemon's MCP server on/off live — the GUI's MCP settings toggle in daemon mode,
         * where the in-process manager isn't running. The daemon replies by broadcasting
         * [Server.McpState] with the resulting port (or null when off).
         */
        @Serializable @SerialName("setMcpEnabled")
        data class SetMcpEnabled(val enabled: Boolean) : Client()

        /** Split the pane currently hosting [sessionId] (must belong to some group). [orientation]
         *  is "v" | "h"; [cwd] null inherits the split pane's cwd. The daemon creates the new
         *  session and grafts it into that group's tree, then broadcasts updated SessionList +
         *  GroupList. Fire-and-forget, same state-resync-confirms pattern as [Open]/[Close]. */
        @Serializable @SerialName("splitPane")
        data class SplitPane(
            val sessionId: String,
            val orientation: String, // "v" | "h"
            val cwd: String? = null,
            val ratio: Float = 0.5f,
            val id: String? = null,
            val initialCommand: String? = null,
        ) : Client()

        /** Close one pane's session, collapsing its group's tree if it has siblings (vs. closing
         *  the whole group/session if it's the last pane). Supersedes [Close] for anything that
         *  might be grouped — the daemon looks up group membership itself. */
        @Serializable @SerialName("closePane")
        data class ClosePane(val sessionId: String) : Client()

        /** Atomically close every pane belonging to a daemon group. */
        @Serializable @SerialName("closeGroup")
        data class CloseGroup(val groupId: String) : Client()

        /** Divider-drag ratio update for a split within a group's tree (sent on drag commit, not
         *  per-pixel, to keep the wire quiet during a live drag). */
        @Serializable @SerialName("updateSplitRatio")
        data class UpdateSplitRatio(val groupId: String, val splitId: String, val ratio: Float) : Client()
    }
}

/** One daemon group's split tree (a "window" the GUI renders as a tab with its own split layout;
 *  a single-pane group is an ordinary daemon tab). Top-level (not nested in [DaemonAttachProtocol])
 *  so [SessionHost] and [SessionGroup.kt]'s `toDto()` can reference it without qualification. */
@Serializable
data class GroupView(val groupId: String, val tree: GroupTreeDto)

/** Wire-serializable split tree — the twin of the daemon-internal [GroupNode], with session ids as
 *  leaves. Single `Split(dir)` shape (not separate Vertical/Horizontal classes) to match the
 *  existing [ai.rever.bossterm.compose.share.ShareProtocol] `PaneTreeNode` convention already used
 *  for browser-share. */
@Serializable
sealed class GroupTreeDto {
    @Serializable @SerialName("pane")
    data class Pane(val paneId: String, val sessionId: String) : GroupTreeDto()

    @Serializable @SerialName("split")
    data class Split(
        val id: String,
        val dir: String, // "v" | "h"
        val ratio: Float,
        val a: GroupTreeDto,
        val b: GroupTreeDto,
    ) : GroupTreeDto()
}
