// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: what is said to the person's Fitboard while the camera is open, in the words of
// Fitboard's live protocol (fitboard repo, docs/live-protocol.md, 1.1). No Android in here. Not part of upstream.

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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.TreeMap

/** The protocol's messages, as JSON text. */
object LiveMessages {
    fun set(
        id: String, phase: String, exercise: String, kg: Double?, side: String?, index: Int, of: Int,
        inMs: Int?, restMs: Int?, tracking: String, fps: Int,
        count: Int? = null, seen: Boolean? = null, hint: String? = null,
    ): String = buildJsonObject {
        put("t", "set"); put("id", id); put("phase", phase); put("exercise", exercise)
        put("kg", kg?.let { JsonPrimitive(it) } ?: JsonNull)
        put("side", side?.let { JsonPrimitive(it) } ?: JsonNull)
        if (index > 0) put("index", index)
        if (of > 0) put("of", of)
        if (inMs != null) put("inMs", inMs)
        if (restMs != null) put("restMs", restMs)
        put("tracking", tracking); put("fps", fps)
        if (count != null) put("count", count)
        if (seen != null) put("seen", seen)
        if (!hint.isNullOrBlank()) put("hint", hint)
    }.toString()

    fun samples(ms: List<Int>, y: List<Double>): String = buildJsonObject {
        put("t", "s")
        put("ms", JsonArray(ms.map { JsonPrimitive(it) }))
        put("y", JsonArray(y.map { JsonPrimitive(it) }))
    }.toString()

    fun ref(r: LiveRef): String = buildJsonObject {
        put("t", "ref"); put("lo", r.lo); put("hi", r.hi); put("cm", r.cm?.let { JsonPrimitive(it) } ?: JsonNull)
    }.toString()

    internal fun repFields(r: LiveRep): Map<String, JsonElement> = linkedMapOf(
        "n" to JsonPrimitive(r.n), "ms" to JsonPrimitive(r.ms), "dur" to JsonPrimitive(r.dur),
        "up" to num(r.up), "down" to num(r.down), "rom" to num(r.rom), "speed" to num(r.speed),
    )

    /** The bare rep of 1.1: sent the instant the count goes up, before it is measured. */
    internal fun bareFields(n: Int, ms: Int): Map<String, JsonElement> = linkedMapOf("n" to JsonPrimitive(n), "ms" to JsonPrimitive(ms))

    fun rep(r: LiveRep): String = rep(repFields(r))
    fun rep(n: Int, ms: Int): String = rep(bareFields(n, ms))
    internal fun rep(fields: Map<String, JsonElement>): String =
        JsonObject(linkedMapOf<String, JsonElement>("t" to JsonPrimitive("rep")) + fields).toString()

    fun fatigue(f: FatigueState): String = buildJsonObject {
        put("t", "fatigue"); put("ms", f.ms); put("level", f.level); put("zone", f.zone.key)
        put("repsLeft", f.repsLeft?.let { JsonPrimitive(it) } ?: JsonNull)
        put("slow", f.slow); put("romLoss", f.romLoss); put("note", f.note)
    }.toString()

    fun end(id: String, count: Int, ms: Int, s: LiveSummary): String =
        end(id, count, ms, s, s.reps.map { repFields(it) })

    /**
     * [list]: the reps, oldest first. Only the last [END_MAX_REPS] go in, fewer if that is still not under
     * [END_MAX_CHARS] (1.1: `end` stays under 16 KB; `reps` is the true total all the same).
     */
    fun end(id: String, count: Int, ms: Int, s: LiveSummary, list: List<Map<String, JsonElement>>): String {
        var from = maxOf(0, list.size - END_MAX_REPS)
        while (true) {
            val text = buildJsonObject {
                put("t", "end"); put("id", id); put("reps", count); put("ms", ms)
                put("list", JsonArray(list.subList(from, list.size).map { JsonObject(it) }))
                put("summary", buildJsonObject {
                    put("avgDur", num(s.avgDur)); put("bestUp", num(s.bestUp)); put("slow", num(s.slow))
                    put("rom", num(s.rom)); put("level", num(s.level)); put("verdict", s.verdict.take(200))
                })
            }.toString()
            if (text.length < END_MAX_CHARS || from >= list.size) return text
            from = minOf(list.size, from + 10)
        }
    }

