package inc.`fun`.joyride.skydive

import android.view.inputmethod.EditorInfo.*
import org.junit.Assert.*
import org.junit.Test

class NativeControlRulesTest {
    @Test fun reverseTabMovesOnlyToAnExplicitPreviousField() {
        assertEquals(IME_ACTION_PREVIOUS, SkydiveEditor.navigation("shift+Tab", IME_ACTION_PREVIOUS))
        assertEquals(IME_ACTION_PREVIOUS, SkydiveEditor.navigation("Shift+Tab", IME_ACTION_SEND or IME_FLAG_NAVIGATE_PREVIOUS))
        for (action in listOf(IME_ACTION_GO, IME_ACTION_SEND, IME_ACTION_DONE, IME_ACTION_NEXT))
            assertNull(SkydiveEditor.navigation("shift+Tab", action))
        assertNull(SkydiveEditor.navigation("ctrl+shift+Tab", IME_ACTION_PREVIOUS))
    }

    @Test fun editorActionFlagsAndHistoryAreHonored() {
        assertNull(SkydiveEditor.enterAction(IME_ACTION_SEND or IME_FLAG_NO_ENTER_ACTION))
        assertNull(SkydiveEditor.enterAction(IME_ACTION_UNSPECIFIED))
        assertEquals(IME_ACTION_SEARCH, SkydiveEditor.enterAction(IME_ACTION_SEARCH))
        assertEquals(android.R.id.undo, SkydiveEditor.historyAction("ctrl+z"))
        assertEquals(android.R.id.redo, SkydiveEditor.historyAction("ctrl+shift+z"))
        for (key in listOf("ctrl+v", "ctrl+c", "ctrl+x", "z", "alt+z"))
            assertNull(SkydiveEditor.historyAction(key))
    }

    @Test fun invalidSelectionsAndPartialCharactersNeverMutateText() {
        fun rejected(start: Int, end: Int, text: String? = "a", key: String = "", limit: Int = -1) {
            assertFalse(SkydiveEditor.fallback("A😀한", start, end, text, key, limit) { _, _ ->
                throw AssertionError("No action should reach the editor")
            })
        }
        rejected(-1, -1)
        rejected(0, 5)
        rejected(2, 2)
        rejected(1, 2, null, "Delete")
        rejected(0, 0, null, "BackSpace")
        rejected(0, 0, "text", limit = 4)
        rejected(0, 4, null, "ctrl+v")
    }

    @Test fun onlyValidPicturePointsReachThePhysicalDisplay() {
        assertNull(screenCoordinate(-1, 1080, 0, 540))
        assertNull(screenCoordinate(540, 540, 0, 1080))
        assertNull(screenCoordinate(0, 0, 0, 1080))
        assertNull(screenCoordinate(1, 540, 0, 0))
        assertEquals(50f, screenCoordinate(50, 100, 0, 100)!!, 0.001f)
        assertEquals(20.5f, screenCoordinate(0, 540, 20, 1080)!!, 0.001f)
        assertEquals(1078.5f, screenCoordinate(539, 540, 0, 1080)!!, 0.001f)
        assertEquals(539f, screenCoordinate(1079, 1080, 0, 540)!!, 0.001f)
    }
}
