// SPDX-License-Identifier: MPL-2.0
// Grippy: finding the weight's plates in the camera's picture, following them and counting their lifts. Pure maths,
// no Android, so whole sets replay in tests. Not part of upstream.
//
// Why this replaced the tile method (WeightCounter, WeightHeight). In the first real set (2 Dec 2026) small black
// plates stood on a light floor at the very bottom of the picture, partly cut off, a strap going up from them to
// the hand; each rep lifted them about 1.5 % of the picture's height, less than one cell of the 64×48 picture the
// tiles worked on, while the forearm, the hand and the body moved far more. The tiles followed whatever moved
// most (the hand), and when that failed the old counters followed movement in general: 47 "reps" in 25 s. Here the
// weight is found by what it looks like and where it is, confirmed by how it moves, and followed at the camera's
// real resolution in a small window around it; when it cannot be seen, nothing is counted.
//
//  1. FIND, on a small copy of the picture (block means, ~120 cells across, [PlateFinder]): blobs clearly darker
//     than their surroundings (a box a quarter of the picture wide), at three levels of darkness, thin lines (the
//     strap) cut off first; kept when compact (they fill their box, neither a pole nor a line), the size of a plate,
//     and low in the picture (their bottom below [PlateTuning.LOW_FROM] of its height: on the floor, or hanging
//     low). A trouser leg is too tall (and its pieces at stricter darkness are marked down as pieces), the bed's
//     edge too long and thin, the wall not dark. Scored by darkness × fill × lowness × size; "found" before anything
//     moved needs [PlateTuning.SEEN_SCORE].
//  2. FOLLOW, at full resolution ([PlateTrack]): a reference patch of the plate is taken when it is found, with room
//     above it (the plate's top edge against the floor is what pins its height down; the bottom is often cut off
//     by the picture's edge). Every frame the patch is looked for around where the plate should be, by normalised
//     cross-correlation (a change of exposure changes nothing), first in steps of its own sampling and then
//     pixel by pixel, and the peak is refined to a fraction of a pixel with a parabola. The patch is never
//     replaced while the set goes on, so the height cannot drift: every frame is measured against the same patch.
//  3. CONFIRM by movement ([PlateTracker]): up to [PlateTuning.KEEP] candidates are followed at once (what has moved
//     lately first; one that has had its chance without moving gives its place to the next) and each one's height
//     runs through its own rep counter. The one that goes up and down like a lifted weight is the weight, if it also
//     looks somewhat like plates ([PlateTuning.MOVE_SCORE]: a leg bobbing along is not the weight for moving);
//     before anything has moved, the best-looking one is (and it is marked on the screen, so the person can see it
//     is the right thing). The camera's own shake is measured on still patches of the room ([Steady]) and taken out.
//  4. COUNT ([PlateCounter]) on the followed height in pixels: a rep is a rise of at least [PlateCounter.need] above
//     the lowest point since the last rep, counted the moment the plate has come back down [PlateTuning.TURN] of
//     the rise: at once, and only once (the next rep needs the plate to come down [PlateTuning.REARM] of the rise
//     first, so a wobble at the top is not a second rep).
// The numbers were set and checked on the bench in `.lab/plate/` (bench.py: made-up sets of the real scene, the
// lab's clips); `PlateTrackerTests` replays made-up sets through this file.

package app.grippy.camera

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Every number that decides what is taken for the weight and what is counted. */
object PlateTuning {
    /** The small picture for finding the plates is about this many cells across. */
    const val SMALL_W = 120
    /** Half-width of the box the surroundings are averaged over, as a share of the small picture's width. */
    const val BG_SHARE = 0.125
    /** Darker than the surroundings by these shares (three tries: a plate next to dark trousers parts at the strictest). */
    val LEVELS = doubleArrayOf(0.3, 0.45, 0.6)
    /** A plate is at least this share of the picture's width across, at most [MAX_W] across and [MAX_H] tall. */
    const val MIN_W = 0.025
    const val MAX_W = 0.45
    const val MAX_H = 0.3
    /** Share of its box the blob fills. */
    const val MIN_FILL = 0.45
    /** Height ÷ width at most (taller: a leg, a strap)… */
    const val MAX_TALL = 2.0
    /** …width ÷ height at most (wider: an edge or a line). */
    const val MAX_WIDE = 7.0
    /** The blob's bottom is below this share of the picture's height (from the top): low, on the floor. */
    const val LOW_FROM = 0.45
    /** Its mean brightness at most this share of the picture's 75th percentile: dark, not just darker. */
    const val MAX_BRIGHT = 0.62
    /** Candidates followed at once until one has shown itself to be the weight. */
    const val KEEP = 4
    /**
     * When all places are taken, one candidate followed this long (seconds) without moving gives its place to the next
     * one not tried lately, so a plate that looks less like one still gets followed and can show itself by moving…
     */
    const val EXPLORE_SEC = 3.0
    /** …and is not tried again for this long. */
    const val TRIED_SEC = 20.0
    /** What has moved lately is followed first: its score × (1 + this × its change, up to [MOVED_GREY] grey levels). */
    const val MOVED_BOOST = 2.0
    const val MOVED_GREY = 20.0
    /** A blob this share of the picture's width across, or more, gets full marks for size (plates are bigger than handles). */
    const val FULL_W = 0.12
    /**
     * A blob inside a blob of the loosest darkness this many times its box, that is no plate's shape, is a piece of
     * something else (on the first real set's frame: the black trousers broke into plate-like pieces)…
     */
    const val PART = 2.0
    /** …and scores this share. */
    const val PART_SCORE = 0.3
    /**
     * Looks enough like plates to say "found" before it has moved (on the first real set's frame the plates scored
     * 0.41, a dark block 0.36, a gripper's handle 0.25). Anything that has gone up and down like a weight is found.
     */
    const val SEEN_SCORE = 0.3
    /**
     * Looks enough like plates for its movement to make it the weight. On the lab's clips legs and sleeves bobbing
     * with the reps were taken for the weight without this; whatever moves is not the weight just for moving.
     */
    const val MOVE_SCORE = 0.1
    /** Overlap (intersection ÷ union) above which two candidates are the same thing. */
    const val SAME = 0.3

