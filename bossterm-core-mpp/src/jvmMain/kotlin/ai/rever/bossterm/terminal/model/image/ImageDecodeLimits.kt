package ai.rever.bossterm.terminal.model.image

import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/** Inspect headers only: never allocate pixels just to discover a terminal image's dimensions. */
object ImageDecodeLimits {
    const val MAX_ENCODED_BYTES = 16 * 1024 * 1024
    const val MAX_PIXELS = 8L * 1024 * 1024
    val REJECTION_MESSAGE = "[Image unavailable: unsupported, invalid, or exceeds " +
        "${MAX_PIXELS / (1024 * 1024)} MP / ${MAX_ENCODED_BYTES / (1024 * 1024)} MiB]"

    fun dimensions(data: ByteArray): Pair<Int, Int>? {
        if (data.isEmpty() || data.size > MAX_ENCODED_BYTES) return null
        if (ImageFormat.detect(data) == ImageFormat.WEBP) return webpDimensions(data)
        return try {
            MemoryCacheImageInputStream(data.inputStream()).use { input ->
                val readers = ImageIO.getImageReaders(input)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    reader.setInput(input, true, true)
                    val width = reader.getWidth(0)
                    val height = reader.getHeight(0)
                    val frame = bounded(width, height) ?: return null
                    if (ImageFormat.detect(data) == ImageFormat.GIF) {
                        if (data.size < 10) return null
                        val canvasWidth = (data[6].toInt() and 255) or ((data[7].toInt() and 255) shl 8)
                        val canvasHeight = (data[8].toInt() and 255) or ((data[9].toInt() and 255) shl 8)
                        bounded(maxOf(frame.first, canvasWidth), maxOf(frame.second, canvasHeight))
                    } else frame
                } finally { reader.dispose() }
            }
        } catch (_: Exception) { null }
    }

    private fun bounded(width: Int, height: Int): Pair<Int, Int>? =
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) null else width to height

    // Stock ImageIO has no WebP reader. Inspect both the canvas and frame headers before
    // the host Compose decoder can allocate pixels. Animation is deliberately unsupported.
    private fun webpDimensions(data: ByteArray): Pair<Int, Int>? {
        fun little(offset: Int, length: Int): Long = (0 until length).fold(0L) { value, index ->
            value or ((data[offset + index].toLong() and 255) shl (8 * index))
        }
        val end = little(4, 4) + 8
        if (end != data.size.toLong()) return null
        var offset = 12
        var canvas: Pair<Int, Int>? = null
        var frame: Pair<Int, Int>? = null
        while (offset.toLong() + 8 <= end) {
            val kind = String(data, offset, 4, Charsets.US_ASCII)
            val size = little(offset + 4, 4)
            val start = offset + 8
            if (start.toLong() + size > end) return null
            when (kind) {
                "VP8X" -> {
                    if (size != 10L || canvas != null || data[start].toInt() and 2 != 0) return null
                    canvas = bounded((little(start + 4, 3) + 1).toInt(), (little(start + 7, 3) + 1).toInt())
                        ?: return null
                }
                "VP8 " -> {
                    if (size < 10 || frame != null || little(start + 3, 3) != 0x2a019dL) return null
                    frame = bounded((little(start + 6, 2) and 0x3fff).toInt(), (little(start + 8, 2) and 0x3fff).toInt())
                        ?: return null
                }
                "VP8L" -> {
                    if (size < 5 || frame != null || data[start] != 0x2f.toByte()) return null
                    val bits = little(start + 1, 4)
                    frame = bounded(((bits and 0x3fff) + 1).toInt(), (((bits shr 14) and 0x3fff) + 1).toInt())
                        ?: return null
                }
                "ANIM", "ANMF" -> return null
            }
            offset = (start.toLong() + size + (size and 1)).toInt()
        }
        if (offset.toLong() != end || (canvas != null && canvas != frame)) return null
        return frame
    }
}
