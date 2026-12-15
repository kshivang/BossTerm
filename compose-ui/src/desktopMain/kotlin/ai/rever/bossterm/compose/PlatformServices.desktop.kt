package ai.rever.bossterm.compose

import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Desktop platform services implementation.
 * Track 6 will provide full implementation.
 */
actual fun getPlatformServices(): PlatformServices = DesktopPlatformServices()

class DesktopPlatformServices : PlatformServices {
    private val clipboardService = DesktopClipboardService()
    private val fileSystemService = DesktopFileSystemService()
    private val processService = DesktopProcessService()
    private val platformInfo = DesktopPlatformInfo()
    private val browserService = DesktopBrowserService()
    private val notificationService = DesktopNotificationService()

    override fun getClipboardService() = clipboardService
    override fun getFileSystemService() = fileSystemService
    override fun getProcessService() = processService
    override fun getPlatformInfo() = platformInfo
    override fun getBrowserService() = browserService
    override fun getNotificationService() = notificationService
}

class DesktopClipboardService : PlatformServices.ClipboardService {
    override suspend fun copyText(text: String): Boolean {
        return try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun pasteText(): String? {
        return try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.getData(DataFlavor.stringFlavor) as? String
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun hasText(): Boolean {
        return try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)
        } catch (e: Exception) {
            false
        }
    }
}

class DesktopFileSystemService : PlatformServices.FileSystemService {
    override suspend fun fileExists(path: String): Boolean {
        // TODO: Track 6 - Implement file operations
        return java.io.File(path).exists()
    }

