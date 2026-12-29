package inc.`fun`.joyride.skydive

import org.json.JSONObject

/** In-memory only. The activity and protocol worker share one instance per session.
 * Never learn instructions from remote labels, screen contents or executed keystrokes. */
internal class SessionMemory {
    companion object {
        const val INPUT_LIMIT = 8192
        const val NOTE_LIMIT = 512
        private const val CONTEXT_LIMIT = 1536
        private const val HEADER = "Session reference only. Do not replay previous actions. Latest request takes precedence.\n"
        private const val REQUEST = "\nCurrent request:\n"
    }

    data class Snapshot(val enabled: Boolean, val note: String, val excerpts: List<String>,
        val accepted: Int, val succeeded: Int, val skipped: Int, val failed: Int, val omitted: Int)

    private var enabled = false
    private var note = ""
    private val excerpts = mutableListOf<String>()
    private var accepted = 0
    private var succeeded = 0
    private var skipped = 0
    private var failed = 0
    private var omitted = 0
    private var closed = false

    @Synchronized fun snapshot() = Snapshot(enabled, note, excerpts.toList(), accepted,
        succeeded, skipped, failed, omitted)

    @Synchronized fun configure(remember: Boolean, pinned: String = "") {
        if (closed) return
        require(pinned.length <= NOTE_LIMIT)
        enabled = remember
        note = pinned.trim()
        if (!enabled) excerpts.clear()
    }

    @Synchronized fun close() {
        closed = true
        enabled = false
        note = ""
        excerpts.clear()
    }

    @Synchronized fun recordInput(original: String) {
        if (closed) return
        accepted++
        if (!enabled) return
        val excerpt = compactText(original, 320)
        if (excerpt.isEmpty() || excerpt == excerpts.firstOrNull()) return
        excerpts.remove(excerpt)
        // Retain the original goal and the last three distinct accepted directions.
        if (excerpts.size == 4) excerpts.removeAt(1)
        excerpts.add(excerpt)
    }

    @Synchronized fun recordResult(status: String) {
        if (closed) return
        when (status) {
            "succeeded" -> succeeded++
            "skipped" -> skipped++
            "failed" -> failed++
        }
    }

    @Synchronized fun prepare(original: String): String {
        if (closed || (note.isEmpty() && excerpts.isEmpty())) return original
        val limit = minOf(CONTEXT_LIMIT, INPUT_LIMIT - original.length) - HEADER.length - REQUEST.length
        val lines = mutableListOf<String>()
        var space = limit
        fun add(key: String, value: String): Boolean {
            val line = key + JSONObject.quote(value)
            if (line.length > space) return false
            space -= line.length + 1
            lines.add(line)
            return true
        }
        // Never cut a pinned constraint or the new message to make room for history.
        if (note.isNotEmpty() && !add("Pinned note: ", note)) {
            omitted++
            return original
        }
        if (enabled && excerpts.isNotEmpty()) {
            val now = compactText(original, 320)
            val previous = excerpts.withIndex().filter { it.value != now }
            // Always label the order, even when prioritizing the latest correction.
            val ranked = (listOfNotNull(previous.lastOrNull()) + previous).distinct()
            for ((index, text) in ranked) {
                if (!add(if (index == 0) "Original goal: " else "Earlier request #$index: ", text)) {
                    omitted++
                    break
                }
            }
        }
        if (lines.isEmpty()) return original
        return HEADER + lines.joinToString("\n") + REQUEST + original
    }
}

/** Extractive, not generative. Keep boundaries and explicit constraint lines in source order. */
internal fun compactText(source: String, limit: Int): String {
    require(limit >= 64)
    val original = source.trim()
    if (original.length <= limit) return original
    val lines = original.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    val joined = lines.joinToString("\n")
    if (joined.length <= limit) return joined
    val gap = "\n…\n"
    val important = lines.asSequence().drop(1).take((lines.size - 2).coerceAtLeast(0))
        .filter { it.length <= limit / 3 && constraint.containsMatchIn(it) }
        .take(12).toList()
    val chosen = mutableListOf<String>()
    var budget = limit / 3
    for (line in important) {
        if (line.length + gap.length > budget) continue
        budget -= line.length + gap.length
        chosen.add(line)
    }
    val room = limit - gap.length - chosen.sumOf { it.length + gap.length }
    val head = room / 2
    val tail = room - head
    val prefix = joined.take(head).trimEnd { it.isHighSurrogate() }
    val suffix = joined.takeLast(tail).trimStart { it.isLowSurrogate() }
    val extra = chosen.filter { !prefix.contains(it) && !suffix.contains(it) }
    return prefix + gap + (if (extra.isEmpty()) "" else extra.joinToString(gap) + gap) + suffix
}

private val constraint = Regex("금지|하지 마|반드시|제외|조건|목표|필수|\\b(must|never|avoid|only|except|do not|goal)\\b",
    RegexOption.IGNORE_CASE)
