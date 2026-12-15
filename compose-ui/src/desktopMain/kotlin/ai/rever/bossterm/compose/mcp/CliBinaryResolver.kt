package ai.rever.bossterm.compose.mcp

import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Resolves an AI-CLI binary name (`claude`, `codex`, `gemini`, `node`, …) to
 * an absolute path that [ProcessBuilder] can spawn even when the JVM's
 * inherited `PATH` is the bare launchd default.
 *
 * Why this exists: a packaged desktop app launched from Finder/the Dock
 * inherits `PATH=/usr/bin:/bin:/usr/sbin:/sbin` — none of the places these
 * CLIs actually live (`~/.local/bin`, `/opt/homebrew/bin`, …). Every
 * `claude mcp add` shell-out then dies with "CLI not found", the startup
 * auto-reattach silently fails, and the CLI's registered endpoint is left
 * pointing at a stale port until the user manually re-runs the attach from a
 * real terminal. Resolving to an absolute path here makes attach work the
 * same from a packaged app as from `gradlew run`.
 *
 * Resolution order (first executable match wins, result cached per name):
 *  1. The inherited `PATH`, exactly what ProcessBuilder would search.
 *  2. A short list of well-known install dirs (Homebrew, npm/bun/volta
 *     globals, the Claude Code native installer's `~/.local/bin`, …).
 *  3. A best-effort `$SHELL -l -c 'command -v <name>'` login-shell probe,
 *     which picks up PATH exports from the user's shell profile (nvm, asdf,
 *     custom prefixes). Bounded by a 5s timeout.
 *
 * If nothing is found the original name is returned unchanged so the caller
 * hits the existing IOException → clipboard-fallback path.
 *
 * Windows note: GUI apps there inherit the full user PATH from the registry,
 * and PATHEXT handling makes manual probing subtly wrong — so on Windows the
 * name is returned as-is and ProcessBuilder's own lookup applies.
 */
internal object CliBinaryResolver {

    private val log = LoggerFactory.getLogger(CliBinaryResolver::class.java)

    /** Positive results, kept for the process lifetime. */
    private val cache = ConcurrentHashMap<String, String>()

    /**
     * Misses, remembered for [NEGATIVE_CACHE_TTL_NANOS]. A full miss costs a
     * dir scan plus an up-to-5s login-shell probe, and a persisted target
     * whose CLI is genuinely uninstalled retries on every bind (remove + add
     * = two resolutions per attach) — without this, that's the probe cost ×2
     * ×N targets on the IO dispatcher per bind. The TTL is short so a user
     * who installs the CLI and clicks Attach isn't stuck behind a stale miss.
     */
    private val missedAtNanos = ConcurrentHashMap<String, Long>()

    /**
     * In-flight resolutions by binary name: the first caller probes, and
     * concurrent callers for the same name wait on its future instead of each
     * spawning their own up-to-5s login-shell probe. A bind's auto-reattach
     * fan-out hits the same binary from several coroutines at once (remove +
     * add per target), which the TTL caches alone can't collapse — they're
     * only written after the first probe finishes.
     */
    private val inFlight = ConcurrentHashMap<String, CompletableFuture<String>>()

    /** Resolve [binary] using the real process environment. Cached. */
    fun resolve(binary: String): String {
        if (binary.contains('/') || binary.contains('\\')) return binary
        cache[binary]?.let { return it }
        val now = System.nanoTime()
        if (isFreshMiss(binary, now)) return binary
        val mine = CompletableFuture<String>()
        inFlight.putIfAbsent(binary, mine)?.let { winner -> return winner.join() }
        try {
            val resolved = resolveUncached(
                binary = binary,
                pathValue = System.getenv("PATH").orEmpty(),
                extraDirs = wellKnownDirs(System.getProperty("user.home").orEmpty()),
                isWindows = ShellCustomizationUtils.isWindows(),
                loginShellProbe = ::probeLoginShell
            )
            if (resolved != binary) {
                missedAtNanos.remove(binary)
                cache[binary] = resolved
                log.info("Resolved CLI '{}' -> {}", binary, resolved)
            } else {
                missedAtNanos[binary] = now
            }
            mine.complete(resolved)
            return resolved
        } catch (t: Throwable) {
            // Waiters degrade to the bare name (same as a miss); the thrower
            // reports the real failure to its own caller.
            mine.complete(binary)
            throw t
        } finally {
            inFlight.remove(binary)
        }
    }

