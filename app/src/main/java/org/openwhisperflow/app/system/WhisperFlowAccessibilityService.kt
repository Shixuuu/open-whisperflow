package org.openwhisperflow.app.system

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure, framework-free target selection policy for unit testing multi-window focus recovery,
 * cached last-focused editable node fallback, and bounded BFS fallback.
 */
internal object EditableTargetSelector {

    data class WindowCandidate<N>(
        val windowId: Int,
        val packageName: String?,
        val isFocused: Boolean,
        val isActive: Boolean,
        val layer: Int,
        val root: N,
    )

    data class CachedCandidate<N>(
        val windowId: Int,
        val packageName: String?,
        val viewIdResourceName: String?,
        val node: N,
    )

    data class Selection<N>(
        val node: N,
        val strategy: String,
    )

    fun isEditableClassName(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        return className.endsWith("EditText") ||
            className.endsWith("AutoCompleteTextView") ||
            className.endsWith("ExtractEditText") ||
            className.endsWith("MultiAutoCompleteTextView") ||
            className.endsWith("SearchAutoComplete")
    }

    private val COMMON_PLACEHOLDERS = setOf(
        "message",
        "type a message",
        "write a message",
        "send a message",
        "text message",
        "enter message",
        "chat",
        "reply",
        "add a comment",
        "write a comment",
        "comment",
        "search",
        "ask anything",
    )

    fun resolveCurrentText(
        text: String?,
        hintText: String?,
        isShowingHintText: Boolean,
        contentDescription: String? = null,
        selectionStart: Int = -1,
        selectionEnd: Int = -1,
    ): String {
        if (isShowingHintText) return ""
        val raw = text.orEmpty()
        if (raw.isEmpty()) return ""
        val trimmed = raw.trim()
        if (!hintText.isNullOrBlank() && trimmed.equals(hintText.trim(), ignoreCase = true)) return ""
        if (!contentDescription.isNullOrBlank() && trimmed.equals(contentDescription.trim(), ignoreCase = true)) return ""
        if (selectionStart <= 0 && selectionEnd <= 0) {
            val lower = trimmed.lowercase().trimEnd('.', '…')
            if (lower in COMMON_PLACEHOLDERS || lower.startsWith("message ") || lower.startsWith("type a message")) {
                return ""
            }
        }
        return raw
    }

    fun <N> selectTarget(
        windows: List<WindowCandidate<N>>,
        activeRoot: N?,
        activeRootWindowId: Int,
        activeRootPackageName: String?,
        cached: CachedCandidate<N>?,
        selfPackageName: String,
        ignoredPackageNames: Set<String>,
        findInputFocus: (N) -> N?,
        refreshNode: (N) -> Boolean,
        isEligibleEditable: (N) -> Boolean,
        isStronglyEditable: (N) -> Boolean,
        isNodeFocused: (N) -> Boolean,
        nodePackageName: (N) -> String?,
        nodeViewId: (N) -> String?,
        childrenOf: (N) -> List<N>,
        maxBfsDepth: Int = DEFAULT_MAX_BFS_DEPTH,
        maxBfsNodes: Int = DEFAULT_MAX_BFS_NODES,
    ): Selection<N>? {
        fun isAllowedPackage(pkg: String?): Boolean {
            if (pkg == null) return true
            return pkg != selfPackageName && pkg !in ignoredPackageNames
        }

        val sortedWindows = windows
            .filter { isAllowedPackage(it.packageName) }
            .sortedWith(
                compareByDescending<WindowCandidate<N>> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer },
            )

        // Priority 1: FOCUS_INPUT across all interactive non-self, non-IME TYPE_APPLICATION windows.
        for (window in sortedWindows) {
            val focused = findInputFocus(window.root) ?: continue
            if (isAllowedPackage(nodePackageName(focused)) && isEligibleEditable(focused)) {
                return Selection(focused, "priority1_window_focus_input(win=${window.windowId},pkg=${window.packageName})")
            }
        }
        if (activeRoot != null && isAllowedPackage(activeRootPackageName)) {
            val focused = findInputFocus(activeRoot)
            if (focused != null && isAllowedPackage(nodePackageName(focused)) && isEligibleEditable(focused)) {
                return Selection(focused, "priority1_active_root_focus_input(win=$activeRootWindowId,pkg=$activeRootPackageName)")
            }
        }