    /** The reference patch: at most this many samples across and down. */
    const val PATCH_COLS = 48
    const val PATCH_ROWS = 56
    /** Room in the patch beside the plate (share of its width), above it and below it (shares of its height). */
    const val MARGIN_X = 0.12
    const val ABOVE = 0.6
    const val BELOW = 0.15
    /** Below the patch this share of the plate's height is left free in the picture, so it can be found lower. */
    const val ROOM = 0.35
    /** Pixels looked beyond where the plate should be (plus its speed). */
    const val REACH = 6.0
    /** Match (normalised cross-correlation) at which the plate counts as seen… */
    const val SEEN_Q = 0.55
    /** …below which this frame's answer is not used… */
    const val LOST_Q = 0.45
    /** …and after this many such frames in a row it is lost. */
    const val LOST_FRAMES = 8
    /** The plate's recent look is kept while the reference matches at least this well… */
    const val RECENT_Q = 0.75
    /** …and used when the reference no longer matches (the plate tips, is partly covered) if it matches this well… */
    const val CHAIN_Q = 0.7
    /** …for at most this many frames in a row (it may drift a little; back at rest the reference takes over). */
    const val CHAIN_FRAMES = 150
    /** …and only when it matches this much better than the reference. */
    const val CHAIN_BETTER = 0.1
    /** A patch whose brightness varies less than this (grey levels, standard deviation) has nothing to follow. */
    const val MIN_CONTRAST = 2.0
    /** Frames between looks for the plates while none is followed… */
    const val SEARCH_IDLE = 3
    /** …and while one is (new candidates, before the set and between sets). */
    const val SEARCH_EVERY = 15
    /** While counting with the weight followed, only this seldom. */
    const val SEARCH_COUNTING = 30

    /** A rep's rise: at least this share of the plate's width… */
    const val MIN_RISE_W = 0.035
    /** …and this many pixels… */
    const val MIN_RISE_PX = 2.5
    /** …and this many times the height's noise from frame to frame… */
    const val NOISE_K = 7.0
    /** …and, once there are reps, this share of the usual rise (the median of the last 5). */
    const val USUAL_SHARE = 0.35
    /** Counted once the plate has come back down this share of its rise. */
    const val TURN = 0.3
    /** The next rep may begin once it has come down this share of the rise. */
    const val REARM = 0.6
    /** A lift shorter than this is a jolt, not a rep. */
    const val MIN_LIFT_SEC = 0.12
    /** A rise that takes longer than this, or a plate held up this long: start again from where it is. */
    const val MAX_REP_SEC = 10.0
    /** Reps a candidate must make (before the set or in it) to be taken for the weight over a better-looking one. */
    const val PROVEN_REPS = 2
    /** Before anything moved: another candidate this much better-looking takes over. */
    const val BETTER = 1.3

    /** Anchors for the camera's shake ([Steady]): this many… */
    const val ANCHORS = 4
    /** …each this many cells of the small picture across and down… */
    const val ANCHOR_W = 6
    const val ANCHOR_H = 4
    /** …below this share of the picture's height (nearer the plates: a phone that tips moves the bottom most)… */
    const val ANCHOR_FROM = 0.3
    /** …where no cell changed by more than this many grey levels lately (the running maximum decays by [MOTION_DECAY] a frame)… */
    const val ANCHOR_STILL = 12.0
    const val MOTION_DECAY = 0.99f
    /** …with this much edge (mean squared difference of the cells above and below, per cell). */
    const val ANCHOR_EDGE = 60.0
    /** An anchor is used while it matches at least this well… */
    const val ANCHOR_Q = 0.7
    /** …and is dropped after 10 frames further than this from the others' median (pixels). */
    const val ANCHOR_AGREE = 1.5
    /** Frames watched before anchors are chosen: on the first frames nothing has moved yet, the person looks still. */
    const val ANCHOR_WARM = 30
    /** A cell is busy above this many times the picture's 90th percentile of change (a shaking phone moves every edge). */
    const val ANCHOR_BUSY = 2.5
    /** An anchor's patch: at most this many samples across and down… */
    const val ANCHOR_COLS = 24
    const val ANCHOR_ROWS = 32
    /** …looked for this many pixels around where it should be (a phone on the floor shakes slowly). */
    const val ANCHOR_REACH = 3.0
}

/** The camera frame's brightness (0…255) in the upright picture's pixels: x across, y down. */
abstract class Grey(val width: Int, val height: Int) {
    abstract fun at(x: Int, y: Int): Int
}

