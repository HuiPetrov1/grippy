// SPDX-License-Identifier: MPL-2.0
// Grippy: counting reps from the weight going up and down. Pure maths, no Android. Not part of upstream.
//
// No longer used by the camera (since 2 Dec 2026 the camera follows the plates only: PlateTracker.kt; it never
// falls back to the hand or to movement in general). Kept as the port of the lab's reference counter, for replaying
// older traces and for its tests; RepMark and the grid sizes here are still used.
//
// A line-for-line port of FlowField / Zig / WeightCounter in the reference counter (repcounter.py, run 5).
// On the user's real sets no hand was ever found (a strap over the knuckles, the phone a few steps away),
// so everything hung on the whole-picture counter: it follows any change of brightness, has no idea where
// the movement is or which way it goes, and needs the movement to be a real share of the whole picture's
// contrast (a small hanging weight was not). What the exercises share is a weight hanging from a strap that
// goes UP AND DOWN. So: measure how far the picture's contents move vertically, tile by tile ([FlowField]),
// find the tiles that move together (the weight, the strap, the hand), and count each rise and return of
// that one number ([WeightCounter]). Sideways movement (the weight swinging like a pendulum) is not
// measured at all, and movement elsewhere in the picture does not reach the number.
// `WeightReferenceTests` replays lab clips through this file and checks it against the reference's output.

package app.grippy.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Every number that decides what the weight counter counts. Reasons and measurements: REPORT.md, "Run 5". */
object WeightTuning {
    /** The picture for this: 64 × 48 brightness values in the camera buffer's orientation. */
    const val FLOW_W = 64
    const val FLOW_H = 48
    const val FLOW_DIM = FLOW_W * FLOW_H
    /** A tile is 8 × 8 cells; tiles overlap by half. */
    const val TILE = 8
    const val TILE_STEP = 4
    const val TILES_X = (FLOW_W - TILE) / TILE_STEP + 1
    const val TILES_Y = (FLOW_H - TILE) / TILE_STEP + 1
    const val TILES = TILES_X * TILES_Y
    /**
     * How many times the picture is blurred (1 2 1) before movement is measured. A strap or the edge of a
     * plate is thinner than a cell: unblurred, a sideways swing of it reads as up-and-down movement at its ends.
     */
    const val FLOW_BLUR = 1
    /** A dark picture's noise is not blown up to full scale. */
    const val FLOW_SD_FLOOR = 4.0
    /** Added to a tile's squared gradients, per cell: a tile without edges reports about no movement. */
    const val FLOW_LAMBDA = 0.02
    /** Cells per frame above which the half-size picture's (coarser, longer-reaching) answer is used. */
    const val FLOW_BIG = 0.7
    /** Frames further apart than this are not compared (the camera stalled). */
    const val FLOW_MAX_GAP_SEC = 0.25

