package inc.`fun`.joyride.skydive

import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import org.json.JSONObject

/** Commit one edit to the focused editor. Never use the clipboard or retry an uncertain edit. */
internal object SkydiveEditor {
    fun sensitive(type: Int) = when (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
        0x81, 0x91, 0xe1, 0x12 -> true // password, visible password, web password, numeric password
        else -> false
    }

    // A Tab may advance the form, but must never activate Send, Go, or Done.
    fun navigation(key: String, options: Int): Int? {
        val action = options and EditorInfo.IME_MASK_ACTION
        return when (key.lowercase()) {
            "tab" -> EditorInfo.IME_ACTION_NEXT.takeIf {
                action == it || options and EditorInfo.IME_FLAG_NAVIGATE_NEXT != 0
            }
            "shift+tab" -> EditorInfo.IME_ACTION_PREVIOUS.takeIf {
                action == it || options and EditorInfo.IME_FLAG_NAVIGATE_PREVIOUS != 0
            }
            "enter", "return" -> action.takeIf {
                options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
                    (it == EditorInfo.IME_ACTION_NEXT || it == EditorInfo.IME_ACTION_PREVIOUS)
            }
            else -> null
        }
    }

    // Android may advertise a submit operation but reserve Enter for a newline.
    internal fun enterAction(options: Int): Int? {
        val action = options and EditorInfo.IME_MASK_ACTION
        return action.takeIf { options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            it in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS }
    }

    internal fun historyAction(chord: String): Int? = when (chord.lowercase()) {
        "ctrl+z" -> android.R.id.undo
        "ctrl+shift+z" -> android.R.id.redo
        else -> null
    }

    fun apply(ax: SkydiveWindows, target: SkydiveWindows.Target, params: JSONObject, text: String?): Boolean {
        if (text != null && (text.isEmpty() || text.length > 8192)) return false
        // dispatch() just rechecked the window and binding against the picture.
        // A keyboard-only editor can accept text and explicit field navigation.
        // There is no node to verify a selection or infer the destination of a tap.
        if (target.input != null) {
            if (params.optBoolean("require_selection")) return false
            val ime = ax.inputMethod ?: return false
            val connection = ime.currentInputConnection ?: return false
            if (text != null) connection.commitText(text, 1, null)
            else {
                val info = ime.currentInputEditorInfo ?: return false
                val action = navigation(params.getString("key"), info.imeOptions) ?: return false
                connection.performEditorAction(action)
            }
            return true
        }
        val node = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (node != target.editor || !node.refresh() || node.windowId != target.id ||
            node.packageName?.toString() != target.app || !node.isEnabled || !node.isFocused ||
            !node.isEditable || node.isPassword || sensitive(node.inputType)) return false
        val ime = ax.inputMethod
        val info = ime?.currentInputEditorInfo
        if (info != null && (info.packageName != node.packageName?.toString() || sensitive(info.inputType))) return false
        val connection = if (info != null && ime.currentInputStarted) ime.currentInputConnection else null
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val start = minOf(node.textSelectionStart, node.textSelectionEnd)
        val end = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (params.optBoolean("require_selection")) {
            if (params.optBoolean("after_delete")) {
                if (existing.isNotEmpty()) return false
            } else if (existing.isEmpty() || start != 0 || end != existing.length) return false
        }
        val chord = if (text == null) params.getString("key") else ""
        if (connection == null || info == null) {
            return fallback(existing, node.textSelectionStart, node.textSelectionEnd, text, chord,
                node.maxTextLength, node::performAction)
        }
        if (text != null) {
            connection.commitText(text, 1, null)
            return true
        }
        if (chord == "ctrl+a") {
            if (existing.isEmpty()) return false
            connection.performContextMenuAction(android.R.id.selectAll)
            return true
        }
        historyAction(chord)?.let {
            connection.performContextMenuAction(it)
            return true
        }
        if (chord.equals("tab", ignoreCase = true) || chord.equals("shift+tab", ignoreCase = true)) {
            val action = navigation(chord, info.imeOptions) ?: return false
            connection.performEditorAction(action)
            return true
        }
        val key = chord.substringAfterLast('+').lowercase()
        val code = when (key) {
            "backspace" -> KeyEvent.KEYCODE_DEL
            "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "home" -> KeyEvent.KEYCODE_MOVE_HOME
            "end" -> KeyEvent.KEYCODE_MOVE_END
            "pageup" -> KeyEvent.KEYCODE_PAGE_UP
            "pagedown" -> KeyEvent.KEYCODE_PAGE_DOWN
            "enter", "return" -> {
                enterAction(info.imeOptions)?.let {
                    connection.performEditorAction(it)
                    return true
                }
                KeyEvent.KEYCODE_ENTER
            }
            else -> {
                if (!chord.matches(Regex("[a-zA-Z0-9]"))) return false
                connection.commitText(chord, 1, null)
                return true
            }
        }
        val meta = (if ("ctrl+" in chord) KeyEvent.META_CTRL_ON else 0) or
            (if ("shift+" in chord) KeyEvent.META_SHIFT_ON else 0)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            connection.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta))
        return true
    }

    // Only used when no IME edit was attempted. Android owns grapheme and word
    // navigation so surrogate pairs and combined characters remain intact.
    internal fun fallback(existing: String, anchor: Int, caret: Int, text: String?, chord: String,
                          limit: Int, perform: (Int, Bundle) -> Boolean): Boolean {
        fun select(a: Int, b: Int) = perform(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, a)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, b)
        })
        if (text == null && chord == "ctrl+a") return existing.isNotEmpty() && select(0, existing.length)
        fun valid(i: Int) = i in 0..existing.length && !(i > 0 && i < existing.length &&
            existing[i - 1].isHighSurrogate() && existing[i].isLowSurrogate())
        if (!valid(anchor) || !valid(caret)) return false
        val start = minOf(anchor, caret)
        val end = maxOf(anchor, caret)
        val normalized = chord.lowercase()
        val insert = when {
            text != null -> text
            normalized == "backspace" || normalized == "delete" -> if (start < end) "" else return false
            chord.length == 1 && chord[0].isLetterOrDigit() -> chord
            else -> null
        }
        if (insert != null) {
            val length = existing.length - (end - start) + insert.length
            if (limit >= 0 && length > limit) return false
            val ok = perform(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    existing.replaceRange(start, end, insert))
            })
            // A failed caret restore must never trigger a second insertion.
            if (ok && end < existing.length) select(start + insert.length, start + insert.length)
            return ok
        }
        val word = normalized.startsWith("ctrl+")
        val extend = normalized.removePrefix("ctrl+").startsWith("shift+")
        val key = normalized.removePrefix("ctrl+").removePrefix("shift+")
        if (key == "home" || key == "end") {
            if (!word && ('\n' in existing || '\r' in existing)) return false
            val edge = if (key == "home") 0 else existing.length
            return select(if (extend) anchor else edge, edge)
        }
        if (key != "left" && key != "right") return false
        val forward = key == "right"
        if (start < end && !extend && !word) {
            val edge = if (forward) end else start
            return select(edge, edge)
        }
        val action = if (forward) AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
            else AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
        return perform(action, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, if (word)
                AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD else AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER)
            putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, extend)
        })
    }
}
