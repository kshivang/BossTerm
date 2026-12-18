package ai.rever.bossterm.compose.rendering

import ai.rever.bossterm.terminal.model.image.ImageDecodeLimits
import ai.rever.bossterm.terminal.model.image.TerminalImage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.*

class DecodedImageCacheTest {
    private fun png() = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", it)
    }.toByteArray()
    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < end) Thread.sleep(5)
        assertTrue(condition())
    }
    @Test fun `hostile header is rejected without pixel decoding`() {
        val bytes = png()
        ByteBuffer.wrap(bytes, 16, 8).putInt(100000).putInt(100000)
        assertNull(ImageDecodeLimits.dimensions(bytes))
        assertEquals(1 to 1, ImageDecodeLimits.dimensions(png()))
        val calls = AtomicInteger()
        val changed = CountDownLatch(1)
        val cache = DecodedImageCache({ _: ByteArray -> calls.incrementAndGet(); Any() }, { changed.countDown() })
        try {
            val image = TerminalImage(data = bytes)
            cache.get(image)
            assertTrue(changed.await(3, TimeUnit.SECONDS))
            repeat(100) { assertNull(cache.get(image)) }
            assertTrue(cache.failed(image))
            assertEquals(0, calls.get())
        } finally { cache.shutdown() }
    }
    @Test fun `paint returns while one background decode is blocked and duplicates coalesce`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val caller = Thread.currentThread()
        val cache = DecodedImageCache({ _: ByteArray ->
            assertNotSame(caller, Thread.currentThread())
            calls.incrementAndGet(); entered.countDown()
            check(release.await(3, TimeUnit.SECONDS)); Any()
        }, {})
        try {
            val image = TerminalImage(data = png())
            assertNull(cache.get(image))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repeat(100) { assertNull(cache.get(image)) }
            assertEquals(1, calls.get())
            release.countDown()
            await { cache.get(image) != null }
        } finally { release.countDown(); cache.shutdown() }
    }
    @Test fun `decode failures are remembered`() {
        val calls = AtomicInteger()
        val cache = DecodedImageCache<Any>({ calls.incrementAndGet(); error("invalid") }, {})
        try {
            val image = TerminalImage(data = png())
            cache.get(image)
            await { cache.failed(image) }
            repeat(100) { cache.get(image) }
            assertEquals(1, calls.get())
        } finally { cache.shutdown() }
    }
    @Test fun `byte eviction does not cause a repaint decode loop`() {
        val calls = AtomicInteger()
        val cache = DecodedImageCache({ _: ByteArray -> calls.incrementAndGet(); Any() }, {}, maxBytes = 4)
        try {
            val first = TerminalImage(data = png())
            val second = TerminalImage(data = png())
            cache.get(first); await { cache.get(first) != null }
            cache.get(second); await { cache.get(second) != null }
            repeat(100) { assertNull(cache.get(first)); assertNotNull(cache.get(second)) }
            assertEquals(2, calls.get())
        } finally { cache.shutdown() }
    }
    @Test fun `clear fences a pending result and shutdown refuses new work`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val published = AtomicInteger()
        val cache = DecodedImageCache({ _: ByteArray ->
            calls.incrementAndGet(); entered.countDown(); check(release.await(3, TimeUnit.SECONDS)); Any()
        }, { published.incrementAndGet() })
        val image = TerminalImage(data = png())
        cache.get(image)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        cache.clear(); release.countDown(); cache.shutdown()
        assertNull(cache.get(image)); assertEquals(1, calls.get())
    }
    @Test fun `failure for old content does not poison replacement with same ID`() {
        val calls = AtomicInteger()
        val cache = DecodedImageCache({ _: ByteArray ->
            if (calls.incrementAndGet() == 1) error("invalid") else Any()
        }, {})
        try {
            val original = TerminalImage(data = png())
            cache.get(original); await { cache.failed(original) }
            val replacement = original.copy(data = png())
            cache.get(replacement); await { cache.get(replacement) != null }
            assertFalse(cache.failed(replacement))
            assertEquals(2, calls.get())
        } finally { cache.shutdown() }
    }
    @Test fun `oversized encoded payload is immediately marked unavailable`() {
        val calls = AtomicInteger()
        val cache = DecodedImageCache({ _: ByteArray -> calls.incrementAndGet(); Any() }, {})
        try {
            val image = TerminalImage(data = ByteArray(ImageDecodeLimits.MAX_ENCODED_BYTES + 1))
            repeat(100) { assertNull(cache.get(image)) }
            assertTrue(cache.failed(image))
            assertEquals(0, calls.get())
        } finally { cache.shutdown() }
    }
    @Test fun `shutdown drains active decode but skips queued work and supports reactivation`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val published = AtomicInteger()
        val cache = DecodedImageCache({ _: ByteArray ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown(); check(release.await(3, TimeUnit.SECONDS))
            }
            Any()
        }, { published.incrementAndGet() })
        val image = TerminalImage(data = png())
        cache.get(image)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        cache.get(TerminalImage(data = png()))
        val closed = CountDownLatch(1)
        val closer = Thread { cache.shutdown(); closed.countDown() }
        closer.start()
        try {
            // A shutdown waiting for the active worker is observable without releasing it.
            await { closer.state == Thread.State.TIMED_WAITING }
            assertFalse(closed.await(20, TimeUnit.MILLISECONDS))
            assertNull(cache.get(TerminalImage(data = png())))
            release.countDown()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
            assertEquals(0, published.get())
            cache.activate()
            cache.get(image); await { cache.get(image) != null }
            assertEquals(2, calls.get())
        } finally { release.countDown(); closer.join(3000); cache.shutdown() }
    }

    @Test fun `stale completion wakes paints refused while the queue was full`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val changed = CountDownLatch(1)
        val cache = DecodedImageCache({ _: ByteArray ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown(); check(release.await(3, TimeUnit.SECONDS))
            }
            Any()
        }, { changed.countDown() })
        try {
            cache.get(TerminalImage(data = png()))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repeat(3) { cache.get(TerminalImage(data = png())) }
            cache.clear()
            val visible = TerminalImage(data = png())
            assertNull(cache.get(visible))
            release.countDown()
            assertTrue(changed.await(3, TimeUnit.SECONDS))
            await { cache.get(visible) != null }
            assertEquals(2, calls.get())
        } finally { release.countDown(); cache.shutdown() }
    }

}