/** A grey picture held in an array (tests, the bench). */
class ArrayGrey(width: Int, height: Int, private val pixels: ByteArray) : Grey(width, height) {
    override fun at(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF
}

/**
 * A camera buffer of RGBA pixels read as the upright picture. [rotation]: clockwise degrees that make the buffer
 * upright (as [LiveCrop.toBuffer]). Valid only while the camera frame is open.
 */
class BufferGrey(
    private val buffer: java.nio.ByteBuffer, bufferW: Int, bufferH: Int, rowStride: Int, pixelStride: Int, rotation: Int,
) : Grey(if (rotation % 180 == 0) bufferW else bufferH, if (rotation % 180 == 0) bufferH else bufferW) {
    // Upright (x, y) → byte index base + x × ax + y × ay.
    private val base: Int
    private val ax: Int
    private val ay: Int

    init {
        when (rotation) {
            90 -> { base = (bufferH - 1) * rowStride; ax = -rowStride; ay = pixelStride }
            180 -> { base = (bufferH - 1) * rowStride + (bufferW - 1) * pixelStride; ax = -pixelStride; ay = -rowStride }
            270 -> { base = (bufferW - 1) * pixelStride; ax = rowStride; ay = -pixelStride }
            else -> { base = 0; ax = pixelStride; ay = rowStride }
        }
    }

    override fun at(x: Int, y: Int): Int {
        val i = base + x * ax + y * ay
        val r = buffer.get(i).toInt() and 0xFF
        val g = buffer.get(i + 1).toInt() and 0xFF
        val b = buffer.get(i + 2).toInt() and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }

    companion object {
        /** A grid of [w] × [h] cells in the buffer's orientation turned upright (the same turn as the pixels). */
        fun upright(cells: FloatArray, w: Int, h: Int, rotation: Int): FloatArray {
            if (rotation % 360 == 0) return cells
            val uw = if (rotation % 180 == 0) w else h
            val uh = if (rotation % 180 == 0) h else w
            val out = FloatArray(w * h)
            for (y in 0 until uh) for (x in 0 until uw) {
                val (bx, by) = when (rotation) {
                    90 -> y to h - 1 - x
                    180 -> w - 1 - x to h - 1 - y
                    270 -> w - 1 - y to x
                    else -> x to y
                }
                out[y * uw + x] = cells[by * w + bx]
            }
            return out
        }
    }
}

/** A place found by [PlateFinder]: its box in upright pixels and how plate-like it looks. */
class PlateCandidate(
    val x0: Double, val y0: Double, val x1: Double, val y1: Double, val score: Double, val dark: Double, val fill: Double,
    /** Its box in the small picture's cells (x0, y0, x1, y1, inclusive). */
    val cells: IntArray = IntArray(4),
) {
    val w: Double get() = x1 - x0
    val h: Double get() = y1 - y0
}

private fun overlap(a: DoubleArray, b: DoubleArray): Double {
    val ix = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    val iy = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    val inter = ix * iy
    val u = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return if (u > 0) inter / u else 0.0
}

/** Either box's centre lies inside the other. */
private fun nested(a: DoubleArray, b: DoubleArray): Boolean {
    val ax = 0.5 * (a[0] + a[2]); val ay = 0.5 * (a[1] + a[3])
    val bx = 0.5 * (b[0] + b[2]); val by = 0.5 * (b[1] + b[3])
    return (ax in b[0]..b[2] && ay in b[1]..b[3]) || (bx in a[0]..a[2] && by in a[1]..a[3])
}

private fun PlateCandidate.box() = doubleArrayOf(x0, y0, x1, y1)

/** Step 1: dark, compact, plate-sized blobs low in the small picture. */
object PlateFinder {
    /**
     * [small]: the upright picture as block means, [w] × [h] cells, row-major; each cell is [block] pixels of the
     * full picture. Best first, at most a few.
     */
    fun find(small: FloatArray, w: Int, h: Int, block: Double): List<PlateCandidate> {
        val r = max(2, (PlateTuning.BG_SHARE * w).roundToInt())
        val bg = boxMean(small, w, h, r)
        val rel = FloatArray(w * h) { ((bg[it] - small[it]) / max(bg[it], 16f)) }
        val bright = percentile(small, 0.75)
        val found = ArrayList<PlateCandidate>()
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        val pix = IntArray(w * h)
        val set = BooleanArray(w * h)
        // The loosest level's blobs: which blob each cell is in, each blob's box area and whether it is plate-shaped.
        val loose = IntArray(w * h) { -1 }
        val looseArea = ArrayList<Int>()
        val looseShaped = ArrayList<Boolean>()
        for ((li, level) in PlateTuning.LEVELS.withIndex()) {
            label.fill(0)
            openAcross(rel, level, w, h, set)
            for (start in 0 until w * h) {
                if (label[start] != 0 || !set[start]) continue
                // One 4-connected blob.
                var sp = 0; var n = 0
                stack[sp++] = start; label[start] = 1
                var bx0 = w; var by0 = h; var bx1 = -1; var by1 = -1
                var sum = 0.0; var dark = 0.0
                while (sp > 0) {
                    val p = stack[--sp]
                    pix[n++] = p
                    val y = p / w; val x = p - y * w
                    if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y
                    sum += small[p]; dark += rel[p]
                    if (x > 0 && label[p - 1] == 0 && set[p - 1]) { label[p - 1] = 1; stack[sp++] = p - 1 }
                    if (x < w - 1 && label[p + 1] == 0 && set[p + 1]) { label[p + 1] = 1; stack[sp++] = p + 1 }
                    if (y > 0 && label[p - w] == 0 && set[p - w]) { label[p - w] = 1; stack[sp++] = p - w }
                    if (y < h - 1 && label[p + w] == 0 && set[p + w]) { label[p + w] = 1; stack[sp++] = p + w }
                }
                val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
                val good = shaped(n, bw, bh, w, h)
                if (li == 0) {
                    val k = looseArea.size
                    for (i in 0 until n) loose[pix[i]] = k
                    looseArea += bw * bh; looseShaped += good
                }
                if (!good) continue
                if (by1 + 1 < PlateTuning.LOW_FROM * h) continue
                if (sum / n > PlateTuning.MAX_BRIGHT * bright) continue
                val fill = n.toDouble() / (bw * bh)
                val darkness = dark / n
                val low = (((by1 + 1).toDouble() / h - PlateTuning.LOW_FROM) / (1 - PlateTuning.LOW_FROM)).coerceIn(0.0, 1.0)
                val size = min(1.0, bw / (PlateTuning.FULL_W * w))
                // A piece of something bigger that is no plate's shape (a trouser leg, at a looser darkness): not a plate.
                val k = loose[pix[0]]
                val part = k >= 0 && !looseShaped[k] && looseArea[k] > PlateTuning.PART * bw * bh
                val score = darkness * fill * low * size * (if (part) PlateTuning.PART_SCORE else 1.0)
                found += PlateCandidate(bx0 * block, by0 * block, (bx1 + 1) * block, (by1 + 1) * block, score, darkness, fill, intArrayOf(bx0, by0, bx1, by1))
            }
        }
        found.sortByDescending { it.score }
        val kept = ArrayList<PlateCandidate>()
        for (c in found) {
            val b = c.box()
            if (kept.all { k -> overlap(b, k.box()) < PlateTuning.SAME && !nested(b, k.box()) }) kept += c
        }
        return kept
    }

    /** A plate's shape and size: compact (fills its box, neither a pole nor a line) and plate-sized. */
    private fun shaped(n: Int, bw: Int, bh: Int, w: Int, h: Int): Boolean {
        if (n < 4 || bw < max(2.0, PlateTuning.MIN_W * w) || bh < 2) return false
        if (bw > PlateTuning.MAX_W * w || bh > PlateTuning.MAX_H * h) return false
        val fill = n.toDouble() / (bw * bh)
        return fill >= PlateTuning.MIN_FILL && bh <= PlateTuning.MAX_TALL * bw && bw <= PlateTuning.MAX_WIDE * bh
    }

