package inc.`fun`.joyride.skydive

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class SessionReplyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun replyUsesSystemInputAndDoesNotLaunchAnActivity() {
        val action = SessionReply.action(context, "first")
        assertTrue(action.actionIntent.isBroadcast)
        assertFalse(action.actionIntent.isImmutable)
        assertTrue(action.isAuthenticationRequired)
        assertEquals(Notification.Action.SEMANTIC_ACTION_REPLY, action.semanticAction)
        assertTrue(requireNotNull(action.remoteInputs).single().allowFreeFormInput)
        assertNotEquals(action.actionIntent, SessionReply.action(context, "second").actionIntent)
    }

    @Test fun onlyTheOriginalSessionCanReadTheReply() {
        val inputs = requireNotNull(SessionReply.action(context, "first").remoteInputs)
        val intent = Intent(context, SessionReply::class.java)
            .setAction("inc.fun.joyride.REPLY").setIdentifier("first")
        val results = Bundle().apply { putCharSequence(inputs.single().resultKey, "  내일 일정도\n확인해 줘  ") }
        RemoteInput.addResultsToIntent(inputs, intent, results)
        assertEquals("내일 일정도\n확인해 줘", SessionReply.read(intent, "first"))
        assertNull(SessionReply.read(intent, "second"))
        assertNull(SessionReply.read(intent.setAction("other"), "first"))
    }
}
