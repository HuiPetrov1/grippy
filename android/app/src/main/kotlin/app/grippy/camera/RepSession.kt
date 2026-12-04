// SPDX-License-Identifier: MPL-2.0
// Grippy: one stretch of the camera being open — it finds the weight, follows it, and counts sets when told to.
// No Android in here, so it can be replayed in tests. Not part of upstream.

package app.grippy.camera

import kotlin.math.max
import kotlin.math.min

/** One hand as the camera saw it: 21 points as x, y pairs (0…1 of the upright picture). */
class SeenHand(val points: FloatArray)

/**
 * Wraps [PlateTracker] for the camera screen. The weight is looked for and followed all the time the camera is open
 * (so the person can aim the camera before the set: [Output.seen], [Output.hint], [Output.weight]); reps are counted
 * only between [begin] and [end]. Only the weight is ever counted: when it cannot be seen, nothing is (there is no
 * falling back to the hand or to movement in general any more). One count: the reps sent to the main phone
 * ([Output.newReps]), the count the TV shows ([Output.count]) and the reps measured for the TV ([LiveSet]) are the
 * same reps with the same numbers. Not thread-safe: call from one thread.
 */
class RepSession(aspect: Float) {
    class Output(
        val count: Int,
        /** −100 (bottom) … 100 (top) of the weight's recent movement. */
        val signal: Int,
        val tracking: Tracking,
        val newReps: List<RepMark>,
        /** The hand to draw: none any more (only the weight is followed). */
        val hand: SeenHand? = null,
        /** For the TV: the weight's height, reps measured, the reference and fatigue (empty when not counting). */
        val live: List<LiveOut> = emptyList(),
        /** The weight is in the picture and followed (steadied: a moment's doubt does not flicker it). */
        val seen: Boolean = false,
        /** One plain line when the person has to do something (or, aiming, that the weight is locked), else null. */
        val hint: String? = null,
        /** The weight's box, fractions of the upright picture (left, top, right, bottom), while it is followed. */
        val weight: DoubleArray? = null,
        /** How sure the following is (the match of the weight's patch, 0…1). */
        val sure: Double = 0.0,
        /** The person has locked the weight: only that is followed, until the camera moves or it is unlocked. */
        val locked: Boolean = false,
    )

    private val aspect = aspect.toDouble()
    private var tracker = PlateTracker()
    private var rotation = -1
    private var size = 0 to 0
    /** The set measured for the TV ([LiveSet]). */
    private var live: LiveSet? = null
    /** What [end] made of the set for the TV: its last measurements and the summary. */
    var liveEnd: Pair<List<LiveOut>, LiveSummary>? = null
        private set
    var counting = false
        private set
    private var beganAt = 0.0
    private var lastT = 0.0
    private val marks = ArrayList<RepMark>()
    private var everSeen = false
    // Seen, steadied: it turns false only after a while unseen, true after a moment seen.
    private var seenNow = false
    private var seenSince = Double.NaN
    private var unseenSince = Double.NaN
    private var last = Output(0, 0, Tracking.None, emptyList())
    private var lastView: PlateView? = null
    private val heights = ArrayDeque<Pair<Double, Double>>()
    /** The hand above the plates, for the TV's cut ([frameBox]). */
    private val reach = HandReach()
    /** The plates' box lately (time, upright pixels), for the cut: their lowest bottom, their highest top. */
    private val boxes = ArrayDeque<Pair<Double, DoubleArray>>()
    private var handTop: Double? = null
    private var followed: PlateTrack? = null
    private var voidsSeen = 0
    /** The box to frame on the TV (upright pixels: from under the plates to above the hand), while counting and seen. */
    private var frame: DoubleArray? = null

    val reps: List<RepMark> get() = marks.toList()
    val count: Int get() = marks.size

    /** The tracker, for the trace (what was found, where, how sure). */
    val plates: PlateTracker get() = tracker
    val view: PlateView? get() = lastView

