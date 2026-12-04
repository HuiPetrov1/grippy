// SPDX-License-Identifier: MPL-2.0
// Grippy: attacks on the lock (review of the rebuilt lock, 4 Dec 2026). Each test is a made-up scene in the third
// session's room that fails when a defect of the lock is real; those that fail are marked @Ignore with the defect.
// The tests on the person's own stills need GRIPPY_LAB (see RealStills.kt) and do nothing without it.
// Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** The third session's room (as DayRoom in PlateThirdSessionTests), with a hand's strap coil and other dark things. */
private class LockRoom(val w: Int = 640, val h: Int = 480, val spare: Boolean = false, val strip: Double = 58.0) {
    class Pose(
        /** The plates: pixels up from the pad (null: not to be seen), how tipped (0…1), pixels to the right. */
        val up: Double? = 0.0, val tip: Double = 0.0, val across: Double = 0.0,
        /** The spare bundle nudged up by this many pixels. */
        val nudge: Double = 0.0,
        /** A black strap coil (in a hand, or lying on the plates): its box, drawn over everything. */
        val coil: DoubleArray? = null,
        /** Other dark things (the person's hair, phone, a hand with something black), boxes. */
        val junk: List<DoubleArray> = emptyList(),
        /** The strap, taut from the plates' top to the coil in the hand. */
        val strap: Boolean = false,
    )

    private val px = FloatArray(w * h)
    private var seed = 4122026L

    private fun grain(): Double {
        seed = seed * 6364136223846793005L + 1442695040888963407L
        return ((seed ushr 11) and 0xFFFFF).toDouble() / 0xFFFFF.toDouble() * 2 - 1
    }

    private fun cover(lo: Int, a: Double, b: Double): Double = (min(b, lo + 1.0) - max(a, lo.toDouble())).coerceIn(0.0, 1.0)

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double, v: Double) {
        for (y in max(0, y0.toInt())..min(h - 1, y1.toInt())) {
            val cy = cover(y, y0, y1)
            if (cy <= 0) continue
            for (x in max(0, x0.toInt())..min(w - 1, x1.toInt())) {
                val c = cover(x, x0, x1) * cy
                if (c > 0) { val i = y * w + x; px[i] = (px[i] * (1 - c) + v * c).toFloat() }
            }
        }
    }

    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double, v: Double) {
        for (y in max(0, (cy - ry).toInt() - 1)..min(h - 1, (cy + ry).toInt() + 1)) for (x in max(0, (cx - rx).toInt() - 1)..min(w - 1, (cx + rx).toInt() + 1)) {
            var inside = 0
            for (j in 0 until 4) for (i in 0 until 4) {
                val dx = (x + (i + 0.5) / 4 - cx) / rx; val dy = (y + (j + 0.5) / 4 - cy) / ry
                if (dx * dx + dy * dy <= 1) inside++
            }
            if (inside > 0) { val c = inside / 16.0; val k = y * w + x; px[k] = (px[k] * (1 - c) + v * c).toFloat() }
        }
    }

    val plateBox = doubleArrayOf(0.53 * w, 0.752 * h, 0.645 * w, 0.780 * h)
    val plateW: Double get() = plateBox[2] - plateBox[0]
    val bagBox = doubleArrayOf(0.0, 0.66 * h, 0.25 * w, 0.775 * h)
    val spareBox = doubleArrayOf(0.30 * w, 0.685 * h, 0.455 * w, 0.78 * h)

    fun plates(pose: Pose): DoubleArray? {
        val up = pose.up ?: return null
        val cx = 0.5 * (plateBox[0] + plateBox[2]) + pose.across
        val cy = 0.5 * (plateBox[1] + plateBox[3]) - up
        val rx = 0.5 * plateW * (1 - 0.42 * pose.tip); val ry = 0.5 * (plateBox[3] - plateBox[1]) * (1 + 2.0 * pose.tip)
        return doubleArrayOf(cx - rx, cy - ry, cx + rx, cy + ry)
    }

    fun frame(pose: Pose): ArrayGrey {
        for (y in 0 until h) {
            val v = when {
                y < 0.50 * h -> 118.0
                y < 0.68 * h -> 186.0
                y < 0.715 * h -> strip
                y < 0.93 * h -> 192.0
                else -> 120.0
            }
            for (x in 0 until w) px[y * w + x] = v.toFloat()
        }
        for (y in (0.18 * h).toInt() until (0.35 * h).toInt()) for (x in (0.49 * w).toInt() until (0.82 * w).toInt()) {
            px[y * w + x] = (165 + 35 * cos(x / 6.0) * cos(y / 8.0)).toFloat()
        }
        for (y in (0.80 * h).toInt() until (0.93 * h).toInt()) for (x in 0 until w) px[y * w + x] += (7 * cos(x / 9.0 + y / 4.0)).toFloat()
        rect(0.0, 0.08 * h, 0.27 * w, 0.40 * h, 150.0)
        rect(0.07 * w, 0.40 * h, 0.115 * w, 0.66 * h, 42.0)
        rect(bagBox[0], bagBox[1], bagBox[2], bagBox[3], 52.0)
        if (spare) rect(spareBox[0], spareBox[1] - pose.nudge, spareBox[2], spareBox[3] - pose.nudge, 50.0)
        ellipse(0.66 * w, 0.14 * h, 0.04 * w, 0.065 * h, 62.0)
        rect(0.55 * w, 0.20 * h, 0.74 * w, 0.46 * h, 96.0)
        rect(0.46 * w, 0.46 * h, 0.78 * w, 0.55 * h, 112.0)
        rect(0.455 * w, 0.55 * h, 0.515 * w, 0.76 * h, 112.0)
        rect(0.70 * w, 0.55 * h, 0.76 * w, 0.76 * h, 112.0)
        rect(0.445 * w, 0.76 * h, 0.52 * w, 0.79 * h, 150.0)
        rect(0.70 * w, 0.76 * h, 0.775 * w, 0.79 * h, 150.0)
        rect(0.50 * w, 0.775 * h, 0.78 * w, 0.80 * h, 236.0)
        rect(0.82 * w, 0.765 * h, 0.90 * w, 0.79 * h, 225.0)
        for (j in pose.junk) rect(j[0], j[1], j[2], j[3], 44.0)
        plates(pose)?.let { b -> ellipse(0.5 * (b[0] + b[2]), 0.5 * (b[1] + b[3]), 0.5 * (b[2] - b[0]), 0.5 * (b[3] - b[1]), 36.0) }
        pose.coil?.let { c -> rect(c[0], c[1], c[2], c[3], 38.0) }
        val pb = plates(pose); val cb = pose.coil
        if (pose.strap && pb != null && cb != null) { val x = 0.5 * (pb[0] + pb[2]); rect(x - 2.5, cb[3], x + 2.5, pb[1] + 2, 34.0) }
        val out = ByteArray(w * h)
        for (i in 0 until w * h) out[i] = (px[i] + 5 * grain()).coerceIn(0.0, 255.0).toInt().toByte()
        return ArrayGrey(w, h, out)
    }
}