    const val BUFFER_SEC = 20.0
    const val WINDOW_SEC = 6.0
    /** Cells the weight must travel (after removing the window's drift) to be a movement at all. */
    const val MIN_RANGE = 0.12
    /**
     * The followed tiles must move the same way: |sum of their weights| ÷ sum of |weights|. A weight being
     * lifted: 0.74–1.0 on every clip and made-up set. A weight only swinging sideways reads as its two ends
     * going opposite ways (0.0–0.45), as does a turning plate.
     */
    const val TOGETHER = 0.7
    /** A turn counts once the signal has come back this share of the usual swing… */
    const val ZIG = 0.3
    /** …and a rep counts once it has come back this share of its own rise. */
    const val RETURN = 0.5
    /** A rep starts when the signal has left its low point by this share of [ZIG]'s step. */
    const val START = 0.25
    /** A rise and return quicker than this is a shake, not a rep. */
    const val MIN_REP_SEC = 0.25
    const val MAX_REP_SEC = 15.0
    const val MIN_REL_AMP = 0.4
    const val MAX_REL_AMP = 2.5
    const val MIN_REL_DUR = 0.4
    /** A grinding last rep is slower: up to 3 × the usual one. */
    const val MAX_REL_DUR = 3.0
    /**
     * Share of all vertical movement in the picture that is the followed movement, during a rep: at least
     * half the usual share. Waving the arm about after the weight is down moves the picture a lot and the
     * followed tiles little.
     */
    const val MIN_REL_SHARE = 0.5
    /**
     * A rep that comes later than this many usual rep-to-rep times (and [GAP_MIN_SEC]) after the one before
     * is held back until another follows in time: a lone movement after the set is not a rep.
     */
    const val GAP_FACTOR = 3.0
    const val GAP_MIN_SEC = 2.5
    /**
     * The followed position goes this many usual swings below where the last rep started, or this many
     * above where it peaked: the weight was put down or carried off. Counting stops until the same movement
     * (place, size, pace) is seen again for [RETURN_REPS] reps.
     */
    const val LEAVE = 2.5
    const val RETURN_REPS = 5
    /** "The same place": the tiles' shares of the old and the new movement overlap this much. */
    const val SAME_PLACE = 0.5
    /** No rep for this many usual rep-to-rep times (and [RELEARN_MIN_SEC]) while something moves: learn again. */
    const val RELEARN_FACTOR = 5.0
    const val RELEARN_MIN_SEC = 5.0
    /**
     * While learning the usual swing is not known: the window's travel is tried first, then half and a
     * quarter of it (reps riding a slow bob of the arm are a fraction of the travel).
     */
    val SCALES = doubleArrayOf(1.0, 0.5, 0.25)
}

private fun dot(a: DoubleArray, b: DoubleArray): Double {
    var s = 0.0
    for (i in a.indices) s += a[i] * b[i]
    return s
}

private fun median(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val s = values.sorted()
    val n = s.size
    return if (n % 2 == 1) s[n / 2] else 0.5 * (s[n / 2 - 1] + s[n / 2])
}

private fun usual(values: List<Double>): Double =
    median(values.subList(max(0, values.size - RepTuning.TYPICAL_OF_LAST), values.size))

/**
 * Per frame: how fast each tile's contents move along the picture's vertical, in cells per second
 * ([WeightTuning.TILES] numbers, row-major over the buffer's tiles). [verticalIsX]: the camera buffer's x axis
 * is the upright picture's vertical (a phone standing upright: the buffer is the picture turned a quarter).
 */
class FlowField(private val verticalIsX: Boolean) {
    private var prev: DoubleArray? = null
    private var prevT = 0.0

    /** [grid]: [WeightTuning.FLOW_DIM] brightness bytes, row-major. Null for the first frame. */
    fun push(t: Double, grid: ByteArray): DoubleArray? {
        val cur = normalise(grid)
        val before = prev
        val beforeT = prevT
        prev = cur
        prevT = t
        if (before == null) return null
        val out = DoubleArray(WeightTuning.TILES)
        val dt = t - beforeT
        if (dt <= 0 || dt > WeightTuning.FLOW_MAX_GAP_SEC) return out
        val w = WeightTuning.FLOW_W
        val h = WeightTuning.FLOW_H
        val fine = lucasKanade(before, cur, w, h, WeightTuning.TILE, WeightTuning.TILE_STEP)
        val coarse = lucasKanade(half(before, w, h), half(cur, w, h), w / 2, h / 2, WeightTuning.TILE / 2, WeightTuning.TILE_STEP / 2)
        // Per tile: the fine answer, unless the coarse one says it moved more than FLOW_BIG cells.
        for (k in 0 until WeightTuning.TILES) {
            val big = max(abs(coarse.first[k]), abs(coarse.second[k])) * 2.0 > WeightTuning.FLOW_BIG
            val d = if (verticalIsX) (if (big) coarse.first[k] * 2.0 else fine.first[k]) else (if (big) coarse.second[k] * 2.0 else fine.second[k])
            out[k] = d / dt
        }
        return out
    }

