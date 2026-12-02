// SPDX-License-Identifier: MPL-2.0
// Grippy: the height of the weight itself, frame by frame, for the TV's graph. Pure maths, no Android.
// Not part of upstream.
//
// The weight counter (WeightCounter.kt) learns which tiles of the 64×48 picture move up and down together and
// sums them into one number: the weight, the strap, the hand and whatever of the forearm moves with them. That
// number is right for counting (only its rises and returns matter) but not for drawing the weight: it is the
// average of everything that moves, it has no place in the picture, and it drifts.
//
// How the weight is told apart from the hand and the arm. The weight HANGS: whatever else moves with it, it is
// the lowest part of the group of tiles that move together (gravity decides "lowest": the picture is turned
// upright first, see [Upright]). The forearm and the hand are above it, joined to it by the strap. So:
//  1. When the weight counter has found its movement, its tiles are sorted into rows across the upright
//     picture, from the bottom up. The weight is the lowest row that clearly belongs to the movement and the row
//     above it (two tile rows: 12 of the picture's 64 or 48 cells, about the size of a plate in the lab's clips).
//     That box is the only place looked at from then on; the hand's and the arm's tiles are left out.
//  2. Every frame the box moves with its own tiles' vertical movement (each tile weighed by how much of it lies in
//     the box and how much it belongs to the movement), so it rides along with the weight. Its centre is the
//     height that is sent (0 = the bottom edge of the picture, 1 = the top).
//  3. The counter only finds the movement after 3 alike reps, so the box is first found late: the last
//     [WeightHeightTuning.BACKFILL_SEC] of tile movement is kept and played through the box once, so the first
//     reps get their heights too ([found]).
// When it cannot be told apart: if everything that moves together spans no more than
// [WeightHeightTuning.FUSED_ROWS] tile rows (a short strap, or the weight right at the hand), the whole group is
// followed and [fused] says so: the graph is then the hand-and-weight together, which still goes up and down with
// the weight. When the counter loses the movement (the weight was put down, or something else moves) nothing is
// followed and nothing is sent until it finds the movement again.
//
// Measured on the lab's plateB clip against an independent truth (the dark plate's centroid at the video's full
// resolution): correlation 0.89, about 1.5 cells off after a straight-line fit, the reps' timing the same.
// `WeightHeightTests` checks the made-up sets and the lab clips.

package app.grippy.camera

import kotlin.math.max
import kotlin.math.min

/** The numbers behind [WeightHeight]. */
object WeightHeightTuning {
    /** A tile row belongs to the movement when its share is at least this of the strongest row's. */
    const val ROW_SHARE = 0.25
    /** …and a tile column of the weight's rows when at least this of the strongest column's. */
    const val COLUMN_SHARE = 0.4
    /** Tile rows that make the weight: the lowest one and the one above it. */
    const val WEIGHT_ROWS = 2
    /** A moving group this many tile rows tall or less: the weight cannot be told from the hand. */
    const val FUSED_ROWS = 2
    /** Tile movement kept for the heights before the movement was found. */
    const val BACKFILL_SEC = 15.0
}

/**
 * Which way is up in the camera buffer. [rotation]: clockwise degrees that turn the buffer upright (0, 90, 180 or
 * 270), the same meaning as CameraX's rotationDegrees, but from gravity (see [Upright.rotation]).
 */
class Upright(val rotation: Int) {
    /** The buffer's x axis is the upright picture's vertical. */
    val verticalIsX: Boolean get() = rotation % 180 != 0
    /** Along the buffer's vertical axis, larger coordinates are lower in the upright picture. */
    val downIsPlus: Boolean get() = rotation == 0 || rotation == 90

    /** Height (0 bottom … 1 top) of buffer coordinate [along] (cells along the vertical axis), of [size] cells. */
    fun height(along: Double, size: Int): Double = if (downIsPlus) 1.0 - along / size else along / size

