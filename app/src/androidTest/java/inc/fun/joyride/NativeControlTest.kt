package inc.`fun`.joyride.skydive

import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import inc.`fun`.joyride.MainActivity
import org.junit.Assert.*
import org.junit.Test

/** Exercise Android's own text/selection implementation without controlling another app. */
class NativeControlTest {
    @Test fun editsWithoutAnImePreserveSurroundingTextAndNeverRetry() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val field = EditText(activity).apply {
                    showSoftInputOnFocus = false
                    setText("A😀일정Z")
                }
                activity.setContentView(field)
                field.requestFocus()
                field.setSelection(3, 5)
                var changes = 0
                fun apply(text: String?, key: String = "", limit: Int = -1): Boolean =
                    SkydiveEditor.fallback(field.text.toString(), field.selectionStart, field.selectionEnd,
                        text, key, limit) { action, args ->
                        if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) changes++
                        field.performAccessibilityAction(action, args)
                    }
                assertTrue(apply(null, "Delete"))
                assertEquals("A😀Z", field.text.toString())
                assertEquals(3, field.selectionStart)
                assertTrue(apply("회의"))
                assertEquals("A😀회의Z", field.text.toString())
                assertEquals(5, field.selectionEnd)
                assertTrue(apply(null, "ctrl+Home"))
                assertEquals(0, field.selectionEnd)
                assertTrue(apply(null, "ctrl+shift+End"))
                assertEquals(0, field.selectionStart)
                assertEquals(6, field.selectionEnd)
                assertFalse(apply("1234567", limit = 6))
                assertEquals(2, changes)
                assertEquals("A😀회의Z", field.text.toString())
                // The text can be committed even if a custom editor declines caret restoration.
                field.setText("AB")
                field.setSelection(1)
                assertTrue(SkydiveEditor.fallback("AB", 1, 1, "한", "", -1) { action, args ->
                    if (action == AccessibilityNodeInfo.ACTION_SET_SELECTION) false
                    else {
                        changes++
                        field.performAccessibilityAction(action, args)
                    }
                })
                assertEquals(3, changes)
                assertEquals("A한B", field.text.toString())
            }
        }
    }
}
