// SPDX-License-Identifier: MPL-2.0
// Grippy: what the TV shows of a set while it is done — the weight's height, each rep's numbers and how close
// to failure it is. Pure maths, no Android, so whole sets can be replayed in tests. Not part of upstream.
//
// Times are seconds on the set's own clock (0 = counting began). Heights are fractions of the upright camera
// picture's height (0 bottom, 1 top): the plates' own height from [PlateTracker], every frame they are seen.
//
// One count. The reps measured here are exactly the reps [PlateTracker] counted, with the same numbers: the camera
// phone's count, the main phone's and the TV's are the same reps. The TV gets each rep the instant it is counted
// (a bare `rep` from the count, sent by LiveSession), and the measured one from here once the plates are back down.
//
// A rep, measured on the weight's height (the counter says THAT there was a rep and when its lift began; the height
// says how it went):
//  - top: the highest point between the rep's start and the moment it was counted; bottom: the lowest point just
//    before the lift. Its range is top − bottom.
//  - the lift runs from the last moment within 15 % of the range above the bottom to the first moment within 10 %
//    of the top (pauses at the bottom and at the top are not lift); its speed is those 75 % of the range ÷ that time.
//  - the lowering runs from leaving the top (the last moment within 10 % of it) to arriving at the next bottom.
//    The counter counts a rep early on the way down, so the measured rep is sent once the weight has arrived at the
//    bottom ([LiveRep.final]; protocol: a `rep` with a number already seen replaces the bare one).
//  - the reference: the first 3 reps (their median range and lifting speed); `rom` and `speed` are ÷ these. It is
//    taken again (and sent again, with the reps it changes) when it is clearly off: the median range of the last 5
//    reps more than [LiveTuning.REF_OFF] times it or less than its 1/[LiveTuning.REF_OFF] (the first real session sent
//    a reference of 0.7 % of the picture taken from jiggles, and the real reps had `rom` 9–12), and after the camera
//    moved ([moved]): heights are shares of the picture, so from a new place they are not comparable with the old.
//  - centimetres: only when the hand model saw the hand often and at a steady size; the palm (wrist to the middle
//    knuckle, landmarks 0 and 9) is taken as [LiveTuning.PALM_CM] (adults vary by about ±10 %, so the number is
//    rounded to half centimetres). Without that: null, never a guess.

package app.grippy.camera

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object LiveTuning {
    /** Reps the reference is taken from. */
    const val REF_REPS = 3
    /** The reference is taken again when the last [REF_CHECK] reps' median range is more than this many times it (or less than 1/this). */
    const val REF_OFF = 2.0
    const val REF_CHECK = 5
    /** Wrist (landmark 0) to the middle finger's knuckle (landmark 9), centimetres, for an adult hand. */
    const val PALM_CM = 10.0
    /** Hand sightings needed before the palm is trusted as a ruler… */
    const val PALM_MIN_SEEN = 15
    /** …and their spread (between the 25th and 75th percentile, ÷ the median) at most this. */
    const val PALM_MAX_SPREAD = 0.2
    /** Lift: from within this share of the range above the bottom… */
    const val LIFT_FROM = 0.15
    /** …to within this share below the top. */
    const val TOP_BAND = 0.1
    /** The bottom is reached once within this share of the range of the lowest point after the top. */
    const val BOTTOM_BAND = 0.1
    /** After the top: rising again by this share of the range means the next lift began. */
    const val RISE_AGAIN = 0.12
    /** After the top: no new lowest point for this long (seconds) means the weight rests at the bottom. */
    const val REST_SEC = 0.6
    /** A lift standing still below this share of the last rep's range is stuck (above it: a hold at the top). */
    const val STALL_BELOW = 0.7
    /** A stalled lift that reached this share of the range and went back down without the top: a missed rep. */
    const val MISS_FROM = 0.3
    /** How far back "hardly moving" is judged in a lift (seconds). */
    const val STILL_WINDOW = 0.25
    /** Samples are kept this long (seconds). */
    const val KEEP_SEC = 40.0
}

/** One rep as sent to the TV. Null measurements: not measurable (no weight height for it). */
class LiveRep(
    val n: Int, val ms: Int, val dur: Int, val up: Int?, val down: Int?,
    val rom: Double?, val speed: Double?,
    /** The lowering is measured, not estimated: this is the rep's last word. */
    val final: Boolean,
)

