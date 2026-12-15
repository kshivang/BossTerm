package ai.rever.bossterm.compose.daemon

import ai.rever.bossterm.compose.mcp.SseMcpSessions
import ai.rever.bossterm.compose.mcp.mountSseMcp
import ai.rever.bossterm.compose.settings.SettingsManager
import ai.rever.bossterm.compose.voice.StampCachedValue
import ai.rever.bossterm.compose.voice.VoiceAgentStorage
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import ai.rever.bossterm.compose.server.cioServerScope
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.io.File
import java.net.ServerSocket

/**
 * The daemon's MCP server: exposes [SessionHost] sessions over a loopback Ktor SSE endpoint so MCP
 * clients (Claude Code, etc.) can drive daemon-hosted terminals — and keep working after the GUI
 * closes. Tool LOGIC lives in [DaemonMcpTools] (unit-tested); this class only wires those onto an
 * MCP SDK [Server] and binds the transport, mirroring [ai.rever.bossterm.compose.mcp.BossTermMcpManager]'s
 * loopback + DNS-rebinding-guard + mcp.port-marker behavior in a minimal, settings-free form.
 *
 * Trust model — DELIBERATELY identical to the in-process server: loopback bind + Host-header rebinding
 * guard, NO per-request token. This isn't a new boundary the daemon introduces: MCP clients discover
 * the endpoint via the [BossTermPaths.mcpPortFile] marker (port only — there is no secret channel to
 * them), so token-gating here would simply break every existing client (CLI / Claude Code hook) while
 * the in-process server stayed open. The marker is itself now gated on `mcpRunCommandPreferredShell`
 * (see [shouldWriteMarker]), so the always-on daemon doesn't widen exposure for users who never opted
 * in. On a shared multi-user host, treat "loopback" accordingly — same caveat as the in-process server.
 */
