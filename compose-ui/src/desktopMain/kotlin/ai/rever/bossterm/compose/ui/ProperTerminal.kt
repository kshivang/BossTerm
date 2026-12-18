package ai.rever.bossterm.compose.ui

import ai.rever.bossterm.compose.window.surfaceOpacity
import ai.rever.bossterm.compose.window.LocalNativeWindowGlass
import ai.rever.bossterm.compose.window.LocalWindowGlassMode

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.rever.bossterm.core.util.TermSize
import ai.rever.bossterm.terminal.CursorShape
import ai.rever.bossterm.terminal.RequestOrigin
import ai.rever.bossterm.terminal.TerminalDisplay
import ai.rever.bossterm.terminal.emulator.mouse.MouseButtonCodes
import ai.rever.bossterm.terminal.emulator.mouse.MouseMode
import ai.rever.bossterm.terminal.model.BufferSnapshot
import ai.rever.bossterm.terminal.model.TerminalTextBuffer
import ai.rever.bossterm.terminal.model.image.TerminalImage
import ai.rever.bossterm.terminal.model.pool.VersionedBufferSnapshot
import ai.rever.bossterm.compose.rendering.CursorGlyph
import ai.rever.bossterm.compose.rendering.GlyphBlink
import ai.rever.bossterm.compose.rendering.analyzeCharacter
import ai.rever.bossterm.terminal.util.CharUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ai.rever.bossterm.compose.ComposeTerminalDisplay
import ai.rever.bossterm.compose.ConnectionState
import ai.rever.bossterm.compose.PreConnectScreen
import ai.rever.bossterm.compose.actions.addSplitPaneActions
import ai.rever.bossterm.compose.actions.addTabManagementActions
import ai.rever.bossterm.compose.actions.createBuiltinActions
import ai.rever.bossterm.compose.util.submitLine
import ai.rever.bossterm.compose.splits.NavigationDirection
import ai.rever.bossterm.compose.menu.MenuActions
import ai.rever.bossterm.compose.debug.DebugWindow
import ai.rever.bossterm.compose.features.ContextMenuController
import ai.rever.bossterm.compose.features.showHyperlinkContextMenu
import ai.rever.bossterm.compose.features.showTerminalContextMenu
import ai.rever.bossterm.compose.hyperlinks.Hyperlink
import ai.rever.bossterm.compose.hyperlinks.HyperlinkDetector
import ai.rever.bossterm.compose.hyperlinks.HyperlinkInfo
import ai.rever.bossterm.compose.hyperlinks.HyperlinkRegistry
import ai.rever.bossterm.compose.hyperlinks.HyperlinkRowCache
import ai.rever.bossterm.compose.hyperlinks.toHyperlinkInfo
import ai.rever.bossterm.compose.SelectionMode
import ai.rever.bossterm.compose.ime.IMEHandler
import ai.rever.bossterm.compose.search.RabinKarpSearch
import ai.rever.bossterm.compose.scrollbar.AlwaysVisibleScrollbar
import ai.rever.bossterm.compose.scrollbar.computeMatchPositions
import ai.rever.bossterm.compose.scrollbar.rememberTerminalScrollbarAdapter
import ai.rever.bossterm.compose.search.SearchBar
import ai.rever.bossterm.compose.rendering.RenderingContext
import ai.rever.bossterm.compose.rendering.RenderableBlock
import ai.rever.bossterm.compose.rendering.ImageRenderer
import ai.rever.bossterm.compose.rendering.FrameLatencyProbe
import ai.rever.bossterm.compose.rendering.TerminalCanvasRenderer
import ai.rever.bossterm.terminal.model.TerminalLine
import kotlin.math.abs
import androidx.compose.ui.graphics.luminance
import ai.rever.bossterm.compose.rendering.imageCellSlice
import ai.rever.bossterm.compose.blocks.BlockState
import ai.rever.bossterm.compose.selection.SelectionEngine
import ai.rever.bossterm.compose.settings.SettingsManager
import ai.rever.bossterm.compose.settings.theme.ThemeManager
import ai.rever.bossterm.compose.shell.ShellCustomizationUtils
import ai.rever.bossterm.compose.TerminalSession
import ai.rever.bossterm.compose.util.ColorUtils
import ai.rever.bossterm.compose.util.KeyMappingUtils
import ai.rever.bossterm.compose.input.createComposeMouseEvent
import ai.rever.bossterm.compose.input.createComposeMouseWheelEvent
import ai.rever.bossterm.compose.input.createMouseEvent
import ai.rever.bossterm.compose.input.toMouseModifierFlags
import ai.rever.bossterm.compose.input.isShiftPressed
import ai.rever.bossterm.compose.input.isAltPressed
import ai.rever.bossterm.compose.input.isCtrlOrMetaPressed
import ai.rever.bossterm.compose.input.isHyperlinkClick
import ai.rever.bossterm.core.typeahead.TerminalTypeAheadManager
import org.jetbrains.skia.FontMgr
import ai.rever.bossterm.terminal.TextStyle as BossTextStyle
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import java.io.File
import javax.swing.JFileChooser

/**
 * UI-thread confined. Both onGloballyPositioned and jobs launched by
 * rememberCoroutineScope run on Compose's UI dispatcher; callers must preserve
 * that confinement if this tracker is moved or reused elsewhere.
 */
private class GridStabilityTracker {
  var scheduledColumns: Int = -1
  var scheduledRows: Int = -1
  var job: Job? = null
}

/** A complete immutable frame retained while an application performs ?2026 updates. */
private data class StableTerminalRenderFrame(
  val buffer: VersionedBufferSnapshot,
  /**
   * History appends peeked in the same breath as [buffer], so the fold describes exactly the
   * lines this snapshot contains. Peeking outside the capture leaves a frame of residue when an
   * append lands between the two.
   */
  val historyDelta: HistoryDelta,
  val imagesById: Map<Long, TerminalImage>,
  /** Position, visibility and shape as one value, read under the same lock hold as [buffer]. */
  val cursor: ComposeTerminalDisplay.CursorSnapshot,
  /**
   * Local-echo column override, captured with the frame; null whenever type-ahead is not
   * actually predicting. Read live at composable scope it would re-enter the emulator lock on
   * every recomposition and pair a fresh column with this frame's row.
   */
  val typeAheadCursorX: Int?,
)

/**
 * A plain mutable box, UI-thread-confined.
 *
 * Deliberately not Compose state: this hands the pointer handler the snapshot the last frame
 * drew, and making it state would put a write in the apply phase that recomposes the whole
 * composable once per frame.
 */
internal class UiRef<T> {
  var value: T? = null
}

/** The last hover resolution, so repeat events on the same row cost nothing. */
internal class HoverRow(
  val snapshot: VersionedBufferSnapshot,
  val bufferRow: Int,
  val cwd: String?,
  val detectFilePaths: Boolean,
  val registryRevision: Int,
  val links: List<Hyperlink>,
)

/** UI-thread-confined retention committed only after an accepted composition applies. */
internal class StableRenderFrameHolder<T : Any> {
  private var frame: T? = null

  fun frameFor(candidate: T?): T? = candidate ?: frame

  fun commit(candidate: T) {
    frame = candidate
  }
}

/**
 * The offset a bottom-anchored viewport needs after [change] happened to history.
 *
 * `scrollOffset` counts back from the LIVE BOTTOM, so appending moves the user's content that many
 * rows further from the anchor; adding the count re-addresses the same lines. Extracted from the
 * composable so the edges are unit-testable.
 *
 * @param current the offset now; 0 means following the live bottom.
 * @param change what happened to history since the last fold.
 * @param historyCount history size after the change - the furthest back the viewport can address.
 */
/**
 * A fold computed during composition, waiting to be committed once that composition applies.
 *
 * Mutable and deliberately not Compose state: marking it consumed must not invalidate anything,
 * and a composition that is discarded simply never marks it, so the bank keeps its count.
 */
internal class PendingFold(val delta: HistoryDelta, val offset: Int) {
  var consumed: Boolean = false
}

internal fun foldHistoryAppends(current: Int, change: HistoryDelta, historyCount: Int): Int = when {
  // History was emptied under a scrolled-up viewport: every line it addressed is gone, so the only
  // sensible position left is the live bottom. Staying put would render blank until the user
  // scrolled again.
  change.cleared -> 0
  change.appended <= 0 -> current
  // Following the bottom is a position, not a pin: keep following it.
  current <= 0 -> current
  else -> (current + change.appended).coerceAtMost(historyCount)
}

/**
 * Proper terminal implementation using BossTerm's emulator.
 * This uses the real BossTerminal, BossEmulator, and TerminalTextBuffer from the core module.
 *
 * Refactored to support multiple tabs - accepts a TerminalTab with all per-tab state.
 */
