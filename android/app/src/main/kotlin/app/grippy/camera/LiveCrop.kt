// SPDX-License-Identifier: MPL-2.0
// Grippy: where the TV's zoomed picture is cut from the camera's view. Pure maths, no Android. Not part of upstream.
//
// While a set is counting, the TV shows a portrait (3:4) cut of the upright camera picture that holds only the hand
// and the weight: from just under the plates to just above the hand that holds the strap (the person asked for
// exactly that; in the first real session the cut ran from the plates up to the head). Before the set the TV shows
// the whole view, for aiming (TvStream). The box to frame ([frame]):
//  - the plates: their box, at the lowest it has been lately (they hang still between reps), with a little room under
//    and beside them;
//  - the hand: the highest part of the picture above the plates that moves WITH them ([HandReach]: brightness that
//    goes up and down in step with the plates' height, in a band above them). The strap between them barely changes
//    as it slides along itself; the hand at its top does. Steadied over a few seconds, so it does not pump with each
//    rep. Until it is known (before the first reps), the hand is taken to be [LiveCropTuning.REACH] plate widths
//    above the plates.
// The cut never jitters or hunts:
//  - it moves only when where it should be differs clearly from where it is ([LiveCropTuning.DEADBAND]), and then
//    glides there ([LiveCropTuning.GLIDE_SEC]);
//  - once the set is counting and the weight is followed, it settles for [LiveCropTuning.SETTLE_SEC] and then holds
//    still for the rest of the set, unless the box to frame no longer fits in it or has become much smaller (then
//    it glides, slower).
// Coordinates are fractions of the upright picture: u across (0 left … 1 right), v down (0 top … 1 bottom).

package app.grippy.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object LiveCropTuning {
    /** Room around the box to frame, as a share of its height, on each side. */
    const val MARGIN = 0.04
    /** The cut is never less than this share of the picture's height (no zooming into a blur). */
    const val MIN_HEIGHT = 0.3
    /** Width ÷ height of the cut, in picture pixels: portrait. */
    const val ASPECT = 0.75
    /** Changes smaller than this share of the cut's size are not followed. */
    const val DEADBAND = 0.08
    const val GLIDE_SEC = 1.2
    /** Counting with the weight followed: after this long, the cut holds still… */
    const val SETTLE_SEC = 2.5
    /** …until the box to frame sticks out of it by more than this share of the cut… */
    const val HELD_OUT = 0.04
    /** …or fills less than this share of its height; then it glides there, this slowly. */
    const val HELD_SMALL = 0.55
    const val HELD_GLIDE_SEC = 2.5
    /** Until the hand is found, it is taken to be this many plate widths above the plates' top (strap and hand). */
    const val REACH = 2.6
    /** Room above the hand, under the plates and beside them, in plate widths. */
    const val ABOVE_HAND = 0.25
    const val BELOW = 0.12
    const val BESIDE = 0.4
    /** The plates' lowest point and the hand's highest are taken over this long (seconds). */
    const val SPAN_SEC = 3.0
}

/** A cut of the upright picture, fractions: left, top, width, height. */
data class Cut(val u: Double, val v: Double, val w: Double, val h: Double) {
    val cu: Double get() = u + w / 2
    val cv: Double get() = v + h / 2
}

/**
 * [aspect]: the upright picture's width ÷ height (pixels). Call [update] every frame (or every picture) with what is
 * known; [cut] is where to cut now.
 */
class LiveCrop(val aspect: Double) {
    var cut: Cut = whole()
        private set
    private var lastT: Double? = null
    private var heldSince: Double? = null

    /** The whole picture, cut to 3:4 in the middle. */
    fun whole(): Cut = fit(0.5, 0.5, 1.0)

    /**
     * [group]: the box to frame, upright (u0, v0, u1, v1) (see [LiveCrop.group]), or null when nothing is followed.
     * [weight]: the weight's centre (u, v) if followed. [counting]: a set is counting.
     */
    fun update(t: Double, group: DoubleArray?, weight: DoubleArray?, counting: Boolean): Cut {
        val dt = lastT?.let { (t - it).coerceIn(0.0, 1.0) } ?: 0.0
        lastT = t
        val target = if (group == null) whole() else around(group)
        val held = counting && weight != null && group != null
        if (!held) heldSince = null else if (heldSince == null) heldSince = t
        val since = heldSince
        val glide: Double = if (since != null && t - since >= LiveCropTuning.SETTLE_SEC) {
            // Held: it moves only when what is to be framed no longer fits, or has become much smaller.
            val b = group!!
            val out = LiveCropTuning.HELD_OUT
            val fits = b[0] >= cut.u - out * cut.w && b[2] <= cut.u + cut.w + out * cut.w &&
                b[1] >= cut.v - out * cut.h && b[3] <= cut.v + cut.h + out * cut.h
            if (fits && target.h >= LiveCropTuning.HELD_SMALL * cut.h) { moving = false; return cut }
            LiveCropTuning.HELD_GLIDE_SEC
        } else LiveCropTuning.GLIDE_SEC
        val size = max(cut.h, target.h)
        val far = max(max(abs(target.cu - cut.cu) / cut.w, abs(target.cv - cut.cv) / cut.h), abs(target.h - cut.h) / size)
        if (far < LiveCropTuning.DEADBAND && !moving) return cut
        moving = far >= LiveCropTuning.DEADBAND * 0.25     // once gliding, glide all the way in
        val k = min(1.0, dt / glide)
        val h = cut.h + (target.h - cut.h) * k
        cut = fit(cut.cu + (target.cu - cut.cu) * k, cut.cv + (target.cv - cut.cv) * k, h)
        return cut
    }

