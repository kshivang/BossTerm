package ai.rever.bossterm.compose.session

import ai.rever.bossterm.compose.PlatformServices
import ai.rever.bossterm.compose.daemon.HeadlessTerminalDisplay
import ai.rever.bossterm.compose.getPlatformServices
import ai.rever.bossterm.compose.settings.TerminalSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SessionEngineInitialSizeTest {
    @Test
    fun `already exited process still drains output when initial sizing fails`(): Unit = runBlocking {
        val process = FakeProcess().apply {
            failResize = true
            finishWithOutput("FINISHED_BEFORE_RESIZE\r\n")
        }
        val fixture = Fixture(process, initialCommand = "must-not-run")
        try {
            fixture.engine.writeInput("buffered-command\r")
            fixture.engine.start()
            withTimeout(3000) { fixture.engine.awaitTermination() }
            assertEquals(TerminalSessionEngine.State.Exited, fixture.engine.state.value)
            assertTrue(fixture.engine.textBuffer.getScreenLines().contains("FINISHED_BEFORE_RESIZE"))
            assertFalse(fixture.states.contains(TerminalSessionEngine.State.Connected))
            assertEquals(0, fixture.connected.get())
            assertTrue(process.writes.isEmpty())
            assertEquals(1, fixture.spawns.get())
        } finally { fixture.stop() }
    }

    @Test
    fun `failed initial size never publishes a connection or sends buffered commands`(): Unit = runBlocking {
        val process = FakeProcess().apply { failResize = true }
        val fixture = Fixture(process, initialCommand = "initial-command")
        try {
            fixture.engine.writeInput("buffered-command\r")
            fixture.engine.start()
            withTimeout(3000) { fixture.engine.awaitTermination() }
            val error = assertIs<TerminalSessionEngine.State.Error>(fixture.engine.state.value)
            assertTrue(error.message.startsWith("Terminal initialization failed:"))
            assertFalse(fixture.states.contains(TerminalSessionEngine.State.Connected))
            assertEquals(0, fixture.connected.get())
            assertEquals(emptyList(), process.writes.toList())
            assertEquals(1, fixture.spawns.get(), "never repeat a potentially side-effecting launch command")
            assertEquals(1, process.kills.get(), "the failed provisional PTY must be cleaned up")
        } finally { fixture.stop() }
    }

    @Test
    fun `initial sizing finishes before readiness and buffered input`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val process = FakeProcess(gate)
        val fixture = Fixture(process)
        try {
            fixture.engine.resize(167, 47)
            fixture.engine.writeInput("buffered\r")
            fixture.engine.start()
            withTimeout(3000) { process.resizeEntered.await() }
            assertEquals(TerminalSessionEngine.State.Initializing, fixture.engine.state.value)
            assertEquals(0, fixture.connected.get())
            assertTrue(process.writes.isEmpty())
            gate.complete(Unit)
            withTimeout(3000) { while (process.writes.isEmpty()) delay(10) }
            assertEquals(167 to 47, process.grids.first())
            assertEquals(1, fixture.connected.get())
            assertEquals(listOf("buffered\r"), process.writes.toList())
        } finally { gate.complete(Unit); fixture.stop() }
    }

    @Test
    fun `close during initial sizing does not publish a late connection`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val process = FakeProcess(gate)
        val fixture = Fixture(process)
        try {
            fixture.engine.start()
            withTimeout(3000) { process.resizeEntered.await() }
            fixture.engine.close()
            gate.complete(Unit)
            withTimeout(3000) { fixture.engine.awaitTermination() }
            assertEquals(0, fixture.connected.get())
            assertFalse(fixture.states.contains(TerminalSessionEngine.State.Connected))
            assertEquals(1, process.kills.get())
            assertEquals(1, fixture.spawns.get())
        } finally { gate.complete(Unit); fixture.stop() }
    }

    @Test
    fun `established resize failure is explicit and never replays input`(): Unit = runBlocking {
        val process = FakeProcess()
        val fixture = Fixture(process)
        try {
            fixture.engine.start()
            fixture.engine.writeInput("once\r")
            withTimeout(3000) { while (process.writes.isEmpty()) delay(10) }
            process.failResize = true
            fixture.engine.resize(167, 47)
            withTimeout(3000) { fixture.engine.awaitTermination() }
            val error = assertIs<TerminalSessionEngine.State.Error>(fixture.engine.state.value)
            assertTrue(error.message.startsWith("Terminal resize failed:"))
            assertEquals(listOf("once\r"), process.writes.toList())
            assertEquals(1, fixture.spawns.get())
            assertEquals(1, process.kills.get())
        } finally { fixture.stop() }
    }

    private class Fixture(process: FakeProcess, initialCommand: String? = null) {
        val spawns = AtomicInteger()
        val connected = AtomicInteger()
        val states = CopyOnWriteArrayList<TerminalSessionEngine.State>()
        private val settings = TerminalSettings.DEFAULT.copy(
            autoInjectShellIntegration = false, initialCommandDelayMs = 0,
        )
        val engine = TerminalSessionEngine(
            settings = settings, workingDir = null, command = "fake-shell", reserveThreads = false,
            stack = TerminalSessionStack.create(settings, HeadlessTerminalDisplay()),
            initialCommand = initialCommand,
            onStateChanged = { states.add(it) },
            onConnected = { _, _, _ -> connected.incrementAndGet() },
            platformServices = object : PlatformServices by getPlatformServices() {
                override fun getProcessService() = object : PlatformServices.ProcessService {
                    override suspend fun spawnProcess(config: PlatformServices.ProcessService.ProcessConfig):
                        PlatformServices.ProcessService.ProcessHandle {
                        spawns.incrementAndGet()
                        return process
                    }
                }
            },
        )
        suspend fun stop() {
            engine.close()
            withTimeout(3000) { engine.awaitTermination() }
        }
    }

    private class FakeProcess(private val initialSizeGate: CompletableDeferred<Unit>? = null) :
        PlatformServices.ProcessService.ProcessHandle {
        val resizeEntered = CompletableDeferred<Unit>()
        val output = Channel<String>(Channel.UNLIMITED)
        val writes = CopyOnWriteArrayList<String>()
        val grids = CopyOnWriteArrayList<Pair<Int, Int>>()
        val kills = AtomicInteger()
        @Volatile var failResize = false
        private val exited = CompletableDeferred<Unit>()
        fun finishWithOutput(text: String) {
            check(output.trySend(text).isSuccess)
            output.close()
            exited.complete(Unit)
        }
        override suspend fun write(data: String) { writes.add(data) }
        override suspend fun writeBytes(data: ByteArray) { writes.add(data.toString(Charsets.UTF_8)) }
        override suspend fun read(): String? = output.receiveCatching().getOrNull()
        override fun isAlive() = !exited.isCompleted
        override suspend fun kill() { kills.incrementAndGet(); output.close(); exited.complete(Unit) }
        override suspend fun waitFor(): Int { exited.await(); return 0 }
        override suspend fun resize(columns: Int, rows: Int) {
            resizeEntered.complete(Unit)
            initialSizeGate?.await()
            if (failResize) {
                throw IllegalStateException("Failed to set window size: errno=25 (Inappropriate ioctl for device)")
            }
            grids.add(columns to rows)
        }
        override fun getExitCode(): Int? = if (isAlive()) null else 0
        override fun getPid(): Long? = null
        override fun getWorkingDirectory(): String? = null
    }
}