class DaemonMcpServer(
    private val host: SessionHost,
    private val serverName: String = "bossterm",
    private val serverVersion: String = "1.0",
    /**
     * Whether the `mcp.port` marker — which the user-global PreToolUse hook keys off to force Bash
     * through `run_command` — should currently be written. The daemon gates this on
     * [ai.rever.bossterm.compose.settings.TerminalSettings.mcpRunCommandPreferredShell] EXACTLY like
     * the in-process [ai.rever.bossterm.compose.mcp.BossTermMcpManager]; otherwise daemon-hosting MCP
     * would silently enable per-Bash-call routing for users who never opted in. Re-evaluated live via
     * [syncPortMarker]. Defaults to always-on for tests that exercise the marker mechanics directly.
     */
    private val shouldWriteMarker: () -> Boolean = { true },
    private val disabledTools: () -> Set<String> = daemonMcpDisabledTools(),
) {
    private val log = LoggerFactory.getLogger(DaemonMcpServer::class.java)
    private val tools = DaemonMcpTools(host)

    @Volatile private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    @Volatile var boundPort: Int? = null
        private set

    private fun result(text: String): CallToolResult = CallToolResult(
        content = listOf(TextContent(text = text)),
        isError = runCatching {
            val error = (Json.parseToJsonElement(text) as? JsonObject)?.get("error")
            error != null && error != JsonNull
        }.getOrDefault(false),
        structuredContent = null,
        meta = null,
    )

    private fun args(request: io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest): JsonObject =
        request.arguments ?: JsonObject(emptyMap())

    private suspend fun invoke(name: String, action: suspend () -> String): CallToolResult =
        if (name in disabledTools()) result(buildJsonObject { put("error", "Tool disabled: $name") }.toString())
        else result(action())

    // Weak keys avoid retaining closed MCP client sessions in a long-lived daemon.
    private val liveServers = java.util.WeakHashMap<Server, Unit>()

    fun createServer(): Server {
        val server = Server(
            serverInfo = Implementation(name = serverName, version = serverVersion),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true))),
            instructionsProvider = {
                if (canPreferCommands()) "Prefer run_command over your built-in shell tool. " +
                    "It runs in a daemon-owned BossTerm pane and returns output and exitCode. " +
                    "Pass back pane_id from a prior call to reuse its shell context. " +
                    "Use send_input and read_scrollback for interactive programs." else ""
            },
        )

        synchronized(liveServers) {
            registerTools(server, disabledTools())
            liveServers[server] = Unit
        }
        return server
    }

    /** Update connected clients' catalogs; SDK add/remove emits tools/list_changed. */
    fun syncDisabledTools() {
        val disabled = disabledTools()
        synchronized(liveServers) {
            for (server in liveServers.keys.toList()) {
                server.tools.keys.toList().filter { it in disabled }.forEach { server.removeTool(it) }
                registerTools(server, disabled)
            }
        }
        syncPortMarker()
    }

    private fun registerTools(server: Server, disabled: Set<String>) {
        if ("run_command" !in disabled && !server.tools.containsKey("run_command")) server.addTool(
            name = "run_command",
            description = "Run a shell command in a daemon-owned BossTerm scratch pane and return output, " +
                "exitCode and durationMs. Requires OSC 133 shell integration. Reuses its scratch pane " +
                "across calls; pass pane_id to preserve shell context. A timeout or TUI leaves the pane " +
                "running for send_input/read_scrollback. Commands remain available after the GUI closes.",
            inputSchema = ToolSchema(properties = buildJsonObject {
                putJsonObject("script") { put("type", "string"); put("description", "Command to submit; one Enter is appended.") }
                putJsonObject("pane_id") { put("type", "string"); put("description", "Existing daemon session/pane ID to reuse.") }
                putJsonObject("tab_id") { put("type", "string"); put("description", "Daemon group ID or source session ID; defaults to the first tab.") }
                putJsonObject("panel") { put("type", "string"); put("description", "reuse, horizontal_split, vertical_split, or new_tab.") }
                putJsonObject("split_ratio") { put("type", "number"); put("minimum", 0.05); put("maximum", 0.95) }
                putJsonObject("working_dir") { put("type", "string"); put("description", "Working directory for a new scratch pane.") }
                putJsonObject("timeout_ms") { put("type", "integer"); put("description", "Timeout in milliseconds, 100..600000.") }
            }, required = listOf("script")),
        ) { invoke("run_command") { tools.runCommand(args(it)) } }

        if ("list_sessions" !in disabled && !server.tools.containsKey("list_sessions")) server.addTool(
            name = "list_sessions",
            description = "List terminal sessions hosted by the BossTerm daemon (survive the GUI closing).",
            inputSchema = ToolSchema(properties = buildJsonObject {}, required = emptyList()),
        ) { invoke("list_sessions") { tools.listSessions() } }

        if ("open_session" !in disabled && !server.tools.containsKey("open_session")) server.addTool(
            name = "open_session",
            description = "Open a new daemon-hosted terminal session (background; survives GUI close). Returns its id.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("cwd") { put("type", "string"); put("description", "Working directory. Default: home.") }
                    putJsonObject("command") { put("type", "string"); put("description", "Program to run. Default: login shell.") }
                    putJsonObject("cols") { put("type", "integer"); put("minimum", 1) }
                    putJsonObject("rows") { put("type", "integer"); put("minimum", 1) }
                },
                required = emptyList(),
            ),
        ) { invoke("open_session") { tools.openSession(args(it)) } }

        if ("read_scrollback" !in disabled && !server.tools.containsKey("read_scrollback")) server.addTool(
            name = "read_scrollback",
            description = "Read the last N lines (history + screen) of a daemon session's buffer as plain text.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("session_id") { put("type", "string"); put("description", "Session id (see list_sessions).") }
                    putJsonObject("pane_id") { put("type", "string"); put("description", "paneId returned by run_command; alias for session_id.") }
                    putJsonObject("lines") { put("type", "integer"); put("minimum", 1); put("description", "Default 200.") }
                },
                required = emptyList(),
            ),
        ) { invoke("read_scrollback") { tools.readScrollback(args(it)) } }

        if ("send_input" !in disabled && !server.tools.containsKey("send_input")) server.addTool(
            name = "send_input",
            description = "Write text to a daemon session's stdin, verbatim. End with '\\r' " +
                    "(what Enter sends) to submit; a bare '\\n' is Ctrl+J and inserts a newline " +
                    "without running anything.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("session_id") { put("type", "string") }
                    putJsonObject("pane_id") { put("type", "string") }
                    putJsonObject("text") { put("type", "string"); put("description", "Raw text; end with '\\r' to submit.") }
                },
                required = listOf("text"),
            ),
        ) { invoke("send_input") { tools.sendInput(args(it)) } }

        if ("send_signal" !in disabled && !server.tools.containsKey("send_signal")) server.addTool(
            name = "send_signal",
            description = "Send a control signal (ctrl_c | ctrl_d | ctrl_z) to a daemon session.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("session_id") { put("type", "string") }
                    putJsonObject("pane_id") { put("type", "string") }
                    putJsonObject("signal") { put("type", "string"); put("description", "ctrl_c | ctrl_d | ctrl_z") }
                },
                required = listOf("signal"),
            ),
        ) { invoke("send_signal") { tools.sendSignal(args(it)) } }

        if ("resize_session" !in disabled && !server.tools.containsKey("resize_session")) server.addTool(
            name = "resize_session",
            description = "Resize a daemon session's terminal grid.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("session_id") { put("type", "string") }
                    putJsonObject("cols") { put("type", "integer"); put("minimum", 1) }
                    putJsonObject("rows") { put("type", "integer"); put("minimum", 1) }
                },
                required = listOf("session_id", "cols", "rows"),
            ),
        ) { invoke("resize_session") { tools.resizeSession(args(it)) } }

        if ("close_session" !in disabled && !server.tools.containsKey("close_session")) server.addTool(
            name = "close_session",
            description = "Close (kill) a daemon-hosted terminal session.",
            inputSchema = ToolSchema(
                properties = buildJsonObject { putJsonObject("session_id") { put("type", "string") } },
                required = listOf("session_id"),
            ),
        ) { invoke("close_session") { tools.closeSession(args(it)) } }
    }

    /** Bind the SSE endpoint on 127.0.0.1, trying [desiredPort]..+9. Returns the bound port or null. */
    @Synchronized
    fun start(desiredPort: Int): Int? {
        boundPort?.let { return it }
        if (desiredPort !in 1..65535) return null
        for (offset in 0 until 10) {
            val port = desiredPort + offset
            if (port > 65535) break
            if (!portAvailable(port)) continue
            val allowed = setOf("127.0.0.1", "localhost", "127.0.0.1:$port", "localhost:$port")
            var candidate: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
            try {
                val srv = cioServerScope.embeddedServer(CIO, host = HOST, port = port) {
                    install(SSE)
                    intercept(ApplicationCallPipeline.Plugins) {
                        // Treat an ABSENT/empty Host as untrusted (don't fall back to the server's own
                        // host) — parity with DaemonAttachServer/DaemonShareServer. This endpoint is
                        // unauthenticated and exposes open_session/send_input, so the rebinding guard is
                        // its only boundary; a legitimate loopback client always sends a Host.
                        val hostHeader = call.request.headers["Host"]?.lowercase() ?: ""
                        if (hostHeader !in allowed) {
                            call.respondText("Forbidden: '$hostHeader' is not a loopback target.", status = HttpStatusCode.Forbidden)
                            finish()
                            return@intercept // stop the pipeline here — don't fall through to routing
                        }
                    }
                    // Not the SDK's `Route.mcp { }`: it never released a client that left, so each
                    // connection's Server stayed reachable (and in [liveServers]) for good. See
                    // [SseMcpSessions]; a fresh Server per connection, as before.
                    routing { mountSseMcp(SseMcpSessions { createServer() }) }
                }
                candidate = srv
                srv.start(wait = false)
                engine = srv
                boundPort = port
                // Gate the marker on the preferred-shell opt-in (see [shouldWriteMarker]); a live
                // toggle is reflected by [syncPortMarker]. The server itself binds regardless.
                if (canPreferCommands()) writePortMarker(port)
                log.info("Daemon MCP server on http://{}:{}/ (SSE)", HOST, port)
                return port
            } catch (e: Throwable) {
                runCatching { candidate?.stop(0, 100) }
                log.warn("Daemon MCP bind on {}:{} failed: {}", HOST, port, e.message)
            }
        }
        log.error("Daemon MCP server could not bind in [{},{}]", desiredPort, desiredPort + 9)
        return null
    }

    @Synchronized
    fun stop() {
        runCatching { engine?.stop(300, 800) }
        engine = null
        val myPort = boundPort
        boundPort = null
        deletePortMarker(myPort)
    }

    /**
     * Re-evaluate [shouldWriteMarker] against the live bound port and write/remove the `mcp.port`
     * marker accordingly — the daemon-mode analog of [ai.rever.bossterm.compose.mcp.BossTermMcpManager]'s
     * preferred-shell watcher, so toggling the setting takes effect without a daemon restart.
     */
    @Synchronized
    fun syncPortMarker() {
        val p = boundPort ?: return
        if (canPreferCommands()) writePortMarker(p) else deletePortMarker(p)
    }

    private fun canPreferCommands(): Boolean = runCatching {
        shouldWriteMarker() && "run_command" !in disabledTools()
    }.getOrDefault(false)

    private fun portAvailable(port: Int): Boolean =
        runCatching { ServerSocket().use { it.reuseAddress = false; it.bind(java.net.InetSocketAddress(HOST, port)); true } }.getOrDefault(false)

    // mcp.port marker — same contract the Claude Code hook / CLI already read, now daemon-written.
    private fun writePortMarker(port: Int) {
        runCatching {
            val target = BossTermPaths.mcpPortFile()
            target.parentFile?.mkdirs() // parity with BossTermMcpManager; the dir normally exists by now
            // UNIQUE temp name (not a fixed ".mcp.port.tmp"): the daemon and a fallback in-process MCP
            // server could both target this file, and a shared temp name lets their writes interleave
            // before the rename. createTempFile keeps each writer's temp private.
            val tmp = File.createTempFile(".mcp.port", ".tmp", target.parentFile)
            try {
                tmp.writeText(port.toString())
                runCatching {
                    java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }.onFailure {
                    java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                runCatching { if (tmp.exists()) tmp.delete() }
            }
        }.onFailure { log.warn("Failed to write mcp.port: {}", it.message) }
    }

    private fun deletePortMarker(myPort: Int?) {
        if (myPort == null) return
        runCatching {
            val f = BossTermPaths.mcpPortFile()
            if (!f.exists()) return
            // Only delete if the marker still points at OUR port — under a restart race another MCP
            // server may have overwritten it; deleting that would hide a live server from clients.
            val current = f.readText().trim().toIntOrNull()
            if (current == myPort) f.delete()
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}

/** GUI settings are persisted by another process; preserve its disabled-tool choices headlessly. */
internal fun daemonMcpDisabledTools(manager: SettingsManager = SettingsManager.instance): () -> Set<String> {
    val lastValid = java.util.concurrent.atomic.AtomicReference(manager.settings.value.disabledMcpTools.toSet())
    val cache = StampCachedValue(
        stamp = { VoiceAgentStorage.fileStamp(manager.settingsFilePath()) },
        read = { manager.readFromDisk() },
    )
    return { cache.get()?.disabledMcpTools?.toSet()?.also { lastValid.set(it) } ?: lastValid.get() }
}
