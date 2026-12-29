package inc.`fun`.joyride.skydive

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import inc.`fun`.joyride.R
import org.json.JSONObject
import kotlin.math.roundToInt

/** Only the message and reply windows receive touches. The full-screen layer never does. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, private val announcementMs: Long,
    private val submit: (String) -> Boolean, private val editingChanged: () -> Unit) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset get() = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner = SkydiveAnnouncement(ax, announcementMs)
    private val pending = ArrayDeque<String>()
    private var current: String? = null
    private val next = TextView(ax).apply {
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(0xff90caff.toInt())
        minimumHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        background = GradientDrawable().apply {
            setColor(0xff15171c.toInt())
            cornerRadius = dp(24).toFloat()
        }
        setOnClickListener { advance() }
        visibility = View.GONE
    }
    private val messages = LinearLayout(ax).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(banner, WRAP_CONTENT, WRAP_CONTENT)
        addView(next, WRAP_CONTENT, WRAP_CONTENT)
    }
    private val host = FrameLayout(ax).apply {
        addView(messages, WRAP_CONTENT, WRAP_CONTENT)
        visibility = View.INVISIBLE
    }
    private val expiry = object : Runnable {
        override fun run() {
            if (editing) return
            if (banner.isPressed || next.isPressed) host.postDelayed(this, 500L) else advance()
        }
    }
    private var panel: ReplyPanel? = null
    val editing get() = panel != null
    private val ink = SkydiveInk(ax)
    private val pointer = SkydivePointer(ax)
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        addView(pointer, MATCH_PARENT, MATCH_PARENT)
    }
    init {
        pointer.connecting()
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
        try {
            banner.enableReply(::openReply)
            wm.addView(host, messageWindow(false))
        } catch (e: RuntimeException) {
            wm.removeViewImmediate(layer)
            throw e
        }
    }

    private fun messageWindow(input: Boolean) = WindowManager.LayoutParams(
        if (input) minOf(dp(480), wm.maximumWindowMetrics.bounds.width() - dp(32)) else WRAP_CONTENT,
        WRAP_CONTENT, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_TOUCH_MODAL or (if (input) FLAG_SECURE else FLAG_NOT_FOCUSABLE),
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = dp(8)
        title = if (input) "Joyride reply" else "Joyride message"
        if (input) softInputMode = SOFT_INPUT_STATE_ALWAYS_VISIBLE or SOFT_INPUT_ADJUST_RESIZE
    }

    private fun openReply(message: String) {
        if (editing || current != message || SkydiveWindows.instance !== ax) return
        val themed = ContextThemeWrapper(ax, android.R.style.Theme_Material_NoActionBar)
        val editor = ReplyPanel(themed, message, submit, ::closeReply)
        host.removeCallbacks(expiry)
        panel = editor
        // Invalidate old frame IDs before the keyboard can receive any input.
        editingChanged()
        // Keep the original window and its token throughout the touch-to-IME transition.
        wm.updateViewLayout(host, messageWindow(true))
        messages.visibility = View.GONE
        host.addView(editor, MATCH_PARENT, WRAP_CONTENT)
        editor.focusInput()
    }

    private fun closeReply() {
        val editor = panel ?: return
        editor.windowInsetsController?.hide(WindowInsets.Type.ime())
        host.removeView(editor)
        panel = null
        wm.updateViewLayout(host, messageWindow(false))
        messages.visibility = View.VISIBLE
        advance()
        editingChanged()
    }

    fun connected(voice: Boolean) {
        if (voice) pointer.greet() else pointer.finishConnecting()
    }

    fun dismissGreeting() = pointer.dismissGreeting()

    fun announce(value: String): Boolean {
        if (value.length > 8192 || value.isBlank() || !host.isAttachedToWindow) return false
        val text = value.trim()
        if (text == (pending.lastOrNull() ?: current)) return true
        pointer.dismissGreeting()
        if (pending.size >= 64) pending.removeFirst()
        pending.addLast(text)
        if (current == null) advance() else updateCount()
        return true
    }

    private fun updateCount() {
        next.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
        if (pending.isNotEmpty()) next.text = ax.getString(R.string.next_response, pending.size)
    }

    private fun advance() {
        if (editing) return
        host.removeCallbacks(expiry)
        val text = pending.removeFirstOrNull()
        current = text
        updateCount()
        if (text == null) {
            banner.dismiss()
            host.visibility = View.INVISIBLE
            return
        }
        host.visibility = View.VISIBLE
        banner.show(text, persistent = true)
        host.postDelayed(expiry, announcementMs)
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            return true
        }
        // Text annotations were previously pixels on the non-touchable drawing layer.
        val caption = params.optString("text")
        if (caption.isNotEmpty()) return announce(caption)
        return ink.add(params, width, height).also { if (it) pointer.dismissGreeting() }
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        pointer.point(x, y, press, travelMs)
    }

    fun targetChanged(available: Boolean) {
        ink.clear()
        pointer.targetChanged(available)
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        close()
        val icon = ax.getDrawable(R.drawable.cursor)!!.apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xff101014.toInt())
                cornerRadius = dp(32).toFloat()
                setStroke(maxOf(1, dp(1) - 1), 0x55ffffff)
            }
            text = message
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(7)
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Joyride session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        host.removeCallbacks(expiry)
        pending.clear()
        current = null
        panel?.windowInsetsController?.hide(WindowInsets.Type.ime())
        panel = null
        targetChanged(false)
        if (host.parent != null) wm.removeViewImmediate(host)
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }
}