class LiveRef(val lo: Double, val hi: Double, val cm: Double?)

sealed interface LiveOut {
    class Samples(val ms: IntArray, val y: DoubleArray) : LiveOut
    class Ref(val ref: LiveRef) : LiveOut
    class Rep(val rep: LiveRep) : LiveOut
    class Tired(val state: FatigueState) : LiveOut
}

class LiveSummary(val reps: List<LiveRep>, val avgDur: Int?, val bestUp: Int?, val slow: Double?, val rom: Double?, val level: Double?, val verdict: String)

/** Feed it every frame's height and every counted rep, in time order. Not thread-safe. */
class LiveSet(/** Upright picture width ÷ height. */ private val aspect: Double) {
    private class Measured(
        val n: Int, val start: Double, val counted: Double,
        val bottom: Double, val top: Double, val liftStart: Double, val topArrive: Double, val topLeave: Double,
        val pause: Double,
    ) {
        val range: Double get() = top - bottom
        val upSec: Double get() = max(topArrive - liftStart, 1e-3)
        val speed: Double get() = (1 - LiveTuning.LIFT_FROM - LiveTuning.TOP_BAND) * range / upSec
        var bottomArrive: Double? = null
        var stalled = false
        /** The reference it was sent against (range, speed), 0 before there was one. */
        var refRange = 0.0
        var refSpeed = 0.0
    }

    /** How close to failure: measured against the current reference (a new one when the reference is taken again). */
    var fatigue = FatigueModel()
        private set
    private val ts = ArrayList<Double>()
    private val ys = ArrayList<Double>()
    private val measured = ArrayList<Measured>()
    /** Reps that could not be measured (no heights): kept for the count and the list only. */
    private val plain = HashMap<Int, LiveRep>()
    private var ref: LiveRef? = null
    private var refRange = 0.0
    private var refSpeed = 0.0
    private var refUp = 0.0
    private var sentCm: Double? = null
    private val palms = ArrayList<Double>()
    private var lastBottomArrive: Double? = null
    /** Where in [measured] the camera's current place began (reps before it were measured from elsewhere). */
    private var stretchFrom = 0
    /** The reference is to be taken again from this place's first reps. */
    private var retake = false
    // The lift in progress (after the reference is known): where it started, and whether it got stuck.
    private var liftFrom: Double? = null
    private var liftLow = Double.POSITIVE_INFINITY
    private var topped = false
    /** This lift stalled: falling back from it is a missed rep. */
    private var struggled = false
    private var liftHigh = 0.0
    private var stillFor = 0.0
    private var stuck = false

    val reference: LiveRef? get() = ref

    /** One camera frame: the plates' height [y] (0 bottom … 1 top of the picture), null when they are not seen. */
    fun height(t: Double, y: Double?): List<LiveOut> {
        if (y == null) {
            // Nothing new to measure on; a rep waiting for its bottom waits on (or is finished by the next rep).
            return emptyList()
        }
        if (ts.isNotEmpty() && t <= ts.last()) return emptyList()
        ts.add(t); ys.add(y)
        while (ts.size > 2 && ts.last() - ts.first() > LiveTuning.KEEP_SEC) { ts.removeAt(0); ys.removeAt(0) }
        val out = ArrayList<LiveOut>()
        out += LiveOut.Samples(intArrayOf(ms(t)), doubleArrayOf(round3(y)))
        out += settle(t)
        out += watchLift(t)
        return out
    }

    /** The hands the hand model saw at [t] (points 0…1 of the upright picture): the ruler for centimetres. */
    fun hands(found: List<SeenHand>): List<LiveOut> {
        for (h in found) {
            val p = h.points
            if (p.size < 20) continue
            palms += hypot((p[18] - p[0]) * aspect, (p[19] - p[1]).toDouble())
        }
        if (palms.size > 400) palms.subList(0, palms.size - 400).clear()
        val r = ref ?: return emptyList()
        val cm = cm() ?: return emptyList()
        if (sentCm != null && kotlin.math.abs(cm - sentCm!!) < 1.0) return emptyList()
        sentCm = cm
        return listOf(LiveOut.Ref(LiveRef(r.lo, r.hi, cm).also { ref = it }))
    }

