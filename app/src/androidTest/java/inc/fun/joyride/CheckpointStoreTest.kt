package inc.`fun`.joyride.skydive

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CheckpointStoreTest {
    @Test fun encryptedRoundTripCoalescingTamperAndErase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "joyride.test.checkpoint"
        val slot = CheckpointSlot(name)
        val disk = File(context.noBackupFilesDir, name)
        val value = """{"goal":"다음 일정 확인 🗓","result":"confirm before sending"}"""
        try {
            slot.clear(context)
            assertNull(slot.read(context))
            assertFalse(slot.exists(context))
            repeat(200) { slot.save(context, """{"step":$it}""") }
            slot.save(context, value)
            assertTrue(slot.exists(context))
            assertEquals(value, slot.read(context))
            assertFalse(slot.saveFailed)
            val encrypted = disk.readBytes()
            assertFalse(encrypted.decodeToString().contains("confirm before sending"))

            // A separate instance must recover the snapshot using only disk and Keystore.
            val reader = CheckpointSlot(name)
            assertTrue(reader.exists(context))
            assertEquals(value, reader.read(context))
            slot.save(context, value)
            assertEquals(value, slot.read(context))
            assertFalse(encrypted.contentEquals(disk.readBytes()))
            encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
            disk.writeBytes(encrypted)
            assertNull(reader.read(context))
            disk.writeBytes(byteArrayOf(1, 2))
            assertNull(reader.read(context))

            repeat(200) { slot.save(context, value) }
            slot.clear(context)
            assertFalse(slot.exists(context))
            assertNull(reader.read(context))
            assertFalse(disk.exists())
            assertFalse(slot.saveFailed)
        } finally {
            slot.clear(context)
        }
    }
}