    /**
     * The cells darker than [level], kept only where three in a row across are, then grown back by one cell each
     * side: a strap or a thin line (one or two cells wide) is cut off the plate it hangs from; a plate keeps its
     * shape. Without this a small plate and its strap make one tall blob that is no plate's shape.
     */
    internal fun openAcross(rel: FloatArray, level: Double, w: Int, h: Int, out: BooleanArray) {
        val core = BooleanArray(w * h)
        for (y in 0 until h) for (x in 1 until w - 1) {
            val i = y * w + x
            core[i] = rel[i - 1] >= level && rel[i] >= level && rel[i + 1] >= level
        }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            out[i] = core[i] || (x > 0 && core[i - 1]) || (x < w - 1 && core[i + 1])
        }
    }

    /** Mean over a (2r+1)² box, cut at the edges (summed-area table). */
    internal fun boxMean(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val ii = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0.0
            for (x in 0 until w) {
                row += a[y * w + x]
                ii[(y + 1) * (w + 1) + x + 1] = ii[y * (w + 1) + x + 1] + row
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val ya = max(0, y - r); val yb = min(h, y + r + 1)
            for (x in 0 until w) {
                val xa = max(0, x - r); val xb = min(w, x + r + 1)
                val s = ii[yb * (w + 1) + xb] - ii[ya * (w + 1) + xb] - ii[yb * (w + 1) + xa] + ii[ya * (w + 1) + xa]
                out[y * w + x] = (s / ((yb - ya) * (xb - xa))).toFloat()
            }
        }
        return out
    }

    /** numpy's default (linear) percentile. */
    internal fun percentile(a: FloatArray, q: Double): Double {
        val s = a.copyOf(); s.sort()
        val pos = q * (s.size - 1)
        val i = pos.toInt()
        return if (i + 1 < s.size) s[i] + (s[i + 1] - s[i]) * (pos - i) else s[i].toDouble()
    }
}

/** One rep as [PlateCounter] saw it, in its own pixels-up heights. Times in its clock. */
class PlateRep(val t: Double, val top: Double, val start: Double, val rise: Double, val low: Double, val peak: Double)

/** Step 4: reps in one height series (pixels, up = more), each counted at the turn. [unit]: the plate's width, px. */
class PlateCounter(private val unit: Double) {
    private var armed = true
    private var rising = false
    private var low = Double.NaN
    private var lowT = 0.0
    private var peak = 0.0
    private var peakT = 0.0
    private var prev = Double.NaN
    private var prev2 = Double.NaN
    private val d2 = ArrayList<Double>()
    val reps = ArrayList<PlateRep>()

    /** How unsteady the height is from frame to frame (pixels, one standard deviation), from its second differences. */
    fun noise(): Double {
        if (d2.size < 10) return 0.5
        val recent = d2.subList(max(0, d2.size - 90), d2.size).map { abs(it) }.sorted()
        val m = recent.size
        val median = if (m % 2 == 1) recent[m / 2] else 0.5 * (recent[m / 2 - 1] + recent[m / 2])
        return median / 0.6745 / sqrt(6.0)
    }

    /** The rise that makes a rep, pixels. */
    fun need(): Double {
        var n = maxOf(PlateTuning.MIN_RISE_W * unit, PlateTuning.MIN_RISE_PX, PlateTuning.NOISE_K * noise())
        if (reps.size >= 2) {
            val last = reps.subList(max(0, reps.size - 5), reps.size).map { it.rise }.sorted()
            val m = last.size
            val usual = if (m % 2 == 1) last[m / 2] else 0.5 * (last[m / 2 - 1] + last[m / 2])
            n = max(n, PlateTuning.USUAL_SHARE * usual)
        }
        return n
    }

    /** Where the plate rests between reps (the low the next rep starts from), when known. */
    val base: Double? get() = if (low.isNaN()) null else low

    /** Starts again from the next height (after the plate was lost: what came before is not comparable). */
    fun rearm() {
        armed = true; rising = false; low = Double.NaN; prev = Double.NaN; prev2 = Double.NaN
    }

    /** The height [y] at [t]. A rep the moment it is certain, else null. */
    fun push(t: Double, y: Double): PlateRep? {
        if (!prev.isNaN() && !prev2.isNaN()) {
            d2 += y - 2 * prev + prev2
            if (d2.size > 300) d2.subList(0, 100).clear()
        }
        prev2 = prev; prev = y
        if (low.isNaN()) { low = y; lowT = t; return null }
        if (armed) {
            if (y < low) { low = y; lowT = t }
            if (t - lowT > PlateTuning.MAX_REP_SEC) { low = y; lowT = t }
            if (!rising && y - low >= need()) { rising = true; peak = y; peakT = t }
            if (rising) {
                if (y > peak) { peak = y; peakT = t }
                val rise = peak - low
                if (peak - y >= max(PlateTuning.TURN * rise, 2.5 * noise()) && peakT - lowT >= PlateTuning.MIN_LIFT_SEC) {
                    val rep = PlateRep(t, peakT, lowT, rise, low, peak)
                    reps += rep
                    armed = false; rising = false
                    return rep
                }
                if (t - lowT > PlateTuning.MAX_REP_SEC) { rising = false; low = y; lowT = t }
            }
            return null
        }
        // After a rep: wait for the way down before the next one can start.
        val r = reps.last()
        if (y <= r.peak - PlateTuning.REARM * r.rise || t - r.t > PlateTuning.MAX_REP_SEC) { armed = true; low = y; lowT = t }
        return null
    }
}

/**
 * Step 2: one candidate followed at full resolution. Its place is a shift ([dx], [dy], pixels) of the reference
 * patch taken when it was found.
 */
class PlateTrack(grey: Grey, c: PlateCandidate, val score: Double, private val anchor: Boolean = false) {
    /** The box when found, upright pixels. */
    val box = c.box()
    /** The plate's width (pixels): the scale of everything about it. */
    val unit = c.w
    private val ox: Int
    private val oy: Int
    private val sx: Int
    private val sy: Int
    private val cols: Int
    private val rows: Int
    private val reachPx: Double
    private val patch: FloatArray
    var dx = 0.0
        private set
    var dy = 0.0
        private set
    private var vx = 0.0
    private var vy = 0.0
    /** How well the patch matched in the last frame (−1…1). */
    var q = 1.0
        private set
    private var bad = 0
    var alive: Boolean
        private set
    /** Reps since it was found: whether it moves like a lifted weight. */
    var practice = PlateCounter(unit)
    /** Reps since the set began: the count, if this is the weight. */
    var counter = PlateCounter(unit)
    /** Sampled positions looked at in the last frame (the work it cost). */
    var cost = 0
        private set

