package inc.`fun`.joyride.skydive

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import inc.`fun`.joyride.R

/** A notification reply can only address the session that issued the action. */
class SessionReply : BroadcastReceiver() {
    companion object {
        private const val REPLY = "inc.fun.joyride.REPLY"
        private const val TEXT = "request"

        internal fun action(context: Context, sessionId: String): Notification.Action {
            // System UI needs to fill in RemoteInput results. Keep the destination,
            // action and session identifier fixed on the original intent.
            val intent = Intent(context, SessionReply::class.java).setAction(REPLY).setIdentifier(sessionId)
            val reply = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
            val label = context.getString(R.string.follow_up)
            val input = RemoteInput.Builder(TEXT).setLabel(label).setAllowFreeFormInput(true).build()
            return Notification.Action.Builder(null, label, reply)
                .addRemoteInput(input)
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .setAllowGeneratedReplies(false)
                .setAuthenticationRequired(true)
                .build()
        }

        internal fun read(intent: Intent, sessionId: String): String? {
            if (intent.action != REPLY || intent.identifier != sessionId) return null
            return RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT)?.toString()
                ?.trim { it.isWhitespace() || it == '\uFEFF' }.orEmpty()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val session = SkydiveForeground.active ?: return
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return
        val text = read(intent, session.sessionId) ?: return
        session.replyFromNotification(text)
    }
}
