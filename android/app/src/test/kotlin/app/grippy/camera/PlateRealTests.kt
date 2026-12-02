// SPDX-License-Identifier: MPL-2.0
// Grippy: tests from the first real session (2 Dec 2026, recorded from the TV): the plates hang and bob, the phone is
// picked up and put down, clutter wiggles, the plates sit in the middle of the picture. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A height series through one [PlateCounter], 30 a second: the reps' times. */
private fun countOf(c: PlateCounter, seconds: Double, y: (Double) -> Double): List<Double> {
    val out = ArrayList<Double>()
    var t = 0.0
    while (t < seconds) { c.push(t, y(t))?.let { out += t }; t += 1 / FPS }
    return out
}

/** Bobbing reps like the real set: [n] lifts of [size] px from [from] s, 0.3 s up, 0.25 s down. */
private fun bob(t: Double, from: Double, n: Int, size: Double, up: Double = 0.3, down: Double = 0.25): Double {
    val period = up + down
    if (t < from || t >= from + n * period) return 0.0
    val s = (t - from) % period
    return if (s < up) size * (0.5 - 0.5 * cos(PI * s / up)) else size * (0.5 + 0.5 * cos(PI * (s - up) / down))
}

class PlateCounterRealTests {
    @Test
    fun theStrapsJiggleIsNotARepTheLiftsAre() {
        // First real session, 69.6–71.3 s: the hanging plates jiggled 0.7 % of the picture (9 px of 1280) three times a
        // second, 0.10–0.14 s up, and were counted as reps 1–4; then real lifts of 7 % (90 px), 0.3 s up.
        val c = PlateCounter(115.0, 1280.0)
        val reps = countOf(c, 16.0) { t -> if (t < 4.0) 4.5 * sin(2 * PI * t / 0.33) else bob(t, 4.0, 20, 90.0) }
        assertEquals(20, reps.size)
        assertTrue("first counted at ${reps.first()}", reps.first() > 4.0)
    }

    @Test
    fun aSlowDriftIsNotALift() {
        // First real session, set at 19:58: a rep "lifted" over 8.2 s and dropped (the followed thing crept).
        val c = PlateCounter(80.0, 1280.0)
        val reps = countOf(c, 14.0) { t -> if (t < 10.0) 60.0 * t / 10.0 else 0.0 }
        assertEquals(0, reps.size)
    }

    @Test
    fun wigglesOfAFewPixelsAreNotReps() {
        // First real session, reps 31–38: something at the picture's edge wiggled 2–4 px, nobody there.
        val c = PlateCounter(60.0, 1280.0)
        val reps = countOf(c, 20.0) { t -> 1.7 * (1 - cos(2 * PI * t / 1.2)) }
        assertEquals(0, reps.size)
    }

    @Test
    fun afterThePlatesArePickedUpTheirRepsCount() {
        // On the floor, picked up 270 px in 1.2 s, held for 2 s (jiggling), then 12 reps: the pick-up is no rep, the
        // reps are, each with its own rise (not the pick-up's).
        val c = PlateCounter(115.0, 1280.0)
        fun y(t: Double): Double = when {
            t < 2.0 -> 0.0
            t < 3.2 -> 270.0 * (0.5 - 0.5 * cos(PI * (t - 2.0) / 1.2))
            else -> 270.0 + 3.0 * sin(2 * PI * t / 0.33) * (if (t < 5.2) 1.0 else 0.0) + bob(t, 5.2, 12, 90.0)
        }
        val reps = countOf(c, 13.0, ::y)
        assertEquals(12, reps.size)
        assertTrue(c.reps.map { it.rise }.toString(), c.reps.all { it.rise in 70.0..110.0 })
    }

    @Test
    fun theSetsUsualRiseCarriesToAPlateFoundAgain() {
        // Reps of 0.7 plate widths before; a plate found again (another place, another size) must make a real part of that.
        val c = PlateCounter(100.0, 1280.0).apply { carried = 0.7 }
        assertEquals(0, countOf(c, 6.0) { t -> bob(t, 1.0, 6, 15.0) }.size)
        val d = PlateCounter(100.0, 1280.0).apply { carried = 0.7 }
        assertEquals(6, countOf(d, 6.0) { t -> bob(t, 1.0, 6, 70.0) }.size)
    }
}