    /** The camera's shake ([Steady]) when it was found: its own shift is measured from there. */
    var base = 0.0
    /** Frames in a row an anchor disagreed with the others. */
    internal var off = 0
    /** When it was found (the tracker's clock). */
    var born = 0.0
    internal var baseX = 0.0

    init {
        val bw = c.w; val bh = c.h
        val tx0: Int; val tx1: Int; val ty0: Int; val ty1: Int
        if (anchor) {
            tx0 = c.x0.toInt(); tx1 = min(grey.width - 2, c.x1.toInt()); ty0 = c.y0.toInt(); ty1 = min(grey.height, c.y1.toInt())
        } else {
            tx0 = max(0, (c.x0 - PlateTuning.MARGIN_X * bw).toInt())
            tx1 = min(grey.width - 2, (c.x1 + PlateTuning.MARGIN_X * bw).toInt())
            val above = max(0, (c.y0 - PlateTuning.ABOVE * bh).toInt())
            val below = min(min(grey.height, (c.y1 + PlateTuning.BELOW * bh).toInt()), (grey.height - max(4.0, PlateTuning.ROOM * bh)).toInt())
            ty1 = below
            ty0 = if (below - above < 8) max(0, below - 8) else above
        }
        sx = max(1, ceilDiv(tx1 - tx0, if (anchor) PlateTuning.ANCHOR_COLS else PlateTuning.PATCH_COLS))
        sy = max(1, ceilDiv(ty1 - ty0, if (anchor) PlateTuning.ANCHOR_ROWS else PlateTuning.PATCH_ROWS))
        reachPx = if (anchor) PlateTuning.ANCHOR_REACH else PlateTuning.REACH
        cols = max(4, (tx1 - tx0) / sx)
        rows = max(4, (ty1 - ty0) / sy)
        ox = tx0; oy = ty0
        val a = FloatArray(cols * rows)
        alive = fits(grey, 0, 0)
        if (alive) sample(grey, ox, oy, a)
        var mean = 0.0
        for (v in a) mean += v
        mean /= a.size
        var norm = 0.0
        for (i in a.indices) { val d = a[i] - mean; a[i] = d.toFloat(); norm += d * d }
        norm = sqrt(norm)
        if (norm < PlateTuning.MIN_CONTRAST * sqrt(a.size.toDouble())) alive = false
        else for (i in a.indices) a[i] = (a[i] / norm).toFloat()
        patch = a
    }

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b

    /** Samples in the patch: one comparison costs this many multiplications. */
    val samples: Int get() = cols * rows

    /** Pixels up from where it was found (the plate's height, before any smoothing). */
    val up: Double get() = -dy

    /** Its box now (upright pixels). */
    fun now(): DoubleArray = doubleArrayOf(box[0] + dx, box[1] + dy, box[2] + dx, box[3] + dy)

    private fun fits(grey: Grey, dx: Int, dy: Int): Boolean {
        val x = ox + dx; val y = oy + dy
        return x >= 0 && y >= 0 && x + (cols - 1) * sx + sx / 2 < grey.width && y + (rows - 1) * sy < grey.height
    }

    /** The patch's samples at pixel ([x0], [y0]): [sx] apart across (each the mean of two pixels), [sy] apart down. */
    private fun sample(grey: Grey, x0: Int, y0: Int, out: FloatArray) {
        val half = sx / 2
        var i = 0
        for (r in 0 until rows) {
            val y = y0 + r * sy
            for (c in 0 until cols) {
                val x = x0 + c * sx
                out[i++] = if (sx > 1) 0.5f * (grey.at(x, y) + grey.at(x + half, y)) else grey.at(x, y).toFloat()
            }
        }
    }

    // The window read once per frame: every pixel row the search can reach, at the patch's columns.
    private var win = FloatArray(0)
    private var winX = 0
    private var winY = 0
    private var winCols = 0
    private var winRows = 0

    private fun read(grey: Grey, kx: Int, cx0: Int, yLo: Int, yHi: Int) {
        // One sample more each side than the search: the parabola looks one step beyond the best.
        winX = ox + cx0 - (kx + 1) * sx
        winY = max(0, oy + yLo)
        val yEnd = min(grey.height - 1, oy + yHi + (rows - 1) * sy)
        winCols = cols + 2 * (kx + 1)
        winRows = max(0, yEnd - winY + 1)
        if (win.size < winCols * winRows) win = FloatArray(winCols * winRows)
        val half = sx / 2
        for (r in 0 until winRows) {
            val y = winY + r
            for (c in 0 until winCols) {
                val x = winX + c * sx
                win[r * winCols + c] = if (x < 0 || x + half >= grey.width) 0f
                else if (sx > 1) 0.5f * (grey.at(x, y) + grey.at(x + half, y)) else grey.at(x, y).toFloat()
            }
        }
    }

    private val memo = HashMap<Long, Double>()
    private val recentMemo = HashMap<Long, Double>()
    /**
     * The plate as it looked a moment ago (taken where it was matched, every frame the reference matched well), for
     * when it changes its look in a rep: a plate on a strap through its hole tips as it is lifted, a foot covers
     * part of it. Then it is followed from frame to frame on this, for at most [PlateTuning.CHAIN_FRAMES] frames,
     * until the reference matches again (back on the floor it looks as it did, and the height is exact again).
     */
    private var recent: FloatArray? = null
    private var chained = 0
    /** This frame was followed on the plate's recent look, not on the reference. */
    var onRecent = false
        private set

    /**
     * Normalised cross-correlation of [tpl] with the picture at shift ([dx], [dy]) from where the reference was taken
     * (the window must hold it); −2 where it does not fit.
     */
    private fun score(grey: Grey, tpl: FloatArray, memo: HashMap<Long, Double>, dx: Int, dy: Int): Double {
        val key = (dx.toLong() shl 32) or (dy.toLong() and 0xffffffffL)
        memo[key]?.let { return it }
        val s = if (!fits(grey, dx, dy)) -2.0 else {
            val c0 = (ox + dx - winX) / sx
            val r0 = oy + dy - winY
            if (c0 < 0 || c0 + cols > winCols || r0 < 0 || r0 + (rows - 1) * sy >= winRows) {
                -2.0
            } else {
                var sum = 0.0; var sum2 = 0.0; var dot = 0.0
                var i = 0
                for (r in 0 until rows) {
                    var o = (r0 + r * sy) * winCols + c0
                    for (c in 0 until cols) {
                        val v = win[o++].toDouble()
                        sum += v; sum2 += v * v; dot += tpl[i++] * v
                    }
                }
                val n = (rows * cols).toDouble()
                val varSum = sum2 - sum * sum / n
                // The patch has mean 0, so Σ patch × (v − mean v) = Σ patch × v.
                if (varSum <= 1e-9) 0.0 else dot / sqrt(varSum)
            }
        }
        memo[key] = s
        cost++
        return s
    }

