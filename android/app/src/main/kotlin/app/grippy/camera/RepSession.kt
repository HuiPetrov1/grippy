// SPDX-License-Identifier: MPL-2.0
// Grippy: one stretch of the camera being open — it shows the hand and counts sets when told to.
// No Android in here, so it can be replayed in tests. Not part of upstream.

package app.grippy.camera

/** One hand as the camera saw it: 21 points as x, y pairs (0…1 of the upright picture). */
class SeenHand(val points: FloatArray)

/**
 * Wraps [RepCounter] for the camera screen: counting only between [begin] and [end], the hand to draw always.
 * The picture comes every camera frame ([picture]); the hands come when the hand model has looked at a
 * frame ([hands]), usually a few frames later and not for every frame. Not thread-safe: call from one thread.
 */
class RepSession(aspect: Float) {
    class Output(
        val count: Int,
        /** −100 (home) … 100 (far side) of the movement being followed. */
        val signal: Int,
        val tracking: Tracking,
        val newReps: List<RepMark>,
        /** The hand to draw now, if any. */
        val hand: SeenHand?,
        /** For the TV: the weight's height, reps measured, the reference and fatigue (empty when not counting). */
        val live: List<LiveOut> = emptyList(),
    )

    private val counter = RepCounter(aspect.toDouble())
    private val aspect = aspect.toDouble()
    /** The set measured for the TV ([LiveSet]); null when up and down in the picture is not known. */
    private var live: LiveSet? = null
    /** Weight reps already passed to [live]. */
    private var liveSeen = 0
    /** Reps of the other counters already passed to [live]. */
    private var plainSeen = 0
    /** What [end] made of the set for the TV: its last measurements and the summary. */
    var liveEnd: Pair<List<LiveOut>, LiveSummary>? = null
        private set

    var counting = false
        private set
    private var beganAt = 0.0
    private var firstFrameAt: Double? = null
    private var lastT = 0.0
    private var seen: List<SeenHand> = emptyList()

    /** Reps carry times from the first frame after begin(); the set's clock starts at begin(). */
    private val offsetMs: Int get() = (((firstFrameAt ?: beganAt) - beganAt) * 1000).toInt()

    val reps: List<RepMark> get() = counter.reps.map { it.copy(tMs = it.tMs + offsetMs) }

    /**
     * [luma]: the picture shrunk to [RepFeatures.GRID_W]×[RepFeatures.GRID_H] brightness bytes. [flow]: the same
     * frame at [WeightTuning.FLOW_W]×[WeightTuning.FLOW_H], for following the weight (null: not available).
     */
    fun picture(t: Double, luma: ByteArray, flow: ByteArray? = null): Output {
        lastT = maxOf(lastT, t)
        if (!counting) return idle()
        if (firstFrameAt == null) firstFrameAt = t
        val out = counter.pushPicture(t, luma)
        if (flow == null) return output(out)
        val both = counter.pushFlow(t, flow)
        val measured = ArrayList<LiveOut>()
        live?.let { set ->
            measured += set.frame(t - beganAt, counter.flowSpeeds, counter.weightTiles(), counter.weightLocked)
            measured += weightReps(set)
        }
        return output(RepCounter.Output(both.count, both.signal, out.newReps + both.newReps, both.source), measured)
    }

    /** Reps the weight counter counted since the last frame, measured on the weight's height. */
    private fun weightReps(set: LiveSet): List<LiveOut> {
        val reps = counter.weightReps
        val out = ArrayList<LiveOut>()
        val shift = (firstFrameAt ?: beganAt) - beganAt
        while (liveSeen < reps.size) {
            val r = reps[liveSeen]
            liveSeen++
            out += set.counted(liveSeen, r.t + shift, r.active, Math.rint(r.dur * 1000).toInt(), measurable = true)
        }
        return out
    }

    /** The weight's box in the flow picture (x0, y0, x1, y1 cells), while its height is followed. */
    fun weightBox(): DoubleArray? = if (counting) live?.height?.bufferBox() else null

    /** Which tiles of the flow picture the followed weight is in (0…1 each), if it is being followed. */
    fun weightTiles(): DoubleArray? = if (counting) counter.weightTiles() else null

    /** The hands the model found in the frame taken at [t] (none is an answer too: no hand there). */
    fun hands(t: Double, found: List<SeenHand>): Output {
        seen = found
        if (!counting) return idle()
        // A frame taken before the set began, whose hands were found after it: not part of the set.
        if (t < beganAt) return output(counter.current())
        if (firstFrameAt == null) firstFrameAt = t
        val measured = live?.hands(found).orEmpty()
        return output(counter.pushHands(t, found.map { it.points }), measured)
    }

    /** Both at once, for a frame the hand model saw straight away. */
    fun frame(t: Double, found: List<SeenHand>, luma: ByteArray): Output {
        val a = picture(t, luma)
        val b = hands(t, found)
        return Output(b.count, b.signal, b.tracking, a.newReps + b.newReps, b.hand, a.live + b.live)
    }

    private fun idle() = Output(0, 0, if (seen.isNotEmpty()) Tracking.Hand else Tracking.None, emptyList(), seen.firstOrNull())

    private fun output(out: RepCounter.Output, measured: List<LiveOut> = emptyList()): Output {
        val tracking = when {
            out.source == RepCounter.Source.Weight -> Tracking.Weight
            !out.source.picture -> Tracking.Hand
            seen.isNotEmpty() && out.count == 0 -> Tracking.Hand
            else -> Tracking.Motion
        }
        val second = out.source == RepCounter.Source.HandB || out.source == RepCounter.Source.HandBFast
        val draw = if (second) seen.getOrNull(1) ?: seen.firstOrNull() else seen.firstOrNull()
        val offset = offsetMs
        val marks = out.newReps.map { it.copy(tMs = it.tMs + offset) }
        var all = measured
        val set = live
        if (set != null && out.source != RepCounter.Source.Weight && marks.isNotEmpty()) {
            // Counted from the hand or the whole picture: no weight height to measure them on, just the reps.
            val more = ArrayList(measured)
            for (m in marks) {
                plainSeen++
                more += set.counted(plainSeen, m.tMs / 1000.0, m.durationMs / 1000.0, m.durationMs, measurable = false)
            }
            all = more
        }
        return Output(out.count, (out.signal * 100).toInt(), tracking, marks, draw, all)
    }

    /**
     * [verticalIsX]: the camera buffer's x axis is the upright picture's vertical (the phone stands upright).
     * [rotation]: clockwise degrees that make the buffer upright, by gravity ([Upright.rotation]); without it (or
     * when it disagrees with [verticalIsX]) the weight's height is not followed, only counted.
     */
    fun begin(t: Double, verticalIsX: Boolean = true, rotation: Int? = null) {
        counter.begin(verticalIsX)
        counting = true
        beganAt = t
        firstFrameAt = null
        live = rotation?.let { Upright(it) }?.takeIf { it.verticalIsX == verticalIsX }?.let { LiveSet(it, aspect) }
        liveSeen = 0
        plainSeen = 0
        liveEnd = null
    }

    fun end(): CamEvent.Summary {
        val last = counter.end()
        counting = false
        liveEnd = live?.end(lastT - beganAt)
        val tracking = if (last.source == RepCounter.Source.Weight) Tracking.Weight else if (last.source.picture) Tracking.Motion else Tracking.Hand
        return CamEvent.Summary(((lastT - beganAt) * 1000).toInt().coerceAtLeast(0), tracking, reps)
    }
}
