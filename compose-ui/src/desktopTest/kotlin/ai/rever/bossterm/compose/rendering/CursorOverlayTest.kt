package ai.rever.bossterm.compose.rendering

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import ai.rever.bossterm.terminal.CursorShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CursorOverlayTest : ai.rever.bossterm.compose.SkikoRenderingTest() {

    private class LayerCountingCanvas(private val delegate: Canvas) : Canvas by delegate {
        var savedLayerCount = 0

        override fun saveLayer(bounds: Rect, paint: Paint) {
            savedLayerCount++
            delegate.saveLayer(bounds, paint)
        }
    }

    private fun draw(
        width: Int,
        height: Int,
        density: Density = Density(1f),
        block: DrawScope.() -> Unit,
    ): ImageBitmap {
        val bitmap = ImageBitmap(width, height)
        CanvasDrawScope().draw(
            density = density,
            layoutDirection = LayoutDirection.Ltr,
            canvas = Canvas(bitmap),
            size = Size(width.toFloat(), height.toFloat()),
            block = block,
        )
        return bitmap
    }

    private fun savedLayerCount(
        width: Int,
        height: Int,
        block: DrawScope.() -> Unit,
    ): Int {
        val bitmap = ImageBitmap(width, height)
        val canvas = LayerCountingCanvas(Canvas(bitmap))
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(width.toFloat(), height.toFloat()),
            block = block,
        )
        return canvas.savedLayerCount
    }

    @Test
    fun focusedCursorDefaultsToBrowserLikeOpaqueColor() {
        val bitmap = draw(width = 10, height = 20) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 10f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                )
            }
        }

        val cursorPixel = bitmap.toPixelMap()[5, 10]
        assertEquals(1f, cursorPixel.alpha, 0.01f)
        assertTrue(cursorPixel.red > 0.99f)
    }

    @Test
    fun cursorWithoutImageAvoidsOffscreenLayer() {
        val layers = savedLayerCount(width = 10, height = 20) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 10f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                )
            }
        }

        assertEquals(0, layers)
    }

    @Test
    fun underlineUsesOneLogicalPixelAndStaysInsideItsCell() {
        val bitmap = draw(width = 30, height = 20, density = Density(2f)) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_UNDERLINE,
                    cursorX = 1,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 7.5f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                )
            }
        }.toPixelMap()

        // 1.dp at 2x density is exactly two device pixels, on floor-aligned cell edges [7, 15).
        assertEquals(0f, bitmap[10, 17].alpha, 0.01f)
        assertTrue(bitmap[10, 18].alpha > 0.99f)
        assertTrue(bitmap[10, 19].alpha > 0.99f)
        assertEquals(0f, bitmap[6, 19].alpha, 0.01f)
        assertEquals(0f, bitmap[15, 19].alpha, 0.01f)
    }

    @Test
    fun verticalBarUsesOneLogicalPixelAndStaysInsideItsCell() {
        val bitmap = draw(width = 30, height = 20, density = Density(2f)) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_VERTICAL_BAR,
                    cursorX = 1,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 7.5f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                )
            }
        }.toPixelMap()

        // 1.dp at 2x density is two device pixels at the floor-aligned left edge x=7.
        assertEquals(0f, bitmap[6, 10].alpha, 0.01f)
        assertTrue(bitmap[7, 10].alpha > 0.99f)
        assertTrue(bitmap[8, 10].alpha > 0.99f)
        assertEquals(0f, bitmap[9, 10].alpha, 0.01f)
        assertEquals(0f, bitmap[15, 10].alpha, 0.01f)
    }

    @Test
    fun inlineImageAlphaOccludesCursorWithoutErasingTheImage() {
        val image = draw(width = 10, height = 20) {
            drawRect(
                color = Color.Green,
                topLeft = Offset.Zero,
                size = Size(5f, 20f),
            )
        }
        val slice = ImageCellSlice(
            bitmap = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(10, 20),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(10, 20),
        )

        val bitmap = draw(width = 10, height = 20) {
            drawImage(image)
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 10f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                    imageOcclusion = slice,
                )
            }
        }.toPixelMap()

        val petPixel = bitmap[2, 10]
        assertTrue(petPixel.green > 0.99f, "opaque sprite pixels must remain unchanged")
        assertTrue(petPixel.red < 0.01f, "the cursor must not tint opaque sprite pixels")

        val transparentPixel = bitmap[7, 10]
        assertTrue(transparentPixel.red > 0.99f, "transparent sprite pixels should reveal the cursor")
        assertTrue(transparentPixel.green < 0.01f)
    }

    private val glyphMeasurer = TextMeasurer(
        defaultFontFamilyResolver = createFontFamilyResolver(),
        defaultDensity = Density(1f),
        defaultLayoutDirection = LayoutDirection.Ltr,
    )

    /**
     * A block cursor is an opaque rect, so the character it covers is gone unless
     * something draws it back. `Theme.cursorText` is the color for that, and it
     * had no reader at all: every theme set it, nothing painted it.
     *
     * Asserted on PIXELS, not on the parameter being passed. Plumbing a colour in
     * proves nothing about whether a glyph reaches the canvas - which is exactly
     * how the slot stayed dead while looking wired.
     */
    @Test
    fun blockCursorRepaintsTheCoveredGlyphInCursorTextColor() {
        fun cellPixels(glyph: String?) = draw(width = 12, height = 20) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 12f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                    cursorGlyph = glyph?.let { CursorGlyph(it, isBold = false, isItalic = false, isUnderline = false) },
                    cursorTextColor = Color.Blue,
                    glyphFontFamily = FontFamily.Monospace,
                    glyphFontSize = 14f,
                    glyphMeasurer = glyphMeasurer,
                )
            }
        }

        val without = cellPixels(null).toPixelMap()
        val withGlyph = cellPixels("W").toPixelMap()

        var bareCursorPixels = 0
        var glyphPixels = 0
        for (x in 0 until 12) {
            for (y in 0 until 20) {
                if (without[x, y].red > 0.9f && without[x, y].blue < 0.1f) bareCursorPixels++
                if (withGlyph[x, y].blue > 0.5f) glyphPixels++
            }
        }
        assertTrue(bareCursorPixels > 0, "the block cursor itself should paint")
        assertTrue(
            glyphPixels > 0,
            "no cursorText-colored pixels: the covered glyph was never repainted",
        )
        // Bounded above as well: a "W" covers PART of a 12x20 cell. Without this a
        // glyph that overdrew the whole cell - or escaped the cell clip entirely -
        // would still pass the lower bound.
        assertTrue(
            glyphPixels < 12 * 20,
            "the glyph filled the whole cell ($glyphPixels px): it is not being clipped",
        )
    }

    /**
     * Underline and bar cursors sit at the cell edge and never hide the glyph, so
     * repainting it there would double-draw the character the text pass already
     * rendered underneath.
     */
    @Test
    fun nonBlockCursorsDoNotRepaintTheGlyph() {
        for (shape in listOf(CursorShape.STEADY_UNDERLINE, CursorShape.STEADY_VERTICAL_BAR)) {
            val pixels = draw(width = 12, height = 20) {
                with(TerminalCanvasRenderer) {
                    renderCursorOverlay(
                        cursorVisible = true,
                        cursorBlinkVisible = true,
                        cursorShape = shape,
                        cursorX = 0,
                        cursorY = 1,
                        scrollOffset = 0,
                        cellWidth = 12f,
                        cellHeight = 20f,
                        isFocused = true,
                        cursorColor = Color.Red,
                        cursorGlyph = CursorGlyph("W", isBold = false, isItalic = false, isUnderline = false),
                        cursorTextColor = Color.Blue,
                        glyphFontFamily = FontFamily.Monospace,
                        glyphFontSize = 14f,
                        glyphMeasurer = glyphMeasurer,
                    )
                }
            }.toPixelMap()

            var bluePixels = 0
            for (x in 0 until 12) {
                for (y in 0 until 20) if (pixels[x, y].blue > 0.5f) bluePixels++
            }
            assertEquals(0, bluePixels, "$shape must not repaint the glyph")
        }
    }

    /** A blank cell has nothing to put back, so the block stays solid. */
    @Test
    fun aBlankGlyphLeavesTheBlockSolid() {
        val pixels = draw(width = 12, height = 20) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 12f,
                    cellHeight = 20f,
                    isFocused = true,
                    cursorColor = Color.Red,
                    cursorGlyph = CursorGlyph(" ", isBold = false, isItalic = false, isUnderline = false),
                    cursorTextColor = Color.Blue,
                    glyphFontFamily = FontFamily.Monospace,
                    glyphFontSize = 14f,
                    glyphMeasurer = glyphMeasurer,
                )
            }
        }.toPixelMap()

        var bluePixels = 0
        for (x in 0 until 12) {
            for (y in 0 until 20) if (pixels[x, y].blue > 0.5f) bluePixels++
        }
        assertEquals(0, bluePixels, "a blank glyph should draw nothing")
    }

    /**
     * The one guard in the overlay that is a bare numeric threshold
     * (OPAQUE_BLOCK_ALPHA), and the easiest thing here to regress silently. A
     * translucent block lets the original glyph show through, so a repaint doubles
     * it - the same objection that excludes underline and bar cursors.
     */
    @Test
    fun aTranslucentBlockDoesNotRepaintTheGlyph() {
        val pixels = draw(width = 12, height = 20) {
            with(TerminalCanvasRenderer) {
                renderCursorOverlay(
                    cursorVisible = true,
                    cursorBlinkVisible = true,
                    cursorShape = CursorShape.STEADY_BLOCK,
                    cursorX = 0,
                    cursorY = 1,
                    scrollOffset = 0,
                    cellWidth = 12f,
                    cellHeight = 20f,
                    isFocused = false, // -> unfocusedAlpha 0.3, below the opacity gate
                    cursorColor = Color.Red,
                    cursorGlyph = CursorGlyph("W", isBold = false, isItalic = false, isUnderline = false),
                    cursorTextColor = Color.Blue,
                    glyphFontFamily = FontFamily.Monospace,
                    glyphFontSize = 14f,
                    glyphMeasurer = glyphMeasurer,
                )
            }
        }.toPixelMap()

        var bluePixels = 0
        for (x in 0 until 12) {
            for (y in 0 until 20) if (pixels[x, y].blue > 0.5f) bluePixels++
        }
        assertEquals(0, bluePixels, "a translucent block must not double-draw the glyph")
    }

    /**
     * The underline is a literal rect, and a different code path from the
     * `CursorGlyph.isUnderline` field `ResolveCursorGlyphTest` checks - so nothing
     * proved the branch actually paints until this.
     *
     * Compares total glyph-coloured pixels with and without the attribute rather
     * than probing the bottom rows: where a glyph's own ink lands depends on font
     * metrics, and the difference between the two draws does not. (A blank glyph
     * cannot be used to isolate the rect - the overlay short-circuits on
     * `text.isNotBlank()`, and `resolveCursorGlyph` never emits a blank glyph.)
     */
    @Test
    fun anUnderlinedCellKeepsItsUnderlineUnderTheCursor() {
        fun bluePixels(underline: Boolean): Int {
            val pixels = draw(width = 12, height = 20) {
                with(TerminalCanvasRenderer) {
                    renderCursorOverlay(
                        cursorVisible = true,
                        cursorBlinkVisible = true,
                        cursorShape = CursorShape.STEADY_BLOCK,
                        cursorX = 0,
                        cursorY = 1,
                        scrollOffset = 0,
                        cellWidth = 12f,
                        cellHeight = 20f,
                        isFocused = true,
                        cursorColor = Color.Red,
                        cursorGlyph = CursorGlyph("l", isBold = false, isItalic = false, isUnderline = underline),
                        cursorTextColor = Color.Blue,
                        glyphFontFamily = FontFamily.Monospace,
                        glyphFontSize = 14f,
                        glyphMeasurer = glyphMeasurer,
                    )
                }
            }.toPixelMap()
            var n = 0
            for (x in 0 until 12) for (y in 0 until 20) if (pixels[x, y].blue > 0.5f) n++
            return n
        }

        val plain = bluePixels(underline = false)
        val underlined = bluePixels(underline = true)
        assertTrue(plain > 0, "the glyph itself should paint")
        assertTrue(
            underlined > plain,
            "an underlined cell must keep its underline ($underlined vs $plain px)",
        )
    }
}
