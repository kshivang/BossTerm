package ai.rever.bossterm.compose.rendering

import ai.rever.bossterm.terminal.model.image.ImageDecodeLimits
import ai.rever.bossterm.terminal.model.image.TerminalImage
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Bounded single-flight decoding. Neither header parsing nor pixel allocation runs in paint. */
internal class DecodedImageCache<T : Any>(
    private val decode: (ByteArray) -> T,
    private val changed: () -> Unit,
    private val maxBytes: Long = 64L * 1024 * 1024,
) {
    private class Entry<T>(image: TerminalImage) {
        val source = WeakReference(image)
        var value: T? = null
        var bytes = 0L
        var failed = false
    }
    private val entries = LinkedHashMap<Long, Entry<T>>(16, .75f, true)
    private val retryAfter = LinkedHashMap<Long, Pair<WeakReference<TerminalImage>, Long>>()
    private fun retryTime(image: TerminalImage): Long = retryAfter[image.id]?.let {
        if (it.first.get() === image) it.second else 0L
    } ?: 0L
    private fun defer(image: TerminalImage, until: Long) {
        retryAfter[image.id] = WeakReference(image) to until
        while (retryAfter.size > 1024) retryAfter.remove(retryAfter.keys.first())
    }
    private var bytes = 0L
    private var pendingBytes = 0L
    private var pendingCount = 0
    private var accepting = true
    private var worker: ExecutorService? = null

    @Synchronized fun get(image: TerminalImage): T? {
        val existing = entries[image.id]
        if (existing?.source?.get() === image) return existing.value
        if (!accepting || retryTime(image) > System.nanoTime()) return null
        if (image.data.size > ImageDecodeLimits.MAX_ENCODED_BYTES) {
            defer(image, Long.MAX_VALUE)
            return null
        }
        if (existing != null) { bytes -= existing.bytes; entries.remove(image.id) }
        if (pendingCount >= 4 || pendingBytes + image.data.size > 32L * 1024 * 1024) return null
        val entry = Entry<T>(image)
        entries[image.id] = entry
        trim()
        pendingCount++
        pendingBytes += image.data.size
        val executor = worker ?: Executors.newSingleThreadExecutor { task ->
            Thread(task, "bossterm-image-decode").apply { isDaemon = true }
        }.also { worker = it }
        executor.execute {
            var result: T? = null
            var cost = 0L
            try {
                val current = synchronized(this) { accepting && entries[image.id] === entry }
                val dimensions = if (current) ImageDecodeLimits.dimensions(image.data) else null
                if (dimensions != null) {
                    cost = dimensions.first.toLong() * dimensions.second * 4
                    if (cost <= maxBytes) result = decode(image.data)
                }
            } catch (_: Exception) {
                // Remember failure so each paint does not retry a corrupt image.
            } finally {
                synchronized(this) {
                    pendingCount--
                    pendingBytes -= image.data.size
                    if (accepting && entries[image.id] === entry) {
                        entry.value = result
                        entry.bytes = if (result == null) 0 else cost
                        entry.failed = result == null
                        if (result == null) defer(image, Long.MAX_VALUE)
                        bytes += entry.bytes
                        trim()
                    }
                    // Paints refused by the queue budget must retry when capacity is freed,
                    // including when a cleared/replaced image finishes without publication.
                    if (accepting) changed()
                }
            }
        }
        return null
    }

    @Synchronized fun failed(image: TerminalImage): Boolean =
        retryTime(image) == Long.MAX_VALUE ||
            (entries[image.id]?.let { it.source.get() === image && it.failed } ?: false)

    @Synchronized fun remove(id: Long) {
        entries.remove(id)?.let { bytes -= it.bytes }
        retryAfter.remove(id)
    }
    @Synchronized fun clear() { entries.clear(); retryAfter.clear(); bytes = 0 }
    private fun trim() {
        val iterator = entries.values.iterator()
        while ((bytes > maxBytes || entries.size > 100) && iterator.hasNext()) {
            val entry = iterator.next()
            bytes -= entry.bytes
            entry.source.get()?.let { image ->
                if (!entry.failed) defer(image, System.nanoTime() + TimeUnit.SECONDS.toNanos(5))
            }
            iterator.remove()
        }
    }

    fun shutdown() {
        val executor = synchronized(this) { accepting = false; clear(); worker }
        executor?.shutdown()
        var interrupted = false
        while (executor != null && !executor.isTerminated) {
            try { executor.awaitTermination(1, TimeUnit.SECONDS) }
            catch (_: InterruptedException) { interrupted = true }
        }
        synchronized(this) { worker = null }
        if (interrupted) Thread.currentThread().interrupt()
    }
    @Synchronized fun activate() { accepting = true }
}
