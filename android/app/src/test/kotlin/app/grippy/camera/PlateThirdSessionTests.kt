// SPDX-License-Identifier: MPL-2.0
// Grippy: tests from the third real session (3 Dec 2026, from the set the camera phone sent home): daylight, the phone
// on its side on the floor, the plates on a white pad between the person's feet, a second pair of plates in a bundle
// a hand's width to their left, a dark bag at the picture's left edge. The plates were lifted and counted 44 times;
// then, tipped on their strap, they stopped matching, and the box jumped to the bag, a third of the picture away, in
// the middle of the set. They had to prove themselves again, and seven seconds of reps went uncounted. The person
// asked for a lock: "when it correctly saw the weight … so it stops switching to other objects in my room".
// Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * The third session's view, [w] × [h]: a wall, a bed, the dark strip of its frame, a rug; a table leg and a dark bag
 * at the left (the bag cut off by the picture's edge), a second pair of plates in a dark bundle ([spare]) left of the
 * person's feet, the person on the bed; the plates flat on a white pad between the feet. Lifted, they hang on their
 * strap and tip: [Pose.tip] 0 is flat as on the pad, 1 is tipped towards the camera (narrower and taller, as the real
 * ones went from 152 × 24 px to 88 × 72).
 */
private class DayRoom(val w: Int = 640, val h: Int = 480, val spare: Boolean = true, val jeans: Double = 112.0) {
    class Pose(
        /** The plates: pixels up from the pad, pixels to the right, and how tipped (0…1). Null: out of the picture. */
        val up: Double? = 0.0, val tip: Double = 0.0, val across: Double = 0.0,
        /** The spare bundle nudged up by this many pixels (a foot against it). */
        val nudge: Double = 0.0,
        /**
         * A hand holding the strap wound round it, this many pixels above the pad (a black bundle, narrower than the
         * plates, and the strap down to the plates when they are in the picture). Null: no hand on the strap.
         */
        val held: Double? = null,
        /** Someone standing right in front of the camera: a dark figure over most of the picture, its left edge at this share of the width. Null: nobody. */
        val inFront: Double? = null,
    )

    private val px = FloatArray(w * h)
    private var seed = 3122026L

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

    /** The plates on the pad, the bag, the spare bundle: their boxes at rest, pixels. */
    val plateBox = doubleArrayOf(0.53 * w, 0.752 * h, 0.645 * w, 0.780 * h)
    val plateW: Double get() = plateBox[2] - plateBox[0]
    val bagBox = doubleArrayOf(0.0, 0.66 * h, 0.25 * w, 0.775 * h)
    val spareBox = doubleArrayOf(0.30 * w, 0.685 * h, 0.455 * w, 0.78 * h)

    /** Where the plates' box is in [pose] (pixels). */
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
                y < 0.50 * h -> 118.0      // the wall
                y < 0.68 * h -> 186.0      // the bed's sheet
                y < 0.715 * h -> 58.0      // the strip of its frame
                y < 0.93 * h -> 192.0      // the rug
                else -> 120.0              // the floor in front of it
            }
            for (x in 0 until w) px[y * w + x] = v.toFloat()
        }
        // A picture on the wall and the rug's weave: something still to hold on to.
        for (y in (0.18 * h).toInt() until (0.35 * h).toInt()) for (x in (0.49 * w).toInt() until (0.82 * w).toInt()) {
            px[y * w + x] = (165 + 35 * cos(x / 6.0) * cos(y / 8.0)).toFloat()
        }
        for (y in (0.80 * h).toInt() until (0.93 * h).toInt()) for (x in 0 until w) px[y * w + x] += (7 * cos(x / 9.0 + y / 4.0)).toFloat()
        rect(0.0, 0.08 * h, 0.27 * w, 0.40 * h, 150.0)                           // a table with a cloth
        rect(0.07 * w, 0.40 * h, 0.115 * w, 0.66 * h, 42.0)                      // its leg
        rect(bagBox[0], bagBox[1], bagBox[2], bagBox[3], 52.0)                   // the bag
        if (spare) {
            // The second pair of plates, in a bundle with their strap: as dark as the real ones, and bigger.
            rect(spareBox[0], spareBox[1] - pose.nudge, spareBox[2], spareBox[3] - pose.nudge, 50.0)
        }
        ellipse(0.66 * w, 0.14 * h, 0.04 * w, 0.065 * h, 62.0)                   // the head
        rect(0.55 * w, 0.20 * h, 0.74 * w, 0.46 * h, 96.0)                       // the hoodie
        rect(0.46 * w, 0.46 * h, 0.78 * w, 0.55 * h, jeans)                      // the thighs
        rect(0.455 * w, 0.55 * h, 0.515 * w, 0.76 * h, jeans)                    // the shins
        rect(0.70 * w, 0.55 * h, 0.76 * w, 0.76 * h, jeans)
        rect(0.445 * w, 0.76 * h, 0.52 * w, 0.79 * h, 150.0)                     // the socks
        rect(0.70 * w, 0.76 * h, 0.775 * w, 0.79 * h, 150.0)
        rect(0.50 * w, 0.775 * h, 0.78 * w, 0.80 * h, 236.0)                     // the white pad
        rect(0.82 * w, 0.765 * h, 0.90 * w, 0.79 * h, 225.0)                     // a sock on the rug
        val on = plates(pose)
        pose.held?.let { up ->
            val hx = 0.5 * (plateBox[0] + plateBox[2]) + pose.across + 0.08 * plateW
            val hy = 0.5 * (plateBox[1] + plateBox[3]) - up
            // The strap is a thin line: the finder cuts those off, the follower sees it.
            if (on != null && on[1] > hy) rect(hx - 2.0, hy, hx + 2.0, on[1], 38.0)
            rect(hx - 0.2 * plateW, hy - 0.16 * plateW, hx + 0.2 * plateW, hy + 0.16 * plateW, 38.0)
        }
        on?.let { b -> ellipse(0.5 * (b[0] + b[2]), 0.5 * (b[1] + b[3]), 0.5 * (b[2] - b[0]), 0.5 * (b[3] - b[1]), 36.0) }
        pose.inFront?.let { x -> rect(x * w, 0.0, (x + 0.7) * w, h.toDouble(), 84.0) }
        val out = ByteArray(w * h)
        for (i in 0 until w * h) out[i] = (px[i] + 5 * grain()).coerceIn(0.0, 255.0).toInt().toByte()
        return ArrayGrey(w, h, out)
    }
}