    /** Mean 0, in units of the picture's contrast. */
    private fun normalise(grid: ByteArray): DoubleArray {
        val n = WeightTuning.FLOW_DIM
        var sum = 0.0
        for (i in 0 until n) sum += (grid[i].toInt() and 0xFF)
        val mean = sum / n
        val out = DoubleArray(n)
        var sq = 0.0
        for (i in 0 until n) { val d = (grid[i].toInt() and 0xFF) - mean; out[i] = d; sq += d * d }
        val sd = max(sqrt(sq / n), WeightTuning.FLOW_SD_FLOOR)
        for (i in 0 until n) out[i] /= sd
        var blurred = out
        repeat(WeightTuning.FLOW_BLUR) { blurred = blur(blurred) }
        return blurred
    }

    /**
     * Each value becomes (1 2 1) ÷ 4 of itself and its neighbours, across and then down (the edge value
     * stands in for a missing neighbour).
     */
    private fun blur(a: DoubleArray): DoubleArray {
        val w = WeightTuning.FLOW_W
        val h = WeightTuning.FLOW_H
        val across = DoubleArray(a.size)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            across[i] = 0.25 * a[if (x > 0) i - 1 else i] + 0.5 * a[i] + 0.25 * a[if (x < w - 1) i + 1 else i]
        }
        val out = DoubleArray(a.size)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            out[i] = 0.25 * across[if (y > 0) i - w else i] + 0.5 * across[i] + 0.25 * across[if (y < h - 1) i + w else i]
        }
        return out
    }

    /** The picture at half size: each value the mean of 2 × 2. */
    private fun half(a: DoubleArray, w: Int, h: Int): DoubleArray {
        val hw = w / 2
        val out = DoubleArray(hw * (h / 2))
        for (y in 0 until h / 2) for (x in 0 until hw) {
            val o = 2 * y * w + 2 * x
            out[y * hw + x] = 0.25 * (a[o] + a[o + w] + a[o + 1] + a[o + w + 1])
        }
        return out
    }

    /**
     * How far each tile's contents moved from [p] to [c], in cells: (right, down). Least squares on
     * brightness constancy (Lucas–Kanade): gradients of the two pictures' average, their difference in time.
     */
    private fun lucasKanade(p: DoubleArray, c: DoubleArray, w: Int, h: Int, tile: Int, step: Int): Pair<DoubleArray, DoubleArray> {
        val n = w * h
        val ix = DoubleArray(n)
        val iy = DoubleArray(n)
        val it = DoubleArray(n)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (x in 1 until w - 1) ix[i] = (0.5 * (p[i + 1] + c[i + 1]) - 0.5 * (p[i - 1] + c[i - 1])) / 2.0
            if (y in 1 until h - 1) iy[i] = (0.5 * (p[i + w] + c[i + w]) - 0.5 * (p[i - w] + c[i - w])) / 2.0
            it[i] = c[i] - p[i]
        }
        val rows = (h - tile) / step + 1
        val cols = (w - tile) / step + 1
        val u = DoubleArray(rows * cols)
        val v = DoubleArray(rows * cols)
        val lam = WeightTuning.FLOW_LAMBDA * tile * tile
        for (r in 0 until rows) for (col in 0 until cols) {
            var sxx = lam; var syy = lam; var sxy = 0.0; var sxt = 0.0; var syt = 0.0
            for (y in r * step until r * step + tile) {
                var i = y * w + col * step
                for (x in 0 until tile) {
                    val gx = ix[i]; val gy = iy[i]; val gt = it[i]
                    sxx += gx * gx; syy += gy * gy; sxy += gx * gy; sxt += gx * gt; syt += gy * gt
                    i++
                }
            }
            val det = sxx * syy - sxy * sxy
            u[r * cols + col] = -(syy * sxt - sxy * syt) / det
            v[r * cols + col] = -(sxx * syt - sxy * sxt) / det
        }
        return u to v
    }
}

/** A rise and return found by [Zig]. */
class Swing(val t: Double, val start: Double, val amp: Double, val dur: Double, val low: Double, val share: Double)

/**
 * Rises and returns of one number: a rep is a rise of at least [WeightTuning.ZIG] × the usual swing above the
 * lowest point since the last rep, followed by coming back at least that much and [WeightTuning.RETURN] of
 * the rise (of the usual swing, if the rise was bigger: the whole thing may have moved up with it). The
 * level itself does not matter, so a slow drift or sway of the whole thing does not either.
 */
