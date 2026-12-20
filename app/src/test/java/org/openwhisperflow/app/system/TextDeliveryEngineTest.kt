package org.openwhisperflow.app.system

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.DeliveryMode

class TextDeliveryEngineTest {

    private class FakeNode(
        override var currentText: String = "",
        override var selectionStart: Int = 0,
        override var selectionEnd: Int = 0,
        override var isFocused: Boolean = true,
        var setTextResult: Boolean = true,
        var pasteResult: Boolean = true,
        var focusResult: Boolean = true,
        var clickResult: Boolean = true,
        var pasteResultsQueue: ArrayDeque<Boolean>? = null,
        var onRefresh: ((FakeNode) -> Unit)? = null,
    ) : EditableNodeAdapter {
        var lastSetText: String? = null
        var lastSelection: Pair<Int, Int>? = null
        var pasteCalls = 0
        var focusCalls = 0
        var clickCalls = 0
        var refreshCalls = 0

        override fun refresh(): Boolean {
            refreshCalls += 1
            onRefresh?.invoke(this)
            return true
        }

        override fun focus(): Boolean {
            focusCalls += 1
            if (focusResult) {
                isFocused = true
            }
            return focusResult
        }

        override fun click(): Boolean {
            clickCalls += 1
            return clickResult
        }

        override fun setText(text: String): Boolean {
            lastSetText = text
            if (setTextResult) {
                currentText = text
            }
            return setTextResult
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            lastSelection = start to end
            return true
        }

        override fun paste(): Boolean {
            pasteCalls += 1
            return pasteResultsQueue?.removeFirstOrNull() ?: pasteResult
        }
    }

    private class FakeClipboard(
        var text: String? = null,
    ) : ClipboardAdapter {
        val history = mutableListOf<String>()

        override fun getPlainText(): String? = text

        override fun setPlainText(text: String) {
            this.text = text
            history.add(text)
        }
    }

    @Test
    fun injectsViaSetTextWithLeadingSpaceAndMovesCaret() = runTest {
        val node = FakeNode(currentText = "Hello", selectionStart = 5, selectionEnd = 5)
        val clipboard = FakeClipboard()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
        )

        val result = engine.deliver("world")

