package ai.rever.bossterm.compose

import ai.rever.bossterm.compose.window.GlassAlertDialog as AlertDialog
import ai.rever.bossterm.compose.settings.theme.BossUiTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import ai.rever.bossterm.compose.window.hoverCardBackdropBlur
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.PointerIcon
import ai.rever.bossterm.compose.window.LocalWindowGlassMode
import ai.rever.bossterm.compose.window.WindowGlassMode
import ai.rever.bossterm.compose.window.sidebarBackdropBlur
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.rever.bossterm.compose.window.GlassDialog as Dialog
import ai.rever.bossterm.compose.ContextMenuElement
import ai.rever.bossterm.compose.ContextMenuItem
import ai.rever.bossterm.compose.ContextMenuSubmenu
import ai.rever.bossterm.compose.mcp.AttachStatus
import ai.rever.bossterm.compose.mcp.AttachToast
import ai.rever.bossterm.compose.mcp.LocalBossTermMcpConfig
import ai.rever.bossterm.compose.mcp.McpAttachResult
import ai.rever.bossterm.compose.mcp.McpAttachTarget
import ai.rever.bossterm.compose.mcp.McpCliAttacher
import ai.rever.bossterm.compose.mcp.McpStatusIndicator
import ai.rever.bossterm.compose.mcp.McpTerminalRegistry
import ai.rever.bossterm.compose.ai.AIAssistantDefinition
import ai.rever.bossterm.compose.ai.AIAssistantIds
import ai.rever.bossterm.compose.ai.AIAssistants
import ai.rever.bossterm.compose.ai.AICommandInterceptor
import ai.rever.bossterm.compose.ai.ToolCommandProvider
import ai.rever.bossterm.compose.ai.AIInstallDialogHost
import ai.rever.bossterm.compose.ai.AIInstallDialogParams
import ai.rever.bossterm.compose.ai.ToolInstallWizardHost
import ai.rever.bossterm.compose.ai.ToolInstallWizardParams
import ai.rever.bossterm.compose.ai.rememberAIAssistantState
import ai.rever.bossterm.compose.vcs.GitUtils
import ai.rever.bossterm.compose.vcs.VersionControlMenuProvider
import ai.rever.bossterm.compose.shell.ShellCustomizationMenuProvider
import ai.rever.bossterm.compose.menu.MenuActions
import ai.rever.bossterm.compose.tabs.SidebarRevealCloseDelayMs
import ai.rever.bossterm.compose.tabs.SidebarRevealOpenDelayMs
import ai.rever.bossterm.compose.tabs.hoverRevealTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference
import ai.rever.bossterm.compose.util.loadTerminalFont
import ai.rever.bossterm.compose.util.normalizeSubmitNewlines
import ai.rever.bossterm.compose.util.submitLine
import ai.rever.bossterm.compose.settings.SettingsManager
import ai.rever.bossterm.compose.settings.TerminalSettingsOverride
import ai.rever.bossterm.compose.features.NativeContextMenuOverride
import ai.rever.bossterm.compose.settings.withOverrides
import ai.rever.bossterm.compose.hyperlinks.HyperlinkDetector
import ai.rever.bossterm.compose.hyperlinks.HyperlinkInfo
import ai.rever.bossterm.compose.hyperlinks.HyperlinkRegistry
import ai.rever.bossterm.compose.splits.NavigationDirection
import ai.rever.bossterm.compose.splits.SplitContainer
import ai.rever.bossterm.compose.splits.SplitOrientation
import ai.rever.bossterm.compose.splits.SplitViewState
import ai.rever.bossterm.compose.window.WindowManager
import ai.rever.bossterm.compose.tabs.TabBar
import ai.rever.bossterm.compose.tabs.TabBarHeight
import ai.rever.bossterm.compose.tabs.TabController
import ai.rever.bossterm.compose.tabs.TerminalTab
import ai.rever.bossterm.compose.share.CallSegmentState
import ai.rever.bossterm.compose.voice.HostCallBar
import ai.rever.bossterm.compose.voice.HostCallPhase
import ai.rever.bossterm.compose.voice.HostVoiceCall
import ai.rever.bossterm.compose.voice.RemoteVoiceCalls
import ai.rever.bossterm.compose.voice.VoiceAgentStorage
import ai.rever.bossterm.compose.voice.VoiceKeyDialog
import ai.rever.bossterm.compose.voice.VoiceToolSource
import ai.rever.bossterm.compose.voice.segmentState
import ai.rever.bossterm.compose.ui.ProperTerminal

/** Tab-bar diagnostics that must never surface as UI (a hover cannot show an error). */
private val tabBarLog = org.slf4j.LoggerFactory.getLogger("ai.rever.bossterm.compose.TabBar")

/**
 * Terminal composable with multi-tab support.
 *
 * This provides a complete tabbed terminal experience with:
 * - Multiple tabs per window
 * - Tab bar with close buttons
 * - Keyboard shortcuts for tab management
 * - Working directory inheritance for new tabs
 * - Command completion notifications (when window unfocused)
 *
 * Basic usage:
 * ```kotlin
 * TabbedTerminal(
 *     onExit = { exitApplication() }
 * )
 * ```
 *
 * With external state (survives recomposition):
 * ```kotlin
 * val state = rememberTabbedTerminalState(autoDispose = false)
 * TabbedTerminal(
 *     state = state,
 *     onExit = { exitApplication() }
 * )
 * ```
 *
 * With callbacks:
 * ```kotlin
 * TabbedTerminal(
 *     onExit = { exitApplication() },
 *     onWindowTitleChange = { title -> window.title = title },
 *     onNewWindow = { WindowManager.createWindow() }
 * )
 * ```
 *
 * @param state Optional external state holder. When provided, the terminal state survives
 *              recomposition (e.g., when embedded in a tab system). When null, state is
 *              managed internally and lost when composable unmounts.
 * @param onExit Called when the last tab is closed
 * @param onTabClose Called when a tab is about to close (before removal). Receives the stable tab ID.
 *                   Use this to clean up resources associated with specific tabs.
 * @param onWindowTitleChange Called when active tab's title changes (for window title bar)
 * @param onNewWindow Called when user requests a new window (Cmd/Ctrl+N)
 * @param menuActions Optional menu action callbacks for wiring up menu bar
 * @param isWindowFocused Lambda returning whether this window is currently focused (for notifications)
 * @param initialCommand Optional command to run in the first terminal tab after startup
 * @param onInitialCommandComplete Callback invoked when initialCommand finishes executing.
 *                                  Requires OSC 133 shell integration to detect command completion.
 *                                  Parameters: success (true if exit code is 0), exitCode (command exit code).
 * @param workingDirectory Initial working directory for the first tab (defaults to user home)
 * @param onLinkClick Optional callback for custom link handling. When provided, intercepts Ctrl/Cmd+Click
 *                    on links and context menu "Open Link" action. Receives HyperlinkInfo with type,
 *                    patternId, isFile/isFolder, and other metadata. Return true if handled, false to
 *                    proceed with default behavior (open in browser/finder). When null, uses default behavior.
 * @param contextMenuItems Custom context menu items to add below the built-in items (Copy, Paste, Clear, Select All).
 *                         Applies to all tabs and split panes within the terminal.
 * @param contextMenuItemsProvider Lambda to get fresh context menu items on each menu open.
 *                                 When provided, this is called **after** onContextMenuOpenAsync completes
 *                                 (but before showing the menu) to get the most up-to-date items.
 *                                 If null, contextMenuItems is used instead.
 *                                 Use case: dynamic menu items that change based on async state (e.g., AI assistant status).
 * @param onContextMenuOpen Callback invoked right before the context menu is displayed (sync).
 *                          Use case: refresh dynamic menu item state (e.g., check AI assistant installation status).
 * @param onContextMenuOpenAsync Async callback invoked right before the context menu is displayed.
 *                               Menu display is delayed until this callback completes.
 *                               Use case: async refresh of dynamic menu item state before menu shows.
 * @param settingsOverride Per-instance settings overrides. Non-null fields override global settings.
 *                         Example: `TerminalSettingsOverride(alwaysShowTabBar = true)` to always show tab bar.
 * @param hyperlinkRegistry Custom hyperlink pattern registry for per-instance hyperlink customization.
 *                          Use this to add custom patterns (e.g., JIRA ticket IDs, custom URLs).
 *                          Default: global HyperlinkDetector.registry
 * @param callLabel What Boss Calling's in-app button is called: the status-strip pill, the key
 *                  prompt behind it, and the settings copy that describes it. Null (the default)
 *                  renders "Call BossTerm", so standalone output is unchanged.
 *                  Use case: an embedder whose users have never heard of BossTerm —
 *                  `callLabel = "Call Boss"` inside BossConsole. This renames the BUTTON only;
 *                  "Boss Calling" is the feature's name and is fixed, as is the share viewer's own
 *                  Call button (a static web asset, possibly served by the daemon).
 * @param modifier Compose modifier for the terminal container
 * @param platformServices Custom platform services
 * @param voiceToolSource Embedder tools offered to the in-app voice agent on top of BossTerm's own.
 *                        Its `tools()` is called fresh whenever the agent's tool list is built — at
 *                        call start and before every tool call — so tools that come and go at
 *                        runtime (plugin load/unload) are picked up without restarting the call.
 *                        If null, the agent gets only BossTerm's tools, as the standalone app does.
 *                        Shared sessions are never affected; they keep the curated catalog.
 *                        Use case: a host whose own features (git, browser, plugins) should be
 *                        reachable by voice — see [ai.rever.bossterm.compose.voice.VoiceToolSource].
 */

/**
 * Wiring only the sidebar's overlay-drawer instance of the tab bar needs — the in-flow bar
 * and the top bar pass null. See SidebarHoverReveal.kt for the reveal itself.
 */
private data class SidebarDrawerHooks(
    /** Pin it open. Null once pinned, which is what puts the collapse chevron back. */
    val onPin: (() -> Unit)?,
    /** Menu / rename / drag in flight inside the drawer — blocks hover-driven retraction. */
    val onBusyChange: (Boolean) -> Unit
)