    private fun parabola(a: Double, b: Double, c: Double): Double {
        val den = a - 2 * b + c
        return if (den >= 0) 0.0 else (0.5 * (a - c) / den).coerceIn(-0.5, 0.5)
    }

    private class Match(val q: Double, val dx: Double, val dy: Double)

    /** Where [tpl] matches best around ([cx0], [cy0]): coarse steps, a second look if that was at the edge, pixel steps, a parabola. */
    private fun search(grey: Grey, tpl: FloatArray, memo: HashMap<Long, Double>, cx0: Int, cy: Int, kx: Int, ky: Int): Match {
        var cy0 = cy
        var best = -3.0; var bx = cx0; var by = cy0
        for (attempt in 0 until 2) {
            for (j in -ky..ky) for (i in -kx..kx) {
                val x = cx0 + i * sx; val y = cy0 + j * sy
                val s = score(grey, tpl, memo, x, y)
                if (s > best) { best = s; bx = x; by = y }
            }
            if (abs(by - cy0) < ky * sy - sy / 2 || attempt == 1) break
            cy0 = by
        }
        for (y in by - sy + 1 until by + sy) {
            val s = score(grey, tpl, memo, bx, y)
            if (s > best) { best = s; by = y }
        }
        val fy = parabola(score(grey, tpl, memo, bx, by - 1), best, score(grey, tpl, memo, bx, by + 1))
        val fx = parabola(score(grey, tpl, memo, bx - sx, by), best, score(grey, tpl, memo, bx + sx, by)) * sx
        return Match(best, bx + fx, by + fy)
    }

    /** The plate's look now, at the pixel shift nearest to ([x], [y]), normalised like the reference. */
    private fun keep(grey: Grey, x: Double, y: Double) {
        val ix = x.roundToInt(); val iy = y.roundToInt()
        if (!fits(grey, ix, iy)) { recent = null; return }
        val a = recent ?: FloatArray(cols * rows).also { recent = it }
        sample(grey, ox + ix, oy + iy, a)
        var mean = 0.0
        for (v in a) mean += v
        mean /= a.size
        var norm = 0.0
        for (i in a.indices) { val d = a[i] - mean; a[i] = d.toFloat(); norm += d * d }
        norm = sqrt(norm)
        if (norm < PlateTuning.MIN_CONTRAST * sqrt(a.size.toDouble())) { recent = null; return }
        for (i in a.indices) a[i] = (a[i] / norm).toFloat()
    }

    /** Step 2 for one frame: where the plate is now. */
    fun follow(grey: Grey) {
        memo.clear(); recentMemo.clear(); cost = 0
        onRecent = false
        if (!alive) return
        val px = dx + vx; val py = dy + vy
        val reach = reachPx + 1.5 * abs(vy)
        val ky = ceil(reach / sy).toInt()
        val kx = 1 + ceil(abs(vx) / sx).toInt()
        val cx0 = px.roundToInt()
        val cy0 = py.roundToInt()
        // Read once: two coarse searches at most (the second around the first's edge), then pixel steps.
        read(grey, kx, cx0, cy0 - 2 * ky * sy - sy, cy0 + 2 * ky * sy + sy)
        var m = search(grey, patch, memo, cx0, cy0, kx, ky)
        val r = recent
        if (m.q >= PlateTuning.RECENT_Q) {
            chained = 0
            if (!anchor) keep(grey, m.dx, m.dy)
        } else if (r != null && chained < PlateTuning.CHAIN_FRAMES) {
            // The reference matches only so-so: the plate looks different now (tipped, partly covered). Its look of a
            // moment ago, if that matches clearly better, says where it is. (A tipped plate still matched its flat
            // reference at 0.6, 25 pixels off: so-so is not good enough when there is something better.)
            val c = search(grey, r, recentMemo, cx0, cy0, kx, ky)
            if (c.q >= PlateTuning.CHAIN_Q && c.q > m.q + PlateTuning.CHAIN_BETTER) {
                m = c
                chained++
                onRecent = true
                keep(grey, c.dx, c.dy)
            } else if (m.q >= PlateTuning.LOST_Q) {
                chained = 0
            }
        }
        q = m.q
        if (m.q >= PlateTuning.LOST_Q) {
            vx = 0.5 * vx + 0.5 * (m.dx - dx); vy = 0.5 * vy + 0.5 * (m.dy - dy)
            dx = m.dx; dy = m.dy
            bad = 0
        } else {
            bad++
            vx = 0.0; vy = 0.0
            if (bad >= PlateTuning.LOST_FRAMES) alive = false
        }
    }

    /** Close enough to [other] (where a lost plate was) in place and size to be the same plate found again. */
    fun near(other: PlateTrack): Boolean {
        val a = now(); val b = other.now()
        val ax = 0.5 * (a[0] + a[2]); val ay = 0.5 * (a[1] + a[3])
        val bx = 0.5 * (b[0] + b[2]); val by = 0.5 * (b[1] + b[3])
        return abs(ax - bx) < other.unit && abs(ay - by) < other.unit && unit / other.unit in 0.6..1.6
    }
}

/**
 * The camera's own shake, from a few still patches of the room with edges in them ("anchors"): the median of their
 * shifts. A phone standing on the floor wobbles a pixel or two when the person moves; the plates' rep is 10–20
 * pixels, so without this a wobble is a fifth of a rep, and a still plate seems to move. Anchors are taken where the
 * small picture has horizontal edges, nothing has changed lately (a running maximum of the change between frames,
 * decaying slowly) and away from the candidates and the space above them (the strap, the hand, the forearm). An
 * anchor that matches badly or keeps disagreeing with the others is dropped, and another is chosen.
 */