@OptIn(
  ExperimentalComposeUiApi::class,
  ExperimentalTextApi::class,
  ExperimentalFoundationApi::class
)
@Composable
fun ProperTerminal(
  tab: TerminalSession,
  isActiveTab: Boolean,
  autoFocus: Boolean = false,  // Request focus after a delay (useful for dialogs)
  sharedFont: FontFamily,
  onTabTitleChange: (String) -> Unit,
  onNewTab: (() -> Unit)? = null,
  onNewTabAtCurrentPath: ((String) -> Unit)? = null,
  onSwitchShell: ((String) -> Unit)? = null,  // Windows: switch current tab's shell
  onNewPreConnectTab: () -> Unit = {},  // Ctrl+Shift+T: Test pre-connection input
  onCloseTab: () -> Unit = {},
  onNextTab: () -> Unit = {},
  onPreviousTab: () -> Unit = {},
  onSwitchToTab: (Int) -> Unit = {},
  onNewWindow: (() -> Unit)? = null,  // Cmd/Ctrl+N: New window
  onShowSettings: (() -> Unit)? = null,  // Open settings window
  onShowWelcomeWizard: (() -> Unit)? = null,  // Open welcome wizard
  onSplitHorizontal: (() -> Unit)? = null,  // Cmd+Shift+H: Split horizontally (top/bottom)
  onSplitVertical: (() -> Unit)? = null,  // Cmd+D: Split vertically (left/right)
  onClosePane: () -> Unit = {},  // Cmd+Shift+W: Close current pane
  onNavigatePane: (NavigationDirection) -> Unit = {},  // Navigate between panes directionally
  onNavigateNextPane: () -> Unit = {},  // Cmd+]: Navigate to next pane (cycles)
  onNavigatePreviousPane: () -> Unit = {},  // Cmd+[: Navigate to previous pane (cycles)
  onMoveToNewTab: (() -> Unit)? = null,  // Move current pane to new tab (context menu)
  onPaneFocus: () -> Unit = {},  // Called when pane receives mouse press (for split focus)
  menuActions: MenuActions? = null,
  enableDebugPanel: Boolean = true,  // Whether to show debug panel option in context menu
  customContextMenuItems: List<ai.rever.bossterm.compose.ContextMenuElement> = emptyList(),
  customContextMenuItemsProvider: (() -> List<ai.rever.bossterm.compose.ContextMenuElement>)? = null,  // Lambda to get fresh items after async callback
  onContextMenuOpen: (() -> Unit)? = null,  // Callback invoked right before context menu is shown (sync)
  onContextMenuOpenAsync: (suspend () -> Unit)? = null,  // Async callback - menu waits for completion before showing
  onLinkClick: ((HyperlinkInfo) -> Boolean)? = null,  // Custom link handler; return true if handled, false for default behavior
  hyperlinkRegistry: HyperlinkRegistry = HyperlinkDetector.registry,  // Per-instance hyperlink patterns
  modifier: Modifier = Modifier
) {
  // Extract session state (no more remember {} blocks - state lives in TerminalSession)
  val processHandle = tab.processHandle.value
  var connectionState by tab.connectionState
  var isFocused by tab.isFocused
  var scrollOffset by tab.scrollOffset
  var userScrollTrigger by remember { mutableStateOf(0) }  // Tracks user-initiated scrolls for scrollbar visibility
  val scope = rememberCoroutineScope()
  var hasPerformedInitialResize by remember { mutableStateOf(false) }  // Track initial resize
  var isModifierPressed by remember { mutableStateOf(false) }  // Track Ctrl/Cmd for hyperlink hover feedback
  // Remember whether the last press was forwarded to the TUI so Release can
  // mirror that exact decision (instead of re-reading the modifier on release,
  // which would mishandle the case where the user toggles Cmd/Ctrl between
  // press and release and leave the TUI with an unpaired button-down/up).
  var lastPressForwardedToTui by remember { mutableStateOf(false) }
  val focusRequester = remember { FocusRequester() }
  val textMeasurer = rememberTextMeasurer()
  val clipboardManager = LocalClipboardManager.current
  val density = LocalDensity.current  // Observe display density for multi-monitor support (#206)

  // Settings integration
  val settingsManager = remember { SettingsManager.instance }
  val settings by settingsManager.settings.collectAsState()
  val terminalRightGap = settings.rightEdgeGap()
  val terminalScrollbarWidth = settings.reservedScrollbarWidth()

  // Active theme, used as a fallback cursor color when no app has set one via OSC 12
  val activeTheme by ThemeManager.instance.currentTheme.collectAsState()

  // Use tab's terminal components
  val terminal = tab.terminal
  val textBuffer = tab.textBuffer
  val display = tab.display
  SideEffect { display.updateColorSettings(settings) }
  val gridStabilityTracker = remember(terminal) { GridStabilityTracker() }

  DisposableEffect(terminal) {
    onDispose { gridStabilityTracker.job?.cancel() }
  }

  // Lines appended to history since the last frame the UI took. Our scroll offset is counted back
  // from the LIVE BOTTOM, so every appended line moves the content the user is looking at one row
  // further from that anchor - sit scrolled up while a build streams and the viewport slides out
  // from under you. iTerm2 has the mirror-image problem (its viewport is top-anchored, so head
  // eviction moves it) and fixes it the same way: accumulate a count, apply it when the view takes
  // a frame (`syncResult.overflow` -> `PTYTextView.refreshAfterSync` -> `handleScrollbackOverflow:`).
  //
  // Accumulate lock-free on the emulator thread, apply on the UI thread. Deliberately NOT written
  // straight from the listener - that fires inside the buffer lock on the hottest path, and taking
  // Compose's snapshot lock under it is the lock inversion ComposeTerminalDisplay warns about.
  // Session-scoped, registered for the tab's lifetime: see TerminalSession.historyAppendBank.
  val historyAppendBank = tab.historyAppendBank

  /**
   * Move the viewport, clearing any banked appends when leaving the live bottom.
   *
   * Every path that takes the offset off 0 must go through this: appends banked while following
   * the bottom are not compensation for a scrolled viewport, and folding them makes the first
   * scrolled frame jump.
   */
  fun setScrollOffset(target: Int) = tab.scrollTo(target)

  // Command blocks captured for this session (OSC 133). Collected so the gutter
  // and scrollbar markers repaint as commands start and finish. Falls back to a
  // stable empty flow when this session does not track blocks.
  val commandBlockFlow = remember(tab) {
    tab.commandBlockTracker?.blocks
      ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList<ai.rever.bossterm.compose.blocks.CommandBlock>())
  }
  val commandBlocks by commandBlockFlow.collectAsState()

  // Command palette overlay visibility (toggled by the command_palette action).
  var commandPaletteVisible by remember { mutableStateOf(false) }

  // Workflows for this session (Phase 3); reloaded when cwd / settings change.
  val workflows = remember(tab.workingDirectory.value, settings.workflowsEnabled, settings.workflowExtraDirs) {
    if (settings.workflowsEnabled) {
      ai.rever.bossterm.compose.workflows.WorkflowStore(
        extraDirs = settings.workflowExtraDirs.map { java.io.File(it) }
      ).load(tab.workingDirectory.value)
    } else {
      emptyList()
    }
  }
  // When non-null, the workflow parameter dialog is shown for this workflow.
  var pendingWorkflow by remember { mutableStateOf<ai.rever.bossterm.compose.workflows.Workflow?>(null) }

  // History search overlay visibility (Ctrl+R when enabled and not in an alt-screen app).
  var historySearchVisible by remember { mutableStateOf(false) }

  // Search state from tab
  var searchVisible by tab.searchVisible
  var searchQuery by tab.searchQuery
  var searchCaseSensitive by remember { mutableStateOf(settings.searchCaseSensitive) }
  var searchMatches by tab.searchMatches

  // Debug panel state from tab
  var debugPanelVisible by tab.debugPanelVisible
  val debugCollector = tab.debugCollector
  var currentMatchIndex by tab.currentSearchMatchIndex

  // IME state from tab
  val imeState = tab.imeState

  // Selection state from tab (selectionTracker is the single source of truth)
  val selectionTracker = tab.selectionTracker
  var selectionMode by tab.selectionMode

  // X11-style selection clipboard from tab
  var selectionClipboard by tab.selectionClipboard

  // Scroll terminal to show a search match (only scroll if match not already visible)
  fun scrollToMatch(matchRow: Int) {
    val screenHeight = textBuffer.height

    // Calculate currently visible rows (in buffer coordinates)
    // scrollOffset=0 means viewing current screen (rows 0 to screenHeight-1)
    // scrollOffset=N means scrolled up N lines into history
    val visibleRowStart = -scrollOffset  // First visible buffer row
    val visibleRowEnd = visibleRowStart + screenHeight - 1  // Last visible buffer row

    // Only scroll if match is not visible
    if (matchRow < visibleRowStart) {
      // Match is above visible area, scroll up to show it (with 2-line margin from top)
      val targetOffset = -matchRow + 2
      setScrollOffset(targetOffset)
    } else if (matchRow > visibleRowEnd) {
      // Match is below visible area, scroll down to show it (with 2-line margin from bottom)
      val targetOffset = -(matchRow - screenHeight + 3)
      setScrollOffset(targetOffset)
    }
    // If match is already visible, don't scroll

    display.requestImmediateRedraw()
  }

  // Highlight a search match using selection
  fun highlightMatch(matchCol: Int, matchRow: Int, matchLength: Int) {
    // matchRow is already buffer-relative (from search), use directly
    // Selection rendering will convert buffer to screen coords
    selectionTracker.setSelection(
      startCol = matchCol,
      startRow = matchRow,
      endCol = matchCol + matchLength - 1,
      endRow = matchRow,
      mode = selectionMode
    )

    display.requestImmediateRedraw()
  }

  // Search function using Rabin-Karp algorithm for O(n+m) performance
  fun performSearch() {
    if (searchQuery.isEmpty()) {
      searchMatches = emptyList()
      currentMatchIndex = -1
      return
    }

    // Use snapshot for lock-free search - no blocking during search operation
    val snapshot = terminal.terminalTextBuffer.createSnapshot()

    // Use Rabin-Karp search for O(n+m) average case vs O(n*m) naive indexOf
    val rabinMatches = RabinKarpSearch.searchBuffer(
      snapshot = snapshot,
      pattern = searchQuery,
      ignoreCase = !searchCaseSensitive
    )

    // Convert to the expected Pair<Int, Int> format (column, row)
    val matches = rabinMatches.map { Pair(it.column, it.row) }

    searchMatches = matches
    currentMatchIndex = if (matches.isNotEmpty()) {
      // Scroll to and highlight the first match
      val (col, row) = matches[0]
      scrollToMatch(row)
      highlightMatch(col, row, searchQuery.length)
      0
    } else -1
  }

  // Trigger search on query change
  LaunchedEffect(searchQuery, searchCaseSensitive) {
    performSearch()
  }

  // Hyperlink state from tab
  var hoveredHyperlink by tab.hoveredHyperlink
  // Hover-time detection, memoized per buffer row on line identity. Plain holders, not Compose
  // state: nothing in the draw phase reads them, and the cache they replace was read AND
  // written inside the draw lambda, which invalidated the draw node and cost a second full text
  // render per frame.
  val hyperlinkCache = remember(textBuffer) { HyperlinkRowCache() }
  val hoverSnapshot = remember(textBuffer) { UiRef<VersionedBufferSnapshot>() }
  // Last row resolved, so a Move that stays on it skips the run walk entirely.
  val lastHover = remember(textBuffer) { UiRef<HoverRow>() }
  // Track previous hover state for consumer callbacks
  var previousHoveredHyperlink by remember { mutableStateOf<Hyperlink?>(null) }

  // Configure terminal's key encoder based on settings
  LaunchedEffect(settings.shiftEnterBehavior, settings.altSendsEscape) {
    val shiftEnterNewline = settings.shiftEnterBehavior == "newline"
    terminal.setShiftEnterSendsNewline(shiftEnterNewline)
    terminal.setAltSendsEscape(settings.altSendsEscape)
  }

  // ProcessTerminalOutput is now defined in TabController
  // No longer needed here since terminal output routing is set up during tab initialization

  // Cursor state is now captured atomically with snapshot inside remember() block
  // This prevents flickering caused by cursor updates triggering separate recompositions
  // Type-ahead cursor override is handled separately in the Canvas


  // Whether blink-attributed text is actually present in the visible region. The
  // renderer writes this back each frame via `blinkProbe` (no extra scan), and the
  // blink toggle loops below gate on it: with no blinking text on screen, a focused
  // idle terminal produces zero periodic repaints instead of ~3 full-canvas redraws/sec.
  var hasSlowBlinkText by remember { mutableStateOf(false) }
  var hasRapidBlinkText by remember { mutableStateOf(false) }
  val blinkProbe = remember { BooleanArray(2) }

  // Drag state for text selection
  var isDragging by remember { mutableStateOf(false) }
  var dragStartPos by remember { mutableStateOf<Offset?>(null) }  // Track initial mouse position for drag detection
  var cachedDragSnapshot by remember { mutableStateOf<BufferSnapshot?>(null) }  // Cached snapshot for drag performance

  // Auto-scroll state for drag selection beyond bounds
  var autoScrollJob by remember { mutableStateOf<Job?>(null) }
  var lastDragPosition by remember { mutableStateOf<Offset?>(null) }
  var canvasSize by remember { mutableStateOf(Size.Zero) }

  // Accumulated scroll delta for smooth trackpad scrolling on Windows
  // Windows sends small fractional deltas that get truncated to 0 with toInt()
  var accumulatedScrollDelta by remember { mutableStateOf(0f) }

  // Multi-click tracking for double-click (word select) and triple-click (line select)
  var lastClickTime by remember { mutableStateOf(0L) }
  var lastClickPosition by remember { mutableStateOf(Offset.Zero) }
  var clickCount by remember { mutableIntStateOf(0) }

  // Drag threshold: pixels mouse must move before considering it a drag (not just a click)
  val DRAG_THRESHOLD = 5f
  // Multi-click thresholds
  val MULTI_CLICK_TIME_THRESHOLD = 500L  // milliseconds
  val MULTI_CLICK_DISTANCE_THRESHOLD = 10f  // pixels
  // Auto-scroll constants (matching Swing TerminalPanel.java:218)
  val AUTO_SCROLL_SPEED = 0.05f  // Scroll coefficient: faster when further from bounds
  val AUTO_SCROLL_INTERVAL = 50L  // 20 Hz scroll rate when outside bounds

  // Context menu controller
  val contextMenuController = remember { ContextMenuController() }

  // Helper functions for context menu actions
  fun clearBuffer() {
    scope.launch {
      tab.writeUserInput(submitLine("clear"))
    }
  }

  fun clearScrollback() {
    val buffer = terminal.terminalTextBuffer
    // clearHistory() is a write operation, still needs lock
    buffer.lock()
    try {
      buffer.clearHistory()
    } finally {
      buffer.unlock()
    }
    // Every negative buffer row the memo holds just stopped existing, and the entries pin the
    // lines that were dropped.
    hyperlinkCache.clear()
    display.requestImmediateRedraw()
  }

  fun selectAll() {
    // Use snapshot for lock-free selection bounds calculation
    val snapshot = terminal.terminalTextBuffer.createSnapshot()
    // Select from start of history to end of screen
    selectionTracker.setSelection(
      startCol = 0,
      startRow = -snapshot.historyLinesCount,
      endCol = snapshot.width - 1,
      endRow = snapshot.height - 1,
      mode = selectionMode
    )
    display.requestImmediateRedraw()
  }

  // Auto-scroll function for drag selection beyond canvas bounds
  // Scrolls proportionally to distance from bounds while mouse is held outside
  // Note: cellWidthParam and cellHeightParam are passed because cellWidth/cellHeight are defined later in the composable
  fun startAutoScroll(position: Offset, cellWidthParam: Float, cellHeightParam: Float) {
    autoScrollJob?.cancel()
    autoScrollJob = scope.launch {
      while (isActive && isDragging) {
            val height = canvasSize.height

        // Calculate scroll amount based on distance from bounds
        val scrolled = when {
          position.y < 0 -> {
            // Dragging above canvas - scroll up into history
            val scrollDelta = (-position.y * AUTO_SCROLL_SPEED).toInt().coerceAtLeast(1)
            setScrollOffset(scrollOffset + scrollDelta)
            true
          }
          position.y > height -> {
            // Dragging below canvas - scroll down toward current
            val scrollDelta = ((position.y - height) * AUTO_SCROLL_SPEED).toInt().coerceAtLeast(1)
            setScrollOffset(scrollOffset - scrollDelta)
            true
          }
          else -> false  // Back in bounds
        }

        if (!scrolled) break  // Stop auto-scroll when back in bounds

        // Update selection end to track scroll position (using buffer-relative coordinates)
        lastDragPosition?.let { pos ->
          val visualCol = (pos.x / cellWidthParam).toInt().coerceIn(0, textBuffer.width - 1)
          val screenRow = when {
            pos.y < 0 -> 0  // Top of visible area
            pos.y > height -> ((height / cellHeightParam).toInt()).coerceAtMost(textBuffer.height - 1)
            else -> (pos.y / cellHeightParam).toInt()
          }
          val bufferRow = screenRow - scrollOffset  // Convert screen to buffer-relative row

          // Convert visual column to buffer column for grapheme-aware selection
          // Use cached snapshot for performance (created at drag start)
          val snapshot = cachedDragSnapshot ?: textBuffer.createSnapshot()
          val lineIndex = bufferRow + snapshot.historyLinesCount
          val bufferCol = if (lineIndex >= 0 && lineIndex < snapshot.height + snapshot.historyLinesCount) {
              val line = snapshot.getLine(lineIndex)
              if (line != null) {
                  TerminalCanvasRenderer.visualColToBufferCol(line, visualCol, snapshot.width)
              } else visualCol
          } else visualCol
          selectionTracker.updateEnd(bufferCol, bufferRow)
        }

        display.requestImmediateRedraw()
        delay(AUTO_SCROLL_INTERVAL)
      }
    }
  }

  // Detect macOS for keyboard shortcut handling (Cmd vs Ctrl)
  val isMacOS = remember { ShellCustomizationUtils.isMacOS() }

  // Create action registry with all built-in actions
  // Key on `tab` to ensure paste/write operations target the current tab
  val actionRegistry = remember(isMacOS, tab) {
    val registry = createBuiltinActions(
      selectionTracker = selectionTracker,
      selectionMode = object : MutableState<SelectionMode> {
        override var value: SelectionMode
          get() = selectionMode
          set(value) { selectionMode = value }
        override fun component1() = value
        override fun component2(): (SelectionMode) -> Unit = { selectionMode = it }
      },
      textBuffer = textBuffer,
      clipboardManager = clipboardManager,
      writeUserInput = tab::writeUserInput,
      pasteText = tab::pasteText,
      searchVisible = object : MutableState<Boolean> {
        override var value: Boolean
          get() = searchVisible
          set(value) { searchVisible = value }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { searchVisible = it }
      },
      debugPanelVisible = object : MutableState<Boolean> {
        override var value: Boolean
          get() = debugPanelVisible
          set(value) { debugPanelVisible = value }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { debugPanelVisible = it }
      },
      imeState = imeState,
      display = display,
      scope = scope,
      selectAllCallback = { selectAll() },
      isMacOS = isMacOS
    )

    // Add tab management shortcuts (Phase 5) - only if callbacks provided
    addTabManagementActions(
      registry = registry,
      onNewTab = onNewTab ?: {},
      onNewPreConnectTab = onNewPreConnectTab,
      onCloseTab = onCloseTab,
      onNextTab = onNextTab,
      onPreviousTab = onPreviousTab,
      onSwitchToTab = onSwitchToTab,
      onNewWindow = onNewWindow ?: {},
      isMacOS = isMacOS
    )

    // Add split pane management shortcuts - only if callbacks provided
    addSplitPaneActions(
      registry = registry,
      onSplitVertical = onSplitVertical ?: {},
      onSplitHorizontal = onSplitHorizontal ?: {},
      onClosePane = onClosePane,
      onMoveToNewTab = onMoveToNewTab,
      onNavigateUp = { onNavigatePane(NavigationDirection.UP) },
      onNavigateDown = { onNavigatePane(NavigationDirection.DOWN) },
      onNavigateLeft = { onNavigatePane(NavigationDirection.LEFT) },
      onNavigateRight = { onNavigatePane(NavigationDirection.RIGHT) },
      onNavigateNext = onNavigateNextPane,
      onNavigatePrevious = onNavigatePreviousPane,
      isMacOS = isMacOS
    )

    // Command-block actions (Phase 1). Enabled-gated by `commandBlocksEnabled`,
    // so they no-op and pass keys through when the feature is off.
    registry.registerAll(
      *ai.rever.bossterm.compose.blocks.CommandBlockActions.create(
        session = tab,
        clipboardManager = clipboardManager,
        isMacOS = isMacOS
      ).toTypedArray()
    )

    // Command palette (Phase 2). Cmd/Ctrl+Shift+P. Enabled-gated by
    // `commandPaletteEnabled`, so the hotkey passes through when disabled.
    registry.register(
      ai.rever.bossterm.compose.actions.TerminalAction(
        id = "command_palette",
        name = "Command Palette",
        keyStrokes = if (isMacOS) {
          listOf(ai.rever.bossterm.compose.actions.KeyStroke(key = Key.P, meta = true, shift = true))
        } else {
          listOf(ai.rever.bossterm.compose.actions.KeyStroke(key = Key.P, ctrl = true, shift = true))
        },
        enabled = { SettingsManager.instance.settings.value.commandPaletteEnabled },
        handler = {
          commandPaletteVisible = true
          true
        }
      )
    )

    // History search (Phase 4). Ctrl+R. Enabled-gated by `historySearchEnabled`
    // and ignored while a full-screen app owns the alternate screen, so vim/less
    // keep their own Ctrl+R.
    registry.register(
      ai.rever.bossterm.compose.actions.TerminalAction(
        id = "history_search",
        name = "Search History",
        keyStrokes = listOf(ai.rever.bossterm.compose.actions.KeyStroke(key = Key.R, ctrl = true)),
        enabled = {
          SettingsManager.instance.settings.value.historySearchEnabled &&
            !textBuffer.isUsingAlternateBuffer
        },
        handler = {
          historySearchVisible = true
          true
        }
      )
    )

    registry
  }

  // Wire up menu actions to the action registry
  LaunchedEffect(menuActions, actionRegistry, tab, scope) {
    menuActions?.apply {
      onCopy = { actionRegistry.getAction("copy")?.executeFromMenu() }
      onPaste = { actionRegistry.getAction("paste")?.executeFromMenu() }
      onSelectAll = { actionRegistry.getAction("select_all")?.executeFromMenu() }
      onClear = {
        // Clear screen by sending 'clear' command (same as context menu)
        scope.launch {
          tab.writeUserInput(submitLine("clear"))
        }
      }
      onFind = { actionRegistry.getAction("search")?.executeFromMenu() }
      onToggleDebug = { actionRegistry.getAction("debug_panel")?.executeFromMenu() }
      onBlockJumpPrev = { actionRegistry.getAction("block_jump_prev")?.executeFromMenu() }
      onBlockJumpNext = { actionRegistry.getAction("block_jump_next")?.executeFromMenu() }
      onBlockCopyOutput = { actionRegistry.getAction("block_copy_last_output")?.executeFromMenu() }
      onBlockRerun = { actionRegistry.getAction("block_rerun_last")?.executeFromMenu() }
    }
  }

  // Cursor blink state for BLINK_* cursor shapes, plus the frame the overlay draws. Both live
  // on one identity-stable holder so the overlay's draw lambda has a single stable capture.
  // Unkeyed on purpose: the three blink LaunchedEffects capture this holder but are not keyed
  // on it, so a key here could leave them writing an orphaned instance while the caret froze.
  val paintState = remember { TerminalPaintState() }

  // Use shared font loaded once by Main.kt (performance optimization for multiple tabs)
  // Font loading is expensive and should only happen once, not per tab

  // Per-tab override (remote mirrors fitting an oversized host grid) wins over the
  // global settings font. The renderer's measurement cache is keyed by font size, so
  // tabs at different sizes coexist safely.
  val effectiveFontSize =
    (tab as? ai.rever.bossterm.compose.tabs.TerminalTab)?.fontSizeOverride?.value ?: settings.fontSize

  val measurementStyle = remember(sharedFont, effectiveFontSize, density) {
    TextStyle(
      fontFamily = sharedFont,
      fontSize = effectiveFontSize.sp,
      fontWeight = FontWeight.Normal
    )
  }

  // Invalidate measurement cache when font, size, or display density changes (issue #147, #206)
  LaunchedEffect(sharedFont, effectiveFontSize, density) {
    ai.rever.bossterm.compose.rendering.TerminalCanvasRenderer.invalidateMeasurementCache()
  }

  // Cache cell dimensions and baseline offset (recalculated when font/size/density changes)
  // Measure a string of 100 characters to get accurate average advance width
  // This prevents cumulative rounding errors when rendering long lines
  val cellMetrics = remember(measurementStyle, density) {
    val sampleString = "W".repeat(100)  // 100 characters for precise averaging
    val measurement = textMeasurer.measure(sampleString, measurementStyle)
    val width = measurement.size.width.toFloat() / sampleString.length
    val singleMeasurement = textMeasurer.measure("W", measurementStyle)
    val height = singleMeasurement.size.height.toFloat()
    // Get baseline offset from top of text bounds
    val baseline = singleMeasurement.firstBaseline
    Triple(width, height, baseline)
  }
  val cellWidth = cellMetrics.first
  val baseCellHeight = cellMetrics.second  // Raw height without line spacing

  // Calculate effective line spacing based on settings and alternate buffer state
  val isUsingAlternateBuffer = textBuffer.isUsingAlternateBuffer
  val effectiveLineSpacing = if (settings.disableLineSpacingInAlternateBuffer && isUsingAlternateBuffer) {
    1.0f  // No line spacing in alternate buffer
  } else {
    settings.lineSpacing
  }

  // Apply line spacing to cell height
  val cellHeight = baseCellHeight * effectiveLineSpacing

  // Calculate line spacing gap (extra space added by line spacing)
  val lineSpacingGap = cellHeight - baseCellHeight

  // Update terminal with actual cell dimensions for accurate image placement.
  // Cell metrics are DEVICE px; the display scale lets image sizing interpret
  // intrinsic/px-spec image dimensions as logical px (half-size otherwise on 2x).
  LaunchedEffect(cellWidth, cellHeight, density) {
    terminal.setDisplayScale(density.density)
    terminal.setCellDimensions(cellWidth, cellHeight)
  }

  // Window focus + tab visibility gate every blink animation. Each toggle repaints a Canvas -
  // the whole text canvas for the two SGR clocks, the small cursor overlay for the caret. Letting
  // those loops run while the window is in the background, or for a tab that isn't the visible
  // one, wakes the CPU/GPU twice a second forever for no visible benefit (a major battery
  // drain). Gate them so an idle or backgrounded terminal produces zero periodic repaints,
  // matching iTerm2/Terminal.app (the cursor stops blinking when the app isn't frontmost). When
  // a loop is parked we freeze its flag to "visible" so the cursor shows solid and
  // blink-attributed text stays readable; the renderer still draws the unfocused cursor style
  // from `isFocused`.
  val blinkActive = isActiveTab && LocalWindowInfo.current.isWindowFocused

  // SLOW_BLINK animation timer (configurable via settings.slowTextBlinkMs).
  // enableTextBlinking is the master accessibility toggle. A non-positive interval means
  // "no blink" (also guards against a delay(0) busy-loop pegging a core).
  // Also gate on hasSlowBlinkText: if nothing on screen carries the SLOW_BLINK
  // attribute, there is nothing to animate, so park the loop (and freeze the flag
  // to "visible") instead of repainting the whole text canvas once a second for
  // no visible change.
  LaunchedEffect(blinkActive, hasSlowBlinkText, settings.enableTextBlinking, settings.slowTextBlinkMs) {
    if (!blinkActive || !hasSlowBlinkText || !settings.enableTextBlinking) {
      paintState.slowBlinkVisible = true
      return@LaunchedEffect
    }
    runBlinkPhase(settings.slowTextBlinkMs) { paintState.slowBlinkVisible = it }
  }

  // RAPID_BLINK animation timer (configurable via settings.rapidTextBlinkMs).
  LaunchedEffect(blinkActive, hasRapidBlinkText, settings.enableTextBlinking, settings.rapidTextBlinkMs) {
    if (!blinkActive || !hasRapidBlinkText || !settings.enableTextBlinking) {
      paintState.rapidBlinkVisible = true
      return@LaunchedEffect
    }
    runBlinkPhase(settings.rapidTextBlinkMs) { paintState.rapidBlinkVisible = it }
  }

  // Cursor blink animation timer (configurable via settings.caretBlinkMs).
  // caretBlinkMs <= 0 means "solid cursor, never blink" (the settings slider exposes 0 as
  // "Off"); runBlinkPhase shows the caret and returns rather than spinning on delay(0).
  LaunchedEffect(blinkActive, settings.caretBlinkMs) {
    if (!blinkActive) {
      paintState.caretVisible = true
      return@LaunchedEffect
    }
    runBlinkPhase(settings.caretBlinkMs) { paintState.caretVisible = it }
  }

  // PTY initialization and process monitoring are now handled by TabController
  // ProperTerminal only handles rendering and user interaction

  // Request focus when tab becomes active or changes
  // Use tab.id as key so effect re-triggers when switching between tabs
  // Also trigger on isActiveTab to handle focus after tab close
  LaunchedEffect(tab.id, isActiveTab) {
    if (isActiveTab) {
      delay(50)
      focusRequester.requestFocus()
    }
  }

  // AutoFocus: Request focus after a longer delay (for dialogs/embedded terminals)
  // This ensures focus is requested after the parent container is fully composed
  LaunchedEffect(autoFocus) {
    if (autoFocus) {
      delay(200)  // Longer delay to ensure dialog is fully ready
      focusRequester.requestFocus()
    }
  }

  // Resize PTY when it becomes available
  // This fixes the initial size issue: onGloballyPositioned fires and resizes the terminal buffer,
  // but processHandle is NULL at that point. When the PTY connects, we need to sync its size.
  LaunchedEffect(processHandle) {
    processHandle?.let { handle ->
      handle.resize(textBuffer.width, textBuffer.height)
    }
  }

  // Observe icon title changes from OSC 1 sequence for tab labels (XTerm standard)
  // Icon title (OSC 1) is used for tab labels in modern terminals
  // Window title (OSC 2) is used for the main window title bar
  // Using reactive Flow instead of polling for immediate updates and better resource efficiency
  //
  // Keyed by tab.id (NOT Unit): TabbedTerminal renders only the active tab and
  // reuses this ProperTerminal composition across tab switches. With a Unit key
  // the collector never relaunched, so after switching tabs it kept the FIRST
  // tab's onTabTitleChange closure — routing OSC-1 titles (e.g. "claude") onto
  // the wrong tab. Re-keying rebinds the flow and the callback together.
  LaunchedEffect(tab.id) {
    display.iconTitleFlow.collect { newTitle ->
      if (newTitle.isNotEmpty()) {
        onTabTitleChange(newTitle)
      }
    }
  }

  // Bell (BEL character) handling - play sound and/or visual flash
  var visualBellActive by remember { mutableStateOf(false) }
  val bellTrigger by display.bellTrigger
  LaunchedEffect(bellTrigger) {
    if (bellTrigger > 0) {
      // Play audible bell if enabled
      if (settings.audibleBell) {
        java.awt.Toolkit.getDefaultToolkit().beep()
      }
      // Visual bell - flash screen if enabled
      if (settings.visualBell) {
        visualBellActive = true
        delay(100)  // Flash duration
        visualBellActive = false
      }
    }
  }

  // Scrollbar adapter that bridges terminal scroll state with Compose scrollbar
  // Note: historySize and screenHeight lambdas read textBuffer properties without locks.
  // This is acceptable because:
  // 1. Reads are atomic (single int reads)
  // 2. Values change rarely (only on resize or history growth)
  // 3. Worst case: scrollbar shows slightly stale values for 1 frame
  // 4. Creating snapshots here would degrade scrolling performance
  val scrollbarAdapter = rememberTerminalScrollbarAdapter(
    terminalScrollOffset = rememberUpdatedState(scrollOffset),
    historySize = {
      textBuffer.historyLinesCount
    },
    screenHeight = { textBuffer.height },
    cellHeight = { cellHeight },
    onScroll = { newOffset ->
      setScrollOffset(newOffset)
      display.requestImmediateRedraw() // Immediate redraw for responsive scrolling
    }
  )

  /**
   * Mouse reporting decision logic (Issue #20)
   *
   * Determines if mouse event should be forwarded to terminal application (vim, tmux, etc.)
   * or handled locally (selection, scrolling).
   *
   * Key behavior:
   * - Shift+Click ALWAYS forces local action, even when app has mouse mode
   * - Without Shift: respects application's mouse mode settings
   *
   * @return true when mouse event should be forwarded to terminal app
   */
  fun isRemoteMouseAction(shiftPressed: Boolean): Boolean {
    return settings.enableMouseReporting && display.isMouseReporting() && !shiftPressed
  }

  /**
   * Convert pixel position to character cell coordinates (0-based).
   * Clamps coordinates to valid terminal bounds.
   *
   * Note: Reads textBuffer.width/height without locks (acceptable for mouse coordinate conversion).
   * Atomic reads, worst case: mouse maps to slightly wrong cell for 1 frame during resize.
   *
   * @param position Offset in pixels from top-left corner
   * @return Pair of (col, row) in 0-based character coordinates
   */
  fun pixelToCharCoords(position: Offset): Pair<Int, Int> {
    val col = (position.x / cellWidth).toInt().coerceIn(0, textBuffer.width - 1)
    val row = (position.y / cellHeight).toInt().coerceIn(0, textBuffer.height - 1)
    return Pair(col, row)
  }

  /**
   * Drag-and-drop target for file path pasting (like iTerm2).
   * When files are dropped on the terminal, their paths are pasted with shell escaping.
   */
  val dropTarget = remember(tab) {
    object : DragAndDropTarget {
      override fun onDrop(event: DragAndDropEvent): Boolean {
        val transferable = event.awtTransferable
        if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
          @Suppress("UNCHECKED_CAST")
          val files = transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File>
          val paths = files.joinToString(" ") { file ->
            escapePathForShell(file.absolutePath)
          }
          if (paths.isNotEmpty()) {
            tab.pasteText(paths)
          }
          return true
        }
        return false
      }
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .onPreviewKeyEvent { keyEvent ->
        if (keyEvent.type == KeyEventType.KeyDown) {
          // The host user is interacting with this pane — release any remote
          // "fit host to my screen" resize (no-op unless a fit is active here).
          ai.rever.bossterm.compose.share.SessionShareManager.notifyHostInteraction(tab.id)
        }
        // Handle Cmd+F toggle at the top level so it works regardless of which child has focus
        if (keyEvent.type == KeyEventType.KeyDown) {
          val action = actionRegistry.getAction("search")
          if (action != null && action.matchesKeyEvent(keyEvent, isMacOS)) {
            action.execute(keyEvent)
            // When closing search, restore focus to terminal
            if (!searchVisible) {
              scope.launch {
                kotlinx.coroutines.delay(50)
                focusRequester.requestFocus()
              }
            }
            return@onPreviewKeyEvent true
          }
        }
        false
      }
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .onGloballyPositioned { coordinates ->
          // Remote mirror tabs are sized by the host (PaneResize), so we don't auto-fit them to
          // the local canvas — that would fight the host's grid. We only RECORD the grid that
          // would fit our canvas, so the explicit "Fit to host" / "Fit to client" menu actions
          // can use it (resize the host to us, or resize our window to the host's grid).
          if (tab.isRemote) {
            (tab as? ai.rever.bossterm.compose.tabs.TerminalTab)?.let { t ->
              if (cellWidth > 0f && cellHeight > 0f) {
                val contentSize = terminalContentSize(coordinates.size, density, terminalScrollbarWidth, terminalRightGap)
                val w = contentSize.width
                val h = contentSize.height
                if (w >= 10 && h >= 10) {
                  val fitCols = (w / cellWidth).toInt().coerceAtLeast(2)
                  val fitRows = (h / cellHeight).toInt().coerceAtLeast(2)
                  val changed = t.remoteFitCols != fitCols || t.remoteFitRows != fitRows
                  t.remoteFitCols = fitCols
                  t.remoteFitRows = fitRows
                  // Daemon-attached tab: the GUI is the real display, so drive the daemon session's
                  // size from our canvas (ordinary mirrors leave onRemoteFit null → host stays
                  // authoritative).
                  if (changed) t.onRemoteFit?.invoke(fitCols, fitRows)
                }
              }
            }
            return@onGloballyPositioned
          }
          // Detect window size changes and resize terminal accordingly
          // Note: This fires frequently, but we validate dimensions carefully to prevent crashes
          // Match both canvases at every display density, including the trailing margin.
          val contentSize = terminalContentSize(coordinates.size, density, terminalScrollbarWidth, terminalRightGap)
          val newWidth = contentSize.width
          val newHeight = contentSize.height

          // Ensure we have valid dimensions (minimum 10x10 pixels to prevent crashes)
          if (newWidth >= 10 && newHeight >= 10 && cellWidth > 0f && cellHeight > 0f) {
            // Use floor division to ensure we don't calculate more rows than actually fit
            val newCols = (newWidth / cellWidth).toInt().coerceAtLeast(5)
            val newRows = (newHeight / cellHeight).toInt().coerceAtLeast(2)
            val currentCols = textBuffer.width
            val currentRows = textBuffer.height

            // Resize on first render OR when dimensions change (ensures PTY gets correct size on startup).
            // Tiny panes are valid; geometry-dependent MCP content separately waits
            // for consecutive stable samples so a transient first pass is not trusted.
            if (!hasPerformedInitialResize || currentCols != newCols || currentRows != newRows) {
              // Resize terminal buffer and notify PTY process (sends SIGWINCH)
              val engine = (tab as? ai.rever.bossterm.compose.tabs.TerminalTab)?.sessionEngine
              if (engine != null) engine.resize(newCols, newRows)
              else terminal.resize(TermSize(newCols, newRows), RequestOrigin.User)
              // Clear type-ahead predictions on resize (terminal state is no longer predictable)
              tab.typeAheadManager?.onResize()
              // Reset scroll to bottom on resize - history size may have changed, making old offset invalid
              // This ensures the user sees the current screen content after resize
              scrollOffset = 0
              // A reflow rewrites every line, so every memoized row is stale. Dropping them also
              // releases the TerminalLines the memo pins, which would otherwise outlive their
              // eviction from history.
              hyperlinkCache.clear()
              // Also notify the process handle if available (must be launched in coroutine)
              if (engine == null) scope.launch {
                processHandle?.resize(newCols, newRows)
              }
              // Force redraw with new buffer dimensions (critical for initial size)
              display.requestImmediateRedraw()
              hasPerformedInitialResize = true
            }
            // Layout latch for MCP show_image (issue #324): this terminal has now
            // been measured by a layout pass — real cell metrics pushed
            // explicitly (the LaunchedEffect that normally pushes them has no
            // ordering guarantee vs. this callback), grid resize applied above
            // if needed. Keyed on the TERMINAL's own latch, NOT on
            // hasPerformedInitialResize: this composition is reused across tab
            // switches, so the composition-scoped flag is already true when a
            // freshly created tab's session first lands here. Geometry-dependent
            // paths use the separate grid-stability gate below before trusting
            // the measured dimensions.
            if (!terminal.isUiLayoutReady) {
              // This deliberately duplicates the LaunchedEffect metric push:
              // this layout callback is the ordering boundary for the ready latch.
              terminal.setDisplayScale(density.density)
              terminal.setCellDimensions(cellWidth, cellHeight)
              terminal.markUiLayoutReady()
            }
            // Trust small grids only after they remain unchanged long enough to
            // outlive the transient first layout pass. This also covers show_image
            // calls that reuse an existing tiny pane and therefore do not run the
            // freshly-created-pane readiness gate in BossTermMcpServer.
            if (gridStabilityTracker.scheduledColumns != newCols ||
              gridStabilityTracker.scheduledRows != newRows
            ) {
              gridStabilityTracker.scheduledColumns = newCols
              gridStabilityTracker.scheduledRows = newRows
              gridStabilityTracker.job?.cancel()
              gridStabilityTracker.job = scope.launch {
                kotlinx.coroutines.delay(180)
                if (textBuffer.width == newCols && textBuffer.height == newRows) {
                  terminal.markGridStable(newCols, newRows)
                } else if (gridStabilityTracker.scheduledColumns == newCols &&
                  gridStabilityTracker.scheduledRows == newRows
                ) {
                  // An external resize won the race. Let the next layout callback
                  // schedule this measured grid again instead of treating it as done.
                  gridStabilityTracker.scheduledColumns = -1
                  gridStabilityTracker.scheduledRows = -1
                }
              }
            }
          }
        }
        .fillMaxSize()
        .background(settings.defaultBackgroundColor.copy(
            // Whole-window glass is tinted once by the window surface, including
            // the toolbar. A second terminal-only tint creates a visible seam.
            alpha = if (LocalNativeWindowGlass.current && LocalWindowGlassMode.current.includesTerminal) 0f
                else LocalWindowGlassMode.current.terminalOpacity(settings.surfaceOpacity(LocalNativeWindowGlass.current))
        ))
        .dragAndDropTarget(
          shouldStartDragAndDrop = { true },
          target = dropTarget
        )
        .onPointerEvent(PointerEventType.Press) { event ->
          val change = event.changes.first()
          // Skip if event was already consumed by an overlay (SearchBar, DebugPanel, etc.)
          if (change.isConsumed) return@onPointerEvent
          if (change.pressed && change.previousPressed.not()) {
            // Host user clicked into this pane — release any remote "fit host"
            // resize (no-op unless a fit is active here).
            ai.rever.bossterm.compose.share.SessionShareManager.notifyHostInteraction(tab.id)
            // FIRST: Set pane focus before any other processing
            // This ensures split pane focus is set even when mouse events are
            // forwarded to terminal applications (like nvim with mouse reporting)
            onPaneFocus()

            // Restore keyboard focus on every press. Required when the press is
            // forwarded to a mouse-reporting TUI (claude, vim, htop, nvim, ...)
            // via the early-return below and the previous focus owner was a
            // sibling Compose element (e.g. a Button in an embedder's sidebar).
            // Without this the cursor looks focused but PTY input is dropped.
            // Mirrors the delay(50) pattern at the LaunchedEffect above and the
            // search-close handler — lets recomposition / focus release settle
            // before requesting. Idempotent with the requestFocus() calls in
            // the click branches further down.
            scope.launch {
              delay(50)
              focusRequester.requestFocus()
            }

            // Check if mouse event should be forwarded to terminal application
            // NOTE: Exclude right-click (Secondary) from forwarding so context menu always works
            // NOTE: Also bypass when Cmd/Ctrl is held — the user is interacting with a
            // hyperlink (open via line ~1042) or otherwise driving the BossTerm UI, not
            // the TUI. Symmetric with the Move-handler bypass and how shift bypasses
            // for text selection. Without this, Cmd+click on a URL in mouse-reporting
            // TUIs (claude, vim with mouse=a, ...) gets eaten by the TUI. Modifier is
            // read straight off the AWT event (focus-independent) rather than the
            // canvas-focus-gated isModifierPressed flag.
            val shiftPressed = event.isShiftPressed()
            val cmdOrCtrlHeld = event.isCtrlOrMetaPressed()
            isModifierPressed = cmdOrCtrlHeld
            // Reset eagerly; flip true below only if we actually forward this press.
            // Ensures Release pairs with the correct Press decision.
            lastPressForwardedToTui = false
            if (settings.enableMouseReporting && isRemoteMouseAction(shiftPressed) && event.button != PointerButton.Secondary && !cmdOrCtrlHeld) {
              // If button is null, skip remote forwarding and fall through to local handling
              // Button can be null for touch events, stylus input, or exotic input devices
              event.button?.let { button ->
                val (col, row) = pixelToCharCoords(change.position)
                val mouseEvent = createComposeMouseEvent(event, button)
                terminal.mousePressed(col, row, mouseEvent)
                lastPressForwardedToTui = true
                change.consume()
                return@onPointerEvent
              } ?: run {
                if (settings.debugModeEnabled) {
                  println("Mouse press with null button at (${change.position.x}, ${change.position.y}) - handling locally")
                }
              }
            }

            // Check for right-click (secondary button) - always handle locally for context menu
            if (event.button == PointerButton.Secondary) {
              // Capture values needed for showing menu
              val pos = change.position
              val currentHoveredHyperlink = hoveredHyperlink

              // Helper to open folder picker and cd to selected folder
              fun openFolderPicker() {
                // Get current working directory before switching threads
                val cwd = tab.workingDirectory.value

                // Run dialog on AWT Event Dispatch Thread to avoid Compose reentry issues
                javax.swing.SwingUtilities.invokeLater {
                  val fileChooser = JFileChooser().apply {
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    dialogTitle = "Open Folder"
                    approveButtonText = "Select"
                    // Start from current working directory if available
                    cwd?.let { currentDirectory = File(it) }
                  }
                  val result = fileChooser.showOpenDialog(null)
                  if (result == JFileChooser.APPROVE_OPTION) {
                    val selectedFolder = fileChooser.selectedFile
                    if (selectedFolder != null && selectedFolder.isDirectory) {
                      // Escape path for shell (handle spaces and special characters)
                      val escapedPath = selectedFolder.absolutePath
                        .replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("$", "\\$")
                        .replace("`", "\\`")
                      // Send cd command followed by ls to show folder contents
                      tab.writeUserInput(submitLine("cd \"$escapedPath\" && ls"))
                    }
                  }
                }
              }

              // Helper to show the context menu (called after async callback if provided)
              fun doShowContextMenu() {
                // Get fresh items from provider if available, otherwise use static list
                // This is called AFTER onContextMenuOpenAsync completes, so provider can return fresh data
                val baseCustomItems = customContextMenuItemsProvider?.invoke() ?: customContextMenuItems
                // Append command-block actions (only when enabled and blocks exist).
                val blockMenuItems: List<ai.rever.bossterm.compose.ContextMenuElement> =
                  if (settings.commandBlocksEnabled &&
                      tab.commandBlockTracker?.blocks?.value?.isNotEmpty() == true) {
                    listOf(
                      ai.rever.bossterm.compose.ContextMenuSection("cmd_blocks_section", "Command Block"),
                      ai.rever.bossterm.compose.ContextMenuItem("block_copy_output", "Copy Last Command Output") {
                        actionRegistry.getAction("block_copy_last_output")?.executeFromMenu()
                      },
                      ai.rever.bossterm.compose.ContextMenuItem("block_copy_command", "Copy Last Command") {
                        actionRegistry.getAction("block_copy_last_command")?.executeFromMenu()
                      },
                      ai.rever.bossterm.compose.ContextMenuItem("block_rerun", "Re-run Last Command") {
                        actionRegistry.getAction("block_rerun_last")?.executeFromMenu()
                      },
                    )
                  } else {
                    emptyList()
                  }
                val effectiveCustomItems = baseCustomItems + blockMenuItems

                // Check if we're hovering over a hyperlink
                if (currentHoveredHyperlink != null) {
                  val link = currentHoveredHyperlink
                  showHyperlinkContextMenu(
                    controller = contextMenuController,
                    x = pos.x,
                    y = pos.y,
                    url = link.url,
                    onOpenLink = {
                      val info = link.toHyperlinkInfo()
                      val handled = onLinkClick?.invoke(info) ?: false
                      if (!handled) {
                        HyperlinkDetector.openUrl(link.url)
                      }
                    },
                    onCopyLinkAddress = { clipboardManager.setText(AnnotatedString(link.url)) },
                    hasSelection = selectionTracker.hasSelection(),
                    onCopy = {
                      val snapshot = textBuffer.createIncrementalSnapshot()
                      val resolved = selectionTracker.resolveToCoordinates(snapshot)
                      if (resolved != null) {
                        val selectedText = SelectionEngine.extractSelectedTextTrimmed(
                          textBuffer, resolved.toStartPair(), resolved.toEndPair(), resolved.mode
                        )
                        if (selectedText.isNotEmpty()) {
                          clipboardManager.setText(AnnotatedString(selectedText))
                        }
                      }
                    },
                    onPaste = {
                      try {
                        val text = clipboardManager.getText()?.text
                        if (!text.isNullOrEmpty()) {
                          scope.launch {
                            try {
                              tab.pasteText(text)
                            } catch (e: Exception) {
                              println("ERROR: Failed to paste text via context menu: ${e.message}")
                            }
                          }
                        }
                      } catch (e: Exception) {
                        println("ERROR: Failed to access clipboard: ${e.message}")
                      }
                    },
                    onSelectAll = { selectAll() },
                    onClearScreen = { clearBuffer() },
                    onClearScrollback = { clearScrollback() },
                    onFind = { searchVisible = true },
                    onOpenFolder = { openFolderPicker() },
                    onNewTab = onNewTab,
                    onNewTabAtCurrentPath = tab.workingDirectory.value?.let { cwd ->
                        onNewTabAtCurrentPath?.let { createAtPath -> { createAtPath(cwd) } }
                    },
                    onSwitchShell = onSwitchShell,
                    onSplitVertical = onSplitVertical,
                    onSplitHorizontal = onSplitHorizontal,
                    onMoveToNewTab = onMoveToNewTab,
                    onClosePane = if (onMoveToNewTab != null) onClosePane else null,
                    onShowDebug = if (enableDebugPanel && settings.debugModeEnabled) {
                      { debugPanelVisible = !debugPanelVisible }
                    } else null,
                    onShowSettings = onShowSettings,
                    onShowWelcomeWizard = onShowWelcomeWizard,
                    customItems = effectiveCustomItems
                  )
                } else {
                  showTerminalContextMenu(
                    controller = contextMenuController,
                    x = pos.x,
                    y = pos.y,
                    hasSelection = selectionTracker.hasSelection(),
                    onCopy = {
                      val snapshot = textBuffer.createIncrementalSnapshot()
                      val resolved = selectionTracker.resolveToCoordinates(snapshot)
                      if (resolved != null) {
                        val selectedText = SelectionEngine.extractSelectedTextTrimmed(
                          textBuffer, resolved.toStartPair(), resolved.toEndPair(), resolved.mode
                        )
                        if (selectedText.isNotEmpty()) {
                          clipboardManager.setText(AnnotatedString(selectedText))
                        }
                      }
                    },
                    onPaste = {
                      try {
                        val text = clipboardManager.getText()?.text
                        if (!text.isNullOrEmpty()) {
                          scope.launch {
                            try {
                              tab.pasteText(text)
                            } catch (e: Exception) {
                              println("ERROR: Failed to paste text via context menu: ${e.message}")
                            }
                          }
                        }
                      } catch (e: Exception) {
                        println("ERROR: Failed to access clipboard: ${e.message}")
                      }
                    },
                    onSelectAll = { selectAll() },
                    onClearScreen = { clearBuffer() },
                    onClearScrollback = { clearScrollback() },
                    onFind = { searchVisible = true },
                    onOpenFolder = { openFolderPicker() },
                    onNewTab = onNewTab,
                    onNewTabAtCurrentPath = tab.workingDirectory.value?.let { cwd ->
                        onNewTabAtCurrentPath?.let { createAtPath -> { createAtPath(cwd) } }
                    },
                    onSwitchShell = onSwitchShell,
                    onSplitVertical = onSplitVertical,
                    onSplitHorizontal = onSplitHorizontal,
                    onMoveToNewTab = onMoveToNewTab,
                    onClosePane = if (onMoveToNewTab != null) onClosePane else null,
                    onShowDebug = if (enableDebugPanel && settings.debugModeEnabled) {
                      { debugPanelVisible = !debugPanelVisible }
                    } else null,
                    onShowSettings = onShowSettings,
                    onShowWelcomeWizard = onShowWelcomeWizard,
                    customItems = effectiveCustomItems
                  )
                }
              }

              // If async callback provided, wait for it to complete before showing menu
              if (onContextMenuOpenAsync != null) {
                scope.launch {
                  onContextMenuOpenAsync.invoke()
                  doShowContextMenu()
                }
              } else {
                // Legacy sync callback - invoke and show menu immediately
                onContextMenuOpen?.invoke()
                doShowContextMenu()
              }

              change.consume()
              return@onPointerEvent
            }

            // Check for middle-click paste (tertiary button)
            if (event.button == PointerButton.Tertiary && settings.pasteOnMiddleClick) {
              val text = if (settings.emulateX11CopyPaste) {
                // X11 mode: Paste from selection clipboard (middle-click buffer)
                selectionClipboard
              } else {
                // Normal mode: Paste from system clipboard
                clipboardManager.getText()?.text
              }
              if (!text.isNullOrEmpty() && processHandle != null) {
                scope.launch {
                  try {
                    tab.pasteText(text)
                  } catch (e: Exception) {
                    println("ERROR: Failed to paste text via middle-click: ${e.message}")
                    e.printStackTrace()
                  }
                }
                // Ensure focus is on terminal canvas after middle-click paste (for split view)
                focusRequester.requestFocus()
                change.consume()
                return@onPointerEvent
              }
            }

            // Check for hyperlink click with Ctrl/Cmd modifier
            // Standard terminal behavior: Ctrl+Click (Windows/Linux) or Cmd+Click (macOS)
            if (hoveredHyperlink != null && event.isHyperlinkClick()) {
              val link = hoveredHyperlink!!
              val info = link.toHyperlinkInfo()
              val handled = onLinkClick?.invoke(info) ?: false
              if (!handled) {
                HyperlinkDetector.openUrl(link.url)
              }
              // Opening the URL hands focus to the browser, so the canvas never
              // sees the Cmd/Ctrl KeyUp — isModifierPressed would stay true and
              // the renderer would keep the link underlined indefinitely. Clear
              // both flags and force a redraw so the underline drops now; the
              // next Move event after the user re-engages will reset them
              // naturally based on the actual cursor + modifier state.
              isModifierPressed = false
              hoveredHyperlink = null
              display.requestImmediateRedraw()
              change.consume()
              return@onPointerEvent
            }

            // Multi-click detection for word/line selection
            // Track click count based on time and position deltas
            val currentTime = System.currentTimeMillis()
            val currentPosition = change.position
            val timeDelta = currentTime - lastClickTime
            val dx = currentPosition.x - lastClickPosition.x
            val dy = currentPosition.y - lastClickPosition.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)

            // Determine if this is a multi-click or a new click sequence
            if (timeDelta < MULTI_CLICK_TIME_THRESHOLD && distance < MULTI_CLICK_DISTANCE_THRESHOLD) {
              clickCount++
            } else {
              clickCount = 1
            }

            lastClickTime = currentTime
            lastClickPosition = currentPosition

            // Track start position but don't create selection yet
            // This allows distinguishing click (no selection) from drag (selection)
            dragStartPos = change.position

            // Branch on click count for different selection modes
            when (clickCount) {
              1 -> {
                // Single click: Clear selection on LEFT-CLICK only (not right-click)
                // Also preserve selection during search navigation
                if (event.button != androidx.compose.ui.input.pointer.PointerButton.Secondary && !searchVisible) {
                  selectionTracker.clearSelection()
                }
                isDragging = false
                cachedDragSnapshot = null  // Clear cached snapshot
                // Ensure focus is on terminal canvas after click
                focusRequester.requestFocus()
              }
              2 -> {
                // Double-click: Smart word selection (URLs, paths, quoted strings)
                // Convert screen coords to buffer-relative for selection
                val (col, screenRow) = pixelToCharCoords(currentPosition)
                val bufferRow = screenRow - scrollOffset
                val (start, end) = SelectionEngine.selectWordAtSmart(col, bufferRow, textBuffer)
                selectionTracker.setSelection(start.first, start.second, end.first, end.second, selectionMode)
                isDragging = false
                cachedDragSnapshot = null  // Clear cached snapshot

                // Clear search when user manually selects text
                if (searchVisible) {
                  searchVisible = false
                  searchQuery = ""
                  searchMatches = emptyList()
                }
                // Ensure focus is on terminal canvas after click
                focusRequester.requestFocus()
              }
              else -> {
                // Triple-click (or more): Select entire logical line (with wrapped lines)
                // Uses expandToLogicalLine which also trims trailing whitespace
                val (col, screenRow) = pixelToCharCoords(currentPosition)
                val bufferRow = screenRow - scrollOffset
                val (start, end) = SelectionEngine.expandToLogicalLine(bufferRow, textBuffer)
                selectionTracker.setSelection(start.first, start.second, end.first, end.second, selectionMode)
                isDragging = false
                cachedDragSnapshot = null  // Clear cached snapshot

                // Clear search when user manually selects text
                if (searchVisible) {
                  searchVisible = false
                  searchQuery = ""
                  searchMatches = emptyList()
                }
                // Ensure focus is on terminal canvas after click
                focusRequester.requestFocus()
              }
            }

            // Phase 2: Immediate redraw for mouse input
            display.requestImmediateRedraw()
          }
        }
        .onPointerEvent(PointerEventType.Move) { event ->
          val change = event.changes.first()
          // Skip if event was already consumed by an overlay
          if (change.isConsumed) return@onPointerEvent
          val pos = change.position
          val startPos = dragStartPos
          // Recover hover feedback after a modifier release outside this canvas.
          // Synthetic layout moves have no native keyboard state.
          if (event.nativeEvent != null) isModifierPressed = event.isCtrlOrMetaPressed()

          // Check if mouse event should be forwarded to terminal application.
          // When the user is holding Cmd/Ctrl for hyperlink interaction, bypass
          // the mouse-reporting forward (same as shift bypasses for selection)
          // so the hover-detection block below can set hoveredHyperlink and the
          // renderer can draw the link underline. Press/Release apply the same
          // bypass — see those handlers. Scroll keeps current forwarding so
          // Ctrl+wheel (TUI font zoom / pager input) still reaches the TUI.
          //
          // Drag (button held): mirror the Press decision via lastPressForwardedToTui
          // so toggling Cmd mid-drag does not strand half a sequence at the TUI.
          // Pure motion (no button): each event is independent — read the modifier
          // straight off the AWT event (focus-independent).
          val shiftPressed = event.isShiftPressed()
          val forwardThisMove = if (change.pressed) {
            lastPressForwardedToTui
          } else {
            !event.isCtrlOrMetaPressed()
          }
          if (settings.enableMouseReporting && isRemoteMouseAction(shiftPressed) && forwardThisMove) {
            val (col, row) = pixelToCharCoords(pos)
            if (change.pressed) {
              // Button is held - this is a drag event (BUTTON_MOTION or ALL_MOTION modes)
              event.button?.let { button ->
                val mouseEvent = createComposeMouseEvent(event, button)
                terminal.mouseDragged(col, row, mouseEvent)
              }
            } else if (display.mouseMode.value == MouseMode.MOUSE_REPORTING_ALL_MOTION) {
              // No button pressed - pure move event, only sent in ALL_MOTION mode
              // Check mode before sending to avoid excessive events in other modes
              val mouseEvent = createMouseEvent(MouseButtonCodes.NONE, event.toMouseModifierFlags())
              terminal.mouseMoved(col, row, mouseEvent)
            }
            change.consume()
            return@onPointerEvent
          }

          // Check for hyperlink hover. Detection is resolved for THIS row only, on demand:
          // the old per-frame sweep of every visible row ran inside the draw phase for a
          // result only this handler ever read.
          val col = (pos.x / cellWidth).toInt()
          val screenRow = (pos.y / cellHeight).toInt()
          val bufferRow = screenRow - scrollOffset

          val snapshot = hoverSnapshot.value
          // Out of range would hand the memo a fresh createEmpty() line every event, so it
          // would never hit and would fill with junk keys. Nothing is there to hover anyway.
          val inRange = snapshot != null &&
            bufferRow >= -snapshot.historyLinesCount && bufferRow < snapshot.height
          val hyperlinksForRow = if (!inRange) null else snapshot!!.let { snap ->
            val cwd = tab.workingDirectory.value
            val detectPaths = settings.detectFilePaths
            val revision = hyperlinkRegistry.revision
            val previous = lastHover.value
            // Every component the memo checks, checked here too: a fresh snapshot arrives with
            // any output, but on an IDLE terminal a settings toggle or a runtime addPattern
            // produces none, so a short-circuit keyed on the snapshot alone would serve the
            // stale answer indefinitely.
            if (previous != null &&
              previous.snapshot === snap &&
              previous.bufferRow == bufferRow &&
              previous.cwd == cwd &&
              previous.detectFilePaths == detectPaths &&
              previous.registryRevision == revision
            ) {
              // The pointer crosses many pixels per row, so the overwhelming majority of Move
              // events land on the row the last one did. Short-circuit before runLinesAt: its
              // backwards walk is bounded by history depth, not by the viewport, so one mouse
              // move over a long wrapped run (a `cat` of a file with no newlines) would walk
              // thousands of rows and then compare thousands of references, per event, even on
              // a memo hit.
              previous.links
            } else {
              hyperlinkCache.linksAt(
                bufferRow = bufferRow,
                // A wrapped row's answer depends on its whole logical run, so the key is every
                // line in it - an edit to a sibling row has to miss.
                runLines = HyperlinkDetector.runLinesAt(snap, bufferRow),
                cwd = cwd,
                detectFilePaths = detectPaths,
                registryRevision = revision,
              ) {
                HyperlinkDetector.detectForBufferRow(
                  snapshot = snap,
                  bufferRow = bufferRow,
                  terminalWidth = snap.width,
                  workingDirectory = cwd,
                  detectFilePaths = detectPaths,
                  registry = hyperlinkRegistry,
                )
              }.also {
                lastHover.value = HoverRow(snap, bufferRow, cwd, detectPaths, revision, it)
              }
            }
          }
          hoveredHyperlink = hyperlinksForRow?.firstOrNull { link ->
            link.containsPosition(col, bufferRow)
          }

          // Notify hover consumers when hyperlink hover state changes
          if (hoveredHyperlink != previousHoveredHyperlink) {
            // Exit callback for previous hyperlink - notify all consumers
            if (previousHoveredHyperlink != null) {
              tab.hoverConsumers.forEach { it.onMouseExited() }
            }
            // Enter callback for new hyperlink with bounds - notify all consumers
            if (hoveredHyperlink != null) {
              val link = hoveredHyperlink!!
              // Spans are keyed by buffer row; the bounds are on-screen pixels.
              val span = link.rowSpans[bufferRow] ?: Pair(link.startCol, link.endCol)
              val bounds = Rect(
                left = span.first * cellWidth,
                top = screenRow * cellHeight,
                right = span.second * cellWidth,
                bottom = (screenRow + 1) * cellHeight
              )
              tab.hoverConsumers.forEach { it.onMouseEntered(bounds, link.url) }
            }
            previousHoveredHyperlink = hoveredHyperlink
          }

          if (startPos != null) {
            // Calculate distance from start position
            val dx = pos.x - startPos.x
            val dy = pos.y - startPos.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)

            // Only start selecting if moved beyond threshold (5 pixels)
            // This prevents accidental selection on single clicks
            if (distance > DRAG_THRESHOLD) {
              if (!isDragging) {
                // First time crossing threshold - start selection from original position
                isDragging = true

                // Clear search when user manually selects text
                if (searchVisible) {
                  searchVisible = false
                  searchQuery = ""
                  searchMatches = emptyList()
                }
                // Ensure focus is on terminal canvas after click
                focusRequester.requestFocus()

                // Detect Alt+Drag for block selection mode
                selectionMode = if (event.isAltPressed()) SelectionMode.BLOCK else SelectionMode.NORMAL

                val visualCol = (startPos.x / cellWidth).toInt()
                val screenRow = (startPos.y / cellHeight).toInt()
                val bufferRow = screenRow - scrollOffset  // Convert screen to buffer-relative row

                // Convert visual column to buffer column for grapheme-aware selection
                // Cache snapshot at drag start for performance - reused during entire drag
                cachedDragSnapshot = textBuffer.createSnapshot()
                val snapshot = cachedDragSnapshot!!
                val lineIndex = bufferRow + snapshot.historyLinesCount
                val bufferCol = if (lineIndex >= 0 && lineIndex < snapshot.height + snapshot.historyLinesCount) {
                    val line = snapshot.getLine(lineIndex)
                    if (line != null) {
                        TerminalCanvasRenderer.visualColToBufferCol(line, visualCol, snapshot.width)
                    } else visualCol
                } else visualCol
                // Initialize tracker with start position (end will be set below)
                selectionTracker.setSelection(bufferCol, bufferRow, bufferCol, bufferRow, selectionMode)
              }

              // Update selection end point as mouse moves
              // Handle out-of-bounds coordinates for auto-scroll
              // Convert to buffer-relative coordinates for consistent selection model
              val visualEndCol = (pos.x / cellWidth).toInt().coerceIn(0, textBuffer.width - 1)
              val screenRow = when {
                pos.y < 0 -> 0  // Above canvas: first visible row
                pos.y > canvasSize.height -> ((canvasSize.height / cellHeight).toInt()).coerceAtMost(textBuffer.height - 1)
                else -> (pos.y / cellHeight).toInt()
              }
              val bufferEndRow = screenRow - scrollOffset  // Convert screen to buffer-relative row

              // Convert visual column to buffer column for grapheme-aware selection
              // Use cached snapshot for performance (created at drag start)
              val endSnapshot = cachedDragSnapshot ?: textBuffer.createSnapshot()
              val endLineIndex = bufferEndRow + endSnapshot.historyLinesCount
              val bufferEndCol = if (endLineIndex >= 0 && endLineIndex < endSnapshot.height + endSnapshot.historyLinesCount) {
                  val line = endSnapshot.getLine(endLineIndex)
                  if (line != null) {
                      TerminalCanvasRenderer.visualColToBufferCol(line, visualEndCol, endSnapshot.width)
                  } else visualEndCol
              } else visualEndCol
              // Update tracker's end point for content-anchored selection
              selectionTracker.updateEnd(bufferEndCol, bufferEndRow)

              // Track position for auto-scroll updates
              lastDragPosition = pos

              // Start auto-scroll if dragging outside bounds
              if (pos.y < 0 || pos.y > canvasSize.height) {
                if (autoScrollJob?.isActive != true) {
                  startAutoScroll(pos, cellWidth, cellHeight)
                }
              } else {
                // Back in bounds - cancel auto-scroll
                autoScrollJob?.cancel()
              }

              // Phase 2: Immediate redraw during drag
              display.requestImmediateRedraw()
            }
          }
        }
        .onPointerEvent(PointerEventType.Release) { event ->
          val change = event.changes.first()
          // Skip if event was already consumed by an overlay
          if (change.isConsumed) return@onPointerEvent

          // Check if mouse event should be forwarded to terminal application.
          // Mirror the exact Press decision via lastPressForwardedToTui rather
          // than re-reading the modifier here — toggling Cmd/Ctrl between press
          // and release would otherwise leave the TUI with an unpaired event.
          val shiftPressed = event.isShiftPressed()
          if (settings.enableMouseReporting && isRemoteMouseAction(shiftPressed) && lastPressForwardedToTui) {
            // If button is null, skip remote forwarding and fall through to local handling
            // Button can be null for touch events, stylus input, or exotic input devices
            event.button?.let { button ->
              val (col, row) = pixelToCharCoords(change.position)
              val mouseEvent = createComposeMouseEvent(event, button)
              terminal.mouseReleased(col, row, mouseEvent)
              lastPressForwardedToTui = false
              change.consume()
              return@onPointerEvent
            } ?: run {
              if (settings.debugModeEnabled) {
                println("Mouse release with null button at (${change.position.x}, ${change.position.y}) - handling locally")
              }
            }
          }

          // If never started dragging (no movement beyond threshold),
          // ensure selection is cleared - this was just a click, not a drag
          // BUT: Don't clear on right-click to allow context menu → Copy
          // ALSO: Don't clear multi-click selections (double-click word, triple-click line)
          if (!isDragging && clickCount == 1 && event.button != androidx.compose.ui.input.pointer.PointerButton.Secondary) {
            selectionTracker.clearSelection()
          }

          // Copy-on-select: Automatically copy selected text to clipboard
          if (settings.copyOnSelect) {
            val snapshot = textBuffer.createIncrementalSnapshot()
            val resolved = selectionTracker.resolveToCoordinates(snapshot)
            if (resolved != null) {
              val selectedText = SelectionEngine.extractSelectedTextTrimmed(
                textBuffer, resolved.toStartPair(), resolved.toEndPair(), resolved.mode
              )
              if (selectedText.isNotEmpty()) {
                if (settings.emulateX11CopyPaste) {
                  // X11 mode: Copy to selection clipboard (middle-click buffer)
                  // Limit clipboard size to 10MB to prevent memory issues
                  if (selectedText.length <= 10_000_000) {
                    selectionClipboard = selectedText
                  }
                } else {
                  // Normal mode: Copy to system clipboard
                  clipboardManager.setText(AnnotatedString(selectedText))
                }
              }
            }
          }

          // Reset drag state and cancel auto-scroll
          isDragging = false
          dragStartPos = null
          cachedDragSnapshot = null  // Clear cached snapshot
          autoScrollJob?.cancel()
          autoScrollJob = null
          lastDragPosition = null

          // Phase 2: Immediate redraw on release
          display.requestImmediateRedraw()
        }
        .onPointerEvent(PointerEventType.Scroll) { event ->
          val change = event.changes.first()
          // Skip if event was already consumed by an overlay
          if (change.isConsumed) return@onPointerEvent
          val delta = change.scrollDelta.y
          val shiftPressed = event.isShiftPressed()

          // Forward wheel events to app in alternate buffer (vim, less, etc.) unless Shift held
          if (settings.enableMouseReporting &&
            isRemoteMouseAction(shiftPressed) &&
            textBuffer.isUsingAlternateBuffer) {

            // Only forward if delta is significant (reduces sensitivity)
            // Terminal protocols send discrete events, not continuous deltas
            val absDelta = kotlin.math.abs(delta)
            if (absDelta >= settings.mouseScrollThreshold) {
              val (col, row) = pixelToCharCoords(change.position)
              val wheelEvent = createComposeMouseWheelEvent(event, delta)
              terminal.mouseWheelMoved(col, row, wheelEvent)
            }
            change.consume()
            return@onPointerEvent
          }

          // Local scroll (main buffer or Shift+Wheel override)
          // Accumulate fractional deltas for smooth scrolling
          // Windows trackpads send small fractional values, so multiplier helps
          accumulatedScrollDelta += delta * settings.scrollMultiplier
          val scrollLines = accumulatedScrollDelta.toInt()
          if (scrollLines != 0) {
            setScrollOffset(scrollOffset - scrollLines)
            accumulatedScrollDelta -= scrollLines.toFloat()
            userScrollTrigger++  // Mark as user-initiated scroll for scrollbar visibility
          }
          // Always consume scroll events to prevent propagation to parent containers
          change.consume()
        }
        .onPreviewKeyEvent { keyEvent ->
          // Track Ctrl/Cmd key state for hover feedback while the pointer is stationary
          when (keyEvent.key) {
            Key.CtrlLeft, Key.CtrlRight, Key.MetaLeft, Key.MetaRight -> {
              val wasPressed = isModifierPressed
              isModifierPressed = keyEvent.type == KeyEventType.KeyDown

              // Request immediate redraw if modifier state changed and hovering over hyperlink
              // This ensures the underline appears/disappears immediately when Cmd/Ctrl is pressed/released
              if (wasPressed != isModifierPressed && hoveredHyperlink != null) {
                display.requestImmediateRedraw()
              }
            }
          }

          // Handle actions in preview (before search bar intercepts)
          // This allows shortcuts like Ctrl+F to work even when search bar is focused
          if (keyEvent.type == KeyEventType.KeyDown) {
            // Only handle search action in preview to intercept before search bar
            val action = actionRegistry.getAction("search")
            if (action != null && action.matchesKeyEvent(keyEvent, isMacOS)) {
              return@onPreviewKeyEvent action.execute(keyEvent)
            }
          }
          false  // Let other events pass through
        }
        .onKeyEvent { keyEvent ->
          // Don't consume keys when search bar is visible - let it handle them
          if (searchVisible) {
            return@onKeyEvent false
          }

          if (keyEvent.type == KeyEventType.KeyDown) {
            // Try to execute action from registry
            val action = actionRegistry.findAction(keyEvent)
            if (action != null && action.enabled()) {
              val consumed = action.execute(keyEvent)
              if (consumed) {
                return@onKeyEvent true
              }
            }

            // Clear selection on any printable key (except Ctrl/Cmd+key combinations)
            // This matches standard terminal behavior - typing clears selection
            if (!keyEvent.isCtrlPressed && !keyEvent.isMetaPressed && !keyEvent.isAltPressed) {
              if (selectionTracker.hasSelection()) {
                // Don't clear on navigation keys or function keys
                val isNavigationKey = keyEvent.key in listOf(
                  Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
                  Key.MoveHome, Key.MoveEnd, Key.PageUp, Key.PageDown,
                  Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6,
                  Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12
                )
                if (!isNavigationKey) {
                  // Clear selection before processing the key
                  selectionTracker.clearSelection()
                  display.requestImmediateRedraw()
                }
              }
            }

            // IME (Input Method Editor) Support - IMPLEMENTED
            // Press Ctrl+Space to toggle IME mode for CJK (Chinese, Japanese, Korean) input.
            // When enabled, an invisible TextField appears at the cursor position to capture
            // IME composition events (e.g., Pinyin for Chinese, Hiragana for Japanese).
            // The composed text is forwarded to the terminal once committed.
            //
            // Implementation: See IMEHandler component (line ~1176) and IMEState (line ~148)
            // Keyboard shortcut: Ctrl+Space to toggle (line ~547)
            // See: ai.rever.bossterm.compose.ime package

            // Filter out modifier-only keys - they don't produce output
            if (keyEvent.key in listOf(
                Key.ShiftLeft, Key.ShiftRight,
                Key.CtrlLeft, Key.CtrlRight,
                Key.AltLeft, Key.AltRight,
                Key.MetaLeft, Key.MetaRight
              )) {
              return@onKeyEvent false
            }

            scope.launch {
              val text = run {
                // Try to map key to VK code and use terminal's key encoder
                // This handles function keys, navigation keys, and respects terminal mode (DECCKM, DECKPAM)
                val vkCode = KeyMappingUtils.mapComposeKeyToVK(keyEvent.key)
                if (vkCode != null) {
                  val modifiers = KeyMappingUtils.mapComposeModifiers(keyEvent)
                  val bytes = terminal.getCodeForKey(vkCode, modifiers)
                  if (bytes != null) {
                    return@run String(bytes, Charsets.UTF_8)
                  }
                }

                // Fallback: Handle printable characters
                val code = keyEvent.utf16CodePoint
                // Filter out invalid characters (0xFFFF) and Unicode special ranges
                if (code > 0 && code != 0xFFFF && code < 0xFFF0) {
                  code.toChar().toString()
                } else ""
              }

              if (text.isNotEmpty()) {
                // AI Command Interception: Check if typing an AI assistant command
                // For single characters, let the interceptor track input and potentially
                // consume Enter if it detects an uninstalled AI assistant command
                val interceptor = tab.aiCommandInterceptor
                if (interceptor != null && text.length == 1) {
                  if (interceptor.onCharacterTyped(text[0])) {
                    // Character consumed by interceptor (e.g., Enter on AI command)
                    // Don't send to PTY - interceptor triggered install prompt
                    return@launch
                  }
                }

                // Auto-scroll to cursor when user types (standard terminal behavior)
                // If scrolled into history, snap back to current screen so user sees their input
                if (settings.scrollToBottomOnTyping) {
                  scrollOffset = 0
                }

                // Feed keyboard event to type-ahead manager BEFORE sending to PTY
                // This creates predictions that reduce perceived latency on SSH
                tab.typeAheadManager?.let { manager ->
                  val typeAheadEvents = TerminalTypeAheadManager.TypeAheadEvent.fromString(text)
                  for (event in typeAheadEvents) {
                    manager.onKeyEvent(event)
                  }
                }

                tab.writeUserInput(text)
                // Phase 2: Immediate redraw for user input (zero lag)
                display.requestImmediateRedraw()
              }
            }
            true
          } else false
        }
        .focusRequester(focusRequester)
        .focusable()
        .onFocusChanged { focusState ->
          isFocused = focusState.isFocused
          if (!isFocused && isModifierPressed) {
            isModifierPressed = false
            display.requestImmediateRedraw()
          }
        }
    ) {
      // Show loading/error screen before connection is established. Remote mirror tabs have
      // no local PTY connection — they render directly from the streamed buffer.
      if (connectionState !is ConnectionState.Connected && !tab.isRemote) {
        PreConnectScreen(
          state = connectionState,
          onRetry = {
            // Reset to initializing and trigger re-composition
            // The LaunchedEffect will run again automatically
            connectionState = ConnectionState.Initializing
          }
        )
      } else {
        // Only show terminal UI when connected

        // Create snapshot for lock-free rendering with copy-on-write optimization
        // Uses version tracking to reuse unchanged lines (99%+ allocation reduction)
        // Snapshot cached by Compose - recreated when display triggers redraw OR buffer dimensions change
        // Buffer, images, and cursor state are retained as one accepted render frame.
        val currentTrigger = display.redrawTrigger.value
        // iTerm2's refreshAfterSync equivalent: fold the appends banked since the last frame into
        // the offset, so a scrolled-up viewport keeps addressing the same content.
        //
        // Computed HERE, during composition and beside the frame capture, so THIS frame draws the
        // new snapshot at the corrected offset. Writing it from an effect instead does not work:
        // `scrollOffset` is read at composable scope (`rememberUpdatedState` below), so a write
        // during apply invalidates the whole composable and schedules the correction for the NEXT
        // frame - a full extra recomposition of the largest composable in the app, per frame of
        // streamed output, and still a frame late. The SideEffect only commits what was already
        // rendered, and re-runs a fold that no-ops.
        // Drained once per redraw trigger, then CONSUMED. Holding the folded value across
        // recompositions instead would clobber the user: `scrollOffset` changes without the
        // trigger advancing (the wheel writes it and never calls requestImmediateRedraw, and
        // `redrawTrigger` only moves in ComposeTerminalDisplay.actualRedraw), so a cached value
        // would both freeze the view mid-scroll and then get written back over the new offset.
        //
        // A plain holder rather than Compose state on purpose: consuming it must not invalidate
        // the composition. Once consumed, every later recomposition renders straight from
        // `scrollOffset`, so user scrolling behaves exactly as it did before this change.
        val imageDataCache = terminal.getImageDataCache()
        val stableFrameHolder = remember(textBuffer, display) {
          StableRenderFrameHolder<StableTerminalRenderFrame>()
        }
        val capturedFrame = remember(currentTrigger, textBuffer.width, textBuffer.height) {
          display.captureStableRenderFrame {
            // Outside the hold: ImageDataCache has its own monitor and nothing needs the image
            // set to agree with the cursor. Keeps the rule below - one lock at a time on the UI
            // thread - true without needing an argument about the cache's own ordering.
            val images = imageDataCache.snapshotImages()
            // ONE hold of the terminal buffer lock, so the snapshot, the appends banked against
            // it and the cursor that belongs to it all describe the same instant.
            // createIncrementalSnapshot() releases the lock before returning, so reading the
            // cursor after it paired text from T0 with a caret from T1 - and the emulator moves
            // the caret many times per rendered frame.
            //
            // LOCK ORDER: the UI thread takes myLock here and, under it, only ever takes
            // monitors the emulator also takes in that order, so it is never inverted. The
            // emulator runs myLock -> syncUpdateLock (setCursor fires requestRedraw inside the
            // buffer lock) and myLock -> the debouncer monitor; predictedCursorX's alt-screen
            // reset reaches the latter through terminateCall, and the debouncer runs its
            // callback outside its own monitor, so neither nests the other way. No Compose
            // state is touched under the lock, which is the hazard documented on
            // captureStableRenderFrame and on HistoryAppendBank.
            // captureStableRenderFrame itself takes syncUpdateLock before this lambda and again
            // after it returns, never during. myLock is reentrant, so the nested acquisitions
            // below are free, and this replaces TWO acquisitions per composition with one: the
            // type-ahead column used to take it again, live, outside the capture entirely.
            val probeCaptureStart = FrameLatencyProbe.startTiming()
            textBuffer.lock()
            try {
              // Type-ahead FIRST: its reset path clears predictions off the lines, and doing
              // that after the snapshot would mutate lines the snapshot is already sharing.
              val typeAheadX = tab.typeAheadManager?.predictedCursorX
              StableTerminalRenderFrame(
                buffer = textBuffer.createIncrementalSnapshot(),
                historyDelta = historyAppendBank.peek(),
                imagesById = images,
                cursor = display.cursorSnapshot,
                typeAheadCursorX = typeAheadX,
              )
            } finally {
              textBuffer.unlock()
              FrameLatencyProbe.recordSnapshot(probeCaptureStart)
            }
          }
        }
        val renderFrame = stableFrameHolder.frameFor(capturedFrame)
        // Folded only for a capture that was ACCEPTED. `captureStableRenderFrame` returns null
        // when the composition overlaps a DEC 2026 synchronized update, and `frameFor` then paints
        // the previously retained snapshot - which does not contain the appended lines. Advancing
        // the offset for it would jump the retained frame N rows and jump back when the real one
        // lands: the shift-and-snap this exists to avoid, relocated into the ?2026 window.
        //
        // Skipped entirely on the alternate screen too: the fire-time gate keeps ALT appends out of
        // the bank, and this keeps a banked MAIN-screen append from being clamped against the alt
        // history (typically 0), which would collapse the offset and lose the position for good.
        // The bank keeps its count either way, so skipping costs nothing but a frame.
        val pendingFold = remember(capturedFrame) {
          val delta = capturedFrame?.historyDelta
          if (delta == null || textBuffer.isUsingAlternateBuffer || (!delta.cleared && delta.appended <= 0)) {
            null
          } else {
            PendingFold(delta, foldHistoryAppends(scrollOffset, delta, textBuffer.historyLinesCount))
          }
        }
        // The frame that first shows the appended lines renders at the corrected offset, so there
        // is no shift-and-snap; the SideEffect only commits what was already drawn. Once consumed,
        // later recompositions render straight from `scrollOffset`, so a user scroll - which moves
        // the offset without advancing the redraw trigger - is never clobbered.
        val effectiveScrollOffset = pendingFold?.takeIf { !it.consumed }?.offset ?: scrollOffset
        SideEffect {
          pendingFold?.let { fold ->
            if (fold.consumed) return@let
            fold.consumed = true
            historyAppendBank.consume(fold.delta)
            if (scrollOffset != fold.offset) scrollOffset = fold.offset
          }
        }
        SideEffect {
          // Only frames from a composition that reached apply become future fallbacks.
          capturedFrame?.let(stableFrameHolder::commit)
        }
        SideEffect {
          // Hand the pointer handler the snapshot that was actually drawn. A plain box rather
          // than Compose state: the hover path is the only reader, and making it state would put
          // a write in the apply phase that recomposes the whole composable.
          hoverSnapshot.value = renderFrame?.buffer
        }
        // A first mount during ?2026 has no trusted fallback frame yet. Leave only
        // terminal-dependent layers empty until the synchronized update publishes
        // its redraw; sibling overlays such as search remain composed.
        if (renderFrame != null) {
          val bufferSnapshot = renderFrame.buffer
          // Cursor and content must come from the same committed ?2026 frame. Kitty
          // image updates temporarily move the real cursor to the placement anchor.
          val cursorX = renderFrame.cursor.x
          val cursorY = renderFrame.cursor.y
          val cursorVisible = renderFrame.cursor.visible
          val cursorShape = renderFrame.cursor.shape
          // Type-ahead overrides the column while local echo is predicting - taken from the
          // frame, so it describes the same instant as the row beside it.
          val effectiveCursorX = renderFrame.typeAheadCursorX?.minus(1) ?: cursorX

          // Read at COMPOSABLE scope, not inside the SideEffect that publishes the caret frame.
          // A SideEffect runs in the apply phase, outside observeReads, so a read there
          // subscribes nothing: `activeTheme` is collectAsState and `isFocused` is tab state, so
          // reading them only in the effect would leave the caret on the old theme colour and
          // the old focus alpha until some unrelated recomposition happened to fire - on an idle
          // terminal, indefinitely. Reading them here is what re-runs the effect. (Window focus
          // is separate and already gates the blink loops via `blinkActive`; this is in-window
          // focus, so clicking into the search field has to dim the caret.)
          val caretIsFocused = isFocused
          val appCursorColor = terminal.cursorColor
          val baseCursorColor = if (appCursorColor != null) {
            Color(appCursorColor.red, appCursorColor.green, appCursorColor.blue)
          } else activeTheme.cursorColor
          val caretGlyphColor = cursorGlyphColor(
            theme = activeTheme,
            effectiveFill = baseCursorColor,
            fillIsAppSet = appCursorColor != null,
          )

          Canvas(modifier = Modifier.terminalContentPadding(terminalScrollbarWidth, terminalRightGap).fillMaxSize().clipToBounds()) {
            // Guard against invalid canvas sizes during resize - prevents drawText constraint failures
            if (size.width < cellWidth || size.height < cellHeight) return@Canvas

            // Capture canvas size for auto-scroll bounds detection in pointer event handlers
            canvasSize = size

            // Calculate visible bounds - limit rendering to what fits in canvas
            // Use ceil for rows to include partially visible bottom row (Canvas clips automatically)
            val visibleCols = (size.width / cellWidth).toInt().coerceAtMost(bufferSnapshot.width)
            val visibleRows = kotlin.math.ceil(size.height / cellHeight).toInt().coerceAtMost(bufferSnapshot.height)

            // Resolve content-anchored selection to current coordinates
            // This allows selection to follow content as terminal scrolls
            // selectionTracker is the single source of truth for selection
            val resolvedSelection = selectionTracker.resolveToCoordinates(bufferSnapshot)
            val effectiveSelectionStart = resolvedSelection?.toStartPair()
            val effectiveSelectionEnd = resolvedSelection?.toEndPair()
            val effectiveSelectionMode = resolvedSelection?.mode ?: selectionMode

            // Resolve command blocks to on-screen rows (empty unless the feature is
            // enabled). Reading the collected `commandBlocks` state here subscribes
            // the draw to block changes so the gutter repaints as commands run.
            val resolvedCommandBlocks: List<RenderableBlock> = if (settings.commandBlocksEnabled) {
              commandBlocks.mapNotNull { block ->
                val startBuf = selectionTracker.resolveAnchorRow(block.startAnchor, bufferSnapshot)
                  ?: return@mapNotNull null
                val endBuf = block.endAnchor?.let { selectionTracker.resolveAnchorRow(it, bufferSnapshot) }
                val startScreen = startBuf + effectiveScrollOffset
                val endScreen = endBuf?.let { it + effectiveScrollOffset } ?: visibleRows
                if (endScreen < 0 || startScreen > visibleRows) return@mapNotNull null
                val color = when (block.state) {
                  BlockState.SUCCESS -> settings.commandBlockSuccessColorValue
                  BlockState.ERROR -> settings.commandBlockErrorColorValue
                  BlockState.RUNNING -> settings.commandBlockRunningColorValue
                }
                RenderableBlock(
                  startRow = startScreen.coerceAtLeast(0),
                  endRow = endScreen.coerceIn(0, visibleRows),
                  color = color
                )
              }
            } else {
              emptyList()
            }

            // Reset the per-frame blink probe; renderText() sets an entry true if it
            // draws a SLOW_BLINK / RAPID_BLINK cell in the visible region this frame.
            blinkProbe[0] = false
            blinkProbe[1] = false

            // Build rendering context with all state
            val renderingContext = RenderingContext(
              bufferSnapshot = bufferSnapshot,
              blinkProbe = blinkProbe,
              cellWidth = cellWidth,
              cellHeight = cellHeight,
              baseCellHeight = baseCellHeight,
              cellBaseline = cellMetrics.third,
              scrollOffset = effectiveScrollOffset,
              visibleCols = visibleCols,
              visibleRows = visibleRows,
              textMeasurer = textMeasurer,
              measurementFontFamily = sharedFont,
              fontSize = effectiveFontSize,
              settings = settings,
              ambiguousCharsAreDoubleWidth = display.ambiguousCharsAreDoubleWidth(),
              selectionStart = effectiveSelectionStart,
              selectionEnd = effectiveSelectionEnd,
              selectionMode = effectiveSelectionMode,
              searchVisible = searchVisible,
              searchQuery = searchQuery,
              searchMatches = searchMatches,
              currentMatchIndex = currentMatchIndex,
              cursorX = effectiveCursorX,
              cursorY = cursorY,
              cursorVisible = cursorVisible,
              // The text pass no longer draws the cursor (it lives in CursorOverlay below), so
              // pass a constant here. Reading the caret's blink state in this draw lambda would
              // re-subscribe the whole text canvas to it and defeat the optimization.
              cursorBlinkVisible = true,
              cursorShape = cursorShape,
              cursorColor = baseCursorColor,
              isFocused = isFocused,
              hoveredHyperlink = hoveredHyperlink,
              isModifierPressed = isModifierPressed,
              slowBlinkVisible = paintState.slowBlinkVisible,
              rapidBlinkVisible = paintState.rapidBlinkVisible,
              imageDataById = renderFrame.imagesById,
              terminalWidthCells = bufferSnapshot.width,
              terminalHeightCells = bufferSnapshot.height,
              commandBlocks = resolvedCommandBlocks
            )

            // Render terminal using extracted renderer
            with(TerminalCanvasRenderer) {
              renderTerminal(renderingContext)
            }

            // Reflect the renderer's blink-presence findings into composition state. Only
            // an actual change notifies (mutableStateOf uses structural equality), so this
            // re-arms/parks the blink loops on transitions and is a no-op otherwise — no
            // per-frame recomposition. Reads here are in the draw phase, not composition.
            if (hasSlowBlinkText != blinkProbe[0]) hasSlowBlinkText = blinkProbe[0]
            if (hasRapidBlinkText != blinkProbe[1]) hasRapidBlinkText = blinkProbe[1]
          }

          // Cursor overlay - its own Canvas stacked on the text canvas above, hoisted into a
          // skippable composable so a recomposition of THIS composable (one per wheel event,
          // one per frame of streamed output) no longer rebuilds its draw lambda and re-runs
          // the glyph and image resolution with it. See TerminalPaintState.
          //
          // Published from a SideEffect - the apply phase, after composition and before
          // layout/draw - so the overlay paints this frame's values in this frame.
          val bufferCursorRow = (cursorY - 1).coerceAtLeast(0)
          val cursorLine = bufferSnapshot.getLine(bufferCursorRow)
          val cursorImageCell = cursorLine.getImageCellAt(effectiveCursorX)
          val cursorDecodedImage = cursorImageCell?.let { renderFrame.imagesById[it.imageId] }
              ?.let { ImageRenderer.getOrDecodeImage(it) }
          SideEffect {
            paintState.cursorFrame = CursorFrame(
              visible = cursorVisible,
              shape = cursorShape,
              x = effectiveCursorX,
              y = cursorY,
              scrollOffset = effectiveScrollOffset,
              cellWidth = cellWidth,
              cellHeight = cellHeight,
              bufferWidth = bufferSnapshot.width,
              isFocused = caretIsFocused,
              color = baseCursorColor,
              focusedAlpha = settings.cursorFocusedAlpha,
              unfocusedAlpha = settings.cursorUnfocusedAlpha,
              // Resolved HERE, not in the overlay: deciding whether a cell may be
              // repainted needs the cell's style, which the overlay cannot see.
              // Returns null for every case the text pass itself declines to
              // draw, so the block simply stays solid rather than painting
              // something the rest of the screen is not showing.
              // Only the block shapes repaint, so skip the analysis entirely for
              // the others: this overlay exists to be the cheap layer that the
              // blink repaints twice a second.
              glyph = if (cursorShape.isBlock()) resolveCursorGlyph(
                  line = cursorLine,
                  visualColumn = effectiveCursorX,
                  terminalWidth = bufferSnapshot.width,
                  // display.ambiguousCharsAreDoubleWidth(), NOT the setting: the
                  // text canvas feeds the classifier from the display, and the
                  // whole premise here is mirroring what the text pass decided.
                  // Both read false today, so a divergence would be silent - and
                  // safe in the wrong way, since it only ever makes this decline.
                  ambiguousCharsAreDoubleWidth = display.ambiguousCharsAreDoubleWidth(),
              ) else null,
              glyphColor = caretGlyphColor,
              glyphFontFamily = sharedFont,
              glyphFontSize = effectiveFontSize,
              glyphMeasurer = textMeasurer,
              imageCell = cursorImageCell,
              imageBitmap = cursorDecodedImage,
            )
          }
          CursorOverlay(paintState, terminalScrollbarWidth, terminalRightGap)

          // IME (Input Method Editor) handler for CJK input
          // Provides invisible TextField for IME composition (Pinyin, Hiragana, etc.)
          IMEHandler(
            enabled = imeState.isEnabled,
            cursorX = cursorX,
            cursorY = (cursorY - 1).coerceAtLeast(0), // Adjust for 1-indexed cursor
            charWidth = cellWidth,
            charHeight = cellHeight,
            onTextCommit = { text ->
              // Forward composed text to terminal
              scope.launch {
                tab.writeUserInput(text)
              }
              // Disable IME after successful input and restore focus to terminal
              imeState.disable()
              scope.launch {
                delay(50)
                focusRequester.requestFocus()
              }
            }
          )
        }

        // Search bar UI
        SearchBar(
          visible = searchVisible,
          searchQuery = searchQuery,
          currentMatch = currentMatchIndex + 1,
          totalMatches = searchMatches.size,
          caseSensitive = searchCaseSensitive,
          onSearchQueryChange = { searchQuery = it },
          onFindNext = {
            if (searchMatches.isNotEmpty()) {
              currentMatchIndex = (currentMatchIndex + 1) % searchMatches.size
              val (col, row) = searchMatches[currentMatchIndex]
              scrollToMatch(row)
              highlightMatch(col, row, searchQuery.length)
            }
          },
          onFindPrevious = {
            if (searchMatches.isNotEmpty()) {
              currentMatchIndex = if (currentMatchIndex <= 0) searchMatches.size - 1 else currentMatchIndex - 1
              val (col, row) = searchMatches[currentMatchIndex]
              scrollToMatch(row)
              highlightMatch(col, row, searchQuery.length)
            }
          },
          onCaseSensitiveToggle = { searchCaseSensitive = !searchCaseSensitive },
          onClose = {
            searchVisible = false
            searchQuery = ""
            searchMatches = emptyList()

            // Clear search highlight
            selectionTracker.clearSelection()

            // Restore focus to terminal when search closes
            scope.launch {
              kotlinx.coroutines.delay(50)  // Let SearchBar unmount first
              focusRequester.requestFocus()
            }
          },
          modifier = Modifier.align(Alignment.TopEnd)
        )

        // Command palette overlay (Phase 2)
        if (commandPaletteVisible) {
          val paletteCommands = remember(commandBlocks, actionRegistry, workflows) {
            ai.rever.bossterm.compose.palette.PaletteSources.collect(
              actions = actionRegistry,
              recentCommands = commandBlocks.mapNotNull { it.commandText },
              // Prefill, so verbatim: the command lands at the prompt for the user to edit and
              // submit themselves. One of four such sites in this file (command palette, history
              // search, AI suggestion, and the non-auto-run workflow below) — all single-line
              // today, so no LF reaches the PTY. If a multi-line source ever feeds one, the answer
              // is bracketed paste like pasteText, not submitLine: converting the newlines would
              // run the lines instead of offering them. See submitLine for why CR and not LF.
              insertCommand = { cmd -> tab.writeUserInput(cmd) },
              workflows = workflows,
              onRunWorkflow = { wf -> pendingWorkflow = wf }
            )
          }
          ai.rever.bossterm.compose.palette.CommandPalette(
            visible = true,
            commands = paletteCommands,
            onDismiss = {
              commandPaletteVisible = false
              scope.launch {
                kotlinx.coroutines.delay(50)
                focusRequester.requestFocus()
              }
            }
          )
        }

        // Workflow parameter dialog (Phase 3)
        pendingWorkflow?.let { wf ->
          ai.rever.bossterm.compose.workflows.WorkflowRunDialog(
            workflow = wf,
            autoRun = settings.workflowsAutoRun,
            onDismiss = {
              pendingWorkflow = null
              scope.launch {
                kotlinx.coroutines.delay(50)
                focusRequester.requestFocus()
              }
            },
            onSubmit = { rendered ->
              // Auto-run submits; otherwise the rendered text is left at the prompt for the user to
              // edit, so it is passed through untouched. Note the prefill only really holds on
              // Windows: under ICRNL a multi-line workflow's LFs submit each line on arrival
              // anyway. Unchanged from before this rule existed — just not universal.
              tab.writeUserInput(
                if (settings.workflowsAutoRun) submitLine(rendered) else rendered
              )
            }
          )
        }

        // History search overlay (Phase 4)
        if (historySearchVisible) {
          // Load shell-history files off the UI thread; show empty until ready.
          val historyEntries by androidx.compose.runtime.produceState(
            initialValue = emptyList<String>(), commandBlocks
          ) {
            val recent = commandBlocks.mapNotNull { it.commandText }
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
              ai.rever.bossterm.compose.history.HistoryStore.load(recent)
            }
          }
          val restoreFocus = {
            historySearchVisible = false
            scope.launch {
              kotlinx.coroutines.delay(50)
              focusRequester.requestFocus()
            }
            Unit
          }
          ai.rever.bossterm.compose.history.HistorySearchOverlay(
            visible = true,
            history = historyEntries,
            // Prefill, verbatim — see insertCommand above for why these four sites stay raw.
            onSelect = { cmd -> tab.writeUserInput(cmd); restoreFocus() },
            onDismiss = { restoreFocus() },
            aiEnabled = settings.aiCommandBarEnabled && settings.aiCommandBarPrintFlag.isNotBlank(),
            onAskAi = { query ->
              restoreFocus()
              scope.launch {
                val suggestion = ai.rever.bossterm.compose.ai.AiCommandSuggester.suggest(
                  agentCommand = settings.aiCommandBarAgentCommand,
                  printFlag = settings.aiCommandBarPrintFlag,
                  naturalLanguage = query
                )
                // Prefill, verbatim — see insertCommand above. AiCommandSuggester returns one
                // trimmed line, so there is nothing to convert even if we wanted to.
                if (!suggestion.isNullOrBlank()) tab.writeUserInput(suggestion)
              }
            }
          )
        }

        // Restore focus to terminal when debug window closes
        LaunchedEffect(debugPanelVisible) {
          if (!debugPanelVisible && isActiveTab) {
            // Delay for Compose window to fully close before focus restoration
            kotlinx.coroutines.delay(50)
            focusRequester.requestFocus()
          }
        }

        // Restore focus to terminal when context menu closes.
        // Critical for embedded scenarios where focus returns to parent container
        // instead of terminal after popup dismissal. Fixes #126.
        // Keys off menuVisible, which tracks every menu; the old menuState it watched was only
        // ever populated by a fallback branch that never ran, so this effect never fired.
        // Asks "did MY menu just close, and was focus mine to begin with?" rather than "is
        // nothing I know about focused?".
        //
        // An allowlist of overlays cannot be completed: items in this menu open things that take
        // focus legitimately ("Find...", "Show Debug Panel"), and embedder customItems land in
        // the same menu and can focus anything in the host window, with no flag here to consult.
        // So arm only when a menu actually opens, and restore only if the terminal held focus at
        // that moment - which an item that deliberately moved focus elsewhere will have changed.
        val contextMenuOnScreen by contextMenuController.menuVisible
        var menuWasShown by remember { mutableStateOf(false) }
        var terminalHadFocus by remember { mutableStateOf(false) }
        LaunchedEffect(contextMenuOnScreen) {
          if (contextMenuOnScreen) {
            menuWasShown = true
            terminalHadFocus = isFocused
            return@LaunchedEffect
          }
          if (!menuWasShown) return@LaunchedEffect
          menuWasShown = false
          if (!isActiveTab || !terminalHadFocus) return@LaunchedEffect
          // Delay for the popup to fully close before focus restoration
          kotlinx.coroutines.delay(50)
          // Re-check: an item may have opened an overlay that legitimately took the caret.
          if (!searchVisible && !commandPaletteVisible && !historySearchVisible && !debugPanelVisible) {
            focusRequester.requestFocus()
          }
        }
      }

      // Vertical scrollbar on the right side - Always visible custom scrollbar
      if (settings.showScrollbar) {
        // Compute match positions for scrollbar markers
        val matchPositions = remember(searchMatches, textBuffer.historyLinesCount, textBuffer.height) {
          if (searchVisible && settings.showSearchMarkersInScrollbar) {
            computeMatchPositions(
              matches = searchMatches,
              historyLinesCount = textBuffer.historyLinesCount,
              screenHeight = textBuffer.height
            )
          } else {
            emptyList()
          }
        }

        // Compute command-block markers for the scrollbar track. Resolved against
        // a fresh snapshot so positions reflect current history depth.
        val (blockMarkerPositions, blockMarkerColors) = remember(
          commandBlocks,
          textBuffer.historyLinesCount,
          textBuffer.height,
          settings.commandBlocksEnabled,
          settings.commandBlockShowScrollbarMarkers
        ) {
          if (!settings.commandBlocksEnabled ||
              !settings.commandBlockShowScrollbarMarkers ||
              commandBlocks.isEmpty()) {
            emptyList<Float>() to emptyList<Color>()
          } else {
            val snap = textBuffer.createIncrementalSnapshot()
            val total = (snap.historyLinesCount + textBuffer.height).coerceAtLeast(1)
            val positions = ArrayList<Float>(commandBlocks.size)
            val colors = ArrayList<Color>(commandBlocks.size)
            for (block in commandBlocks) {
              val row = selectionTracker.resolveAnchorRow(block.startAnchor, snap) ?: continue
              positions.add(((row + snap.historyLinesCount).toFloat() / total).coerceIn(0f, 1f))
              colors.add(
                when (block.state) {
                  BlockState.SUCCESS -> settings.commandBlockSuccessColorValue
                  BlockState.ERROR -> settings.commandBlockErrorColorValue
                  BlockState.RUNNING -> settings.commandBlockRunningColorValue
                }
              )
            }
            positions.toList() to colors.toList()
          }
        }

        AlwaysVisibleScrollbar(
          alwaysVisible = settings.scrollbarAlwaysVisible,
          trackColor = if (settings.showScrollbarGutter) settings.scrollbarColorValue else Color.Transparent,
          adapter = scrollbarAdapter,
          redrawTrigger = display.redrawTrigger,
          modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight(),
          thickness = settings.scrollbarWidth.dp,
          thumbColor = settings.scrollbarThumbColorValue,
          minThumbHeight = 32.dp,
          matchPositions = matchPositions,
          currentMatchIndex = currentMatchIndex,
          matchMarkerColor = settings.searchMarkerColorValue,
          currentMatchMarkerColor = settings.currentSearchMarkerColorValue,
          onMatchClicked = { matchIndex ->
            if (matchIndex in searchMatches.indices) {
              currentMatchIndex = matchIndex
              val (col, row) = searchMatches[matchIndex]
              scrollToMatch(row)
              highlightMatch(col, row, searchQuery.length)
            }
          },
          userScrollTrigger = rememberUpdatedState(userScrollTrigger),
          blockMarkerPositions = blockMarkerPositions,
          blockMarkerColors = blockMarkerColors
        )

        // Visual bell overlay - flashes when BEL character received and visualBell enabled
        if (visualBellActive) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(settings.defaultForegroundColor.copy(alpha = 0.15f))
          )
        }

        // Progress bar (OSC 1337;SetProgress / OSC 9;4)
        val progressState by display.progressState
        val progressValue by display.progressValue
        if (settings.progressBarEnabled && progressState != TerminalDisplay.ProgressState.HIDDEN) {
          val progressColor = when (progressState) {
            TerminalDisplay.ProgressState.NORMAL -> Color(0xFF4A90E2)  // Blue
            TerminalDisplay.ProgressState.ERROR -> Color(0xFFE24A4A)   // Red
            TerminalDisplay.ProgressState.WARNING -> Color(0xFFE2B44A) // Yellow/Orange
            TerminalDisplay.ProgressState.INDETERMINATE -> Color(0xFF4A90E2) // Blue
            TerminalDisplay.ProgressState.HIDDEN -> Color.Transparent
          }

          val progressAlignment = if (settings.progressBarPosition == "top") Alignment.TopStart else Alignment.BottomStart
          Box(
            modifier = Modifier
              .align(progressAlignment)
              .fillMaxWidth()
              .height(settings.progressBarHeight.dp)
              .background(progressColor.copy(alpha = 0.15f))
          ) {
            if (progressState == TerminalDisplay.ProgressState.INDETERMINATE) {
              // Indeterminate: animated gradient bar with seamless loop.
              // The infinite transition is created INSIDE this branch on purpose: it
              // drives the Compose frame clock continuously (~60fps), so it must only run
              // while an indeterminate bar is actually on screen. A determinate bar ignores
              // animatedOffset entirely — keeping the transition in the outer scope pinned
              // the compositor at 60fps for the bar's whole (possibly minutes-long) life.
              val infiniteTransition = rememberInfiniteTransition(label = "progress")
              val animatedOffset by infiniteTransition.animateFloat(
                initialValue = -0.3f,
                targetValue = 1.3f,
                animationSpec = infiniteRepeatable(
                  animation = tween(2500, easing = LinearEasing),
                  repeatMode = RepeatMode.Restart
                ),
                label = "progressOffset"
              )
              // Gradient width is 30% of bar, animates from -30% to 130% for smooth entry/exit
              Canvas(modifier = Modifier.fillMaxSize()) {
                val gradientWidth = size.width * 0.35f
                val centerX = animatedOffset * (size.width + gradientWidth) - gradientWidth / 2

                drawRect(
                  brush = Brush.horizontalGradient(
                    colors = listOf(
                      Color.Transparent,
                      progressColor.copy(alpha = 0.4f),
                      progressColor,
                      progressColor,
                      progressColor.copy(alpha = 0.4f),
                      Color.Transparent
                    ),
                    startX = centerX - gradientWidth / 2,
                    endX = centerX + gradientWidth / 2
                  ),
                  size = size
                )
              }
            } else if (progressValue >= 0) {
              // Determinate: progress bar
              Box(
                modifier = Modifier
                  .fillMaxWidth(progressValue / 100f)
                  .fillMaxHeight()
                  .background(progressColor)
              )
            }
          }
        }
      }
    } // end Box

    // Debug window (separate window)
    DebugWindow(
      visible = debugPanelVisible,
      collector = debugCollector,
      textBuffer = textBuffer,
      onClose = { debugPanelVisible = false }
    )

    DisposableEffect(Unit) {
      onDispose {
        // Notify hover consumers when terminal is disposed
        if (previousHoveredHyperlink != null) {
          tab.hoverConsumers.forEach { it.onMouseExited() }
        }
        scope.launch {
          processHandle?.kill()
        }
      }
    }
  } // end else (Connected state)
}

