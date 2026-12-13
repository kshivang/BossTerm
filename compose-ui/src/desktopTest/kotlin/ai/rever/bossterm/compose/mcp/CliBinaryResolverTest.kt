package ai.rever.bossterm.compose.mcp

import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import org.junit.Assume.assumeFalse
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.io.path.createTempDirectory

class CliBinaryResolverTest {

    private fun tempDirWithExecutable(name: String): Pair<File, File> {
        val dir = createTempDirectory("cli-resolver-test").toFile().apply { deleteOnExit() }
        val bin = File(dir, name).apply {
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
            deleteOnExit()
        }
        return dir to bin
    }

    @Test
    fun `finds binary on PATH`() {
        val (dir, bin) = tempDirWithExecutable("claude")
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "claude",
            pathValue = dir.absolutePath,
            extraDirs = emptyList(),
            isWindows = false
        )
        assertEquals(bin.absolutePath, resolved)
    }

    @Test
    fun `falls back to well-known dir when PATH misses`() {
        val (dir, bin) = tempDirWithExecutable("claude")
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "claude",
            pathValue = "/usr/bin:/bin",
            extraDirs = listOf(File("/nonexistent-dir"), dir),
            isWindows = false
        )
        assertEquals(bin.absolutePath, resolved)
    }

    @Test
    fun `PATH wins over extra dirs`() {
        val (pathDir, pathBin) = tempDirWithExecutable("claude")
        val (extraDir, _) = tempDirWithExecutable("claude")
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "claude",
            pathValue = pathDir.absolutePath,
            extraDirs = listOf(extraDir),
            isWindows = false
        )
        assertEquals(pathBin.absolutePath, resolved)
    }

    @Test
    fun `non-executable file is skipped`() {
        // Windows has no exec bit — canExecute() is true for any readable
        // file, so "present but not executable" cannot be expressed there.
        assumeFalse(ShellCustomizationUtils.isWindows())
        val dir = createTempDirectory("cli-resolver-test").toFile().apply { deleteOnExit() }
        File(dir, "claude").apply {
            writeText("not executable")
            setExecutable(false)
            deleteOnExit()
        }
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "claude",
            pathValue = "",
            extraDirs = listOf(dir),
            isWindows = false
        )
        assertEquals("claude", resolved)
    }

    @Test
    fun `login shell probe used as last resort`() {
        val (_, bin) = tempDirWithExecutable("claude")
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "claude",
            pathValue = "",
            extraDirs = emptyList(),
            isWindows = false,
            loginShellProbe = { bin.absolutePath }
        )
        assertEquals(bin.absolutePath, resolved)
    }

    @Test
    fun `unresolvable binary returned unchanged`() {
        val resolved = CliBinaryResolver.resolveUncached(
            binary = "definitely-not-a-real-cli",
            pathValue = "/usr/bin:/bin",
            extraDirs = emptyList(),
            isWindows = false,
            loginShellProbe = { null }
        )
        assertEquals("definitely-not-a-real-cli", resolved)
    }

    @Test
    fun `explicit paths and windows are passed through`() {
        assertEquals(
            "/opt/custom/claude",
            CliBinaryResolver.resolveUncached("/opt/custom/claude", "", emptyList(), isWindows = false)
        )
        assertEquals(
            "claude",
            CliBinaryResolver.resolveUncached("claude", "", emptyList(), isWindows = true)
        )
    }

    @Test
    fun `negative cache is honored within TTL and expires after it`() {
        CliBinaryResolver.clearForTest()
        try {
            val t0 = 1_000_000_000L
            CliBinaryResolver.noteMiss("missing-cli", t0)
            assertTrue(CliBinaryResolver.isFreshMiss("missing-cli", t0 + 1))
            assertTrue(CliBinaryResolver.isFreshMiss("missing-cli", t0 + 59_000_000_000L))
            // Past the 60s TTL the miss is stale — a new probe is allowed.
            assertFalse(CliBinaryResolver.isFreshMiss("missing-cli", t0 + 61_000_000_000L))
            // Unknown binaries have no recorded miss.
            assertFalse(CliBinaryResolver.isFreshMiss("never-seen", t0))
        } finally {
            CliBinaryResolver.clearForTest()
        }
    }

    private fun pathOf(vararg entries: String) = entries.joinToString(File.pathSeparator)

    @Test
    fun `child PATH keeps the inherited PATH first and appends head, interpreter and extra dirs`() {
        val (binDir, bin) = tempDirWithExecutable("codex")
        val usrBin = File("/usr/bin").path
        val bin2 = File("/bin").path
        val nvm = File("/home/someone/.nvm/versions/node/v22/bin").path
        val volta = File("/home/someone/.volta/bin").path
        val path = CliBinaryResolver.childPath(
            resolvedHead = bin.absolutePath,
            // Blank entries are dropped; an extra already on PATH is not repeated.
            inheritedPath = pathOf(usrBin, "", bin2),
            interpreterDirs = listOf(File(nvm)),
            extraDirs = listOf(File(usrBin), File(volta))
        )
        assertEquals(listOf(usrBin, bin2, binDir.absolutePath, nvm, volta), path!!.split(File.pathSeparatorChar))
    }

    @Test
    fun `child PATH never moves a head dir the user already has on PATH`() {
        // Launched from a terminal with an ordered PATH: the user's preferred toolchain dir
        // must stay ahead of the CLI's own dir, or the CLI would pick up a different node.
        val (binDir, bin) = tempDirWithExecutable("gemini")
        val preferred = File("/home/someone/.nvm/versions/node/v22/bin").path
        val inherited = pathOf(preferred, binDir.absolutePath + File.separator)
        val path = CliBinaryResolver.childPath(bin.absolutePath, inherited, emptyList(), emptyList())
        assertEquals(listOf(preferred, binDir.absolutePath), path!!.split(File.pathSeparatorChar))
    }

    @Test
    fun `child PATH leaves a non-absolute head alone`() {
        assertEquals(null, CliBinaryResolver.childPath("codex", "/usr/bin", emptyList(), listOf(File("/opt/homebrew/bin"))))
    }

    @Test
    fun `interpreter dir is looked up only for a node script with no node beside it`() {
        val (dir, binary) = tempDirWithExecutable("claude") // `#!/bin/sh`: not a node script
        val script = File(dir, "codex").apply {
            writeText("#!/usr/bin/env node\nconsole.log('hi')\n")
            setExecutable(true)
            deleteOnExit()
        }
        val nodeElsewhere = File(createTempDirectory("cli-resolver-node").toFile(), "node")
        val lookups = mutableListOf<String>()
        val resolveNode = { lookups += "node"; nodeElsewhere.absolutePath }

        assertEquals(emptyList<File>(), CliBinaryResolver.interpreterDirs(binary, resolveNode))
        assertEquals(emptyList<String>(), lookups)
        assertEquals(listOf(nodeElsewhere.parentFile), CliBinaryResolver.interpreterDirs(script, resolveNode))

        // node beside the script (the npm/Homebrew/nvm layout): the head dir already covers it.
        File(dir, "node").apply { writeText("#!/bin/sh\n"); setExecutable(true); deleteOnExit() }
        lookups.clear()
        assertEquals(emptyList<File>(), CliBinaryResolver.interpreterDirs(script, resolveNode))
        assertEquals(emptyList<String>(), lookups)

        // An unresolved node (bare name back) adds nothing.
        File(dir, "node").delete()
        assertEquals(emptyList<File>(), CliBinaryResolver.interpreterDirs(script) { "node" })
    }

    @Test
    fun `env-node script finds its interpreter under a bare PATH, beside it or elsewhere`() {
        // The real failure: a Finder-launched app spawns an npm CLI (`#!/usr/bin/env node`)
        // with PATH=/usr/bin:/bin, and env cannot find node. A fake interpreter stands in
        // for node so the test does not depend on one being installed.
        assumeFalse(ShellCustomizationUtils.isWindows())
        val bare = "/usr/bin:/bin"
        fun cliIn(dir: File) = File(dir, "fake-cli").apply {
            writeText("#!/usr/bin/env fake-node\n")
            setExecutable(true)
            deleteOnExit()
        }
        fun exitCode(cli: File, path: String?): Int = ProcessBuilder(cli.absolutePath)
            .redirectErrorStream(true)
            .also { builder -> path?.let { builder.environment()["PATH"] = it } }
            .start()
            .also { it.inputStream.readBytes() }
            .waitFor()

        // Interpreter beside the CLI (npm global under Homebrew or nvm).
        val (sameDir, _) = tempDirWithExecutable("fake-node")
        val besideCli = cliIn(sameDir)
        assertEquals(127, exitCode(besideCli, bare))
        assertEquals(0, exitCode(besideCli, CliBinaryResolver.childPath(besideCli.absolutePath, bare, emptyList(), emptyList())))

        // Interpreter elsewhere (custom npm prefix, node from nvm): only interpreterDirs reaches it.
        val (nodeDir, _) = tempDirWithExecutable("fake-node")
        val prefixCli = cliIn(createTempDirectory("cli-resolver-prefix").toFile().apply { deleteOnExit() })
        assertEquals(127, exitCode(prefixCli, CliBinaryResolver.childPath(prefixCli.absolutePath, bare, emptyList(), emptyList())))
        assertEquals(0, exitCode(prefixCli, CliBinaryResolver.childPath(prefixCli.absolutePath, bare, listOf(nodeDir), emptyList())))
    }

    @Test
    fun `well-known dirs include the usual install locations`() {
        val dirs = CliBinaryResolver.wellKnownDirs("/Users/someone").map { it.path }
        // Expected values built through File so separator normalization
        // matches on every host (Windows flips these to backslashes).
        assertTrue(File("/Users/someone/.local/bin").path in dirs)
        assertTrue(File("/opt/homebrew/bin").path in dirs)
        assertTrue(File("/usr/local/bin").path in dirs)
    }
}
