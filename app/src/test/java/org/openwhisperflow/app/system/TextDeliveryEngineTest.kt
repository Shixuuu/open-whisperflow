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
        var setTextResult: Boolean = true,
        var pasteResult: Boolean = true,
    ) : EditableNodeAdapter {
        var lastSetText: String? = null
        var lastSelection: Pair<Int, Int>? = null
        var pasteCalls = 0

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
            return pasteResult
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
}
