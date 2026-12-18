package ai.rever.bossterm.compose.rendering

import ai.rever.bossterm.terminal.model.image.ImageDecodeLimits

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ai.rever.bossterm.compose.SelectionMode
import ai.rever.bossterm.compose.hyperlinks.Hyperlink
import ai.rever.bossterm.compose.settings.TerminalSettings
import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import ai.rever.bossterm.compose.util.ColorUtils
import ai.rever.bossterm.terminal.CursorShape
import ai.rever.bossterm.terminal.model.TerminalLine
import ai.rever.bossterm.terminal.model.pool.VersionedBufferSnapshot
import ai.rever.bossterm.terminal.model.image.ImageCell
import ai.rever.bossterm.terminal.model.image.TerminalImage
import ai.rever.bossterm.terminal.util.CharUtils
import ai.rever.bossterm.terminal.util.ColumnConversionUtils
import ai.rever.bossterm.terminal.util.GraphemeUtils
import ai.rever.bossterm.terminal.util.UnicodeConstants
import ai.rever.bossterm.terminal.TextStyle as BossTextStyle
import org.jetbrains.skia.FontMgr
import kotlin.math.floor

/**
 * Holds all the state needed for terminal rendering.
 * Passed to the renderer to avoid long parameter lists.
 */
data class RenderingContext(
    // Buffer and dimensions
    val bufferSnapshot: VersionedBufferSnapshot,
    val cellWidth: Float,
    val cellHeight: Float,
    val baseCellHeight: Float,
    val cellBaseline: Float,

    // Scroll and visible area
    val scrollOffset: Int,
    val visibleCols: Int,
    val visibleRows: Int,

    // Font and text
    val textMeasurer: TextMeasurer,
    val measurementFontFamily: FontFamily,
    val fontSize: Float,

    // Settings
    val settings: TerminalSettings,
    val ambiguousCharsAreDoubleWidth: Boolean,

    // Selection state
    val selectionStart: Pair<Int, Int>?,
    val selectionEnd: Pair<Int, Int>?,
    val selectionMode: SelectionMode,

    // Search state
    val searchVisible: Boolean,
    val searchQuery: String,
    val searchMatches: List<Pair<Int, Int>>,
    val currentMatchIndex: Int,

    // Cursor state
    val cursorX: Int,
    val cursorY: Int,
    val cursorVisible: Boolean,
    val cursorBlinkVisible: Boolean,
    val cursorShape: CursorShape?,
    val cursorColor: Color?,
    val isFocused: Boolean,

    // Hyperlink state
    val hoveredHyperlink: Hyperlink?,
    val isModifierPressed: Boolean,

    // Blink state
    val slowBlinkVisible: Boolean,
    val rapidBlinkVisible: Boolean,

    // Optional write-back probe so the caller can learn whether the visible
    // region actually contains blink-attributed text this frame, without a
    // second scan. Index 0 = a SLOW_BLINK cell was drawn, index 1 = a
    // RAPID_BLINK cell was drawn. The caller resets it before each render and
    // reads it after; left null by callers that don't care (e.g. tests).
    val blinkProbe: BooleanArray? = null,

    // Cell-based image rendering (images flow with text)
    val imageDataById: Map<Long, TerminalImage> = emptyMap(),
    val terminalWidthCells: Int = 80,
    val terminalHeightCells: Int = 24,

    // Command blocks resolved to on-screen rows for this frame (empty when the
    // feature is disabled, so the gutter pass is a no-op).
    val commandBlocks: List<RenderableBlock> = emptyList()
)

/**
 * A command block resolved to on-screen rows for the current frame.
 *
 * @property startRow first on-screen row of the block (inclusive, 0-based)
 * @property endRow row just past the block's last line (exclusive)
 * @property color gutter color derived from the block's exit state
 */
data class RenderableBlock(
    val startRow: Int,
    val endRow: Int,
    val color: Color
)

/**
 * A glyph an opaque block cursor may repaint on top of itself, carrying the
 * attributes the text pass would have drawn it with.
 *
 * Built by `resolveCursorGlyph`, which owns every decision about whether a cell
 * may be repainted at all.
 */
data class CursorGlyph(
    val text: String,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isUnderline: Boolean,
    /**
     * Which SGR text-blink clock this glyph follows, if any.
     *
     * Recorded rather than applied at resolve time so the gate can live in the overlay's DRAW
     * lambda. Resolution happens in the apply phase, which is outside `observeReads` - a clock
     * read there subscribes nothing, so the glyph would keep painting after the text pass had
     * blinked it away.
     */
    val blink: GlyphBlink = GlyphBlink.NONE,
)

/** The SGR blink attribute a repainted cursor glyph carries. */
enum class GlyphBlink {
    NONE,
    SLOW,
    RAPID;

    /**
     * Whether a glyph with this attribute is showing, given the two clocks.
     *
     * Callers in a Compose draw phase should test [NONE] first: both arguments are evaluated
     * here, so an unattributed glyph would otherwise subscribe its layer to two clocks that
     * cannot affect it. That is a property of the call site, not of this function, which is why
     * the check lives there rather than being duplicated into a second predicate.
     */
    fun isVisible(slowVisible: Boolean, rapidVisible: Boolean): Boolean = when (this) {
        NONE -> true
        SLOW -> slowVisible
        RAPID -> rapidVisible
    }
}

/**
 * Whether this shape's caret is drawn on the caret blink clock.
 *
 * [renderCursorOverlay] consults the clock only for the BLINK_* shapes, so a reader that wants
 * to avoid subscribing to it needlessly can ask here first.
 */
fun CursorShape?.isBlinkingShape(): Boolean = when (this) {
    CursorShape.BLINK_BLOCK, CursorShape.BLINK_UNDERLINE, CursorShape.BLINK_VERTICAL_BAR -> true
    else -> false
}

/**
 * Result of analyzing a character for rendering purposes.
 * Encapsulates surrogate pair handling, double-width detection, and variation selector info.
 *
 * ## Width Properties (evaluated in order)
 *
 * @property isWcwidthDoubleWidth True if the character is double-width by any of:
 *   - `wcwidth()` returns 2 (CJK, fullwidth forms)
 *   - A DWC marker follows the base grapheme (buffer-level marking)
 *   - A variation selector at col+1 has DWC at col+2 (emoji+VS layout)
 *
 * @property isBaseDoubleWidth True when [isWcwidthDoubleWidth] is true.
 *   Supplementary-plane code points are not inherently wide: in particular,
 *   Nerd Font glyphs in the supplementary private-use area are one cell by default.
 *
 * @property isDoubleWidth True if:
 *   - [isBaseDoubleWidth] is true, OR
 *   - Character has a variation selector (emoji presentation)
 *   This is the final width determination used for rendering and cursor movement.
 *
 * @property visualWidth The actual cell count (1 or 2), derived from [isDoubleWidth].
 */
data class CharacterAnalysis(
    val actualCodePoint: Int,
    val lowSurrogate: Char?,
    val charTextToRender: String,
    val isWcwidthDoubleWidth: Boolean,
    val isBaseDoubleWidth: Boolean,
    val hasVariationSelector: Boolean,
    val isEmojiWithVariationSelector: Boolean,
    val isDoubleWidth: Boolean,
    val visualWidth: Int,
    // Character classification for font selection
    val isCursiveOrMath: Boolean,
    val isTechnicalSymbol: Boolean,
    val isEmojiOrWideSymbol: Boolean,
    val isBraille: Boolean
)

/**
 * Analyze a character at the given column position for rendering.
 * Handles surrogate pairs, double-width detection, and variation selectors.
 * This is shared between renderBackgrounds() and renderText() to avoid duplication.
 *
 * ## Edge Cases
 * - **Orphaned high surrogate**: If a high surrogate appears without a matching low surrogate
 *   (e.g., at line boundary), it renders as-is. The font will typically display U+FFFD
 *   (replacement character) or a placeholder glyph. This is intentional - the terminal
 *   buffer may legitimately contain orphaned surrogates from incomplete writes.
 *
 * - **DWC marker between surrogates**: Some buffer layouts place a DWC marker between
 *   high and low surrogates: [High][DWC][Low]. This is handled by checking col+2 when
 *   col+1 contains a DWC marker.
 */
fun analyzeCharacter(
    char: Char,
    line: TerminalLine,
    col: Int,
    width: Int,
    ambiguousCharsAreDoubleWidth: Boolean
): CharacterAnalysis {
    val charAtCol1 = if (col + 1 < width) line.charAt(col + 1) else null
    val charAtCol2 = if (col + 2 < width) line.charAt(col + 2) else null

    // Handle surrogate pairs
    val lowSurrogate = if (Character.isHighSurrogate(char)) {
        when {
            charAtCol1 != null && Character.isLowSurrogate(charAtCol1) -> charAtCol1
            charAtCol1 == CharUtils.DWC && charAtCol2 != null && Character.isLowSurrogate(charAtCol2) -> charAtCol2
            else -> null
        }
    } else null

    val actualCodePoint = if (lowSurrogate != null && Character.isLowSurrogate(lowSurrogate)) {
        Character.toCodePoint(char, lowSurrogate)
    } else char.code

    val charTextToRender = if (lowSurrogate != null && Character.isLowSurrogate(lowSurrogate)) {
        "$char$lowSurrogate"
    } else {
        char.toString()
    }

    // Double-width detection
    val wcwidthResult = char != ' ' && char != '\u0000' &&
        CharUtils.isDoubleWidthCharacter(actualCodePoint, ambiguousCharsAreDoubleWidth)

    // Scan through surrogate pairs/grapheme extenders for the buffer's DWC marker.
    // Keep the BMP emoji+VS check because that layout starts with a non-surrogate:
    // ⚠️ is stored as [⚠][FE0F][DWC].
    val hasVariationSelectorAtCol1 = charAtCol1 != null && UnicodeConstants.isVariationSelector(charAtCol1)
    val isWcwidthDoubleWidth = ColumnConversionUtils.getCharacterVisualWidth(line, col, width) == 2 ||
        (hasVariationSelectorAtCol1 && charAtCol2 == CharUtils.DWC) ||
        wcwidthResult

    // Match the buffer and iTerm2: supplementary characters are wide only when
    // Unicode width data, the ambiguous-width setting, or a DWC marker says so.
    val isBaseDoubleWidth = isWcwidthDoubleWidth

    // Check for variation selector - handle both DWC and non-DWC cases
    val nextCharOffset = if (isWcwidthDoubleWidth) 2 else 1
    val nextChar = if (col + nextCharOffset < width) line.charAt(col + nextCharOffset) else null
    val hasVariationSelector = (nextChar != null && UnicodeConstants.isVariationSelector(nextChar)) ||
        hasVariationSelectorAtCol1
    val isEmojiWithVariationSelector = hasVariationSelector

    val isDoubleWidth = isBaseDoubleWidth || isEmojiWithVariationSelector
    val visualWidth = if (isDoubleWidth) 2 else 1

    // Character classification for font selection
    val isCursiveOrMath = actualCodePoint in 0x1D400..0x1D7FF
    val isTechnicalSymbol = actualCodePoint in 0x23E9..0x23FF
    // Braille Patterns get an explicit fallback (issue #407): macOS resolves the
    // "Apple Braille" family to AppleBraille-Outline6Dot under newer Skiko, which draws
    // hollow outlines at the dot positions the pattern does NOT set. A Codex spinner then
    // shows a full six-dot grid instead of one moving dot.
    val isBraille = actualCodePoint in 0x2800..0x28FF
    // Use shared emoji detection to ensure renderer is consistent with buffer DWC markers
    val isEmojiOrWideSymbol = ai.rever.bossterm.terminal.util.GraphemeUtils.isEmojiPresentation(actualCodePoint)

    return CharacterAnalysis(
        actualCodePoint = actualCodePoint,
        lowSurrogate = lowSurrogate,
        charTextToRender = charTextToRender,
        isWcwidthDoubleWidth = isWcwidthDoubleWidth,
        isBaseDoubleWidth = isBaseDoubleWidth,
        hasVariationSelector = hasVariationSelector,
        isEmojiWithVariationSelector = isEmojiWithVariationSelector,
        isDoubleWidth = isDoubleWidth,
        visualWidth = visualWidth,
        isCursiveOrMath = isCursiveOrMath,
        isTechnicalSymbol = isTechnicalSymbol,
        isEmojiOrWideSymbol = isEmojiOrWideSymbol,
        isBraille = isBraille
    )
}

