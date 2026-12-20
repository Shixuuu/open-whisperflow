package org.openwhisperflow.app.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditableTargetSelectorTest {

    private data class FakeUiNode(
        val id: String,
        val packageName: String? = "com.example.app",
        val viewId: String? = null,
        val isEditable: Boolean = false,
        val isFocused: Boolean = false,
        val isEligible: Boolean = isEditable,
        val refreshSucceeds: Boolean = true,
        val inputFocusChild: FakeUiNode? = null,
        val children: List<FakeUiNode> = emptyList(),
    )

    private fun select(
        windows: List<EditableTargetSelector.WindowCandidate<FakeUiNode>>,
        activeRoot: FakeUiNode? = null,
        activeRootWindowId: Int = -1,
        cached: EditableTargetSelector.CachedCandidate<FakeUiNode>? = null,
        ignoredPackages: Set<String> = setOf("com.google.android.inputmethod.latin", "com.android.systemui"),
    ): EditableTargetSelector.Selection<FakeUiNode>? = EditableTargetSelector.selectTarget(
        windows = windows,
        activeRoot = activeRoot,
        activeRootWindowId = activeRootWindowId,
        activeRootPackageName = activeRoot?.packageName,
        cached = cached,
        selfPackageName = "org.openwhisperflow.app",
        ignoredPackageNames = ignoredPackages,
        findInputFocus = { it.inputFocusChild },
        refreshNode = { it.refreshSucceeds },
        isEligibleEditable = { it.isEligible },
        isStronglyEditable = { it.isEditable },
        isNodeFocused = { it.isFocused },
        nodePackageName = { it.packageName },
        nodeViewId = { it.viewId },
        childrenOf = { it.children },
    )

    @Test
    fun priority1SelectsFocusInputFromHighestNonSelfNonImeWindow() {
        val selfField = FakeUiNode(id = "self_edit", packageName = "org.openwhisperflow.app", isEditable = true, isFocused = true)
        val imeField = FakeUiNode(id = "ime_edit", packageName = "com.google.android.inputmethod.latin", isEditable = true, isFocused = true)
        val appField = FakeUiNode(id = "settings_search", packageName = "com.android.settings", isEditable = true, isFocused = true)

        val result = select(
            windows = listOf(
                EditableTargetSelector.WindowCandidate(
                    windowId = 10,
                    packageName = "org.openwhisperflow.app",
                    isFocused = true,
                    isActive = true,
                    layer = 5,
                    root = FakeUiNode("self_root", packageName = "org.openwhisperflow.app", inputFocusChild = selfField),
                ),
                EditableTargetSelector.WindowCandidate(
                    windowId = 11,
                    packageName = "com.google.android.inputmethod.latin",
                    isFocused = false,
                    isActive = true,
                    layer = 4,
                    root = FakeUiNode("ime_root", packageName = "com.google.android.inputmethod.latin", inputFocusChild = imeField),
                ),
                EditableTargetSelector.WindowCandidate(
                    windowId = 12,
                    packageName = "com.android.settings",
                    isFocused = false,
                    isActive = false,
                    layer = 1,
                    root = FakeUiNode("settings_root", packageName = "com.android.settings", inputFocusChild = appField),
                ),
            ),
        )

        assertNotNull(result)
        assertEquals("settings_search", result!!.node.id)
        assertTrue(result.strategy.startsWith("priority1_"))
    }

    @Test
    fun priority2FallsBackToRefreshedCachedNodeWhenWindowVisible() {
        val cachedNode = FakeUiNode(id = "cached_chat_box", packageName = "com.whatsapp", isEditable = true, isFocused = false)
        val otherUnfocused = FakeUiNode(id = "other_search", packageName = "com.whatsapp", isEditable = true, isFocused = false)

        val result = select(
            windows = listOf(
                EditableTargetSelector.WindowCandidate(
                    windowId = 42,
                    packageName = "com.whatsapp",
                    isFocused = true,
                    isActive = true,
                    layer = 1,
                    root = FakeUiNode("wa_root", packageName = "com.whatsapp", children = listOf(otherUnfocused)),
                ),
            ),
            cached = EditableTargetSelector.CachedCandidate(
                windowId = 42,
                packageName = "com.whatsapp",
                viewIdResourceName = "com.whatsapp:id/entry",
                node = cachedNode,
            ),
        )

        assertNotNull(result)
        assertEquals("cached_chat_box", result!!.node.id)
        assertTrue(result.strategy.startsWith("priority2_"))
    }

    @Test
    fun priority2RejectsStaleCachedNodeFromHiddenPackage() {
        val staleNode = FakeUiNode(id = "stale_settings", packageName = "com.android.settings", isEditable = true)
        val visibleSearch = FakeUiNode(id = "chrome_url", packageName = "com.android.chrome", isEditable = true, isFocused = false)

        val result = select(
            windows = listOf(
                EditableTargetSelector.WindowCandidate(
                    windowId = 99,
                    packageName = "com.android.chrome",
                    isFocused = true,
                    isActive = true,
                    layer = 1,
                    root = FakeUiNode("chrome_root", packageName = "com.android.chrome", children = listOf(visibleSearch)),
                ),
            ),
            cached = EditableTargetSelector.CachedCandidate(
                windowId = 12,
                packageName = "com.android.settings",
                viewIdResourceName = "com.android.settings:id/search",
                node = staleNode,
            ),
        )

        assertNotNull(result)
        assertEquals("chrome_url", result!!.node.id)
        assertTrue(result.strategy.startsWith("priority3_"))
    }

    @Test
    fun priority3BfsRecoversUnfocusedEditableNodePreferringStrongEditableOverSetText() {
        val weakSetTextNode = FakeUiNode(id = "weak_custom", isEditable = false, isEligible = true, isFocused = false)
        val strongEditText = FakeUiNode(id = "real_edit", isEditable = true, isEligible = true, isFocused = false)

        val result = select(
            windows = listOf(
                EditableTargetSelector.WindowCandidate(
                    windowId = 55,
                    packageName = "com.example.app",
                    isFocused = true,
                    isActive = true,
                    layer = 0,
                    root = FakeUiNode("root", children = listOf(weakSetTextNode, strongEditText)),
                ),
            ),
        )

        assertNotNull(result)
        assertEquals("real_edit", result!!.node.id)
        assertTrue(result.strategy.contains("bfs_editable"))
    }

    @Test
    fun returnsNullWhenNoEditableNodeExistsOnActiveScreen() {
        val result = select(
            windows = listOf(
                EditableTargetSelector.WindowCandidate(
                    windowId = 77,
                    packageName = "com.android.launcher3",
                    isFocused = true,
                    isActive = true,
                    layer = 0,
                    root = FakeUiNode(
                        id = "launcher_root",
                        packageName = "com.android.launcher3",
                        children = listOf(FakeUiNode("icon", packageName = "com.android.launcher3", isEditable = false)),
                    ),
                ),
            ),
        )

        assertNull(result)
    }

    @Test
    fun recognizesStandardAndSearchEditTextClassNames() {
        assertTrue(EditableTargetSelector.isEditableClassName("android.widget.EditText"))
        assertTrue(EditableTargetSelector.isEditableClassName("androidx.appcompat.widget.AppCompatEditText"))
        assertTrue(EditableTargetSelector.isEditableClassName("android.widget.SearchView\$SearchAutoComplete"))
        assertTrue(EditableTargetSelector.isEditableClassName("android.widget.AutoCompleteTextView"))
    }

    @Test
    fun ignoresPlaceholderHintTextWhenFieldIsEmpty() {
        assertEquals("", EditableTargetSelector.resolveCurrentText("Search Keep", "Search Keep", isShowingHintText = true))
        assertEquals("", EditableTargetSelector.resolveCurrentText("Search settings", "Search settings", isShowingHintText = false))
        assertEquals("Actual query", EditableTargetSelector.resolveCurrentText("Actual query", "Search settings", isShowingHintText = false))
        assertEquals("", EditableTargetSelector.resolveCurrentText(null, "Search", isShowingHintText = false))
        assertEquals("", EditableTargetSelector.resolveCurrentText("Message", null, isShowingHintText = false, selectionStart = 0, selectionEnd = 0))
        assertEquals("", EditableTargetSelector.resolveCurrentText("Message Maya…", null, isShowingHintText = false, selectionStart = -1, selectionEnd = -1))
        assertEquals("", EditableTargetSelector.resolveCurrentText("Type a message", null, isShowingHintText = false, contentDescription = "Type a message", selectionStart = 0, selectionEnd = 0))
        assertEquals("Message", EditableTargetSelector.resolveCurrentText("Message", null, isShowingHintText = false, selectionStart = 7, selectionEnd = 7))
    }
}