        // Priority 2: Refreshed cached last-focused editable node in a currently visible app window.
        if (cached != null && isAllowedPackage(cached.packageName)) {
            val visibleWindowIds = sortedWindows.mapTo(HashSet()) { it.windowId }
            val visiblePackages = sortedWindows.mapNotNullTo(HashSet()) { it.packageName }
            if (activeRoot != null && isAllowedPackage(activeRootPackageName)) {
                visibleWindowIds.add(activeRootWindowId)
                activeRootPackageName?.let(visiblePackages::add)
            }
            val belongsToVisibleWindow = cached.windowId in visibleWindowIds ||
                (cached.packageName != null && cached.packageName in visiblePackages)
            if (belongsToVisibleWindow &&
                refreshNode(cached.node) &&
                isAllowedPackage(nodePackageName(cached.node)) &&
                isEligibleEditable(cached.node)
            ) {
                return Selection(cached.node, "priority2_cached_editable(win=${cached.windowId},pkg=${cached.packageName})")
            }
        }

        // Priority 3: Bounded BFS across top-most visible non-self TYPE_APPLICATION window(s).
        val bfsRoots = buildList {
            sortedWindows.forEach { add(it.windowId to it.root) }
            if (activeRoot != null &&
                isAllowedPackage(activeRootPackageName) &&
                sortedWindows.none { it.windowId == activeRootWindowId }
            ) {
                add(activeRootWindowId to activeRoot)
            }
        }

        for ((windowId, root) in bfsRoots) {
            val found = findEditableByBfs(
                root = root,
                preferredViewId = cached?.viewIdResourceName,
                isAllowedNode = { isAllowedPackage(nodePackageName(it)) },
                isEligibleEditable = isEligibleEditable,
                isStronglyEditable = isStronglyEditable,
                isNodeFocused = isNodeFocused,
                nodeViewId = nodeViewId,
                childrenOf = childrenOf,
                maxDepth = maxBfsDepth,
                maxNodes = maxBfsNodes,
            )
            if (found != null) {
                return Selection(found.node, "priority3_${found.reason}(win=$windowId)")
            }
        }

        return null
    }

    private data class BfsMatch<N>(val node: N, val reason: String)

    private fun <N> findEditableByBfs(
        root: N,
        preferredViewId: String?,
        isAllowedNode: (N) -> Boolean,
        isEligibleEditable: (N) -> Boolean,
        isStronglyEditable: (N) -> Boolean,
        isNodeFocused: (N) -> Boolean,
        nodeViewId: (N) -> String?,
        childrenOf: (N) -> List<N>,
        maxDepth: Int,
        maxNodes: Int,
    ): BfsMatch<N>? {
        data class Entry<T>(val node: T, val depth: Int)
        val queue = ArrayDeque<Entry<N>>()
        queue.add(Entry(root, 0))
        var visited = 0
        var bestPreferredIdMatch: N? = null
        var bestStrongEditable: N? = null
        var bestWeakEditable: N? = null

        while (queue.isNotEmpty() && visited < maxNodes) {
            val (node, depth) = queue.removeFirst()
            visited += 1
            if (isAllowedNode(node) && isEligibleEditable(node)) {
                if (isNodeFocused(node)) {
                    return BfsMatch(node, "bfs_focused_editable")
                }
                val viewId = nodeViewId(node)
                if (bestPreferredIdMatch == null && preferredViewId != null && viewId == preferredViewId) {
                    bestPreferredIdMatch = node
                } else if (bestStrongEditable == null && isStronglyEditable(node)) {
                    bestStrongEditable = node
                } else if (bestWeakEditable == null) {
                    bestWeakEditable = node
                }
            }
            if (depth < maxDepth) {
                for (child in childrenOf(node)) {
                    queue.add(Entry(child, depth + 1))
                }
            }
        }

        return when {
            bestPreferredIdMatch != null -> BfsMatch(bestPreferredIdMatch, "bfs_cached_id_editable")
            bestStrongEditable != null -> BfsMatch(bestStrongEditable, "bfs_editable")
            bestWeakEditable != null -> BfsMatch(bestWeakEditable, "bfs_set_text_node")
            else -> null
        }
    }

    const val DEFAULT_MAX_BFS_DEPTH = 24
    const val DEFAULT_MAX_BFS_NODES = 250
}

class WhisperFlowAccessibilityService : AccessibilityService() {

    private data class CachedEditable(
        val windowId: Int,
        val packageName: String?,
        val viewIdResourceName: String?,
        val node: AccessibilityNodeInfo,
    )

