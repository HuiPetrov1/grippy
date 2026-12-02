// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: what is said to the person's Fitboard while the camera is open, in the words of
// Fitboard's live protocol (fitboard repo, docs/live-protocol.md, v1). No Android in here. Not part of upstream.

package app.grippy.fitboard

import app.grippy.camera.FatigueState
import app.grippy.camera.LiveOut
import app.grippy.camera.LiveRef
import app.grippy.camera.LiveRep
import app.grippy.camera.LiveSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The protocol's messages, as JSON text. */
object LiveMessages {
    fun set(
        id: String, phase: String, exercise: String, kg: Double?, side: String?, index: Int, of: Int,
        inMs: Int?, restMs: Int?, tracking: String, fps: Int,
    ): String = buildJsonObject {
        put("t", "set"); put("id", id); put("phase", phase); put("exercise", exercise)
        put("kg", kg?.let { JsonPrimitive(it) } ?: JsonNull)
        put("side", side?.let { JsonPrimitive(it) } ?: JsonNull)
        if (index > 0) put("index", index)
        if (of > 0) put("of", of)
        if (inMs != null) put("inMs", inMs)
        if (restMs != null) put("restMs", restMs)
        put("tracking", tracking); put("fps", fps)
    }.toString()

    fun samples(ms: List<Int>, y: List<Double>): String = buildJsonObject {
        put("t", "s")
        put("ms", JsonArray(ms.map { JsonPrimitive(it) }))
        put("y", JsonArray(y.map { JsonPrimitive(it) }))
    }.toString()

    fun ref(r: LiveRef): String = buildJsonObject {
        put("t", "ref"); put("lo", r.lo); put("hi", r.hi); put("cm", r.cm?.let { JsonPrimitive(it) } ?: JsonNull)
    }.toString()

    private fun repFields(r: LiveRep): Map<String, JsonElement> = linkedMapOf(
        "n" to JsonPrimitive(r.n), "ms" to JsonPrimitive(r.ms), "dur" to JsonPrimitive(r.dur),
        "up" to num(r.up), "down" to num(r.down), "rom" to num(r.rom), "speed" to num(r.speed),
    )

    fun rep(r: LiveRep): String = JsonObject(linkedMapOf<String, JsonElement>("t" to JsonPrimitive("rep")) + repFields(r)).toString()

    fun fatigue(f: FatigueState): String = buildJsonObject {
        put("t", "fatigue"); put("ms", f.ms); put("level", f.level); put("zone", f.zone.key)
        put("repsLeft", f.repsLeft?.let { JsonPrimitive(it) } ?: JsonNull)
        put("slow", f.slow); put("romLoss", f.romLoss); put("note", f.note)
    }.toString()

    fun end(id: String, count: Int, ms: Int, s: LiveSummary): String = buildJsonObject {
        put("t", "end"); put("id", id); put("reps", count); put("ms", ms)
        put("list", buildJsonArray { for (r in s.reps) add(JsonObject(repFields(r))) })
        put("summary", buildJsonObject {
            put("avgDur", num(s.avgDur)); put("bestUp", num(s.bestUp)); put("slow", num(s.slow))
            put("rom", num(s.rom)); put("level", num(s.level)); put("verdict", s.verdict)
        })
    }.toString()

    const val BYE = """{"t":"bye"}"""
    const val PONG = """{"t":"pong"}"""

    private fun num(n: Number?): JsonElement = n?.let { JsonPrimitive(it) } ?: JsonNull
}

/** Where what is said about the set goes (the WebSocket, or a test's list). */
interface LiveSink {
    /** [droppable]: worth sending only fresh (samples): may be dropped when the network is behind. */
    fun text(json: String, droppable: Boolean = false)
}

/**
 * The set's state for the TV: its phases (ready → countdown → counting → done → ready …, then bye), the heartbeat,
 * and the measurements batched. Times in ms of the camera phone's elapsed clock ([now]). Every method is safe from
 * any thread.
 */
class LiveSession(private val sink: LiveSink, private val now: () -> Long) {
    private var id = "open-${now()}"
    private var phase = "ready"
    private var exercise = ""
    private var kg: Double? = null
    private var side: String? = null
    private var index = 0
    private var of = 0
    private var countdownEnds = 0L
    private var endedAt: Long? = null
    private var doneUntil = 0L
    private var tracking = "none"
    private var fps = 0
    private var next: (() -> Unit)? = null
    private var lastSetAt = Long.MIN_VALUE / 2
    private var lastRef: String? = null
    private var setStart = 0L
    private val ms = ArrayList<Int>()
    private val ys = ArrayList<Double>()
    private var flushedAt = 0L
    private var closed = false
    /** Whether anyone watches: with nobody, the samples are not sent (the protocol allows it), the rest is. */
    @Volatile var viewers = 0

    /** The camera opened. */
    @Synchronized fun opened(name: String) {
        if (name.isNotEmpty() && exercise.isEmpty()) exercise = name
        sendSet()
    }