    /**
     * One camera frame. [grey]: the upright picture at the camera's resolution; [small]: the same as block means
     * ([sw] × [sh] cells, row-major, upright), each [block] pixels. [rotation]: clockwise degrees that made it
     * upright (a change starts the finding again).
     */
    fun picture(t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double, rotation: Int): Output {
        lastT = max(lastT, t)
        if (rotation != this.rotation || size != (grey.width to grey.height)) {
            // Turned: what was found is somewhere else now, as when the camera moved. The count of a set going on is kept.
            val first = this.rotation < 0
            this.rotation = rotation
            size = grey.width to grey.height
            tracker = PlateTracker().also { if (counting) it.begin() }
            heights.clear()
            voidsSeen = if (first) 0 else -1
        }
        picked?.let { p ->
            picked = null
            tracker.pin(t, p[0] * grey.width, p[1] * grey.height, grey, small, sw, sh, block)
        }
        locking?.let { on ->
            locking = null
            if (on) tracker.lock(t, grey, small, sw, sh, block) else tracker.unlock()
        }
        val v = tracker.push(t, grey, small, sw, sh, block)
        lastView = v
        val moved = tracker.voids != voidsSeen
        voidsSeen = tracker.voids
        if (moved) {
            // The camera itself moved: what was found, the heights and the framing are all void.
            heights.clear(); reach.reset(); boxes.clear(); handTop = null; followed = null
            seenNow = false; seenSince = Double.NaN; unseenSince = t
        }
        val seen = steady(t, v.seen)
        val c = tracker.chosen
        if (c !== followed) { reach.reset(); boxes.clear(); handTop = null; followed = c }
        val b = v.box
        if (seen && c != null && b != null) {
            handTop = reach.push(t, small, sw, sh, block, c.box, b) ?: handTop
            boxes.addLast(t to b.copyOf())
            while (boxes.size > 2 && t - boxes.first().first > LiveCropTuning.SPAN_SEC) boxes.removeFirst()
            frame = frameOf(b, grey.width, grey.height)
        } else frame = null
        if (seen) everSeen = true
        val y = v.height
        if (y != null) {
            heights.addLast(t to y)
            while (heights.size > 2 && t - heights.first().first > SIGNAL_SEC) heights.removeFirst()
        }
        // Marked only when it is said to be seen: a box on something while the screen says "can't see the weight" would
        // only confuse.
        val box = v.box?.takeIf { seen }?.let { b -> doubleArrayOf(b[0] / grey.width, b[1] / grey.height, b[2] / grey.width, b[3] / grey.height) }
        val tracking = if (seen) Tracking.Weight else Tracking.None
        if (firstAt.isNaN()) firstAt = t
        val hint = when {
            tracker.disturbed -> MOVING_HINT
            // Aiming, the TV says under "Weight found" that it is locked (in a set its banner would cover the picture).
            seen && v.locked && !counting -> LOCKED_NOTE
            // Aiming with nothing locked: what is marked is a guess, and one tap on the phone settles it.
            seen && !counting -> GUESS_NOTE
            seen || t - firstAt < FIRST_LOOK_SEC -> null
            // A weight that is known is looked for where it was; only after a while is the person asked to do something.
            v.locked -> if (t - unseenSince < LOOKING_SEC) LOOKING_HINT else PIN_HINT
            else -> HINT
        }
        if (!counting) {
            last = Output(0, signal(y), tracking, emptyList(), null, emptyList(), seen, hint, box, max(0.0, v.sure), v.locked)
            return last
        }
        val out = ArrayList<LiveOut>()
        val set = live
        if (set != null && moved) out += set.moved()
        if (set != null) out += set.height(t - beganAt, y)
        val fresh = ArrayList<RepMark>()
        for (r in v.reps) {
            val n = marks.size + 1
            // Range: % of the usual rise (the median of the last 5 the counter saw).
            val rises = tracker.chosen?.counter?.reps?.takeLast(5)?.map { it.rise }?.sorted()
            val typical = rises?.takeIf { it.isNotEmpty() }?.let { it[it.size / 2] } ?: r.rise
            val mark = RepMark(
                ((r.t - beganAt) * 1000).toInt().coerceAtLeast(0),
                // Roughly the whole rep: the lift, and a lowering about as long.
                (2 * (r.top - r.start) * 1000).toInt().coerceAtLeast(0),
                if (typical > 0) (r.rise / typical * 100).toInt() else 100,
            )
            marks += mark
            fresh += mark
            if (set != null) out += set.counted(n, r.t - beganAt, r.start - beganAt)
        }
        last = Output(marks.size, signal(y), tracking, fresh, null, out, seen, hint, box, max(0.0, v.sure), v.locked)
        return last
    }