/**
 * The colour to repaint the covered glyph in, given the fill actually being drawn.
 *
 * `theme.cursorText` is authored against `theme.cursor`, but OSC 12 lets an app
 * replace the fill without saying anything about the glyph. Using the theme value
 * regardless would make this feature WORSE than the blank block it replaces: a
 * dark app-set cursor would get a dark glyph smeared across it. So when the fill
 * is app-set, pick whichever of the theme's own floor/text colours sits further
 * from it in luminance - the same trick `UiTheme.fromTheme` uses to choose
 * `onSignal`.
 */
internal fun cursorGlyphColor(
    theme: ai.rever.bossterm.compose.settings.theme.Theme,
    effectiveFill: Color,
    fillIsAppSet: Boolean,
): Color {
    if (!fillIsAppSet) return theme.cursorTextColor
    val fill = effectiveFill.luminance()
    val floor = theme.backgroundColorValue
    val text = theme.foregroundColor
    return if (abs(fill - floor.luminance()) >= abs(fill - text.luminance())) floor else text
}

/** Block shapes are the only ones that hide the glyph beneath the cursor. */
private fun CursorShape?.isBlock(): Boolean =
    this == null || this == CursorShape.STEADY_BLOCK || this == CursorShape.BLINK_BLOCK

/**
 * What a block cursor may repaint, or null to leave the block solid.
 *
 * The cursor overlay is a separate canvas that never sees the buffer, so this
 * decides on its behalf. Every rejection mirrors something the main text pass in
 * `TerminalCanvasRenderer` already does; painting where it declines puts a
 * character on screen that exists nowhere else, which is worse than the blank
 * block this exists to fix because it looks correct.
 *
 *  - **DWC** (`CharUtils.DWC`, U+E000) is the private-use marker for the trailing
 *    cell of a double-width character. Stringifying it paints tofu.
 *  - **Surrogate halves** cannot carry an astral code point; a lone surrogate
 *    shapes to U+FFFD.
 *  - **Anything needing a fallback font family** is declined via the SAME
 *    classifier the text pass uses ([analyzeCharacter]). `renderCharacter` routes
 *    emoji, technical symbols and cursive/math to Apple Color Emoji,
 *    `NotoSansSymbols2` (which also carries Braille, see issue #407) or
 *    `FontFamily.Default`; this overlay only carries the
 *    terminal font, so repainting those here would draw a different glyph than
 *    the one on screen a frame earlier. That also subsumes double-width, whose
 *    glyph would be sliced by the one-cell clip.
 *  - **HIDDEN** (SGR 8, conceal) is used by password prompts, and the cursor sits
 *    exactly on the character just typed. Revealing it only under the cursor is a
 *    disclosure, not a cosmetic bug.
 *  - **Blink-off** cells are invisible everywhere else at that moment. Note the
 *    two SGR blink options run on their OWN timers
 *    ([TerminalSettings.slowTextBlinkMs] / [TerminalSettings.rapidTextBlinkMs],
 *    master-switched by `enableTextBlinking`) and NOT on the caret's
 *    `caretBlinkMs`. Passing the caret flag here would repaint a blink-off cell
 *    whenever the caret is solid, and flash a steady cell on the caret's clock.
 */