    /** The palm's length in picture heights when it can be trusted as a ruler, else null. */
    private fun palm(): Double? {
        if (palms.size < LiveTuning.PALM_MIN_SEEN) return null
        val s = palms.sorted()
        val q = { f: Double -> s[min(s.size - 1, (f * s.size).toInt())] }
        val median = q(0.5)
        if (median <= 0 || (q(0.75) - q(0.25)) / median > LiveTuning.PALM_MAX_SPREAD) return null
        // Turned away, a palm only looks shorter: the longer sightings are the truer ones.
        return q(0.8)
    }

    private fun cm(): Double? = if (refRange <= 0) null else palmCm(refRange)

    /** [range] (picture heights) in centimetres, half-centimetre steps, if the palm is a ruler now. */
    internal fun palmCm(range: Double): Double? {
        val p = palm() ?: return null
        return Math.round(range / p * LiveTuning.PALM_CM * 2) / 2.0
    }

    /**
     * The counter counted rep [n] at [end] (set clock); its lift began at [start]. Nothing goes out for it yet (the
     * count says it at once): the measured rep follows when the weight is back down.
     */
    fun counted(n: Int, end: Double, start: Double): List<LiveOut> {
        val out = ArrayList<LiveOut>()
        // The rep before is finished now, whatever the heights say.
        measured.lastOrNull()?.let { if (it.bottomArrive == null) out += finish(it, it.counted.coerceAtLeast(start)) }
        val m = measure(n, start, end)
        if (m == null) {
            // Too few heights to measure it on (the plates were hidden for most of it): the rep, unmeasured.
            val rep = LiveRep(n, ms(end), ms(end - start), null, null, null, null, true)
            plain[n] = rep
            out += LiveOut.Rep(rep)
            return out
        }
        m.stalled = stuck
        measured.add(m)
        liftFrom = null; stuck = false; stillFor = 0.0; liftLow = Double.POSITIVE_INFINITY
        val here = measured.subList(stretchFrom, measured.size)
        if ((ref == null || retake) && here.size >= LiveTuning.REF_REPS) {
            out += reference(here.take(LiveTuning.REF_REPS), here)
        } else if (ref != null && !retake && here.size >= LiveTuning.REF_CHECK) {
            val usual = median(here.takeLast(LiveTuning.REF_CHECK).map { it.range })
            if (usual > LiveTuning.REF_OFF * refRange || usual * LiveTuning.REF_OFF < refRange) {
                out += reference(here.takeLast(LiveTuning.REF_REPS), here)
            }
        }
        out += settle(end)
        return out
    }

    /**
     * The reference from [from] (the first reps, or the last ones when it was clearly off), sent; the finished reps of
     * [resend] (this camera place's) get their rom and speed against it now. A new reference starts a new fatigue model.
     */
    private fun reference(from: List<Measured>, resend: List<Measured>): List<LiveOut> {
        val out = ArrayList<LiveOut>()
        val again = ref != null
        refRange = median(from.map { it.range })
        refSpeed = median(from.map { it.speed })
        refUp = median(from.map { it.upSec })
        val lo = median(from.map { it.bottom })
        ref = LiveRef(round3(lo), round3(lo + refRange), cm().also { sentCm = it })
        retake = false
        if (again) fatigue = FatigueModel()
        fatigue.reference(median(from.map { it.pause }))
        out += LiveOut.Ref(ref!!)
        for (k in resend.toList()) if (k.bottomArrive != null) out += sendRep(k)
        return out
    }

    /**
     * The camera itself moved (it was picked up and put down elsewhere): heights from here are not comparable with the
     * ones before. The rep waiting for its bottom is finished with what there is, and the reference is taken again
     * from the next reps (until then they go out without `rom` and `speed`, as at a set's start).
     */
    fun moved(): List<LiveOut> {
        val out = ArrayList<LiveOut>()
        measured.lastOrNull()?.let { if (it.bottomArrive == null) out += finish(it, it.counted) }
        ts.clear(); ys.clear()
        stretchFrom = measured.size
        if (ref != null) retake = true
        liftFrom = null; stuck = false; stillFor = 0.0; liftLow = Double.POSITIVE_INFINITY
        lastBottomArrive = null
        return out
    }

