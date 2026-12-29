package inc.`fun`.joyride.skydive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

internal object CheckpointStore : CheckpointSlot("joyride.checkpoint.v1")

/** One encrypted snapshot. Never keep a plaintext cache after the write finishes. */
internal open class CheckpointSlot(private val name: String) {
    private companion object {
        const val MAX_BYTES = 128 * 1024
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        val io = Executors.newSingleThreadExecutor()
    }

    @Volatile var saveFailed = false
        private set

    private class Update(var value: String)
    private var pending: Update? = null
    private var generation = 0L
    @Volatile private var present: Boolean? = null

    // Presence is only a hint for the home menu. Resume always authenticates the file.
    fun exists(context: Context): Boolean {
        present?.let { return it }
        val found = runCatching { file(context).baseFile.isFile }.getOrDefault(false)
        return synchronized(this) { present ?: found.also { present = it } }
    }

    // Collapse bursts of touch results. Keystore and filesystem operations never
    // run under this lock or on the thread dispatching the phone command.
    @Synchronized fun save(context: Context, value: String) {
        pending?.let {
            it.value = value
            return
        }
        val app = context.applicationContext
        val update = Update(value)
        pending = update
        present = true
        val version = ++generation
        io.execute {
            val snapshot = synchronized(this) {
                if (pending === update) pending = null
                update.value
            }
            try {
                write(file(app), snapshot)
                saveFailed = false
            } catch (_: Exception) {
                // An older snapshot could incorrectly imply an action is still due.
                saveFailed = true
                synchronized(this) { if (generation == version) present = false }
                runCatching { erase(app) }
            }
        }
    }

    // A read or clear is a barrier: seal the previous update and enqueue the
    // operation before another save can join it. Wait only outside the lock.
    private fun <T> barrier(clearing: Boolean = false, block: () -> T): T {
        val result = synchronized(this) {
            pending = null
            if (clearing) {
                ++generation
                present = false
            }
            io.submit(Callable { block() })
        }
        return result.get()
    }

    fun read(context: Context): String? = barrier {
        if (saveFailed) return@barrier null
        try {
            val bytes = file(context).openRead().use {
                val size = it.channel.size() - IV_BYTES - TAG_BYTES
                if (size !in 1L..MAX_BYTES.toLong()) return@barrier null
                it.readBytes()
            }
            val key = keys().getKey(name, null) ?: return@barrier null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString(throwOnInvalidSequence = true)
        } catch (_: Exception) {
            // Missing, truncated, unauthenticated or inaccessible snapshots cannot resume.
            null
        }
    }

    fun clear(context: Context) = barrier(clearing = true) {
        saveFailed = runCatching { erase(context) }.isFailure
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, name))
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun erase(context: Context) {
        try {
            val file = file(context)
            file.delete()
            check(!file.baseFile.exists())
        } finally {
            keys().deleteEntry(name)
        }
    }

    private fun write(file: AtomicFile, value: String) {
        val data = value.encodeToByteArray(throwOnInvalidSequence = true)
        require(data.size in 1..MAX_BYTES)
        val key = keys().getKey(name, null) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(name, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(BLOCK_MODE_GCM)
                .setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val bytes = cipher.iv + cipher.doFinal(data)
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
        // AtomicFile can log a rename failure without throwing.
        check(file.readFully().contentEquals(bytes))
    }
}
