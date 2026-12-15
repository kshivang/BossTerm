package ai.rever.bossterm.compose

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import ai.rever.bossterm.compose.ai.AIAssistantDefinition
import ai.rever.bossterm.compose.ai.AIAssistantDetector
import ai.rever.bossterm.compose.ai.ToolCommandProvider
import ai.rever.bossterm.compose.ai.AIAssistants
import ai.rever.bossterm.compose.ai.AIInstallDialogParams
import ai.rever.bossterm.compose.search.RabinKarpSearch
import ai.rever.bossterm.compose.settings.SettingsManager
import ai.rever.bossterm.compose.settings.TerminalSettings
import ai.rever.bossterm.compose.util.normalizeSubmitNewlines
import ai.rever.bossterm.compose.splits.NavigationDirection
import ai.rever.bossterm.compose.splits.SplitOrientation
import ai.rever.bossterm.compose.splits.SplitViewState
import ai.rever.bossterm.compose.tabs.TabController
import ai.rever.bossterm.compose.tabs.TerminalSessionListener
import ai.rever.bossterm.compose.tabs.TerminalTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * External state holder for TabbedTerminal that survives recomposition.
 *
 * This class enables TabbedTerminal to persist its state (all terminal tabs and sessions)
 * when used within another tab system or navigation framework. Without this, switching
 * away from a TabbedTerminal and back would lose all terminal sessions.
 *
 * ## Thread Safety
 *
 * This class is designed for use with Compose, which performs recomposition on the main
 * thread. All state access and mutations should occur on the main/UI thread. The class
 * is not thread-safe for concurrent access from multiple threads.
 *
 * ## Lifecycle Notes
 *
 * - **Before initialization**: All property accessors return safe defaults (empty list,
 *   0, null). Tab management methods are silently ignored.
 * - **After disposal**: Same behavior as before initialization. The state can be reused
 *   by composing TabbedTerminal again, which will re-initialize it.
 * - **Initialization**: Happens automatically when TabbedTerminal is first composed
 *   with this state. Only initializes once; subsequent compositions are no-ops.
 *
 * ## Usage Patterns
 *
 * ### Pattern 1: Auto-managed lifecycle (default)
 * ```kotlin
 * val state = rememberTabbedTerminalState()
 * TabbedTerminal(state = state, onExit = { ... })
 * // State is automatically disposed when the composable leaves composition
 * ```
 *
 * ### Pattern 2: Manual lifecycle (for persistence across navigation)
 * ```kotlin
 * // Create at a higher level that survives navigation
 * val state = rememberTabbedTerminalState(autoDispose = false)
 *
 * // Use in child composable that may unmount
 * when (selectedTab) {
 *     "terminal" -> TabbedTerminal(state = state, onExit = { ... })
 *     "editor" -> EditorPane()
 * }
 *
 * // Manually dispose when truly done
 * DisposableEffect(Unit) { onDispose { state.dispose() } }
 * ```
 *
 * ### Pattern 3: Programmatic control
 * ```kotlin
 * val state = rememberTabbedTerminalState(autoDispose = false)
 *
 * // Control tabs programmatically
 * Button(onClick = { state.createTab() }) { Text("New Tab") }
 * Button(onClick = { state.closeActiveTab() }) { Text("Close") }
 *
 * // Listen for session events
 * state.addSessionListener(object : TerminalSessionListener {
 *     override fun onSessionCreated(session: TerminalSession) { ... }
 *     override fun onSessionClosed(session: TerminalSession) { ... }
 * })
 * ```
 */