@Composable
fun TabbedTerminal(
    state: TabbedTerminalState? = null,
    onExit: () -> Unit,
    onTabClose: ((tabId: String) -> Unit)? = null,
    onWindowTitleChange: (String) -> Unit = {},
    onNewWindow: () -> Unit = {},
    onShowSettings: () -> Unit = {},
    onShowMcpSettings: () -> Unit = onShowSettings,
    onShowWelcomeWizard: (() -> Unit)? = null,
    menuActions: MenuActions? = null,
    isWindowFocused: () -> Boolean = { true },
    initialCommand: String? = null,
    onInitialCommandComplete: ((success: Boolean, exitCode: Int) -> Unit)? = null,
    workingDirectory: String? = null,
    onLinkClick: ((HyperlinkInfo) -> Boolean)? = null,
    contextMenuItems: List<ContextMenuElement> = emptyList(),
    contextMenuItemsProvider: (() -> List<ContextMenuElement>)? = null,
    onContextMenuOpen: (() -> Unit)? = null,
    onContextMenuOpenAsync: (suspend () -> Unit)? = null,
    settingsOverride: TerminalSettingsOverride? = null,
    hyperlinkRegistry: HyperlinkRegistry = HyperlinkDetector.registry,
    callLabel: String? = null,
    /**
     * Whether the terminal is currently "active" from the host's
     * perspective — i.e. the surrounding panel/tab is the one the user
     * is interacting with. Defaults to `true` for callers that don't
     * differentiate (single-window, single-panel embedding).
     *
     * Toggling this to `false` when the host loses external focus and
     * back to `true` on regain causes [ai.rever.bossterm.compose.ui.ProperTerminal]'s
     * internal `LaunchedEffect(tab.id, isActiveTab)` to re-issue the
     * focus requester for the focused pane — restoring keyboard input
     * routing to the embedded terminal widget. Without this signal,
     * external focus round-trips (clicking another panel and back) can
     * leave the terminal visually present but unable to receive
     * keystrokes until the user manually clicks a split or switches
     * tabs.
     */
    isActive: Boolean = true,
    modifier: Modifier = Modifier,
    platformServices: PlatformServices = getPlatformServices(),
    // Last on purpose: every other parameter keeps its position, so a downstream caller passing
    // arguments positionally is not broken by this one being added.
    voiceToolSource: VoiceToolSource? = null,
    parentScope: kotlinx.coroutines.CoroutineScope? = null,
    /** Optional window header receiving the live status controls; embedded hosts keep the overlay. */
    headerContent: (@Composable (statusControls: @Composable () -> Unit, toolbarControls: @Composable () -> Unit) -> Unit)? = null,
    /** False keeps the status pill floating over the terminal even when a header is supplied. */
    statusControlsInHeader: Boolean = headerContent != null,
    sidebarToggleInHeader: Boolean = false,
    /** Header space above the terminal that an expanded sidebar may occupy. */
    sidebarHeaderOverlapPx: Int = 0,
    /** Transient resize width in dp; null restores the saved width. */
    onSidebarResizePreview: ((Float?) -> Unit)? = null,
    /** Standalone host's startup choice; embedded terminals keep their own local sessions. */
    daemonMode: Boolean = false,
) {
    // Settings integration
    val settingsManager = remember { SettingsManager.instance }
    val globalSettings by settingsManager.settings.collectAsState()

    // Merge global settings with per-instance overrides
    val settings = remember(globalSettings, settingsOverride) {
        globalSettings.withOverrides(settingsOverride)
    }

    // Context menu controllers are built deep in the tree, where the resolved override is not in
    // scope; publish it for them. Null leaves them reading the global setting live. Restores the
    // previous value rather than nulling, so unmounting one TabbedTerminal does not clear the
    // override belonging to a still-mounted sibling.
    val nativeMenuOverride = settingsOverride?.useNativeContextMenus
    DisposableEffect(nativeMenuOverride) {
        // Only publish when there IS an override. An instance without one must not call set(null)
        // and thereby clear a still-mounted sibling's explicit override - the likelier of the two
        // multi-instance arrangements, and worse than the documented last-writer-wins caveat.
        val previous = if (nativeMenuOverride != null) {
            NativeContextMenuOverride.set(nativeMenuOverride)
        } else {
            null
        }
        onDispose {
            if (nativeMenuOverride != null) NativeContextMenuOverride.set(previous)
        }
    }

    // Load font once and share across all tabs (supports custom font via settings)
    val sharedFont = remember(settings.fontName) {
        loadTerminalFont(settings.fontName)
    }

    // AI Assistant integration (issue #225)
    val aiState = rememberAIAssistantState(settings)

    // Thread-safe holder for detection results - avoids Compose state recomposition issues
    // Uses AtomicReference for safe access from suspend functions
    val detectionResultsHolder = remember { AtomicReference<Map<String, Boolean>?>(null) }

    // Version Control menu provider (Git and GitHub CLI)
    val vcsMenuProvider = remember { VersionControlMenuProvider() }
    val vcsStatusHolder = remember { AtomicReference<Pair<Boolean, Boolean>?>(null) }

    // Shell Customization menu provider (Starship, etc.)
    val shellMenuProvider = remember { ShellCustomizationMenuProvider() }
    val shellStatusHolder = remember { AtomicReference<Map<String, Boolean>?>(null) }

    // State for AI assistant installation dialog (uses shared AIInstallDialogParams)
    var installDialogState by remember { mutableStateOf<AIInstallDialogParams?>(null) }

    // State for AI tool installation wizard (shown when command is intercepted or from menu)
    var toolWizardParams by remember { mutableStateOf<ToolInstallWizardParams?>(null) }

    // Track which tabs have interceptors set up
    val interceptorSetupTracker = remember { mutableSetOf<String>() }

    // Initialize external state if provided (only once)
    if (state != null && !state.isInitialized) {
        state.initialize(
            settings = settings,
            onLastTabClosed = onExit,
            isWindowFocused = isWindowFocused,
            onTabClose = { tabId ->
                if (daemonMode) ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.closeTab(tabId, state)
                onTabClose?.invoke(tabId)
            },
            platformServices = platformServices,
            parentScope = parentScope
        )
    }

    if (state != null && daemonMode) {
        ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.initializeHosted(state)
    }

    // Use external state's tabController if provided, otherwise create internal one
    val tabController = state?.tabController ?: remember {
        TabController(
            settings = settings,
            onLastTabClosed = onExit,
            isWindowFocused = isWindowFocused,
            onTabClose = { tabId ->
                if (daemonMode) ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.closeTab(tabId, state)
                onTabClose?.invoke(tabId)
            },
            platformServices = platformServices,
            parentScope = parentScope
        )
    }

    SideEffect { tabController.randomNewTabColor = settings.randomNewTabColor }

    // Shared link-open handler: SSH URLs open a new tab with an SSH connection,
    // everything else is delegated to the caller's onLinkClick (false = let the
    // terminal open the system default). Used for Ctrl/Cmd+click (via
    // SplitContainer) and for CLI-originated open requests (OSC
    // 1341;OpenTarget, via TabController) so both paths behave identically.
    val linkOpenHandler: (HyperlinkInfo) -> Boolean = remember(onLinkClick, tabController) {
        { info ->
            if (info.scheme == "ssh" || info.patternId == "builtin:ssh") {
                val sshInfo = HyperlinkDetector.parseSshConnection(info.url)
                if (sshInfo != null) {
                    // Open new tab with SSH command
                    tabController.createTab(initialCommand = sshInfo.toCommand())
                    true // Handled
                } else {
                    // Parse failed, delegate to user callback or default
                    onLinkClick?.invoke(info) ?: false
                }
            } else {
                // Not SSH, delegate to user callback or default
                onLinkClick?.invoke(info) ?: false
            }
        }
    }
    SideEffect { tabController.openTargetLinkHandler = linkOpenHandler }

    // Shown when a new terminal was refused because every TerminalSessionDispatcher
    // thread is pinned by a live session — the only remedy is closing terminals.
    val showSessionCapacityDialog by tabController.showSessionCapacityDialog.collectAsState()
    if (showSessionCapacityDialog) {
        AlertDialog(
            onDismissRequest = { tabController.dismissSessionCapacityDialog() },
            title = { Text("No terminal threads available") },
            text = {
                Text(
                    "All ${TerminalSessionSlots.maxThreads} terminal session threads are in use, " +
                        "so this terminal could not start a shell. Close some terminal tabs or " +
                        "splits to free threads, then try again - or raise the budget in " +
                        "Settings → Performance → Sessions."
                )
            },
            confirmButton = {
                TextButton(onClick = { tabController.dismissSessionCapacityDialog() }) {
                    Text("OK")
                }
            }
        )
    }

    // Track window focus state reactively for overlay
    val isWindowFocusedState by remember { derivedStateOf { isWindowFocused() } }

    // Track SplitViewState per tab (tab.id -> SplitViewState)
    // Use external state's splitStates if provided, otherwise create internal ones
    val splitStates = state?.splitStates ?: remember { mutableStateMapOf<String, SplitViewState>() }

    // Helper function to get or create SplitViewState for a tab
    fun getOrCreateSplitState(tab: TerminalTab): SplitViewState {
        return splitStates.getOrPut(tab.id) {
            val state = SplitViewState(initialSession = tab)

            // Set up split-aware process exit for the original tab
            // This ensures exiting the original pane closes just that pane,
            // not the entire tab (unless it's the last pane)
            tab.onProcessExit = {
                if (state.isSinglePane) {
                    // Last pane - close the tab
                    val tabIndex = tabController.tabs.indexOfFirst { it.id == tab.id }
                    if (tabIndex != -1) {
                        tabController.closeTab(tabIndex)
                    }
                } else {
                    // Close just this pane
                    state.getAllPanes()
                        .find { it.session === tab }
                        ?.let { pane -> state.closePane(pane.id) }
                }
            }

            state
        }
    }

    // Helper function to create a new session for splitting
    fun createSessionForSplit(splitState: SplitViewState, paneId: String): TerminalSession {
        val workingDir = splitState.getFocusedSession()?.workingDirectory?.value
        return tabController.createSessionForSplit(
            workingDir = workingDir,
            onProcessExit = {
                // Auto-close the pane when shell exits
                splitState.closePane(paneId)
            }
        )
    }

    // Daemon mode (tmux-style): when on, tabs are daemon-hosted — the GUI skips its own local
    // startup tab and routes new-tab requests to the daemon (which renders them as mirror tabs).
    // Gated entirely on the startup-read daemonEnabled flag, so OFF is byte-for-byte the pre-daemon
    // behavior. Falls back to a local tab if the daemon bridge isn't attached (daemon unreachable).
    val requestNewTab: () -> Unit = {
        // In daemon mode, route to the daemon; but if it can't be enqueued right now (socket
        // mid-reconnect — isAttached stays true while the bridge reconnects), fall back to a local tab
        // so Ctrl+T isn't a silent no-op.
        if (daemonMode && ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachedTo(state) &&
            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.openSession(state = state)) {
            // enqueued — the daemon creates the session and the bridge renders it as a mirror tab.
        } else {
            tabController.createTab(initialCommand = settings.initialCommand.ifEmpty { null })
        }
    }

    fun daemonPaneId(session: TerminalSession?): String? {
        val tab = session as? TerminalTab ?: return null
        return tab.remotePaneId.takeIf {
            daemonMode && ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isDaemonSession(tab)
        }
    }

    // Wire up menu actions for tab management
    LaunchedEffect(menuActions, tabController) {
        menuActions?.apply {
            onNewTab = { requestNewTab() }
            onCloseTab = {
                tabController.closeTab(tabController.activeTabIndex)
            }
            onNextTab = {
                tabController.nextTab()
            }
            onPreviousTab = {
                tabController.previousTab()
            }
        }
    }

    // Wire up split menu actions (updates when active tab changes or tabs are added)
    LaunchedEffect(menuActions, tabController.activeTabIndex, tabController.activeTab?.id, tabController.tabs.size) {
        if (tabController.tabs.isEmpty()) return@LaunchedEffect
        val activeTab = tabController.tabs.getOrNull(tabController.activeTabIndex) ?: return@LaunchedEffect
        val splitState = getOrCreateSplitState(activeTab)

        menuActions?.apply {
            onSplitVertical = splitVertical@ {
                val daemonId = daemonPaneId(splitState.getFocusedSession())
                if (daemonId != null) {
                    val cwd = if (settings.splitInheritWorkingDirectory) splitState.getFocusedSession()?.workingDirectory?.value else null
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.splitPane(daemonId, "v", cwd)
                    return@splitVertical
                }
                val workingDir = splitState.getFocusedSession()?.workingDirectory?.value
                var newSessionRef: TerminalSession? = null
                val newSession = tabController.createSessionForSplit(
                    workingDir = workingDir,
                    onProcessExit = {
                        // Auto-close the pane when process exits
                        if (splitState.isSinglePane) {
                            // Last pane - close the tab
                            val tabIndex = tabController.tabs.indexOfFirst { it.id == activeTab.id }
                            if (tabIndex != -1) {
                                tabController.closeTab(tabIndex)
                            }
                        } else {
                            // Close just this pane
                            newSessionRef?.let { session ->
                                splitState.getAllPanes()
                                    .find { it.session === session }
                                    ?.let { pane -> splitState.closePane(pane.id) }
                            }
                        }
                    }
                )
                newSessionRef = newSession
                splitState.splitFocusedPane(SplitOrientation.VERTICAL, newSession)
            }
            onSplitHorizontal = splitHorizontal@ {
                val daemonId = daemonPaneId(splitState.getFocusedSession())
                if (daemonId != null) {
                    val cwd = if (settings.splitInheritWorkingDirectory) splitState.getFocusedSession()?.workingDirectory?.value else null
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.splitPane(daemonId, "h", cwd)
                    return@splitHorizontal
                }
                val workingDir = splitState.getFocusedSession()?.workingDirectory?.value
                var newSessionRef: TerminalSession? = null
                val newSession = tabController.createSessionForSplit(
                    workingDir = workingDir,
                    onProcessExit = {
                        // Auto-close the pane when process exits
                        if (splitState.isSinglePane) {
                            // Last pane - close the tab
                            val tabIndex = tabController.tabs.indexOfFirst { it.id == activeTab.id }
                            if (tabIndex != -1) {
                                tabController.closeTab(tabIndex)
                            }
                        } else {
                            // Close just this pane
                            newSessionRef?.let { session ->
                                splitState.getAllPanes()
                                    .find { it.session === session }
                                    ?.let { pane -> splitState.closePane(pane.id) }
                            }
                        }
                    }
                )
                newSessionRef = newSession
                splitState.splitFocusedPane(SplitOrientation.HORIZONTAL, newSession)
            }
            onClosePane = {
                val daemonId = daemonPaneId(splitState.getFocusedSession())
                if (daemonId != null && !splitState.isSinglePane) {
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.closePane(daemonId)
                } else if (splitState.isSinglePane) {
                    tabController.closeTab(tabController.activeTabIndex)
                } else {
                    splitState.closeFocusedPane()
                }
            }
        }
    }

    // Wire up Tools menu actions
    LaunchedEffect(menuActions, tabController.activeTabIndex, tabController.activeTab?.id, tabController.tabs.size, aiState) {
        if (tabController.tabs.isEmpty()) return@LaunchedEffect
        val activeTab = tabController.tabs.getOrNull(tabController.activeTabIndex) ?: return@LaunchedEffect
        val splitState = getOrCreateSplitState(activeTab)

        // Helper to write to terminal. Normalizes newlines to CR on the way through, so a bare LF
        // handed to it still presses Enter rather than Ctrl+J — see normalizeSubmitNewlines. The
        // handlers below all submit with submitLine themselves, so this is a backstop for writers
        // we don't own rather than the thing the menus depend on. Callers that deliberately prefill
        // without submitting just omit the trailing newline, exactly as before.
        val writeToTerminal: (String) -> Unit = { cmd ->
            activeTab.writeUserInput(normalizeSubmitNewlines(cmd))
        }

        // Get current working directory from focused session
        val getWorkingDir: () -> String? = {
            splitState.getFocusedSession()?.workingDirectory?.value
        }

        // Check git repo status for current working directory using shared GitUtils
        fun checkGitStatus(cwd: String?) {
            menuActions?.isGitRepo?.value = GitUtils.isGitRepo(cwd)
            menuActions?.isGhConfigured?.value = if (menuActions?.isGitRepo?.value == true) {
                GitUtils.isGhRepoConfigured(cwd)
            } else {
                false
            }
        }

        // Initial check
        checkGitStatus(getWorkingDir())

        // Helper to run git command in working directory using shared GitUtils
        val gitCmd: (String) -> Unit = { cmd ->
            writeToTerminal(submitLine(GitUtils.gitCommand(cmd, getWorkingDir())))
        }

        // Helper to run gh command in working directory using shared GitUtils
        val ghCmd: (String) -> Unit = { cmd ->
            writeToTerminal(submitLine(GitUtils.ghCommand(cmd, getWorkingDir())))
        }

        // Get current shell from environment
        val currentShell = System.getenv("SHELL")?.substringAfterLast("/") ?: "bash"
        val shellConfigFile = when (currentShell) {
            "zsh" -> "~/.zshrc"
            "fish" -> "~/.config/fish/config.fish"
            else -> "~/.bashrc"
        }

        menuActions?.apply {
            // AI Assistants - launch the registry entry, or offer to install it first.
            // One id-keyed hook for every CLI: adding an assistant to AIAssistants.BUILTIN is
            // enough for it to appear in and work from the menu.
            onLaunchAssistant = { assistantId ->
                val assistant = AIAssistants.findById(assistantId)
                if (assistant != null) {
                    val config = settings.aiAssistantConfigs[assistantId]
                    val isInstalled = aiState.detector.installationStatus.value[assistantId] ?: false
                    if (isInstalled) {
                        writeToTerminal(aiState.launcher.getLaunchCommand(assistant, config))
                    } else {
                        val resolved = aiState.launcher.resolveInstallCommands(assistant)
                        toolWizardParams = ToolInstallWizardParams(
                            tool = assistant,
                            installCommand = resolved.command,
                            npmCommand = resolved.npmFallback,
                            terminalWriter = writeToTerminal,
                            // Re-run what the user actually asked for once the install finishes —
                            // the full launch line, not the bare binary. `openclaw` alone prints
                            // help instead of starting a session; `openclaw tui` is the agent.
                            commandToRunAfter = aiState.launcher.launchCommandText(assistant, config),
                            clearLine = null  // No line to clear when launched from menu
                        )
                    }
                }
            }
            // Ollama isn't an agent: "launching" it means running a model, or starting the
            // server that the local-model-capable assistants then talk to. Each action offers
            // the install wizard first when Ollama isn't present, same as the assistants.
            fun runOllama(argsOrNull: String?) {
                val ollama = AIAssistants.findById(AIAssistantIds.OLLAMA) ?: return
                val isInstalled = aiState.detector.installationStatus.value[AIAssistantIds.OLLAMA] ?: false
                if (!isInstalled) {
                    val resolved = aiState.launcher.resolveInstallCommands(ollama)
                    toolWizardParams = ToolInstallWizardParams(
                        tool = ollama,
                        installCommand = resolved.command,
                        npmCommand = resolved.npmFallback,
                        terminalWriter = writeToTerminal,
                        // Run the action that was actually clicked, not a bare `ollama` (which just
                        // prints usage). Null args = the interactive "Run a Model…" case, where
                        // there's nothing to auto-run after the install.
                        commandToRunAfter = argsOrNull?.let { "${ollama.command} $it" },
                        clearLine = null
                    )
                    return
                }
                // A null args means "let the user finish the line" — prefill, don't submit.
                writeToTerminal(
                    if (argsOrNull == null) "${ollama.command} run "
                    else submitLine("${ollama.command} $argsOrNull")
                )
            }
            onRunLocalModel = { model -> runOllama(model?.let { "run $it" }) }
            onStartLocalModelServer = { runOllama("serve") }
            onListLocalModels = { runOllama("list") }

            // Git commands (path-aware using GitUtils)
            onGitInit = { writeToTerminal(submitLine("git ${GitUtils.Commands.INIT}")) }
            onGitClone = { writeToTerminal("git ${GitUtils.Commands.CLONE}") }
            onGitStatus = { gitCmd(GitUtils.Commands.STATUS) }
            onGitDiff = { gitCmd(GitUtils.Commands.DIFF) }
            onGitLog = { gitCmd(GitUtils.Commands.LOG) }
            onGitAddAll = { gitCmd(GitUtils.Commands.ADD_ALL) }
            onGitAddPatch = { gitCmd(GitUtils.Commands.ADD_PATCH) }
            onGitReset = { gitCmd(GitUtils.Commands.RESET) }
            onGitCommit = { gitCmd(GitUtils.Commands.COMMIT) }
            onGitCommitAmend = { gitCmd(GitUtils.Commands.COMMIT_AMEND) }
            onGitPush = { gitCmd(GitUtils.Commands.PUSH) }
            onGitPull = { gitCmd(GitUtils.Commands.PULL) }
            onGitFetch = { gitCmd(GitUtils.Commands.FETCH) }
            onGitBranch = { gitCmd(GitUtils.Commands.BRANCH) }
            onGitCheckoutPrev = { gitCmd(GitUtils.Commands.CHECKOUT_PREV) }
            onGitCheckoutNew = {
                // Prefill only: the user still needs to type the new branch name, so no submitLine.
                writeToTerminal(GitUtils.gitCommand(GitUtils.Commands.CHECKOUT_NEW, getWorkingDir()))
            }
            onGitStash = { gitCmd(GitUtils.Commands.STASH) }
            onGitStashPop = { gitCmd(GitUtils.Commands.STASH_POP) }

            // GitHub CLI commands (path-aware using GitUtils)
            onGhAuthStatus = { writeToTerminal(submitLine("gh ${GitUtils.GhCommands.AUTH_STATUS}")) }
            onGhAuthLogin = { writeToTerminal(submitLine("gh ${GitUtils.GhCommands.AUTH_LOGIN}")) }
            onGhSetDefault = { ghCmd(GitUtils.GhCommands.SET_DEFAULT) }
            onGhRepoClone = { writeToTerminal("gh ${GitUtils.GhCommands.REPO_CLONE}") }
            onGhPrList = { ghCmd(GitUtils.GhCommands.PR_LIST) }
            onGhPrStatus = { ghCmd(GitUtils.GhCommands.PR_STATUS) }
            onGhPrCreate = { ghCmd(GitUtils.GhCommands.PR_CREATE) }
            onGhPrView = { ghCmd(GitUtils.GhCommands.PR_VIEW_WEB) }
            onGhIssueList = { ghCmd(GitUtils.GhCommands.ISSUE_LIST) }
            onGhIssueCreate = { ghCmd(GitUtils.GhCommands.ISSUE_CREATE) }
            onGhRepoView = { ghCmd(GitUtils.GhCommands.REPO_VIEW_WEB) }

            // Shell config
            onEditZshrc = { writeToTerminal(submitLine("\${EDITOR:-nano} ~/.zshrc")) }
            onEditBashrc = { writeToTerminal(submitLine("\${EDITOR:-nano} ~/.bashrc")) }
            onEditFishConfig = { writeToTerminal(submitLine("\${EDITOR:-nano} ~/.config/fish/config.fish")) }
            onReloadShellConfig = {
                val sourceCmd = when (currentShell) {
                    "zsh" -> "source ~/.zshrc"
                    "fish" -> "source ~/.config/fish/config.fish"
                    else -> "source ~/.bashrc"
                }
                writeToTerminal(submitLine(sourceCmd))
            }

            // Starship
            onStarshipEditConfig = { writeToTerminal(submitLine("\${EDITOR:-nano} ~/.config/starship.toml")) }
            onStarshipPresets = { writeToTerminal(submitLine("starship preset --list")) }

            // Oh My Zsh
            onOhMyZshUpdate = { writeToTerminal(submitLine("omz update")) }
            onOhMyZshThemes = { writeToTerminal(submitLine("ls ~/.oh-my-zsh/themes/")) }
            onOhMyZshPlugins = { writeToTerminal(submitLine("ls ~/.oh-my-zsh/plugins/")) }

            // Prezto
            onPreztoUpdate = { writeToTerminal(submitLine("cd ~/.zprezto && git pull && git submodule update --init --recursive && cd -")) }
            onPreztoEditConfig = { writeToTerminal(submitLine("\${EDITOR:-nano} ~/.zpreztorc")) }
            onPreztoListThemes = { writeToTerminal(submitLine("ls ~/.zprezto/modules/prompt/functions/ | grep prompt_ | sed 's/prompt_//'")) }
            onPreztoShowModules = { writeToTerminal(submitLine("grep '^\\s*zmodule' ~/.zpreztorc 2>/dev/null || grep \"'\" ~/.zpreztorc | head -20")) }
        }
    }

    // Initialize with one tab on first composition
    // Check for pending tab transfer from another window first
    LaunchedEffect(Unit) {
        if (tabController.tabs.isEmpty()) {
            val pendingTab = WindowManager.pendingTabForNewWindow
            val pendingSplitState = WindowManager.pendingSplitStateForNewWindow
            if (pendingTab != null) {
                // Clear pending state
                WindowManager.pendingTabForNewWindow = null
                WindowManager.pendingSplitStateForNewWindow = null
                // Add the transferred tab
                tabController.createTabFromExistingSession(pendingTab)
                // Restore split state if present
                if (pendingSplitState != null) {
                    splitStates[pendingTab.id] = pendingSplitState
                }
            } else if (daemonMode) {
                // Daemon mode: the daemon owns this window's sessions and the attach bridge populates
                // tabs (auto-opening one if the daemon is empty). Skip the local startup tab so we
                // don't end up with a stray local tab alongside the daemon-hosted ones. Safety: if the
                // bridge never attaches (daemon unreachable), fall back to a local tab after a grace
                // period so the window isn't stuck empty. The grace window must exceed the bridge's own
                // attach window (DaemonBridgeCoordinator waits up to ~15s, event-driven) and
                // ends once the first tab arrives. A socket alone is insufficient: a failed
                // initial shell must still leave a usable local tab with its error state.
                var waited = 0
                while (waited < 16000 && tabController.tabs.isEmpty() &&
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachPendingFor(state) &&
                    // Stop early if the daemon definitively won't serve an attach endpoint this launch
                    // (unreachable / attach server didn't bind) — no point waiting the full grace period.
                    !ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachUnavailable) {
                    kotlinx.coroutines.delay(200); waited += 200
                }
                if (tabController.tabs.isEmpty()) {
                    tabController.createTab(initialCommand = settings.initialCommand.ifEmpty { null })
                }
            } else {
                // Phase 6: restore the saved session (tabs + split layout + cwds) if enabled.
                val restored = if (settings.restoreSessionOnLaunch) {
                    ai.rever.bossterm.compose.session.SessionStore.load()
                } else null
                if (restored != null && restored.tabs.isNotEmpty()) {
                    restored.tabs.forEach { tabSnap ->
                        val firstCwd = ai.rever.bossterm.compose.session.SessionStore.firstLeafCwd(tabSnap.tree)
                        val tab = tabController.createTab(workingDir = firstCwd)
                        val splitState = getOrCreateSplitState(tab)
                        runCatching {
                            ai.rever.bossterm.compose.session.SessionStore.rebuildTree(
                                node = tabSnap.tree,
                                state = splitState,
                                paneId = splitState.focusedPaneId,
                                makeSession = { cwd ->
                                    var sessionRef: TerminalSession? = null
                                    val s = tabController.createSessionForSplit(
                                        workingDir = cwd,
                                        onProcessExit = {
                                            // Close the pane whose shell exited (by identity), not
                                            // whichever pane currently has focus.
                                            if (splitState.isSinglePane) {
                                                val idx = tabController.tabs.indexOfFirst { it.id == tab.id }
                                                if (idx != -1) tabController.closeTab(idx)
                                            } else {
                                                sessionRef?.let { sess ->
                                                    splitState.getAllPanes()
                                                        .find { it.session === sess }
                                                        ?.let { p -> splitState.closePane(p.id) }
                                                }
                                            }
                                        }
                                    )
                                    sessionRef = s
                                    s
                                }
                            )
                        }
                    }
                    tabController.switchToTab(
                        restored.activeTab.coerceIn(0, (tabController.tabs.size - 1).coerceAtLeast(0))
                    )
                } else {
                    // No saved session: create fresh terminal with optional initial command.
                    // Priority: parameter > settings > none
                    val effectiveInitialCommand = initialCommand ?: settings.initialCommand.ifEmpty { null }
                    tabController.createTab(
                        workingDir = workingDirectory,
                        initialCommand = effectiveInitialCommand,
                        onInitialCommandComplete = onInitialCommandComplete
                    )
                }
            }
        }
    }

    // Phase 6: persist session structure on structural change (tab add/close/reorder/switch,
    // and split/ratio changes in the active tab via its rootNode identity).
    val persistedTabOrder = tabController.tabs.map { it.id }
    LaunchedEffect(
        persistedTabOrder,
        tabController.activeTabIndex,
        settings.restoreSessionOnLaunch,
        tabController.activeTab?.let { splitStates[it.id]?.rootNode }
    ) {
        if (settings.restoreSessionOnLaunch && tabController.tabs.isNotEmpty()) {
            ai.rever.bossterm.compose.session.SessionStore.save(
                ai.rever.bossterm.compose.session.SessionStore.capture(
                    tabs = tabController.tabs,
                    splitStateFor = { splitStates[it.id] },
                    activeTab = tabController.activeTabIndex
                )
            )
        }
    }

    // Run AI assistant detection once on startup (for command interception)
    LaunchedEffect(settings.aiAssistantsEnabled) {
        if (settings.aiAssistantsEnabled) {
            aiState.detector.detectAll()
        }
    }

    // Set up AI command interceptors for all tabs (detects typing "claude", "aider", etc.)
    // When an AI command is typed and the assistant is not installed, shows install prompt
    LaunchedEffect(tabController.tabs.map { it.id }, settings.aiAssistantsEnabled) {
        if (!settings.aiAssistantsEnabled) return@LaunchedEffect

        for (tab in tabController.tabs) {
            // Skip if already set up
            if (tab.id in interceptorSetupTracker) continue
            if (tab.aiCommandInterceptor != null) {
                interceptorSetupTracker.add(tab.id)
                continue
            }

            // Create interceptor for this tab
            val interceptor = AICommandInterceptor(
                detector = aiState.detector,
                onInstallConfirm = { assistant, originalCommand, clearLineCallback ->
                    // Show installation wizard directly
                    val terminalWriter: (String) -> Unit = { text ->
                        tab.writeUserInput(normalizeSubmitNewlines(text))
                    }
                    val resolved = aiState.launcher.resolveInstallCommands(assistant)
                    toolWizardParams = ToolInstallWizardParams(
                        tool = assistant,
                        installCommand = resolved.command,
                        npmCommand = resolved.npmFallback,
                        terminalWriter = terminalWriter,
                        commandToRunAfter = originalCommand,
                        clearLine = clearLineCallback
                    )
                }
            )

            // Set callback to clear the command line (send Ctrl+U)
            interceptor.clearLineCallback = {
                tab.writeUserInput("\u0015") // Ctrl+U clears line
            }

            // Register as CommandStateListener to track shell prompt state (OSC 133)
            tab.terminal.addCommandStateListener(interceptor)
            // Track it so TerminalTab.dispose() detaches it from the terminal; otherwise
            // the interceptor stays registered for the terminal's life and pins the AI
            // detector/launcher state after the tab is gone.
            tab.commandStateListeners.add(interceptor)

            // Store reference in tab for ProperTerminal to access
            tab.aiCommandInterceptor = interceptor

            interceptorSetupTracker.add(tab.id)
        }

        // Clean up tracker for closed tabs
        val currentTabIds = tabController.tabs.map { it.id }.toSet()
        interceptorSetupTracker.removeAll { it !in currentTabIds }
    }

    // Cleanup split states when tabs are closed
    // Keep BACKGROUND tabs' grids in step with the window. Only the composed tab's canvas
    // auto-fits (ProperTerminal.onGloballyPositioned), so without this a background shell
    // gets its SIGWINCH only when focused — apps reflow late, and shared viewers watching
    // an unfocused tab see a stale grid. Whenever the ACTIVE tab settles on a new
    // single-pane grid, propagate it to every other LOCAL single-pane tab of this window.
    // Splits re-measure per-pane on focus (their grids depend on ratios); remote mirrors
    // are host-driven and excluded.
    LaunchedEffect(tabController) {
        snapshotFlow {
            val active = tabController.activeTab ?: return@snapshotFlow null
            val ss = splitStates[active.id]
            if (ss != null && ss.getAllPanes().size > 1) null
            else active.id to active.display.termSize.value
        }.collectLatest { sized ->
            val (activeId, size) = sized ?: return@collectLatest
            if (size.columns < 5 || size.rows < 2) return@collectLatest
            // A freshly created (now active) tab reports its unmeasured initial
            // 80x24 grid until its first real layout pass; fanning that — or a
            // transient first measure — out to every background tab thrashes
            // their grids (and anything sized against them mid-blip, e.g. MCP
            // show_image, bakes wrong permanently). Debounce size changes instead
            // of rejecting valid tiny panes by dimension; collectLatest cancels
            // this delay if another layout arrives.
            kotlinx.coroutines.delay(180)
            val settledActive = tabController.activeTab ?: return@collectLatest
            if (settledActive.id != activeId || settledActive.display.termSize.value != size) {
                return@collectLatest
            }
            if (!settledActive.terminal.isUiLayoutReady) return@collectLatest
            tabController.tabs.forEach { t ->
                if (t.id == activeId || t.isRemote) return@forEach
                val ss = splitStates[t.id]
                val session = when {
                    ss == null -> t
                    ss.getAllPanes().size == 1 ->
                        ss.getAllPanes().first().session as? ai.rever.bossterm.compose.tabs.TerminalTab
                    else -> null
                } ?: return@forEach
                if (session.isRemote) return@forEach
                val cur = session.display.termSize.value
                if (cur.columns == size.columns && cur.rows == size.rows) return@forEach
                val engine = session.sessionEngine
                if (engine != null) {
                    engine.resize(size.columns, size.rows)
                } else {
                    runCatching {
                        session.terminal.resize(size, ai.rever.bossterm.terminal.RequestOrigin.User)
                    }
                    launch { runCatching { session.processHandle.value?.resize(size.columns, size.rows) } }
                }
            }
        }
    }

    LaunchedEffect(tabController.tabs.map { it.id }) {
        val currentTabIds = tabController.tabs.map { it.id }.toSet()
        // Find orphaned split states (tabs that were closed)
        val orphanedIds = splitStates.keys.filter { it !in currentTabIds }
        for (tabId in orphanedIds) {
            val splitState = splitStates.remove(tabId) ?: continue
            // Get all processes from split panes before disposing
            val processes = splitState.getAllSessions().mapNotNull { it.processHandle?.value }
            // Kill all processes first, then dispose
            for (process in processes) {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        process.kill()
                    }
                } catch (e: Exception) {
                    println("WARN: Error killing split process: ${e.message}")
                }
            }
            // Now safe to dispose the split state (cancels coroutines, closes channels)
            splitState.dispose()
        }
    }

    // Cleanup when composable is disposed
    // Only dispose internal state - external TabbedTerminalState manages its own lifecycle
    DisposableEffect(tabController) {
        onDispose {
            if (state == null) {
                // Internal state: dispose everything
                splitStates.values.forEach { it.dispose() }
                splitStates.clear()
                tabController.disposeAll()
            }
            // External state: don't dispose - TabbedTerminalState.dispose() handles cleanup
        }
    }

    // Shared MCP attach plumbing — used by both the indicator's right-click
    // context menu and the terminal canvas's right-click menu. Hoisted to
    // TabbedTerminal scope so the in-flight Pending → Done toast state is
    // a single source of truth across both entry points.
    val mcpRunningPort by McpTerminalRegistry.runningPort.collectAsState()
    val mcpScope = rememberCoroutineScope()
    // Popup menu for picking Tab vs Window when starting a share from the status pill.
    val shareScopeMenu = remember { ai.rever.bossterm.compose.features.ContextMenuController() }
    // Popup menu for the MCP status segment (same menu the old MCP pill showed).
    val mcpMenu = remember { ai.rever.bossterm.compose.features.ContextMenuController() }
    val mcpServerLabel = LocalBossTermMcpConfig.current?.displayName ?: "BossTerm"
    // Resolved once here, not at each of the four sites that render it, so the pill, the key prompt
    // it opens and the share windows' Boss Calling panel can never disagree about the name.
    val resolvedCallLabel = ai.rever.bossterm.compose.share.resolveCallLabel(callLabel)
    var attachStatus by remember { mutableStateOf<AttachStatus?>(null) }
    var mcpAttaching by remember { mutableStateOf(false) }
    // Session sharing (issue #276): dialog state + live set of shared tab ids.
    var shareDialog by remember { mutableStateOf<ai.rever.bossterm.compose.share.SessionShareManager.ShareInfo?>(null) }
    // Phase 2: when the daemon hosts sessions, sharing is hosted by the daemon (survives the GUI
    // closing) and uses a separate window driven by DaemonShareClient over the attach socket.
    var daemonShareOpen by remember { mutableStateOf(false) }
    var daemonShareGroupId by remember { mutableStateOf<String?>(null) }
    var daemonShareScope by remember { mutableStateOf(ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.ALL) }
    // Account sign-in (BossConsole Supabase backend) — window opened from the Share menus.
    var showSignInWindow by remember { mutableStateOf(false) }
    var signInFocusTick by remember { mutableStateOf(0) }
    // "Signed in as …" toast for deep-link sign-ins that complete after the window was
    // closed (the manager emits only on interactive verifies, not the startup restore).
    // The collector must NOT block on the dismiss delay — otherwise a second sign-in during
    // the window is dropped (signInEvents is a buffer-of-1 SharedFlow). Auto-dismiss runs in
    // its own effect, keyed on the toast value, so each new toast restarts the timer.
    var signInToast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (ai.rever.bossterm.compose.share.AccountSessionSource.host != null) return@LaunchedEffect
        // Drain a cold-start sign-in (a deep link that launched the app and verified before any
        // window was listening) so its toast isn't lost; then stream live interactive sign-ins.
        ai.rever.bossterm.compose.auth.BossAccountManager.consumePendingSignInToast()?.let { signInToast = it }
        ai.rever.bossterm.compose.auth.BossAccountManager.signInEvents.collect { email ->
            signInToast = email
        }
    }
    LaunchedEffect(signInToast) {
        if (signInToast != null) {
            kotlinx.coroutines.delay(5000)
            signInToast = null
        }
    }
    // "Add remote": connect to another BossTerm's shared session (native client).
    var showAddRemote by remember { mutableStateOf(false) }
    var remoteFilesTarget by remember { mutableStateOf<Pair<ai.rever.bossterm.compose.remote.RemoteSession, Boolean>?>(null) }
    var remoteFilesOpenRequest by remember { mutableStateOf(0) }
    ai.rever.bossterm.compose.remote.files.FileAccessApprovalDialog()
    remoteFilesTarget?.let { (session, upload) ->
        key(session) {
            ai.rever.bossterm.compose.remote.files.RemoteFilesWindow(session, upload, remoteFilesOpenRequest) { remoteFilesTarget = null }
        }
    }
    // Pending "request control?" confirmation: a view-only group's split/new-tab click stores
    // the actual request here; confirming the dialog runs it, dismissing drops it.
    var requestControlPrompt by remember { mutableStateOf<(() -> Unit)?>(null) }
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    val remoteOwnerWindow = androidx.compose.ui.awt.LocalAwtWindow.current
    data class RemoteFitTarget(
        val session: ai.rever.bossterm.compose.remote.RemoteSession,
        val container: ai.rever.bossterm.compose.tabs.TerminalTab,
        val pane: ai.rever.bossterm.compose.tabs.TerminalTab,
        val cols: Int, val rows: Int, val fitCols: Int, val fitRows: Int,
    ) {
        val dismissalKey get() = "${container.id}:${pane.id}:${cols}x${rows}"
    }
    val remoteFitTargets = remember { mutableStateMapOf<String, RemoteFitTarget>() }
    val dismissedRemoteFits = remember { mutableMapOf<String, String>() }
    // Observe the active pane's host AND local grid, replacing one notice per connection.
    LaunchedEffect(tabController) {
        snapshotFlow {
            val active = tabController.activeTab ?: return@snapshotFlow null
            val session = state?.remoteSessions?.sessionForTab(active) ?: return@snapshotFlow null
            if (session.statusState.value !is ai.rever.bossterm.compose.remote.RemoteStatus.Connected) return@snapshotFlow null
            val pane = splitStates[active.id]?.getFocusedSession() as? ai.rever.bossterm.compose.tabs.TerminalTab
                ?: return@snapshotFlow null
            val grid = pane.display.termSize.value
            RemoteFitTarget(session, active, pane, grid.columns, grid.rows, pane.remoteFitCols, pane.remoteFitRows)
        }.collectLatest { target ->
            target ?: return@collectLatest
            kotlinx.coroutines.delay(800)
            if (!ai.rever.bossterm.compose.remote.remoteGridMismatch(target.cols, target.rows, target.fitCols, target.fitRows)) {
                remoteFitTargets.remove(target.session.link)
            } else if (dismissedRemoteFits[target.session.link] != target.dismissalKey) {
                remoteFitTargets[target.session.link] = target
            } else {
                remoteFitTargets.remove(target.session.link)
            }
        }
    }
    // Disconnected sessions/closed tabs cannot leave stale resize actions behind.
    LaunchedEffect(tabController, state) {
        snapshotFlow {
            val sessions = state?.remoteSessions?.sessions.orEmpty().filter {
                it.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Connected
            }.toSet()
            val tabs = tabController.tabs.toSet()
            remoteFitTargets.mapNotNull { (link, target) ->
                val focused = splitStates[target.container.id]?.getFocusedSession()
                if (target.session !in sessions || target.container !in tabs || focused !== target.pane) return@mapNotNull null
                val grid = target.pane.display.termSize.value
                val updated = target.copy(cols = grid.columns, rows = grid.rows,
                    fitCols = target.pane.remoteFitCols, fitRows = target.pane.remoteFitRows)
                if (!ai.rever.bossterm.compose.remote.remoteGridMismatch(updated.cols, updated.rows, updated.fitCols, updated.fitRows)) null
                else link to updated
            }.toMap()
        }.collect { valid ->
            remoteFitTargets.keys.retainAll(valid.keys)
            remoteFitTargets.putAll(valid)
            val links = state?.remoteSessions?.sessions.orEmpty().map { it.link }.toSet()
            dismissedRemoteFits.keys.retainAll(links)
        }
    }
    fun remoteResizeNotice(session: ai.rever.bossterm.compose.remote.RemoteSession): ai.rever.bossterm.compose.remote.RemoteResizeNotice? {
        val target = remoteFitTargets[session.link] ?: return null
        fun paneNow(): ai.rever.bossterm.compose.tabs.TerminalTab? {
            if (session.statusState.value !is ai.rever.bossterm.compose.remote.RemoteStatus.Connected ||
                target.container !in tabController.tabs) return null
            return (splitStates[target.container.id]?.getFocusedSession() as? ai.rever.bossterm.compose.tabs.TerminalTab)
                ?.takeIf { it.id == target.pane.id }
        }
        fun dismiss() {
            dismissedRemoteFits[session.link] = target.dismissalKey
            remoteFitTargets.remove(session.link)
        }
        return ai.rever.bossterm.compose.remote.RemoteResizeNotice(
            paneName = target.container.title.value,
            hostColumns = target.cols, hostRows = target.rows,
            localColumns = target.fitCols, localRows = target.fitRows,
            canResizeHost = session.canControlState.value && session.upstreamFor(target.container.id)?.readOnly != true,
            onFitMyWindow = { paneNow()?.let { fitClientWindowToHost(it, ownerWindow = remoteOwnerWindow); dismiss() } },
            onFitHost = {
                paneNow()?.let { pane ->
                    if (!session.canControlState.value || session.upstreamFor(target.container.id)?.readOnly == true) session.requestControlFor(target.container.id)
                    else if (pane.remoteFitCols >= 2 && pane.remoteFitRows >= 2) {
                        session.resizeHost(target.container.id, pane.remoteFitCols, pane.remoteFitRows)
                        dismiss()
                    }
                }
            },
            onDismiss = ::dismiss,
        )
    }
    // Bumped every time the share window is opened/reopened; ShareWindow brings its OS
    // window to the front when this changes, so clicking the share button while a share
    // window is already open raises that window instead of leaving it behind.
    var shareFocusTick by remember { mutableStateOf(0) }
    val sharedTabIds by ai.rever.bossterm.compose.share.SessionShareManager.sharedTabIds.collectAsState()
    // Daemon-hosted shares (Phase 2): the sharing indicator must reflect these too — in daemon mode
    // the in-process SessionShareManager.sharedTabIds is always empty, so the pill never lit up.
    val daemonShareState by ai.rever.bossterm.compose.daemon.DaemonShareClient.state.collectAsState()
    // Devices awaiting host approval to connect (issue #276) — drives the approval toast
    // and the share dialog's pending list.
    val pendingShareRequests by ai.rever.bossterm.compose.share.SessionShareManager.pendingRequests.collectAsState()
    // Remote-access exposure (Tailscale/Cloudflare) resolves asynchronously (off the UI
    // thread), so a share dialog opens with the LAN URL first; when the public link becomes
    // available (or is torn down), rebuild the open dialog so it shows the current best URL.
    val shareRemoteUrl by ai.rever.bossterm.compose.share.SessionShareManager.remoteUrlFlow.collectAsState()
    val shareLinkRevision by ai.rever.bossterm.compose.share.SessionShareManager.shareLinkRevision.collectAsState()
    LaunchedEffect(shareRemoteUrl, shareLinkRevision) {
        val info = shareDialog ?: return@LaunchedEffect
        ai.rever.bossterm.compose.share.SessionShareManager.infoFor(info.tabId)?.let { shareDialog = it }
    }
    // Show (and focus) the share window for [info]. No-op when info is null.
    fun openShareWindow(info: ai.rever.bossterm.compose.share.SessionShareManager.ShareInfo?) {
        if (info == null) return
        shareDialog = info
        shareFocusTick++
    }
    // Start (or reopen) a share for a tab. TAB = this tab + its splits; WINDOW = all tabs.
    // First use auto-enables the feature; the server binds on demand.
    fun startShare(tabId: String, scope: ai.rever.bossterm.compose.share.ShareScope) {
        val daemonGroupId = if (daemonMode) ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.groupIdForTab(tabId, state) else null
        if (daemonGroupId != null && ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachedTo(state)) {
            // A tab share follows the daemon group's live leaves, including later splits.
            val groupId = if (scope == ai.rever.bossterm.compose.share.ShareScope.TAB) daemonGroupId else null
            val kind = if (groupId != null) ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.GROUP
                       else ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.ALL
            // Parity with the non-daemon path: first share turns the feature on (the daemon reads
            // this setting live and the menu reflects it).
            if (!settings.sessionSharingEnabled) {
                SettingsManager.instance.updateSetting { copy(sessionSharingEnabled = true) }
            }
            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.startShare(state, kind, groupId)
            daemonShareGroupId = daemonGroupId
            daemonShareScope = kind
            daemonShareOpen = true
            shareFocusTick++
            return
        }
        if (sharedTabIds.contains(tabId)) {
            openShareWindow(ai.rever.bossterm.compose.share.SessionShareManager.infoFor(tabId))
            return
        }
        if (!settings.sessionSharingEnabled) {
            SettingsManager.instance.updateSetting { copy(sessionSharingEnabled = true) }
        }
        mcpScope.launch {
            val info = ai.rever.bossterm.compose.share.SessionShareManager.share(tabId, scope)
            openShareWindow(info)
        }
    }
    // Split the active tab's focused pane (used by the left bar's split buttons). Mirrors
    // the per-tab onSplit handlers so panes auto-close on shell exit.
    fun splitActiveTab(orientation: SplitOrientation) {
        val activeTab = tabController.activeTab ?: return
        val splitState = getOrCreateSplitState(activeTab)
        // Daemon-mirrored pane: route the split through the daemon instead of spawning a local
        // PTY. Fire-and-forget — no optimistic local splice, the real pane arrives via the next
        // GroupList (mirrors today's async requestNewTab contract). A plain local pane is
        // completely unaffected and keeps today's behavior below.
        val focusedSession = splitState.getFocusedSession()
        val parentId = daemonPaneId(focusedSession)
        if (parentId != null) {
            val cwd = if (settings.splitInheritWorkingDirectory) focusedSession?.workingDirectory?.value else null
            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.splitPane(
                parentId,
                if (orientation == SplitOrientation.HORIZONTAL) "h" else "v",
                cwd,
            )
            return
        }
        val workingDir = if (settings.splitInheritWorkingDirectory) {
            val s = splitState.getFocusedSession()
            s?.workingDirectory?.value ?: s?.processHandle?.value?.getWorkingDirectory()
        } else null
        var newSessionRef: TerminalSession? = null
        val newSession = tabController.createSessionForSplit(
            workingDir = workingDir,
            onProcessExit = {
                if (splitState.isSinglePane) {
                    val idx = tabController.tabs.indexOfFirst { it.id == activeTab.id }
                    if (idx != -1) tabController.closeTab(idx)
                } else {
                    newSessionRef?.let { session ->
                        splitState.getAllPanes().find { it.session === session }?.let { p -> splitState.closePane(p.id) }
                    }
                }
            }
        )
        newSessionRef = newSession
        splitState.splitFocusedPane(orientation, newSession, settings.splitDefaultRatio)
    }
    // Auto-dismiss the Done toast a few seconds after it appears, AND clear
    // any stale state if the MCP server unbinds — so the toast doesn't pop
    // back unexpectedly after a brief MCP off-then-on cycle.
    LaunchedEffect(attachStatus, mcpRunningPort) {
        if (mcpRunningPort == null) {
            attachStatus = null
            return@LaunchedEffect
        }
        val s = attachStatus
        if (s is AttachStatus.Done) {
            kotlinx.coroutines.delay(5000)
            if (attachStatus === s) attachStatus = null
        }
    }
    val mcpServerName = LocalBossTermMcpConfig.current?.serverName ?: "bossterm"
    // Sign In appears only in standalone BossTerm: inside an embedder (e.g. BossConsole's
    // terminal-tab plugin, which has its own account + owns the boss:// scheme) it's hidden.
    val signInVisible = mcpServerName == "bossterm"
    // Once signed in, the menu item becomes an account row showing the email instead of
    // "Sign In…" (clicking still opens the window, which then offers "Sign out"). The account
    // glyph is drawn as a Swing Icon in ContextMenuController — NOT an emoji in the label,
    // which corrupts AWT menu text metrics.
    val accountState by ai.rever.bossterm.compose.share.AccountSessionSource.state.collectAsState()
    val signInLabel = (accountState as? ai.rever.bossterm.compose.auth.BossAccountManager.AccountState.SignedIn)
        ?.email ?: "Sign In…"
    val openSignIn: () -> Unit = { showSignInWindow = true; signInFocusTick++ }
    val fireMcpAttach: (McpAttachTarget) -> Unit = { target ->
        // De-dupe: ignore clicks while an attach is in flight from any
        // right-click entry point. The Settings panel maintains its own
        // independent guard.
        if (!mcpAttaching) {
            val port = McpTerminalRegistry.runningPort.value
            if (port != null) {
                mcpAttaching = true
                attachStatus = AttachStatus.Pending(target)
                mcpScope.launch {
                    try {
                        val result = McpCliAttacher.attach(target, mcpServerName, port)
                        if (result is McpAttachResult.Success) {
                            McpTerminalRegistry.markAttached(target)
                        }
                        attachStatus = AttachStatus.Done(result)
                    } finally {
                        mcpAttaching = false
                    }
                }
            }
        }
    }

    // Tab UI layout with focus overlay support.
    // Computed once so the MCP overlay below can offset itself clear of the
    // tab bar (which occupies the same top-right corner as the "+" button).
    val tabBarVisible = tabController.tabs.size > 1 || settings.alwaysShowTabBar
    val showMcpStatus = settings.mcpShowStatusIndicator
    val showSharingStatus = settings.sessionSharingShowIndicator
    // In-app voice call: the pill sits beside Sharing and drives the one call this app can
    // have; the strip below it appears while that call is up. Its wording is the embedder's
    // (the `callLabel` parameter) — "Call BossTerm" standalone.
    //
    // Subscribed as a DERIVED, distinct-until-changed flow rather than the raw call state: this
    // lambda owns the terminal rendering path, and the call state carries fields that change
    // several times a second while a call is up. Only segment transitions belong here — the
    // level meter collects its own flow inside HostCallBar.
    // The settings flow is IN the combine rather than a remember() key: keyed on the toggles, the
    // whole flow was rebuilt whenever either changed, and collectAsState's initial value flashed
    // the segment to Hidden for a frame — a pill that blinks mid-call because someone opened
    // Settings. With no keys the subscription outlives every toggle change.
    val callSegment by remember {
        combine(
            HostVoiceCall.state,
            VoiceAgentStorage.keyPresentFlow,
            SettingsManager.instance.settings,
        ) { call, keyPresent, live ->
            call.segmentState(
                featureEnabled = live.voiceCallEnabled,
                indicatorEnabled = live.voiceShowStatusIndicator,
                keyPresent = keyPresent,
            )
        }
            .distinctUntilChanged()
    }.collectAsState(CallSegmentState.Hidden)
    // Platform-independent: the "a viewer started a call" notification does nothing off macOS,
    // and the Call pill only ever reflects THIS host's own call.
    val remoteVoiceCalls by RemoteVoiceCalls.active.collectAsState()
    var voiceKeyPrompt by remember { mutableStateOf(false) }
    // The active tab's remote session while it's still view-only — drives the read-only
    // pill, stacked in this same column so it sits BELOW the MCP/Sharing pills.
    val activeRemoteSession = tabController.activeTab?.let { t -> state?.remoteSessions?.sessionForTab(t) }
    val viewOnlyRemote = activeRemoteSession?.takeIf { !it.canControlState.value }
    // Even with control of the host, the active tab may mirror an upstream the HOST itself
    // can't type into (A shared view-only to B, B shared to us) — input dies at the host.
    // Informational pill only: control must be requested by the host from the origin.
    val upstreamReadOnly = if (viewOnlyRemote == null) {
        activeRemoteSession?.let { s ->
            s.upstreamRev.value // subscribe: re-evaluate when upstream info changes
            tabController.activeTab?.id?.let { id -> s.upstreamFor(id)?.takeIf { it.readOnly } }
        }
    } else null
    val statusStripContent: @Composable () -> Unit = {
        ai.rever.bossterm.compose.share.StatusStrip(
            showMcp = showMcpStatus,
            mcpOn = mcpRunningPort != null,
            onMcpClick = {
                // Same context menu the standalone MCP pill showed: Attach ▸,
                // <server> MCP Settings…, Turn on/off.
                mcpMenu.showMenu(0f, 0f, ai.rever.bossterm.compose.mcp.buildIndicatorMenuItems(
                    attached = McpTerminalRegistry.attachedTargets.value,
                    isRunning = mcpRunningPort != null,
                    isUserEnabled = settings.mcpEnabled,
                    serverLabel = mcpServerLabel,
                    onAttachRequest = fireMcpAttach,
                    onShowSettings = onShowMcpSettings,
                    onTurnOffRequest = { SettingsManager.instance.updateSetting { copy(mcpEnabled = false) } },
                    onTurnOnRequest = { SettingsManager.instance.updateSetting { copy(mcpEnabled = true) } },
                ))
            },
            showSharing = showSharingStatus,
            remoteCalls = remoteVoiceCalls,
            // Count in-process shares AND daemon-hosted shares (one is always empty depending
            // on mode), so the pill lights whenever anything is actually being shared.
            sharingCount = sharedTabIds.size + daemonShareState.shares.size,
            onSharingClick = {
                // Reopen the dialog if something is shared; else offer Tab vs Window.
                val sharedId = sharedTabIds.firstOrNull { tabController.tabs.any { t -> t.id == it } }
                    ?: sharedTabIds.firstOrNull()
                if (daemonMode && daemonShareState.shares.isNotEmpty()) {
                    // Daemon-hosted share active → reopen the daemon share dialog.
                    daemonShareOpen = true
                    daemonShareGroupId = tabController.activeTab?.let { ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.groupIdForTab(it.id, state) }
                    daemonShareScope = if (daemonShareState.shares.any { it.scope == ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.GROUP && it.groupId == daemonShareGroupId })
                        ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.GROUP else ai.rever.bossterm.compose.daemon.DaemonAttachProtocol.ShareScopeKind.ALL
                    shareFocusTick++
                } else if (sharedId != null) {
                    openShareWindow(ai.rever.bossterm.compose.share.SessionShareManager.infoFor(sharedId))
                } else {
                    tabController.activeTab?.let { active ->
                        shareScopeMenu.showMenu(0f, 0f, listOf(
                            ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
                                id = "share_this_tab", label = "Share This Tab", enabled = true,
                                action = { startShare(active.id, ai.rever.bossterm.compose.share.ShareScope.TAB) }
                            ),
                            ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
                                id = "share_window", label = "Share Whole Window", enabled = true,
                                action = { startShare(active.id, ai.rever.bossterm.compose.share.ShareScope.WINDOW) }
                            ),
                            ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
                                id = "share_all", label = "Share All Windows", enabled = true,
                                action = { startShare(active.id, ai.rever.bossterm.compose.share.ShareScope.ALL) }
                            ),
                        ) + (if (signInVisible) listOf(
                            ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
                                id = "sign_in", label = signInLabel, enabled = true,
                                action = openSignIn
                            )
                        ) else emptyList()))
                    }
                }
            },
            call = callSegment,
            callLabel = resolvedCallLabel,
            onCallClick = {
                // One click is the whole interaction: ask for a key if there isn't one,
                // start when idle, end when live, clear a failure when it failed.
                when (callSegment) {
                    CallSegmentState.NeedsKey ->
                        voiceKeyPrompt = true
                    CallSegmentState.Failed ->
                        HostVoiceCall.dismissError()
                    CallSegmentState.Connecting,
                    CallSegmentState.Live,
                    CallSegmentState.Speaking,
                    CallSegmentState.Working ->
                        HostVoiceCall.end()
                    else -> HostVoiceCall.start(voiceToolSource)
                }
            },
        )
    }
    var resizingSidebarWidth by remember { mutableStateOf<Float?>(null) }
    val sidebarResizePreviewCallback by rememberUpdatedState(onSidebarResizePreview)
    LaunchedEffect(resizingSidebarWidth) {
        sidebarResizePreviewCallback?.invoke(resizingSidebarWidth)
    }
    DisposableEffect(Unit) {
        onDispose { sidebarResizePreviewCallback?.invoke(null) }
    }
    var windowHeaderHeightPx by remember { mutableStateOf(0) }
    val headerDensity = androidx.compose.ui.platform.LocalDensity.current
    // The tab hover card blurs whatever this window shows behind it (terminal, bars); it
    // reports its screen bounds here and the root repaints that region blurred.
    val hoverCardBackdrop = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    CompositionLocalProvider(ai.rever.bossterm.compose.window.LocalHoverCardBackdrop provides hoverCardBackdrop) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().hoverCardBackdropBlur(hoverCardBackdrop.value)) {
        Column(Modifier.fillMaxWidth().zIndex(1f).onSizeChanged { windowHeaderHeightPx = it.height }) {
        headerContent?.invoke(statusStripContent) {
            ai.rever.bossterm.compose.window.TitleBarActions(
                onNewTab = { requestNewTab() },
                onSplitVertical = { splitActiveTab(SplitOrientation.VERTICAL) },
                onSplitHorizontal = { splitActiveTab(SplitOrientation.HORIZONTAL) },
                onAddRemote = { showAddRemote = true },
                onSettings = onShowSettings
            )
        }
        }
        val headerOverlap = if (settings.tabBarPosition == "left" && !settings.tabBarCollapsed &&
            (settings.alwaysShowTabBar || tabController.tabs.size > 1) &&
            maxWidth >= ai.rever.bossterm.compose.tabs.TabBarAutoCollapseWidth) sidebarHeaderOverlapPx else 0
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(top = with(headerDensity) {
            (windowHeaderHeightPx - headerOverlap).coerceAtLeast(0).toDp()
        })) {
        val tabBarOnLeft = settings.tabBarPosition == "left"
        // collapsed renders the left bar as the slim icon rail; onToggleCollapse backs the
        // chevron. `drawer` is non-null only for the overlay drawer instance.
        val tabBarComposable: @Composable (
            collapsed: Boolean,
            onToggleCollapse: () -> Unit,
            drawer: SidebarDrawerHooks?
        ) -> Unit = { collapsed, onToggleCollapse, drawer ->
            // Tab bar (show when multiple tabs or alwaysShowTabBar is set).
            if (tabBarVisible) {
            val summaryMode = settings.tabBarSummaryMode
            val rm = state?.remoteSessions
            val tabBarClipboard = androidx.compose.ui.platform.LocalClipboardManager.current

            // Read once per bar composition, not once per chip.
            val userHome = remember { System.getProperty("user.home")?.trimEnd('/') }
            // link → display host, for the one label branch that has to parse a URI.
            val remoteLinkHosts = remember { mutableMapOf<String, String>() }

            // Resolve the per-tab accent color: a manual color (Color ▸ menu) always
            // wins; otherwise, when color-by-directory is on, derive a stable accent
            // from the session's cwd. Reads MutableState so the bar recomposes live.
            //
            // [remote] is passed in rather than looked up: it is an O(sessions) scan over
            // `ownsMirror`, this runs for every chip on every recomposition of the bar, and the
            // tooltip's host label needs the same answer.
            fun colorHexFor(
                session: TerminalSession,
                remote: ai.rever.bossterm.compose.remote.RemoteSession?
            ): String? {
                if (session.isRemote) {
                    // Group accent (set via the remote box header's right-click) wins; the
                    // default cyan marks mirrored remote tabs.
                    return remote?.accent?.value ?: "0xFF4FC3F7"
                }
                session.tabColor.value?.let { return it }
                if (settings.tabColorByDirectory) {
                    val cwd = session.workingDirectory.value
                    if (!cwd.isNullOrBlank()) {
                        val idx = Math.floorMod(cwd.hashCode(), ai.rever.bossterm.compose.tabs.TAB_COLOR_PRESETS.size)
                        return ai.rever.bossterm.compose.tabs.TAB_COLOR_PRESETS[idx].second
                    }
                }
                return null
            }

            // Abbreviate a working directory for the chip's second line (Warp-style):
            // collapse long paths to "~/…/parent/dir". At home the title is already "~", so the
            // second line would collapse to "~" too and get hidden (== title) — instead show the
            // full home path there, matching the web viewer (its second line is never blank/"~").
            fun abbreviateCwd(path: String?): String? {
                if (path.isNullOrBlank()) return null
                val clean = path.trimEnd('/').ifEmpty { "/" }
                val withTilde = ai.rever.bossterm.compose.tabs.tildePath(path, userHome) ?: return null
                val parts = withTilde.split('/').filter { it.isNotEmpty() }
                return when {
                    withTilde == "~" -> clean // home: show the real path (the "~" title carries the tilde)
                    withTilde == "/" -> "/"
                    parts.size <= 2 -> withTilde
                    withTilde.startsWith("~") -> "~/…/" + parts.takeLast(2).joinToString("/")
                    else -> "/…/" + parts.takeLast(2).joinToString("/")
                }
            }

            // The same path with the home prefix folded to "~" but nothing elided — the
            // hover tooltip's job is to show what abbreviateCwd() had to drop. A mirrored
            // pane's cwd is the HOST's, so the local home is not folded into it.
            fun fullCwd(path: String?, remote: ai.rever.bossterm.compose.remote.RemoteSession?): String? =
                ai.rever.bossterm.compose.tabs.tildePath(path, if (remote != null) null else userHome)

            // Tooltip-only: which remote a mirrored chip belongs to. Same label precedence as
            // the remote box header, so the box and the chip name the host identically.
            fun hostLabelFor(remote: ai.rever.bossterm.compose.remote.RemoteSession?): String? {
                if (remote == null) return null
                return remote.customName.value
                    ?: remote.hostName.value
                    // Last resort, and the only expensive branch — memoised, since a live
                    // session's link never changes but this is read on every recomposition.
                    ?: remoteLinkHosts.getOrPut(remote.link) {
                        runCatching { java.net.URI(remote.link).host ?: remote.link }
                            .getOrDefault(remote.link)
                    }
            }

            // Tooltip-only: state worth calling out. Connected is the norm and says nothing;
            // the rest is why a chip looks idle or empty.
            fun statusLabelFor(session: TerminalSession): String? =
                when (val st = session.connectionState.value) {
                    is ConnectionState.Initializing, is ConnectionState.Connecting -> "starting…"
                    is ConnectionState.Error -> "error: ${st.message}"
                    else -> null
                }

            // Resolve the session a chip refers to: a split pane by id, or the tab
            // itself for the synthetic tab-level chip (summary mode / not-yet-split).
            fun sessionFor(tabIndex: Int, paneId: String): TerminalSession? {
                val tab = tabController.tabs.getOrNull(tabIndex) ?: return null
                return splitStates[tab.id]?.getAllPanes()?.firstOrNull { it.id == paneId }?.session ?: tab
            }

            // Raw screen text behind the tooltip's scrollback preview. Called only while a
            // tooltip is on screen, so the buffer lock is taken on hover and nowhere else.
            //
            // The visible screen, not the history: its bottom rows ARE the most recent output,
            // and the history-inclusive read (createSnapshot, what read_scrollback uses) copies
            // every scrollback line — thousands of them — which is not a hover's price to pay.
            fun screenTextFor(tabIndex: Int, paneId: String): String? {
                val session = sessionFor(tabIndex, paneId) ?: return null
                return try {
                    session.textBuffer.getScreenLines()
                } catch (e: IndexOutOfBoundsException) {
                    // The plausible throw: line-storage index churn against a concurrent
                    // resize. Caught (a hover must not take the app down) but not swallowed —
                    // if it ever becomes systematic, a silently preview-less tooltip would be
                    // the only symptom.
                    tabBarLog.debug("Tooltip preview read failed for pane {}: {}", paneId, e.toString())
                    null
                }
            }

            // Each tab contributes a group of pane-chips (one chip per split pane).
            // In summary mode (or before a tab is split) a single chip represents the
            // whole tab, labeled with the tab's title.
            val tabGroupsWithTab = tabController.tabs.mapIndexed { index, tab ->
                val st = splitStates[tab.id]
                val panes = if (st != null && !summaryMode) {
                    st.getAllPanes().map { p ->
                        val terminalPane = p.session as? ai.rever.bossterm.compose.tabs.TerminalTab
                        val paneRemote = if (p.session.isRemote) rm?.sessionForMirror(p.session) else null
                        ai.rever.bossterm.compose.tabs.TabBarPane(
                            p.id, p.session.title.value, colorHexFor(p.session, paneRemote),
                            subtitle = abbreviateCwd(p.session.workingDirectory.value),
                            branch = terminalPane?.gitBranch?.value,
                            isGitRepo = if (terminalPane == null) false else terminalPane.isGitRepo.value,
                            fullPath = fullCwd(p.session.workingDirectory.value, paneRemote),
                            hostLabel = hostLabelFor(paneRemote),
                            statusLabel = statusLabelFor(p.session),
                            hasCustomTitle = p.session.customTitle.value != null
                        )
                    }
                } else {
                    val tabRemote = if (tab.isRemote) rm?.sessionForMirror(tab) else null
                    listOf(ai.rever.bossterm.compose.tabs.TabBarPane(
                        tab.id, tab.title.value, colorHexFor(tab, tabRemote),
                        subtitle = abbreviateCwd(tab.workingDirectory.value),
                        branch = tab.gitBranch.value,
                        isGitRepo = tab.isGitRepo.value,
                        fullPath = fullCwd(tab.workingDirectory.value, tabRemote),
                        hostLabel = hostLabelFor(tabRemote),
                        statusLabel = statusLabelFor(tab),
                        hasCustomTitle = tab.customTitle.value != null
                    ))
                }
                tab to ai.rever.bossterm.compose.tabs.TabBarGroup(index, panes)
            }
            // Partition local tabs from mirrored remote-session tabs: local tabs render as
            // normal chip clusters; each remote session renders as its own boxed group with
            // a link header + footer actions (split / new tab / disconnect) targeting the host.
            val tabGroups = tabGroupsWithTab.filter { rm?.sessionForTab(it.first) == null }.map { it.second }
            val remoteGroups = rm?.sessions.orEmpty().mapNotNull { session ->
                session.upstreamRev.value // subscribe: re-partition when upstream info changes
                val mine = tabGroupsWithTab.filter { rm?.sessionForTab(it.first) === session }
                // The host's own tabs render directly; tabs the host itself mirrors from OTHER
                // sessions nest under a labeled subsection per upstream (read-only flagged).
                val gsWithTab = mine.filter { session.upstreamFor(it.first.id) == null }
                val gs = gsWithTab.map { it.second }
                // A host sharing ALL its windows stamps each tab with its window — section the
                // group's own tabs per window (sub-title rows), like the web viewer's boxes.
                // Only when EVERY own tab is stamped (mixed = an old/partial host → stay flat).
                val windowSections = run {
                    val byWin = gsWithTab.mapNotNull { (t, g) ->
                        session.windowFor(t.id)?.let { w -> Triple(w, t, g) }
                    }
                    if (byWin.size != gsWithTab.size || byWin.isEmpty()) emptyList()
                    else byWin.groupBy { it.first.key }.map { (_, items) ->
                        // Section actions target THIS host window: the active tab when it's in
                        // the section, else its first tab (the host routes by tab id). View-only
                        // routes to the request-control prompt, like the group footer.
                        val secTabs = items.map { it.second }
                        fun secAnchor() = secTabs.firstOrNull { it.id == tabController.activeTab?.id } ?: secTabs.first()
                        fun splitSec(horizontal: Boolean) {
                            if (!session.canControlState.value) {
                                requestControlPrompt = { session.requestControl() }
                                return
                            }
                            val t = secAnchor()
                            val paneId = splitStates[t.id]?.focusedPaneId ?: return
                            session.splitPane(t.id, paneId, horizontal)
                        }
                        ai.rever.bossterm.compose.tabs.RemoteWindowSection(
                            label = items.first().first.name ?: "Window",
                            groups = items.map { it.third },
                            onSplitVertical = { splitSec(horizontal = false) },
                            onSplitHorizontal = { splitSec(horizontal = true) },
                            onNewTab = {
                                if (session.canControlState.value) session.newTabIn(secAnchor().id)
                                else requestControlPrompt = { session.requestControl() }
                            },
                        )
                    }
                }
                val nested = mine
                    .mapNotNull { (t, g) -> session.upstreamFor(t.id)?.let { up -> Triple(up, t, g) } }
                    .groupBy { it.first.key }
                    .map { (_, items) ->
                        val up = items.first().first
                        val nestTabs = items.map { it.second }
                        // Footer actions target the active tab when it's in this nest, else its
                        // first tab; the host relays them to the origin. When the host itself is
                        // view-only on the origin, route to the relayed control request instead
                        // of a silent no-op.
                        fun anchor() = nestTabs.firstOrNull { it.id == tabController.activeTab?.id } ?: nestTabs.first()
                        fun splitNest(horizontal: Boolean) {
                            if (up.readOnly) {
                                requestControlPrompt = { session.requestControlFor(anchor().id) }
                                return
                            }
                            val t = anchor()
                            val paneId = splitStates[t.id]?.focusedPaneId ?: return
                            session.splitPane(t.id, paneId, horizontal)
                        }
                        // The origin itself may share ALL its windows (forwarded by the host as
                        // originWindowId) — section the nest per origin window, like the web
                        // viewer. Only when every tab is stamped; mixed/old hosts stay flat.
                        val nestWindowSections = run {
                            val stamped = items.filter { it.first.window != null }
                            if (stamped.size != items.size || stamped.isEmpty()) emptyList()
                            else stamped.groupBy { it.first.window!!.key }.map { (_, secItems) ->
                                val secTabs = secItems.map { it.second }
                                fun secAnchor() = secTabs.firstOrNull { it.id == tabController.activeTab?.id } ?: secTabs.first()
                                fun splitSec(horizontal: Boolean) {
                                    if (up.readOnly) {
                                        requestControlPrompt = { session.requestControlFor(secAnchor().id) }
                                        return
                                    }
                                    val t = secAnchor()
                                    val paneId = splitStates[t.id]?.focusedPaneId ?: return
                                    session.splitPane(t.id, paneId, horizontal)
                                }
                                ai.rever.bossterm.compose.tabs.RemoteWindowSection(
                                    label = secItems.first().first.window!!.name ?: "Window",
                                    groups = secItems.map { it.third },
                                    onSplitVertical = { splitSec(horizontal = false) },
                                    onSplitHorizontal = { splitSec(horizontal = true) },
                                    onNewTab = {
                                        if (up.readOnly) requestControlPrompt = { session.requestControlFor(secAnchor().id) }
                                        else session.newTabIn(secAnchor().id)
                                    },
                                )
                            }
                        }
                        ai.rever.bossterm.compose.tabs.RemoteNestedGroup(
                            label = up.name ?: "remote",
                            readOnly = up.readOnly,
                            offline = up.offline,
                            groups = items.map { it.third },
                            onSplitVertical = { splitNest(horizontal = false) },
                            onSplitHorizontal = { splitNest(horizontal = true) },
                            onNewTab = {
                                if (up.readOnly) requestControlPrompt = { session.requestControlFor(anchor().id) }
                                else session.newTabIn(anchor().id)
                            },
                            onClose = { session.disconnectUpstream(nestTabs.first().id) },
                            onRequestControl = { session.requestControlFor(anchor().id) },
                            windowSections = nestWindowSections,
                        )
                    }
                ai.rever.bossterm.compose.tabs.RemoteTabGroup(
                    id = session.link,
                    // Group label precedence: local rename → the host's session name (its
                    // username by default) → the link's host.
                    header = ai.rever.bossterm.compose.remote.remoteConnectionName(session.customName.value, session.hostName.value, session.link),
                    colorHex = session.accent.value,
                    groups = gs,
                    canControl = session.canControlState.value && session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Connected,
                    actionsAvailable = session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Connected && (gs.isNotEmpty() || nested.isNotEmpty()),
                    statusLabel = ai.rever.bossterm.compose.remote.remoteConnectionStatus(session.statusState.value, gs.isNotEmpty() || nested.isNotEmpty()),
                    statusConnected = session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Connected,
                    statusError = session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Failed ||
                        session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Denied,
                    connectionMessage = when (val status = session.statusState.value) {
                        is ai.rever.bossterm.compose.remote.RemoteStatus.Failed -> "Tabs are frozen. ${status.message}"
                        is ai.rever.bossterm.compose.remote.RemoteStatus.Denied -> status.reason
                        else -> null
                    },
                    onReconnect = if (ai.rever.bossterm.compose.remote.canReconnectRemote(session.statusState.value)) ({ session.reconnect() }) else null,
                    resizeNotice = remoteResizeNotice(session),
                    // View-only: split/new-tab first confirm via the request-control dialog
                    // (confirming sends the request; the host shows its approval toast).
                    onSplitVertical = {
                        if (session.canControlState.value) session.splitFocused(horizontal = false)
                        else requestControlPrompt = { session.requestControl() }
                    },
                    onSplitHorizontal = {
                        if (session.canControlState.value) session.splitFocused(horizontal = true)
                        else requestControlPrompt = { session.requestControl() }
                    },
                    onNewTab = {
                        if (session.canControlState.value) session.newRemoteTab()
                        else requestControlPrompt = { session.requestControl() }
                    },
                    onDisconnect = { rm?.disconnect(session) },
                    filesAvailable = session.filesAvailable.value && session.statusState.value is ai.rever.bossterm.compose.remote.RemoteStatus.Connected,
                    onBrowseFiles = { remoteFilesTarget = session to false; remoteFilesOpenRequest++ },
                    onUploadFiles = { remoteFilesTarget = session to true; remoteFilesOpenRequest++ },
                    onChipSplit = { tabIndex, paneId, horizontal ->
                        tabController.tabs.getOrNull(tabIndex)?.let { session.splitPane(it.id, paneId, horizontal) }
                    },
                    onChipLaunchAI = { tabIndex, paneId, assistantId ->
                        tabController.tabs.getOrNull(tabIndex)?.let { session.launchAI(it.id, paneId, assistantId) }
                    },
                    // Local group customization (box header right-click): blank name reverts
                    // to the link's host; null color reverts to the default remote cyan.
                    onRename = { session.customName.value = it.trim().ifBlank { null } },
                    onSetColor = { hex -> session.accent.value = hex },
                    // The same share link this group mirrors, in the web viewer.
                    onOpenInBrowser = { HyperlinkDetector.openUrl(session.link) },
                    onCopyLink = { tabBarClipboard.setText(androidx.compose.ui.text.AnnotatedString(session.link)) },
                    onRequestControl = { session.requestControl() },
                    nested = nested,
                    windowSections = windowSections,
                    // This remote's MCP — pill in the group header; click opens its toggle/attach
                    // menu (control-gated, else the view-only request-control prompt).
                    mcpShown = session.mcpStatus.value != null,
                    mcpRunning = session.mcpStatus.value?.running == true,
                    onMcpClick = {
                        session.mcpStatus.value?.let { st ->
                            mcpMenu.showMenu(0f, 0f, remoteMcpMenuItems(session, st) {
                                requestControlPrompt = { session.requestControl() }
                            })
                        }
                    },
                )
            }
            // In summary mode the active tab's single chip carries the tab id; match it
            // so it highlights. Otherwise highlight the focused split pane.
            val focusedPaneId = if (summaryMode) tabController.activeTabId
                                else tabController.activeTab?.let { splitStates[it.id]?.focusedPaneId }
            TabBar(
                groups = tabGroups,
                remoteGroups = remoteGroups,
                activeTabIndex = tabController.activeTabIndex,
                focusedPaneId = focusedPaneId,
                onPaneSelected = { tabIndex, paneId ->
                    tabController.switchToTab(tabIndex)
                    tabController.tabs.getOrNull(tabIndex)?.let { t -> splitStates[t.id]?.setFocusedPane(paneId) }
                },
                onTabReordered = { fromIndex, toIndex ->
                    tabController.moveTabWithinIndices(
                        fromIndex = fromIndex,
                        toIndex = toIndex,
                        movableIndices = tabGroups.map { it.tabIndex }
                    )
                },
                onPaneClosed = { tabIndex, paneId ->
                    val t = tabController.tabs.getOrNull(tabIndex)
                    if (t != null) {
                        val session = rm?.sessionForTab(t)
                        if (session != null) {
                            // Remote: structure is host-driven. Route the close to the host
                            // (control only) — the resulting Layout removes it locally. Never
                            // dispose a mirror locally (the next Layout would resurrect it).
                            session.closeFromChip(t.id, paneId)
                        } else {
                            val st = splitStates[t.id]
                            val daemonId = daemonPaneId(st?.getAllPanes()?.firstOrNull { it.id == paneId }?.session)
                            // paneId == t.id is a synthetic tab-level chip (summary / single
                            // pane) — close the whole tab. Real split panes close just the pane.
                            if (st == null || st.isSinglePane || paneId == t.id) tabController.closeTab(tabIndex)
                            else if (daemonId != null) ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.closePane(daemonId)
                            else st.closePane(paneId)
                        }
                    }
                },
                onNewTab = { requestNewTab() },
                onNewTabAtCurrentPath = { tabIndex, paneId ->
                    sessionFor(tabIndex, paneId)?.workingDirectory?.value?.let { cwd ->
                        val openedInDaemon = daemonMode &&
                            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachedTo(state) &&
                            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.openSession(cwd, state)
                        if (!openedInDaemon) {
                            tabController.createTab(
                                workingDir = cwd,
                                initialCommand = settings.initialCommand.ifEmpty { null }
                            )
                        }
                    }
                },
                onTabMoveToNewWindow = { index ->
                    val tab = tabController.tabs.getOrNull(index) ?: return@TabBar
                    if (ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.groupIdForTab(tab.id, state) != null) return@TabBar
                    val splitState = splitStates.remove(tab.id)
                    val extractedTab = tabController.extractTab(index) ?: return@TabBar
                    WindowManager.createWindowWithTab(extractedTab, splitState)
                },
                onRename = { tabIndex, paneId, newTitle ->
                    val t = tabController.tabs.getOrNull(tabIndex)
                    val remote = t?.let { rm?.sessionForTab(it) }
                    if (remote != null && t != null) {
                        // Remote chip: route to the host; the resulting Layout reflects the new
                        // title locally (don't mutate the mirror's title directly).
                        remote.renameTab(t.id, paneId, newTitle.trim())
                    } else sessionFor(tabIndex, paneId)?.let { session ->
                        val trimmed = newTitle.trim()
                        if (trimmed.isBlank()) {
                            // Clear the custom title; wireCwdTitle reverts it to the cwd.
                            session.customTitle.value = null
                        } else {
                            session.customTitle.value = trimmed
                            session.title.value = trimmed
                        }
                    }
                },
                onSetColor = { tabIndex, paneId, hex ->
                    val t = tabController.tabs.getOrNull(tabIndex)
                    val remote = t?.let { rm?.sessionForTab(it) }
                    if (remote != null && t != null) remote.setTabColor(t.id, paneId, hex)
                    else sessionFor(tabIndex, paneId)?.let { it.tabColor.value = hex }
                },
                onCloseOthers = { index ->
                    val t = tabController.tabs.getOrNull(index)
                    val remote = t?.let { rm?.sessionForTab(it) }
                    if (remote != null && t != null) remote.closeOtherTabs(t.id)
                    else tabController.closeOtherTabs(index)
                },
                onCloseBelow = { index ->
                    val t = tabController.tabs.getOrNull(index)
                    val remote = t?.let { rm?.sessionForTab(it) }
                    if (remote != null && t != null) remote.closeTabsBelow(t.id)
                    else tabController.closeTabsBelow(index)
                },
                onDuplicate = { index ->
                    val t = tabController.tabs.getOrNull(index)
                    val remote = t?.let { rm?.sessionForTab(it) }
                    if (remote != null && t != null) remote.duplicateTab(t.id)
                    else {
                        val wd = t?.workingDirectory?.value
                        if (!(daemonMode && ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachedTo(state) &&
                            ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.openSession(wd, state))) {
                            tabController.createTab(workingDir = wd)
                        }
                    }
                },
                onCreateWorktree = { tabIndex, paneId ->
                    // Target the pane that was right-clicked, even when it is not currently
                    // focused, then leave the path/branch portion for the user to complete.
                    // Like the existing checkout/clone prefill actions, this appends without
                    // clearing existing prompt input and does not submit the command.
                    val tab = tabController.tabs.getOrNull(tabIndex) ?: return@TabBar
                    val session = sessionFor(tabIndex, paneId) ?: return@TabBar
                    tabController.switchToTab(tabIndex)
                    splitStates[tab.id]?.setFocusedPane(paneId)
                    val cwd = session.workingDirectory.value
                    session.writeUserInput(GitUtils.gitCommand("worktree add ", cwd))
                },
                onShareTab = { index ->
                    tabController.tabs.getOrNull(index)?.let { startShare(it.id, ai.rever.bossterm.compose.share.ShareScope.TAB) }
                },
                onShareWindow = { index ->
                    tabController.tabs.getOrNull(index)?.let { startShare(it.id, ai.rever.bossterm.compose.share.ShareScope.WINDOW) }
                },
                onShareAll = { index ->
                    tabController.tabs.getOrNull(index)?.let { startShare(it.id, ai.rever.bossterm.compose.share.ShareScope.ALL) }
                },
                onSignIn = if (signInVisible) openSignIn else null,
                signInLabel = signInLabel,
                onStopShare = { index ->
                    tabController.tabs.getOrNull(index)?.let {
                        ai.rever.bossterm.compose.share.SessionShareManager.unshare(it.id)
                    }
                },
                isSharing = { index -> tabController.tabs.getOrNull(index)?.id in sharedTabIds },
                onSplitVertical = { splitActiveTab(SplitOrientation.VERTICAL) },
                onSplitHorizontal = { splitActiveTab(SplitOrientation.HORIZONTAL) },
                onSettings = onShowSettings,
                onAddRemote = { showAddRemote = true },
                orientation = if (tabBarOnLeft) ai.rever.bossterm.compose.tabs.TabBarOrientation.LEFT
                              else ai.rever.bossterm.compose.tabs.TabBarOrientation.TOP,
                verticalWidth = ai.rever.bossterm.compose.tabs.constrainedSidebarWidth(
                    resizingSidebarWidth ?: settings.tabBarVerticalWidth, maxWidth.value,
                    dragging = resizingSidebarWidth != null).dp,
                collapsed = collapsed,
                onToggleCollapse = if (tabBarOnLeft && !sidebarToggleInHeader) onToggleCollapse else null,
                onPin = if (tabBarOnLeft && !sidebarToggleInHeader) drawer?.onPin else null,
                onTransientInteraction = drawer?.onBusyChange,
                overlaySurface = drawer != null,
                showSessionActions = !sidebarToggleInHeader,
                // Null, not an empty-string provider: the tooltip drops the whole preview
                // section (and its rule) when the setting is off.
                terminalPreview = if (settings.tabHoverPreview) {
                    { tabIndex, paneId ->
                        sessionFor(tabIndex, paneId)?.let { session ->
                            ai.rever.bossterm.compose.tabs.TerminalTabPreview(session, settings)
                        }
                    }
                } else null,
                scrollbackPreview = if (settings.tabHoverPreview) {
                    { tabIndex, paneId -> screenTextFor(tabIndex, paneId) }
                } else {
                    null
                }
            )
            }
        }

        val mainContent: @Composable () -> Unit = {
        // Render active terminal tab with split support
        if (tabController.tabs.isNotEmpty()) {
            val activeTab = tabController.tabs[tabController.activeTabIndex]
            val splitState = getOrCreateSplitState(activeTab)

            // Update the OS window title from the FOCUSED pane's tab title.
            // Re-subscribe when focus moves between split panes so the window title
            // follows the active pane instead of always the root/first pane.
            //
            // Precedence, highest first: a Rename… custom title, then the app's OSC 2 window
            // title, then the tab's own title.
            //
            // OSC 2 alone is not enough - most shells never emit it, which is what left the
            // window showing its initial "BossTerm" while the tab bar beside it tracked the
            // directory. session.title is the resolved fallback every other surface already
            // uses: the cwd label, with an app's OSC 0/1 icon title mirrored in and re-asserted
            // on each fresh prompt. Sharing that source is what keeps the title bar and the tab
            // agreeing whenever nothing more specific has been said.
            //
            // But OSC 2 still wins when an app does set it, because that is what it is FOR
            // (xterm's split: OSC 1 names the tab, OSC 2 names the window) and some apps
            // deliberately give the window a longer string than the tab. TabController clears it
            // at each PROMPT start, so it reverts once the app that set it exits - wherever OSC
            // 133 reaches, which is not inside tmux/screen or without the shell integration.
            LaunchedEffect(activeTab, splitState.focusedPaneId) {
                val focused = splitState.getFocusedSession() ?: activeTab
                snapshotFlow { focused.customTitle.value to focused.title.value }
                    .combine(focused.display.windowTitleFlow) { (custom, tabTitle), windowTitle ->
                        resolveWindowTitle(custom, windowTitle, tabTitle)
                    }
                    // combine re-emits when EITHER side changes, and a rename writes customTitle
                    // and title as two separate snapshot writes. window.title bottoms out in an
                    // AppKit call, so only pass on actual changes.
                    .distinctUntilChanged()
                    .collect { newTitle ->
                        if (newTitle.isNotEmpty()) {
                            onWindowTitleChange(newTitle)
                        }
                    }
            }

            // Daemon-mirrored pane: route split/close through the daemon instead of touching the
            // local PTY/tree directly — same rule as splitActiveTab() above. Returns the daemon
            // session id of the focused pane, or null if this pane isn't (or can't be) daemon-routed.
            fun focusedDaemonPaneId(): String? {
                return daemonPaneId(splitState.getFocusedSession())
            }

            // Split operation handlers
            val onSplitHorizontal: () -> Unit = {
                val daemonParentId = focusedDaemonPaneId()
                if (daemonParentId != null) {
                    // Fire-and-forget — no optimistic local splice, the real pane arrives via the
                    // next GroupList (mirrors today's async requestNewTab contract).
                    val cwd = if (settings.splitInheritWorkingDirectory) splitState.getFocusedSession()?.workingDirectory?.value else null
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.splitPane(daemonParentId, "h", cwd)
                } else {
                // Only inherit working directory if setting is enabled
                val workingDir = if (settings.splitInheritWorkingDirectory) {
                    val session = splitState.getFocusedSession()
                    // First try OSC 7 tracked directory, then fall back to querying process
                    session?.workingDirectory?.value
                        ?: session?.processHandle?.value?.getWorkingDirectory()
                } else null
                var newSessionRef: TerminalSession? = null
                val newSession = tabController.createSessionForSplit(
                    workingDir = workingDir,
                    onProcessExit = {
                        // Auto-close the pane when process exits
                        if (splitState.isSinglePane) {
                            // Last pane - close the tab
                            val tabIndex = tabController.tabs.indexOfFirst { it.id == activeTab.id }
                            if (tabIndex != -1) {
                                tabController.closeTab(tabIndex)
                            }
                        } else {
                            // Close just this pane
                            newSessionRef?.let { session ->
                                splitState.getAllPanes()
                                    .find { it.session === session }
                                    ?.let { pane -> splitState.closePane(pane.id) }
                            }
                        }
                    }
                )
                newSessionRef = newSession
                splitState.splitFocusedPane(SplitOrientation.HORIZONTAL, newSession, settings.splitDefaultRatio)
                }
            }

            val onSplitVertical: () -> Unit = {
                val daemonParentId = focusedDaemonPaneId()
                if (daemonParentId != null) {
                    val cwd = if (settings.splitInheritWorkingDirectory) splitState.getFocusedSession()?.workingDirectory?.value else null
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.splitPane(daemonParentId, "v", cwd)
                } else {
                // Only inherit working directory if setting is enabled
                val workingDir = if (settings.splitInheritWorkingDirectory) {
                    val session = splitState.getFocusedSession()
                    // First try OSC 7 tracked directory, then fall back to querying process
                    session?.workingDirectory?.value
                        ?: session?.processHandle?.value?.getWorkingDirectory()
                } else null
                var newSessionRef: TerminalSession? = null
                val newSession = tabController.createSessionForSplit(
                    workingDir = workingDir,
                    onProcessExit = {
                        // Auto-close the pane when process exits
                        if (splitState.isSinglePane) {
                            // Last pane - close the tab
                            val tabIndex = tabController.tabs.indexOfFirst { it.id == activeTab.id }
                            if (tabIndex != -1) {
                                tabController.closeTab(tabIndex)
                            }
                        } else {
                            // Close just this pane
                            newSessionRef?.let { session ->
                                splitState.getAllPanes()
                                    .find { it.session === session }
                                    ?.let { pane -> splitState.closePane(pane.id) }
                            }
                        }
                    }
                )
                newSessionRef = newSession
                splitState.splitFocusedPane(SplitOrientation.VERTICAL, newSession, settings.splitDefaultRatio)
                }
            }

            val onClosePane: () -> Unit = {
                val daemonPaneId = focusedDaemonPaneId()
                if (daemonPaneId != null && !splitState.isSinglePane) {
                    // Optimistic local removal — matches today's instant local pane-close UX; the
                    // next GroupList self-heals any divergence (e.g. resurrects the pane if the
                    // daemon-side close silently failed).
                    ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.closePane(daemonPaneId)
                    splitState.closeFocusedPane()
                } else if (splitState.isSinglePane) {
                    // Last pane - close the tab (a daemon-backed single pane's session teardown
                    // follows asynchronously, same as closing any other daemon tab today).
                    tabController.closeTab(tabController.activeTabIndex)
                } else {
                    // Close just this pane
                    splitState.closeFocusedPane()
                }
            }

            // For a mirrored remote tab, the pane-body (shell) right-click menu's structural
            // actions must target the HOST — the local split tree is rebuilt from the host's
            // Layout, so a local split/close would be wiped on the next reconcile. This mirrors
            // the browser viewer's pane menu. Normal tabs keep the local handlers.
            val remoteForActive = state?.remoteSessions?.sessionForTab(activeTab)
            val paneSplitVertical: () -> Unit =
                if (remoteForActive != null) { { remoteForActive.splitPane(activeTab.id, splitState.focusedPaneId, horizontal = false) } }
                else onSplitVertical
            val paneSplitHorizontal: () -> Unit =
                if (remoteForActive != null) { { remoteForActive.splitPane(activeTab.id, splitState.focusedPaneId, horizontal = true) } }
                else onSplitHorizontal
            val paneClose: () -> Unit =
                if (remoteForActive != null) { { remoteForActive.closeFromChip(activeTab.id, splitState.focusedPaneId) } }
                else onClosePane

            val onNavigatePane: (NavigationDirection) -> Unit = { direction ->
                splitState.navigateFocus(direction)
            }

            SplitContainer(
                splitState = splitState,
                sharedFont = sharedFont,
                isActiveTab = isActive,
                onTabTitleChange = { newTitle ->
                    // A user rename (customTitle) always wins; otherwise track the
                    // app's OSC title. Only for a SINGLE-pane tab: when the tab is
                    // split, `activeTab` is the ROOT pane's session, so writing the
                    // focused pane's title here would land it on the root pane's chip.
                    // Each split pane already tracks its own title via
                    // TabController.wireCwdTitle, so the active tab only drives its
                    // own title when it is not split.
                    if (activeTab.customTitle.value == null && splitState.isSinglePane) {
                        activeTab.title.value = newTitle
                    }
                },
                onNewTab = { requestNewTab() },
                onNewTabAtCurrentPath = { cwd ->
                    val openedInDaemon = daemonMode &&
                        ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.isAttachedTo(state) &&
                        ai.rever.bossterm.compose.daemon.DaemonBridgeCoordinator.openSession(cwd, state)
                    if (!openedInDaemon) {
                        tabController.createTab(
                            workingDir = cwd,
                            initialCommand = settings.initialCommand.ifEmpty { null }
                        )
                    }
                },
                onSwitchShell = { shell ->
                    // Windows: switch to different shell (close current, open new with selected shell)
                    val currentIndex = tabController.activeTabIndex
                    tabController.createTab(command = shell)
                    tabController.closeTab(currentIndex)
                },
                onCloseTab = {
                    tabController.closeTab(tabController.activeTabIndex)
                },
                onNextTab = {
                    tabController.nextTab()
                },
                onPreviousTab = {
                    tabController.previousTab()
                },
                onSwitchToTab = { index ->
                    if (index in tabController.tabs.indices) {
                        tabController.switchToTab(index)
                    }
                },
                onNewWindow = onNewWindow,
                onShowSettings = onShowSettings,
                onShowWelcomeWizard = onShowWelcomeWizard,
                onSplitHorizontal = paneSplitHorizontal,
                onSplitVertical = paneSplitVertical,
                onClosePane = paneClose,
                onNavigatePane = onNavigatePane,
                onNavigateNextPane = { splitState.navigateToNextPane() },
                onNavigatePreviousPane = { splitState.navigateToPreviousPane() },
                // A remote mirror pane can't be moved into a local tab (it has no local PTY).
                onMoveToNewTab = if (!splitState.isSinglePane && remoteForActive == null && focusedDaemonPaneId() == null) {
                    {
                        // Extract the session from the split and move it to a new tab
                        val extractedSession = splitState.extractFocusedPaneSession()
                        if (extractedSession != null) {
                            // Check if we extracted the original tab's session
                            // This happens when the user moves the first pane (which is the tab itself)
                            if (extractedSession.id == activeTab.id) {
                                // The remaining session should take the original tab's position
                                // and the extracted original tab goes to a new tab
                                val remainingSession = splitState.getFocusedSession()
                                if (remainingSession != null) {
                                    // Remove the old split state (it's now invalid)
                                    splitStates.remove(activeTab.id)

                                    // Replace the tab at current position with the remaining session
                                    tabController.replaceTabAtIndex(tabController.activeTabIndex, remainingSession)

                                    // Add the extracted original tab as a new tab
                                    tabController.createTabFromExistingSession(extractedSession)
                                }
                            } else {
                                // Normal case: extracted a split session (not the original tab)
                                tabController.createTabFromExistingSession(extractedSession)
                            }
                        }
                    }
                } else null,  // Don't show option if only one pane (nothing to move)
                menuActions = menuActions,
                // Split pane settings
                splitFocusBorderEnabled = settings.splitFocusBorderEnabled,
                // Theme unless the user picked a colour: the focus border is the one
                // piece of pane chrome that used to sit at a hardcoded blue while
                // everything around it followed the theme.
                splitFocusBorderColor = settings.splitFocusBorderColorOverride
                    ?: BossUiTheme.current.focusRing,
                splitMinimumSize = settings.splitMinimumSize,
                // Shared handler: SSH URLs open a new tab, everything else
                // delegates to the caller's onLinkClick (see linkOpenHandler).
                onLinkClick = linkOpenHandler,
                customContextMenuItems = contextMenuItems,
                // Combine user-provided items with AI assistant and VCS items
                customContextMenuItemsProvider = {
                    val userItems = contextMenuItemsProvider?.invoke() ?: contextMenuItems
                    var items = userItems

                    if (remoteForActive != null) {
                        // Remote (mirrored) pane: show the viewer's pane menu — two fit actions plus
                        // a host-routed AI Assistant submenu (runs the host's configured command,
                        // honoring its YOLO/auto-mode), launched in the focused pane. Copy/Paste/
                        // Find/Split/Close come from the base menu; local-host items (MCP attach,
                        // Share, VCS, shell customization) don't apply to a mirror, so they're omitted.
                        val focusedRemote = splitState.getFocusedSession() as? ai.rever.bossterm.compose.tabs.TerminalTab
                        // View-only: the host ignores mutating actions, so keep the menu lean —
                        // the upgrade path instead of host-routed items (the base menu's Copy/
                        // Paste/Find stay useful; its Split/Close no-op until control is granted).
                        if (!remoteForActive.canControl) {
                            items = items + ContextMenuItem(
                                id = "remote_request_control", label = "Request Control",
                                action = { remoteForActive.requestControl() }
                            )
                        }
                        // Fit host to my screen: resize the REMOTE so its grid matches this pane
                        // (like the viewer's top-bar button). Mutates the host → control only.
                        if (focusedRemote != null && remoteForActive.canControl) {
                            items = items + ContextMenuItem(
                                id = "remote_fit_host", label = "Fit host to my screen",
                                action = {
                                    if (focusedRemote.remoteFitCols >= 2 && focusedRemote.remoteFitRows >= 2)
                                        remoteForActive.resizeHost(activeTab.id, focusedRemote.remoteFitCols, focusedRemote.remoteFitRows)
                                }
                            )
                        }
                        // Fit my window to host: resize THIS window so the remote's grid renders
                        // 1:1 here — the reverse direction, and purely local (no control needed).
                        if (focusedRemote != null) {
                            items = items + ContextMenuItem(
                                id = "remote_fit_client", label = "Fit my window to host",
                                action = { fitClientWindowToHost(focusedRemote) }
                            )
                        }
                        if (remoteForActive.canControl) {
                            items = items + ContextMenuSubmenu(
                                id = "remote_ai_assistants",
                                label = "AI Assistant",
                                // Registry-derived, open-source-first — same set and order the
                                // share viewer mirrors. The host resolves the id to ITS configured
                                // command, so listing one the remote lacks just no-ops there.
                                items = AIAssistants.AI_ASSISTANTS_OSS_FIRST.map { assistant ->
                                    val aid = assistant.id
                                    ContextMenuItem(
                                        id = "remote_ai_$aid", label = assistant.displayName,
                                        action = { remoteForActive.launchAI(activeTab.id, splitState.focusedPaneId, aid) }
                                    )
                                }
                            )
                        }
                    } else {

                    // Add AI assistant menu items
                    if (settings.aiAssistantsEnabled) {
                        val terminalWriter: (String) -> Unit = { text ->
                            splitState.getFocusedSession()?.writeUserInput(normalizeSubmitNewlines(text))
                        }
                        val aiItems = aiState.menuProvider.getMenuItems(
                            terminalWriter = terminalWriter,
                            onInstallRequest = { assistant, command, npmCommand ->
                                installDialogState = AIInstallDialogParams(assistant, command, npmCommand, terminalWriter)
                            },
                            configs = settings.aiAssistantConfigs,
                            statusOverride = detectionResultsHolder.get()
                        )
                        items = items + aiItems
                    }

                    // MCP attach submenu — sits directly under the AI Assistants
                    // group so users find it near related tooling. Only rendered
                    // when the Ktor server is actually bound. Each entry fires
                    // the shared fireMcpAttach so the AttachToast surfaces the
                    // result in the same place the indicator's right-click does.
                    // Already-attached CLIs get a "✓ " prefix in their label so
                    // the user can see at a glance what's wired up.
                    if (McpTerminalRegistry.runningPort.value != null) {
                        val attached = McpTerminalRegistry.attachedTargets.value
                        val mcpAttachItems: List<ContextMenuElement> = listOf(
                            ContextMenuSubmenu(
                                id = "mcp_attach_submenu",
                                label = "Attach BossTerm MCP to…",
                                items = McpAttachTarget.ossFirst.map { target ->
                                    val prefix = if (target in attached) "✓ " else ""
                                    ContextMenuItem(
                                        id = "mcp_attach_${target.name}",
                                        label = "$prefix${target.displayName}",
                                        action = { fireMcpAttach(target) }
                                    )
                                }
                            )
                        )
                        items = items + mcpAttachItems
                    }

                    // Session sharing (issue #276): start/stop sharing from the terminal
                    // right-click menu — this tab (incl. splits) or the whole window.
                    tabController.activeTab?.let { activeTab ->
                        val sharing = ai.rever.bossterm.compose.share.SessionShareManager.isSharing(activeTab.id)
                        items = if (sharing) {
                            items + ContextMenuItem(
                                id = "stop_share",
                                label = "Stop Sharing",
                                action = { ai.rever.bossterm.compose.share.SessionShareManager.unshare(activeTab.id) }
                            )
                        } else {
                            items + ContextMenuSubmenu(
                                id = "share_submenu",
                                label = "Share",
                                items = listOf(
                                    ContextMenuItem(
                                        id = "share_tab",
                                        label = "Tab…",
                                        action = { startShare(activeTab.id, ai.rever.bossterm.compose.share.ShareScope.TAB) }
                                    ),
                                    ContextMenuItem(
                                        id = "share_window",
                                        label = "Window…",
                                        action = { startShare(activeTab.id, ai.rever.bossterm.compose.share.ShareScope.WINDOW) }
                                    ),
                                    ContextMenuItem(
                                        id = "share_all",
                                        label = "All Windows…",
                                        action = { startShare(activeTab.id, ai.rever.bossterm.compose.share.ShareScope.ALL) }
                                    )
                                ) + (if (signInVisible) listOf(
                                    ContextMenuItem(
                                        id = "sign_in",
                                        label = signInLabel,
                                        action = openSignIn
                                    )
                                ) else emptyList())
                            )
                        }
                    }

                    // Add Version Control menu items. Normalizing here is defence in depth, not the
                    // mechanism: every in-repo provider now submits with submitLine, so deleting
                    // this would break nothing in-tree. It covers writers from outside — an
                    // embedder's voiceToolSource or a third-party menu provider handing us "cmd\n".
                    val terminalWriter: (String) -> Unit = { text ->
                        splitState.getFocusedSession()?.writeUserInput(normalizeSubmitNewlines(text))
                    }
                    val vcsItems = vcsMenuProvider.getMenuItems(
                        terminalWriter = terminalWriter,
                        onInstallRequest = { toolId, command, npmCommand ->
                            // Find the tool definition and show install dialog
                            val tool = AIAssistants.findById(toolId)
                            if (tool != null) {
                                installDialogState = AIInstallDialogParams(tool, command, npmCommand, terminalWriter)
                            }
                        },
                        statusOverride = vcsStatusHolder.get()
                    )
                    items = items + vcsItems

                    // Add Shell Customization menu items (Starship, etc.)
                    val shellItems = shellMenuProvider.getMenuItems(
                        terminalWriter = terminalWriter,
                        onInstallRequest = { toolId, command, npmCommand ->
                            // Handle both install and uninstall (e.g., "starship-uninstall" -> "starship")
                            val baseToolId = toolId.removeSuffix("-uninstall")
                            val tool = AIAssistants.findById(baseToolId)
                            if (tool != null) {
                                installDialogState = AIInstallDialogParams(tool, command, npmCommand, terminalWriter)
                            }
                        },
                        statusOverride = shellStatusHolder.get(),
                        onSwitchShell = { shell ->
                            // Windows: switch to different shell
                            val currentIndex = tabController.activeTabIndex
                            tabController.createTab(command = shell)
                            tabController.closeTab(currentIndex)
                        }
                    )
                    items = items + shellItems
                    } // end non-remote (local host) menu items

                    items
                },
                onContextMenuOpen = onContextMenuOpen,
                // Combine user async callback with AI detection and VCS status refresh
                onContextMenuOpenAsync = {
                    // Run user callback first if provided
                    onContextMenuOpenAsync?.invoke()
                    // Refresh AI assistant detection before showing menu
                    // Store results in shared holder for immediate access by customContextMenuItemsProvider
                    if (settings.aiAssistantsEnabled) {
                        val freshStatus = aiState.detector.detectAll()
                        detectionResultsHolder.set(freshStatus)
                    }
                    // Refresh VCS status with current working directory
                    // Try OSC 7 tracked directory first, fallback to reading from process
                    val session = splitState.getFocusedSession()
                    val cwd = session?.workingDirectory?.value
                        ?: session?.processHandle?.value?.getWorkingDirectory()
                    vcsMenuProvider.refreshStatus(cwd)
                    vcsStatusHolder.set(vcsMenuProvider.getStatus())
                    // Refresh Shell Customization status
                    shellMenuProvider.refreshStatus()
                    shellStatusHolder.set(mapOf(
                        "starship" to (shellMenuProvider.getStatus() ?: false),
                        "oh-my-zsh" to (shellMenuProvider.getOhMyZshStatus() ?: false),
                        "prezto" to (shellMenuProvider.getPreztoStatus() ?: false),
                        "zsh" to (shellMenuProvider.getZshStatus() ?: false),
                        "bash" to (shellMenuProvider.getBashStatus() ?: false),
                        "fish" to (shellMenuProvider.getFishStatus() ?: false)
                    ))
                },
                hyperlinkRegistry = hyperlinkRegistry,
                modifier = Modifier.fillMaxSize()
            )
        }
        }

        if (tabBarOnLeft) {
            // Window-size-aware sidebar (mirrors the share-viewer's 700px breakpoint): in a
            // narrow window the bar is forced down to the icon rail and the expand chevron
            // opens the full bar as an overlay drawer instead of pushing the terminal; in a
            // wide window the chevron toggles a persisted in-flow collapse.
            //
            // Whichever way the rail was reached, hovering it reveals the full bar as the
            // same overlay drawer (see SidebarHoverReveal.kt) so the terminal is never
            // resized. `tabBarHoverExpand` off restores the chevron-only behavior.
            val narrow = maxWidth < ai.rever.bossterm.compose.tabs.TabBarAutoCollapseWidth
            val railShown = narrow || settings.tabBarCollapsed
            val hoverExpand = settings.tabBarHoverExpand
            val visibleRailWidth = if (settings.showCollapsedTabStrip) ai.rever.bossterm.compose.tabs.TabBarRailWidth else 0.dp
            // Two independent reasons the drawer can be open, kept apart on purpose:
            // only the chevron-opened one installs the click-catcher below, so a
            // hover-revealed drawer never swallows the click that focuses the terminal.
            var drawerOpen by remember { mutableStateOf(false) }
            var hoverRevealed by remember { mutableStateOf(false) }
            // Dismissing a reveal with its collapse control sticks until
            // the pointer leaves — otherwise it slides straight back in under the cursor.
            var revealSuppressed by remember { mutableStateOf(false) }
            // The revealed bar has a menu, rename, or drag in flight; retracting would
            // dispose the composition that owns it, so hover stops being the only vote.
            var drawerBusy by remember { mutableStateOf(false) }
            val railHover = remember { MutableInteractionSource() }
            val drawerHover = remember { MutableInteractionSource() }
            val pointerOnRail by railHover.collectIsHoveredAsState()
            val pointerOnDrawer by drawerHover.collectIsHoveredAsState()
            val revealTarget = hoverRevealTarget(
                enabled = hoverExpand,
                railShown = railShown,
                pointerOnRail = pointerOnRail,
                pointerOnDrawer = pointerOnDrawer,
                drawerBusy = drawerBusy
            )
            LaunchedEffect(revealTarget, revealSuppressed) {
                val reveal = revealTarget && !revealSuppressed
                if (reveal == hoverRevealed) return@LaunchedEffect
                delay(if (reveal) SidebarRevealOpenDelayMs else SidebarRevealCloseDelayMs)
                hoverRevealed = reveal
            }
            // Re-arm on the pointer-left edge, so a dismissal can't be undone by the very
            // hover that is still sitting on the strip.
            val pointerInSidebar = pointerOnRail || pointerOnDrawer
            LaunchedEffect(state, narrow) {
                state?.sidebarToggleRequests?.collect {
                    if (narrow) {
                        drawerOpen = !drawerOpen
                        hoverRevealed = false
                        revealSuppressed = true
                    } else {
                        settingsManager.updateSetting { copy(tabBarCollapsed = !tabBarCollapsed) }
                    }
                }
            }
            LaunchedEffect(pointerInSidebar) { if (!pointerInSidebar) revealSuppressed = false }
            LaunchedEffect(narrow) { if (!narrow) drawerOpen = false }
            LaunchedEffect(railShown, hoverExpand) {
                if (!railShown || !hoverExpand) {
                    hoverRevealed = false
                    revealSuppressed = false
                }
            }
            val maximumSidebarWidth = ai.rever.bossterm.compose.tabs.constrainedSidebarWidth(Float.MAX_VALUE, maxWidth.value)
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.hoverable(railHover, enabled = hoverExpand && railShown)) {
                    if (!railShown || settings.showCollapsedTabStrip) tabBarComposable(
                        railShown,
                        {
                            if (narrow) drawerOpen = true
                            else settingsManager.updateSetting { copy(tabBarCollapsed = !tabBarCollapsed) }
                        },
                        null
                    )
                    if (!railShown) {
                        val maximumWidth = maximumSidebarWidth
                        Box(Modifier.align(Alignment.CenterEnd).width(6.dp).fillMaxHeight()
                            .pointerHoverIcon(PointerIcon(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.E_RESIZE_CURSOR)))
                            .pointerInput(headerDensity, maximumWidth) {
                                var requestedWidth = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { requestedWidth = settingsManager.settings.value.tabBarVerticalWidth.coerceIn(200f, maximumWidth) },
                                    onDragCancel = { resizingSidebarWidth = null },
                                    onDragEnd = {
                                        if (requestedWidth < 200f) {
                                            settingsManager.updateSetting { copy(tabBarCollapsed = true) }
                                        } else {
                                            settingsManager.updateSetting {
                                                copy(tabBarVerticalWidth = requestedWidth.coerceIn(200f, maximumWidth))
                                            }
                                        }
                                        resizingSidebarWidth = null
                                    },
                                    onHorizontalDrag = { change, amount ->
                                        change.consume()
                                        requestedWidth += amount / headerDensity.density
                                        resizingSidebarWidth = requestedWidth.coerceIn(44f, maximumWidth)
                                    }
                                )
                            })
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()
                    .padding(top = with(headerDensity) { headerOverlap.toDp() })
                    .sidebarBackdropBlur(
                        enabled = railShown && (drawerOpen || hoverRevealed) &&
                            LocalWindowGlassMode.current != WindowGlassMode.TERMINAL,
                        width = settings.tabBarVerticalWidth.dp
                    )) { mainContent() }
            }
            if (railShown && !settings.showCollapsedTabStrip && hoverExpand) {
                // An invisible edge target reveals the drawer without reserving
                // any terminal width. The drawer overlays it once revealed.
                Box(Modifier.align(Alignment.CenterStart)
                    .width(ai.rever.bossterm.compose.tabs.TabBarRailWidth).fillMaxHeight()
                    .hoverable(railHover))
            }
            if (narrow && drawerOpen) {
                // Click-catcher over the terminal: any press outside the drawer closes it.
                Box(Modifier.fillMaxSize().padding(start = visibleRailWidth).pointerInput(Unit) {
                    detectTapGestures(onPress = { drawerOpen = false })
                })
            }
            if (railShown) {
                val dismissDrawer = {
                    drawerOpen = false
                    hoverRevealed = false
                    if (pointerInSidebar) revealSuppressed = true
                }
                // A drawer that only exists because the pointer is here offers a pin instead
                // of the collapse chevron: pinning turns it into the real bar (wide) or makes
                // it stay put until dismissed (narrow, where the rail is forced by width).
                val pinDrawer: (() -> Unit)? = if (hoverRevealed && !drawerOpen) {
                    {
                        if (narrow) drawerOpen = true
                        else settingsManager.updateSetting { copy(tabBarCollapsed = false) }
                    }
                } else null
                // Reveal beside the rail; clip the slide animation at its right edge so
                // neither the expanded panel nor its transition covers the rail's icons.
                Box(Modifier.fillMaxSize()
                    .padding(start = visibleRailWidth)
                    .clipToBounds()) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = drawerOpen || hoverRevealed,
                        modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight(),
                        enter = slideInHorizontally(initialOffsetX = { -it }),
                        exit = slideOutHorizontally(targetOffsetX = { -it })
                    ) {
                        Box(modifier = Modifier.hoverable(drawerHover, enabled = hoverExpand && railShown)) {
                            tabBarComposable(
                                false,
                                dismissDrawer,
                                SidebarDrawerHooks(
                                    onPin = pinDrawer,
                                    onBusyChange = { drawerBusy = it }
                                )
                            )
                        }
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                tabBarComposable(false, {}, null)
                mainContent()
            }
        }

        // Git branch indicator (Phase 7) — active tab's branch, bottom-right
        // (clearing the scrollbar on the right edge).
        if (settings.showGitBranchIndicator) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        bottom = 6.dp,
                        end = (if (settings.showScrollbar) settings.scrollbarWidth.dp else 0.dp) + 10.dp
                    )
            ) {
                ai.rever.bossterm.compose.vcs.GitBranchIndicator(
                    cwd = tabController.activeTab?.workingDirectory?.value,
                    enabled = true
                )
            }
        }

        // Semi-transparent overlay when window loses focus
        if (!isWindowFocusedState && settings.showUnfocusedOverlay) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BossUiTheme.current.chalk.copy(alpha = 0.15f))
            )
        }

        // MCP status indicator + toast overlay. Top-right slot.
        //   - Indicator pill renders whenever the user has not hidden it
        //     (`mcpShowStatusIndicator`). When MCP is bound it shows green
        //     "MCP on"; when off, red "MCP off". The right-click menu adapts.
        //   - Toast renders whenever attachStatus is non-null. Attaches
        //     can't happen when MCP is off, so toast naturally stays
        //     dormant in that state.
        // Combined inline status strip: "● MCP | ● Sharing" (issue #276). Each segment
        // is color-coded (green = on/active, gray = off/idle) and clickable: MCP →
        // BossTerm MCP settings; Sharing → start sharing the active tab (or reopen its
        // QR/links dialog if already shared). Shown per its own toggle.
        if (showMcpStatus || showSharingStatus || attachStatus != null || pendingShareRequests.isNotEmpty() ||
            viewOnlyRemote != null || upstreamReadOnly != null ||
            // A remote call shows the strip even with every indicator switched off — see StatusStrip.
            remoteVoiceCalls > 0 ||
            callSegment != CallSegmentState.Hidden) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    // Drop below the tab bar only when it's at the top (so the strip /
                    // attach toast don't overlap the tab "+" button). A left/vertical
                    // tab bar doesn't occupy the top, so stay near the top edge.
                    .padding(
                        top = if (tabBarVisible && !tabBarOnLeft) TabBarHeight + 4.dp else 4.dp,
                        end = 8.dp
                    ),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!statusControlsInHeader) statusStripContent()
                if (!ai.rever.bossterm.compose.window.LocalCallBarHosted.current) HostCallBar()
                if (voiceKeyPrompt) {
                    VoiceKeyDialog(
                        onDismiss = { voiceKeyPrompt = false },
                        onSaved = {
                            voiceKeyPrompt = false
                            HostVoiceCall.start(voiceToolSource)
                        },
                        callLabel = resolvedCallLabel,
                    )
                }
                attachStatus?.let { status ->
                    AttachToast(status = status)
                }
                // Account sign-in confirmation (auto-dismisses after a few seconds).
                signInToast?.let { email ->
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .background(BossUiTheme.current.panel.copy(alpha = 0.90f))
                            .border(1.dp, BossUiTheme.current.line, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    ) {
                        androidx.compose.material3.Text(
                            "Signed in as $email",
                            // `chalk`, not `ok`: `ok` is a fill token at the 3:1
                            // component floor and is 3.2:1 on the light identities.
                            // The toast frame carries the "something happened".
                            color = BossUiTheme.current.chalk,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                // Approval prompts (issue #276): one banner per waiting device.
                pendingShareRequests.forEach { req ->
                    ai.rever.bossterm.compose.share.ShareRequestToast(
                        request = req,
                        onApprove = { ai.rever.bossterm.compose.share.SessionShareManager.approveRequest(req.id) },
                        onDeny = { ai.rever.bossterm.compose.share.SessionShareManager.denyRequest(req.id) },
                    )
                }
                // Read-only indicator: the active tab mirrors a remote we can't type into.
                // Clicking requests control; vanishes the moment the grant arrives.
                viewOnlyRemote?.let { session ->
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .background(BossUiTheme.current.panel.copy(alpha = 0.90f))
                            .border(1.dp, BossUiTheme.current.line, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .clickable { session.requestControl() }
                    ) {
                        androidx.compose.material3.Text(
                            "View only - click to request control",
                            color = BossUiTheme.current.mist,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                // Upstream read-only (A→B→C): we may control the host, but the host itself is
                // view-only on this tab's origin, so typing still can't land. Clicking relays a
                // control request through the host to the origin (its user sees the approval).
                upstreamReadOnly?.let { up ->
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .background(BossUiTheme.current.panel.copy(alpha = 0.90f))
                            .border(1.dp, BossUiTheme.current.line, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .clickable {
                                tabController.activeTab?.id?.let { id -> activeRemoteSession?.requestControlFor(id) }
                            }
                    ) {
                        androidx.compose.material3.Text(
                            "View only - click to request control of ${up.name ?: "the origin"}",
                            color = BossUiTheme.current.mist,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    } // Window header + terminal body
    } // LocalHoverCardBackdrop

    // Account sign-in window — a real top-level OS window like the share window.
    if (showSignInWindow) {
        ai.rever.bossterm.compose.auth.SignInWindow(
            onDismiss = { showSignInWindow = false },
            focusTick = signInFocusTick,
        )
    }

    // Session sharing window (issue #276): a real top-level OS window (like Settings)
    // with the QR + links + Stop, rather than an in-canvas Compose dialog.
    shareDialog?.let { info ->
        ai.rever.bossterm.compose.share.ShareWindow(
            info = info,
            onDismiss = { shareDialog = null },
            onStop = {
                ai.rever.bossterm.compose.share.SessionShareManager.unshare(info.tabId)
                shareDialog = null
            },
            onScopeChange = { scope ->
                // Re-scope in place (same tokens/links/viewers) and refresh the dialog.
                ai.rever.bossterm.compose.share.SessionShareManager.reshare(info.tabId, scope)?.let { shareDialog = it }
            },
            focusTick = shareFocusTick,
            pendingRequests = pendingShareRequests,
            onApproveRequest = { ai.rever.bossterm.compose.share.SessionShareManager.approveRequest(it) },
            onDenyRequest = { ai.rever.bossterm.compose.share.SessionShareManager.denyRequest(it) },
            tailscaleMode = settings.shareTailscaleMode,
            onTailscaleModeChange = { SettingsManager.instance.updateSetting { copy(shareTailscaleMode = it) } },
            onRefreshLink = { ai.rever.bossterm.compose.share.SessionShareManager.refreshRemoteLink() },
            sessionName = ai.rever.bossterm.compose.share.SessionShareManager.sessionNameFor(info.tabId) ?: "",
            onSessionNameChange = { ai.rever.bossterm.compose.share.SessionShareManager.setSessionName(info.tabId, it) },
            callLabel = resolvedCallLabel,
        )
    }

    // Daemon-hosted sharing window (Phase 2): observes/steers the daemon's share server over the
    // attach socket via DaemonShareClient. Used in daemon mode instead of the in-process ShareWindow.
    if (daemonShareOpen) {
        ai.rever.bossterm.compose.daemon.DaemonShareWindow(
            // The currently-focused daemon session, so the dialog's "This session" scope is always
            // selectable (not just when the active share happens to be session-scoped). Reactive to
            // the active tab. Null for a non-daemon/local tab → only "All sessions" is offered.
            focusedSessionId = null,
            focusedGroupId = daemonShareGroupId,
            initialScope = daemonShareScope,
            onDismiss = { daemonShareOpen = false },
            focusTick = shareFocusTick,
            callLabel = resolvedCallLabel,
        )
    }

    // Confirm-before-requesting-control (a view-only group's split/new-tab click).
    requestControlPrompt?.let { send ->
        ai.rever.bossterm.compose.remote.RequestControlPrompt(
            onConfirm = { send(); requestControlPrompt = null },
            onDismiss = { requestControlPrompt = null },
        )
    }

    // Typing into a read-only mirror (no control, or read-only via an upstream host) surfaces
    // the same request-control prompt; dismissing snoozes it so it doesn't nag per keystroke.
    state?.remoteSessions?.let { mgr ->
        mgr.blockedInput.value?.let { blocked ->
            ai.rever.bossterm.compose.remote.RequestControlPrompt(
                onConfirm = {
                    if (blocked.tabId != null) blocked.session.requestControlFor(blocked.tabId)
                    else blocked.session.requestControl()
                    mgr.blockedInput.value = null
                },
                onDismiss = {
                    mgr.snoozeBlockedInputPrompt()
                    mgr.blockedInput.value = null
                },
            )
        }
    }

    // "Add remote": connect to another BossTerm's shared session and mirror its tabs here.
    // Requires an external TabbedTerminalState (it owns the RemoteSessionManager + tab list).
    if (showAddRemote) {
        if (state != null) {
            ai.rever.bossterm.compose.remote.AddRemoteDialog(
                manager = state.remoteSessions,
                resizeNotices = state.remoteSessions.sessions.mapNotNull { session -> remoteResizeNotice(session)?.let { session.link to it } }.toMap(),
                onDismiss = { showAddRemote = false },
            )
        } else {
            showAddRemote = false
        }
    }

    // AI Assistant Installation Wizard (command interception, context menu, and programmatic API)
    val coroutineScope = rememberCoroutineScope()

    // Tool installation wizard (replaces confirmation dialog + install dialog)
    ToolInstallWizardHost(
        params = toolWizardParams,
        onDismiss = {
            // Clear line on dismiss (user cancelled)
            toolWizardParams?.clearLine?.invoke()
            toolWizardParams = null
            // Refresh detection when wizard closes
            coroutineScope.launch {
                aiState.detector.detectAll()
            }
        },
        onComplete = { success ->
            // clearLine is called inside ToolInstallWizard on success
            toolWizardParams = null
            // Refresh detection after installation
            coroutineScope.launch {
                aiState.detector.detectAll()
            }
        }
    )

    // Legacy context menu installs (uses AIInstallDialogHost for backward compatibility)
    AIInstallDialogHost(
        params = installDialogState,
        coroutineScope = coroutineScope,
        detector = aiState.detector,
        onDismiss = { installDialogState = null }
    )

    // From programmatic API
    state?.let { s ->
        AIInstallDialogHost(
            params = s.aiInstallRequest,
            coroutineScope = coroutineScope,
            detector = aiState.detector,
            onDismiss = { s.cancelAIInstallation() }
        )
    }
}

/** One-shot Swing timer (EDT) — used to let layout settle between fit passes. */
private fun swingTimerOnce(delayMs: Int, action: () -> Unit) {
    val t = javax.swing.Timer(delayMs) { action() }
    t.isRepeats = false
    t.start()
}

/**
 * "Fit my window to host": resize THIS window so [focused]'s pane renders the remote's
 * current grid 1:1 — the reverse of "Fit host to my screen". Purely local, needs no control.
 *
 * Multi-pass, because a single nudge can land off-target:
 *  - pass 0 clears any previous font shrink so cell metrics re-measure at the user's font;
 *  - pass 1 applies the window delta (per-cell px × the grid delta — chrome cancels out);
 *  - when the host grid CAN'T fit this screen (smaller/differently-scaled monitor), the
 *    window grows to the screen limit and the MIRROR's font shrinks so the whole grid
 *    still renders (the native analogue of the web viewer's fit-screen);
 *  - passes 2-3 re-measure after layout settles and correct rounding / per-monitor-scale
 *    drift of a column or two.
 */
private fun fitClientWindowToHost(focused: ai.rever.bossterm.compose.tabs.TerminalTab, attempt: Int = 0, ownerWindow: java.awt.Window? = null) {
    if (attempt == 0 && focused.fontSizeOverride.value != null) {
        focused.fontSizeOverride.value = null
        swingTimerOnce(240) { fitClientWindowToHost(focused, attempt = 1, ownerWindow = ownerWindow) }
        return
    }
    val cw = focused.terminal.cellWidthPx
    val ch = focused.terminal.cellHeightPx
    if (cw <= 0f || ch <= 0f) return
    val grid = focused.display.termSize.value
    val hostCols = grid.columns; val hostRows = grid.rows
    val curCols = focused.remoteFitCols; val curRows = focused.remoteFitRows
    if (hostCols < 2 || hostRows < 2 || curCols < 2 || curRows < 2) return
    if (hostCols == curCols && hostRows == curRows) return // converged — 1:1
    val tw = if (ownerWindow != null) WindowManager.windows.firstOrNull { it.awtWindow === ownerWindow }
        else WindowManager.windows.firstOrNull { it.isWindowFocused.value && it.awtWindow != null }
            ?: WindowManager.windows.firstOrNull { it.awtWindow != null }
    val win = ownerWindow ?: tw?.awtWindow ?: return
    javax.swing.SwingUtilities.invokeLater {
        runCatching {
            val gc = win.graphicsConfiguration
            val sx = gc?.defaultTransform?.scaleX?.takeIf { it > 0 } ?: 1.0
            val sy = gc?.defaultTransform?.scaleY?.takeIf { it > 0 } ?: 1.0
            val wantW = (win.width + (hostCols - curCols) * cw / sx).toInt()
            val wantH = (win.height + (hostRows - curRows) * ch / sy).toInt()
            var newW = wantW; var newH = wantH
            gc?.bounds?.let { b ->
                val maxW = (b.x + b.width - win.x).coerceAtLeast(480)
                val maxH = (b.y + b.height - win.y).coerceAtLeast(320)
                newW = newW.coerceIn(480, maxW); newH = newH.coerceIn(320, maxH)
            }
            if (newW != win.width || newH != win.height) {
                // Through Compose's WindowState when wired (frame + surface move
                // together — no unpainted strip), else setSize + heal nudge.
                if (tw != null) ai.rever.bossterm.compose.share.MirrorShare.applyWindowSize(tw, win, newW, newH)
                else win.setSize(newW, newH)
            }
            if (newW < wantW || newH < wantH) {
                // Screen-clamped: the host grid is too big for this monitor at the current
                // font. Shrink the mirror's font so the full grid fits the clamped window.
                val availCols = curCols + (newW - win.width) * sx / cw
                val availRows = curRows + (newH - win.height) * sy / ch
                val scale = minOf(availCols / hostCols, availRows / hostRows).toFloat()
                if (scale < 0.999f) {
                    val curFont = focused.fontSizeOverride.value
                        ?: SettingsManager.instance.settings.value.fontSize
                    focused.fontSizeOverride.value = (curFont * scale).coerceAtLeast(6f)
                }
            }
            // Verify after layout settles; correct residual drift (rounding, mixed-DPI).
            if (attempt < 3) swingTimerOnce(420) { fitClientWindowToHost(focused, attempt + 1, ownerWindow) }
        }
    }
}

/**
 * Toggle + Attach▸ menu items for a connected remote's MCP (the "MCP" pill in its tab-group
 * header). Mirrors the local MCP indicator menu minus the native "Settings…". Control-gated:
 * when we're view-only on the remote, an action runs [onNeedControl] (the request-control
 * prompt) instead. [st.attached] are McpAttachTarget persistence keys (✓-marked).
 */
private fun remoteMcpMenuItems(
    s: ai.rever.bossterm.compose.remote.RemoteSession,
    st: ai.rever.bossterm.compose.remote.RemoteSession.RemoteMcpStatus,
    onNeedControl: () -> Unit,
): List<ai.rever.bossterm.compose.features.ContextMenuController.MenuElement> {
    val attached = st.attached.toSet()
    fun gate(act: () -> Unit) { if (s.canControlState.value) act() else onNeedControl() }
    val attachSub = ai.rever.bossterm.compose.mcp.McpAttachTarget.ossFirst.map { t ->
        ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
            id = "rmcp_att_${t.persistenceKey}",
            label = (if (t.persistenceKey in attached) "✓ " else "") + t.displayName,
            // Attach is a no-op while the remote's MCP server is off — disable it (mirrors the
            // host's local indicator menu) so the click isn't a silent nothing.
            enabled = st.running,
            action = { gate { s.attachRemoteMcp(t.persistenceKey) } },
        )
    }
    return listOf(
        ai.rever.bossterm.compose.features.ContextMenuController.MenuSubmenu(
            id = "rmcp_attach", label = "Attach", items = attachSub
        ),
        ai.rever.bossterm.compose.features.ContextMenuController.MenuItem(
            id = "rmcp_toggle",
            label = if (st.enabled) "Turn MCP off" else "Turn MCP on",
            enabled = true,
            action = { gate { s.setRemoteMcpEnabled(!st.enabled) } },
        ),
    )
}
