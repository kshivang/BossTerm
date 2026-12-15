package ai.rever.bossterm.compose

import com.pty4j.PtyProcess
import com.pty4j.WinSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProcessResizeTeardownTest {
    @Test
    fun `teardown waits for admitted resize and later resizes never touch closed descriptors`(): Unit = runBlocking {
        val process = FakePtyProcess(blockResize = true)
        val handle = handle(process)
        val resize = launch(Dispatchers.IO) { handle.resize(167, 47) }
        try {
            assertTrue(process.resizeEntered.await(3, TimeUnit.SECONDS))
            val killStarted = CountDownLatch(1)
            val kill = launch(Dispatchers.IO) { killStarted.countDown(); handle.kill() }
            assertTrue(killStarted.await(3, TimeUnit.SECONDS))
            assertTrue(!process.streamClosed.await(200, TimeUnit.MILLISECONDS), "close raced the native resize")
            process.releaseResize.countDown()
            withTimeout(3000) { resize.join(); kill.join() }
            handle.resize(100, 30)
            handle.kill()
            assertEquals(1, process.resizes.get())
            assertEquals(1, process.destroys.get())
            assertEquals(2, process.closes.get(), "each stream is closed once")
        } finally {
            process.releaseResize.countDown()
            withTimeout(3000) { resize.join(); handle.kill() }
        }
    }

    @Test
    fun `native resize failure is not silently treated as a usable terminal`(): Unit = runBlocking {
        val process = FakePtyProcess(failResize = true)
        val handle = handle(process)
        try {
            val error = assertFailsWith<IllegalStateException> { handle.resize(167, 47) }
            assertTrue(error.message.orEmpty().contains("errno=25"))
            assertEquals(0, process.closes.get())
        } finally { handle.kill() }
    }

    @Test
    fun `repeated teardown closes streams and destroys the process only once`(): Unit = runBlocking {
        val process = FakePtyProcess()
        val handle = handle(process)
        handle.kill()
        handle.kill()
        handle.resize(167, 47)
        assertEquals(2, process.closes.get())
        assertEquals(1, process.destroys.get())
        assertEquals(0, process.resizes.get())
    }

    private suspend fun handle(process: PtyProcess) = assertNotNull(
        DesktopProcessService { _, _, _ -> process }.spawnProcess(
            PlatformServices.ProcessService.ProcessConfig("fake-shell", emptyList(), emptyMap(), null),
        ),
    )

    private class FakePtyProcess(
        private val blockResize: Boolean = false,
        private val failResize: Boolean = false,
    ) : PtyProcess() {
        val resizeEntered = CountDownLatch(1)
        val releaseResize = CountDownLatch(1)
        val streamClosed = CountDownLatch(1)
        val closes = AtomicInteger()
        val resizes = AtomicInteger()
        val destroys = AtomicInteger()
        private val input = object : ByteArrayInputStream(ByteArray(0)) {
            override fun close() { closes.incrementAndGet(); streamClosed.countDown() }
        }
        private val output = object : ByteArrayOutputStream() {
            override fun close() { closes.incrementAndGet(); streamClosed.countDown() }
        }
        override fun getInputStream() = input
        override fun getOutputStream() = output
        override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() { destroys.incrementAndGet() }
        override fun setWinSize(winSize: WinSize) {
            resizes.incrementAndGet()
            resizeEntered.countDown()
            if (blockResize) check(releaseResize.await(3, TimeUnit.SECONDS))
            if (failResize) throw IllegalStateException("Failed to set window size: errno=25")
        }
        override fun getWinSize() = WinSize(80, 24)
    }
}