    private fun sendRep(m: Measured): List<LiveOut> {
        if (ref != null && !retake) { m.refRange = refRange; m.refSpeed = refSpeed }
        val rep = toRep(m)
        val out = ArrayList<LiveOut>()
        out += LiveOut.Rep(rep)
        if (ref != null && !retake) out += LiveOut.Tired(fatigue.rep(RepFacts(m.n, rep.ms, rep.up ?: 0, rep.speed, rep.rom, m.pause, m.stalled)))
        return out
    }

    private fun toRep(m: Measured): LiveRep {
        val arrive = m.bottomArrive
        val downSec = if (arrive != null) arrive - m.topLeave else estimateDown(m)
        val end = arrive ?: m.counted
        val durSec = if (arrive != null) arrive - m.liftStart else (m.topLeave - m.liftStart) + downSec
        return LiveRep(
            m.n, ms(end), ms(durSec), ms(m.upSec), ms(downSec),
            if (m.refRange > 0) round2(m.range / m.refRange) else null,
            if (m.refSpeed > 0) round2(m.speed / m.refSpeed) else null,
            arrive != null,
        )
    }

    /** Half way down: the time down so far, stretched by how much of the way down is still to go. */
    private fun estimateDown(m: Measured): Double {
        val y = at(m.counted) ?: return m.counted - m.topLeave
        val done = ((m.top - y) / max(m.range, 1e-6)).coerceIn(0.3, 1.0)
        return (m.counted - m.topLeave) / done * (1 - LiveTuning.BOTTOM_BAND)
    }

    /** Measures a counted rep on the heights. Null when there are not enough of them. */
    private fun measure(n: Int, start: Double, end: Double): Measured? {
        val from = max(start - 0.5, measured.lastOrNull()?.topLeave ?: Double.NEGATIVE_INFINITY)
        var iTop = -1
        for (i in ts.indices) if (ts[i] >= start - 0.1 && ts[i] <= end && (iTop < 0 || ys[i] > ys[iTop])) iTop = i
        if (iTop < 0) return null
        var iLow = -1
        for (i in ts.indices) if (ts[i] >= from && i <= iTop && (iLow < 0 || ys[i] < ys[iLow])) iLow = i
        if (iLow < 0 || iTop - iLow < 2) return null
        val top = ys[iTop]; val bottom = ys[iLow]
        val range = top - bottom
        if (range <= 1e-4) return null
        var liftStart = ts[iLow]
        for (i in iLow..iTop) if (ys[i] <= bottom + LiveTuning.LIFT_FROM * range) liftStart = ts[i]
        var topArrive = ts[iTop]
        for (i in iLow..iTop) if (ts[i] >= liftStart && ys[i] >= top - LiveTuning.TOP_BAND * range) { topArrive = ts[i]; break }
        var topLeave = ts[iTop]
        for (i in iTop until ts.size) { if (ts[i] > end) break; if (ys[i] >= top - LiveTuning.TOP_BAND * range) topLeave = ts[i] }
        val pause = lastBottomArrive?.let { (liftStart - it).coerceAtLeast(0.0) } ?: 0.0
        return Measured(n, start, end, bottom, top, liftStart, topArrive, topLeave, pause)
    }

    /** The rep waiting for its bottom: finished once the heights show it arrived. */
    private fun settle(now: Double): List<LiveOut> {
        val m = measured.lastOrNull() ?: return emptyList()
        if (m.bottomArrive != null) return emptyList()
        var low = Double.POSITIVE_INFINITY
        var lowT = m.counted
        var done = false
        for (i in ts.indices) {
            if (ts[i] < m.topLeave) continue
            val y = ys[i]
            if (y < low) { low = y; lowT = ts[i] }
            if (ts[i] > m.counted && (y >= low + LiveTuning.RISE_AGAIN * m.range || ts[i] - lowT >= LiveTuning.REST_SEC)) { done = true; break }
        }
        if (!done && now - lowT < LiveTuning.REST_SEC) return emptyList()
        if (low == Double.POSITIVE_INFINITY) return emptyList()
        return finish(m, lowT, low)
    }