class Zig {
    private var rising = false
    private var hasLow = false
    var low = 0.0
        private set
    private var lowT = 0.0
    private var lowEa = 0.0
    private var lowEt = 0.0
    private var high = 0.0

    val started: Boolean get() = hasLow

    /** [usual]: the usual swing. [ea], [et]: running totals of the followed movement's energy and of all movement's. */
    fun step(t: Double, y: Double, usual: Double, ea: Double, et: Double): Swing? {
        if (!hasLow || (!rising && y < low)) {
            hasLow = true
            low = y; lowT = t; lowEa = ea; lowEt = et
            return null
        }
        val delta = WeightTuning.ZIG * usual
        if (!rising) {
            if (y <= low + WeightTuning.START * delta) {
                // Still down there (resting, or just turning): the rep has not started yet.
                lowT = t; lowEa = ea; lowEt = et
            } else if (y >= low + delta) {
                rising = true
                high = y
            }
            return null
        }
        if (y > high) { high = y; return null }
        val rise = high - low
        if (high - y < max(delta, WeightTuning.RETURN * min(rise, usual))) return null
        val swing = Swing(t, lowT, rise, t - lowT, low, (ea - lowEa) / max(et - lowEt, RepTuning.EPS))
        rising = false
        low = y; lowT = t; lowEa = ea; lowEt = et
        return swing
    }
}

/**
 * Counts reps in the tiles' vertical speeds ([FlowField]). Like [SignalCounter]: learns which tiles move
 * together (the direction of greatest movement among the tile speeds of the last [WeightTuning.WINDOW_SEC]),
 * holds back until [RepTuning.CONFIRM_REPS] alike reps, then counts each rise and return live.
 */
class WeightCounter {
    private class Point(val t: Double, val y: Double, val ea: Double, val et: Double)

    private val times = ArrayList<Double>()
    private val speeds = ArrayList<DoubleArray>()
    private var lastT: Double? = null
    private var lastLearnAt = Double.NEGATIVE_INFINITY
    private var freeAxis: DoubleArray? = null
    var locked = false
        private set
    /** Whether the movement was found at any time in this set. */
    var everLocked = false
        private set
    private var axis: DoubleArray? = null
    private var scale = 1.0
    private var home = 1
    /** The followed position, cells, rising = away from home. */
    private var y = 0.0
    private var ea = 0.0
    private var et = 0.0
    private var zig = Zig()
    private val typAmp = ArrayList<Double>()
    private val typDur = ArrayList<Double>()
    private val typShare = ArrayList<Double>()
    private val typGap = ArrayList<Double>()
    /** Where the last counted rep started. */
    private var base = 0.0
    /** The movement that was being counted before counting stopped… */
    private var wasAxis: DoubleArray? = null
    /** …and it stopped because the weight left. */
    private var left = false
    val reps = ArrayList<CountedRep>()
    private var lastRepAt = Double.NEGATIVE_INFINITY
    private var pending: Swing? = null
    var pvAxis: DoubleArray? = null
        private set
    private var pvScale = 1.0
    private var pvY = 0.0
    private var pvLow = 0.0
    private var pvRange = 0.0

    val count: Int get() = reps.size

    /** −1 (home) … 1 (the far side) of the followed movement, for display. */
    fun signal(): Double {
        if (locked && typAmp.isNotEmpty() && zig.started) {
            val typ = usual(typAmp)
            if (typ > 0) return (2.0 * (y - zig.low) / typ - 1.0).coerceIn(-1.0, 1.0)
        }
        if (pvAxis != null && pvRange > 0) return (2.0 * (pvY - pvLow) / pvRange - 1.0).coerceIn(-1.0, 1.0)
        return 0.0
    }

    /** How much each tile belongs to the followed movement, 0…1 (for showing where it looks). */
    fun weights(): DoubleArray? {
        val a = (if (locked) axis else pvAxis) ?: return null
        var m = 0.0
        for (x in a) m = max(m, abs(x))
        if (m <= 0) return null
        return DoubleArray(a.size) { abs(a[it]) / m }
    }