class PlateTrackerRealTests {
    /**
     * The room with the plates hanging [hang] px above the floor and the hand above them, moving with them. (This room
     * is the first set's, with black trousers as dark as the plates: the plates bob below their hem, 5 % of the
     * picture; the bench's scene_real.py has the real 7 % in front of jeans.)
     */
    private fun hanging(up: Double, hang: Double = 40.0, shakeX: Double = 0.0, shakeY: Double = 0.0) =
        Room.Pose(up = hang + up, hand = hang + up, sway = 6 * sin(up / 30), shakeX = shakeX, shakeY = shakeY)

    @Test
    fun hangingPlatesBobbingAreCountedOnceEachAtTheTurn() {
        // 5 % of 640 px every 0.55 s, a jiggle before the first.
        val tops = (0 until 20).map { 4.0 + it * 0.55 + 0.3 }
        val run = runRoom(Room(), 16.0) { t -> hanging(if (t < 4.0) 3.0 * sin(2 * PI * t / 0.33) else bob(t, 4.0, 20, 0.05 * 640)) }
        assertEquals(20, run.counts.size)
        for ((k, top) in tops.withIndex()) assertTrue("rep ${k + 1} at ${run.counts[k]}, top $top", run.counts[k] - top in 0.0..0.3)
    }

    @Test
    fun whileTheCameraMovesNothingIsSeenOrCountedAndAfterwardsTheWeightIsFoundAgain() {
        // 10 reps; the phone is picked up (the whole view swings about for 2 s) and put down a little elsewhere; 10 reps.
        val room = Room()
        fun move(t: Double): Pair<Double, Double> = when {
            t < 10.0 -> 0.0 to 0.0
            t < 12.0 -> 90 * sin(2 * PI * (t - 10) / 0.8) + 30 * (t - 10) to 60 * sin(2 * PI * (t - 10) / 0.6) - 20 * (t - 10)
            else -> 60.0 to -40.0
        }
        val run = runRoom(room, 26.0) { t ->
            val (sx, sy) = move(t)
            val up = if (t < 10.0) bob(t, 3.0, 10, 0.05 * 640) else bob(t, 14.5, 10, 0.05 * 640)
            hanging(up, shakeX = sx, shakeY = sy)
        }
        assertEquals(20, run.counts.size)
        assertTrue("nothing counted while it moved", run.counts.none { it in 9.0..14.4 })
        assertTrue(run.tracker.voids >= 1)
        assertTrue("not seen while moving", run.views.filter { (t, _) -> t in 10.3..11.8 }.none { it.second.seen })
        assertTrue("seen again", run.views.last().second.seen)
    }

    @Test
    fun afterThePhoneIsPutDownWhatWasFoundBeforeIsForgotten() {
        // Nothing lifted; the phone swings about and is put down further along: what is followed then is found anew
        // (the old box would now be on whatever came into its place).
        val room = Room()
        val run = runRoom(room, 12.0) { t ->
            val sx = if (t < 5.0) 0.0 else if (t < 7.0) 120 * sin(2 * PI * (t - 5) / 0.7) else 80.0
            Room.Pose(shakeX = sx, others = true)
        }
        assertEquals(0, run.counts.size)
        val b = run.views.last().second.box!!
        // On the plates, which are 80 px to the right now.
        assertEquals(0.66 * room.w + 80, 0.5 * (b[0] + b[2]), 0.05 * room.w)
    }