    const val BYE = """{"t":"bye"}"""
    const val PONG = """{"t":"pong"}"""
    const val END_MAX_REPS = 120
    /** Characters, which for this ASCII JSON are bytes: under the protocol's 16 KB with room to spare. */
    const val END_MAX_CHARS = 15_000

    private fun num(n: Number?): JsonElement = n?.let { JsonPrimitive(it) } ?: JsonNull
}

/** Where what is said about the set goes (the WebSocket, or a test's list). */
interface LiveSink {
    /** [droppable]: worth sending only fresh (samples): may be dropped when the network is behind. */
    fun text(json: String, droppable: Boolean = false)
}

/**
 * The set's state for the TV: its phases (ready → countdown → counting → done → ready …, then bye), the heartbeat,
 * the measurements, and everything needed to say the whole set again after a reconnect. Times in ms of the camera
 * phone's elapsed clock ([now]). Every method is safe from any thread.
 *
 * **The TV's count is the phone's count.** The count shown on the camera phone (and sent to the main phone) comes
 * in with every frame ([live]'s `count`). When it goes up, a bare `rep` goes out at once for each new number and a
 * `set` with the new `count`; when it goes down (the counter changed its mind) the `set` alone. The measured reps
 * ([LiveSet]) follow with the same numbers and replace the bare ones, but the TV never has to wait for them, and a
 * rep the measuring never saw (the weight not followed at that moment) is still counted. Before this the TV's
 * reps came only from the measuring, so they could stop while the phone counted on.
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
    private var seen: Boolean? = null
    private var hint: String? = null
    private var next: (() -> Unit)? = null
    private var lastSetAt = Long.MIN_VALUE / 2
    private var setStart = 0L
    private val ms = ArrayList<Int>()
    private val ys = ArrayList<Double>()
    private var flushedAt = 0L
    private var closed = false

    // The current set, as it would have to be said again after a reconnect (cleared when the next set begins).
    /** The phone's count. */
    private var count = 0
    /** The last word on each rep so far (bare or measured), by number. */
    private val reps = TreeMap<Int, Map<String, JsonElement>>()
    private var lastRef: String? = null
    private var lastFatigue: String? = null
    private var lastEnd: String? = null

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
            forgetSet()
        }
        sendSet()
    }

    /** Counting began (the set's clock is 0 now). */
    @Synchronized fun counting(name: String?) {
        if (phase != "countdown") id = newId()
        if (!name.isNullOrEmpty() && exercise.isEmpty()) exercise = name
        phase = "counting"
        setStart = now()
        flushedAt = setStart
        ms.clear(); ys.clear()
        forgetSet()
        sendSet()
    }

    /**
     * Where the camera stands: what it follows (`weight` or `none`), how fast it looks, whether it sees the weight
     * ([seen], null: cannot tell) and what the person should do about it ([hint]). Sent at once when any but [fps]
     * changes, else with the heartbeat.
     */
    @Synchronized fun status(tracking: String, fps: Int, seen: Boolean? = this.seen, hint: String? = this.hint) {
        val changed = tracking != this.tracking || seen != this.seen || hint != this.hint
        this.tracking = tracking; this.fps = fps; this.seen = seen; this.hint = hint
        if (changed) sendSet()
    }

    /**
     * One frame's measurements ([LiveSet]'s output) and the phone's rep count after it ([count], null: not known
     * here). Analysis thread.
     */
    @Synchronized fun live(outs: List<LiveOut>, count: Int? = null) {
        if (phase != "counting") return
        var fresh = false
        for (o in outs) when (o) {
            is LiveOut.Samples -> { for (i in o.ms.indices) { ms += o.ms[i]; ys += o.y[i] }; fresh = true }
            is LiveOut.Ref -> { flush(); lastRef = LiveMessages.ref(o.ref); sink.text(lastRef!!) }
            is LiveOut.Rep -> {
                flush()
                val fields = LiveMessages.repFields(o.rep)
                reps[o.rep.n] = fields
                sink.text(LiveMessages.rep(fields))
            }
            is LiveOut.Tired -> { lastFatigue = LiveMessages.fatigue(o.state); sink.text(lastFatigue!!) }
        }
        if (count != null) counted(count)
        if (fresh && now() - flushedAt >= FLUSH_MS) flush()
    }

    /** The phone's count is [n]: bare reps for the new numbers, and the `set` that carries it. */
    private fun counted(n: Int) {
        if (n == count) return
        if (n > count) {
            val at = (now() - setStart).toInt().coerceAtLeast(0)
            for (k in count + 1..n) {
                // A measured rep that came in this same frame says it already.
                if (reps.containsKey(k)) continue
                val fields = LiveMessages.bareFields(k, at)
                reps[k] = fields
                sink.text(LiveMessages.rep(fields))
            }
        } else {
            // Corrected down: the reps above it are no longer true (the `set`'s count is what the TV shows).
            reps.tailMap(n, false).clear()
        }
        count = n
        sendSet()
    }

    /**
     * The set ended with [count] reps (the phone's final count), [durationMs] long: the last measurements, the
     * phone's final word, then "done"; it turns to "ready" (resting) by itself.
     */
    @Synchronized fun ended(outs: List<LiveOut>, summary: LiveSummary, count: Int, durationMs: Int) {
        if (phase != "counting") return
        live(outs, count)
        flush()
        // The list holds a rep for every number counted: measured where the measuring saw it, bare where not.
        val measured = summary.reps.associateBy { it.n }
        val list = (1..count).map { n -> measured[n]?.let { LiveMessages.repFields(it) } ?: reps[n] ?: LiveMessages.bareFields(n, durationMs) }
        lastEnd = LiveMessages.end(id, count, durationMs, summary, list)
        sink.text(lastEnd!!)
        phase = "done"
        endedAt = now()
        doneUntil = now() + DONE_MS
        sendSet()
    }

    /** About 20 times a second: the samples left over, the heartbeat, and phases that end by time. */
    @Synchronized fun tick() {
        if (closed) return
        val t = now()
        if (phase == "counting" && t - flushedAt >= FLUSH_MS) flush()
        if (phase == "done" && t >= doneUntil) { phase = "ready"; next?.invoke(); next = null; sendSet() }
        if (phase == "countdown" && t >= countdownEnds + COUNTDOWN_GRACE_MS) { phase = "ready"; sendSet() }   // the set never began
        if (t - lastSetAt >= HEARTBEAT_MS) sendSet()
    }

    /**
     * The main connection is (again) open: the whole current set, in the protocol's order (`set`, `ref`, every rep,
     * the last `fatigue`, the `end`). Whatever went into a connection that died is in it; all of it is safe to
     * receive twice.
     */
    @Synchronized fun reconnected() {
        if (closed) return
        sendSet()
        lastRef?.let { sink.text(it) }
        for ((_, fields) in reps) sink.text(LiveMessages.rep(fields))
        lastFatigue?.let { sink.text(it) }
        lastEnd?.let { sink.text(it) }
    }

    /** The camera is closing. */
    @Synchronized fun close() {
        if (closed) return
        if (phase == "counting") flush()
        closed = true
        sink.text(LiveMessages.BYE)
    }

    val counting: Boolean @Synchronized get() = phase == "counting"

    private fun forgetSet() {
        count = 0
        reps.clear()
        lastRef = null
        lastFatigue = null
        lastEnd = null
    }

    private fun flush() {
        // The clock runs from the last samples that went out: an empty flush must not hold up the next frame's.
        if (ms.isEmpty()) return
        flushedAt = now()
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
            count = if (phase == "counting" || phase == "done") count else null,
            seen = seen, hint = hint,
        )
        lastSetAt = t
        sink.text(text)
    }

    private var made = 0
    private fun newId(): String = "${System.currentTimeMillis()}-${++made}"

    companion object {
        /**
         * Samples go out at once with the frame that brought them, unless the last ones went less than this ago; the
         * tick sends what is left. Frames come every 33 ms, so `s` goes at least every ~70 ms (1.1), usually with
         * one to three samples.
         */
        const val FLUSH_MS = 30L
        /** How often [tick] should be called. */
        const val TICK_MS = 50L
        const val HEARTBEAT_MS = 2_000L
        const val DONE_MS = 6_000L
        const val COUNTDOWN_GRACE_MS = 4_000L
        /** Samples per `s` message: 150 × ~14 characters stays far under the protocol's 16 KB. */
        const val MAX_BATCH = 150
    }
}
