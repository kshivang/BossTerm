package ai.rever.bossterm.terminal.model.image

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImageDecodeLimitsTest {
    @Test fun gifLogicalCanvasIsBoundedEvenWithTinyFirstFrame() {
        val gif = Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==")
        assertEquals(1 to 1, ImageDecodeLimits.dimensions(gif))
        gif[6] = 4; gif[8] = 3
        assertEquals(4 to 3, ImageDecodeLimits.dimensions(gif))
        for (offset in 6..9) gif[offset] = 255.toByte()
        assertNull(ImageDecodeLimits.dimensions(gif))
    }

    private fun chunk(kind: String, payload: ByteArray): ByteArray =
        kind.toByteArray() + little(payload.size) + payload + ByteArray(payload.size % 2)
    private fun little(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    private fun webp(vararg chunks: ByteArray): ByteArray {
        val payload = "WEBP".toByteArray() + chunks.fold(byteArrayOf()) { bytes, chunk -> bytes + chunk }
        return "RIFF".toByteArray() + little(payload.size) + payload
    }
    private fun lossless(width: Int, height: Int) = chunk("VP8L",
        byteArrayOf(0x2f) + little((width - 1) or ((height - 1) shl 14)))
    private fun canvas(width: Int, height: Int, animated: Boolean = false) = chunk("VP8X",
        byteArrayOf(if (animated) 2 else 0, 0, 0, 0) +
            little(width - 1).copyOf(3) + little(height - 1).copyOf(3))

    @Test fun staticWebpChecksBothFrameAndCanvasHeaders() {
        assertEquals(1 to 1, ImageDecodeLimits.dimensions(webp(lossless(1, 1))))
        assertEquals(3840 to 2160, ImageDecodeLimits.dimensions(webp(canvas(3840, 2160), lossless(3840, 2160))))
        assertNull(ImageDecodeLimits.dimensions(webp(lossless(16384, 16384))))
        assertNull(ImageDecodeLimits.dimensions(webp(canvas(16384, 16384), lossless(1, 1))))
        assertNull(ImageDecodeLimits.dimensions(webp(canvas(1, 1), lossless(16384, 16384))))
        assertNull(ImageDecodeLimits.dimensions(webp(canvas(2, 2), lossless(1, 1))))
        assertNull(ImageDecodeLimits.dimensions(webp(canvas(1, 1, animated = true), lossless(1, 1))))
        assertNull(ImageDecodeLimits.dimensions(webp(lossless(1, 1)).copyOf(24)))
    }

    @Test fun lossyWebpFrameHeaderIsBounded() {
        fun lossy(width: Int, height: Int) = chunk("VP8 ", byteArrayOf(0, 0, 0, 0x9d.toByte(), 1, 0x2a) +
            little(width).copyOf(2) + little(height).copyOf(2))
        assertEquals(1 to 1, ImageDecodeLimits.dimensions(webp(lossy(1, 1))))
        assertNull(ImageDecodeLimits.dimensions(webp(lossy(16383, 16383))))
    }
}