/** From 0 to 1 between [from] and [to] seconds, smoothly. */
private fun ease(t: Double, from: Double, to: Double): Double = when {
    t <= from -> 0.0
    t >= to -> 1.0
    else -> 0.5 - 0.5 * cos(PI * (t - from) / (to - from))
}

/** [n] lifts of [size] px from [from] s, one every [every] s: [up] s up, [down] s down. */
private fun reps(t: Double, n: Int, from: Double, every: Double, size: Double, up: Double = 0.3, down: Double = 0.3): Double {
    var y = 0.0
    for (k in 0 until n) {
        val s = t - (from + every * k)
        if (s < 0 || s >= up + down) continue
        y += if (s < up) size * (0.5 - 0.5 * cos(PI * s / up)) else size * (0.5 + 0.5 * cos(PI * (s - up) / down))
    }
    return y
}

class PlateThirdSessionTests {
    private val block = 5

    private class Played(val counts: List<Double>, val frames: List<Triple<Double, PlateView, DoubleArray?>>, val tracker: PlateTracker)

    /** [act] runs before each frame: (time, tracker, the frame, its small copy). */
    private fun play(
        room: DayRoom, seconds: Double, begin: Double, pose: (Double) -> DayRoom.Pose,
        act: (Double, PlateTracker, ArrayGrey, FloatArray) -> Unit = { _, _, _, _ -> },
    ): Played {
        val tracker = PlateTracker()
        val counts = ArrayList<Double>()
        val frames = ArrayList<Triple<Double, PlateView, DoubleArray?>>()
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
            frames += Triple(t, v, room.plates(p))
        }
        return Played(counts, frames, tracker)
    }

    private fun centre(b: DoubleArray) = doubleArrayOf(0.5 * (b[0] + b[2]), 0.5 * (b[1] + b[3]))

    /** The box's centre is on the plates where they are in that frame (within the box's own size). */
    private fun onPlates(view: PlateView, plates: DoubleArray?): Boolean {
        val b = view.box ?: return false
        plates ?: return false
        val c = centre(b); val p = centre(plates)
        val reach = 0.6 * max(plates[2] - plates[0], b[2] - b[0])
        return kotlin.math.abs(c[0] - p[0]) <= reach && kotlin.math.abs(c[1] - p[1]) <= reach
    }

    private fun inside(view: PlateView, box: DoubleArray): Boolean {
        val b = view.box ?: return false
        val c = centre(b)
        return c[0] in box[0] - 8..box[2] + 8 && c[1] in box[1] - 8..box[3] + 8
    }

    /** How far the plates hang above the pad once picked up (pixels): clear of the strip of the bed's frame behind them. */
    private val hung = 70.0

    /**
     * The session's set: the plates are picked up off the pad at 4 s (tipping a little as they hang), lifted [first]
     * times from 8.5 s, tip over within a tenth of a second at [tipAt], and are lifted [then] more times from a second
     * after that.
     */
    private fun session(room: DayRoom, first: Int, then: Int, tipAt: Double): (Double) -> DayRoom.Pose {
        val size = 0.28 * room.plateW
        return { t ->
            val hang = hung * ease(t, 4.0, 4.8)
            val tip = 0.35 * ease(t, 4.0, 4.8) + 0.65 * ease(t, tipAt, tipAt + 0.1)
            DayRoom.Pose(hang + reps(t, first, 8.5, 0.7, size) + reps(t, then, tipAt + 1.0, 0.7, size), tip)
        }
    }

    @Test
    fun whenThePlatesTipMidSetTheBoxDoesNotJumpToTheBag() {
        // Nothing locked. Twelve lifts, the plates tip over at 17.4 s (their look changes at once: the follower loses
        // them), ten more lifts. In the session the box went to the bag for eight seconds here.
        val room = DayRoom(spare = false)
        val r = play(room, 27.0, begin = 3.0, pose = session(room, 12, 10, 17.4))
        val lifting = r.frames.filter { it.first >= 6.0 }
        assertTrue("the box is never on the bag", lifting.none { inside(it.second, room.bagBox) })
        assertTrue(
            "whatever is marked is the plates: off them at ${lifting.filter { it.second.seen && !onPlates(it.second, it.third) }.map { it.first }.take(8)}",
            lifting.all { !it.second.seen || onPlates(it.second, it.third) },
        )
        // Not locked, they are found again where they were once the follower has given them up (a second), and the
        // count goes on without their proving themselves anew.
        val gap = r.frames.filter { it.first in 17.4..21.0 && !it.second.seen }
        assertTrue("unseen for ${gap.size} frames after tipping", gap.size <= 75)
        assertTrue("reps counted at ${r.counts}", r.counts.size in 20..22)
    }

    @Test
    fun aSecondPairOfPlatesNextToTheRealOnesIsNotTakenWhenTheyTip() {
        // The same set with the spare bundle a hand's width to the left: bigger, as dark, and inside a careless reach
        // of where the plates were lifted. It was seen there while the plates were followed: it is not the plates.
        val room = DayRoom()
        val tap = centre(room.plateBox)
        val r = play(room, 27.0, begin = 3.0, pose = session(room, 12, 10, 17.4)) { t, tracker, g, small ->
            // Which of the two pairs is meant only the person can say: they tap theirs at 2 s.
            if (t >= 2.0 && !tracker.pinning) assertTrue(tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble()))
        }
        val after = r.frames.filter { it.first >= 2.5 }
        assertTrue("the box is never on the spare plates or the bag", after.none { inside(it.second, room.spareBox) || inside(it.second, room.bagBox) })
        assertTrue(
            "whatever is marked is the plates: off them at ${after.filter { it.second.box != null && it.second.seen && !onPlates(it.second, it.third) }.map { it.first }.take(8)}",
            after.all { !it.second.seen || onPlates(it.second, it.third) },
        )
        assertEquals("reps counted at ${r.counts}", 22, r.counts.size)
        assertTrue("still locked", r.tracker.pinning)
    }

    @Test
    fun lockedOnThePadThePlatesAreFollowedUpIntoTheAir() {
        // "Lock target" with the ring on the plates lying on the pad (2 s). Then they are picked up and tip as they
        // hang: they no longer look like what was locked, and are found again above where they lay. Meanwhile a foot
        // nudges the spare bundle three times in a rhythm: locked means that is nothing.
        val room = DayRoom()
        val size = 0.28 * room.plateW
        var lockedAt = -1.0
        val r = play(room, 21.0, begin = 3.0, pose = { t ->
            val hang = hung * ease(t, 8.0, 8.8)
            val tip = 0.6 * ease(t, 8.0, 8.8)
            DayRoom.Pose(hang + reps(t, 10, 12.5, 0.7, size), tip, nudge = reps(t, 3, 4.0, 0.6, 0.3 * (room.spareBox[2] - room.spareBox[0])))
        }) { t, tracker, g, small ->
            if (t >= 1.0 && !tracker.pinning && lockedAt < 0) {
                // The first guess here may be either pair: the person points once, as they would on their phone…
                val tap = centre(room.plateBox)
                tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble())
                // …and "Unlock" then "Lock target" on what is ringed is the same lock.
                tracker.unlock()
                assertFalse(tracker.pinning)
            }
            if (t >= 2.0 && lockedAt < 0) { assertTrue("something marked to lock", tracker.lock(t, g, small, g.width / block, g.height / block, block.toDouble())); lockedAt = t }
        }
        assertTrue(r.frames.last().second.locked)
        assertTrue("nothing counted for the nudged bundle: ${r.counts}", r.counts.none { it < 12.5 })
        val after = r.frames.filter { it.first >= 2.5 }
        assertTrue("the box is never on the spare plates or the bag", after.none { inside(it.second, room.spareBox) || inside(it.second, room.bagBox) })
        val hanging = r.frames.filter { it.first >= 9.6 }
        assertTrue(
            "on the hanging plates: off them at ${hanging.filter { !it.second.seen || !onPlates(it.second, it.third) }.map { it.first }.take(8)}",
            hanging.count { it.second.seen && onPlates(it.second, it.third) } >= 0.95 * hanging.size,
        )
        assertEquals("reps counted at ${r.counts}", 10, r.counts.size)
    }

    @Test
    fun aLockedWeightCarriedOffIsWaitedForAndNothingElseIsTaken() {
        // Locked at 2 s, lifted and counted, then carried out of the picture from 12 to 16 s, in the middle of the set.
        // Nothing is marked while it is gone (not the bag, not the spare plates, not the strip of the bed's frame behind
        // where it hung), and when it is back where it was it is the weight again by itself.
        val room = DayRoom()
        val size = 0.28 * room.plateW
        val r = play(room, 24.0, begin = 3.0, pose = { t ->
            if (t in 12.0..16.0) DayRoom.Pose(up = null)
            else DayRoom.Pose(hung * ease(t, 4.0, 4.8) + reps(t, 4, 8.5, 0.7, size) + reps(t, 6, 18.5, 0.7, size), 0.5 * ease(t, 4.0, 4.8))
        }) { t, tracker, g, small ->
            val tap = centre(room.plateBox)
            if (t >= 2.0 && !tracker.pinning) tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble())
        }
        val gone = r.frames.filter { it.first in 13.0..15.9 }
        assertTrue("nothing is seen while it is gone", gone.none { it.second.seen })
        assertTrue("and it is being looked for", gone.count { it.second.missing } >= 0.9 * gone.size)
        assertTrue("nothing counted while it is gone: ${r.counts}", r.counts.none { it in 12.0..18.5 })
        // Back in the hand, hanging still above home, it is one dark thing among others there: not marked. Lifted, it is
        // the weight again, with the lifts that showed it.
        // (Gone from one frame to the next, which a real weight never is, the follower sits on what was behind them for
        // the half second it takes to see that it is an edge.)
        val off = r.frames.filter { it.first >= 2.5 && it.second.seen && !onPlates(it.second, it.third) }.map { it.first }
        assertTrue("whatever is marked is the plates: not at ${off.map { Math.round(it * 100) / 100.0 }.take(12)}", off.size <= 24 && off.all { it in 12.0..13.0 })
        val back = r.frames.filter { it.first in 20.5..24.0 }
        assertTrue(
            "back on the plates: off them at ${back.filter { !it.second.seen || !onPlates(it.second, it.third) }.map { it.first }.take(8)}",
            back.count { it.second.seen && onPlates(it.second, it.third) } >= 0.95 * back.size,
        )
        assertEquals("reps counted at ${r.counts}", 10, r.counts.size)
    }

    @Test
    fun theLockFromTheMainPhoneGoesThroughTheSessionAndSaysWhatItIsDoing() {
        // "Lock target" arrives at 2 s; the weight is carried off at 6 s; "Unlock" at 14 s.
        val room = DayRoom(spare = false)
        val session = RepSession(room.w.toFloat() / room.h)
        val outs = ArrayList<Pair<Double, RepSession.Output>>()
        var asked = 0
        for (i in 0 until (16 * FPS).toInt()) {
            val t = i / FPS
            if (t >= 2.0 && asked == 0) { session.lock(true); asked = 1 }
            if (t >= 14.0 && asked == 1) { session.lock(false); asked = 2 }
            val g = room.frame(if (t >= 6.0) DayRoom.Pose(up = null) else DayRoom.Pose())
            outs += t to session.picture(t, g, smallOf(g, block), g.width / block, g.height / block, block.toDouble(), 0)
        }
        fun at(t: Double) = outs.first { it.first >= t }.second
        assertFalse(at(1.9).locked)
        assertTrue("locked with the next frame", at(2.1).locked && at(2.1).seen)
        assertEquals("the TV says so while aiming", RepSession.LOCKED_NOTE, at(5.9).hint)
        assertEquals("before the lock the mark is a guess, and the TV says how to settle it", RepSession.GUESS_NOTE, at(1.9).hint)
        // Gone: still locked, not seen, and the screens say what is happening before they ask for anything.
        assertTrue(at(8.0).locked && !at(8.0).seen)
        assertEquals(RepSession.LOOKING_HINT, at(8.0).hint)
        assertEquals(RepSession.PIN_HINT, at(13.0).hint)
        assertFalse("unlocked", at(14.2).locked)
        // With nothing marked, there is nothing to lock.
        session.lock(true)
        val g = room.frame(DayRoom.Pose(up = null))
        assertFalse(session.picture(16.0, g, smallOf(g, block), g.width / block, g.height / block, block.toDouble(), 0).locked)
    }

    /**
     * The fourth real session (3 Dec 2026, evening: a lap as dark as anything): locked on the pad at 2 s; picked up
     * fast past the strip of the bed's frame to knee height at 5 s, tipping, the hand with the strap wound round it
     * above them; nine lifts from 8 s; put back on the pad at 15 s while the hand goes on holding the strap up there,
     * fidgeting; seventeen seconds of rest. [fidget]: how the hand moves while resting (pixels up, by time).
     */
    private fun fourth(room: DayRoom, fidget: (Double) -> Double = { 0.0 }): Played {
        val size = 0.42 * room.plateW
        val tap = centre(room.plateBox)
        return play(room, 32.0, begin = 3.0, pose = { t ->
            val up = 150.0 * (ease(t, 5.0, 5.6) - ease(t, 15.0, 15.7))
            val tip = 0.8 * (ease(t, 5.0, 5.6) - ease(t, 15.0, 15.7))
            val hand = if (t < 4.5) null else 150.0 * ease(t, 5.0, 5.6) + 75.0 + reps(t, 9, 8.0, 0.7, size) + (if (t > 15.7) fidget(t) else 0.0)
            DayRoom.Pose(up + reps(t, 9, 8.0, 0.7, size), tip, held = hand)
        }) { t, tracker, g, small ->
            if (t >= 2.0 && !tracker.pinning) assertTrue(tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble()))
        }
    }

    @Test
    fun theFourthSessionsSetWithTheLock() {
        val r = fourth(DayRoom(jeans = 62.0))
        val after = r.frames.filter { it.first >= 2.2 }
        // The dot is on the plates or nowhere: not on the hand holding the strap, the lap, the strip, the second pair.
        // (Put down fast, it trails them for a few frames on the way before it is at home with them.)
        val off = after.filter { it.second.seen && !onPlates(it.second, it.third) }.map { it.first }
        assertTrue("marked off the plates at ${off.map { Math.round(it * 100) / 100.0 }.take(12)}", off.size <= 10 && off.all { it in 15.0..16.0 })
        assertEquals("reps counted at ${r.counts}", 9, r.counts.size)
        assertTrue("all of them the lifts: ${r.counts}", r.counts.all { it in 8.0..15.0 })
        // Back on the pad, the plates have the dot again at once and keep it, whatever the hand does with the strap.
        val resting = r.frames.filter { it.first >= 16.5 }
        assertTrue(
            "resting: off them at ${resting.filter { !it.second.seen || !onPlates(it.second, it.third) }.map { Math.round(it.first * 100) / 100.0 }.take(12)}",
            resting.count { it.second.seen && onPlates(it.second, it.third) } >= 0.98 * resting.size,
        )
        // In the air it may take the first lifts to be sure which thing is the weight; from then on it has the dot.
        val lifting = r.frames.filter { it.first in 10.0..14.5 }
        assertTrue("lifting: seen in ${lifting.count { it.second.seen }} of ${lifting.size} frames", lifting.count { it.second.seen } >= 0.9 * lifting.size)
        assertTrue("still locked", r.tracker.pinning)
    }

    @Test
    fun aHandFidgetingWithTheStrapWhileThePlatesRestIsNotTheWeight() {
        // The same set; resting, the hand bobs the strap up and down in a rhythm (a quarter of the plates' width, every
        // 0.6 s, for six seconds). The plates lie on their pad: that is where the weight is, and nothing is counted.
        val room = DayRoom(jeans = 62.0)
        val r = fourth(room) { t -> reps(t, 10, 20.0, 0.6, 0.25 * room.plateW) }
        val resting = r.frames.filter { it.first >= 16.5 }
        assertTrue(
            "resting: off the plates at ${resting.filter { !it.second.seen || !onPlates(it.second, it.third) }.map { Math.round(it.first * 100) / 100.0 }.take(12)}",
            resting.count { it.second.seen && onPlates(it.second, it.third) } >= 0.98 * resting.size,
        )
        assertEquals("reps counted at ${r.counts}", 9, r.counts.size)
    }

    @Test
    fun someoneWalkingThroughThePictureDoesNotTakeTheLockAway() {
        // Locked at 2 s. From 6 to 8.5 s the person stands up right in front of the phone: most of the view changes at
        // once, which is also what the camera being moved looks like. The camera has not moved: when the room looks
        // as it did, the lock is still on and the plates on their pad have the dot again.
        val room = DayRoom()
        val tap = centre(room.plateBox)
        val r = play(room, 16.0, begin = 3.0, pose = { t ->
            DayRoom.Pose(inFront = if (t in 6.0..8.5) 0.05 + 0.1 * ease(t, 6.0, 8.5) else null)
        }) { t, tracker, g, small ->
            if (t in 2.0..2.1 && !tracker.pinning) assertTrue(tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble()))
        }
        assertTrue("the lock is on all the way", r.frames.filter { it.first >= 2.2 }.all { it.second.locked })
        assertTrue("nothing is marked while the view is hidden", r.frames.filter { it.first in 6.3..8.4 }.none { it.second.seen })
        val after = r.frames.filter { it.first >= 10.5 }
        assertTrue(
            "afterwards the plates are marked: not at ${after.filter { !it.second.seen || !onPlates(it.second, it.third) }.map { Math.round(it.first * 100) / 100.0 }.take(8)}",
            after.all { it.second.seen && onPlates(it.second, it.third) },
        )
        assertEquals("nothing counted: ${r.counts}", 0, r.counts.size)
    }

    @Test
    fun theCameraPutDownSomewhereElseEndsTheLock() {
        // Locked at 2 s; at 6 s the phone is picked up and put down facing another part of the room (here: another
        // room altogether). The view never looks as it did again: after a while the lock is off, and the best-looking
        // thing is marked as a guess, to be tapped.
        val room = DayRoom()
        val other = FarAway()
        val tap = centre(room.plateBox)
        val tracker = PlateTracker()
        var locked = true
        var t = 0.0
        while (t < 24.0) {
            val g = if (t < 6.0) room.frame(DayRoom.Pose()) else other.frame()
            val small = smallOf(g, block)
            if (t in 2.0..2.1 && !tracker.pinning) assertTrue(tracker.pin(t, tap[0], tap[1], g, small, g.width / block, g.height / block, block.toDouble()))
            val v = tracker.push(t, g, small, g.width / block, g.height / block, block.toDouble())
            if (t in 6.5..17.0) assertFalse("nothing is marked while it is not known where the camera stands (at $t)", v.seen)
            locked = v.locked
            t += 1 / FPS
        }
        assertFalse("the lock is off", locked)
        assertFalse(tracker.pinning)
    }
}

/** Another view altogether, 640 × 480: a light wall, a dark cupboard, a floor, a dark box on it. */
private class FarAway(val w: Int = 640, val h: Int = 480) {
    private var seed = 99L
    fun frame(): ArrayGrey {
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val grain = ((seed ushr 11) and 0xFFFFF).toDouble() / 0xFFFFF.toDouble() * 10 - 5
            val v = when {
                x in 60..200 && y in 80..330 -> 50.0
                x in 380..470 && y in 372..396 -> 42.0
                y < 300 -> 205.0
                else -> 150.0 + 20 * kotlin.math.cos(x / 13.0)
            }
            out[y * w + x] = (v + grain).coerceIn(0.0, 255.0).toInt().toByte()
        }
        return ArrayGrey(w, h, out)
    }
}
