package inc.`fun`.joyride

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Typeface
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import inc.`fun`.joyride.art.dp
import inc.`fun`.joyride.skydive.SessionMemory
import inc.`fun`.joyride.skydive.TaskCheckpoint
import java.text.DateFormat
import java.util.Date

internal fun MainActivity.saveChoice(remember: CheckBox, checked: Boolean) = CheckBox(this).apply {
    setText(R.string.checkpoint_save)
    filterTouchesWhenObscured = true
    isChecked = checked
    remember.setOnCheckedChangeListener { _, enabled -> if (!enabled) isChecked = false }
}

internal fun LinearLayout.label(value: String, heading: Boolean = false) = TextView(context).also {
    it.text = value
    if (heading) it.setTypeface(null, Typeface.BOLD)
    it.setPadding(0, context.dp(if (heading) 12 else 4), 0, context.dp(4))
    addView(it)
}

internal fun LinearLayout.saveExplanation(choice: CheckBox, remember: CheckBox, replacing: Boolean) {
    val help = label(context.getString(R.string.checkpoint_help) +
        if (replacing) "\n" + context.getString(R.string.checkpoint_replace) else "")
    help.visibility = if (choice.isChecked) View.VISIBLE else View.GONE
    choice.setOnCheckedChangeListener { _, checked ->
        if (checked) remember.isChecked = true
        help.visibility = if (checked) View.VISIBLE else View.GONE
    }
}

internal fun LinearLayout.progress(task: TaskCheckpoint) {
    fun string(id: Int) = context.getString(id)
    if (task.requests.isNotEmpty()) {
        label(string(R.string.memory_excerpts), true)
        task.requests.forEach {
            val current = task.activeTurn == it.turn
            val marker = if (current) string(R.string.checkpoint_current) + " " else ""
            label("$marker#${it.turn}  ${it.text}", current)
        }
    }
    if (task.steps.isEmpty() && task.pending == null) return
    label(string(R.string.checkpoint_progress), true)
    label(string(R.string.checkpoint_warning))
    for (step in task.steps + listOfNotNull(task.pending)) {
        val action = string(when (step.action) {
            "tap" -> R.string.checkpoint_tap
            "long_press" -> R.string.checkpoint_long_press
            "drag" -> R.string.checkpoint_drag
            "scroll" -> R.string.checkpoint_scroll
            "text" -> R.string.checkpoint_text
            "key" -> R.string.checkpoint_key
            "back" -> R.string.checkpoint_back
            "search" -> R.string.checkpoint_search
            "move" -> R.string.checkpoint_move
            "hold" -> R.string.checkpoint_hold
            "release" -> R.string.checkpoint_release
            "wait" -> R.string.checkpoint_wait
            "ink" -> R.string.checkpoint_ink
            "stop" -> R.string.checkpoint_stop
            "hangup" -> R.string.checkpoint_hangup
            "other" -> R.string.checkpoint_other
            "reply" -> R.string.checkpoint_reply
            else -> R.string.checkpoint_other
        })
        val status = when (step.status) {
            "succeeded" -> string(R.string.checkpoint_ok)
            "skipped" -> string(R.string.checkpoint_skipped)
            "failed" -> string(R.string.checkpoint_error)
            "reported" -> step.report
            else -> string(R.string.checkpoint_unknown)
        }
        val count = if (step.count > 1) " ×${step.count}" else ""
        val app = if (step.app.isNotEmpty()) "\n${step.app}" else ""
        label("#${step.turn}  $action$count · $status$app", step.status == "unknown")
    }
}

internal fun MainActivity.resumeDialog(task: TaskCheckpoint?, remove: () -> Unit,
                                       resume: (String, String) -> Unit): AlertDialog {
    val instruction = EditText(this).apply {
        hint = getString(R.string.resume_hint)
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        minLines = 2
        maxLines = 4
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
        if (task == null) label(getString(R.string.resume_unavailable))
        else {
            label(getString(R.string.resume_updated, DateFormat.getDateTimeInstance().format(Date(task.updated))), true)
            label(getString(R.string.resume_notice))
            label(getString(R.string.memory_stats, task.accepted, task.succeeded, task.skipped, task.failed))
            if (task.note.isNotEmpty()) {
                label(getString(R.string.resume_note), true)
                label(task.note)
            }
            progress(task)
            addView(instruction)
        }
    }
    val builder = AlertDialog.Builder(this).setTitle(R.string.resume_task)
        .setView(ScrollView(this).apply { addView(content) })
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.resume_delete, null)
    if (task != null) builder.setPositiveButton(R.string.resume_continue, null)
    val prompt = builder.create()
    prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    prompt.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    prompt.show()
    prompt.getButton(DialogInterface.BUTTON_NEUTRAL).apply {
        filterTouchesWhenObscured = true
        setOnClickListener { prompt.dismiss(); remove() }
    }
    if (task != null) prompt.getButton(DialogInterface.BUTTON_POSITIVE).apply {
        filterTouchesWhenObscured = true
        setOnClickListener {
            val text = instruction.text.toString().trim()
            if (text.length > SessionMemory.RESUME_LIMIT) instruction.error = getString(R.string.resume_limit)
            else {
                prompt.dismiss()
                resume(task.revision, text.ifBlank { getString(R.string.resume_default) })
            }
        }
    }
    return prompt
}
