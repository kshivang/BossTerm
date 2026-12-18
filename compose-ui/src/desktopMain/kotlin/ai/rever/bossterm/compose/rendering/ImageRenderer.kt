package ai.rever.bossterm.compose.rendering

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.loadImageBitmap
import ai.rever.bossterm.terminal.model.image.ImageDimensionCalculator
import ai.rever.bossterm.terminal.model.image.TerminalImage
import ai.rever.bossterm.terminal.model.image.TerminalImagePlacement

/**
 * Image renderer for terminal inline images.
 *
 * Handles:
 * - Converting byte arrays to Compose ImageBitmap (with caching)
 * - Calculating display dimensions based on terminal metrics
 * - Rendering images at correct positions in the terminal canvas
 */
object ImageRenderer {
    private val revision = androidx.compose.runtime.mutableIntStateOf(0)
    private val cache = DecodedImageCache<ImageBitmap>(
        decode = { data ->
            // The host Compose loader owns the Skia bridge in embedded BOSS.
            @Suppress("DEPRECATION")
            data.inputStream().use { loadImageBitmap(it) }
        },
        changed = { revision.intValue++ },
    )

    fun getOrDecodeImage(image: TerminalImage): ImageBitmap? {
        revision.intValue // Paint observes completion, even when terminal output is idle.
        return cache.get(image)
    }
    fun failed(image: TerminalImage): Boolean = cache.failed(image)
    fun clearCachedImage(imageId: Long) = cache.remove(imageId)
    fun clearCache() = cache.clear()
    internal fun shutdownForUnload() = cache.shutdown()
    internal fun activateHostLifetime() = cache.activate()

    /**
     * Render all images in the visible area.
     *
     * @param placements List of image placements to render
     * @param cellWidth Width of a terminal cell in pixels
     * @param cellHeight Height of a terminal cell in pixels
     * @param scrollOffset Current scroll offset (positive = scrolled back into history)
     * @param visibleRows Number of visible rows
     * @param terminalWidthCells Terminal width in cells
     * @param terminalHeightCells Terminal height in cells
     */
    fun DrawScope.renderImages(
        placements: List<TerminalImagePlacement>,
        cellWidth: Float,
        cellHeight: Float,
        scrollOffset: Int,
        visibleRows: Int,
        terminalWidthCells: Int,
        terminalHeightCells: Int
    ) {
        for (placement in placements) {
            // Recalculate dimensions with actual cell metrics
            val dimensions = ImageDimensionCalculator.calculate(
                image = placement.image,
                terminalWidthCells = terminalWidthCells,
                terminalHeightCells = terminalHeightCells,
                cellWidthPx = cellWidth,
                cellHeightPx = cellHeight
            )

            // Calculate screen position
            // anchorRow is buffer-relative (negative = history, 0+ = screen)
            // We need to convert to visible row based on scroll offset
            val screenRow = placement.anchorRow + scrollOffset
            val screenCol = placement.anchorCol

            // Skip if completely outside visible area
            if (screenRow + dimensions.cellHeight < 0 || screenRow >= visibleRows) {
                continue
            }

            val bitmap = getOrDecodeImage(placement.image) ?: continue

            // Calculate pixel position
            val x = screenCol * cellWidth
            val y = screenRow * cellHeight

            // Calculate render size
            val renderWidth = dimensions.pixelWidth.toFloat()
            val renderHeight = dimensions.pixelHeight.toFloat()

            // Draw the image
            drawImage(
                image = bitmap,
                dstOffset = androidx.compose.ui.unit.IntOffset(x.toInt(), y.toInt()),
                dstSize = androidx.compose.ui.unit.IntSize(renderWidth.toInt(), renderHeight.toInt())
            )
        }
    }

    /**
     * Get visible image placements for the current scroll position.
     * Filters placements to only those overlapping the visible area.
     *
     * @param allPlacements All image placements from the terminal
     * @param scrollOffset Current scroll offset
     * @param visibleRows Number of visible rows
     * @return Filtered list of placements visible in current viewport
     */
    fun getVisiblePlacements(
        allPlacements: List<TerminalImagePlacement>,
        scrollOffset: Int,
        visibleRows: Int
    ): List<TerminalImagePlacement> {
        // Convert scroll offset to buffer rows
        // scrollOffset=0 means showing screen buffer (row 0+)
        // scrollOffset>0 means scrolled into history (showing row -scrollOffset)
        val visibleStartRow = -scrollOffset
        val visibleEndRow = visibleStartRow + visibleRows

        return allPlacements.filter { placement ->
            placement.overlapsRows(visibleStartRow, visibleEndRow)
        }
    }
}