class Steady {
    private val anchors = ArrayList<PlateTrack>()
    private var motion: FloatArray? = null
    private var prev: FloatArray? = null
    /** The shake now (pixels, upright), from where the anchors were when the first ones were chosen. */
    var dx = 0.0
        private set
    var dy = 0.0
        private set
    /** At least two anchors agree this frame. */
    var valid = false
        private set
    val count: Int get() = anchors.size
    var lastCost = 0
        private set

    private var watched = 0
    /** The running maximum of each small-picture cell's change between frames (grey levels), once there are two frames. */
    val moved: FloatArray? get() = motion

    /** Every frame, the small picture: what has moved lately. */
    fun watch(small: FloatArray) {
        watched++
        val p = prev
        if (p != null && p.size == small.size) {
            val m = motion?.takeIf { it.size == small.size } ?: FloatArray(small.size).also { motion = it }
            for (i in small.indices) m[i] = max(m[i] * PlateTuning.MOTION_DECAY, abs(small[i] - p[i]))
        }
        prev = small.copyOf()
    }

    /** New anchors, while there are fewer than [PlateTuning.ANCHORS]. [keepOut]: boxes (upright pixels) to stay out of. */
    fun choose(grey: Grey, small: FloatArray, w: Int, h: Int, block: Double, keepOut: List<DoubleArray>) {
        val m = motion ?: return
        if (watched < PlateTuning.ANCHOR_WARM) return
        val g = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 0 until w) g[y * w + x] = abs(small[(y + 1) * w + x] - small[(y - 1) * w + x])
        val pw = PlateTuning.ANCHOR_W; val ph = PlateTuning.ANCHOR_H
        // "Still" next to the rest: when the whole phone shakes every edge changes, the person changes far more.
        val stillMax = max(PlateTuning.ANCHOR_STILL, PlateTuning.ANCHOR_BUSY * PlateFinder.percentile(m, 0.9))
        val found = ArrayList<Pair<Double, DoubleArray>>()
        var y = (PlateTuning.ANCHOR_FROM * h).toInt()
        while (y < h - ph) {
            var x = 0
            while (x < w - pw) {
                var calm = true; var e = 0.0
                for (yy in y until y + ph) for (xx in x until x + pw) {
                    if (m[yy * w + xx] > stillMax) calm = false
                    val v = g[yy * w + xx].toDouble(); e += v * v
                }
                val box = doubleArrayOf(x * block, y * block, (x + pw) * block, (y + ph) * block)
                if (calm && e >= PlateTuning.ANCHOR_EDGE * pw * ph &&
                    keepOut.none { overlap(box, it) > 0 || nested(box, it) } && anchors.none { overlap(box, it.now()) > 0 }
                ) found += e to box
                x += 2
            }
            y += 2
        }
        found.sortByDescending { it.first }
        for ((e, box) in found) {
            if (anchors.size >= PlateTuning.ANCHORS) break
            if (anchors.any { overlap(box, it.now()) > 0 }) continue
            val a = PlateTrack(grey, PlateCandidate(box[0], box[1], box[2], box[3], e, 0.0, 1.0), e, anchor = true)
            if (!a.alive) continue
            a.base = dy
            a.baseX = dx
            anchors += a
        }
    }

    /** Every frame: where the anchors are, and so the shake. */
    fun follow(grey: Grey) {
        lastCost = 0
        for (a in anchors) { a.follow(grey); lastCost += a.cost * a.samples }
        val good = anchors.filter { it.alive && it.q >= PlateTuning.ANCHOR_Q }
        valid = false
        if (good.size >= 2) {
            val ys = good.map { it.base + it.dy }.sorted()
            val xs = good.map { it.baseX + it.dx }.sorted()
            val my = median(ys); val mx = median(xs)
            var agree = 0
            for (a in good) {
                val far = abs(a.base + a.dy - my) > PlateTuning.ANCHOR_AGREE
                a.off = if (far) a.off + 1 else 0
                if (!far) agree++
            }
            // Believed only when most anchors (and at least two) say the same: an anchor on something that moves (the
            // person, still when it was chosen) must not move everything else. On a lab clip it did: a still box in
            // the corner seemed to lift with the person's every move.
            if (agree >= max(2, good.size / 2 + 1)) { dy = my; dx = mx; valid = true }
        }
        anchors.retainAll { it.alive && it.q >= PlateTuning.ANCHOR_Q && it.off < 10 }
    }

    private fun median(s: List<Double>): Double = if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
}

/** What the tracker says after a frame. */
class PlateView(
    /** The weight is followed and matched well right now. */
    val seen: Boolean,
    /** Its box now (upright pixels), when followed. */
    val box: DoubleArray?,
    /** Its height, 0 bottom … 1 top of the picture (its box's centre, the camera's shake taken out). */
    val height: Double?,
    /** How sure: the match of its patch (−1…1), 0 when nothing is followed. */
    val sure: Double,
    /** Reps counted in this frame, oldest first (more than one only when the weight was told apart late). */
    val reps: List<PlateRep>,
    /** The count since [PlateTracker.begin]. */
    val count: Int,
)

/** Steps 1–4 together. Feed it every frame; [begin] starts a set's count. Not thread-safe. */
class PlateTracker {
    private val tracks = ArrayList<PlateTrack>()
    /** The one taken for the weight. */
    var chosen: PlateTrack? = null
        private set
    private var lost: PlateTrack? = null
    private var frame = 0
    private var lastSearch = -1000
    /** Candidates that had their chance lately (box, when). */
    private val tried = ArrayList<Pair<DoubleArray, Double>>()
    val steady = Steady()
    var counting = false
        private set
    var count = 0
        private set
    /** The candidates of the last search, for the trace (what was found, where, how sure)… */
    var lastFound: List<PlateCandidate> = emptyList()
        private set
    /** …and whether that search was in the last frame. */
    var searched = false
        private set
    /** Work in the last frame: patch samples compared, over the candidates and the anchors. */
    var lastCost = 0L
        private set
    val following: Int get() = tracks.size

    fun begin() {
        counting = true
        count = 0
        for (tr in tracks) tr.counter = PlateCounter(tr.unit)
    }

    fun end() { counting = false }

    /** The followed height of [tr] in pixels, up = more, the camera's shake since it was found taken out. */
    private fun up(tr: PlateTrack): Double = -(tr.dy - (steady.dy - tr.base))

