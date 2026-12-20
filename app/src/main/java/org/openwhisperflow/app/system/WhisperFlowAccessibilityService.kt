package org.openwhisperflow.app.system

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicReference

class WhisperFlowAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef.set(WeakReference(this))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        val current = instanceRef.get()?.get()
        if (current === this) {
            instanceRef.set(null)
        }
    }

    fun findFocusedEditableNode(): EditableNodeAdapter? {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null && activeRoot.packageName?.toString() != packageName) {
            findEditableInRoot(activeRoot)?.let { return AndroidEditableNodeAdapter(it) }
        }
        val interactiveWindows = windows.orEmpty()
            .asSequence()
            .filter { win -> win.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer },
            )
        for (window in interactiveWindows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() == packageName) continue
            findEditableInRoot(root)?.let { return AndroidEditableNodeAdapter(it) }
        }
        return null
    }

    private fun findEditableInRoot(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val direct = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (direct != null && direct.isEditable) {
            return direct
        }
        return findEditableByBfs(root)
    }

    private fun findEditableByBfs(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        data class Entry(val node: AccessibilityNodeInfo, val depth: Int)
        val queue = ArrayDeque<Entry>()
        queue.add(Entry(root, 0))
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_BFS_NODES) {
            val (node, depth) = queue.removeFirst()
            visited += 1
            if (node.isEditable && node.isFocused) {
                return node
            }
            if (depth < MAX_BFS_DEPTH) {
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(Entry(child, depth + 1))
                }
            }
        }
        return null
    }

    private class AndroidEditableNodeAdapter(
        private val node: AccessibilityNodeInfo,
    ) : EditableNodeAdapter {

        override val currentText: String
            get() = node.text?.toString().orEmpty()

        override val selectionStart: Int
            get() = node.textSelectionStart

        override val selectionEnd: Int
            get() = node.textSelectionEnd

        override fun setText(text: String): Boolean {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
        }

        override fun paste(): Boolean = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        private const val MAX_BFS_DEPTH = 16
        private const val MAX_BFS_NODES = 120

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