/**
 * Per-frame cache of [CharacterAnalysis] so the text pass can reuse the analysis the
 * background pass already computed, indexed by (row, col).
 *
 * Backed by a flat array rather than a `Map<Pair<Int,Int>, …>`: the old map allocated a
 * boxed `Pair` (plus two boxed Ints) and a HashMap node for every visible cell on every
 * frame — thousands of short-lived allocations per redraw during bulk output. A new
 * instance is allocated per render call (so it stays thread-safe on the shared renderer
 * object, and starts all-null with no reset needed), but that is a single array
 * allocation instead of per-cell churn. Lines containing multi-unit graphemes
 * can have buffer columns beyond `visibleCols`; out-of-range access is treated
 * as a miss so callers fall back to recomputing, exactly like the old map.
 */
private class AnalysisCache(private val rows: Int, private val cols: Int) {
    private val data: Array<CharacterAnalysis?> =
        arrayOfNulls(if (rows > 0 && cols > 0) rows * cols else 0)

    operator fun set(row: Int, col: Int, analysis: CharacterAnalysis) {
        if (row in 0 until rows && col in 0 until cols) data[row * cols + col] = analysis
    }

    operator fun get(row: Int, col: Int): CharacterAnalysis? =
        if (row in 0 until rows && col in 0 until cols) data[row * cols + col] else null
}

/**
 * Cache key for text measurements (issue #147 - special character rendering optimization).
 * Includes all factors that affect measurement: text content, font family, size, and style.
 */
data class MeasurementCacheKey(
    val text: String,
    val fontFamilyHash: Int,
    val fontSize: Float,
    val isBold: Boolean,
    val isItalic: Boolean
)

/**
 * Cached measurement result with dimensions needed for character rendering.
 */
data class CachedMeasurement(
    val width: Float,
    val height: Float,
    val firstBaseline: Float
)

internal data class ImageCellGrid(val columns: Int, val rows: Int)

/**
 * The source and destination rectangle for one terminal image cell.
 *
 * Keeping this calculation shared between the text pass and cursor pass is
 * important: the cursor uses the image cell's alpha as an occlusion mask, so
 * even a resized/re-fitted image must line up with the pixels already drawn by
 * the text canvas.
 */
data class ImageCellSlice(
    val bitmap: ImageBitmap,
    val srcOffset: androidx.compose.ui.unit.IntOffset,
    val srcSize: androidx.compose.ui.unit.IntSize,
    val dstOffset: androidx.compose.ui.unit.IntOffset,
    val dstSize: androidx.compose.ui.unit.IntSize,
)

/**
 * Re-fit an image's baked cell footprint to the columns reachable in the live
 * pane while preserving its cell-grid aspect ratio.
 */
internal fun refitImageCellGrid(
    totalColumns: Int,
    totalRows: Int,
    anchorColumn: Int,
    visibleColumns: Int
): ImageCellGrid {
    val safeColumns = totalColumns.coerceAtLeast(1)
    val safeRows = totalRows.coerceAtLeast(1)
    // A negative anchor means the image is clipped on the left. Count those
    // virtual off-screen cells intentionally so the remaining slice indices stay
    // aligned with the original image grid rather than re-fitting a second time.
    val availableColumns = (visibleColumns - anchorColumn).coerceAtLeast(1)
    if (safeColumns <= availableColumns) return ImageCellGrid(safeColumns, safeRows)

    val fittedRows = ((safeRows * availableColumns + safeColumns / 2) / safeColumns).coerceAtLeast(1)
    return ImageCellGrid(availableColumns, fittedRows)
}

internal fun imageCellSlice(
    imageCell: ImageCell,
    bitmap: ImageBitmap,
    visualColumn: Int,
    screenRow: Int,
    visibleColumns: Int,
    cellWidth: Float,
    cellHeight: Float,
): ImageCellSlice? {
    val anchorColumn = visualColumn - imageCell.cellX
    val effectiveGrid = refitImageCellGrid(
        totalColumns = imageCell.totalCellsX,
        totalRows = imageCell.totalCellsY,
        anchorColumn = anchorColumn,
        visibleColumns = visibleColumns,
    )
    val effectiveColumns = effectiveGrid.columns
    val effectiveRows = effectiveGrid.rows
    if (imageCell.cellX !in 0 until effectiveColumns || imageCell.cellY !in 0 until effectiveRows) {
        return null
    }

    val srcX1 = imageCell.cellX * bitmap.width / effectiveColumns
    val srcX2 = (imageCell.cellX + 1) * bitmap.width / effectiveColumns
    val srcY1 = imageCell.cellY * bitmap.height / effectiveRows
    val srcY2 = (imageCell.cellY + 1) * bitmap.height / effectiveRows
    val dstX1 = (visualColumn * cellWidth).toInt()
    val dstX2 = ((visualColumn + 1) * cellWidth).toInt()
    val dstY1 = (screenRow * cellHeight).toInt()
    val dstY2 = ((screenRow + 1) * cellHeight).toInt()

    return ImageCellSlice(
        bitmap = bitmap,
        srcOffset = androidx.compose.ui.unit.IntOffset(srcX1, srcY1),
        srcSize = androidx.compose.ui.unit.IntSize(
            (srcX2 - srcX1).coerceAtLeast(1),
            (srcY2 - srcY1).coerceAtLeast(1),
        ),
        dstOffset = androidx.compose.ui.unit.IntOffset(dstX1, dstY1),
        dstSize = androidx.compose.ui.unit.IntSize(
            (dstX2 - dstX1).coerceAtLeast(1),
            (dstY2 - dstY1).coerceAtLeast(1),
        ),
    )
}

/**
 * How much of a batched run actually needs shaping.
 *
 * A blank draws no glyph, so trailing blanks are invisible and laying them out is pure
 * cost - and a run that is nothing but blanks need not be drawn at all. An underlined run
 * is the exception: there the blanks carry the rule, so the full length stands.
 *
 * Separated out because this is the one place the blank-batching change could drop a
 * character that should have been drawn.
 */
internal fun visibleRunLength(text: CharSequence, underlined: Boolean): Int {
    if (underlined) return text.length
    var length = text.length
    while (length > 0 && text[length - 1] == ' ') length--
    return length
}

/**
 * True when no multi-cell grapheme cluster can begin at, or reach into, [col].
 *
 * ZWJ (U+200D), the skin-tone modifiers (U+1F3FB..U+1F3FF) and the regional indicators
 * (U+1F1E6..U+1F1FF) are all non-ASCII, and all three can only reach this cell from
 * `col..col + 2`: `checkFollowingSkinTone` looks one ahead and steps over a DWC marker, and
 * `checkRegionalIndicatorSequence` requires the indicator to sit at `col` itself. Past the
 * end of the line there is no character, so nothing can attach there either.
 */
internal fun isPlainAsciiRun(line: TerminalLine, col: Int, bufferLimit: Int): Boolean {
    for (i in col..col + 2) {
        if (i >= bufferLimit) return true
        if (line.charAt(i).code >= 0x80) return false
    }
    return true
}

/**
 * Terminal canvas renderer that handles all drawing operations.
 * Separates rendering logic from the composable for better maintainability.
 */
object TerminalCanvasRenderer {

