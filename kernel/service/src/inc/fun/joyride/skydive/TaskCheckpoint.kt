package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A bounded, chronological account of observed events. No screenshots, field
 * values, key arguments, raw command payloads, or server session credentials. */
internal data class TaskCheckpoint(
    val revision: String = "",
    val updated: Long = 0,
    val note: String = "",
    val requests: List<Request> = emptyList(),
    val steps: List<Step> = emptyList(),
    val pending: Step? = null,
    val accepted: Int = 0,
    val succeeded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val activeTurn: Int = requests.lastOrNull()?.turn ?: 0
) {
    data class Request(val turn: Int, val text: String)
    data class Step(val turn: Int, val action: String, val status: String,
                    val app: String = "", val count: Int = 1, val report: String = "") {
        fun json() = JSONObject().put("turn", turn).put("action", action).put("status", status).apply {
            if (count > 1) put("count", count)
            if (app.isNotEmpty()) put("app", app)
            if (report.isNotEmpty()) put("unverified_report", report)
        }

        fun reference(): String {
            val prefix = "#$turn "
            if (report.isNotEmpty()) return prefix + "Agent report (unverified) " + JSONObject.quote(report)
            return prefix + (if (app.isEmpty()) "" else "$app ") + "$action $status" +
                (if (count > 1) " ×$count" else "")
        }
    }

    val hasContent get() = requests.isNotEmpty() || steps.isNotEmpty() || pending != null || note.isNotBlank()

    fun stamped() = copy(revision = UUID.randomUUID().toString(), updated = System.currentTimeMillis())

    fun append(step: Step): TaskCheckpoint {
        val last = steps.lastOrNull()
        if (last != null && last.copy(count = 1) == step) {
            if (step.report.isNotEmpty()) return this
            return copy(steps = steps.dropLast(1) + last.copy(count = last.count + 1))
        }
        // Keep meaningful milestones even after many taps, waits or key events.
        val all = steps + step
        val keep = all.indices.filter { all[it].report.isEmpty() }.takeLast(8).toMutableSet()
        all.indices.filter { all[it].report.isNotEmpty() }.takeLast(3).forEach { keep.add(it) }
        for (status in listOf("failed", "skipped", "unknown"))
            all.indexOfLast { it.status == status }.takeIf { it >= 0 }?.let { keep.add(it) }
        return copy(steps = all.filterIndexed { i, _ -> i in keep })
    }

    fun encode(owner: String): String = JSONObject()
        .put("version", 1).put("owner", owner).put("revision", revision).put("updated", updated)
        .put("note", note).put("accepted", accepted).put("activeTurn", activeTurn).put("succeeded", succeeded)
        .put("skipped", skipped).put("failed", failed)
        .put("requests", JSONArray().apply {
            requests.forEach { put(JSONObject().put("turn", it.turn).put("text", it.text)) }
        })
        .put("steps", JSONArray().apply { steps.forEach { put(it.json()) } })
        .put("pending", pending?.json()).toString()

    companion object {
        val actions = setOf("tap", "long_press", "drag", "scroll", "text", "key", "back", "search",
            "move", "hold", "release", "wait", "ink", "reply", "stop", "hangup", "other")
        val packagePattern = Regex("[a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)*")

        fun decode(raw: String, owner: String): TaskCheckpoint? = runCatching {
            val doc = JSONObject(raw)
            require(doc.getInt("version") == 1 && owner.isNotBlank() && doc.getString("owner") == owner)
            val accepted = doc.getInt("accepted")
            fun turn(o: JSONObject) = o.getInt("turn").also { require(it in 0..accepted) }
            fun parse(o: JSONObject): Step {
                val step = Step(turn(o), o.getString("action"), o.getString("status"),
                    o.optString("app", ""), o.optInt("count", 1), o.optString("unverified_report", ""))
                require(step.action in actions && step.count > 0 && step.report.length <= 384)
                require(step.status in setOf("succeeded", "failed", "skipped", "unknown", "reported"))
                require((step.status == "reported") == step.report.isNotEmpty())
                require(step.app.isEmpty() || (step.app.length <= 128 && packagePattern.matches(step.app)))
                return step
            }
            val requests = doc.getJSONArray("requests")
            val steps = doc.getJSONArray("steps")
            require(!doc.has("pending") || doc.optJSONObject("pending") != null)
            require(requests.length() <= 4 && steps.length() <= 14)
            val saved = TaskCheckpoint(UUID.fromString(doc.getString("revision")).toString(), doc.getLong("updated"),
                doc.getString("note"), List(requests.length()) { i ->
                    val o = requests.getJSONObject(i)
                    Request(turn(o), o.getString("text").also { require(it.length in 1..320) })
                }, List(steps.length()) { parse(steps.getJSONObject(it)) },
                doc.optJSONObject("pending")?.let { parse(it).also { s -> require(s.status == "unknown") } },
                accepted, doc.getInt("succeeded"), doc.getInt("skipped"), doc.getInt("failed")).also {
                require(it.updated > 0 && it.note.length <= SessionMemory.NOTE_LIMIT && it.hasContent)
                require(minOf(it.accepted, it.succeeded, it.skipped, it.failed) >= 0)
            }
            val current = doc.optInt("activeTurn", saved.activeTurn)
            require(current == 0 && saved.requests.isEmpty() || saved.requests.any { it.turn == current })
            saved.copy(activeTurn = current)
        }.getOrNull()
    }
}