    private var firstAt = Double.NaN

    @Volatile private var picked: DoubleArray? = null

    /**
     * The person pointed at the weight on the main phone: ([u], [v]) of the upright picture, 0…1 from its left and its
     * top. Taken up with the next frame ([PlateTracker.pin]). Any thread.
     */
    fun pick(u: Double, v: Double) { picked = doubleArrayOf(u.coerceIn(0.0, 1.0), v.coerceIn(0.0, 1.0)) }

    @Volatile private var locking: Boolean? = null

    /**
     * The person locked what is marked as the weight on the main phone ([on]), or took the lock off. Taken up with the
     * next frame ([PlateTracker.lock], [PlateTracker.unlock]). Any thread.
     */
    fun lock(on: Boolean) { locking = on }

    private fun steady(t: Double, seen: Boolean): Boolean {
        if (seen) { unseenSince = Double.NaN; if (seenSince.isNaN()) seenSince = t } else { seenSince = Double.NaN; if (unseenSince.isNaN()) unseenSince = t }
        seenNow = if (seenNow) seen || t - unseenSince < UNSEEN_SEC else seen && t - seenSince >= SEEN_SEC
        return seenNow
    }

    /** Where the weight is in its recent movement, −100 bottom … 100 top (0 when it is not moving). */
    private fun signal(y: Double?): Int {
        if (y == null || heights.size < 2) return 0
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for ((_, h) in heights) { lo = min(lo, h); hi = max(hi, h) }
        if (hi - lo < 0.004) return 0
        return ((2 * (y - lo) / (hi - lo) - 1) * 100).toInt().coerceIn(-100, 100)
    }

    /**
     * The weight's box in the camera buffer's 64×48 cells (x0, y0, x1, y1), as [TvStream] and [LiveCrop] want it, or
     * null when it is not followed.
     */
    fun weightBox(): DoubleArray? {
        val b = last.weight ?: return null
        if (rotation < 0) return null
        val (ax, ay) = LiveCrop.toBuffer(rotation, b[0], b[1])
        val (bx, by) = LiveCrop.toBuffer(rotation, b[2], b[3])
        return doubleArrayOf(
            min(ax, bx) * WeightTuning.FLOW_W, min(ay, by) * WeightTuning.FLOW_H,
            max(ax, bx) * WeightTuning.FLOW_W, max(ay, by) * WeightTuning.FLOW_H,
        )
    }

    /**
     * The box the TV's cut frames while counting, in the camera buffer's 64×48 cells (x0, y0, x1, y1) like [weightBox]:
     * from just under the plates (their lowest lately) to just above the hand holding the strap ([HandReach]; until it
     * is found, [LiveCropTuning.REACH] plate widths above the plates), centred on the plates. Null when the weight is
     * not followed.
     */
    fun frameBox(): DoubleArray? {
        val f = frame ?: return null
        if (rotation < 0 || last.weight == null) return null
        val (w, h) = size
        val (ax, ay) = LiveCrop.toBuffer(rotation, f[0] / w, f[1] / h)
        val (bx, by) = LiveCrop.toBuffer(rotation, f[2] / w, f[3] / h)
        return doubleArrayOf(
            min(ax, bx) * WeightTuning.FLOW_W, min(ay, by) * WeightTuning.FLOW_H,
            max(ax, bx) * WeightTuning.FLOW_W, max(ay, by) * WeightTuning.FLOW_H,
        )
    }

    /** Where the hand's top is (upright pixels) when found, for the trace. */
    val hand: Double? get() = handTop

    /** The box the TV's cut frames (upright pixels), for the trace. */
    val framed: DoubleArray? get() = frame