    /**
     * LRU cache for text measurements (issue #147 - special character rendering optimization).
     * Caches TextMeasurer results to avoid expensive measure() calls for repeated characters.
     * 256-entry capacity is sized for typical terminal usage (special chars + common glyphs).
     * Thread-safe: synchronized access for multi-window scenarios.
     */
    private val measurementCache = object : LinkedHashMap<MeasurementCacheKey, CachedMeasurement>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<MeasurementCacheKey, CachedMeasurement>): Boolean {
            return size > 256
        }
    }
    private val measurementCacheLock = Any()

    /**
     * ThreadLocal StringBuilder for emoji+variation selector concatenation.
     * Avoids allocating new strings in the hot rendering path (issue #143).
     */
    private val emojiVsBuilder = ThreadLocal.withInitial { StringBuilder(8) }

    /**
     * ThreadLocal StringBuilder for ZWJ sequence text extraction.
     * Avoids allocating new strings when checking for ZWJ sequences (issue #143).
     */
    private val zwjCheckBuilder = ThreadLocal.withInitial { StringBuilder(40) }

    /**
     * Builds emoji text with variation selector using ThreadLocal StringBuilder.
     * Avoids string concatenation allocation in hot path.
     */
    private fun buildEmojiWithVS(base: String, vs: Char): String {
        val builder = emojiVsBuilder.get()
        builder.setLength(0)
        builder.append(base)
        builder.append(vs)
        return builder.toString()
    }

    /**
     * Clear the measurement cache. Should be called when font size or font family changes.
     * Thread-safe.
     */
    fun invalidateMeasurementCache() {
        synchronized(measurementCacheLock) {
            measurementCache.clear()
        }
    }

    /**
     * Get a cached measurement or compute and cache it.
     * Thread-safe for multi-window scenarios where multiple canvases may render concurrently.
     */
    private fun getCachedMeasurement(
        ctx: RenderingContext,
        text: String,
        fontFamily: FontFamily,
        style: TextStyle
    ): CachedMeasurement {
        val key = MeasurementCacheKey(
            text = text,
            fontFamilyHash = fontFamily.hashCode(),
            fontSize = ctx.fontSize,
            isBold = style.fontWeight == FontWeight.Bold,
            isItalic = style.fontStyle == androidx.compose.ui.text.font.FontStyle.Italic
        )

        synchronized(measurementCacheLock) {
            return measurementCache.getOrPut(key) {
                val measurement = ctx.textMeasurer.measure(text, style)
                CachedMeasurement(
                    width = measurement.size.width.toFloat(),
                    height = measurement.size.height.toFloat(),
                    firstBaseline = measurement.firstBaseline
                )
            }
        }
    }

    /**
     * [drawText] that skips glyphs whose [topLeft] falls outside the canvas.
     *
     * Compose's `drawText(textMeasurer, …)` lays the text out with
     * `maxWidth = canvasWidth - topLeft.x` / `maxHeight = canvasHeight - topLeft.y`
     * (unclamped), so a topLeft past the right/bottom edge produces negative
     * constraints and `Constraints()` throws IllegalArgumentException
     * ("maxWidth must be >= than minWidth…"), killing the whole window.
     *
     * That happens whenever visual columns outrun the canvas: glyphs the buffer
     * stores in one cell but the renderer draws two cells wide (emoji, ambiguous-
     * width symbols) push `visualCol` past `visibleCols`, which is clamped in
     * BUFFER columns. At full window width the overshoot stays inside the canvas;
     * shrink the window (live resize, the update banner squeezing the terminal)
     * and the drawn x crosses the edge → crash. Such glyphs are clipped by the
     * canvas anyway, so skipping them is visually identical.
     *
     * The `>=` check is slightly stricter than the throw condition: a glyph
     * exactly on the edge would measure at zero-width constraints without
     * throwing, but it renders nothing, so it is skipped too.
     */
    internal fun DrawScope.drawTextClipped(
        textMeasurer: TextMeasurer,
        text: String,
        topLeft: Offset,
        style: TextStyle
    ) {
        if (topLeft.x >= size.width || topLeft.y >= size.height) return
        FrameLatencyProbe.countDrawCall()
        drawText(
            textMeasurer = textMeasurer,
            text = text,
            topLeft = topLeft,
            style = style
        )
    }

    /**
     * Main rendering entry point. Renders the entire terminal buffer.
     * Uses a 3-pass system:
     * - Pass 1: Draw all backgrounds (and cache character analysis)
     * - Pass 2: Draw all text (reuse cached analysis)
     * - Pass 3: Draw overlays (hyperlinks, search, selection, cursor)
     *
     */
    fun DrawScope.renderTerminal(ctx: RenderingContext) {
        val probeStart = FrameLatencyProbe.beginFrame()
        try {
            renderTerminalPasses(ctx)
        } finally {
            FrameLatencyProbe.endFrame(probeStart)
        }
    }

    private fun DrawScope.renderTerminalPasses(ctx: RenderingContext) {
        // Cache character analysis to avoid redundant computation between passes
        val analysisCache = AnalysisCache(ctx.visibleRows, ctx.visibleCols)

        // Pass 1: Draw backgrounds and populate analysis cache
        renderBackgrounds(ctx, analysisCache)

        // Pass 1.25: Command-block gutter bars. Drawn before text so glyphs paint
        // over the thin left-edge bar (it shows through the column's left bearing).
        renderCommandBlockGutter(ctx)

        // Pass 1.5: search and selection, both BEFORE text so glyphs stay crisp.
        // Search first, so that if the mutual exclusion below is ever lifted,
        // selection (the user's live gesture) wins the overlap.
        if (ctx.searchVisible && ctx.searchMatches.isNotEmpty()) {
            renderSearchHighlight(ctx)
        }
        // Still mutually exclusive with an active search. That predates this change;
        // it is now a choice made in one phase rather than a side effect of the two
        // highlights living in different ones.
        if (ctx.selectionStart != null && ctx.selectionEnd != null &&
            !(ctx.searchVisible && ctx.searchMatches.isNotEmpty())) {
            renderSelectionHighlight(ctx)
        }

        // Pass 2: Draw text (reuse cached analysis)
        renderText(ctx, analysisCache)

        // Pass 3: Draw overlays (hyperlinks, search - but NOT selection or cursor).
        // The cursor is drawn in its own overlay Canvas (see renderCursorOverlay) so its
        // blink doesn't re-run this whole pass.
        renderOverlays(ctx)
    }

    /**
     * Pass 1.25: draw the command-block gutter at the content canvas's right edge.
     * It overlays each visible block without changing the text origin.
     * No-op when [RenderingContext.commandBlocks] is empty (feature disabled).
     */
    private fun DrawScope.renderCommandBlockGutter(ctx: RenderingContext) {
        if (ctx.commandBlocks.isEmpty()) return
        // The content canvas already excludes the outer margin and scrollbar.
        // Reserve no additional scrollbar space inside this coordinate system.
        val width = ctx.settings.commandBlockGutterWidth.dp.toPx()
        val x = (size.width - width).coerceAtLeast(0f)
        val tintBackground = ctx.settings.commandBlockHighlightBackground
        val snapshot = ctx.bufferSnapshot
        val cols = ctx.visibleCols

        // A visible row is blank if every cell is empty/space. Used to trim the
        // prompt-spacing and trailing blank lines that OSC-133 marks land on, so
        // the highlight hugs the actual prompt+command+output (and adjacent blocks
        // don't visually merge across the gap between them).
        fun rowBlank(screenRow: Int): Boolean {
            val line = snapshot.getLine(screenRow - ctx.scrollOffset)
            for (c in 0 until cols) {
                val ch = line.charAt(c)
                if (ch != ' ' && ch != CharUtils.EMPTY_CHAR) return false
            }
            return true
        }

        for (block in ctx.commandBlocks) {
            if (block.color.alpha == 0f) continue // transparent (e.g. success) = no bar/tint
            var startScreen = block.startRow.coerceIn(0, ctx.visibleRows)
            var endScreen = block.endRow.coerceIn(0, ctx.visibleRows) // exclusive
            while (endScreen > startScreen && rowBlank(endScreen - 1)) endScreen--
            while (startScreen < endScreen && rowBlank(startScreen)) startScreen++
            if (endScreen <= startScreen) continue

            val top = kotlin.math.floor(startScreen * ctx.cellHeight)
            val bottom = kotlin.math.floor(endScreen * ctx.cellHeight)
            val height = (bottom - top).coerceAtLeast(ctx.cellHeight)
            if (top > size.height || top + height < 0f) continue
            // Faint full-row tint behind the block (drawn before text so it stays subtle).
            if (tintBackground) {
                drawRect(
                    color = block.color.copy(alpha = 0.12f),
                    topLeft = Offset(0f, top),
                    size = Size(size.width, height)
                )
            }
            // Solid gutter bar on the right edge.
            drawRect(
                color = block.color,
                topLeft = Offset(x, top),
                size = Size(width, height)
            )
        }
    }

    /**
     * Pass 1: Render all cell backgrounds.
     * Populates the analysis cache for reuse in renderText().
     */
    private fun DrawScope.renderBackgrounds(ctx: RenderingContext, analysisCache: AnalysisCache) {
        val snapshot = ctx.bufferSnapshot

        for (row in 0 until ctx.visibleRows) {
            val lineIndex = row - ctx.scrollOffset
            val line = snapshot.getLine(lineIndex)

            var col = 0
            var visualCol = 0  // Track visual position separately from buffer position
            val bufferLimit = maxOf(ctx.visibleCols, line.length())
            while (col < bufferLimit && visualCol < ctx.visibleCols) {
                val char = line.charAt(col)
                val style = line.getStyleAt(col)

                // Special handling for ZWJ: skip all characters until DWC
                // ZWJ sequences like 👨‍💻 are: [emoji1][ZWJ][emoji2][DWC]
                // We already rendered emoji1, now skip ZWJ and everything after until DWC
                if (char.code == UnicodeConstants.ZWJ) {
                    col++
                    while (col < bufferLimit && line.charAt(col) != CharUtils.DWC) {
                        col++
                    }
                    continue
                }

                // Use shared skip logic for simple cases (DWC, variation selectors,
                // low surrogates, skin tones, gender symbols after ZWJ)
                val skipResult = ColumnConversionUtils.shouldSkipChar(line, col, bufferLimit)
                if (skipResult.shouldSkip) {
                    col += skipResult.colsToAdvance
                    continue
                }

                // Handle Regional Indicator sequences (flag emoji) as a single unit
                // Flags like 🇺🇸 are two Regional Indicators that should render as one 2-cell glyph
                val flagColCount = checkRegionalIndicatorSequence(line, col, bufferLimit)
                if (flagColCount > 0) {
                    val x = kotlin.math.floor(visualCol * ctx.cellWidth)
                    val y = kotlin.math.floor(row * ctx.cellHeight)

                    // Get attributes for background
                    val isInverse = style?.hasOption(BossTextStyle.Option.INVERSE) ?: false
                    val baseFg = style?.foreground?.let { ColorUtils.convertTerminalColor(it) }
                        ?: ctx.settings.defaultForegroundColor
                    val baseBg = style?.background?.let { ColorUtils.convertTerminalColor(it) }
                        ?: ctx.settings.defaultBackgroundColor
                    val bgColor = if (isInverse) baseFg else baseBg

                    // Draw 2-cell background for the flag
                    if (bgColor != ctx.settings.defaultBackgroundColor) {
                        val nextVisualCol = visualCol + 2
                        val nextX = kotlin.math.ceil(nextVisualCol * ctx.cellWidth)
                        val bgWidth = nextX - x
                        val nextRow = row + 1
                        val nextY = kotlin.math.ceil(nextRow * ctx.cellHeight)
                        val bgHeight = if (ctx.settings.fillBackgroundInLineSpacing) {
                            nextY - y
                        } else {
                            ctx.baseCellHeight
                        }
                        drawRect(
                            color = bgColor,
                            topLeft = Offset(x.toFloat(), y.toFloat()),
                            size = Size(bgWidth.toFloat(), bgHeight.toFloat())
                        )
                    }

                    // Skip all chars in the flag sequence using the exact count returned
                    col += flagColCount
                    visualCol += 2
                    continue
                }

                // Round to pixel boundaries to avoid anti-aliasing artifacts
                // Use visualCol for x position to match renderText
                val x = kotlin.math.floor(visualCol * ctx.cellWidth)
                val y = kotlin.math.floor(row * ctx.cellHeight)

                // Use shared character analysis helper and cache the result
                val analysis = analyzeCharacter(char, line, col, bufferLimit, ctx.ambiguousCharsAreDoubleWidth)
                analysisCache[row, col] = analysis

                // Get attributes
                val isInverse = style?.hasOption(BossTextStyle.Option.INVERSE) ?: false

                // Apply defaults FIRST, then swap if INVERSE
                val baseFg = style?.foreground?.let { ColorUtils.convertTerminalColor(it) }
                    ?: ctx.settings.defaultForegroundColor
                val baseBg = style?.background?.let { ColorUtils.convertTerminalColor(it) }
                    ?: ctx.settings.defaultBackgroundColor

                // THEN swap if INVERSE attribute is set
                val bgColor = if (isInverse) baseFg else baseBg

                // Skip drawing if background matches default (canvas already has default bg)
                if (bgColor != ctx.settings.defaultBackgroundColor) {
                    // Calculate background dimensions using visual positions
                    val nextVisualCol = visualCol + analysis.visualWidth
                    val nextX = kotlin.math.ceil(nextVisualCol * ctx.cellWidth)
                    val bgWidth = nextX - x
                    val nextRow = row + 1
                    val nextY = kotlin.math.ceil(nextRow * ctx.cellHeight)
                    val bgHeight = if (ctx.settings.fillBackgroundInLineSpacing) {
                        nextY - y
                    } else {
                        ctx.baseCellHeight
                    }
                    drawRect(
                        color = bgColor,
                        topLeft = Offset(x.toFloat(), y.toFloat()),
                        size = Size(bgWidth.toFloat(), bgHeight.toFloat())
                    )
                }

                // Advance buffer position (must match renderText col advancement)
                col++
                if (analysis.isWcwidthDoubleWidth) col++  // Skip DWC marker
                if (analysis.isEmojiWithVariationSelector) col++  // Skip variation selector
                if (analysis.lowSurrogate != null) col++  // Skip low surrogate

                // Advance visual position
                visualCol += analysis.visualWidth
            }
        }
    }

    /**
     * Pass 2: Render all text with proper font handling.
     * Reuses character analysis from the cache populated by renderBackgrounds().
     */
    private fun DrawScope.renderText(ctx: RenderingContext, analysisCache: AnalysisCache) {
        val snapshot = ctx.bufferSnapshot

        // Memoize TextStyle for the duration of this frame, keyed by foreground color
        // (raw ULong, lossless) with the 4 bold/italic combinations in a small array.
        // fontFamily/fontSize are constant for the whole render, so they need not be in
        // the key. Without this, flushBatch() built a fresh TextStyle (and its internal
        // SpanStyle/ParagraphStyle) for every style run on every row on every frame.
        // Frame-local so it stays thread-safe on the shared renderer object.
        val textStyleCache = HashMap<Long, Array<TextStyle?>>()

        for (row in 0 until ctx.visibleRows) {
            val lineIndex = row - ctx.scrollOffset
            val line = snapshot.getLine(lineIndex)

            // Text batching state
            val batchText = StringBuilder()
            var batchStartCol = 0
            var batchFgColor: Color? = null
            var batchIsBold = false
            var batchIsItalic = false
            var batchIsUnderline = false

            // Helper function to flush accumulated batch
            fun flushBatch() {
                if (batchText.isNotEmpty()) {
                    val x = batchStartCol * ctx.cellWidth
                    val y = row * ctx.cellHeight

                    val resolvedColor = batchFgColor ?: ctx.settings.defaultForegroundColor
                    val variants = textStyleCache.getOrPut(resolvedColor.value.toLong()) {
                        arrayOfNulls(4)
                    }
                    val variantIndex = (if (batchIsBold) 2 else 0) or (if (batchIsItalic) 1 else 0)
                    val textStyle = variants[variantIndex] ?: TextStyle(
                        color = resolvedColor,
                        fontFamily = ctx.measurementFontFamily,
                        fontSize = ctx.fontSize.sp,
                        fontWeight = if (batchIsBold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (batchIsItalic) androidx.compose.ui.text.font.FontStyle.Italic
                            else androidx.compose.ui.text.font.FontStyle.Normal
                    ).also { variants[variantIndex] = it }

                    // A blank paints nothing unless the run is underlined, so a run that is
                    // only blanks, or that trails off into them, is asking the shaper to lay
                    // out invisible cells. Trim before layout; the underline below deliberately
                    // keeps the full width so an underlined gap still gets its rule.
                    val drawLength = visibleRunLength(batchText, batchIsUnderline)
                    if (drawLength > 0) {
                        drawTextClipped(
                            textMeasurer = ctx.textMeasurer,
                            text = batchText.substring(0, drawLength),
                            topLeft = Offset(x, y),
                            style = textStyle
                        )
                    }

                    // Draw underline for entire batch if needed
                    if (batchIsUnderline) {
                        val underlineY = y + ctx.cellHeight - 2f
                        val underlineWidth = batchText.length * ctx.cellWidth
                        drawLine(
                            color = batchFgColor ?: Color.White,
                            start = Offset(x, underlineY),
                            end = Offset(x + underlineWidth, underlineY),
                            strokeWidth = 1f
                        )
                    }

                    batchText.clear()
                }
            }

            var col = 0
            var visualCol = 0
            val bufferLimit = maxOf(ctx.visibleCols, line.length())

            while (col < bufferLimit && visualCol < ctx.visibleCols) {
                // Check for image cell first (cell-based image rendering)
                // Image-cell keys are terminal visual columns. On pure image rows
                // buffer and visual columns coincide; using visualCol here also
                // preserves that invariant when UTF-16 text precedes a placeholder.
                val imageCell = line.getImageCellAt(visualCol)
                if (imageCell != null) {
                    // Flush any pending text batch before rendering image cell
                    flushBatch()

                    // Render this cell's portion of the image
                    val image = ctx.imageDataById[imageCell.imageId]
                    if (image != null) {
                        val bitmap = ImageRenderer.getOrDecodeImage(image)
                        if (bitmap == null && ImageRenderer.failed(image) &&
                            imageCell.cellX == 0 && imageCell.cellY == 0) {
                            drawTextClipped(
                                ctx.textMeasurer, ImageDecodeLimits.REJECTION_MESSAGE,
                                Offset(visualCol * ctx.cellWidth, row * ctx.cellHeight),
                                TextStyle(color = Color.Red, fontSize = ctx.fontSize.sp),
                            )
                        }
                        if (bitmap != null) {
                            // The footprint is a one-time snapshot of the insertion grid. Re-fit
                            // against the live width, then use the same slice calculation as the
                            // cursor occlusion pass so animated image pixels and cursor masking align.
                            imageCellSlice(
                                imageCell = imageCell,
                                bitmap = bitmap,
                                visualColumn = visualCol,
                                screenRow = row,
                                visibleColumns = ctx.visibleCols,
                                cellWidth = ctx.cellWidth,
                                cellHeight = ctx.cellHeight,
                            )?.let { slice ->
                                drawImage(
                                    image = slice.bitmap,
                                    srcOffset = slice.srcOffset,
                                    srcSize = slice.srcSize,
                                    dstOffset = slice.dstOffset,
                                    dstSize = slice.dstSize,
                                )
                            }
                        }
                    }

                    col++
                    visualCol++
                    continue
                }

                val char = line.charAt(col)
                val style = line.getStyleAt(col)

                // Skip DWC markers
                if (char == CharUtils.DWC) {
                    col++
                    continue
                }

                // In a plain ASCII neighbourhood none of the three sequence probes below can
                // fire, so the 20-char lookahead, the String it builds and the three scans are
                // dead work - per cell, per frame, on every line of a log, a diff or source
                // code. Anything non-ASCII nearby takes the original path unchanged.
                val plainAscii = isPlainAsciiRun(line, col, bufferLimit)

                // Check for ZWJ sequences using ThreadLocal builder (issue #143 optimization)
                val builder = zwjCheckBuilder.get()
                builder.setLength(0)
                run {
                    var i = col
                    var count = 0
                    while (!plainAscii && i < bufferLimit && count < 20) {
                        val c = line.charAt(i)
                        if (c != CharUtils.DWC) {
                            builder.append(c)
                            count++
                        }
                        i++
                    }
                }
                val cleanText = builder.toString()

                // Use fast-path detection functions (issue #143 optimization)
                val hasZWJ = !plainAscii && GraphemeUtils.containsZWJ(cleanText)
                val hasSkinTone = !plainAscii && checkFollowingSkinTone(line, col, bufferLimit)
                val hasRegionalIndicator = !plainAscii && checkRegionalIndicatorSequence(line, col, bufferLimit) > 0

                if (hasZWJ || hasSkinTone || hasRegionalIndicator) {
                    val graphemes = GraphemeUtils.segmentIntoGraphemes(cleanText)
                    if (graphemes.isNotEmpty()) {
                        val grapheme = graphemes[0]
                        if (grapheme.hasZWJ || hasSkinTone || hasRegionalIndicator) {
                            flushBatch()
                            val (colsSkipped, visualWidth) = renderZWJSequence(
                                ctx, row, visualCol, col, grapheme, line, bufferLimit, style
                            )
                            col += colsSkipped
                            visualCol += visualWidth
                            continue
                        }
                    }
                }

                val x = visualCol * ctx.cellWidth
                val y = row * ctx.cellHeight

                // Use cached analysis from renderBackgrounds, or compute if not found
                val analysis = analysisCache[row, col]
                    ?: analyzeCharacter(char, line, col, bufferLimit, ctx.ambiguousCharsAreDoubleWidth)

                // Get nextChar for rendering emoji with variation selectors
                val nextCharOffset = if (analysis.isWcwidthDoubleWidth) 2 else 1
                val nextChar = if (col + nextCharOffset < bufferLimit) line.charAt(col + nextCharOffset) else null

                // Skip standalone variation selectors
                if (UnicodeConstants.isVariationSelector(char) && !analysis.isEmojiOrWideSymbol) {
                    col++
                    continue
                }

                // Get text attributes
                val isBold = style?.hasOption(BossTextStyle.Option.BOLD) ?: false
                val isItalic = style?.hasOption(BossTextStyle.Option.ITALIC) ?: false
                val isInverse = style?.hasOption(BossTextStyle.Option.INVERSE) ?: false
                val isDim = style?.hasOption(BossTextStyle.Option.DIM) ?: false
                val isUnderline = style?.hasOption(BossTextStyle.Option.UNDERLINED) ?: false
                val isHidden = style?.hasOption(BossTextStyle.Option.HIDDEN) ?: false
                val isSlowBlink = style?.hasOption(BossTextStyle.Option.SLOW_BLINK) ?: false
                val isRapidBlink = style?.hasOption(BossTextStyle.Option.RAPID_BLINK) ?: false

                // Report blink-attributed text in the visible region so the caller can
                // park the blink toggle loops when none is present (no blinking text =>
                // no periodic full-canvas repaints on a focused, idle terminal). Only a
                // cell that actually draws a glyph counts: a blink-attributed space,
                // NUL, or HIDDEN cell toggles nothing visible, so arming the loop for it
                // would be exactly the idle repaint this avoids. (isBlinkVisible is
                // deliberately not part of this check — it's the current blink phase, so
                // gating on it would be circular.)
                if ((isSlowBlink || isRapidBlink) && !isHidden && char != ' ' && char != '\u0000') {
                    ctx.blinkProbe?.let {
                        if (isSlowBlink) it[0] = true
                        if (isRapidBlink) it[1] = true
                    }
                }

                // Calculate colors
                val baseFg = style?.foreground?.let { ColorUtils.convertTerminalColor(it) }
                    ?: ctx.settings.defaultForegroundColor
                val baseBg = style?.background?.let { ColorUtils.convertTerminalColor(it) }
                    ?: ctx.settings.defaultBackgroundColor
                var fgColor = if (isInverse) baseBg else baseFg
                if (isDim) fgColor = ColorUtils.applyDimColor(fgColor)
                // Rescue glyphs a truecolor CLI authored for a dark terminal. Measured
                // against the background Pass 1 actually painted — for an INVERSE cell
                // that is baseFg, so a white-on-white inverse cell is corrected too.
                //
                // Deliberately AFTER dim: plain white mirrors all the way to #000000,
                // while dim white only reaches the floor at ~#727272, so ESC[2m still
                // reads as secondary text without applyDimColor needing to change.
                fgColor = ColorUtils.legibleOnLightBackground(
                    fgColor,
                    if (isInverse) baseFg else baseBg,
                    ctx.settings.lightBackgroundMinContrast
                )

                val isBlinkVisible = when {
                    isSlowBlink -> ctx.slowBlinkVisible
                    isRapidBlink -> ctx.rapidBlinkVisible
                    else -> true
                }

                val isBlankCell = char == ' ' || char == '\u0000'

                // The batching path appends one Char at a time. Keep surrogate
                // pairs on the per-character path so their low surrogate is not
                // dropped and rendered as U+FFFD by the text shaper.
                //
                // A blank draws no glyph, so only an underline makes it visible: it can extend
                // a run whose underline state matches, whatever colour or weight it nominally
                // carries. Letting it do so is what turns one drawText per WORD into one per
                // line - aligned tables, indented source and powerline prompts are mostly
                // blanks. It may not START a run, since leading blanks would shift the origin
                // and shape nothing.
                val canBatch = analysis.lowSurrogate == null &&
                    !analysis.isDoubleWidth && !analysis.isEmojiOrWideSymbol && !analysis.isCursiveOrMath && !analysis.isTechnicalSymbol &&
                    !analysis.isBraille &&
                    !isHidden && isBlinkVisible &&
                    (!isBlankCell || batchText.isNotEmpty())

                val styleMatches = batchText.isNotEmpty() &&
                    (isBlankCell || batchFgColor == fgColor) &&
                    (isBlankCell || batchIsBold == isBold) &&
                    (isBlankCell || batchIsItalic == isItalic) &&
                    batchIsUnderline == isUnderline

                if (canBatch && (batchText.isEmpty() || styleMatches)) {
                    if (batchText.isEmpty()) {
                        batchStartCol = visualCol
                        batchFgColor = fgColor
                        batchIsBold = isBold
                        batchIsItalic = isItalic
                        batchIsUnderline = isUnderline
                    }
                    // NUL is a blank cell, not a glyph: appending it verbatim would hand the
                    // shaper a control character to draw.
                    batchText.append(if (isBlankCell) ' ' else char)
                } else {
                    flushBatch()

                    if (char != ' ' && char != '\u0000' && !isHidden && isBlinkVisible) {
                        renderCharacter(
                            ctx, x, y, analysis.charTextToRender, analysis.actualCodePoint,
                            analysis.isDoubleWidth, analysis.isEmojiOrWideSymbol, analysis.isEmojiWithVariationSelector,
                            analysis.isCursiveOrMath, analysis.isTechnicalSymbol, analysis.isBraille, nextChar,
                            fgColor, isBold, isItalic, isUnderline
                        )

                        if (analysis.isEmojiWithVariationSelector) {
                            col++
                        }
                    }
                }

                if (analysis.isWcwidthDoubleWidth) col++
                col++
                if (analysis.lowSurrogate != null) col++
                visualCol++
                if (analysis.isDoubleWidth) visualCol++
            }

            flushBatch()
        }
    }

    /**
     * Pass 3: Render overlays (hyperlinks, search, selection, cursor).
     */
    private fun DrawScope.renderOverlays(ctx: RenderingContext) {
        val snapshot = ctx.bufferSnapshot

        // Hyperlink underline - supports multi-row hyperlinks
        if (ctx.settings.hyperlinkUnderlineOnHover && ctx.hoveredHyperlink != null && ctx.isModifierPressed) {
            val link = ctx.hoveredHyperlink
            // Draw underline for each row the hyperlink spans. Spans are BUFFER rows, so they
            // convert to screen rows here - which is also why the underline now follows the
            // link when the viewport scrolls under a held modifier instead of staying put.
            for ((spanRow, span) in link.rowSpans) {
                val screenRow = spanRow + ctx.scrollOffset
                if (screenRow in 0 until ctx.visibleRows) {
                    val y = screenRow * ctx.cellHeight
                    val underlineY = y + ctx.cellHeight - 1f
                    val startX = span.first * ctx.cellWidth
                    val endX = span.second * ctx.cellWidth
                    drawLine(
                        color = ctx.settings.hyperlinkColorValue,
                        start = Offset(startX, underlineY),
                        end = Offset(endX, underlineY),
                        strokeWidth = 1f
                    )
                }
            }
        }

        // Search highlighting now happens in Pass 1.5, BEFORE text, so the wash is
        // a background rather than a tint on the glyphs. See renderSearchHighlight.
        // Selection is likewise Pass 1.5, and the cursor has its own overlay Canvas.

        // Cursor is intentionally NOT drawn here. It lives in its own overlay Canvas
        // (see ProperTerminal) so its blink only repaints a single small layer instead of
        // re-running this whole text pass twice a second. See [renderCursorOverlay].
    }

    /**
     * Pass 1.5: search match backgrounds, drawn BEFORE text.
     *
     * This used to run in Pass 3, painting a translucent wash ON TOP of the glyphs
     * it highlighted - so alpha had to serve two masters at once: emphasis (which
     * match am I on) and legibility (can I still read through it). Selection was
     * moved before text for exactly this reason; search had not followed.
     *
     * Measured across all twelve builtins, worst case, as a fraction of each
     * theme's own foreground-on-background contrast:
     *
     *     over the glyphs, current match @0.65   1.71:1   11.6% of baseline
     *     over the glyphs, other matches @0.32   2.78:1   37.2%
     *     behind the glyphs, one fill    @0.35   2.92:1   34.8%
     *
     * So a single fill behind the text beats BOTH previous states, and the glyphs
     * stay crisp instead of being tinted. Which is also why the current match no
     * longer gets a heavier fill: at 0.65 it was the worst-reading state in the
     * whole terminal. Its outline carries the distinction on its own now.
     *
     * A stronger fill is not available by tuning: in several themes `searchMatch`
     * sits close in luminance to the foreground (one-dark, both Solarizeds), so no
     * alpha reaches the 4.5:1 text floor - a couple of those themes do not reach it
     * unhighlighted either. Flipping the glyphs to the background colour measures
     * WORSE (2.98:1 worst), so it is not the answer here.
     */
    private fun DrawScope.renderSearchHighlight(ctx: RenderingContext) {
        val snapshot = ctx.bufferSnapshot
        if (ctx.searchVisible && ctx.searchMatches.isNotEmpty()) {
            val matchLength = ctx.searchQuery.length
            ctx.searchMatches.forEachIndexed { index, (matchCol, matchRow) ->
                val screenRow = matchRow + ctx.scrollOffset
                if (screenRow in 0 until ctx.visibleRows) {
                    // The theme's `searchMatch` drives this, not the scrollbar
                    // marker colors it used to read. Those are a different surface
                    // with their own settings, and using them here left
                    // `Theme.searchMatch` with no reader at all: editing "Search
                    // Match" in the theme editor changed nothing on screen.
                    //
                    // One token, two states, so alpha carries the emphasis rather
                    // than a second hue. The current match is roughly twice as
                    // opaque as the rest, which reads clearly without needing a
                    // colour the theme never defined.
                    val matchBase = ctx.settings.foundPatternColorValue
                    val isCurrentMatch = index == ctx.currentMatchIndex
                    // One fill for every match; the outline below marks the current
                    // one. See this function's KDoc for the measurements.
                    val matchColor = matchBase.copy(alpha = SEARCH_FILL_ALPHA)

                    for (charOffset in 0 until matchLength) {
                        val col = matchCol + charOffset
                        if (col in 0 until snapshot.width) {
                            val x = col * ctx.cellWidth
                            val y = screenRow * ctx.cellHeight
                            // Calculate size as difference to next cell to avoid floating-point gaps
                            val w = (col + 1) * ctx.cellWidth - x
                            val h = (screenRow + 1) * ctx.cellHeight - y
                            drawRect(
                                color = matchColor,
                                topLeft = Offset(x, y),
                                size = Size(w, h)
                            )
                        }
                    }

                    // One outline around the WHOLE match, not one per cell: inside
                    // the loop above this boxed every letter separately, and a
                    // centred stroke paints each shared boundary twice, so a
                    // six-character match read as a grid of boxed letters with
                    // dividers louder than the border itself.
                    //
                    // Stroked in the foreground colour rather than in `matchBase`:
                    // the fill and the border would otherwise be the same hue, and
                    // with both search states now derived from one token the border
                    // is carrying the "which one am I on" signal. 1.dp.toPx() to
                    // match the cursor's edge idiom - a raw 1f is a hairline on
                    // HiDPI.
                    if (isCurrentMatch) {
                        val startCol = matchCol.coerceAtLeast(0)
                        val endCol = (matchCol + matchLength).coerceAtMost(snapshot.width)
                        if (endCol > startCol) {
                            val sx = startCol * ctx.cellWidth
                            val sy = screenRow * ctx.cellHeight
                            val stroke = 1.dp.toPx()
                            // Inset by half the width: a centred stroke would bleed
                            // into the cells on either side of the match.
                            drawRect(
                                color = ctx.settings.defaultForegroundColor,
                                topLeft = Offset(sx + stroke / 2f, sy + stroke / 2f),
                                size = Size(
                                    (endCol * ctx.cellWidth - sx) - stroke,
                                    ((screenRow + 1) * ctx.cellHeight - sy) - stroke,
                                ),
                                style = Stroke(width = stroke),
                            )
                        }
                    }
                }
            }
        }

    }

    /**
     * Render selection highlight rectangles.
     * Selection coordinates are in buffer columns but we render using visual columns.
     *
     * Note: Selection automatically snaps to grapheme boundaries - partial grapheme
     * selection expands to include the entire grapheme. This is intentional behavior
     * to ensure emoji, ZWJ sequences, and other multi-codepoint graphemes are
     * always selected as complete units.
     */
    private fun DrawScope.renderSelectionHighlight(ctx: RenderingContext) {
        val start = ctx.selectionStart ?: return
        val end = ctx.selectionEnd ?: return
        val snapshot = ctx.bufferSnapshot

        val (startCol, startRow) = start
        val (endCol, endRow) = end

        val (firstCol, firstRow, lastCol, lastRow) = if (startRow <= endRow) {
            listOf(startCol, startRow, endCol, endRow)
        } else {
            listOf(endCol, endRow, startCol, startRow)
        }

        // Use selection color directly (solid color like VS Code / BossEditor)
        val highlightColor = ctx.settings.selectionColorValue

        for (bufferRow in firstRow..lastRow) {
            val screenRow = bufferRow + ctx.scrollOffset
            if (screenRow in 0 until ctx.visibleRows) {
                // Get the line for this row to convert buffer columns to visual columns
                val lineIndex = bufferRow + snapshot.historyLinesCount
                val line = if (lineIndex >= 0 && lineIndex < snapshot.height + snapshot.historyLinesCount) {
                    snapshot.getLine(lineIndex)
                } else null

                val (bufColStart, bufColEnd) = when (ctx.selectionMode) {
                    SelectionMode.BLOCK -> {
                        minOf(firstCol, lastCol) to maxOf(firstCol, lastCol)
                    }
                    SelectionMode.NORMAL -> {
                        if (firstRow == lastRow) {
                            minOf(firstCol, lastCol) to maxOf(firstCol, lastCol)
                        } else {
                            when (bufferRow) {
                                firstRow -> firstCol to (snapshot.width - 1)
                                lastRow -> 0 to lastCol
                                else -> 0 to (snapshot.width - 1)
                            }
                        }
                    }
                }

                // Convert buffer columns to visual columns for proper rendering
                val visualColStart = if (line != null) {
                    bufferColToVisualCol(line, bufColStart, snapshot.width)
                } else bufColStart
                val visualColEnd = if (line != null) {
                    bufferColToVisualCol(line, bufColEnd + 1, snapshot.width)
                } else bufColEnd + 1

                // Draw a single rectangle for the entire selection range on this row
                if (visualColStart < visualColEnd) {
                    val x = visualColStart * ctx.cellWidth
                    val y = screenRow * ctx.cellHeight
                    val w = visualColEnd * ctx.cellWidth - x
                    val h = (screenRow + 1) * ctx.cellHeight - y
                    drawRect(
                        color = highlightColor,
                        topLeft = Offset(x, y),
                        size = Size(w, h)
                    )
                }
            }
        }
    }

    /**
     * Convert buffer column to visual column.
     * Delegates to shared ColumnConversionUtils.
     */
    fun bufferColToVisualCol(line: TerminalLine, bufferCol: Int, width: Int): Int =
        ColumnConversionUtils.bufferColToVisualCol(line, bufferCol, width)

    /**
     * Convert visual column to buffer column.
     * Delegates to shared ColumnConversionUtils.
     */
    fun visualColToBufferCol(line: TerminalLine, visualCol: Int, width: Int): Int =
        ColumnConversionUtils.visualColToBufferCol(line, visualCol, width)

    /**
     * Find the buffer column range for a grapheme at the given buffer column.
     * Returns (startCol, endCol) where endCol is inclusive.
     */
    fun findGraphemeBounds(line: TerminalLine, bufferCol: Int, width: Int): Pair<Int, Int> {
        // Find the start of the grapheme (scan backwards for non-extender)
        var startCol = bufferCol
        while (startCol > 0) {
            val char = line.charAt(startCol)
            // If this is a base character (not DWC, not extender), we found the start
            if (char != CharUtils.DWC &&
                !UnicodeConstants.isVariationSelector(char) &&
                char.code != UnicodeConstants.ZWJ &&
                !Character.isLowSurrogate(char)) {
                // Check if it's a skin tone modifier
                if (Character.isHighSurrogate(char) && startCol + 1 < width) {
                    val next = line.charAt(startCol + 1)
                    if (Character.isLowSurrogate(next)) {
                        val cp = Character.toCodePoint(char, next)
                        if (UnicodeConstants.isSkinToneModifier(cp)) {
                            startCol--
                            continue
                        }
                    }
                }
                // Check if preceded by ZWJ (part of sequence)
                if (startCol > 0 && line.charAt(startCol - 1).code == UnicodeConstants.ZWJ) {
                    startCol--
                    continue
                }
                break
            }
            startCol--
        }

        // Find the end of the grapheme (scan forward for extenders and DWC)
        var endCol = startCol
        while (endCol + 1 < width) {
            val nextChar = line.charAt(endCol + 1)
            // Continue if next is DWC, variation selector, ZWJ, low surrogate, or skin tone
            if (nextChar == CharUtils.DWC ||
                UnicodeConstants.isVariationSelector(nextChar) ||
                nextChar.code == UnicodeConstants.ZWJ ||
                Character.isLowSurrogate(nextChar)) {
                endCol++
                continue
            }
            // Check for skin tone modifier (surrogate pair)
            if (Character.isHighSurrogate(nextChar) && endCol + 2 < width) {
                val afterNext = line.charAt(endCol + 2)
                if (Character.isLowSurrogate(afterNext)) {
                    val cp = Character.toCodePoint(nextChar, afterNext)
                    if (UnicodeConstants.isSkinToneModifier(cp)) {
                        endCol += 2
                        continue
                    }
                }
            }
            // Check for gender symbol after ZWJ
            if (line.charAt(endCol).code == UnicodeConstants.ZWJ &&
                UnicodeConstants.isGenderSymbol(nextChar.code)) {
                endCol++
                continue
            }
            break
        }

        return Pair(startCol, endCol)
    }

    /**
     * Render the terminal cursor.
     * Cursor is rendered at its buffer position - when scrolled into history,
     * cursor will be below the visible area and won't be rendered.
     */
            /**
     * Opacity of a search match's background fill.
     *
     * Chosen by measurement, not taste: see [renderSearchHighlight]. At 0.35 the
     * worst builtin retains 34.8% of its own foreground contrast, which beats both
     * states of the previous over-the-glyph wash (37.2% and 11.6%) while keeping
     * the glyphs untinted. Raising it trades legibility for prominence in exactly
     * the themes that can least afford it.
     */
    private const val SEARCH_FILL_ALPHA = 0.35f

/**
     * How opaque a block must be before the covered glyph is repainted on top.
     *
     * Below this the original glyph shows THROUGH the block, so a repaint doubles
     * it - the same objection that excludes underline and bar cursors. Not 1.0f
     * exactly because `cursorFocusedAlpha` is user-settable and a value like 0.99
     * is visually opaque; a user who sets 0.95 gets no repaint, which is the
     * conservative direction.
     */
    private const val OPAQUE_BLOCK_ALPHA = 0.99f

/**
     * Draw just the cursor, into its own overlay [Canvas] stacked on top of the text canvas.
     *
     * Split out from the main render pass on purpose: the cursor is the only thing that
     * changes on the ~0.5s blink, and Compose's Canvas has no partial invalidation — reading
     * the blink flag inside the text pass forced a full re-render of every visible cell twice
     * a second. Drawing the cursor in a dedicated layer means a blink repaints only this tiny
     * Canvas. Inline-image alpha is applied as an occlusion mask within this layer so the cursor
     * behaves as if it were behind image pixels instead of tinting animated Kitty/Sixel content.
     *
     * Parameters are passed explicitly (rather than via [RenderingContext]); [visibleRows] is
     * derived from the DrawScope size, matching the text canvas's own bounds computation.
     */
    fun DrawScope.renderCursorOverlay(
        cursorVisible: Boolean,
        cursorBlinkVisible: Boolean,
        cursorShape: CursorShape?,
        cursorX: Int,
        cursorY: Int,
        scrollOffset: Int,
        cellWidth: Float,
        cellHeight: Float,
        isFocused: Boolean,
        cursorColor: Color?,
        focusedAlpha: Float = 1f,
        unfocusedAlpha: Float = 0.3f,
        imageOcclusion: ImageCellSlice? = null,
        // The glyph the block cursor covers, redrawn on top of it in
        // [cursorTextColor]. A block cursor is an OPAQUE rect on this overlay, so
        // without this the character under the cursor is simply invisible - which
        // is why `Theme.cursorText` existed with no reader for so long. Null (or a
        // blank glyph, or a non-block shape) draws nothing extra.
        cursorGlyph: CursorGlyph? = null,
        cursorTextColor: Color? = null,
        glyphFontFamily: FontFamily? = null,
        glyphFontSize: Float = 0f,
        glyphMeasurer: TextMeasurer? = null,
    ) {
        if (!cursorVisible || cellWidth <= 0f || cellHeight <= 0f) return
        // cursorY is 1-indexed in the screen buffer, adjust to 0-indexed
        val bufferCursorY = (cursorY - 1).coerceAtLeast(0)
        // Convert buffer position to screen position by adding scrollOffset
        // scrollOffset=0 means viewing current screen, scrollOffset>0 means scrolled into history
        // When scrolled up, cursor (at bottom of buffer) will be below visible area
        val cursorScreenRow = bufferCursorY + scrollOffset

        // Don't render cursor if outside the visible area (rows that fit this canvas).
        val visibleRows = kotlin.math.ceil(size.height / cellHeight).toInt()
        if (cursorScreenRow < 0 || cursorScreenRow >= visibleRows) {
            return
        }

        val shouldShowCursor = when (cursorShape) {
            CursorShape.BLINK_BLOCK, CursorShape.BLINK_UNDERLINE, CursorShape.BLINK_VERTICAL_BAR -> cursorBlinkVisible
            else -> true
        }

        if (!shouldShowCursor) return

        // Align every cursor edge to the same device-pixel cell boundaries used by
        // inline images. Sub-pixel rectangles can antialias into a neighboring cell,
        // which is especially visible against a transparent animated sprite.
        val x = floor(cursorX * cellWidth)
        val y = floor(cursorScreenRow * cellHeight)
        // The rect floors onto a device pixel; a repainted glyph must not, or it
        // shifts against its neighbours as the caret moves.
        val unflooredX = cursorX * cellWidth
        val unflooredY = cursorScreenRow * cellHeight
        val right = floor((cursorX + 1) * cellWidth)
        val bottom = floor((cursorScreenRow + 1) * cellHeight)
        val w = right - x
        val h = bottom - y
        if (w <= 0f || h <= 0f || right <= 0f || bottom <= 0f || x >= size.width || y >= size.height) return

        val cursorAlpha = (if (isFocused) focusedAlpha else unfocusedAlpha).coerceIn(0f, 1f)
        val drawColor = (cursorColor ?: Color.White).copy(alpha = cursorAlpha)
        // xterm uses a one-CSS-pixel underline/bar (scaled by DPR), not a
        // percentage of the cell. Compose dp has the same logical-pixel behavior.
        val edgeThickness = 1.dp.toPx().coerceAtMost(minOf(w, h))

        // Isolate DstOut to this small cursor layer. The image alpha below then
        // removes the cursor only where an inline image has pixels: opaque Codex
        // Pet pixels stay pristine, while transparent parts still reveal the caret.
        // The common no-image path draws directly and avoids an offscreen layer.
        val needsOcclusionLayer = imageOcclusion != null
        if (needsOcclusionLayer) {
            val layerBounds = Rect(
                left = x.coerceAtLeast(0f),
                top = y.coerceAtLeast(0f),
                right = right.coerceAtMost(size.width),
                bottom = bottom.coerceAtMost(size.height),
            )
            drawContext.canvas.saveLayer(layerBounds, Paint())
        }
        try {
            when (cursorShape) {
                CursorShape.BLINK_BLOCK, CursorShape.STEADY_BLOCK, null -> {
                    drawRect(
                        color = drawColor,
                        topLeft = Offset(x, y),
                        size = Size(w, h)
                    )
                    // Put the covered character back, on top of the block.
                    //
                    // Only the block shapes need this: underline and bar sit at the
                    // cell edge and never hide the glyph.
                    //
                    // Gated on the block being effectively OPAQUE. A translucent
                    // block (an unfocused cursor is 0.3 by default) lets the
                    // original glyph show through, so repainting would double-draw
                    // it - the same objection that excludes underline and bar. The
                    // two canvases also disagree by a sub-pixel on row origin,
                    // which is invisible under an opaque block and a visible ghost
                    // under a translucent one.
                    //
                    // Drawn at FULL alpha, not the cursor's: the block underneath
                    // is already opaque, so fading the glyph only lowers its
                    // contrast against the fill.
                    if (
                        cursorGlyph != null &&
                        cursorGlyph.text.isNotBlank() &&
                        cursorTextColor != null &&
                        glyphFontFamily != null &&
                        glyphFontSize > 0f &&
                        glyphMeasurer != null &&
                        cursorAlpha >= OPAQUE_BLOCK_ALPHA
                    ) {
                        // Clipped to the cell the block actually covers.
                        // drawTextClipped only guards the CANVAS edge, so a glyph
                        // wider than one cell would otherwise paint over the
                        // already-correct text in the neighbouring cell.
                        clipRect(left = x, top = y, right = x + w, bottom = y + h) {
                            drawTextClipped(
                                textMeasurer = glyphMeasurer,
                                text = cursorGlyph.text,
                                // Unfloored, matching the text pass. The RECT is
                                // floored to sit on a device pixel, but drawing the
                                // glyph at that floored origin shifts it up to a
                                // pixel against its neighbours as the caret moves.
                                topLeft = Offset(unflooredX, unflooredY),
                                style = TextStyle(
                                    color = cursorTextColor,
                                    fontFamily = glyphFontFamily,
                                    fontSize = glyphFontSize.sp,
                                    // Carried from the cell: a bold prompt character
                                    // repainted at Normal weight reads thinner under
                                    // the cursor than everywhere else.
                                    fontWeight = if (cursorGlyph.isBold) FontWeight.Bold else FontWeight.Normal,
                                    fontStyle = if (cursorGlyph.isItalic) FontStyle.Italic else FontStyle.Normal,
                                ),
                            )
                            // The block covers the text pass's underline too, so an
                            // underlined path or hyperlink would lose it for exactly
                            // the cell the caret is on.
                            if (cursorGlyph.isUnderline) {
                                val underlineY = y + h - 2f
                                drawRect(
                                    color = cursorTextColor,
                                    topLeft = Offset(x, underlineY),
                                    size = Size(w, 1.dp.toPx()),
                                )
                            }
                        }
                    }
                }
                CursorShape.BLINK_UNDERLINE, CursorShape.STEADY_UNDERLINE -> {
                    drawRect(
                        color = drawColor,
                        topLeft = Offset(x, bottom - edgeThickness),
                        size = Size(w, edgeThickness)
                    )
                }
                CursorShape.BLINK_VERTICAL_BAR, CursorShape.STEADY_VERTICAL_BAR -> {
                    drawRect(
                        color = drawColor,
                        topLeft = Offset(x, y),
                        size = Size(edgeThickness, h)
                    )
                }
            }

            imageOcclusion?.let { slice ->
                drawImage(
                    image = slice.bitmap,
                    srcOffset = slice.srcOffset,
                    srcSize = slice.srcSize,
                    dstOffset = slice.dstOffset,
                    dstSize = slice.dstSize,
                    blendMode = BlendMode.DstOut,
                )
            }
        } finally {
            if (needsOcclusionLayer) {
                drawContext.canvas.restore()
            }
        }
    }

    /**
     * Check if current character is followed by skin tone modifier.
     */
    internal fun checkFollowingSkinTone(line: TerminalLine, col: Int, width: Int): Boolean {
        var checkCol = col
        val currentChar = line.charAt(checkCol)

        if (Character.isHighSurrogate(currentChar)) {
            checkCol++
        }
        checkCol++

        if (checkCol < width && line.charAt(checkCol) == CharUtils.DWC) {
            checkCol++
        }

        if (checkCol < width - 1) {
            val c1 = line.charAt(checkCol)
            // Skin tones U+1F3FB-U+1F3FF use same high surrogate (0xD83C) as Regional Indicators
            if (c1 == '\uD83C' && checkCol + 1 < width) {
                val c2 = line.charAt(checkCol + 1)
                // Skin tone low surrogates: 0xDFFB..0xDFFF
                if (c2.code in 0xDFFB..0xDFFF) {
                    return true
                }
            }
        }

        return false
    }

    /**
     * Check if current position starts a Regional Indicator sequence (flag emoji).
     * Regional Indicators are surrogate pairs with high surrogate 0xD83C and low surrogate 0xDDE6-0xDDFF.
     * Two consecutive Regional Indicators form a flag (e.g., 🇺🇸 = U+1F1FA + U+1F1F8).
     *
     * @return Number of buffer columns the flag occupies (0 if not a flag sequence)
     *         Possible layouts:
     *         - [High1][Low1][High2][Low2] = 4 chars
     *         - [High1][Low1][DWC][High2][Low2] = 5 chars (DWC after first indicator)
     *         - [High1][Low1][DWC][High2][Low2][DWC] = 6 chars (DWC after both)
     */
    internal fun checkRegionalIndicatorSequence(line: TerminalLine, col: Int, width: Int): Int {
        if (col + 3 >= width) return 0  // Need at least 4 chars for 2 surrogate pairs

        val c1 = line.charAt(col)
        val c2 = line.charAt(col + 1)

        // Check if first char is high surrogate for Regional Indicator
        // and second char is low surrogate in Regional Indicator range
        if (UnicodeConstants.isRegionalIndicatorHighSurrogate(c1) &&
            UnicodeConstants.isRegionalIndicatorLowSurrogate(c2.code)) {
            // Check for second Regional Indicator (may have DWC between them)
            var nextCol = col + 2
            if (nextCol < width && line.charAt(nextCol) == CharUtils.DWC) {
                nextCol++
            }
            if (nextCol + 1 < width) {
                val c3 = line.charAt(nextCol)
                val c4 = line.charAt(nextCol + 1)
                if (UnicodeConstants.isRegionalIndicatorHighSurrogate(c3) &&
                    UnicodeConstants.isRegionalIndicatorLowSurrogate(c4.code)) {
                    // Calculate total columns: position after second indicator's low surrogate
                    var endCol = nextCol + 2
                    // Skip trailing DWC if present
                    if (endCol < width && line.charAt(endCol) == CharUtils.DWC) {
                        endCol++
                    }
                    return endCol - col
                }
            }
        }
        return 0
    }

    /**
     * Render a ZWJ sequence (emoji family, skin tones, etc.).
     * Returns (columns skipped in buffer, visual width consumed).
     */
    private fun DrawScope.renderZWJSequence(
        ctx: RenderingContext,
        row: Int,
        visualCol: Int,
        col: Int,
        grapheme: ai.rever.bossterm.terminal.util.GraphemeCluster,
        line: TerminalLine,
        width: Int,
        style: BossTextStyle?
    ): Pair<Int, Int> {
        val x = visualCol * ctx.cellWidth
        val y = row * ctx.cellHeight

        val isBold = style?.hasOption(BossTextStyle.Option.BOLD) ?: false
        val isItalic = style?.hasOption(BossTextStyle.Option.ITALIC) ?: false
        val isInverse = style?.hasOption(BossTextStyle.Option.INVERSE) ?: false
        val isDim = style?.hasOption(BossTextStyle.Option.DIM) ?: false

        val baseFg = style?.foreground?.let { ColorUtils.convertTerminalColor(it) }
            ?: ctx.settings.defaultForegroundColor
        val baseBg = style?.background?.let { ColorUtils.convertTerminalColor(it) }
            ?: ctx.settings.defaultBackgroundColor
        var fgColor = if (isInverse) baseBg else baseFg
        if (isDim) fgColor = ColorUtils.applyDimColor(fgColor)
        // Same legibility guard as the main text pass; see renderText.
        fgColor = ColorUtils.legibleOnLightBackground(
            fgColor,
            if (isInverse) baseFg else baseBg,
            ctx.settings.lightBackgroundMinContrast
        )

        val textStyle = TextStyle(
            color = fgColor,
            fontFamily = FontFamily.Default,
            fontSize = ctx.fontSize.sp,
            fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (isItalic) androidx.compose.ui.text.font.FontStyle.Italic
                else androidx.compose.ui.text.font.FontStyle.Normal
        )

        val measurement = ctx.textMeasurer.measure(grapheme.text, textStyle)
        val glyphWidth = measurement.size.width.toFloat()
        val glyphHeight = measurement.size.height.toFloat()

        val allocatedWidth = ctx.cellWidth * grapheme.visualWidth.toFloat()
        val targetHeight = ctx.cellHeight * 1.0f

        val widthScale = if (glyphWidth > 0) allocatedWidth / glyphWidth else 1.0f
        val heightScale = if (glyphHeight > 0) targetHeight / glyphHeight else 1.0f
        val scaleValue = minOf(widthScale, heightScale).coerceIn(0.8f, 2.5f)

        val scaledWidth = glyphWidth * scaleValue
        val scaledHeight = glyphHeight * scaleValue
        val centerX = x + (allocatedWidth - scaledWidth) / 2f

        scale(scaleX = scaleValue, scaleY = scaleValue, pivot = Offset(x, y + ctx.cellHeight / 2f)) {
            // topLeft is a pre-scale coordinate but the clip guard (like Compose's own
            // constraint math) compares it against the unscaled canvas size, so for
            // scaleValue < 1 an edge glyph whose rendered position is in-bounds may be
            // skipped rather than clip-drawn. Intentionally conservative: that exact
            // case is the one that used to throw.
            drawTextClipped(
                textMeasurer = ctx.textMeasurer,
                text = grapheme.text,
                topLeft = Offset(x + (centerX - x) / scaleValue, y),
                style = textStyle
            )
        }

        // Count buffer cells consumed by this grapheme
        var charsToSkip = 0
        var i = col
        var graphemeCharIndex = 0
        val graphemeText = grapheme.text

        while (i < width && graphemeCharIndex < graphemeText.length) {
            val c = line.charAt(i)

            if (c == CharUtils.DWC) {
                charsToSkip++
                i++
                continue
            }

            val expectedChar = graphemeText[graphemeCharIndex]

            if (Character.isHighSurrogate(c) && i + 1 < width) {
                val next = line.charAt(i + 1)
                if (Character.isLowSurrogate(next)) {
                    if (graphemeCharIndex + 1 < graphemeText.length &&
                        graphemeText[graphemeCharIndex] == c &&
                        graphemeText[graphemeCharIndex + 1] == next) {
                        charsToSkip += 2
                        i += 2
                        graphemeCharIndex += 2
                        continue
                    }
                }
            }

            if (expectedChar == c) {
                charsToSkip++
                i++
                graphemeCharIndex++
            } else {
                break
            }
        }

        // Skip trailing DWC markers
        while (i < width && line.charAt(i) == CharUtils.DWC) {
            charsToSkip++
            i++
        }

        return Pair(charsToSkip, grapheme.visualWidth)
    }

    /**
     * Render a single character with appropriate font and styling.
     */
    private fun DrawScope.renderCharacter(
        ctx: RenderingContext,
        x: Float,
        y: Float,
        charTextToRender: String,
        actualCodePoint: Int,
        isDoubleWidth: Boolean,
        isEmojiOrWideSymbol: Boolean,
        isEmojiWithVariationSelector: Boolean,
        isCursiveOrMath: Boolean,
        isTechnicalSymbol: Boolean,
        isBraille: Boolean,
        nextChar: Char?,
        fgColor: Color,
        isBold: Boolean,
        isItalic: Boolean,
        isUnderline: Boolean
    ) {
        val isMacOS = ShellCustomizationUtils.isMacOS()
        // Default: macOS uses system font for emoji, Linux uses bundled font. Setting overrides this.
        val useSystemFontForEmoji = if (ctx.settings.preferTerminalFontForSymbols != null) {
            !ctx.settings.preferTerminalFontForSymbols!!
        } else {
            isMacOS  // Default: system font on macOS, bundled on Linux
        }
        val fontForChar = if (isEmojiWithVariationSelector) {
            // True color emoji (with variation selector) - use explicit emoji font for reliable color rendering
            // Use cached font to avoid expensive FontMgr lookup per character (issue #147)
            if (isMacOS) {
                ai.rever.bossterm.compose.util.cachedAppleColorEmojiFont ?: FontFamily.Default
            } else {
                FontFamily.Default
            }
        } else if (isEmojiOrWideSymbol) {
            // Emoji/symbols without variation selector - platform specific
            if (useSystemFontForEmoji) {
                FontFamily.Default
            } else {
                ai.rever.bossterm.compose.util.bundledSymbolFont
            }
        } else if (isBraille) {
            // Always the bundled Noto Sans Symbols 2, regardless of the symbol-font
            // preference: it covers all 256 patterns (U+2800 blank, dots 7/8 included) and
            // draws only the dots the pattern sets. Leaving this to system fallback is what
            // produces the hollow-outline grid on macOS (issue #407), and the terminal font
            // itself (MesloLGS NF) has no Braille coverage to prefer.
            ai.rever.bossterm.compose.util.bundledSymbolFont
        } else if (isTechnicalSymbol || isCursiveOrMath) {
            // Technical symbols (⏸ ⏵) and math - platform specific like other symbols
            // Use cached font to avoid expensive FontMgr lookup per character (issue #147)
            if (useSystemFontForEmoji) {
                // macOS default or user chose system: use STIX Two Math → terminal font
                ai.rever.bossterm.compose.util.cachedSTIXMathFont ?: ctx.measurementFontFamily
            } else {
                // Linux default or user chose bundled: use bundled symbol font
                ai.rever.bossterm.compose.util.bundledSymbolFont
            }
        } else {
            ctx.measurementFontFamily
        }

        val textStyle = TextStyle(
            color = fgColor,
            fontFamily = fontForChar,
            fontSize = ctx.fontSize.sp,
            fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (isItalic) androidx.compose.ui.text.font.FontStyle.Italic
                else androidx.compose.ui.text.font.FontStyle.Normal
        )

        if (isDoubleWidth) {
            // Include variation selector for emoji presentation (⚠️ needs FE0F to render as color emoji)
            // Uses ThreadLocal StringBuilder to avoid allocation (issue #143)
            val textToRender = if (isEmojiWithVariationSelector && nextChar != null &&
                UnicodeConstants.isVariationSelector(nextChar)) {
                buildEmojiWithVS(charTextToRender, nextChar)
            } else {
                charTextToRender
            }
            // Use cached measurement to avoid expensive measure() calls (issue #147)
            val cached = getCachedMeasurement(ctx, textToRender, fontForChar, textStyle)
            val glyphWidth = cached.width
            val allocatedWidth = ctx.cellWidth * 2

            if (glyphWidth < ctx.cellWidth * 1.5f) {
                val scaleX = allocatedWidth / glyphWidth.coerceAtLeast(1f)
                scale(scaleX = scaleX, scaleY = 1f, pivot = Offset(x, y + ctx.cellWidth)) {
                    drawTextClipped(
                        textMeasurer = ctx.textMeasurer,
                        text = textToRender,
                        topLeft = Offset(x, y),
                        style = textStyle
                    )
                }
            } else {
                val emptySpace = (allocatedWidth - glyphWidth).coerceAtLeast(0f)
                val centeringOffset = emptySpace / 2f
                drawTextClipped(
                    textMeasurer = ctx.textMeasurer,
                    text = textToRender,
                    topLeft = Offset(x + centeringOffset, y),
                    style = textStyle
                )
            }
        } else if (isEmojiOrWideSymbol) {
            // Uses ThreadLocal StringBuilder to avoid allocation (issue #143)
            val textToRender = if (isEmojiWithVariationSelector && nextChar != null) {
                buildEmojiWithVS(charTextToRender, nextChar)
            } else {
                charTextToRender
            }

            // Use cached measurement to avoid expensive measure() calls (issue #147)
            val cached = getCachedMeasurement(ctx, textToRender, fontForChar, textStyle)
            val glyphWidth = cached.width
            val glyphHeight = cached.height

            // Emoji span 2 cells - use same approach as ZWJ sequences
            val allocatedWidth = ctx.cellWidth * 2.0f
            val targetHeight = ctx.cellHeight * 1.0f

            val widthScale = if (glyphWidth > 0) allocatedWidth / glyphWidth else 1.0f
            val heightScale = if (glyphHeight > 0) targetHeight / glyphHeight else 1.0f
            val scaleValue = minOf(widthScale, heightScale).coerceIn(0.8f, 2.5f)

            val scaledWidth = glyphWidth * scaleValue
            val centerX = x + (allocatedWidth - scaledWidth) / 2f

            scale(scaleX = scaleValue, scaleY = scaleValue, pivot = Offset(x, y + ctx.cellHeight / 2f)) {
                // Pre-scale topLeft vs unscaled canvas size: intentionally conservative
                // for scaleValue < 1 — an edge glyph may be skipped rather than
                // clip-drawn (see the same note in renderZWJSequence).
                drawTextClipped(
                    textMeasurer = ctx.textMeasurer,
                    text = textToRender,
                    topLeft = Offset(x + (centerX - x) / scaleValue, y),
                    style = textStyle
                )
            }
        } else if (isCursiveOrMath) {
            // Use cached measurement to avoid expensive measure() calls (issue #147)
            val cached = getCachedMeasurement(ctx, charTextToRender, fontForChar, textStyle)
            val glyphWidth = cached.width
            val centeringOffset = ((ctx.cellWidth - glyphWidth) / 2f).coerceAtLeast(0f)
            drawTextClipped(
                textMeasurer = ctx.textMeasurer,
                text = charTextToRender,
                topLeft = Offset(x + centeringOffset, y),
                style = textStyle
            )
        } else if (isTechnicalSymbol || isBraille) {
            // Use cached measurement to avoid expensive measure() calls (issue #147)
            val cached = getCachedMeasurement(ctx, charTextToRender, fontForChar, textStyle)
            val glyphWidth = cached.width
            val glyphBaseline = cached.firstBaseline
            val baselineAlignmentOffset = ctx.cellBaseline - glyphBaseline
            val centeringOffset = ((ctx.cellWidth - glyphWidth) / 2f).coerceAtLeast(0f)

            drawTextClipped(
                textMeasurer = ctx.textMeasurer,
                text = charTextToRender,
                topLeft = Offset(x + centeringOffset, y + baselineAlignmentOffset),
                style = textStyle
            )
        } else {
            drawTextClipped(
                textMeasurer = ctx.textMeasurer,
                text = charTextToRender,
                topLeft = Offset(x, y),
                style = textStyle
            )
        }

        // Draw underline
        if (isUnderline) {
            val underlineY = y + ctx.cellHeight - 2f
            val underlineWidth = if (isDoubleWidth) ctx.cellWidth * 2 else ctx.cellWidth
            drawLine(
                color = fgColor,
                start = Offset(x, underlineY),
                end = Offset(x + underlineWidth, underlineY),
                strokeWidth = 1f
            )
        }
    }
}