    /** True while a recorded miss for [binary] is younger than the TTL. */
    internal fun isFreshMiss(binary: String, nowNanos: Long): Boolean {
        val missed = missedAtNanos[binary] ?: return false
        return nowNanos - missed < NEGATIVE_CACHE_TTL_NANOS
    }

    internal fun noteMiss(binary: String, nowNanos: Long) {
        missedAtNanos[binary] = nowNanos
    }

    internal fun clearForTest() {
        cache.clear()
        missedAtNanos.clear()
    }

    /**
     * Pure resolution core, parameterized for tests. Returns [binary]
     * unchanged when no executable is found (or when resolution doesn't
     * apply: absolute/relative paths, Windows).
     */
    internal fun resolveUncached(
        binary: String,
        pathValue: String,
        extraDirs: List<File>,
        isWindows: Boolean,
        loginShellProbe: (String) -> String? = { null }
    ): String {
        // Embedders may already pass an explicit path — honor it untouched.
        if (binary.contains('/') || binary.contains('\\')) return binary
        if (isWindows) return binary

        // The platform separator, not ':' — a literal ':' split would shred
        // Windows entries at the drive colon (D:\foo). Production never gets
        // here on Windows (early return above), but the host-correct split
        // keeps the function honest for tests and future callers.
        val pathDirs = pathValue.split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
        for (dir in pathDirs + extraDirs) {
            val candidate = File(dir, binary)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }

        val fromShell = loginShellProbe(binary)
        if (fromShell != null) {
            val candidate = File(fromShell)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }
        return binary
    }

    /**
     * The `PATH` to give a CLI child spawned by [resolvedHead], or null when the head is not an
     * absolute path (unresolved, or Windows) and the inherited `PATH` should stand.
     *
     * Why: resolving the head only finds the CLI itself. npm-installed CLIs (`codex`, `gemini`,
     * an npm `claude`) are `#!/usr/bin/env node` scripts, so under the bare launchd `PATH` a
     * Finder-launched app inherits, the script starts and then dies with `env: node: No such
     * file or directory` (exit 127) - the attach fails even though the binary was found.
     *
     * The inherited `PATH` is kept whole and in order; directories are only ever appended
     * after it, so nothing the user's `PATH` already provides (their chosen `node`, `python`,
     * `git`) is shadowed. Appended, in order: the head's own directory (where npm, Homebrew,
     * nvm and Volta put `node` beside the CLIs it runs), [interpreterDirs] (computed by the
     * function of the same name), then [extraDirs] (the well-known install dirs). Entries are compared
     * after [File] normalization, so `/opt/homebrew/bin/` and `/opt/homebrew/bin` count once.
     */
    internal fun childPath(
        resolvedHead: String,
        inheritedPath: String,
        interpreterDirs: List<File>,
        extraDirs: List<File>
    ): String? {
        val head = File(resolvedHead)
        if (!head.isAbsolute) return null
        val entries = LinkedHashSet<String>()
        inheritedPath.split(File.pathSeparatorChar).filter { it.isNotBlank() }.forEach { entries.add(File(it).path) }
        (listOfNotNull(head.parentFile) + interpreterDirs + extraDirs).forEach { entries.add(it.path) }
        return entries.joinToString(File.pathSeparator)
    }