    /** The box to frame (upright pixels) from the plates' box now [b] and lately, and the hand. */
    private fun frameOf(b: DoubleArray, w: Int, h: Int): DoubleArray {
        val pw = b[2] - b[0]
        var bottom = b[3]; var top = b[1]
        for ((_, x) in boxes) { bottom = max(bottom, x[3]); top = min(top, x[1]) }
        val hand = handTop?.takeIf { it < top } ?: (top - LiveCropTuning.REACH * pw)
        return doubleArrayOf(
            max(0.0, b[0] - LiveCropTuning.BESIDE * pw),
            max(0.0, hand - LiveCropTuning.ABOVE_HAND * pw),
            min(w.toDouble(), b[2] + LiveCropTuning.BESIDE * pw),
            min(h.toDouble(), bottom + LiveCropTuning.BELOW * pw),
        )
    }

    /** The hands the hand model found in the frame taken at [t]: only a ruler for centimetres now. */
    fun hands(t: Double, found: List<SeenHand>): Output {
        if (!counting || t < beganAt) return Output(last.count, last.signal, last.tracking, emptyList(), null, emptyList(), last.seen, last.hint, last.weight, last.sure, last.locked)
        val measured = live?.hands(found).orEmpty()
        return Output(last.count, last.signal, last.tracking, emptyList(), null, measured, last.seen, last.hint, last.weight, last.sure, last.locked)
    }

    /**
     * What was taken for the weight, for the set's trace (JSON fields): its box when found and now (upright
     * pixels), its width, how sure, the height's noise and the rise a rep needed (pixels), and each rep's rise.
     */
    fun facts(): String {
        val c = tracker.chosen ?: return "\"plate\":null,\"voids\":${tracker.voids}"
        fun r(x: Double) = Math.round(x * 100) / 100.0
        val rises = c.counter.reps.joinToString(",") { r(it.rise).toString() }
        return "\"plate\":{\"found\":[${c.box.joinToString(",") { r(it).toString() }}],\"now\":[${c.now().joinToString(",") { r(it).toString() }}]," +
            "\"picture\":[${size.first},${size.second}],\"width\":${r(c.unit)},\"sure\":${r(c.q)},\"noise\":${r(c.counter.noise())}," +
            "\"need\":${r(c.counter.need())},\"anchors\":${tracker.steady.count},\"rises\":[$rises],\"voids\":${tracker.voids}," +
            "\"hand\":${handTop?.let { r(it) }}}"
    }

    fun begin(t: Double) {
        tracker.begin()
        counting = true
        beganAt = t
        marks.clear()
        everSeen = seenNow
        live = LiveSet(aspect)
        liveEnd = null
    }

    fun end(): CamEvent.Summary {
        tracker.end()
        counting = false
        liveEnd = live?.end(lastT - beganAt)
        val tracking = if (everSeen || marks.isNotEmpty()) Tracking.Weight else Tracking.None
        return CamEvent.Summary(((lastT - beganAt) * 1000).toInt().coerceAtLeast(0), tracking, marks.toList())
    }

    companion object {
        const val HINT = "Can't see the weight: move the camera so the plates are in the picture"
        /** While the camera itself moves (picked up, put down elsewhere): everything found is void until it stands still. */
        const val MOVING_HINT = "The camera is moving: put it down where it sees the plates"
        const val PIN_HINT = "Can't see your locked weight: lift it, put it back where it lay, or tap it again on your phone"
        /** Not something to do: said on the TV while aiming, so the lock made on the phone is seen to have taken. */
        const val LOCKED_NOTE = "Locked: nothing else in the room is taken for it"
        /** Aiming, nothing locked: the mark is the camera's guess. */
        const val GUESS_NOTE = "A guess, not locked: tap your weight on your phone"
        /** A known weight that has just gone out of sight: it is looked for where it was, nothing to do yet. */
        const val LOOKING_HINT = "Looking for your locked weight"
        /** How long that is said before the person is asked to do something. */
        const val LOOKING_SEC = 5.0
        /** Seen for this long before it is said to be seen… */
        const val SEEN_SEC = 0.2
        /** …and unseen for this long before it is said not to be (a hand passing in front is not news). */
        const val UNSEEN_SEC = 0.7
        /** Right after the camera opens the first look takes a moment: no hint before it. */
        const val FIRST_LOOK_SEC = 1.0
        /** The signal (for the screen) is the position within the movement of this long. */
        const val SIGNAL_SEC = 6.0
    }
}
