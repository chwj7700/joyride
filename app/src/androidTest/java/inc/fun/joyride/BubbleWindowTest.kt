package inc.`fun`.joyride.skydive

import android.app.UiAutomation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.R
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Requires a disposable emulator with Joyride Controls enabled by the test runner. */
class BubbleWindowTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
    private fun visible() = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap(::views).filter { it.isShown && it.width > 0 }

    private fun await(label: String, test: () -> Boolean) {
        repeat(100) {
            var ok = false
            driver.runOnMainSync { ok = test() }
            if (ok) return
            SystemClock.sleep(100)
        }
        fail("Timed out waiting for $label")
    }

    @Test fun tapThroughWindowManager() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("overlayEmulator") == "true")
        val ui = driver.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun tap(find: () -> View?) {
            var x = 0f
            var y = 0f
            await("touch target") {
                val v = find() ?: return@await false
                val pos = IntArray(2)
                v.getLocationOnScreen(pos)
                x = pos[0] + v.width / 2f
                y = pos[1] + v.height / 2f
                true
            }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(ui.injectInputEvent(event, true)) } finally { event.recycle() }
                SystemClock.sleep(70)
            }
        }
        fun banner() = visible().filterIsInstance<SkydiveAnnouncement>().firstOrNull { it.isClickable }
        fun showing(text: String) = banner()?.contentDescription?.startsWith(text) == true
        await("accessibility service") { SkydiveWindows.instance != null }
        lateinit var overlay: SkydiveOverlays
        var sent = ""
        driver.runOnMainSync {
            overlay = SkydiveOverlays(checkNotNull(SkydiveWindows.instance), 15000, { sent = it; true }) {}
        }
        try {
            driver.waitForIdleSync()
            driver.runOnMainSync {
                assertTrue(overlay.announce("First"))
                assertTrue(overlay.draw(JSONObject("""{"text":"Second","xy":[10,10],"size":18}"""), 540, 960))
                assertTrue(overlay.announce("Third"))
                overlay.targetChanged(true)
                overlay.draw(JSONObject("""{"clear":true}"""), 540, 960)
            }
            await("first response") { showing("First") }
            SystemClock.sleep(500)
            tap { banner() }
            await("keyboard and focused reply field") {
                visible().filterIsInstance<EditText>().any {
                    it.hasFocus() && it.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                }
            }
            driver.runOnMainSync { visible().filterIsInstance<EditText>().single().setText("내일도 알려 줘") }
            tap { visible().filterIsInstance<Button>().firstOrNull { it.text == it.context.getString(R.string.send_follow) } }
            await("second response") { sent == "내일도 알려 줘" && showing("Second") }
            SystemClock.sleep(500)
            tap { banner() }
            await("second reply") { visible().any { it is EditText && it.hasFocus() } }
            tap { visible().filterIsInstance<Button>().firstOrNull { it.text == it.context.getString(android.R.string.cancel) } }
            await("third response") { showing("Third") }
            assertEquals("내일도 알려 줘", sent)
        } finally { driver.runOnMainSync { overlay.close() } }
    }
}