    companion object {
        /**
         * The buffer's upright turn by gravity rather than by the screen: on a stand the screen may be locked in
         * portrait while the phone stands sideways. [cameraRotation]: CameraX's rotationDegrees for the screen's
         * rotation [displayDegrees]; gravity as the phone feels it (x across the screen, y along it). Lying flat
         * or with gravity unknown, the camera's own answer stands. The front camera's buffer turns the other way.
         */
        fun rotation(cameraRotation: Int, displayDegrees: Int, front: Boolean, gx: Float, gy: Float, gz: Float): Int {
            val ax = kotlin.math.abs(gx); val ay = kotlin.math.abs(gy); val az = kotlin.math.abs(gz)
            if (max(ax, ay) < 3f || az > 2f * max(ax, ay)) return norm(cameraRotation)
            // The screen rotation that would be upright: gravity (as measured, pointing up) along the device's +y
            // is the natural portrait; along +x the phone is turned a quarter anticlockwise (ROTATION_90).
            val gravityDegrees = if (ay >= ax) (if (gy >= 0) 0 else 180) else (if (gx >= 0) 90 else 270)
            return if (front) norm(cameraRotation - displayDegrees + gravityDegrees) else norm(cameraRotation + displayDegrees - gravityDegrees)
        }

        private fun norm(d: Int): Int = ((d % 360) + 360) % 360 / 90 * 90
    }
}

/** The weight's box in the buffer, cells: [along0, along1) along the vertical axis, [across0, across1) across it. */
class WeightBox(val along0: Double, val along1: Double, val across0: Double, val across1: Double) {
    val centre: Double get() = 0.5 * (along0 + along1)
}

/**
 * Follows the weight itself in the flow picture ([WeightTuning.FLOW_W]×[WeightTuning.FLOW_H] cells). Feed it every
 * frame's tile speeds ([FlowField]) with the counter's tile memberships and whether it is following the movement.
 * Not thread-safe.
 */
class WeightHeight(private val upright: Upright) {
    private val tilesAlong = if (upright.verticalIsX) WeightTuning.TILES_X else WeightTuning.TILES_Y
    private val tilesAcross = if (upright.verticalIsX) WeightTuning.TILES_Y else WeightTuning.TILES_X
    private val cellsAlong = if (upright.verticalIsX) WeightTuning.FLOW_W else WeightTuning.FLOW_H

    private val history = ArrayDeque<Pair<Double, DoubleArray>>()
    private var lastT: Double? = null
    /** Top edge (along the vertical axis) of the box, cells. */
    private var p = 0.0
    private var length = 0.0
    private var across0 = 0.0
    private var width = 0.0
    private var membership: DoubleArray? = null

    /** Whether the weight is being followed now. */
    var following = false
        private set
    /** The weight and the hand could not be told apart: the whole moving group is followed. */
    var fused = false
        private set

    val box: WeightBox? get() = if (following) WeightBox(p, p + length, across0, across0 + width) else null

    /** The height (0 bottom … 1 top of the picture) now, or null when not following. */
    val height: Double? get() = if (following) upright.height(p + 0.5 * length, cellsAlong) else null

    /**
     * One frame. [speeds]: [WeightTuning.TILES] vertical speeds (cells a second, along the buffer's +axis), null for
     * the first frame. [tiles]: the counter's membership per tile (0…1), null if none. [locked]: the counter follows
     * the movement. Returns the heights that became known: just this frame's, or, the moment the weight is found,
     * the back-filled ones before it too (time, height), oldest first.
     */
    fun push(t: Double, speeds: DoubleArray?, tiles: DoubleArray?, locked: Boolean): List<Pair<Double, Double>> {
        val dt = lastT?.let { max(t - it, 0.0) } ?: 0.0
        lastT = t
        if (speeds != null) {
            history.addLast(t to speeds)
            while (history.size > 2 && t - history.first().first > WeightHeightTuning.BACKFILL_SEC) history.removeFirst()
        }
        if (!locked || tiles == null) {
            if (following) { following = false; history.clear() }   // lost: what came before is not this weight's
            return emptyList()
        }
        if (!following) return found(tiles)
        membership = tiles
        if (speeds != null) move(speeds, dt)
        return listOf(t to height!!)
    }