    fun push(t: Double, v: DoubleArray): List<CountedRep> {
        val out = ArrayList<CountedRep>()
        val dt = lastT?.let { max(t - it, 0.0) } ?: 0.0
        lastT = t
        times.add(t); speeds.add(v)
        while (times.size > 2 && t - times[0] > WeightTuning.BUFFER_SEC) { times.removeAt(0); speeds.removeAt(0) }
        val followed = axis
        val preview = pvAxis
        if (locked && followed != null) {
            val q = dot(followed, v)
            y += home * q / scale * dt
            ea += q * q * dt
            et += dot(v, v) * dt
            val typ = usual(typAmp)
            if (y < base - WeightTuning.LEAVE * typ || y > base + (1.0 + WeightTuning.LEAVE) * typ) {
                unlock()        // the weight left: put down, or carried off
                left = true
            } else {
                out += advance(t)
            }
        } else if (preview != null) {
            pvY += dot(preview, v) / pvScale * dt
        }
        if (t - lastLearnAt >= RepTuning.AXIS_EVERY_SEC && times.size >= RepTuning.MIN_FRAMES) {
            lastLearnAt = t
            out += learn(t)
        }
        return out
    }

    // ---- learning ----

    /** Direction of greatest movement among the rows of [w] (speeds: not centred). */
    private fun powerAxis(w: List<DoubleArray>, warm: DoubleArray?): DoubleArray? {
        val dim = WeightTuning.TILES
        var reseeded = warm == null
        var v = warm ?: seed(w) ?: return null
        var round = 0
        while (round < RepTuning.POWER_ITERATIONS) {
            val next = DoubleArray(dim)
            for (row in w) { val p = dot(row, v); for (j in 0 until dim) next[j] += row[j] * p }
            val norm = sqrt(dot(next, next))
            if (norm < RepTuning.EPS) {
                if (reseeded) return null
                v = seed(w) ?: return null
                reseeded = true
                round = 0
                continue
            }
            for (j in 0 until dim) next[j] /= norm
            v = next
            round++
        }
        return v
    }

    /** The frame with the most movement. */
    private fun seed(w: List<DoubleArray>): DoubleArray? {
        var best = -1
        var bd = 0.0
        for (i in w.indices) { val dd = dot(w[i], w[i]); if (dd > bd) { bd = dd; best = i } }
        if (best < 0 || bd < 1e-18) return null
        val r = sqrt(bd)
        return DoubleArray(w[best].size) { w[best][it] / r }
    }

    /** The buffered frames after [tFrom]: position along [a], energy on it so far, all energy so far. */
    private fun series(a: DoubleArray, s: Double, tFrom: Double): List<Point> {
        val out = ArrayList<Point>()
        var py = 0.0; var pea = 0.0; var pet = 0.0
        var lt: Double? = null
        for (i in times.indices) {
            val t = times[i]
            if (t <= tFrom) { lt = t; continue }
            val dt = lt?.let { t - it } ?: 0.0
            lt = t
            val v = speeds[i]
            val q = dot(a, v)
            py += q / s * dt
            pea += q * q * dt
            pet += dot(v, v) * dt
            out.add(Point(t, py, pea, pet))
        }
        return out
    }

    /** How far the position travels after [tFrom] once its straight-line drift is taken out. */
    private fun travel(series: List<Point>, tFrom: Double): Double {
        val pts = series.filter { it.t >= tFrom }
        val n = pts.size
        if (n < 3) return 0.0
        var tm = 0.0; var ym = 0.0
        for (p in pts) { tm += p.t; ym += p.y }
        tm /= n; ym /= n
        var stt = 0.0; var sty = 0.0
        for (p in pts) { stt += (p.t - tm) * (p.t - tm); sty += (p.t - tm) * (p.y - ym) }
        val slope = if (stt > 0) sty / stt else 0.0
        val res = DoubleArray(n) { pts[it].y - ym - slope * (pts[it].t - tm) }
        res.sort()
        return res[min(n - 1, (n * RepTuning.HIGH_SHARE).toInt())] - res[min(n - 1, (n * RepTuning.LOW_SHARE).toInt())]
    }

