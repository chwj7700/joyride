package inc.`fun`.joyride

import android.app.AlertDialog
import android.content.DialogInterface
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import inc.`fun`.joyride.art.dp
import inc.`fun`.joyride.skydive.CheckpointStore
import inc.`fun`.joyride.skydive.SessionMemory
import inc.`fun`.joyride.skydive.SkydiveForeground

internal fun MainActivity.memoryDialog(session: SkydiveForeground, dismissed: (DialogInterface) -> Unit): AlertDialog {
    val state = session.memory.snapshot()
    val remember = CheckBox(this).apply {
        setText(R.string.remember_requests)
        isChecked = state.enabled
        filterTouchesWhenObscured = true
    }
    val save = saveChoice(remember, state.saving)
    val note = EditText(this).apply {
        hint = getString(R.string.memory_hint)
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        minLines = 2
        maxLines = 5
        setText(state.note)
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(8))
        label(getString(R.string.memory_stats, state.accepted, state.succeeded, state.skipped, state.failed))
        if (state.omitted > 0) label(getString(R.string.memory_omitted, state.omitted))
        label(getString(R.string.memory_help))
        addView(note)
        addView(remember)
        addView(save)
        saveExplanation(save, remember, !state.saving && CheckpointStore.exists(context))
        if (state.saving && CheckpointStore.saveFailed) label(getString(R.string.checkpoint_failed), true)
        progress(state.checkpoint)
    }
    val prompt = AlertDialog.Builder(this)
        .setTitle(R.string.session_memory)
        .setView(ScrollView(this).apply { addView(content) })
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.memory_clear) { _, _ -> session.memory.configure(false) }
        .setOnDismissListener { dismissed(it) }
        .create()
    prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    prompt.show()
    prompt.getButton(AlertDialog.BUTTON_POSITIVE).apply {
        filterTouchesWhenObscured = true
        setOnClickListener {
            val text = note.text.toString().trim()
            if (text.length > SessionMemory.NOTE_LIMIT) {
                note.error = getString(R.string.memory_limit)
            } else {
                if (SkydiveForeground.active === session) session.memory.configure(remember.isChecked, text, save.isChecked)
                prompt.dismiss()
            }
        }
    }
    return prompt
}