private fun ease(t: Double, from: Double, to: Double): Double = when {
    t <= from -> 0.0
    t >= to -> 1.0
    else -> 0.5 - 0.5 * cos(PI * (t - from) / (to - from))
}

private fun reps(t: Double, n: Int, from: Double, every: Double, size: Double, up: Double = 0.3, down: Double = 0.3): Double {
    var y = 0.0
    for (k in 0 until n) {
        val s = t - (from + every * k)
        if (s < 0 || s >= up + down) continue
        y += if (s < up) size * (0.5 - 0.5 * cos(PI * s / up)) else size * (0.5 + 0.5 * cos(PI * (s - up) / down))
    }
    return y
}

class PlateLockAttackTests {
    private val block = 5

    private class Frame(val t: Double, val v: PlateView, val plates: DoubleArray?, val pose: LockRoom.Pose)
    private class Played(val counts: List<Double>, val frames: List<Frame>, val tracker: PlateTracker)

    private fun play(
        room: LockRoom, seconds: Double, begin: Double, pose: (Double) -> LockRoom.Pose,
        act: (Double, PlateTracker, ArrayGrey, FloatArray) -> Unit = { _, _, _, _ -> },
    ): Played {
        val tracker = PlateTracker()
        val counts = ArrayList<Double>()
        val frames = ArrayList<Frame>()
        var began = false
        for (i in 0 until (seconds * FPS).toInt()) {
            val t = i / FPS
            if (!began && t >= begin) { tracker.begin(); began = true }
            val p = pose(t)
            val g = room.frame(p)
            val small = smallOf(g, block)
            act(t, tracker, g, small)
            val v = tracker.push(t, g, small, g.width / block, g.height / block, block.toDouble())
            repeat(v.reps.size) { counts += t }
            frames += Frame(t, v, room.plates(p), p)
        }
        return Played(counts, frames, tracker)
    }