    private fun finish(m: Measured, limit: Double, lowest: Double? = null): List<LiveOut> {
        var low = lowest
        if (low == null) {
            low = Double.POSITIVE_INFINITY
            for (i in ts.indices) if (ts[i] >= m.topLeave && ts[i] <= limit) low = min(low!!, ys[i])
        }
        var arrive = limit
        for (i in ts.indices) if (ts[i] >= m.topLeave && ys[i] <= low!! + LiveTuning.BOTTOM_BAND * m.range) { arrive = ts[i]; break }
        m.bottomArrive = max(arrive, m.topLeave)
        lastBottomArrive = m.bottomArrive
        return sendRep(m)
    }

    /** In a lift, after the reference: stalls and grinds are news at once, a lift that falls back is a missed rep. */
    private fun watchLift(t: Double): List<LiveOut> {
        if (ref == null || retake || ts.size < 3) return emptyList()
        val last = measured.lastOrNull() ?: return emptyList()
        val y = ys.last()
        val from = liftFrom
        if (from == null) {
            // Waiting at the bottom (the last rep must have arrived there): the lowest point is where the lift starts.
            liftLow = min(liftLow, y)
            if (last.bottomArrive != null && y > liftLow + LiveTuning.LIFT_FROM * refRange) {
                liftFrom = t; liftHigh = y; stillFor = 0.0; topped = false; struggled = false
            }
            return emptyList()
        }
        liftHigh = max(liftHigh, y)
        val out = ArrayList<LiveOut>()
        if (!topped && liftHigh >= liftLow + 0.85 * refRange * (last.range / refRange).coerceIn(0.5, 1.2)) topped = true
        if (!topped) {
            val back = at(t - LiveTuning.STILL_WINDOW)
            val dt = t - ts[ts.size - 2]
            // Stuck: hardly moving, part way up (not at the top of a shorter rep: that is a hold), and already
            // slower than the first reps' whole lift.
            val still = back != null && kotlin.math.abs(y - back) < FatigueTuning.STALL_SPEED * refSpeed * LiveTuning.STILL_WINDOW
            val partWay = y > liftLow + LiveTuning.LIFT_FROM * refRange && y < liftLow + LiveTuning.STALL_BELOW * last.range
            stillFor = if (still && partWay && t - from >= refUp) stillFor + dt else 0.0
            // A slow lift is a grind only while still part way up (a shorter rep holding at its top is not).
            fatigue.lift(ms(t), if (partWay) t - from else 0.0, last.upSec, refUp, stillFor)?.let {
                if (it.zone == Zone.Failing) { stuck = true; struggled = true }
                out += LiveOut.Tired(it)
            }
        }
        if (y <= liftLow + LiveTuning.BOTTOM_BAND * refRange) {
            // Back at the bottom without the counter counting it: a missed rep if it got some way up and stayed a while.
            if (!topped && struggled && liftHigh - liftLow >= LiveTuning.MISS_FROM * refRange) out += LiveOut.Tired(fatigue.missed(ms(t)))
            liftFrom = null; stillFor = 0.0; liftLow = y; struggled = false
        }
        return out
    }

    /** The set is over: the last rep is finished with what there is, and the whole list and summary come out. */
    fun end(t: Double): Pair<List<LiveOut>, LiveSummary> {
        val out = ArrayList<LiveOut>()
        measured.lastOrNull()?.let { if (it.bottomArrive == null) out += finish(it, t) }
        val byN = LinkedHashMap<Int, LiveRep>()
        for (r in plain.values) byN[r.n] = r
        for (m in measured) byN[m.n] = toRep(m)
        val reps = byN.values.sortedBy { it.n }
        val withUp = reps.mapNotNull { it.up }
        val roms = reps.mapNotNull { it.rom }
        val s = fatigue.last
        val summary = LiveSummary(
            reps, if (reps.isEmpty()) null else reps.map { it.dur }.average().roundToInt(), withUp.minOrNull(),
            s?.slow, if (roms.isEmpty()) null else round2(roms.average()), s?.level, fatigue.verdict(),
        )
        return out to summary
    }

    private fun at(t: Double): Double? {
        if (ts.isEmpty() || t < ts.first()) return null
        var i = ts.size - 1
        while (i > 0 && ts[i] > t) i--
        return ys[i]
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
    }

    private fun ms(s: Double): Int = (s * 1000).roundToInt()
    private fun round2(x: Double) = Math.round(x * 100) / 100.0
    private fun round3(x: Double) = Math.round(x * 1000) / 1000.0
}
