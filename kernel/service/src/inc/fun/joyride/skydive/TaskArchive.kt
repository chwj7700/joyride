package inc.`fun`.joyride.skydive

import android.content.Context
import java.util.UUID

/** A sign-in (including an account switch) gets a new scope. Normal token
 * refreshes preserve the scope and never write credentials to a checkpoint. */
internal class TaskArchive(context: Context) {
    private val app = context.applicationContext
    private val account = app.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val owner = synchronized(account) {
        if (!account.contains("session")) null
        else account.getString("checkpointOwner", null) ?: UUID.randomUUID().toString().also {
            account.edit().putString("checkpointOwner", it).apply()
        }
    }
    private fun current() = owner != null && account.contains("session") &&
        account.getString("checkpointOwner", null) == owner

    fun memory() = SessionMemory(write = { task ->
        if (current()) CheckpointStore.save(app, task.encode(requireNotNull(owner)))
    }, erase = { if (current()) CheckpointStore.clear(app) })

    /** Blocking read on the preview or WebRTC worker. Only the exact reviewed
     * revision may cross the screen-sharing permission flow. */
    fun read(revision: String? = null): TaskCheckpoint? {
        if (!current()) return null
        val raw = CheckpointStore.read(app) ?: return null
        return TaskCheckpoint.decode(raw, requireNotNull(owner))?.takeIf {
            current() && (revision == null || revision == it.revision)
        }
    }
}