class TabbedTerminalState(
    val parentScope: CoroutineScope? = null
) {
    internal val sidebarToggleRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Toggle the visible sidebar, or its overlay drawer in a narrow window. */
    fun toggleSidebar() { sidebarToggleRequests.tryEmit(Unit) }

    internal var tabController: TabController? by mutableStateOf(null)
    private var initialized = false

    /**
     * Stable identity of this state for the life of the process — i.e. of the window that
     * owns it. Used by ALL-scope session shares to group tabs by window on the wire
     * ([ai.rever.bossterm.compose.share.TabNode.windowId]); display names ("Window 1")
     * may renumber as windows close, this key never does.
     */
    val windowTag: String = java.util.UUID.randomUUID().toString()

    /**
     * Split view states per tab (tab.id -> SplitViewState).
     * Stored here to persist across recomposition when TabbedTerminal unmounts.
     */
    internal val splitStates: SnapshotStateMap<String, SplitViewState> = mutableStateMapOf()

    /**
     * Connections to remote BossTerm shared sessions whose tabs are mirrored into this
     * window's tab list (the native client of the share protocol). Created lazily on first
     * "Add remote"; torn down in [dispose].
     */
    val remoteSessions: ai.rever.bossterm.compose.remote.RemoteSessionManager by lazy {
        ai.rever.bossterm.compose.remote.RemoteSessionManager(this)
    }

    // Flow infrastructure for reactive state bridges (T7)
    private var flowScope: CoroutineScope? = null
    private val _tabsFlow = MutableStateFlow<List<TerminalTabInfo>>(emptyList())
    private val _activeTabIndexFlow = MutableStateFlow(0)

    private fun TerminalTab.toTabInfo(): TerminalTabInfo {
        return TerminalTabInfo(
            id = this.id,
            title = this.title.value,
            isConnected = this.connectionState.value is ConnectionState.Connected,
            workingDirectory = this.workingDirectory.value,
            paneCount = splitStates[this.id]?.getAllPanes()?.size ?: 1
        )
    }

    /**
     * List of all terminal tabs (observable, triggers recomposition).
     */
    val tabs: List<TerminalTab>
        get() = tabController?.tabs?.toList() ?: emptyList()

    /**
     * Number of open tabs.
     */
    val tabCount: Int
        get() = tabController?.tabs?.size ?: 0

    /**
     * Index of the currently active tab (0-based).
     */
    val activeTabIndex: Int
        get() = tabController?.activeTabIndex ?: 0

    /**
     * The currently active tab, or null if no tabs exist.
     */
    val activeTab: TerminalTab?
        get() = tabController?.activeTab

    /**
     * The stable ID of the currently active tab, or null if no tabs exist.
     * This ID is stable across tab reordering and can be used for reliable tab targeting.
     */
    val activeTabId: String?
        get() = tabController?.activeTabId

    /**
     * Whether the state has been initialized (has a TabController).
     */
    val isInitialized: Boolean
        get() = initialized && tabController != null

    /**
     * Whether the state has been disposed.
     */
    val isDisposed: Boolean
        get() = tabController == null && initialized

    /**
     * Initialize the TabController. Called automatically by TabbedTerminal.
     * Only initializes once; subsequent calls are no-ops.
     */
    internal fun initialize(
        settings: TerminalSettings,
        onLastTabClosed: () -> Unit,
        isWindowFocused: () -> Boolean,
        onTabClose: ((tabId: String) -> Unit)? = null,
        platformServices: PlatformServices = getPlatformServices(),
        parentScope: CoroutineScope? = null
    ) {
        val owner = resolveTerminalParentScope(this.parentScope, parentScope)
        if (initialized) return
        initialized = true

        tabController = TabController(
            settings = settings,
            onLastTabClosed = onLastTabClosed,
            isWindowFocused = isWindowFocused,
            onTabClose = onTabClose,
            platformServices = platformServices,
            parentScope = owner
        )
        remoteSessions.reopen()

        // Wire up snapshotFlow bridges for reactive state (T7)
        flowScope = CoroutineScope(SupervisorJob(owner?.coroutineContext?.get(kotlinx.coroutines.Job)) + Dispatchers.Main).also { scope ->
            scope.launch {
                snapshotFlow { tabController?.tabs?.map { it.toTabInfo() } ?: emptyList() }
                    .collect { _tabsFlow.value = it }
            }
            scope.launch {
                snapshotFlow { tabController?.activeTabIndex ?: 0 }
                    .collect { _activeTabIndexFlow.value = it }
            }
        }
    }

    /**
     * Dispose all terminal sessions and cleanup resources.
     * After disposal, this state can be reused by calling TabbedTerminal again.
     */
    fun dispose() {
        ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.unregisterHosted(this)
        // Cancel reactive flow bridges
        flowScope?.cancel()
        flowScope = null
        _tabsFlow.value = emptyList()
        _activeTabIndexFlow.value = 0
        // Tear down any remote-session connections (closes sockets + mirror tabs).
        runCatching { remoteSessions.stopForDispose() }
        // Dispose all split states
        splitStates.values.forEach { it.dispose() }
        splitStates.clear()
        // Dispose tab controller
        tabController?.disposeAll()
        tabController = null
        initialized = false
    }

    // ========== Tab Management API ==========

    /**
     * Create a new terminal tab.
     *
     * Note: This method requires the state to be initialized (automatically happens
     * when TabbedTerminal is composed). Calls before initialization are silently ignored.
     *
     * @param workingDir Working directory to start the shell in (null = home directory)
     * @param initialCommand Optional command to run after terminal is ready
     * @param tabId Optional stable ID for this tab. If not provided, a UUID will be generated.
     *              Use this to assign a predictable ID that can be used for later operations
     *              (e.g., sendInput, closeTab) even after tabs are reordered.
     * @return The stable ID of the created tab, or null if the state is not initialized
     * @throws IllegalArgumentException if tabId is provided but already exists
     */
    fun createTab(
        workingDir: String? = null,
        initialCommand: String? = null,
        tabId: String? = null,
        activate: Boolean = true
    ): String? {
        return tabController?.createTab(
            workingDir = workingDir,
            initialCommand = initialCommand,
            tabId = tabId,
            activate = activate
        )?.id
    }

    /**
     * Find a tab by its stable ID.
     *
     * @param tabId The stable tab ID to search for
     * @return The tab with the given ID, or null if not found
     */
    fun getTabById(tabId: String): TerminalTab? {
        return tabController?.getTabById(tabId)
    }

    /**
     * Close the tab at the specified index.
     *
     * @param index Index of the tab to close (0-based)
     */
    fun closeTab(index: Int) {
        tabController?.closeTab(index)
    }

    /**
     * Close a tab by its stable ID.
     *
     * @param tabId The stable tab ID to close
     * @return true if the tab was found and closed, false otherwise
     */
    fun closeTab(tabId: String): Boolean {
        return tabController?.closeTabById(tabId) ?: false
    }

    /** Close every tab except [tabId] (mirrors the chip menu's "Close Other Tabs"). */
    fun closeOtherTabs(tabId: String) {
        val i = tabs.indexOfFirst { it.id == tabId }
        if (i >= 0) tabController?.closeOtherTabs(i)
    }

    /** Close all tabs ordered after [tabId] (mirrors "Close Tabs Below"). */
    fun closeTabsBelow(tabId: String) {
        val i = tabs.indexOfFirst { it.id == tabId }
        if (i >= 0) tabController?.closeTabsBelow(i)
    }

    /**
     * Duplicate [tabId] into a new tab starting in the same cwd (mirrors "Duplicate Tab").
     * Created in the background ([activate] = false) so a viewer duplicating doesn't switch
     * the host user's active tab.
     */
    fun duplicateTab(tabId: String) {
        val wd = tabs.firstOrNull { it.id == tabId }?.workingDirectory?.value
        createTab(workingDir = wd, activate = false)
    }

    /** The session a chip refers to: a split pane by id, else the tab itself (summary/unsplit). */
    private fun chipSession(tabId: String, paneId: String): TerminalSession? =
        splitStates[tabId]?.getAllPanes()?.firstOrNull { it.id == paneId }?.session
            ?: tabs.firstOrNull { it.id == tabId }

    /** Rename a tab/pane chip; a blank [title] clears the custom title (reverts to cwd). */
    fun renameChip(tabId: String, paneId: String, title: String) {
        val s = chipSession(tabId, paneId) ?: return
        val t = title.trim()
        if (t.isBlank()) {
            s.customTitle.value = null
        } else {
            s.customTitle.value = t
            s.title.value = t
        }
    }

    /** Set ("#RRGGBB") or clear (null) a tab/pane chip's accent color. */
    fun setChipColor(tabId: String, paneId: String, cssHex: String?) {
        val s = chipSession(tabId, paneId) ?: return
        s.tabColor.value = cssHex?.removePrefix("#")?.uppercase()?.let { "0xFF$it" }
    }

    /**
     * Close the currently active tab.
     */
    fun closeActiveTab() {
        tabController?.let { controller ->
            controller.closeTab(controller.activeTabIndex)
        }
    }

    /**
     * Switch to the tab at the specified index.
     *
     * @param index Index of the tab to switch to (0-based)
     */
    fun switchToTab(index: Int) {
        tabController?.switchToTab(index)
    }

    /**
     * Switch to a tab by its stable ID.
     *
     * @param tabId The stable tab ID to switch to
     * @return true if the tab was found and switched to, false otherwise
     */
    fun switchToTab(tabId: String): Boolean {
        return tabController?.switchToTabById(tabId) ?: false
    }

    /**
     * Switch to the next tab (wraps around to first if at end).
     */
    fun nextTab() {
        tabController?.nextTab()
    }

    /**
     * Switch to the previous tab (wraps around to last if at beginning).
     */
    fun previousTab() {
        tabController?.previousTab()
    }

    /**
     * Get the working directory of the currently active tab.
     *
     * Returns the directory tracked via OSC 7 shell integration, or null if
     * no working directory has been reported yet.
     *
     * @return The active tab's working directory, or null
     */
    fun getActiveWorkingDirectory(): String? {
        return tabController?.getActiveWorkingDirectory()
    }

    // ========== Input API ==========
    //
    // All input methods are asynchronous - they queue input and return immediately.
    // Input is processed in FIFO order (write() and sendInput() share the same queue).
    // Methods with tabIndex parameter are no-ops if the index is invalid.

    /**
     * Send raw bytes to the active terminal tab's process.
     * Useful for sending control characters like Ctrl+C (0x03) or Ctrl+D (0x04).
     *
     * This method is asynchronous - it queues the bytes and returns immediately.
     * Bytes are sent in FIFO order with respect to [write] calls.
     *
     * Note: If no active tab exists, this call is a no-op.
     *
     * @param bytes Raw bytes to send to the shell
     */
    fun sendInput(bytes: ByteArray) {
        activeTab?.writeRawBytes(bytes)
    }

    /**
     * Send raw bytes to a specific tab's process by index.
     *
     * This method is asynchronous - it queues the bytes and returns immediately.
     *
     * Note: If tabIndex is out of bounds, this call is a no-op.
     *
     * @param bytes Raw bytes to send to the shell
     * @param tabIndex Index of the tab to send input to (0-based)
     */
    fun sendInput(bytes: ByteArray, tabIndex: Int) {
        tabs.getOrNull(tabIndex)?.writeRawBytes(bytes)
    }

    /**
     * Send raw bytes to a specific tab's process by stable ID.
     *
     * This method is asynchronous - it queues the bytes and returns immediately.
     * Unlike the index-based variant, this method is stable across tab reordering.
     *
     * @param bytes Raw bytes to send to the shell
     * @param tabId Stable ID of the tab to send input to
     * @return true if the tab was found, false otherwise
     */
    fun sendInput(bytes: ByteArray, tabId: String): Boolean {
        val tab = getTabById(tabId) ?: return false
        tab.writeRawBytes(bytes)
        return true
    }

    /**
     * Send text input to the active terminal tab.
     * Use "\n" (or "\r") for the enter key — newlines are normalized to the CR a terminal actually
     * sends, so the same call submits on Windows/ConPTY as well as Unix. See `submitLine`.
     *
     * This method is asynchronous - it queues the text and returns immediately.
     *
     * Note: If no active tab exists, this call is a no-op.
     *
     * @param text Text to send to the shell
     */
    fun write(text: String) {
        activeTab?.writeUserInput(normalizeSubmitNewlines(text))
    }

    /**
     * Send text input to a specific tab by index.
     *
     * This method is asynchronous - it queues the text and returns immediately.
     *
     * Note: If tabIndex is out of bounds, this call is a no-op.
     *
     * @param text Text to send to the shell
     * @param tabIndex Index of the tab to send input to (0-based)
     */
    fun write(text: String, tabIndex: Int) {
        tabs.getOrNull(tabIndex)?.writeUserInput(normalizeSubmitNewlines(text))
    }

    /**
     * Send text input to a specific tab by stable ID.
     *
     * This method is asynchronous - it queues the text and returns immediately.
     * Unlike the index-based variant, this method is stable across tab reordering.
     *
     * @param text Text to send to the shell
     * @param tabId Stable ID of the tab to send input to
     * @return true if the tab was found, false otherwise
     */
    fun write(text: String, tabId: String): Boolean {
        val tab = getTabById(tabId) ?: return false
        tab.writeUserInput(normalizeSubmitNewlines(text))
        return true
    }

    /**
     * Send Ctrl+C (SIGINT) to the active terminal tab's process.
     * This is equivalent to pressing Ctrl+C in the terminal to interrupt a running process.
     *
     * This method is asynchronous - it queues the signal and returns immediately.
     */
    fun sendCtrlC() {
        sendInput(byteArrayOf(0x03))
    }

    /**
     * Send Ctrl+C (SIGINT) to a specific tab's process by index.
     *
     * Note: If tabIndex is out of bounds, this call is a no-op.
     *
     * @param tabIndex Index of the tab to send input to (0-based)
     */
    fun sendCtrlC(tabIndex: Int) {
        sendInput(byteArrayOf(0x03), tabIndex)
    }

    /**
     * Send Ctrl+C (SIGINT) to a specific tab's process by stable ID.
     *
     * @param tabId Stable ID of the tab to send input to
     * @return true if the tab was found, false otherwise
     */
    fun sendCtrlC(tabId: String): Boolean {
        return sendInput(byteArrayOf(0x03), tabId)
    }

    /**
     * Send Ctrl+D (EOF) to the active terminal tab's process.
     * This is equivalent to pressing Ctrl+D in the terminal to signal end-of-input.
     *
     * This method is asynchronous - it queues the signal and returns immediately.
     */
    fun sendCtrlD() {
        sendInput(byteArrayOf(0x04))
    }

    /**
     * Send Ctrl+D (EOF) to a specific tab's process by index.
     *
     * Note: If tabIndex is out of bounds, this call is a no-op.
     *
     * @param tabIndex Index of the tab to send input to (0-based)
     */
    fun sendCtrlD(tabIndex: Int) {
        sendInput(byteArrayOf(0x04), tabIndex)
    }

    /**
     * Send Ctrl+D (EOF) to a specific tab's process by stable ID.
     *
     * @param tabId Stable ID of the tab to send input to
     * @return true if the tab was found, false otherwise
     */
    fun sendCtrlD(tabId: String): Boolean {
        return sendInput(byteArrayOf(0x04), tabId)
    }

    /**
     * Send Ctrl+Z (SIGTSTP) to the active terminal tab's process.
     * This is equivalent to pressing Ctrl+Z in the terminal to suspend the foreground process.
     *
     * This method is asynchronous - it queues the signal and returns immediately.
     */
    fun sendCtrlZ() {
        sendInput(byteArrayOf(0x1A))
    }

    /**
     * Send Ctrl+Z (SIGTSTP) to a specific tab's process by index.
     *
     * Note: If tabIndex is out of bounds, this call is a no-op.
     *
     * @param tabIndex Index of the tab to send input to (0-based)
     */
    fun sendCtrlZ(tabIndex: Int) {
        sendInput(byteArrayOf(0x1A), tabIndex)
    }

    /**
     * Send Ctrl+Z (SIGTSTP) to a specific tab's process by stable ID.
     *
     * @param tabId Stable ID of the tab to send input to
     * @return true if the tab was found, false otherwise
     */
    fun sendCtrlZ(tabId: String): Boolean {
        return sendInput(byteArrayOf(0x1A), tabId)
    }

    // ========== Session Listeners ==========

    /**
     * Add a session lifecycle listener.
     *
     * @param listener The listener to add
     */
    fun addSessionListener(listener: TerminalSessionListener) {
        tabController?.addSessionListener(listener)
    }

    /**
     * Remove a session lifecycle listener.
     *
     * @param listener The listener to remove
     */
    fun removeSessionListener(listener: TerminalSessionListener) {
        tabController?.removeSessionListener(listener)
    }

    // ========== Split Pane API ==========

    /**
     * Get or create a SplitViewState for a tab.
     * Mirrors the logic from TabbedTerminal composable to ensure split state
     * exists even if called before the composable renders the tab.
     */
    private fun getOrCreateSplitState(tabId: String): SplitViewState? {
        val tab = tabController?.getTabById(tabId) as? TerminalTab ?: return null
        val controller = tabController ?: return null
        return splitStates.getOrPut(tabId) {
            val state = SplitViewState(initialSession = tab)
            tab.onProcessExit = {
                if (state.isSinglePane) {
                    val tabIndex = controller.tabs.indexOfFirst { it.id == tab.id }
                    if (tabIndex != -1) {
                        controller.closeTab(tabIndex)
                    }
                } else {
                    state.getAllPanes()
                        .find { it.session === tab }
                        ?.let { pane -> state.closePane(pane.id) }
                }
            }
            state
        }
    }

    /**
     * Resolve the target tab ID (uses active tab if null).
     */
    private fun resolveTabId(tabId: String?): String? {
        return tabId ?: activeTabId
    }

    /**
     * Split the focused pane vertically (left/right) in the specified tab.
     *
     * Creates a new terminal session and splits the currently focused pane.
     * The new pane appears to the right of the focused pane.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @param ratio Optional size of the new pane as a fraction of the
     *   parent's width. When null, falls back to
     *   `settings.splitDefaultRatio`. Clamped to 0.05..0.95.
     * @param preserveFocus When true, the user's currently focused pane keeps
     *   focus instead of the new pane taking it. Used by MCP `run_command` so
     *   an agent-driven split doesn't yank focus from the pane the user is in.
     * @return The session ID of the new pane, or null if the split failed
     */
    fun splitVertical(
        tabId: String? = null,
        ratio: Float? = null,
        initialCommand: String? = null,
        preserveFocus: Boolean = false
    ): String? {
        return performSplit(
            SplitOrientation.VERTICAL, tabId, ratio, initialCommand, preserveFocus = preserveFocus
        )
    }

    /**
     * Split the focused pane horizontally (top/bottom) in the specified tab.
     *
     * Creates a new terminal session and splits the currently focused pane.
     * The new pane appears below the focused pane.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @param ratio Optional size of the new pane as a fraction of the
     *   parent's height. When null, falls back to
     *   `settings.splitDefaultRatio`. Clamped to 0.05..0.95.
     * @param preserveFocus When true, the user's currently focused pane keeps
     *   focus instead of the new pane taking it. Used by MCP `run_command` so
     *   an agent-driven split doesn't yank focus from the pane the user is in.
     * @return The session ID of the new pane, or null if the split failed
     */
    fun splitHorizontal(
        tabId: String? = null,
        ratio: Float? = null,
        initialCommand: String? = null,
        preserveFocus: Boolean = false
    ): String? {
        return performSplit(
            SplitOrientation.HORIZONTAL, tabId, ratio, initialCommand, preserveFocus = preserveFocus
        )
    }

    /**
     * Split a specific pane (by id) vertically — the new pane appears to the
     * right of [anchorPaneId]. Focuses [anchorPaneId], splits it, then restores
     * the caller's prior focus. Not atomic: these are three sequential Compose
     * state mutations, so a recomposition landing between them could briefly
     * show focus on the anchor/new pane before it's restored (imperceptible in
     * practice). If the anchor pane doesn't exist, falls back to splitting the
     * currently focused pane.
     *
     * Designed for the MCP tools (run_command / run_in_panel) so they can
     * stack scratch panes horizontally in the bottom row instead of
     * blindly splitting whatever pane happens to be focused.
     *
     * @return The session id of the new pane, or null if the split failed.
     */
    fun splitVerticalFromPane(
        tabId: String,
        anchorPaneId: String,
        ratio: Float? = null,
        initialCommand: String? = null
    ): String? = performSplit(
        SplitOrientation.VERTICAL, tabId, ratio, initialCommand, anchorPaneId
    )

    /**
     * Split a specific pane (by id) horizontally — the new pane appears below
     * [anchorPaneId]. Horizontal twin of [splitVerticalFromPane]: focuses the
     * anchor, splits it, then restores the caller's prior focus (so it doesn't
     * yank focus from the pane a local user is typing in). Falls back to the
     * focused pane if the anchor doesn't exist.
     *
     * @return The session id of the new pane, or null if the split failed.
     */
    fun splitHorizontalFromPane(
        tabId: String,
        anchorPaneId: String,
        ratio: Float? = null,
        initialCommand: String? = null
    ): String? = performSplit(
        SplitOrientation.HORIZONTAL, tabId, ratio, initialCommand, anchorPaneId
    )

    /**
     * Internal helper to perform a split in the given orientation.
     *
     * @param initialCommand Optional command to run in the new pane once its shell is ready
     *   (OSC 133;A or fallback delay). Held by the session bootstrap so the bytes are not
     *   eaten by shell startup output (banner, rc-file sourcing, prompt draw).
     * @param anchorPaneId Optional pane to split. When provided, that pane is
     *   focused before the split so [SplitViewState.splitFocusedPane] targets
     *   it. Ignored if the pane doesn't exist (falls back to current focus).
     * @param preserveFocus When true, the user's pre-split focus is restored
     *   after the split instead of letting the new pane take it. Always implied
     *   when [anchorPaneId] is set (the anchor path already restores).
     */
    private fun performSplit(
        orientation: SplitOrientation,
        tabId: String?,
        ratio: Float? = null,
        initialCommand: String? = null,
        anchorPaneId: String? = null,
        preserveFocus: Boolean = false
    ): String? {
        val resolvedTabId = resolveTabId(tabId) ?: return null
        val controller = tabController ?: return null
        val tab = controller.getTabById(resolvedTabId) as? TerminalTab ?: return null
        val splitState = getOrCreateSplitState(resolvedTabId) ?: return null
        val settings = SettingsManager.instance.settings.value

        // Remember the user's prior focus so we can restore it after the split
        // (when anchoring on an explicit pane, or when the caller asked to
        // preserve focus) — an MCP-driven split (run_command's scratch pane,
        // run_in_panel's stacking) shouldn't yank focus away from the pane the
        // user is actively typing in. SplitViewState.setFocusedPane silently
        // no-ops on unknown ids, so the anchor step degrades gracefully.
        val focusToRestore = if (anchorPaneId != null || preserveFocus) {
            val prior = splitState.focusedPaneId
            if (anchorPaneId != null) splitState.setFocusedPane(anchorPaneId)
            prior
        } else null

        val workingDir = if (settings.splitInheritWorkingDirectory) {
            splitState.getFocusedSession()?.workingDirectory?.value
        } else null

        val hosted = ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.hostedBridge(this)
        if (hosted != null) {
            val anchor = (splitState.getFocusedSession() as? TerminalTab)?.remotePaneId ?: return null
            val newPaneRatio = (ratio ?: settings.splitDefaultRatio).coerceIn(0.05f, 0.95f)
            val session = hosted.createHostedPane(anchor, if (orientation == SplitOrientation.HORIZONTAL) "h" else "v",
                workingDir, 1f - newPaneRatio, initialCommand)
            val paneId = splitState.splitFocusedPaneWithId(orientation, session, 1f - newPaneRatio, session.id)
            if (focusToRestore != null) splitState.setFocusedPane(focusToRestore)
            return paneId
        }

        val newSession = controller.createSessionForSplit(
            workingDir = workingDir,
            initialCommand = initialCommand
        )
        // Assign onProcessExit after creation so the lambda captures newSession directly,
        // avoiding the fragile var-ref pattern where the lambda closes over a mutable var.
        val newTab = newSession as? TerminalTab
            ?: error("createSessionForSplit returned ${newSession::class.simpleName}, expected TerminalTab")
        newTab.onProcessExit = {
            if (splitState.isSinglePane) {
                val tabIndex = controller.tabs.indexOfFirst { it.id == tab.id }
                if (tabIndex != -1) {
                    controller.closeTab(tabIndex)
                }
            } else {
                splitState.getAllPanes()
                    .find { it.session === newSession }
                    ?.let { pane -> splitState.closePane(pane.id) }
            }
        }
        // splitFocusedPane's `ratio` is "fraction of the ORIGINAL pane"
        // (per SplitNode.kt:32,43). Our public ratio param is "fraction of
        // the NEW pane" because that's how the UI / MCP describe it.
        // Invert here so callers don't have to. Default 0.5 is symmetric
        // either way, so the UI's keyboard-shortcut splits keep their
        // existing behavior.
        val newPaneRatio = (ratio ?: settings.splitDefaultRatio).coerceIn(0.05f, 0.95f)
        val newPaneId = splitState.splitFocusedPane(orientation, newSession, 1f - newPaneRatio)
        // Restore the user's pre-split focus (anchor-split path only). The new
        // pane is still returned for the caller to drive; it just isn't stolen
        // into the foreground while the user works elsewhere in the tab.
        if (focusToRestore != null) {
            splitState.setFocusedPane(focusToRestore)
        }
        return newPaneId
    }

    /**
     * Close the focused pane in the specified tab.
     *
     * If it's the last pane, the entire tab is closed instead.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return true if a pane was closed, false if the operation failed
     */
    fun closeFocusedPane(tabId: String? = null): Boolean {
        val resolvedTabId = resolveTabId(tabId) ?: return false
        val controller = tabController ?: return false
        val splitState = splitStates[resolvedTabId]
        // No split state or single pane — close the entire tab
        if (splitState == null || splitState.isSinglePane) {
            val tabIndex = controller.tabs.indexOfFirst { it.id == resolvedTabId }
            if (tabIndex != -1) {
                controller.closeTab(tabIndex)
                return true
            }
            return false
        }
        ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.hostedBridge(this)?.let { hosted ->
            val pane = splitState.getFocusedSession() as? TerminalTab ?: return false
            return pane.remotePaneId?.let(hosted::closePane) ?: false
        }
        return splitState.closeFocusedPane()
    }

    /**
     * Navigate pane focus in the given direction using spatial navigation.
     *
     * @param direction The direction to navigate (UP, DOWN, LEFT, RIGHT)
     * @param tabId Target tab ID. If null, uses the active tab.
     */
    fun navigatePaneFocus(direction: NavigationDirection, tabId: String? = null) {
        val resolvedTabId = resolveTabId(tabId) ?: return
        val splitState = splitStates[resolvedTabId] ?: return
        splitState.navigateFocus(direction)
    }

    /**
     * Navigate to the next pane (cycles through all panes).
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     */
    fun navigateToNextPane(tabId: String? = null) {
        val resolvedTabId = resolveTabId(tabId) ?: return
        val splitState = splitStates[resolvedTabId] ?: return
        splitState.navigateToNextPane()
    }

    /**
     * Navigate to the previous pane (cycles through all panes).
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     */
    fun navigateToPreviousPane(tabId: String? = null) {
        val resolvedTabId = resolveTabId(tabId) ?: return
        val splitState = splitStates[resolvedTabId] ?: return
        splitState.navigateToPreviousPane()
    }

    /**
     * Get the number of panes in the specified tab.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return The number of panes (1 if no splits, 0 if tab not found)
     */
    fun getPaneCount(tabId: String? = null): Int {
        val resolvedTabId = resolveTabId(tabId) ?: return 0
        val splitState = splitStates[resolvedTabId] ?: return 1
        return splitState.getAllPanes().size
    }

    /**
     * Check if the specified tab has split panes.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return true if the tab has more than one pane
     */
    fun hasSplitPanes(tabId: String? = null): Boolean {
        val resolvedTabId = resolveTabId(tabId) ?: return false
        val splitState = splitStates[resolvedTabId] ?: return false
        return !splitState.isSinglePane
    }

    /**
     * Get all session IDs in the specified tab's split tree.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return List of session IDs, or empty list if tab not found
     */
    fun getSplitSessionIds(tabId: String? = null): List<String> {
        val resolvedTabId = resolveTabId(tabId) ?: return emptyList()
        val splitState = splitStates[resolvedTabId] ?: return listOf(resolvedTabId)
        return splitState.getAllSessions().map { it.id }
    }

    /**
     * Get the focused session in the specified tab's split tree.
     *
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return The focused session, or null if tab not found
     */
    /**
     * Locate a [TerminalSession] within a tab by its session/pane id.
     *
     * @param tabId The tab to search in.
     * @param paneId Specific pane to find. When non-null, searches the
     *   tab's split tree for a pane whose `session.id` equals this value.
     *   When null, returns the tab's focused pane (if it's split) or the
     *   tab's primary session (if it's not).
     * @return The matching session, or null if `tabId` is unknown or
     *   `paneId` was provided but not found within that tab.
     *
     * Use this when an MCP / external caller has a pane id from
     * `run_in_panel` and wants to address that specific pane in a
     * follow-up tool call (send_input, read_scrollback, etc).
     */
    /**
     * Snapshot of every pane in [tabId], suitable for MCP exposure. A tab
     * without splits returns a single entry whose `id` and `sessionId` both
     * equal the tab's id and whose `isFocused` is `true`. For a split tab,
     * each entry carries the wrapping `SplitNode.Pane.id` (what
     * `splitHorizontal`/`splitVertical`/`run_in_panel` return), the
     * underlying `TerminalSession.id`, the session's current title/cwd, and
     * the focus state derived from `SplitViewState.focusedPaneId`.
     *
     * Returns an empty list if the tab id is unknown.
     */
    fun getPaneSnapshots(tabId: String): List<PaneSnapshot> {
        val tab = getTabById(tabId) ?: return emptyList()
        val splitState = splitStates[tabId]
        if (splitState == null) {
            return listOf(
                PaneSnapshot(
                    id = tab.id,
                    sessionId = tab.id,
                    title = tab.title.value,
                    cwd = tab.workingDirectory.value,
                    isFocused = true
                )
            )
        }
        val focusedId = splitState.focusedPaneId
        return splitState.getAllPanes().map { pane ->
            PaneSnapshot(
                id = pane.id,
                sessionId = pane.session.id,
                title = pane.session.title.value,
                cwd = pane.session.workingDirectory.value,
                isFocused = pane.id == focusedId
            )
        }
    }

    fun findSession(tabId: String, paneId: String? = null): TerminalSession? {
        val tab = getTabById(tabId) ?: return null
        val splitState = splitStates[tabId]
        if (paneId == null) {
            return splitState?.getFocusedSession() ?: tab
        }
        if (splitState != null) {
            // Match either the wrapping SplitNode.Pane.id (what
            // splitFocusedPane / run_in_panel return) or the underlying
            // TerminalSession.id (what individual tabs are identified by).
            // The two are distinct UUIDs even for the same logical pane.
            return splitState.getAllPanes()
                .firstOrNull { it.id == paneId || it.session.id == paneId }
                ?.session
        }
        // Single-pane tab: paneId only matches if it's the tab's own session id.
        return if (tab.id == paneId) tab else null
    }

    fun getFocusedSplitSession(tabId: String? = null): TerminalSession? {
        val resolvedTabId = resolveTabId(tabId) ?: return null
        val splitState = splitStates[resolvedTabId] ?: return null
        return splitState.getFocusedSession()
    }

    /**
     * Send text input to the focused pane of the specified tab.
     *
     * Newlines are normalized to CR, same as the [write] overloads — this is the split-pane
     * sibling of that API and has to press Enter the same way. See `submitLine`. Use
     * [writeVerbatim] when you mean keystrokes rather than a command.
     *
     * Resolves through [findSession], like [writeVerbatim]. It used to use [getFocusedSplitSession],
     * which returns null when `splitStates` has no entry for the tab — populated lazily, so an
     * unsplit tab that had never been activated returned false even though it has exactly one pane
     * to write to. The two are documented as a pair and now resolve as one.
     *
     * @param text Text to send
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return true if the text was sent, false if the tab was not found
     */
    fun writeToFocusedPane(text: String, tabId: String? = null): Boolean {
        val session = findSession(resolveTabId(tabId) ?: return false) ?: return false
        session.writeUserInput(normalizeSubmitNewlines(text))
        return true
    }

    /**
     * Send text to the focused pane byte-for-byte, with no newline conversion.
     *
     * The escape hatch [write] and [writeToFocusedPane] give up by normalizing. A bare LF is Ctrl+J
     * — "insert a newline without submitting" — which is how a multi-line prompt gets typed into an
     * AI CLI, and is the same need that keeps MCP `send_input` verbatim.
     *
     * Mirrors `EmbeddableTerminalState.writeVerbatim`. Reachable before this existed only via the
     * public `activeTab` / [getFocusedSplitSession], which is not where anyone would look; the two
     * public APIs now offer the same shape for the same need.
     *
     * Use [write] unless you specifically mean keystrokes: `\r` submits, `\n` does not.
     *
     * Routes through [findSession], which validates the tab and falls back to that tab's own
     * session when it has no splits. An earlier version fell back to [activeTab], which meant an
     * unsplit background tab — `splitStates` is populated lazily, so any tab never activated — or a
     * stale id would type into whatever the user was looking at, and still return true. On an API
     * whose whole purpose is raw keystrokes, that misdelivers a `y\r` or a password.
     *
     * @param text Text to send to the shell, unmodified
     * @param tabId Target tab ID. If null, uses the active tab.
     * @return true if the text was sent, false if the tab was not found
     */
    fun writeVerbatim(text: String, tabId: String? = null): Boolean {
        val session = findSession(resolveTabId(tabId) ?: return false) ?: return false
        session.writeUserInput(text)
        return true
    }

    // ========== Reactive State API ==========

    /**
     * Observable flow of tab information. Updates whenever tabs are added, removed,
     * renamed, or their connection state changes.
     *
     * This bridges Compose snapshot state to Kotlin StateFlow for non-Compose consumers.
     * Requires the state to be initialized.
     */
    val tabsFlow: StateFlow<List<TerminalTabInfo>> get() = _tabsFlow

    /**
     * Observable flow of the active tab index. Updates whenever the active tab changes.
     */
    val activeTabIndexFlow: StateFlow<Int> get() = _activeTabIndexFlow

    /**
     * Observable flow of terminal settings. Updates whenever settings are changed.
     */
    val settingsFlow: StateFlow<TerminalSettings> get() = SettingsManager.instance.settings

    // ========== AI Assistant Installation API ==========

    /**
     * Internal state for AI assistant installation request.
     * Observed by the TabbedTerminal composable to show the install dialog.
     */
    internal var aiInstallRequest by mutableStateOf<AIInstallDialogParams?>(null)

    /**
     * Get list of available AI assistant IDs.
     *
     * @return List of assistant IDs (e.g., "claude-code", "codex", "gemini-cli", "opencode")
     */
    fun getAvailableAIAssistants(): List<String> = AIAssistants.AI_ASSISTANTS.map { it.id }

    /**
     * Get AI assistant definition by ID.
     *
     * @param assistantId The assistant ID (e.g., "claude-code")
     * @return The assistant definition, or null if not found
     */
    fun getAIAssistant(assistantId: String): AIAssistantDefinition? =
        AIAssistants.findById(assistantId)

    /**
     * Check if an AI assistant is installed.
     *
     * @param assistantId The assistant ID to check
     * @return true if installed, false otherwise
     */
    suspend fun isAIAssistantInstalled(assistantId: String): Boolean {
        val assistant = AIAssistants.findById(assistantId) ?: return false
        return AIAssistantDetector().detectSingle(assistant)
    }

    /**
     * Trigger installation of an AI assistant.
     * Opens the installation dialog in the terminal.
     *
     * @param assistantId The assistant ID to install (e.g., "claude-code", "codex", "gemini-cli", "opencode")
     * @param useNpm If true, use npm installation; if false (default), use script installation with npm fallback
     * @return true if installation was triggered, false if assistant not found or no active tab
     */
    fun installAIAssistant(assistantId: String, useNpm: Boolean = false): Boolean {
        val assistant = AIAssistants.findById(assistantId) ?: return false
        val currentTab = activeTab ?: return false
        return triggerInstall(assistant, currentTab, useNpm)
    }

    /**
     * Trigger installation of an AI assistant in a specific tab.
     *
     * @param assistantId The assistant ID to install
     * @param tabIndex Index of the tab to use for the installation
     * @param useNpm If true, use npm installation; if false (default), use script installation with npm fallback
     * @return true if installation was triggered, false if assistant not found or tab index invalid
     */
    fun installAIAssistant(assistantId: String, tabIndex: Int, useNpm: Boolean = false): Boolean {
        val assistant = AIAssistants.findById(assistantId) ?: return false
        val tab = tabs.getOrNull(tabIndex) ?: return false
        return triggerInstall(assistant, tab, useNpm)
    }

    /**
     * Trigger installation of an AI assistant in a specific tab by stable ID.
     *
     * @param assistantId The assistant ID to install
     * @param tabId Stable ID of the tab to use for the installation
     * @param useNpm If true, use npm installation; if false (default), use script installation with npm fallback
     * @return true if installation was triggered, false if assistant or tab not found
     */
    fun installAIAssistant(assistantId: String, tabId: String, useNpm: Boolean = false): Boolean {
        val assistant = AIAssistants.findById(assistantId) ?: return false
        val tab = getTabById(tabId) ?: return false
        return triggerInstall(assistant, tab, useNpm)
    }

    /**
     * Internal helper to trigger installation for a given tab.
     */
    private fun triggerInstall(assistant: AIAssistantDefinition, tab: TerminalTab, useNpm: Boolean): Boolean {
        val resolved = ToolCommandProvider().resolveInstallCommands(assistant, useNpm)

        aiInstallRequest = AIInstallDialogParams(
            assistant = assistant,
            command = resolved.command,
            npmCommand = resolved.npmFallback,
            terminalWriter = { text -> tab.writeUserInput(normalizeSubmitNewlines(text)) }
        )
        return true
    }

    /**
     * Cancel any pending AI assistant installation request.
     */
    fun cancelAIInstallation() {
        aiInstallRequest = null
    }

    // ==================== VCS Tool Installation ====================

    /**
     * Trigger installation of Git.
     * Opens the installation dialog in the active tab's terminal.
     *
     * @return true if installation was triggered, false if no active tab
     */
    fun installGit(): Boolean = installAIAssistant("git")

    /**
     * Trigger installation of Git in a specific tab.
     *
     * @param tabIndex Index of the tab to use for the installation
     * @return true if installation was triggered, false if tab index invalid
     */
    fun installGit(tabIndex: Int): Boolean = installAIAssistant("git", tabIndex)

    /**
     * Trigger installation of Git in a specific tab by stable ID.
     *
     * @param tabId Stable ID of the tab to use for the installation
     * @return true if installation was triggered, false if tab not found
     */
    fun installGit(tabId: String): Boolean = installAIAssistant("git", tabId)

    /**
     * Trigger installation of GitHub CLI (gh).
     * Opens the installation dialog in the active tab's terminal.
     *
     * @return true if installation was triggered, false if no active tab
     */
    fun installGitHubCLI(): Boolean = installAIAssistant("gh")

    /**
     * Trigger installation of GitHub CLI (gh) in a specific tab.
     *
     * @param tabIndex Index of the tab to use for the installation
     * @return true if installation was triggered, false if tab index invalid
     */
    fun installGitHubCLI(tabIndex: Int): Boolean = installAIAssistant("gh", tabIndex)

    /**
     * Trigger installation of GitHub CLI (gh) in a specific tab by stable ID.
     *
     * @param tabId Stable ID of the tab to use for the installation
     * @return true if installation was triggered, false if tab not found
     */
    fun installGitHubCLI(tabId: String): Boolean = installAIAssistant("gh", tabId)

    // ========== Pattern Search API ==========

    /**
     * Search for a text pattern in the active terminal buffer.
     *
     * This uses the Rabin-Karp algorithm for efficient O(n+m) substring search
     * across the terminal buffer (including scrollback history).
     *
     * @param pattern The text pattern to search for
     * @param ignoreCase If true, performs case-insensitive search (default: false)
     * @return List of matches with text and coordinates, or empty list if not found or no active tab
     */
    fun findPattern(pattern: String, ignoreCase: Boolean = false): List<PatternMatch> {
        if (pattern.isEmpty()) return emptyList()

        // Get the active tab's split state
        val activeId = activeTabId ?: return emptyList()
        val splitState = splitStates[activeId] ?: return emptyList()
        val session = splitState.getFocusedSession() ?: return emptyList()

        // Create snapshot for searching (RabinKarpSearch expects BufferSnapshot)
        val snapshot = session.textBuffer.createSnapshot()

        // Search using Rabin-Karp algorithm
        val matches = RabinKarpSearch.searchBuffer(snapshot, pattern, ignoreCase)

        // Extract matched text from buffer
        return matches.mapNotNull { match ->
            val line = snapshot.getLine(match.row)
            val endCol = minOf(match.column + pattern.length, line.text.length)
            if (match.column < line.text.length) {
                PatternMatch(
                    text = line.text.substring(match.column, endCol),
                    row = match.row,
                    column = match.column
                )
            } else null
        }
    }

    /**
     * Search for a regex pattern in the active terminal buffer.
     *
     * This searches line-by-line using Kotlin's Regex engine.
     * Use this for complex patterns like OTP codes (e.g., "[A-Z0-9]{4}-[A-Z0-9]{4}").
     *
     * @param regexPattern The regex pattern to search for
     * @param ignoreCase If true, performs case-insensitive search (default: false)
     * @return List of matches with text and coordinates, or empty list if not found or no active tab
     */
    fun findPatternRegex(regexPattern: String, ignoreCase: Boolean = false): List<PatternMatch> {
        if (regexPattern.isEmpty()) return emptyList()

        // Get the active tab's split state
        val activeId = activeTabId ?: return emptyList()
        val splitState = splitStates[activeId] ?: return emptyList()
        val session = splitState.getFocusedSession() ?: return emptyList()

        // Create lock-free snapshot for searching
        val snapshot = session.textBuffer.createIncrementalSnapshot()

        // Compile regex with options
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        val regex = try {
            Regex(regexPattern, options)
        } catch (e: Exception) {
            return emptyList() // Invalid regex
        }

        val matches = mutableListOf<PatternMatch>()

        // Search from history through screen buffer
        for (row in -snapshot.historyLinesCount until snapshot.height) {
            val line = snapshot.getLine(row)
            val text = line.text

            // Find all matches in this line
            regex.findAll(text).forEach { matchResult ->
                matches.add(
                    PatternMatch(
                        text = matchResult.value,
                        row = row,
                        column = matchResult.range.first
                    )
                )
            }
        }

        return matches
    }
}