    /** The counter has just found the movement: place the box, and play the kept movement through it. */
    private fun found(tiles: DoubleArray): List<Pair<Double, Double>> {
        if (!place(tiles)) return emptyList()
        membership = tiles
        following = true
        val end = p
        // Play the kept movement forward from the found place, then shift it all so it ends where the box is now.
        val track = ArrayList<Pair<Double, Double>>(history.size)
        var before: Double? = null
        for ((t, v) in history) {
            before?.let { move(v, t - it) }
            before = t
            track.add(t to p)
        }
        val shift = end - p
        p = end
        return track.map { (t, at) -> t to upright.height(at + shift + 0.5 * length, cellsAlong) }
    }

    /** Puts the box on the lowest part of the moving group. False when there is no group to speak of. */
    private fun place(tiles: DoubleArray): Boolean {
        val rows = DoubleArray(tilesAlong)
        for (k in tiles.indices) rows[along(k)] += tiles[k]
        val strongest = rows.maxOrNull() ?: return false
        if (strongest <= 0) return false
        // "Low" end: the largest along-coordinate when larger is lower, else the smallest.
        val member = (0 until tilesAlong).filter { rows[it] >= WeightHeightTuning.ROW_SHARE * strongest }
        val lowest = if (upright.downIsPlus) member.max() else member.min()
        val highest = if (upright.downIsPlus) member.min() else member.max()
        val span = kotlin.math.abs(lowest - highest) + 1
        fused = span <= WeightHeightTuning.FUSED_ROWS
        val take = if (fused) span else WeightHeightTuning.WEIGHT_ROWS
        val first = if (upright.downIsPlus) lowest - take + 1 else lowest
        val last = first + take - 1
        val columns = DoubleArray(tilesAcross)
        for (k in tiles.indices) if (along(k) in first..last) columns[across(k)] += tiles[k]
        val best = columns.maxOrNull() ?: return false
        if (best <= 0) return false
        val used = (0 until tilesAcross).filter { columns[it] >= WeightHeightTuning.COLUMN_SHARE * best }
        p = (first * WeightTuning.TILE_STEP).toDouble()
        length = ((last - first) * WeightTuning.TILE_STEP + WeightTuning.TILE).toDouble()
        across0 = (used.min() * WeightTuning.TILE_STEP).toDouble()
        width = ((used.max() - used.min()) * WeightTuning.TILE_STEP + WeightTuning.TILE).toDouble()
        return true
    }

    /** Moves the box with the tiles under it, each weighed by its overlap with the box and its membership. */
    private fun move(speeds: DoubleArray, dt: Double) {
        if (dt <= 0) return
        val m = membership ?: return
        var num = 0.0
        var den = 0.0
        for (k in speeds.indices) {
            val a0 = (along(k) * WeightTuning.TILE_STEP).toDouble()
            val overA = min(a0 + WeightTuning.TILE, p + length) - max(a0, p)
            if (overA <= 0) continue
            val b0 = (across(k) * WeightTuning.TILE_STEP).toDouble()
            val overB = min(b0 + WeightTuning.TILE, across0 + width) - max(b0, across0)
            if (overB <= 0) continue
            val w = overA * overB * m[k]
            num += w * speeds[k]
            den += w
        }
        if (den > 1e-9) p += num / den * dt
        p = p.coerceIn(-0.5 * length, cellsAlong - 0.5 * length)
    }

    /** Tile [k] (row-major over the buffer's tiles): its index along the vertical axis, and across it. */
    private fun along(k: Int): Int = if (upright.verticalIsX) k % WeightTuning.TILES_X else k / WeightTuning.TILES_X
    private fun across(k: Int): Int = if (upright.verticalIsX) k / WeightTuning.TILES_X else k % WeightTuning.TILES_X

    /** The box in buffer cells as (x0, y0, x1, y1), for drawing and framing. */
    fun bufferBox(): DoubleArray? {
        val b = box ?: return null
        return if (upright.verticalIsX) doubleArrayOf(b.along0, b.across0, b.along1, b.across1)
        else doubleArrayOf(b.across0, b.along0, b.across1, b.along1)
    }
}