    private var moving = false

    /** The 3:4 cut around a box: the box with a little room around it, at least [LiveCropTuning.MIN_HEIGHT]. */
    private fun around(b: DoubleArray): Cut {
        val m = LiveCropTuning.MARGIN * (b[3] - b[1])
        val u0 = b[0] - m / aspect; val u1 = b[2] + m / aspect
        val v0 = b[1] - m; val v1 = b[3] + m
        // Height in picture heights that holds both the width (in pixels: w × aspect ÷ ASPECT) and the height.
        val h = max(max(v1 - v0, (u1 - u0) * aspect / LiveCropTuning.ASPECT), LiveCropTuning.MIN_HEIGHT)
        return fit((u0 + u1) / 2, (v0 + v1) / 2, h)
    }

    /** A 3:4 cut of height [h0] centred on ([cu], [cv]), made to fit inside the picture. */
    private fun fit(cu: Double, cv: Double, h0: Double): Cut {
        // Width as a share of the picture's width: h × ASPECT ÷ aspect.
        var h = min(h0, 1.0)
        var w = h * LiveCropTuning.ASPECT / aspect
        if (w > 1.0) { w = 1.0; h = aspect / LiveCropTuning.ASPECT }
        val u = (cu - w / 2).coerceIn(0.0, 1.0 - w)
        val v = (cv - h / 2).coerceIn(0.0, 1.0 - h)
        return Cut(u, v, w, h)
    }

    companion object {
        /** Upright (u, v) → buffer (x, y), both fractions, for a buffer that [rotation] degrees clockwise makes upright. */
        fun toBuffer(rotation: Int, u: Double, v: Double): Pair<Double, Double> = when (rotation) {
            90 -> v to 1 - u
            180 -> 1 - u to 1 - v
            270 -> 1 - v to u
            else -> u to v
        }

        /** Buffer (x, y) → upright (u, v), fractions. */
        fun toUpright(rotation: Int, x: Double, y: Double): Pair<Double, Double> = when (rotation) {
            90 -> 1 - y to x
            180 -> 1 - x to 1 - y
            270 -> y to 1 - x
            else -> x to y
        }

        /** A box in the buffer's 64×48 cells → upright fractions (u0, v0, u1, v1). */
        private fun upright(b: DoubleArray, rotation: Int): DoubleArray {
            val a = toUpright(rotation, b[0] / WeightTuning.FLOW_W, b[1] / WeightTuning.FLOW_H)
            val c = toUpright(rotation, b[2] / WeightTuning.FLOW_W, b[3] / WeightTuning.FLOW_H)
            return doubleArrayOf(min(a.first, c.first), min(a.second, c.second), max(a.first, c.first), max(a.second, c.second))
        }

        /**
         * The upright box to frame: [frame], the hand and the weight as [RepSession.frameBox] made it (64×48 buffer
         * cells), when known; else the weight's box ([weightBox], the same cells) with the strap and the hand taken to
         * reach [LiveCropTuning.REACH] plate widths above it. Null when the weight is not followed.
         */
        fun group(frame: DoubleArray?, weightBox: DoubleArray?, rotation: Int): DoubleArray? {
            if (frame != null && frame.size == 4) return upright(frame, rotation)
            val b = upright(weightBox ?: return null, rotation)
            // Plate widths are in the picture's width; heights in its height: the same pixels, not the same share.
            val pixelsAcross = if (rotation % 180 == 0) WeightTuning.FLOW_W.toDouble() / WeightTuning.FLOW_H else WeightTuning.FLOW_H.toDouble() / WeightTuning.FLOW_W
            val pw = (b[2] - b[0]) * pixelsAcross
            return doubleArrayOf(
                max(0.0, b[0] - LiveCropTuning.BESIDE * (b[2] - b[0])),
                max(0.0, b[1] - (LiveCropTuning.REACH + LiveCropTuning.ABOVE_HAND) * pw),
                min(1.0, b[2] + LiveCropTuning.BESIDE * (b[2] - b[0])),
                min(1.0, b[3] + LiveCropTuning.BELOW * pw),
            )
        }
    }
}