internal fun resolveCursorGlyph(
    line: TerminalLine,
    visualColumn: Int,
    terminalWidth: Int,
    ambiguousCharsAreDoubleWidth: Boolean,
): CursorGlyph? {
    if (visualColumn < 0 || visualColumn >= terminalWidth) return null

    // The caret column is VISUAL; charAt and analyzeCharacter are BUFFER-indexed.
    // They coincide only while the line holds no multi-unit grapheme
    // (TerminalLine.requiresVisualColumnMapping), so an emoji, an astral char or a
    // Nerd Font glyph earlier in the line shifts everything after it. Every other
    // site that indexes a line from a screen position converts first; this one has
    // to as well, or the block repaints a neighbouring character - or a phantom
    // duplicate in the empty cell the caret usually rests in.
    //
    // bufferLimit, not terminalWidth: the text pass bounds the classifier by the
    // line's own length, and a line carrying multi-unit graphemes is longer in
    // buffer cells than the terminal is wide. Passing the narrower bound would
    // truncate the DWC and variation-selector lookahead the text pass performs.
    val bufferLimit = maxOf(terminalWidth, line.length())
    val column = TerminalCanvasRenderer.visualColToBufferCol(line, visualColumn, bufferLimit)

    val char = line.charAt(column)
    if (char == CharUtils.DWC || char == CharUtils.EMPTY_CHAR || char.isWhitespace()) return null
    if (Character.isHighSurrogate(char) || Character.isLowSurrogate(char)) return null

    val analysis = analyzeCharacter(char, line, column, bufferLimit, ambiguousCharsAreDoubleWidth)
    if (
        analysis.isDoubleWidth ||
        analysis.isEmojiOrWideSymbol ||
        analysis.isEmojiWithVariationSelector ||
        analysis.isTechnicalSymbol ||
        analysis.isCursiveOrMath ||
        analysis.isBraille
    ) {
        return null
    }

    val style = line.getStyleAt(column)
    if (style?.hasOption(BossTextStyle.Option.HIDDEN) == true) return null

    return CursorGlyph(
        text = char.toString(),
        isBold = style?.hasOption(BossTextStyle.Option.BOLD) == true,
        isItalic = style?.hasOption(BossTextStyle.Option.ITALIC) == true,
        isUnderline = style?.hasOption(BossTextStyle.Option.UNDERLINED) == true,
        // Recorded, not applied: this runs in the apply phase, where a clock read subscribes
        // nothing. The overlay gates on it in its draw lambda instead, so a text-blink toggle
        // repaints the caret's glyph in step with the text pass.
        //
        // A cell carrying BOTH SGR 5 and SGR 6 follows the slow clock here, where the old
        // gate-at-resolve-time hid the glyph if either clock was off. The combination is
        // ill-defined in the spec and the text pass itself picks one, so following one clock
        // matches what the cell underneath is doing; the deliberate part is that it is a
        // choice, not an oversight.
        blink = when {
            style?.hasOption(BossTextStyle.Option.SLOW_BLINK) == true -> GlyphBlink.SLOW
            style?.hasOption(BossTextStyle.Option.RAPID_BLINK) == true -> GlyphBlink.RAPID
            else -> GlyphBlink.NONE
        },
    )
}

/**
 * Escape a file path for safe shell usage.
 * Handles spaces, quotes, and other special characters.
 * Uses single quotes with escaped internal single quotes (iTerm2 style).
 */
private fun escapePathForShell(path: String): String {
  // Characters that need quoting in shell
  val needsQuoting = path.contains(' ') ||
    path.contains('\'') ||
    path.contains('"') ||
    path.contains('\\') ||
    path.contains('$') ||
    path.contains('`') ||
    path.contains('!') ||
    path.contains('*') ||
    path.contains('?') ||
    path.contains('[') ||
    path.contains(']') ||
    path.contains('(') ||
    path.contains(')') ||
    path.contains('{') ||
    path.contains('}') ||
    path.contains('&') ||
    path.contains(';') ||
    path.contains('<') ||
    path.contains('>') ||
    path.contains('|')

  return if (needsQuoting) {
    // Wrap in single quotes and escape any internal single quotes
    // 'foo'bar' becomes 'foo'\''bar'
    "'" + path.replace("'", "'\\''") + "'"
  } else {
    path
  }
}