        assertEquals(DeliveryMode.ACCESSIBILITY_NODE, result.mode)
        assertNull(result.message)
        assertEquals("Hello world", node.lastSetText)
        assertEquals(11 to 11, node.lastSelection)
        assertEquals(0, node.pasteCalls)
        assertTrue(clipboard.history.isEmpty())
    }

    @Test
    fun replacesSelectedRangeWithoutExtraSpaceWhenPrecededByWhitespace() = runTest {
        val node = FakeNode(currentText = "Say old!", selectionStart = 4, selectionEnd = 7)
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = FakeClipboard(),
        )

        engine.deliver("hi")

        assertEquals("Say hi!", node.lastSetText)
        assertEquals(6 to 6, node.lastSelection)
    }

    @Test
    fun fallsBackToClipboardPasteAndRestoresPreviousClipboard() = runTest {
        val node = FakeNode(
            currentText = "Note:",
            selectionStart = 5,
            selectionEnd = 5,
            setTextResult = false,
            pasteResult = true,
        )
        val clipboard = FakeClipboard(text = "original clip")
        var delayedMs = 0L
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
            scheduler = TextDeliveryScheduler { delayedMs = it },
        )

        val result = engine.deliver("dictated")

        assertEquals(DeliveryMode.ACCESSIBILITY_NODE, result.mode)
        assertEquals(1, node.pasteCalls)
        assertEquals(listOf(" dictated", "original clip"), clipboard.history)
        assertEquals("original clip", clipboard.text)
        assertEquals(TextDeliveryEngine.CLIPBOARD_RESTORE_DELAY_MS, delayedMs)
    }

    @Test
    fun copiesToClipboardWhenNoEditableNodeIsFocused() = runTest {
        val clipboard = FakeClipboard()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { null },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
        )

        val result = engine.deliver("standalone note")

        assertEquals(DeliveryMode.CLIPBOARD_FALLBACK, result.mode)
        assertEquals("Copied — paste anywhere", result.message)
        assertEquals("standalone note", clipboard.text)
    }

    @Test
    fun copiesWithAccessibilityHintWhenServiceDisconnected() = runTest {
        val clipboard = FakeClipboard()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { error("Should not query node when disconnected") },
            isAccessibilityConnected = { false },
            clipboard = clipboard,
        )

        val result = engine.deliver("hello")

        assertEquals(DeliveryMode.CLIPBOARD_FALLBACK, result.mode)
        assertEquals("Copied · enable Accessibility for direct paste", result.message)
        assertEquals("hello", clipboard.text)
    }

    @Test
    fun blankTextReturnsEmptyDismissWithoutTouchingClipboard() = runTest {
        val clipboard = FakeClipboard("keep")
        val engine = TextDeliveryEngine(
            findFocusedEditable = { error("Should not query node for blank text") },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
        )

        val result = engine.deliver("   ")

        assertEquals(DeliveryMode.EMPTY_DISMISS, result.mode)
        assertEquals("keep", clipboard.text)
        assertTrue(clipboard.history.isEmpty())
    }

    @Test
    fun focusesUnfocusedNodeAndRefreshesTextBeforeSetText() = runTest {
        val node = FakeNode(
            currentText = "stale",
            selectionStart = 0,
            selectionEnd = 0,
            isFocused = false,
            focusResult = true,
            onRefresh = {
                it.currentText = "Search:"
                it.selectionStart = 7
                it.selectionEnd = 7
            },
        )
        val delays = mutableListOf<Long>()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = FakeClipboard(),
            scheduler = TextDeliveryScheduler { delays.add(it) },
        )

        val result = engine.deliver("wifi")

        assertEquals(DeliveryMode.ACCESSIBILITY_NODE, result.mode)
        assertEquals(1, node.focusCalls)
        assertEquals(1, node.refreshCalls)
        assertEquals(listOf(TextDeliveryEngine.FOCUS_SETTLE_DELAY_MS), delays)
        assertEquals("Search: wifi", node.lastSetText)
        assertEquals(12 to 12, node.lastSelection)
    }

    @Test
    fun clicksAndPastesWhenUnfocusedFocusAndSetTextFail() = runTest {
        val node = FakeNode(
            currentText = "Draft",
            selectionStart = 5,
            selectionEnd = 5,
            isFocused = false,
            focusResult = false,
            clickResult = true,
            setTextResult = false,
            pasteResultsQueue = ArrayDeque(listOf(false, true)),
        )
        val clipboard = FakeClipboard(text = "prev")
        val delays = mutableListOf<Long>()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
            scheduler = TextDeliveryScheduler { delays.add(it) },
        )

        val result = engine.deliver("note")

        assertEquals(DeliveryMode.ACCESSIBILITY_NODE, result.mode)
        assertEquals(2, node.focusCalls)
        assertTrue(node.clickCalls >= 2)
        assertEquals(2, node.pasteCalls)
        assertEquals(listOf(" note", "prev"), clipboard.history)
        assertEquals("prev", clipboard.text)
        assertTrue(delays.contains(TextDeliveryEngine.CLIPBOARD_RESTORE_DELAY_MS))
    }

    @Test
    fun storesTrimmedTextWithoutLeadingSpaceWhenPasteAlsoFails() = runTest {
        val node = FakeNode(
            currentText = "Existing",
            selectionStart = 8,
            selectionEnd = 8,
            setTextResult = false,
            pasteResult = false,
        )
        val clipboard = FakeClipboard()
        val engine = TextDeliveryEngine(
            findFocusedEditable = { node },
            isAccessibilityConnected = { true },
            clipboard = clipboard,
            scheduler = TextDeliveryScheduler { },
        )

        val result = engine.deliver("hello")

        assertEquals(DeliveryMode.CLIPBOARD_FALLBACK, result.mode)
        assertEquals("Copied — paste anywhere", result.message)
        assertEquals("hello", clipboard.text)
    }

    @Test
    fun preparesOverlayAndRetriesLookupUntilUnderlyingWindowReturns() = runTest {
        val events = mutableListOf<String>()
        var attempts = 0
        val target = FakeNode(currentText = "", selectionStart = 0, selectionEnd = 0)
        val engine = TextDeliveryEngine(
            findFocusedEditable = {
                attempts += 1
                events.add("lookup_$attempts")
                if (attempts >= 3) target else null
            },
            isAccessibilityConnected = { true },
            clipboard = FakeClipboard(),
            scheduler = TextDeliveryScheduler { events.add("delay_$it") },
            prepareForDelivery = { events.add("prepare") },
        )

        val result = engine.deliver("live text")

        assertEquals(DeliveryMode.ACCESSIBILITY_NODE, result.mode)
        assertEquals("live text", target.lastSetText)
        assertEquals(
            listOf(
                "prepare",
                "delay_${TextDeliveryEngine.DELIVERY_SETTLE_DELAY_MS}",
                "lookup_1",
                "delay_${TextDeliveryEngine.RETRY_LOOKUP_INTERVAL_MS}",
                "lookup_2",
                "delay_${TextDeliveryEngine.RETRY_LOOKUP_INTERVAL_MS}",
                "lookup_3",
            ),
            events,
        )
    }
}
