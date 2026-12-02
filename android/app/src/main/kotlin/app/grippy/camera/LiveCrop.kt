// SPDX-License-Identifier: MPL-2.0
// Grippy: where the TV's zoomed picture is cut from the camera's view. Pure maths, no Android. Not part of upstream.
//
// The TV shows a portrait (3:4) cut of the upright camera picture that holds the forearm, the hand, the strap and
// the weight: the weight's box ([PlateTracker]) and the space above it where the strap goes up to the hand
// ([LiveCropTuning.REACH] plate widths), plus room around it and above it (the forearm reaches up from the hand).
// Until the weight is found, the whole picture. The cut never jitters or hunts:
//  - it moves only when where it should be differs clearly from where it is ([LiveCropTuning.DEADBAND]), and then
//    glides there ([LiveCropTuning.GLIDE_SEC]);
//  - once the set is counting and the weight is followed, it settles for [LiveCropTuning.SETTLE_SEC] and then
//    holds still for the rest of the set, unless the weight leaves its inner part (then it glides, slower).
// Coordinates are fractions of the upright picture: u across (0 left … 1 right), v down (0 top … 1 bottom).

package app.grippy.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object LiveCropTuning {
    /** Room around the moving group, as a share of its size on each side. */
    const val MARGIN = 0.35
    /** Extra room above it for the forearm, as a share of its height. */
    const val ABOVE = 0.45
    /** The cut is never less than this share of the picture's height (no zooming into a blur). */
    const val MIN_HEIGHT = 0.4
    /** Width ÷ height of the cut, in picture pixels: portrait. */
    const val ASPECT = 0.75
    /** Changes smaller than this share of the cut's size are not followed. */
    const val DEADBAND = 0.08
    const val GLIDE_SEC = 1.2
    /** Counting with the weight followed: after this long, the cut holds still. */
    const val SETTLE_SEC = 2.5
    /** Held still, the weight may wander this share of the cut from its middle before the cut follows. */
    const val INNER = 0.35
    const val HELD_GLIDE_SEC = 2.5
    /** The strap and the hand are taken to reach this many plate widths above the plates. */
    const val REACH = 1.5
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
     * [group]: the moving group (the weight counter's tiles, plus the weight) as an upright box (u0, v0, u1, v1), or
     * null when nothing is followed. [weight]: the weight's centre (u, v) if followed. [counting]: a set is counting.
     */
    fun update(t: Double, group: DoubleArray?, weight: DoubleArray?, counting: Boolean): Cut {
        val dt = lastT?.let { (t - it).coerceIn(0.0, 1.0) } ?: 0.0
        lastT = t
        val target = if (group == null) whole() else around(group)
        val held = counting && weight != null
        if (!held) heldSince = null else if (heldSince == null) heldSince = t
        val since = heldSince
        val glide: Double = if (since != null && t - since >= LiveCropTuning.SETTLE_SEC) {
            // Held: only the weight leaving the middle moves it.
            val w = weight!!
            val off = max(abs(w[0] - cut.cu) / cut.w, abs(w[1] - cut.cv) / cut.h)
            if (off <= LiveCropTuning.INNER) return cut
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

    /** The 3:4 cut around a box: the box with room around it and above it, at least [LiveCropTuning.MIN_HEIGHT]. */
    private fun around(b: DoubleArray): Cut {
        val bw = b[2] - b[0]
        val bh = b[3] - b[1]
        val u0 = b[0] - LiveCropTuning.MARGIN * bw
        val u1 = b[2] + LiveCropTuning.MARGIN * bw
        val v0 = b[1] - (LiveCropTuning.MARGIN + LiveCropTuning.ABOVE) * bh
        val v1 = b[3] + LiveCropTuning.MARGIN * bh
        // Height in picture heights that holds both the width (in pixels: w × aspect ÷ ASPECT) and the height.
        val h = max(max(v1 - v0, (u1 - u0) * aspect / LiveCropTuning.ASPECT), LiveCropTuning.MIN_HEIGHT)
        return fit((u0 + u1) / 2, (v0 + v1) / 2, h)
    }

    /** A 3:4 cut of height [h] centred on ([cu], [cv]), made to fit inside the picture. */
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

        /**
         * The upright box to frame: the weight's box ([weightBox], 64×48 buffer cells) and the space above it up to the
         * hand, or (from older counters) the tiles moving together (at least [share] of the most).
         */
        fun group(tiles: DoubleArray?, weightBox: DoubleArray?, rotation: Int, share: Double = 0.3): DoubleArray? {
            if (tiles == null) {
                val b = weightBox ?: return null
                val a = toUpright(rotation, b[0] / WeightTuning.FLOW_W, b[1] / WeightTuning.FLOW_H)
                val c = toUpright(rotation, b[2] / WeightTuning.FLOW_W, b[3] / WeightTuning.FLOW_H)
                val u0 = min(a.first, c.first); val u1 = max(a.first, c.first)
                val v0 = min(a.second, c.second); val v1 = max(a.second, c.second)
                // Plate widths are in the picture's width; heights in its height: the same pixels, not the same share.
                val pixelsAcross = if (rotation % 180 == 0) WeightTuning.FLOW_W.toDouble() / WeightTuning.FLOW_H else WeightTuning.FLOW_H.toDouble() / WeightTuning.FLOW_W
                val reach = LiveCropTuning.REACH * (u1 - u0) * pixelsAcross
                return doubleArrayOf(u0, max(0.0, v0 - reach), u1, v1)
            }
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -1.0; var y1 = -1.0
            for (k in tiles.indices) {
                if (tiles[k] < share) continue
                val c = k % WeightTuning.TILES_X; val r = k / WeightTuning.TILES_X
                x0 = min(x0, (c * WeightTuning.TILE_STEP).toDouble()); x1 = max(x1, (c * WeightTuning.TILE_STEP + WeightTuning.TILE).toDouble())
                y0 = min(y0, (r * WeightTuning.TILE_STEP).toDouble()); y1 = max(y1, (r * WeightTuning.TILE_STEP + WeightTuning.TILE).toDouble())
            }
            if (weightBox != null) {
                x0 = min(x0, weightBox[0]); y0 = min(y0, weightBox[1]); x1 = max(x1, weightBox[2]); y1 = max(y1, weightBox[3])
            }
            if (x1 < 0) return null
            val a = toUpright(rotation, x0 / WeightTuning.FLOW_W, y0 / WeightTuning.FLOW_H)
            val b = toUpright(rotation, x1 / WeightTuning.FLOW_W, y1 / WeightTuning.FLOW_H)
            return doubleArrayOf(min(a.first, b.first), min(a.second, b.second), max(a.first, b.first), max(a.second, b.second))
        }
    }
}
