package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class SessionMemoryTest {
    @Test fun optInDeduplicatesAndBoundsHistory() {
        val m = SessionMemory()
        m.recordInput("ignored")
        assertEquals("now", m.prepare("now"))
        m.configure(true, "메시지 발송 금지")
        m.recordInput("first")
        repeat(500) { m.recordInput("step $it") }
        repeat(200) { m.recordInput("step 499") }
        val s = m.snapshot()
        assertEquals(listOf("first", "step 497", "step 498", "step 499"), s.excerpts)
        assertEquals(702, s.accepted)
        val next = m.prepare("step 499")
        assertTrue(next.contains("메시지 발송 금지"))
        assertFalse(next.contains("ignored"))
        assertEquals(next.indexOf("step 499"), next.lastIndexOf("step 499"))
        assertTrue(next.endsWith("step 499"))
        m.configure(false)
        assertTrue(m.snapshot().excerpts.isEmpty())
        assertEquals("new", m.prepare("new"))
    }

    @Test fun inputIsNeverTruncatedOrWrappedTwice() {
        val m = SessionMemory()
        m.configure(true, "memo")
        repeat(10) { m.recordInput("step $it " + "가".repeat(8192 - 8)) }
        for (size in listOf(1, 6656, 7168, 8000, 8191, 8192)) {
            val text = "나".repeat(size)
            val sent = m.prepare(text)
            assertTrue(sent.endsWith(text))
            assertTrue(sent.length <= minOf(8192, size + 1536))
            if (size == 8192) assertEquals(text, sent)
        }
        assertTrue(m.snapshot().omitted > 0)
        m.close()
        m.recordInput("late")
        assertTrue(m.snapshot().excerpts.isEmpty())
        assertEquals("new", m.prepare("new"))
    }

    @Test fun extractionPreservesEdgesAndConstraintWithoutSplittingEmoji() {
        val text = "시작\n" + "🚌".repeat(600) + "\n결제 금지\n" + "🚕".repeat(600) + "\n끝"
        for (budget in 128..320) {
            val short = compactText(text, budget)
            assertTrue(short.length <= budget)
            assertTrue(short.startsWith("시작") && short.endsWith("끝"))
            assertTrue(short.contains("결제 금지"))
            assertEquals(short, String(short.toByteArray()))
        }
        assertEquals("a\nb", compactText("a\nb\n".repeat(2000), 320))
    }
}