    /** What the main phone says comes next, or that a countdown started ([countdownMs] > 0). */
    @Synchronized fun plan(name: String, kg: Double?, side: String?, index: Int, of: Int, countdownMs: Int) {
        if (phase == "counting") return
        if (phase == "done" && countdownMs <= 0) {
            // The set that just ended stays on the screen a moment; what comes next shows with "ready".
            next = { exercise = name; this.kg = kg; this.side = side; this.index = index; this.of = of }
            return
        }
        next = null
        exercise = name; this.kg = kg; this.side = side; this.index = index; this.of = of
        if (countdownMs > 0) {
            id = newId()
            phase = "countdown"
            countdownEnds = now() + countdownMs
        }
        sendSet()
    }

    /** Counting began (the set's clock is 0 now). */
    @Synchronized fun counting(name: String?) {
        if (phase != "countdown") id = newId()
        if (!name.isNullOrEmpty() && exercise.isEmpty()) exercise = name
        phase = "counting"
        setStart = now()
        ms.clear(); ys.clear()
        lastRef = null
        sendSet()
    }

    /** Where the camera stands: what it follows and how fast it looks. Sent with the heartbeat. */
    @Synchronized fun status(tracking: String, fps: Int) {
        val changed = tracking != this.tracking
        this.tracking = tracking; this.fps = fps
        if (changed) sendSet()
    }

    /** The measurements of the set ([LiveSet]'s output). */
    @Synchronized fun live(outs: List<LiveOut>) {
        if (phase != "counting") return
        for (o in outs) when (o) {
            is LiveOut.Samples -> { for (i in o.ms.indices) { ms += o.ms[i]; ys += o.y[i] } }
            is LiveOut.Ref -> { flush(); lastRef = LiveMessages.ref(o.ref); sink.text(lastRef!!) }
            is LiveOut.Rep -> { flush(); sink.text(LiveMessages.rep(o.rep)) }
            is LiveOut.Tired -> sink.text(LiveMessages.fatigue(o.state))
        }
        if (ms.size >= MAX_BATCH) flush()
    }

    /** The set ended: the phone's final word, then "done"; it turns to "ready" (resting) by itself. */
    @Synchronized fun ended(outs: List<LiveOut>, summary: LiveSummary, count: Int, durationMs: Int) {
        if (phase != "counting") return
        live(outs)
        flush()
        sink.text(LiveMessages.end(id, count, durationMs, summary))
        phase = "done"
        endedAt = now()
        doneUntil = now() + DONE_MS
        sendSet()
    }

    /** About 5 times a second: the batched samples, the heartbeat, and phases that end by time. */
    @Synchronized fun tick() {
        if (closed) return
        val t = now()
        if (phase == "counting" && t - flushedAt >= FLUSH_MS) flush()
        if (phase == "done" && t >= doneUntil) { phase = "ready"; next?.invoke(); next = null; sendSet() }
        if (phase == "countdown" && t >= countdownEnds + COUNTDOWN_GRACE_MS) { phase = "ready"; sendSet() }   // the set never began
        if (t - lastSetAt >= HEARTBEAT_MS) sendSet()
    }

    /** The connection came back: the current set and the reference again (the protocol's resume). */
    @Synchronized fun reconnected() {
        sendSet()
        lastRef?.let { if (phase == "counting") sink.text(it) }
    }

    /** The camera is closing. */
    @Synchronized fun close() {
        if (closed) return
        if (phase == "counting") flush()
        closed = true
        sink.text(LiveMessages.BYE)
    }

    val counting: Boolean @Synchronized get() = phase == "counting"

    private fun flush() {
        flushedAt = now()
        if (ms.isEmpty()) return
        // With nobody watching the samples are left out; a big catch-up (the first reps' heights) is cut in pieces.
        if (viewers > 0) {
            var from = 0
            while (from < ms.size) {
                val to = minOf(ms.size, from + MAX_BATCH)
                sink.text(LiveMessages.samples(ms.subList(from, to), ys.subList(from, to)), droppable = true)
                from = to
            }
        }
        ms.clear(); ys.clear()
    }

    private fun sendSet() {
        if (closed) return
        val t = now()
        val text = LiveMessages.set(
            id, phase, exercise, kg, side, index, of,
            inMs = if (phase == "countdown") (countdownEnds - t).coerceAtLeast(0).toInt() else null,
            restMs = if (phase == "ready") endedAt?.let { (t - it).toInt() } else null,
            tracking = tracking, fps = fps,
        )
        lastSetAt = t
        sink.text(text)
    }

    private var made = 0
    private fun newId(): String = "${System.currentTimeMillis()}-${++made}"

    companion object {
        const val FLUSH_MS = 200L
        const val HEARTBEAT_MS = 2_000L
        const val DONE_MS = 6_000L
        const val COUNTDOWN_GRACE_MS = 4_000L
        /** Samples per `s` message: 150 × ~14 characters stays far under the protocol's 16 KB. */
        const val MAX_BATCH = 150
    }
}