    private fun centre(b: DoubleArray) = doubleArrayOf(0.5 * (b[0] + b[2]), 0.5 * (b[1] + b[3]))

    private fun onPlates(view: PlateView, plates: DoubleArray?): Boolean {
        val b = view.box ?: return false
        plates ?: return false
        val c = centre(b); val p = centre(plates)
        val reach = 0.6 * max(plates[2] - plates[0], b[2] - b[0])
        return abs(c[0] - p[0]) <= reach && abs(c[1] - p[1]) <= reach
    }

    private fun on(view: PlateView, box: DoubleArray?): Boolean {
        val b = view.box ?: return false
        box ?: return false
        val c = centre(b)
        return c[0] in box[0] - 6..box[2] + 6 && c[1] in box[1] - 6..box[3] + 6
    }

    private fun pin(t: Double, tracker: PlateTracker, g: ArrayGrey, small: FloatArray, at: DoubleArray) =
        tracker.pin(t, at[0], at[1], g, small, g.width / block, g.height / block, block.toDouble())

    private fun describe(r: Played, from: Double, to: Double, every: Int = 15): String =
        r.frames.filter { it.t in from..to }.filterIndexed { i, _ -> i % every == 0 }.joinToString("; ") { f ->
            "%.1f %s%s %s".format(f.t, if (f.v.seen) "seen" else "-", if (f.v.missing) " missing" else "",
                f.v.box?.let { "(%.0f,%.0f)".format(0.5 * (it[0] + it[2]), 0.5 * (it[1] + it[3])) } ?: "none")
        }

    /** How far the plates hang above the pad once picked up (pixels). */
    private val hung = 70.0

    // ---- 1. Locked while the weight hangs ----

    @Test
    fun lockedWhileHangingTheWeightIsFoundAgainOnThePad() {
        // The person picks the plates up, sees the dot on them hanging and presses "Lock target" (or taps them). Six
        // lifts, then the plates are put back on the pad and lie there in plain view.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        var pinned = false
        val r = play(room, 17.0, begin = 2.0, pose = { t ->
            val hang = hung * (ease(t, 3.0, 3.8) - ease(t, 10.0, 10.8))
            LockRoom.Pose(hang + reps(t, 6, 5.0, 0.7, size), 0.35 * (ease(t, 3.0, 3.8) - ease(t, 10.0, 10.8)))
        }) { t, tracker, g, small ->
            if (t >= 4.5 && !pinned) {
                val p = room.plates(LockRoom.Pose(hung, 0.35))!!
                assertTrue(pin(t, tracker, g, small, centre(p))); pinned = true
            }
        }
        assertEquals("reps counted at ${r.counts}", 6, r.counts.size)
        val lying = r.frames.filter { it.t in 12.0..17.0 }
        assertTrue(
            "lying on the pad the plates are marked: ${describe(r, 10.0, 17.0)}",
            lying.count { it.v.seen && onPlates(it.v, it.plates) } >= 0.9 * lying.size,
        )
    }

    // ---- 2. Unlocking a wrong lock ----

    @Test
    fun unlockingAWrongLockDoesNotMakeItsNudgesReps() {
        // The person taps the spare bundle by mistake, sees it and takes the lock off. The plates never move; a foot
        // nudges the spare bundle once (12 % of its width, as the knee's shifts of the second session). Nothing was
        // lifted: nothing may be counted. Without the tap and the unlock the same nudge counts nothing.
        val room = LockRoom(spare = true)
        val nudge = 0.12 * (room.spareBox[2] - room.spareBox[0])
        fun run(tapAndUnlock: Boolean) = play(room, 12.0, begin = 0.5, pose = { t -> LockRoom.Pose(nudge = reps(t, 1, 7.0, 1.0, nudge)) }) { t, tracker, g, small ->
            if (tapAndUnlock && t >= 1.0 && t < 1.04) assertTrue(pin(t, tracker, g, small, centre(room.spareBox)))
            if (tapAndUnlock && t >= 2.0 && t < 2.04) tracker.unlock()
        }
        val plain = run(false)
        assertEquals("without the lock: ${plain.counts}", 0, plain.counts.size)
        val r = run(true)
        println("unlock test: chosen at end ${r.tracker.chosen?.box?.toList()} spare ${room.spareBox.toList()}; ${describe(r, 0.5, 12.0, 30)}")
        assertEquals("after the wrong lock was taken off: ${r.counts}", 0, r.counts.size)
    }