    private fun alikeRun(reps: List<Swing>): List<Swing> {
        if (reps.isEmpty()) return emptyList()
        val run = ArrayList<Swing>()
        run.add(reps.last())
        for (i in reps.size - 2 downTo 0) {
            val r = reps[i]
            var ok = run[0].start - r.t <= RepTuning.MAX_GAP_SEC
            for (q in run) {
                if (max(r.dur, q.dur) / max(min(r.dur, q.dur), 1e-3) > RepTuning.ALIKE_DUR) ok = false
                if (max(r.amp, q.amp) / max(min(r.amp, q.amp), 1e-6) > RepTuning.ALIKE_AMP) ok = false
            }
            if (!ok) break
            run.add(0, r)
        }
        return run
    }

    private fun learn(t: Double): List<CountedRep> {
        var k0 = 0
        while (times[k0] < t - WeightTuning.WINDOW_SEC) k0++
        val w = speeds.subList(k0, speeds.size)
        if (w.size < RepTuning.MIN_FRAMES) return emptyList()
        var v = powerAxis(w, freeAxis) ?: return emptyList()
        val free = freeAxis
        if (free != null && dot(free, v) < 0) v = DoubleArray(v.size) { -v[it] }
        freeAxis = v
        var s = 0.0
        var sum = 0.0
        for (x in v) { s += abs(x); sum += x }
        if (s <= 0) return emptyList()
        val together = abs(sum) / s >= WeightTuning.TOGETHER
        val followed = axis
        if (!locked || followed == null) {
            if (!together) { pvAxis = null; return emptyList() }
            return tryLock(t, v, s)
        }
        val typ = usual(typAmp)
        val d = dot(v, followed)
        val moved = travel(series(v, s, t - WeightTuning.WINDOW_SEC), t - WeightTuning.WINDOW_SEC)
        if (abs(d) >= RepTuning.AXIS_KEEP_COS && moved >= RepTuning.HOLD_SHARE * typ && together) {
            // The same movement, still going: follow it (the position carries on: it is summed speed).
            axis = if (d > 0) v else DoubleArray(v.size) { -v[it] }
            scale = s
            return emptyList()
        }
        val gap = if (typGap.isNotEmpty()) usual(typGap) else usual(typDur)
        if (t - lastRepAt > max(WeightTuning.RELEARN_MIN_SEC, WeightTuning.RELEARN_FACTOR * gap) && moved >= WeightTuning.MIN_RANGE) {
            unlock()            // something moves and it is not being counted: learn again
        }
        return emptyList()
    }

    /** Stop counting (the count is kept) until the movement is found again. */
    private fun unlock() {
        wasAxis = axis
        locked = false
        pvAxis = null
        pending = null
    }