    /**
     * The directory holding `node`, when [head] is a Node script (`#!` line naming node) and no
     * executable `node` sits beside it; empty otherwise. Covers a CLI under a custom npm prefix
     * (`~/.npm-global/bin`), bun or pnpm while `node` itself comes from nvm or asdf - there the
     * head's directory alone does not reach an interpreter. [resolveNode] defaults to [resolve],
     * so the lookup shares its PATH / well-known-dir / login-shell search and its caches, and is
     * only paid for Node scripts.
     */
    internal fun interpreterDirs(head: File, resolveNode: () -> String = { resolve("node") }): List<File> {
        if (!head.isAbsolute || !isNodeScript(head)) return emptyList()
        if (head.parentFile?.let { File(it, "node") }?.let { it.isFile && it.canExecute() } == true) return emptyList()
        val node = File(resolveNode())
        return listOfNotNull(node.takeIf { it.isAbsolute }?.parentFile)
    }

    /** True when [file]'s first line is a `#!` line naming node (`#!/usr/bin/env node`, …). */
    internal fun isNodeScript(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val buffer = ByteArray(256)
            val read = input.read(buffer)
            if (read < 2) return@use false
            val firstLine = String(buffer, 0, read, Charsets.UTF_8).lineSequence().first()
            firstLine.startsWith("#!") && "node" in firstLine
        }
    }.getOrDefault(false)

    internal fun wellKnownDirs(home: String): List<File> = listOf(
        // Claude Code's native installer target; also a common pipx/user-local bin.
        "$home/.local/bin",
        // Homebrew (Apple Silicon, then Intel/Linuxbrew).
        "/opt/homebrew/bin",
        "/usr/local/bin",
        "/home/linuxbrew/.linuxbrew/bin",
        // Claude Code's legacy local-install shim.
        "$home/.claude/local",
        // JS toolchain globals (node for the OpenCode config script, npm-installed CLIs).
        "$home/.bun/bin",
        "$home/.npm-global/bin",
        "$home/.volta/bin",
        "$home/.asdf/shims",
        "$home/bin"
    ).map(::File)

    /**
     * Ask the user's login shell where [binary] lives. Login (not interactive)
     * mode: profile files carry the PATH exports we need without the prompt/rc
     * machinery that can hang a headless spawn. Best-effort — any failure or
     * timeout returns null.
     */
    private fun probeLoginShell(binary: String): String? {
        // The names we probe come from the fixed McpAttachTarget command
        // tables, but quote defensively anyway.
        if (!binary.all { it.isLetterOrDigit() || it in "._-" }) return null
        val shell = System.getenv("SHELL")?.takeIf { it.isNotBlank() } ?: "/bin/sh"
        return try {
            val process = ProcessBuilder(shell, "-l", "-c", "command -v $binary")
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process.outputStream.close()
            // Drain stdout on a daemon thread while we wait: a login profile
            // that echoes an MOTD/banner larger than the OS pipe buffer would
            // otherwise block the child on write until the timeout kills it,
            // turning a resolvable binary into a spurious 5s miss. stderr is
            // discarded at the OS level above for the same reason.
            val output = AtomicReference("")
            val drainer = Thread {
                try {
                    output.set(process.inputStream.bufferedReader().readText())
                } catch (_: Throwable) {
                    // ignore: output stays empty
                }
            }.apply {
                isDaemon = true
                name = "cli-resolver-probe-drain"
                start()
            }
            if (!process.waitFor(LOGIN_SHELL_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                log.warn("Login-shell probe for '{}' timed out", binary)
                return null
            }
            drainer.join(1_000)
            if (process.exitValue() != 0) return null
            output.get().lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("/") }
        } catch (t: Throwable) {
            log.debug("Login-shell probe for '{}' failed: {}", binary, t.message)
            null
        }
    }

    private const val LOGIN_SHELL_TIMEOUT_SECONDS = 5L

    /**
     * 60s: keeps sequential re-lookups cheap (a target's remove+add pair,
     * back-to-back binds). Concurrent lookups within one fan-out are
     * collapsed by [inFlight], not this TTL.
     */
    private const val NEGATIVE_CACHE_TTL_NANOS = 60_000_000_000L
}