    override suspend fun readTextFile(path: String): String? {
        // TODO: Track 6 - Implement file reading
        return try {
            java.io.File(path).readText()
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun writeTextFile(path: String, content: String): Boolean {
        // TODO: Track 6 - Implement file writing
        return try {
            java.io.File(path).writeText(content)
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun getUserHomeDirectory(): String = System.getProperty("user.home")

    override fun getTempDirectory(): String = System.getProperty("java.io.tmpdir")
}

/**
 * @param startPty how a pty is actually started. Injectable for ONE reason: the failure this
 *   class's error handling exists for is a `LinkageError` from a closed plugin classloader, and
 *   there is no way to provoke one through the real `PtyProcessBuilder`. Without a seam here the
 *   Throwable-vs-Exception distinction below is untestable, and an untested catch clause is how it
 *   came to be `catch (e: Exception)` in the first place - which does not catch an Error.
 */
class DesktopProcessService(
    private val startPty: (
        command: Array<String>,
        config: PlatformServices.ProcessService.ProcessConfig,
        isWindows: Boolean,
    ) -> com.pty4j.PtyProcess = { command, config, isWindows ->
        com.pty4j.PtyProcessBuilder()
            .setCommand(command)
            .setEnvironment(config.environment)
            .setDirectory(config.workingDirectory ?: System.getProperty("user.home"))
            .setConsole(false) // Don't attach to parent console
            .setWindowsAnsiColorEnabled(isWindows) // Enable ANSI colors on Windows
            .setUseWinConPty(isWindows) // Use Windows ConPTY for better compatibility
            .start()
    },
) : PlatformServices.ProcessService {
    override suspend fun spawnProcess(config: PlatformServices.ProcessService.ProcessConfig): PlatformServices.ProcessService.ProcessHandle? {
        // Do not start a process for a session that has already been cancelled.
        //
        // Cancellation is cooperative and `PtyProcessBuilder.start()` is a blocking JNI chain with
        // no suspension point, so a coroutine already inside it never notices. Session init does
        // real work before this line - environment assembly, shell-integration injection - which is
        // exactly the span during which a tab can be disposed. Checking here narrows the window
        // from all of that to the gap between this line and the next.
        //
        // It matters because of where a late spawn ends up. When BossTerm runs inside the
        // terminal-tab plugin, disposal is followed by the plugin's classloader being closed, and a
        // spawn that arrives after it produced:
        //
        //   ClassNotFoundException: Plugin classloader for '...terminaltab' is UNLOADED; refusing
        //   to resolve 'com.pty4j.util.PtyUtil' against the host classloader.
        //
        // from `PtyHelpers.<clinit>` - the first pty spawn in that classloader happening during its
        // teardown.
        currentCoroutineContext().ensureActive()
        return try {
            val command = arrayOf(config.command) + config.arguments.toTypedArray()
            PtyProcessHandle(startPty(command, config, ShellCustomizationUtils.isWindows()))
        } catch (e: CancellationException) {
            // Rethrown, not reported. `Exception` below would otherwise swallow it and turn a tab
            // being disposed into a visible "Failed to spawn process" error on its way out.
            throw e
        } catch (t: Throwable) {
            // Throwable, not Exception. A closed plugin classloader raises
            // ExceptionInInitializerError / NoClassDefFoundError - which are Errors, so the old
            // `catch (e: Exception)` did not catch them and the whole "returns null on failure"
            // contract broke in precisely the case that produced the stack above. The caller's
            // null branch already renders a connection error, which is the right outcome for a
            // session that cannot start.
            t.printStackTrace()
            null
        }
    }

    private class PtyProcessHandle(private val process: com.pty4j.PtyProcess) : PlatformServices.ProcessService.ProcessHandle {
        private val inputStream = process.inputStream
        private val outputStream = process.outputStream

        /**
         * Buffer for incomplete UTF-8 byte sequences at read boundaries.
         * UTF-8 characters can be 1-4 bytes, so we may need to buffer up to 3 bytes
         * if a read ends mid-character.
         */
        private val incompleteUtf8Buffer = mutableListOf<Byte>()

        /**
         * Flag to coordinate shutdown between kill() and read() operations.
         * Prevents race conditions where read() is blocked when streams are closed.
         */
        private val isShuttingDown = java.util.concurrent.atomic.AtomicBoolean(false)
        private val resizeLifecycleLock = Any()

        private companion object {
            /** 20 ms: far longer than a parse step, far shorter than a human notices. */
            const val ALIVE_CACHE_NANOS = 20_000_000L
        }

        override suspend fun write(data: String) {
            outputStream.write(data.toByteArray())
            outputStream.flush()
        }

        override suspend fun writeBytes(data: ByteArray) {
            outputStream.write(data)
            outputStream.flush()
        }

        override suspend fun read(): String? {
            // Early exit if shutting down
            if (isShuttingDown.get()) return null

            return try {
                val buffer = ByteArray(8192)
                val len = inputStream.read(buffer)
                if (len <= 0) return null

                // Combine any buffered incomplete UTF-8 bytes with new data
                val allBytes = if (incompleteUtf8Buffer.isNotEmpty()) {
                    val combined = ByteArray(incompleteUtf8Buffer.size + len)
                    incompleteUtf8Buffer.forEachIndexed { index, byte -> combined[index] = byte }
                    System.arraycopy(buffer, 0, combined, incompleteUtf8Buffer.size, len)
                    incompleteUtf8Buffer.clear()
                    combined
                } else {
                    buffer.copyOf(len)
                }

                // Check if data ends with incomplete UTF-8 sequence
                val lastCompleteByteIndex = findLastCompleteUtf8Boundary(allBytes)

                if (lastCompleteByteIndex < allBytes.size) {
                    // Buffer incomplete bytes for next read
                    for (i in lastCompleteByteIndex until allBytes.size) {
                        incompleteUtf8Buffer.add(allBytes[i])
                    }

                    if (lastCompleteByteIndex == 0) {
                        // Entire buffer is incomplete - very rare, but possible
                        return ""
                    }

                    // Return only complete UTF-8 characters
                    String(allBytes, 0, lastCompleteByteIndex, Charsets.UTF_8)
                } else {
                    // All bytes form complete UTF-8 characters
                    String(allBytes, 0, allBytes.size, Charsets.UTF_8)
                }
            } catch (e: Exception) {
                // During shutdown, exceptions are expected - return null silently
                if (!isShuttingDown.get()) {
                    println("WARN: Error reading from PTY: ${e.message}")
                }
                null
            }
        }

        /**
         * Find the index after the last complete UTF-8 character in a byte array.
         * Returns the index where incomplete bytes start (or array length if all complete).
         *
         * UTF-8 encoding rules:
         * - 0xxxxxxx: 1-byte character (ASCII)
         * - 110xxxxx 10xxxxxx: 2-byte character
         * - 1110xxxx 10xxxxxx 10xxxxxx: 3-byte character
         * - 11110xxx 10xxxxxx 10xxxxxx 10xxxxxx: 4-byte character
         * - 10xxxxxx: continuation byte (invalid as first byte)
         */
        private fun findLastCompleteUtf8Boundary(bytes: ByteArray): Int {
            if (bytes.isEmpty()) return 0

            // Check last few bytes for incomplete sequence
            // Max UTF-8 character is 4 bytes, so check last 4 bytes
            val checkStart = maxOf(0, bytes.size - 4)

            for (i in bytes.size - 1 downTo checkStart) {
                val byte = bytes[i].toInt() and 0xFF

                // Check if this starts a multi-byte character
                val expectedLength = when {
                    (byte and 0x80) == 0 -> 1        // 0xxxxxxx (ASCII)
                    (byte and 0xE0) == 0xC0 -> 2    // 110xxxxx
                    (byte and 0xF0) == 0xE0 -> 3    // 1110xxxx
                    (byte and 0xF8) == 0xF0 -> 4    // 11110xxx
                    (byte and 0xC0) == 0x80 -> continue  // 10xxxxxx (continuation byte, skip)
                    else -> 1  // Invalid UTF-8, treat as 1 byte
                }

                val actualLength = bytes.size - i
                if (actualLength < expectedLength) {
                    // Incomplete multi-byte character
                    return i
                }
            }

            // All characters are complete
            return bytes.size
        }

        /**
         * Liveness, cached for [ALIVE_CACHE_NANOS].
         *
         * `Process.isAlive()` calls `hasExited()`, which on pty4j calls
         * `UnixPtyProcess.exitValue()` and lets it THROW `IllegalThreadStateException`
         * whenever the child is still running - the normal case. Java catches it, so the
         * cost is invisible at the call site: a full exception with a filled-in stack
         * trace, every call.
         *
         * The emulator drain loop calls this once per CHARACTER
         * (`drainTerminalEmulator`'s `while (shouldContinue())`), so a 5 MB `cat` built
         * ~5.5 million exceptions. Stack-sampling the parse thread under load put 20% of
         * its time in `Throwable.fillInStackTrace` beneath this call.
         *
         * A short TTL is safe here because nothing depends on sub-millisecond precision:
         * the drain loop's real termination signal is EOF from the data stream, which the
         * PTY reader closes when the child goes away. This check is the belt-and-braces
         * one. Death is also latched - a process that has exited never comes back, so a
         * false result is cached forever and never pays the syscall again.
         */
        override fun isAlive(): Boolean {
            if (knownDead) return false
            val now = System.nanoTime()
            val checked = aliveCheckedAtNanos
            if (checked != 0L && now - checked < ALIVE_CACHE_NANOS) return cachedAlive
            val alive = process.isAlive
            cachedAlive = alive
            aliveCheckedAtNanos = now
            if (!alive) knownDead = true
            return alive
        }

        @Volatile private var cachedAlive: Boolean = true
        @Volatile private var aliveCheckedAtNanos: Long = 0L
        @Volatile private var knownDead: Boolean = false

        override suspend fun kill() {
            // A resize must finish before either stream can close its native PTY descriptor.
            // Claim teardown once; repeated callers must not repeat stream closure or destruction.
            synchronized(resizeLifecycleLock) {
                if (!isShuttingDown.compareAndSet(false, true)) return
            }

            try {
                // Close streams first to signal EOF to the process
                try { outputStream.close() } catch (_: Exception) {}
                try { inputStream.close() } catch (_: Exception) {}

                // Destroy the process
                process.destroy()

                // Wait briefly for graceful termination (up to 2 seconds)
                // waitFor() has built-in timeout, no need for coroutine timeout wrapper
                val exited = process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)

                // Force kill if still running
                if (!exited && process.isAlive) {
                    process.destroyForcibly()
                }
            } catch (e: Exception) {
                // Last resort - force kill
                try { process.destroyForcibly() } catch (_: Exception) {}
            }
        }

        // Parks a thread for the process's whole life — must stay off the shared
        // Dispatchers.IO permits (see TerminalSessionDispatcher).
        override suspend fun waitFor(): Int = kotlinx.coroutines.withContext(TerminalSessionDispatcher) {
            process.waitFor()
        }

        override suspend fun resize(columns: Int, rows: Int) {
            synchronized(resizeLifecycleLock) {
                if (isShuttingDown.get()) return
                process.setWinSize(com.pty4j.WinSize(columns, rows))
            }
        }

        override fun getExitCode(): Int? = if (process.isAlive) null else process.exitValue()

        override fun getPid(): Long? {
            return try {
                process.pid().toLong()
            } catch (e: Exception) {
                null
            }
        }

        /**
         * Get the shell process PID (child of PTY wrapper).
         *
         * The PTY spawns a shell as a child process. When the user runs `cd`,
         * the shell's cwd changes but the PTY wrapper's cwd stays the same.
         * We need the shell's PID to read its actual working directory.
         *
         * On Linux: reads /proc/<pty-pid>/task/<pty-pid>/children
         * On macOS: uses pgrep -P <pty-pid>
         */
        private fun getShellPid(): Long? {
            val ptyPid = getPid() ?: return null

            return when {
                ShellCustomizationUtils.isLinux() -> {
                    try {
                        val childrenFile = java.io.File("/proc/$ptyPid/task/$ptyPid/children")
                        if (childrenFile.exists()) {
                            childrenFile.readText().trim().split("\\s+".toRegex())
                                .mapNotNull { it.toLongOrNull() }
                                .firstOrNull()
                        } else null
                    } catch (e: Exception) { null }
                }
                ShellCustomizationUtils.isMacOS() -> {
                    try {
                        // Use pgrep -P <pty-pid> to find child processes
                        val proc = ProcessBuilder("pgrep", "-P", ptyPid.toString())
                            .redirectErrorStream(true)
                            .start()
                        val output = proc.inputStream.bufferedReader().readText().trim()
                        if (proc.waitFor() == 0) {
                            output.lines().firstOrNull()?.toLongOrNull()
                        } else null
                    } catch (e: Exception) { null }
                }
                else -> null
            }
        }

        override fun getWorkingDirectory(): String? {
            // Prefer shell PID over PTY PID for accurate cwd after cd commands
            val shellPid = getShellPid()
            val pid = shellPid ?: getPid() ?: return null

            return try {
                when {
                    ShellCustomizationUtils.isLinux() -> {
                        // On Linux, read /proc/<pid>/cwd symlink
                        val cwdLink = java.io.File("/proc/$pid/cwd")
                        if (cwdLink.exists()) {
                            cwdLink.canonicalPath
                        } else null
                    }
                    ShellCustomizationUtils.isMacOS() -> {
                        // On macOS, use lsof to get current working directory
                        val proc = ProcessBuilder("lsof", "-a", "-p", pid.toString(), "-d", "cwd", "-Fn")
                            .redirectErrorStream(true)
                            .start()
                        val output = proc.inputStream.bufferedReader().readText()
                        proc.waitFor()
                        // lsof output format: "n/path/to/directory" on a line starting with 'n'
                        output.lines()
                            .find { it.startsWith("n/") }
                            ?.substring(1)  // Remove 'n' prefix
                    }
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}

class DesktopPlatformInfo : PlatformServices.PlatformInfo {
    override fun getPlatformName(): String = "Desktop"

    override fun getOSName(): String = System.getProperty("os.name")

    override fun getOSVersion(): String = System.getProperty("os.version")

    override fun isMobile(): Boolean = false

    override fun isDesktop(): Boolean = true

    override fun isWeb(): Boolean = false
}

class DesktopBrowserService : PlatformServices.BrowserService {
    override suspend fun openUrl(url: String): Boolean {
        return try {
            // TODO: Track 6 - Implement proper browser opening
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }
}

class DesktopNotificationService : PlatformServices.NotificationService {
    override suspend fun showNotification(title: String, message: String) {
        // TODO: Track 6 - Implement system notifications
        println("Notification: $title - $message")
    }

    override fun beep() {
        Toolkit.getDefaultToolkit().beep()
    }
}