/**
 * Represents a pattern match found in the terminal buffer.
 *
 * @property text The actual matched text extracted from the buffer
 * @property row The row number where the match was found (negative for history, 0+ for screen)
 * @property column The column position where the match starts (0-based)
 */
data class PatternMatch(
    val text: String,
    val row: Int,
    val column: Int
)

/**
 * Lightweight DTO representing terminal tab information for reactive consumers.
 *
 * This is exposed via [TabbedTerminalState.tabsFlow] and provides a stable snapshot
 * of tab metadata without holding references to internal Compose state.
 *
 * @property id Stable tab ID
 * @property title Current tab title (from OSC 0/2 or default)
 * @property isConnected Whether the tab's PTY process is connected
 * @property workingDirectory Current working directory (from OSC 7), or null if not reported
 * @property paneCount Number of panes in this tab (1 if no splits)
 */
@Immutable
data class TerminalTabInfo(
    val id: String,
    val title: String,
    val isConnected: Boolean,
    val workingDirectory: String?,
    val paneCount: Int
)

/**
 * Snapshot of a single pane within a tab. Returned by
 * [TabbedTerminalState.getPaneSnapshots], exposed by the MCP `list_panes` tool.
 *
 * @property id The wrapping `SplitNode.Pane.id` — the value `run_in_panel`,
 *   `splitHorizontal`, and `splitVertical` return, and the one accepted as
 *   `pane_id` by other MCP tools. For a tab without splits, equals [sessionId].
 * @property sessionId The underlying `TerminalSession.id`. Distinct from [id]
 *   for split panes — preserved here so callers can correlate against any
 *   API that surfaces session ids directly.
 * @property title Current pane title (mutates with OSC 0/2; snapshotted at call time).
 * @property cwd Current working directory (from OSC 7), or null if not reported.
 * @property isFocused True for the pane that currently has keyboard focus.
 */
@Immutable
data class PaneSnapshot(
    val id: String,
    val sessionId: String,
    val title: String,
    val cwd: String?,
    val isFocused: Boolean
)

/**
 * Remember a TabbedTerminalState for controlling a TabbedTerminal composable.
 *
 * @param autoDispose If true (default), all sessions are disposed when this state is forgotten
 *                    (i.e., when the composable that called this leaves composition).
 *                    If false, you must manually call state.dispose() when done.
 * @return TabbedTerminalState instance that persists across recompositions
 */
@Composable
fun rememberTabbedTerminalState(
    autoDispose: Boolean = true,
    parentScope: CoroutineScope? = null
): TabbedTerminalState {
    val state = remember { TabbedTerminalState(parentScope) }

    if (autoDispose) {
        DisposableEffect(state) {
            onDispose { state.dispose() }
        }
    }

    return state
}