/**
 * Where the hand holding the strap is: the highest part of a band above the plates whose brightness goes up and down
 * in step with the plates' height (a correlation over the last couple of seconds, cell by cell of the small picture).
 * The body behind does not move with the plates; the strap between hand and plates barely changes (it slides along
 * itself); the hand and the wrist do. Pure maths; feed it every frame the weight is followed.
 */
class HandReach {
    private var key: DoubleArray? = null
    private var x0 = 0; private var y0 = 0; private var bw = 0; private var bh = 0
    private var n = 0
    private var my = 0.0; private var myy = 0.0
    private var mx = DoubleArray(0); private var mxx = DoubleArray(0); private var mxy = DoubleArray(0)
    private val tops = ArrayDeque<Pair<Double, Double>>()

    /** Forget it all (another thing is followed, the camera moved). */
    fun reset() {
        key = null; n = 0; tops.clear()
    }

    /**
     * One frame: the small picture ([sw] × [sh] cells of [block] pixels, upright), the plates' box when they were
     * found ([found], upright pixels: the band is fixed to it) and now ([now]). Returns the hand's top (upright pixels,
     * the highest it reaches, steadied over [LiveCropTuning.SPAN_SEC]) once known, else null.
     */
    fun push(t: Double, small: FloatArray, sw: Int, sh: Int, block: Double, found: DoubleArray, now: DoubleArray): Double? {
        if (key?.contentEquals(found) != true) {
            reset()
            key = found.copyOf()
            val w = found[2] - found[0]
            x0 = max(0, ((found[0] - BESIDE * w) / block).toInt())
            val x1 = min(sw - 1, ((found[2] + BESIDE * w) / block).toInt())
            y0 = max(0, ((found[1] - REACH_MAX * w) / block).toInt())
            val y1 = min(sh - 1, (found[3] / block).toInt())
            bw = max(0, x1 - x0 + 1); bh = max(0, y1 - y0 + 1)
            mx = DoubleArray(bw * bh); mxx = DoubleArray(bw * bh); mxy = DoubleArray(bw * bh)
        }
        if (bw == 0 || bh == 0) return steadied(t)
        val y = 0.5 * (now[1] + now[3])
        val a = if (n == 0) 1.0 else max(ALPHA, 1.0 / (n + 1))
        n++
        my += a * (y - my); myy += a * (y * y - myy)
        for (r in 0 until bh) for (c in 0 until bw) {
            val i = r * bw + c
            val v = small[(y0 + r) * sw + x0 + c].toDouble()
            mx[i] += a * (v - mx[i]); mxx[i] += a * (v * v - mxx[i]); mxy[i] += a * (v * y - mxy[i])
        }
        val vary = myy - my * my
        val pw = found[2] - found[0]
        if (n >= MIN_FRAMES && vary >= (MIN_MOVE * pw) * (MIN_MOVE * pw)) {
            // The highest row with cells moving with the plates (two of them, in it and the row below).
            var top = -1
            var prevRow = 0
            for (r in bh - 1 downTo 0) {
                var moving = 0
                for (c in 0 until bw) {
                    val i = r * bw + c
                    val varx = mxx[i] - mx[i] * mx[i]
                    if (varx < MIN_GREY * MIN_GREY) continue
                    val cov = mxy[i] - mx[i] * my
                    if (abs(cov) / sqrt(varx * vary) >= MIN_R) moving++
                }
                if (moving + prevRow >= 2 && moving > 0) top = r
                prevRow = moving
            }
            if (top >= 0) tops.addLast(t to (y0 + top) * block)
        }
        return steadied(t)
    }

    private fun steadied(t: Double): Double? {
        while (tops.isNotEmpty() && t - tops.first().first > LiveCropTuning.SPAN_SEC) tops.removeFirst()
        if (tops.size < MIN_TOPS) return null
        val s = tops.map { it.second }.sorted()
        return s[s.size / 2]
    }

    companion object {
        /** The band: this many plate widths above the plates' top… */
        const val REACH_MAX = 4.5
        /** …and this many beside them. */
        const val BESIDE = 0.6
        /** Weight of each new frame in the running means (about 2 s at 30 frames a second). */
        const val ALPHA = 1.0 / 60
        /** Frames before anything is said. */
        const val MIN_FRAMES = 45
        /** The plates must move at least this much (standard deviation, plate widths)… */
        const val MIN_MOVE = 0.05
        /** …and a cell this much (grey levels)… */
        const val MIN_GREY = 4.0
        /** …in step with them at least this well (correlation, either sign). */
        const val MIN_R = 0.5
        /** Answers kept before one is given (steadied by their median). */
        const val MIN_TOPS = 15
    }
}
