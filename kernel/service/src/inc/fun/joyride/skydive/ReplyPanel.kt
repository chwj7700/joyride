package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import inc.`fun`.joyride.R
import kotlin.math.roundToInt

/** A short-lived, focusable accessibility window owned by the live session. */
internal class ReplyPanel(context: Context, message: String, private val submit: (String) -> Boolean,
    private val close: () -> Unit) : LinearLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val back = OnBackInvokedCallback { close() }
    private val field = EditText(context).apply {
        hint = context.getString(R.string.follow_up)
        setTextColor(Color.WHITE)
        setHintTextColor(0xffa5afbd.toInt())
        textSize = 17f
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) { send(); true } else false
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(6))
        background = GradientDrawable().apply {
            setColor(0xff15171c.toInt())
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), 0x40ffffff)
        }
        addView(TextView(context).apply {
            text = message
            textSize = 15f
            setTextColor(0xffdce4f0.toInt())
            maxLines = if (resources.configuration.screenHeightDp < 480) 1 else 3
            ellipsize = TextUtils.TruncateAt.END
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.reply, 0, 0, 0)
            compoundDrawablePadding = dp(8)
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(field, MATCH_PARENT, WRAP_CONTENT)
        addView(LinearLayout(context).apply {
            gravity = Gravity.END
            addView(action(android.R.string.cancel, Color.LTGRAY, close))
            addView(action(R.string.send_follow, 0xff83c5ff.toInt(), ::send))
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun action(label: Int, color: Int, click: () -> Unit) = Button(context).apply {
        setText(label)
        setTextColor(color)
        isAllCaps = false
        background = null
        minimumHeight = dp(48)
        filterTouchesWhenObscured = true
        setOnClickListener { click() }
    }

    private fun send() {
        val text = field.text.toString().trim { it.isWhitespace() || it == '\uFEFF' }
        when {
            text.isEmpty() -> field.error = context.getString(R.string.command_empty)
            text.length > 8192 -> field.error = context.getString(R.string.command_long)
            !submit(text) -> field.error = context.getString(R.string.follow_wait)
            else -> close()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        field.requestFocus()
    }

    fun focusInput() {
        field.requestFocus()
        field.post {
            if (field.isAttachedToWindow && field.hasWindowFocus()) {
                field.windowInsetsController?.show(WindowInsets.Type.ime())
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) focusInput()
    }

    override fun onDetachedFromWindow() {
        findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
        field.text.clear()
        super.onDetachedFromWindow()
    }
}