    @Test
    fun thePlatesInTheMiddleOfThePictureAreFoundWithABandBehindACableAndAPatternedFloor() {
        // The last place of the first real session: the phone on a wooden floor, the plates small and edge-on in the
        // middle of the picture right under the bed's dark gap, a cable across the floor, a shoe beside them.
        val w = 480; val h = 640
        val px = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = when {
                y < 0.40 * h -> 150.0
                y < 0.60 * h -> 192.0
                y < 0.635 * h -> 45.0
                y < 0.70 * h -> 160.0
                y < 0.78 * h -> 200.0
                else -> 120 + 22 * sin((x - w / 2.0) / (40.0 * ((y - 0.78 * h + 20) / (h - 0.78 * h)))) + 15 * sin(y / 7.0 + x / 31.0)
            }
            px[y * w + x] = v.toFloat()
        }
        fun fill(x0: Double, y0: Double, x1: Double, y1: Double, v: Double, ellipse: Boolean = false) {
            for (y in y0.toInt() until y1.toInt()) for (x in x0.toInt() until x1.toInt()) {
                if (ellipse) {
                    val dx = (x + 0.5 - (x0 + x1) / 2) / ((x1 - x0) / 2); val dy = (y + 0.5 - (y0 + y1) / 2) / ((y1 - y0) / 2)
                    if (dx * dx + dy * dy > 1) continue
                }
                if (x in 0 until w && y in 0 until h) px[y * w + x] = v.toFloat()
            }
        }
        fill(0.32 * w, 0.14 * h, 0.72 * w, 0.42 * h, 70.0)                     // the shirt
        fill(0.2 * w, 0.42 * h, 0.3 * w, 0.68 * h, 92.0)                       // the shins (jeans)
        fill(0.78 * w, 0.42 * h, 0.88 * w, 0.68 * h, 92.0)
        fill(0.48 * w, 0.645 * h, 0.62 * w, 0.672 * h, 25.0, ellipse = true)   // the plates, edge-on
        fill(0.545 * w, 0.42 * h, 0.555 * w, 0.645 * h, 40.0)                  // the strap
        fill(0.18 * w, 0.68 * h, 0.30 * w, 0.70 * h, 42.0, ellipse = true)     // a shoe
        for (k in 0 until 400) {                                               // the cable
            val u = k / 399.0
            val cx = (-0.1 + 0.8 * u) * w; val cy = (0.58 + 0.5 * u) * h
            fill(cx - 1.5, cy - 1.5, cx + 1.5, cy + 1.5, 70.0)
        }
        val g = ArrayGrey(w, h, ByteArray(w * h) { px[it].toInt().coerceIn(0, 255).toByte() })
        val small = smallOf(g, 4)
        val why = ArrayList<PlateReject>()
        val found = PlateFinder.find(small, w / 4, h / 4, 4.0, why)
        val best = found.first()
        assertEquals("best ${best.x0}–${best.x1}", 0.55 * w, 0.5 * (best.x0 + best.x1), 0.04 * w)
        assertEquals(0.66 * h, 0.5 * (best.y0 + best.y1), 0.03 * h)
        assertTrue("score ${best.score}", best.score >= PlateTuning.SEEN_SCORE)
        // What was not kept says why: the bed's gap is too wide, the shirt above the lower part.
        assertTrue(why.any { (it.why == "wide" || it.why == "big") && it.y0 >= 0.58 * h && it.y1 <= 0.65 * h })
        assertTrue(why.any { it.why == "high" || it.why == "big" })
    }

    @Test
    fun theViewWatchTellsTheCameraFromAPersonMovingInFront() {
        val room = Room()
        val watch = ViewWatch()
        // The person moves a lot, the camera stands still.
        var worst = 0.0
        for (i in 0 until 60) {
            val t = i / FPS
            val g = room.frame(Room.Pose(hand = 60 * sin(2 * PI * t / 0.8), sway = 40 * sin(2 * PI * t / 1.1), up = 30 * abs(sin(2 * PI * t))))
            watch.watch(smallOf(g, 4), g.width / 4, g.height / 4)
            if (i > 0) { worst = maxOf(worst, watch.share); assertFalse("shifted at $i", watch.shifted) }
        }
        assertTrue("share $worst", worst < PlateTuning.MOVE_SHARE)
        // The camera swings: the whole view shifts.
        var moved = false
        for (i in 0 until 30) {
            val t = i / FPS
            val g = room.frame(Room.Pose(shakeX = 100 * sin(2 * PI * t / 0.7), shakeY = 60 * sin(2 * PI * t / 0.5)))
            watch.watch(smallOf(g, 4), g.width / 4, g.height / 4)
            if (i > 0 && (watch.shifted || watch.share >= PlateTuning.MOVE_SHARE)) moved = true
        }
        assertTrue(moved)
    }
}