    /**
     * One frame: [grey], the upright picture; [small], the same as block means ([sw] × [sh] cells, row-major), each
     * cell [block] pixels.
     */
    fun push(t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): PlateView {
        frame++
        steady.watch(small)
        steady.follow(grey)
        var cost = steady.lastCost.toLong()
        for (tr in tracks) { tr.follow(grey); cost += tr.cost.toLong() * tr.samples }
        lastCost = cost
        tracks.removeAll { !it.alive }
        chosen?.let { if (it !in tracks) { lost = it; chosen = null } }
        val c = chosen
        val every = when {
            c == null -> PlateTuning.SEARCH_IDLE
            counting -> PlateTuning.SEARCH_COUNTING
            else -> PlateTuning.SEARCH_EVERY
        }
        // Once the weight has proven itself in the set, the others are no longer worth following or looking for.
        val settled = counting && c != null && c.counter.reps.size >= PlateTuning.PROVEN_REPS
        if (settled) tracks.retainAll { it === c }
        searched = false
        if (!settled && frame - lastSearch >= every) {
            lastSearch = frame
            searched = true
            lastFound = PlateFinder.find(small, sw, sh, block)
            // Which to follow first: what has moved lately goes ahead (choosing it still takes reps).
            val moved = steady.moved
            val order = if (moved == null) lastFound else lastFound.sortedByDescending { c ->
                var sum = 0.0; var n = 0
                for (y in c.cells[1]..c.cells[3]) for (x in c.cells[0]..c.cells[2]) { sum += moved[y * sw + x]; n++ }
                c.score * (1 + PlateTuning.MOVED_BOOST * min(1.0, sum / max(1, n) / PlateTuning.MOVED_GREY))
            }
            tried.removeAll { t - it.second >= PlateTuning.TRIED_SEC }
            var swapped = false
            for (cand in order) {
                val b = cand.box()
                if (tracks.any { overlap(b, it.now()) > 0.2 || nested(b, it.now()) }) continue
                if (tracks.size >= PlateTuning.KEEP) {
                    // Full: one candidate that has had its chance and not moved gives its place to the next one not
                    // tried lately, so a plate that looks less like one still gets followed.
                    if (swapped || tried.any { overlap(b, it.first) > 0.2 || nested(b, it.first) }) continue
                    val victim = tracks.filter { it !== chosen && it.practice.reps.isEmpty() && t - it.born >= PlateTuning.EXPLORE_SEC }
                        .minByOrNull { it.score } ?: break
                    tried += victim.box to t
                    tracks.remove(victim)
                    swapped = true
                }
                val tr = PlateTrack(grey, cand, cand.score)
                if (!tr.alive) continue
                tr.born = t
                tr.base = steady.dy
                tracks += tr
                val was = lost
                if (was != null && chosen == null && tr.near(was)) {
                    // The same plate found again: its count goes on, its rep starts afresh.
                    tr.counter = was.counter.also { it.rearm() }
                    tr.practice = was.practice.also { it.rearm() }
                    chosen = tr; lost = null
                }
            }
        }
        if ((steady.count < PlateTuning.ANCHORS && frame % PlateTuning.SEARCH_EVERY == 0) || steady.count == 0) {
            steady.choose(grey, small, sw, sh, block, tracks.map { keepOut(it, grey) })
        }
        var fresh: List<PlateRep> = emptyList()
        for (tr in tracks) {
            if (tr.q < PlateTuning.LOST_Q) continue
            val u = up(tr)
            tr.practice.push(t, u)
            if (counting) {
                val r = tr.counter.push(t, u)
                if (r != null && tr === chosen) fresh = fresh + r
            }
        }
        fresh = choose(fresh)
        count += fresh.size
        val now = chosen
        var height: Double? = null
        if (now != null && now.q >= PlateTuning.LOST_Q) {
            val b = now.now()
            val raw = 1.0 - (0.5 * (b[1] + b[3]) - (steady.dy - now.base)) / grey.height
            // Not smoothed: it is a fraction of a pixel steady already, and a 50 ms average lagged big lifts by 2 px.
            height = raw
        }
        val seen = now != null && now.q >= PlateTuning.SEEN_Q && (now.score >= PlateTuning.SEEN_SCORE || now.practice.reps.isNotEmpty())
        return PlateView(seen, now?.now(), height, now?.q ?: 0.0, fresh, count)
    }

    /** The candidate and the space above it (strap, hand, forearm) and beside it: no anchor there. */
    private fun keepOut(tr: PlateTrack, grey: Grey): DoubleArray {
        val b = tr.now(); val w = b[2] - b[0]; val h = b[3] - b[1]
        return doubleArrayOf(max(0.0, b[0] - 0.5 * w), max(0.0, b[1] - 3 * h - w), min(grey.width.toDouble(), b[2] + 0.5 * w), grey.height.toDouble())
    }

    /**
     * The one that moved like a weight, else the best-looking. In a set it changes only while that costs no counted
     * rep, and then the newly chosen one's reps are the count. Returns the reps that are new to the count.
     */
    private fun choose(fresh: List<PlateRep>): List<PlateRep> {
        if (tracks.isEmpty()) return fresh
        // Moving like a weight counts only for what also looks somewhat like plates (not a leg bobbing along).
        val best = tracks.maxWith(
            compareBy<PlateTrack>(
                { it.score >= PlateTuning.MOVE_SCORE && it.practice.reps.size >= PlateTuning.PROVEN_REPS },
                { if (it.score >= PlateTuning.MOVE_SCORE) it.counter.reps.size else 0 },
                { it.score },
            ),
        )
        val c = chosen
        if (c == null) {
            chosen = best
            val proven = best.score >= PlateTuning.MOVE_SCORE && best.counter.reps.size >= PlateTuning.PROVEN_REPS
            return if (counting && count == 0 && proven) best.counter.reps.toList() else fresh
        }
        if (best === c) return fresh
        var out = fresh
        if (best.score < PlateTuning.MOVE_SCORE) {
            // Not a candidate for taking over.
        } else if (counting) {
            if (c.counter.reps.isEmpty() && best.counter.reps.size >= PlateTuning.PROVEN_REPS) {
                chosen = best
                out = best.counter.reps.toList()
            }
        } else if (best.practice.reps.size >= PlateTuning.PROVEN_REPS && c.practice.reps.size < PlateTuning.PROVEN_REPS) {
            chosen = best
        } else if (c.practice.reps.size < PlateTuning.PROVEN_REPS && best.score > PlateTuning.BETTER * c.score) {
            chosen = best
        }
        return out
    }
}
