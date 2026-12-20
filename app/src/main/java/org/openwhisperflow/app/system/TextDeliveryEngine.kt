package org.openwhisperflow.app.system

import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DeliveryResult
import org.openwhisperflow.app.core.TextInjector

interface EditableNodeAdapter {
    val currentText: String
    val selectionStart: Int
    val selectionEnd: Int

    fun setText(text: String): Boolean
    fun setSelection(start: Int, end: Int): Boolean
    fun paste(): Boolean
}

interface ClipboardAdapter {
    fun getPlainText(): String?
    fun setPlainText(text: String)
}

fun interface TextDeliveryScheduler {
    suspend fun delayMs(ms: Long)
}

class TextDeliveryEngine(
    private val findFocusedEditable: () -> EditableNodeAdapter?,
    private val isAccessibilityConnected: () -> Boolean,
    private val clipboard: ClipboardAdapter,
    private val scheduler: TextDeliveryScheduler = TextDeliveryScheduler { kotlinx.coroutines.delay(it) },
    private val clipboardRestoreDelayMs: Long = CLIPBOARD_RESTORE_DELAY_MS,
) : TextInjector {

    override suspend fun deliver(text: String): DeliveryResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return DeliveryResult(DeliveryMode.EMPTY_DISMISS, null)
        }

        val node = if (isAccessibilityConnected()) findFocusedEditable() else null
        if (node == null) {
            clipboard.setPlainText(trimmed)
            val message = if (isAccessibilityConnected()) {
                "Copied — paste anywhere"
            } else {
                "Copied · enable Accessibility for direct paste"
            }
            return DeliveryResult(DeliveryMode.CLIPBOARD_FALLBACK, message)
        }

        val insertion = computeInsertion(
            existing = node.currentText,
            selectionStart = node.selectionStart,
            selectionEnd = node.selectionEnd,
            incoming = trimmed,
        )

        if (node.setText(insertion.text)) {
            node.setSelection(insertion.caretPosition, insertion.caretPosition)
            return DeliveryResult(DeliveryMode.ACCESSIBILITY_NODE, null)
        }

        val previousClipboard = clipboard.getPlainText()
        val toPaste = if (insertion.needsLeadingSpace) " $trimmed" else trimmed
        clipboard.setPlainText(toPaste)
        val pasted = node.paste()
        if (pasted) {
            if (previousClipboard != null) {
                scheduler.delayMs(clipboardRestoreDelayMs)
                clipboard.setPlainText(previousClipboard)
            }
            return DeliveryResult(DeliveryMode.ACCESSIBILITY_NODE, null)
        }

        return DeliveryResult(DeliveryMode.CLIPBOARD_FALLBACK, "Copied — paste anywhere")
    }

    data class InsertionResult(
        val text: String,
        val caretPosition: Int,
        val needsLeadingSpace: Boolean,
    )

    companion object {
        const val CLIPBOARD_RESTORE_DELAY_MS = 250L

        fun computeInsertion(
            existing: String,
            selectionStart: Int,
            selectionEnd: Int,
            incoming: String,
        ): InsertionResult {
            val length = existing.length
            val start = when {
                selectionStart < 0 -> length
                else -> selectionStart.coerceIn(0, length)
            }
            val end = when {
                selectionEnd < 0 -> start
                else -> selectionEnd.coerceIn(start, length)
            }
            val before = existing.substring(0, start)
            val after = existing.substring(end)
            val needsLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace()
            val prefix = if (needsLeadingSpace) "$before " else before
            val combined = prefix + incoming + after
            val caret = prefix.length + incoming.length
            return InsertionResult(
                text = combined,
                caretPosition = caret,
                needsLeadingSpace = needsLeadingSpace,
            )
        }
    }
}
