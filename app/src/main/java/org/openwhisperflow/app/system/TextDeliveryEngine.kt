package org.openwhisperflow.app.system

import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DeliveryResult
import org.openwhisperflow.app.core.TextInjector

interface EditableNodeAdapter {
    val currentText: String
    val selectionStart: Int
    val selectionEnd: Int
    val isFocused: Boolean
        get() = true

    fun refresh(): Boolean = true
    fun focus(): Boolean = true
    fun click(): Boolean = false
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
    private val focusSettleDelayMs: Long = FOCUS_SETTLE_DELAY_MS,
    private val retryLookupIntervalMs: Long = RETRY_LOOKUP_INTERVAL_MS,
    private val maxLookupAttempts: Int = MAX_LOOKUP_ATTEMPTS,
    private val prepareForDelivery: (suspend () -> Unit)? = null,
    private val deliverySettleDelayMs: Long = DELIVERY_SETTLE_DELAY_MS,
) : TextInjector {

    override suspend fun deliver(text: String): DeliveryResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return DeliveryResult(DeliveryMode.EMPTY_DISMISS, null)
        }

        if (prepareForDelivery != null) {
            try {
                prepareForDelivery.invoke()
            } catch (_: Throwable) {
                // Keep delivery best-effort even if overlay release throws.
            }
            if (deliverySettleDelayMs > 0L) {
                scheduler.delayMs(deliverySettleDelayMs)
            }
        }

        val node = if (isAccessibilityConnected()) findTargetWithRetry() else null
        if (node == null) {
            clipboard.setPlainText(trimmed)
            val message = if (isAccessibilityConnected()) {
                "Copied — paste anywhere"
            } else {
                "Copied · enable Accessibility for direct paste"
            }
            return DeliveryResult(DeliveryMode.CLIPBOARD_FALLBACK, message)
        }

        if (!node.isFocused) {
            val focused = node.focus()
            if (!focused) {
                node.click()
            }
            if (focusSettleDelayMs > 0L) {
                scheduler.delayMs(focusSettleDelayMs)
            }
            node.refresh()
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

        if (!node.isFocused) {
            if (!node.focus()) {
                node.click()
            }
            if (focusSettleDelayMs > 0L) {
                scheduler.delayMs(focusSettleDelayMs)
            }
        }

        val previousClipboard = clipboard.getPlainText()
        val toPaste = if (insertion.needsLeadingSpace) " $trimmed" else trimmed
        clipboard.setPlainText(toPaste)
        var pasted = node.paste()
        if (!pasted) {
            if (node.click()) {
                if (focusSettleDelayMs > 0L) {
                    scheduler.delayMs(focusSettleDelayMs)
                }
                pasted = node.paste()
            }
        }
        if (pasted) {
            if (previousClipboard != null) {
                scheduler.delayMs(clipboardRestoreDelayMs)
                clipboard.setPlainText(previousClipboard)
            }
            return DeliveryResult(DeliveryMode.ACCESSIBILITY_NODE, null)
        }

        clipboard.setPlainText(trimmed)
        return DeliveryResult(DeliveryMode.CLIPBOARD_FALLBACK, "Copied — paste anywhere")
    }

    private suspend fun findTargetWithRetry(): EditableNodeAdapter? {
        val attempts = maxLookupAttempts.coerceAtLeast(1)
        for (attempt in 0 until attempts) {
            findFocusedEditable()?.let { return it }
            if (attempt < attempts - 1 && retryLookupIntervalMs > 0L) {
                scheduler.delayMs(retryLookupIntervalMs)
            }
        }
        return null
    }

    data class InsertionResult(
        val text: String,
        val caretPosition: Int,
        val needsLeadingSpace: Boolean,
    )

    companion object {
        const val CLIPBOARD_RESTORE_DELAY_MS = 300L
        const val FOCUS_SETTLE_DELAY_MS = 50L
        const val DELIVERY_SETTLE_DELAY_MS = 100L
        const val RETRY_LOOKUP_INTERVAL_MS = 40L
        const val MAX_LOOKUP_ATTEMPTS = 8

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