    // ---- 3. Junk in the column takes the places ----

    @Test
    fun darkThingsOnThePersonInTheColumnDoNotKeepTheWeightFromBeingFoundAgain() {
        // Locked on the pad. Picked up at 4 s; once it hangs, four dark things on the person (hair, a phone in the
        // hoodie pocket, a black watch, the strap's loose end) are in the column above home, all moved since the
        // weight lay there. The plates swing out of view for a moment at 8 s (behind a leg) and come back, and twelve
        // lifts follow. They are the weight again by their lifting.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val junk = listOf(
            doubleArrayOf(268.0, 228.0, 308.0, 243.0), doubleArrayOf(432.0, 232.0, 472.0, 247.0),
            doubleArrayOf(268.0, 178.0, 308.0, 193.0), doubleArrayOf(432.0, 172.0, 472.0, 187.0),
        )
        fun run(junk: List<DoubleArray>) = play(room, 22.0, begin = 3.0, pose = { t ->
            val up = if (t in 8.0..8.6) null else hung * ease(t, 4.0, 4.8) + reps(t, 12, 10.0, 0.7, size)
            LockRoom.Pose(up, 0.35 * ease(t, 4.0, 4.8), junk = if (t >= 5.0) junk else emptyList())
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        val r = run(junk)
        assertTrue("never on the junk", r.frames.none { f -> f.v.seen && junk.any { on(f.v, it) } })
        assertTrue("reps counted at ${r.counts}: ${describe(r, 8.0, 22.0)}", r.counts.size >= 10)
    }

    @Test
    fun darkThingsThatMovedOnceDoNotKeepTheWeightFromBeingFoundAgain() {
        // As above, but the person leans forward and back once at 7 s (everything on them goes down 8 px and back):
        // each of the four dark things has made one "rise". The plates swing out of view at 8 s and come back.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val junk = listOf(
            doubleArrayOf(268.0, 228.0, 308.0, 243.0), doubleArrayOf(432.0, 232.0, 472.0, 247.0),
            doubleArrayOf(268.0, 178.0, 308.0, 193.0), doubleArrayOf(432.0, 172.0, 472.0, 187.0),
        )
        val r = play(room, 22.0, begin = 3.0, pose = { t ->
            val up = if (t in 8.0..8.6) null else hung * ease(t, 4.0, 4.8) + reps(t, 12, 10.0, 0.7, size)
            val lean = reps(t, 1, 7.0, 1.0, 8.0, 0.4, 0.4)
            LockRoom.Pose(up, 0.35 * ease(t, 4.0, 4.8), junk = if (t >= 5.0) junk.map { doubleArrayOf(it[0], it[1] - lean, it[2], it[3] - lean) } else emptyList())
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("junk-moved-once test: ${r.counts}; following ${r.tracker.following}; ${describe(r, 6.0, 22.0, 15)}")
        assertTrue("never on the junk", r.frames.none { f -> f.v.seen && f.pose.junk.any { on(f.v, it) } })
        assertTrue("reps counted at ${r.counts}", r.counts.size >= 10)
    }

    @Test
    fun putDownBesideHomeThePlatesAreMarkedAndTheHandIsNot() {
        // The hand's coil has been followed for the set (the plates could not be told apart in front of the body), and
        // the plates are put down on the pad 5 cm to the right of where they lay at the lock; the hand rests the coil
        // on the thigh.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val heldCoil = doubleArrayOf(350.0, 250.0, 392.0, 270.0)
        val r = play(room, 20.0, begin = 3.0, pose = { t ->
            val lift = reps(t, 8, 6.0, 0.7, size)
            val up = if (t in 4.6..12.9) null else hung * (ease(t, 4.0, 4.8) - ease(t, 12.0, 12.8))
            LockRoom.Pose(up, 0.35 * (ease(t, 4.0, 4.8) - ease(t, 12.0, 12.8)), across = if (t > 12.0) 50.0 else 0.0,
                coil = doubleArrayOf(heldCoil[0], heldCoil[1] - lift, heldCoil[2], heldCoil[3] - lift))
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("beside-home test: ${r.counts}; ${describe(r, 10.0, 20.0, 15)}")
        val after = r.frames.filter { it.t in 15.0..20.0 }
        assertTrue("the coil is not marked after the plates are down", after.none { f -> f.v.seen && on(f.v, f.pose.coil) && !onPlates(f.v, f.plates) })
        assertTrue("lying in plain view 5 cm beside home they are marked: ${describe(r, 12.0, 20.0, 30)}", after.count { it.v.seen && onPlates(it.v, it.plates) } >= 0.9 * after.size)
    }

    // ---- 4. What else the finder saw at the lock blinds the column ----

    @Test
    fun whatWasBesideTheWeightAtTheLockDoesNotHideItLaterWhereItHangs() {
        // At the lock the person holds the strap's coil at knee height, right above the plates (as at 80 s of the
        // failed set). Then the hand lets go of the coil and the plates are picked up and hang just there; they swing
        // out of view for a moment at 8 s and come back; twelve lifts.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val hangAt = room.plates(LockRoom.Pose(hung, 0.35))!!
        // As big as the finder's blob at the lap at 80 s of the failed set (320 x 136 of 1280 x 960).
        val coil = doubleArrayOf(centre(hangAt)[0] - 80, centre(hangAt)[1] - 40, centre(hangAt)[0] + 80, centre(hangAt)[1] + 28)
        val r = play(room, 22.0, begin = 3.0, pose = { t ->
            val up = if (t in 8.0..8.6) null else hung * ease(t, 4.0, 4.8) + reps(t, 12, 10.0, 0.7, size)
            LockRoom.Pose(up, 0.35 * ease(t, 4.0, 4.8), coil = if (t < 3.5) coil else null)
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("others test: ${r.counts}; ${describe(r, 1.5, 12.0, 6)}")
        assertTrue("reps counted at ${r.counts}: ${describe(r, 8.0, 22.0)}", r.counts.size >= 10)
    }

    // ---- 5. The coil lying on the plates at the lock; the hand that keeps the strap ----

    @Test
    fun aCoilLyingOnThePlatesAtTheLockDoesNotKeepThemFromBeingHomeLater() {
        // As at 56 s of the failed set: the strap lies coiled on the plates' left end when the person taps them. The
        // hand takes the coil up (3 s) and holds it at knee height; the plates are picked up (6 s) and hang under it,
        // and coil and plates go up and down together for eight lifts. For half a second the plates are not to be seen
        // (a leg in front, as at 70.6 s). They are put back on the pad (14 s); the hand keeps the coil on the thigh.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val p0 = room.plateBox
        val lyingCoil = doubleArrayOf(p0[0] - 6, p0[1] - 4, p0[0] + 0.4 * room.plateW, p0[3] + 10)
        val heldCoil = doubleArrayOf(350.0, 250.0, 392.0, 270.0)
        val r = play(room, 21.0, begin = 2.5, pose = { t ->
            val hang = hung * (ease(t, 6.0, 6.8) - ease(t, 14.0, 14.8))
            val lift = reps(t, 8, 8.0, 0.7, size)
            val k = ease(t, 3.0, 3.6)
            val coil = DoubleArray(4) { lyingCoil[it] + k * (heldCoil[it] - lyingCoil[it]) }
            val coilNow = if (t < 6.0 || t > 14.8) coil else doubleArrayOf(coil[0], coil[1] - lift, coil[2], coil[3] - lift)
            LockRoom.Pose(if (t in 10.0..10.5) null else hang + lift, 0.35 * (ease(t, 6.0, 6.8) - ease(t, 14.0, 14.8)), coil = coilNow)
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("coil-on-plates test: ${r.counts}; ${describe(r, 1.5, 21.0, 9)}")
        val back = r.frames.filter { it.t in 16.5..21.0 }
        assertTrue(
            "back on the pad the plates are marked: ${describe(r, 13.0, 21.0)}",
            back.count { it.v.seen && onPlates(it.v, it.plates) } >= 0.9 * back.size,
        )
        assertTrue("the coil is never marked: ${describe(r, 2.0, 21.0)}", r.frames.none { f -> f.t > 3.6 && f.v.seen && on(f.v, f.pose.coil) && !onPlates(f.v, f.plates) })
    }

    @Test
    fun afterTheCoilKeptTheDotAShiftOnThePadIsNoRep() {
        // The scene above; the plates lie on the pad from 14.8 s and are shifted there at 19.5 s (a rise of 0.14 of
        // their width, as at 62.2 s of the failed set). Eight lifts were made; the shift is none.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val p0 = room.plateBox
        val lyingCoil = doubleArrayOf(p0[0] - 6, p0[1] - 4, p0[0] + 0.4 * room.plateW, p0[3] + 10)
        val heldCoil = doubleArrayOf(350.0, 250.0, 392.0, 270.0)
        val r = play(room, 23.0, begin = 2.5, pose = { t ->
            val hang = hung * (ease(t, 6.0, 6.8) - ease(t, 14.0, 14.8))
            val lift = reps(t, 8, 8.0, 0.7, size)
            val k = ease(t, 3.0, 3.6)
            val coil = DoubleArray(4) { lyingCoil[it] + k * (heldCoil[it] - lyingCoil[it]) }
            val coilNow = if (t < 6.0 || t > 14.8) coil else doubleArrayOf(coil[0], coil[1] - lift, coil[2], coil[3] - lift)
            val shift = reps(t, 1, 19.5, 1.0, 0.14 * room.plateW, 0.4, 0.4)
            LockRoom.Pose(if (t in 10.0..10.5) null else hang + lift + shift, 0.35 * (ease(t, 6.0, 6.8) - ease(t, 14.0, 14.8)), coil = coilNow)
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("coil + shift test: ${r.counts}")
        assertTrue("nothing counted for the shift on the pad: ${r.counts}", r.counts.none { it > 19.0 })
    }

    @Test
    fun theHandsCoilLiftingWithThePlatesIsNotTakenForThem() {
        // Locked on the pad with nothing on the plates. The hand holds the coil above them; picked up at 4 s, the plates
        // hang under the coil and both go up and down together. The plates are out of view for half a second at 8 s.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val heldCoil = doubleArrayOf(350.0, 250.0, 392.0, 270.0)
        val r = play(room, 17.0, begin = 3.0, pose = { t ->
            val lift = reps(t, 10, 9.0, 0.7, size)
            val up = if (t in 8.0..8.5) null else hung * ease(t, 4.0, 4.8) + lift
            LockRoom.Pose(up, 0.35 * ease(t, 4.0, 4.8), coil = doubleArrayOf(heldCoil[0], heldCoil[1] - lift, heldCoil[2], heldCoil[3] - lift))
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        assertTrue("the coil is never marked: ${describe(r, 8.0, 17.0)}", r.frames.none { f -> f.v.seen && on(f.v, f.pose.coil) && !onPlates(f.v, f.plates) })
        assertTrue("reps counted at ${r.counts}", r.counts.size >= 9)
    }

    @Test
    fun aPhoneBobbingInTheColumnWhileThePlatesAreHeldStillDoesNotTakeTheLock() {
        // Locked on the pad, picked up at 4 s and held still, hanging, until 14 s (a pause in the set), then five lifts.
        // From 7 s the person holds their black phone on the lap above the plates and taps it three times (9 s): it
        // bobs 6 px each time. Nothing was lifted before 14 s.
        val room = LockRoom()
        val size = 0.28 * room.plateW
        val phone = doubleArrayOf(296.0, 218.0, 334.0, 240.0)
        val r = play(room, 18.0, begin = 3.0, pose = { t ->
            val bob = reps(t, 3, 9.0, 0.6, 6.0, 0.25, 0.25)
            LockRoom.Pose(hung * ease(t, 4.0, 4.8) + reps(t, 5, 14.0, 0.7, size), 0.35 * ease(t, 4.0, 4.8),
                junk = if (t >= 7.0) listOf(doubleArrayOf(phone[0], phone[1] - bob, phone[2], phone[3] - bob)) else emptyList())
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("phone test: ${r.counts}; ${describe(r, 8.5, 18.0, 9)}")
        assertTrue("never on the phone", r.frames.none { f -> f.v.seen && f.pose.junk.any { on(f.v, it) } })
        assertEquals("reps counted at ${r.counts}", 5, r.counts.size)
    }

    // ---- 7. The stayed-behind check and the strap ----

    @Test
    fun liftedPastTheBlackStripTheDotDoesNotStayOnIt() {
        // The 65 s of the failed set: the plates lie on the pad, the strap taut from them up to the coil in the hand on
        // the thigh, across the strip of the bed's frame (as black as the plates). Locked. At 4 s the hand lifts them
        // past the strip to hang 70 px up; eight lifts from 7 s.
        val room = LockRoom(strip = 40.0)
        val size = 0.28 * room.plateW
        val heldCoil = doubleArrayOf(354.0, 250.0, 398.0, 270.0)
        val strip = doubleArrayOf(0.0, 0.68 * room.h, room.w.toDouble(), 0.715 * room.h)
        val r = play(room, 13.0, begin = 3.0, pose = { t ->
            val up = hung * ease(t, 4.0, 4.6) + reps(t, 8, 7.0, 0.7, size)
            LockRoom.Pose(up, 0.35 * ease(t, 4.0, 4.6), coil = doubleArrayOf(heldCoil[0], heldCoil[1] - up, heldCoil[2], heldCoil[3] - up), strap = true)
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(pin(t, tracker, g, small, centre(room.plateBox)))
        }
        println("strip+strap test: ${r.counts}; ${describe(r, 3.8, 13.0, 6)}")
        val wrong = r.frames.filter { f -> f.t > 4.0 && f.v.seen && !onPlates(f.v, f.plates) }
        assertTrue("marked off the plates at ${wrong.map { "%.2f".format(it.t) }.take(12)} (${wrong.size} frames)", wrong.isEmpty())
        assertEquals("reps counted at ${r.counts}", 8, r.counts.size)
    }

    // ---- 8. The person's own stills (GRIPPY_LAB) ----

    private fun nearest(found: List<PlateCandidate>, x: Double, y: Double) =
        found.minBy { abs(0.5 * (it.x0 + it.x1) - x) + abs(0.5 * (it.y0 + it.y1) - y) }

    private fun still(n: String) = RealStill.of("20261203-162039").first { it.name.contains("still-$n-") }

    /** The cells of the small picture a box lies in, and whether the small picture there looks as it did (copies of PlateTracker's). */
    private fun cells(b: DoubleArray, sw: Int, sh: Int, block: Double) = intArrayOf(
        (b[0] / block).toInt().coerceIn(0, sw - 1), (b[1] / block).toInt().coerceIn(0, sh - 1),
        ((b[2] - 1e-6) / block).toInt().coerceIn(0, sw - 1), ((b[3] - 1e-6) / block).toInt().coerceIn(0, sh - 1),
    )

    private fun alikeness(small: FloatArray, then: FloatArray, c: IntArray, sw: Int, sh: Int): Double {
        val x0 = max(0, c[0] - 1); val y0 = max(0, c[1] - 1); val x1 = min(sw - 1, c[2] + 1); val y1 = min(sh - 1, c[3] + 1)
        val n = (x1 - x0 + 1) * (y1 - y0 + 1)
        var shift = 0.0
        for (y in y0..y1) for (x in x0..x1) shift += small[y * sw + x] - then[y * sw + x]
        shift /= n
        var off = 0.0
        for (y in y0..y1) for (x in x0..x1) off += abs(small[y * sw + x] - then[y * sw + x] - shift)
        return off / n
    }

    @Test
    fun realStillsWhatTheLockWouldSee() {
        RealStill.lab() ?: return
        val g = HashMap<String, ArrayGrey>()
        for (n in listOf("05", "06", "07", "08", "09", "10", "11", "12")) g[n] = still(n).grey(true)
        fun found(n: String): List<PlateCandidate> { val (s, b) = searchPicture(g[n]!!); return PlateFinder.find(s, g[n]!!.width / b, g[n]!!.height / b, b.toDouble()) }
        // The lock of the failed set (55.98 s): the box on the plates with the coil lying on them, as at 40-43 s.
        val withCoil = nearest(found("06"), 752.0, 716.0)
        val plates60 = nearest(found("08"), 768.0, 708.0)
        val plates50 = nearest(found("07"), 768.0, 708.0)
        println("lock box with coil (06): ${withCoil.x0},${withCoil.y0},${withCoil.x1},${withCoil.y1}; plates 60 s: ${plates60.x0},${plates60.y0},${plates60.x1},${plates60.y1}; 50 s: ${plates50.x0},${plates50.y0},${plates50.x1},${plates50.y1}")
        for ((name, c, from) in listOf(Triple("coil@43s", withCoil, "06"), Triple("plates@60s", plates60, "08"), Triple("plates@50s", plates50, "07"))) {
            val home = PlateTrack(g[from]!!, PlateCandidate(c.x0, c.y0, c.x1, c.y1, c.score, 0.0, 0.0), c.score)
            val qs = listOf("05", "06", "07", "08", "09", "10", "11", "12").joinToString(" ") { n ->
                val q = home.peek(g[n]!!, PlateTuning.HOME_X, PlateTuning.HOME_Y)
                "$n:%.2f(%+.0f,%+.0f)".format(q, home.peekDx, home.peekDy)
            }
            println("home patch $name peeked: $qs")
        }
        // The black strip between the shins as "home" when the finder looks there (lock unit 184 or 144).
        for (n in listOf("09", "10")) {
            val gg = g[n]!!
            val (s, b) = searchPicture(gg)
            val why = ArrayList<PlateReject>()
            val f = PlateFinder.find(s, gg.width / b, gg.height / b, b.toDouble(), why)
            val all = f.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.score) } + why.filter { it.why in listOf("hollow", "high", "tall") }.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, -1.0) }
            for (bx in all) {
                val cx = 0.5 * (bx[0] + bx[2]); val cy = 0.5 * (bx[1] + bx[3])
                if (abs(cx - 768) < 300 && cy < 780) println("still $n black: (%.0f,%.0f) %.0fx%.0f score %.2f  dy from home %.0f".format(cx, cy, bx[2] - bx[0], bx[3] - bx[1], bx[4], 708.5 - cy))
            }
        }
        // The stayed-behind check on the real stills: the scene at 60 s (weight at home) against 70 s and 72 s.
        val (s60, bl) = searchPicture(g["08"]!!)
        val sw = g["08"]!!.width / bl; val sh = g["08"]!!.height / bl
        for (n in listOf("09", "10", "11", "12")) {
            val (sn, _) = searchPicture(g[n]!!)
            val strip = alikeness(sn, s60, cells(doubleArrayOf(709.0, 645.0, 853.0, 669.0), sw, sh, bl.toDouble()), sw, sh)
            val plates = alikeness(sn, s60, cells(doubleArrayOf(752.0, 472.0, 878.0, 544.0), sw, sh, bl.toDouble()), sw, sh)
            val lap = alikeness(sn, s60, cells(doubleArrayOf(690.0, 365.0, 800.0, 465.0), sw, sh, bl.toDouble()), sw, sh)
            val base = listOf(doubleArrayOf(1000.0, 622.0, 1180.0, 650.0), doubleArrayOf(32.0, 380.0, 84.0, 560.0), doubleArrayOf(20.0, 620.0, 260.0, 720.0), doubleArrayOf(600.0, 770.0, 920.0, 860.0), doubleArrayOf(305.0, 640.0, 375.0, 658.0), doubleArrayOf(412.0, 648.0, 520.0, 688.0))
                .joinToString(" ") { "%.1f".format(alikeness(sn, s60, cells(it, sw, sh, bl.toDouble()), sw, sh)) }
            println("  still $n static places (bed base, table leg, bag, rug, strip left, second plates): $base")
            println("alike vs 60 s, still $n: strip box %.1f, hanging-plates box %.1f, hand/lap box %.1f (alike under %.1f)".format(strip, plates, lap, 5.0))
        }
        // What the finder sees at 80 s (a moment to lock: plates on the pad, the hand holding the strap on the thigh).
        for (c in found("11")) println("still 11 black (others at a lock then): (%.0f,%.0f) %.0fx%.0f".format(0.5 * (c.x0 + c.x1), 0.5 * (c.y0 + c.y1), c.w, c.h))
    }

    @org.junit.Ignore("Kept as a record, not a defect any more: the failed set's lock patch (plates with the strap coil on them) matches the plates alone on the pad only 0.45-0.52, under HOME_Q; home is then found by the finder's look at that place and gets a new patch (aCoilLyingOnThePlatesAtTheLockDoesNotKeepThemFromBeingHomeLater)")
    @Test
    fun realStillsTheHomeOfTheFailedLockRecognisesThePlatesLater() {
        RealStill.lab() ?: return
        val g06 = still("06").grey(true)
        val (s, b) = searchPicture(g06)
        val c = nearest(PlateFinder.find(s, g06.width / b, g06.height / b, b.toDouble()), 752.0, 716.0)
        val home = PlateTrack(g06, PlateCandidate(c.x0, c.y0, c.x1, c.y1, c.score, 0.0, 0.0), c.score)
        for (n in listOf("08", "11", "12")) {
            val q = home.peek(still(n).grey(true), PlateTuning.HOME_X, PlateTuning.HOME_Y)
            assertTrue("plates on the pad in still $n: home matches %.2f".format(q), q >= PlateTuning.HOME_Q)
        }
    }
}