    private fun tryLock(t: Double, v: DoubleArray, s: Double): List<CountedRep> {
        val line = series(v, s, lastRepAt)
        val moved = travel(line, t - WeightTuning.WINDOW_SEC)
        if (moved < WeightTuning.MIN_RANGE || line.isEmpty()) {
            pvAxis = null
            return emptyList()
        }
        // Preview of the latest movement, for the on-screen signal only.
        pvAxis = v; pvScale = s; pvRange = moved
        pvY = line.last().y
        var lowest = Double.POSITIVE_INFINITY
        for (p in line) if (p.t >= t - WeightTuning.WINDOW_SEC) lowest = min(lowest, p.y)
        pvLow = lowest
        val was = if (typDur.isNotEmpty()) usual(typDur) else null
        val before = wasAxis
        if (before != null) {
            // After a break only the movement that was being counted: the same place…
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (i in v.indices) { val a = abs(v[i]); val b = abs(before[i]); ab += a * b; aa += a * a; bb += b * b }
            if (ab / max(sqrt(aa * bb), RepTuning.EPS) < WeightTuning.SAME_PLACE) return emptyList()
        }
        val need = if (left) WeightTuning.RETURN_REPS else RepTuning.CONFIRM_REPS
        var bestHome = 0
        var bestRun: List<Swing>? = null
        var bestZig: Zig? = null
        for (share in WeightTuning.SCALES) {
            val size = share * moved
            for (h in intArrayOf(1, -1)) {
                val z = Zig()
                val found = ArrayList<Swing>()
                for (p in line) {
                    val swing = z.step(p.t, h * p.y, size, p.ea, p.et) ?: continue
                    if (swing.dur >= WeightTuning.MIN_REP_SEC && swing.dur <= WeightTuning.MAX_REP_SEC) found.add(swing)
                }
                val run = alikeRun(found)
                if (run.size < need || t - run.last().t > RepTuning.MAX_GAP_SEC) continue
                if (median(run.map { it.amp }) < WeightTuning.MIN_RANGE) continue    // a smaller scale found wiggles, not reps
                if (was != null) {
                    // …the same pace and the same size.
                    val dur = median(run.map { it.dur })
                    if (max(dur, was) / max(min(dur, was), 1e-3) > WeightTuning.MAX_REL_DUR) continue
                    val amp = median(run.map { it.amp })
                    val wasAmp = usual(typAmp)
                    if (max(amp, wasAmp) / max(min(amp, wasAmp), 1e-6) > WeightTuning.MAX_REL_AMP) continue
                }
                val best = bestRun
                if (best == null || run[0].start < best[0].start) { bestHome = h; bestRun = run; bestZig = z }
            }
            if (bestRun != null) break
        }
        val run = bestRun ?: return emptyList()
        locked = true
        everLocked = true
        axis = v; scale = s; home = bestHome
        zig = bestZig ?: Zig()
        y = bestHome * line.last().y; ea = line.last().ea; et = line.last().et
        base = run.last().low
        pending = null
        left = false
        val out = ArrayList<CountedRep>()
        for (r in run) {
            typAmp.add(r.amp); typDur.add(r.dur); typShare.add(r.share)
            if (reps.isNotEmpty()) typGap.add(r.t - lastRepAt)
            out.add(emit(r))
        }
        return out
    }

    // ---- counting ----

    private fun emit(r: Swing): CountedRep {
        val typ = if (typAmp.isNotEmpty()) usual(typAmp) else r.amp
        val rep = CountedRep(r.t, min(r.t - lastRepAt, r.dur), r.dur, if (typ > 0) r.amp / typ else 0.0)
        reps.add(rep)
        lastRepAt = r.t
        return rep
    }

    private fun advance(t: Double): List<CountedRep> {
        val typA = usual(typAmp)
        val swing = zig.step(t, y, typA, ea, et) ?: return emptyList()
        val typD = usual(typDur)
        val typS = usual(typShare)
        if (swing.dur < max(WeightTuning.MIN_REP_SEC, WeightTuning.MIN_REL_DUR * typD) ||
            swing.dur > min(WeightTuning.MAX_REP_SEC, WeightTuning.MAX_REL_DUR * typD)) return emptyList()
        if (swing.amp < WeightTuning.MIN_REL_AMP * typA || swing.amp > WeightTuning.MAX_REL_AMP * typA) return emptyList()
        if (swing.share < WeightTuning.MIN_REL_SHARE * typS) return emptyList()
        val gap = if (typGap.isNotEmpty()) usual(typGap) else typD
        val wait = max(WeightTuning.GAP_MIN_SEC, WeightTuning.GAP_FACTOR * gap)
        val first = pending
        if (first != null) {
            pending = null
            if (swing.t - first.t <= wait) return listOf(count(first), count(swing))
        }
        if (swing.t - lastRepAt > wait) {
            pending = swing     // a lone movement after a break: wait for the next one
            return emptyList()
        }
        return listOf(count(swing))
    }

    private fun count(swing: Swing): CountedRep {
        base = swing.low
        typAmp.add(swing.amp); typDur.add(swing.dur); typShare.add(swing.share)
        typGap.add(swing.t - lastRepAt)
        return emit(swing)
    }
}