    @Volatile
    private var lastFocusedEditable: CachedEditable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef.set(WeakReference(this))
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventPkg = event.packageName?.toString()
        if (eventPkg == packageName || eventPkg in ignoredPackages()) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            -> {
                val source = safeEventSource(event) ?: return
                if (!isFromAllowedApplicationWindow(source)) return
                if (isEligibleEditable(source)) {
                    cacheEditableNode(source, fallbackWindowId = event.windowId, fallbackPackage = eventPkg)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            -> {
                val root = safeRootInActiveWindow() ?: return
                if (!isFromAllowedApplicationWindow(root)) return
                val focused = safeFindInputFocus(root) ?: return
                if (isFromAllowedApplicationWindow(focused) && isEligibleEditable(focused)) {
                    cacheEditableNode(focused, fallbackWindowId = root.windowId, fallbackPackage = focused.packageName?.toString() ?: eventPkg)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        lastFocusedEditable = null
        val current = instanceRef.get()?.get()
        if (current === this) {
            instanceRef.set(null)
        }
    }

    fun findFocusedEditableNode(): EditableNodeAdapter? {
        val ignored = ignoredPackages()
        val interactiveWindows = safeWindows()
        val appWindowCandidates = interactiveWindows
            .asSequence()
            .filter { win -> win.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { win ->
                val root = safeWindowRoot(win) ?: return@mapNotNull null
                EditableTargetSelector.WindowCandidate(
                    windowId = win.id,
                    packageName = root.packageName?.toString(),
                    isFocused = win.isFocused,
                    isActive = win.isActive,
                    layer = win.layer,
                    root = root,
                )
            }
            .toList()

        val activeRoot = safeRootInActiveWindow()?.takeIf { isFromAllowedApplicationWindow(it) }
        val cached = lastFocusedEditable?.let {
            EditableTargetSelector.CachedCandidate(
                windowId = it.windowId,
                packageName = it.packageName,
                viewIdResourceName = it.viewIdResourceName,
                node = it.node,
            )
        }

        val selection = EditableTargetSelector.selectTarget(
            windows = appWindowCandidates,
            activeRoot = activeRoot,
            activeRootWindowId = activeRoot?.windowId ?: -1,
            activeRootPackageName = activeRoot?.packageName?.toString(),
            cached = cached,
            selfPackageName = packageName,
            ignoredPackageNames = ignored,
            findInputFocus = { safeFindInputFocus(it) },
            refreshNode = { safeRefresh(it) },
            isEligibleEditable = { isEligibleEditable(it) },
            isStronglyEditable = { isStronglyEditable(it) },
            isNodeFocused = { it.isFocused },
            nodePackageName = { it.packageName?.toString() },
            nodeViewId = { it.viewIdResourceName },
            childrenOf = { node ->
                val list = ArrayList<AccessibilityNodeInfo>(node.childCount.coerceAtLeast(0))
                for (i in 0 until node.childCount) {
                    val child = try {
                        node.getChild(i)
                    } catch (_: Throwable) {
                        null
                    }
                    if (child != null) {
                        list.add(child)
                    }
                }
                list
            },
        )

        if (selection == null) {
            val windowSummary = interactiveWindows.joinToString { win ->
                "id=${win.id}/type=${win.type}/focused=${win.isFocused}/active=${win.isActive}/layer=${win.layer}"
            }
            Log.i(
                TAG,
                "findFocusedEditableNode: NONE (appWindows=${appWindowCandidates.size}, hasCached=${cached != null}, cachedWin=${cached?.windowId}, cachedPkg=${cached?.packageName}, windows=[$windowSummary])",
            )
            return null
        }

        cacheEditableNode(
            node = selection.node,
            fallbackWindowId = selection.node.windowId,
            fallbackPackage = selection.node.packageName?.toString(),
        )
        Log.i(
            TAG,
            "findFocusedEditableNode: HIT via ${selection.strategy} focused=${selection.node.isFocused} editable=${selection.node.isEditable} cls=${selection.node.className} id=${selection.node.viewIdResourceName}",
        )
        return AndroidEditableNodeAdapter(selection.node)
    }

    private fun cacheEditableNode(
        node: AccessibilityNodeInfo,
        fallbackWindowId: Int,
        fallbackPackage: String?,
    ) {
        val pkg = node.packageName?.toString() ?: fallbackPackage
        if (pkg == packageName || pkg in ignoredPackages()) return
        val windowId = if (node.windowId != -1) node.windowId else fallbackWindowId
        lastFocusedEditable = CachedEditable(
            windowId = windowId,
            packageName = pkg,
            viewIdResourceName = node.viewIdResourceName,
            node = node,
        )
    }

    private fun isFromAllowedApplicationWindow(node: AccessibilityNodeInfo): Boolean {
        val pkg = node.packageName?.toString()
        if (pkg == packageName || pkg in ignoredPackages()) return false
        val winType = try {
            node.window?.type
        } catch (_: Throwable) {
            null
        }
        return winType == null || winType == AccessibilityWindowInfo.TYPE_APPLICATION
    }

    private fun isStronglyEditable(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || EditableTargetSelector.isEditableClassName(node.className?.toString())

    private fun isEligibleEditable(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled || !node.isVisibleToUser) return false
        if (isStronglyEditable(node)) return true
        return node.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } == true
    }

    private fun ignoredPackages(): Set<String> {
        val imePkg = try {
            val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            defaultIme?.let { ComponentName.unflattenFromString(it)?.packageName }
        } catch (_: Throwable) {
            null
        }
        return if (imePkg != null) setOf(imePkg, SYSTEM_UI_PACKAGE) else setOf(SYSTEM_UI_PACKAGE)
    }

    private fun safeWindows(): List<AccessibilityWindowInfo> = try {
        windows.orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun safeWindowRoot(window: AccessibilityWindowInfo): AccessibilityNodeInfo? = try {
        window.root
    } catch (_: Throwable) {
        null
    }

    private fun safeRootInActiveWindow(): AccessibilityNodeInfo? = try {
        rootInActiveWindow
    } catch (_: Throwable) {
        null
    }

    private fun safeEventSource(event: AccessibilityEvent): AccessibilityNodeInfo? = try {
        event.source
    } catch (_: Throwable) {
        null
    }

    private fun safeFindInputFocus(root: AccessibilityNodeInfo): AccessibilityNodeInfo? = try {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    } catch (_: Throwable) {
        null
    }

    private fun safeRefresh(node: AccessibilityNodeInfo): Boolean = try {
        node.refresh()
    } catch (_: Throwable) {
        false
    }

    private class AndroidEditableNodeAdapter(
        private val node: AccessibilityNodeInfo,
    ) : EditableNodeAdapter {

        private val resolvedCurrentText: String
            get() {
                val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    node.hintText?.toString()
                } else {
                    null
                }
                val hintFlag = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    node.isShowingHintText
                } else {
                    false
                }
                return EditableTargetSelector.resolveCurrentText(
                    text = node.text?.toString(),
                    hintText = hint,
                    isShowingHintText = hintFlag,
                    contentDescription = node.contentDescription?.toString(),
                    selectionStart = node.textSelectionStart,
                    selectionEnd = node.textSelectionEnd,
                )
            }

        private val showingHint: Boolean
            get() {
                val raw = node.text?.toString().orEmpty()
                return raw.isNotEmpty() && resolvedCurrentText.isEmpty()
            }

        override val currentText: String
            get() = resolvedCurrentText

        override val selectionStart: Int
            get() = if (showingHint) 0 else node.textSelectionStart

        override val selectionEnd: Int
            get() = if (showingHint) 0 else node.textSelectionEnd

        override val isFocused: Boolean
            get() = node.isFocused

        override fun refresh(): Boolean = try {
            node.refresh()
        } catch (_: Throwable) {
            false
        }

        override fun focus(): Boolean = try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        } catch (_: Throwable) {
            false
        }

        override fun click(): Boolean = try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Throwable) {
            false
        }

        override fun setText(text: String): Boolean {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            return try {
                val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (!ok) {
                    val actionIds = node.actionList?.joinToString(",") { it.id.toString() }.orEmpty()
                    Log.i(
                        TAG,
                        "ACTION_SET_TEXT -> false (len=${text.length}, maxLen=${node.maxTextLength}, focused=${node.isFocused}, enabled=${node.isEnabled}, showingHint=$showingHint, actions=[$actionIds])",
                    )
                } else {
                    Log.i(TAG, "ACTION_SET_TEXT -> true (len=${text.length})")
                }
                ok
            } catch (_: Throwable) {
                false
            }
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            }
            return try {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            } catch (_: Throwable) {
                false
            }
        }

        override fun paste(): Boolean = try {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            Log.i(TAG, "ACTION_PASTE -> $ok (focused=${node.isFocused}, enabled=${node.isEnabled})")
            ok
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        private const val TAG = "WhisperFlowA11y"
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        private val instanceRef = AtomicReference<WeakReference<WhisperFlowAccessibilityService>?>(null)

        fun getActiveInstance(): WhisperFlowAccessibilityService? = instanceRef.get()?.get()

        fun createTextInjector(context: Context): TextDeliveryEngine {
            val appContext = context.applicationContext
            val clipboard = AndroidClipboardAdapter(appContext)
            return TextDeliveryEngine(
                findFocusedEditable = { getActiveInstance()?.findFocusedEditableNode() },
                isAccessibilityConnected = { getActiveInstance() != null },
                clipboard = clipboard,
            )
        }
    }
}

class AndroidClipboardAdapter(context: Context) : ClipboardAdapter {
    private val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    override fun getPlainText(): String? {
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0)?.text?.toString()
    }

    override fun setPlainText(text: String) {
        manager.setPrimaryClip(ClipData.newPlainText("Open WhisperFlow", text))
    }
}
