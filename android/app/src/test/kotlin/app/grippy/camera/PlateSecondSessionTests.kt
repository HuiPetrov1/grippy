// SPDX-License-Identifier: MPL-2.0
// Grippy: tests from the second real session (2 Dec 2026, from the set the camera phone sent home): the phone lies on
// its side across the room, the plates rest on a rug in plain view, and the person, sitting on the bed, shifts a knee
// twice before lifting anything. The app said "can't see the weight" with its box on the plates, then took the knee
// for the weight and counted two reps nobody did. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * The second session's view, [w] × [h] (the phone on its side): a wall, a bed, the dark gap under it, a rug; a person
 * on the bed in a dark shirt and jeans, one knee a dark compact blob in the middle of the picture; black plates flat on
 * the rug, small from this far. [knee] and [plates] are pixels up. [gap]: the grey of the gap under the bed (as dark
 * as the plates, 50, the piece of it between the shins looks as plate-like as the plates, and plates lifted in front
 * of it cannot be told from it: both as in the real room).
 */
private class FarRoom(val w: Int = 640, val h: Int = 480, val gap: Double = 105.0) {
    private val px = FloatArray(w * h)
    private var seed = 2026L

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

    /** The knee's box and the plates' box at rest, pixels. */
    val kneeBox = doubleArrayOf(0.645 * w, 0.48 * h, 0.725 * w, 0.60 * h)
    val plateBox = doubleArrayOf(0.545 * w, 0.783 * h, 0.689 * w, 0.825 * h)
    val plateW: Double get() = plateBox[2] - plateBox[0]

    /** Someone else's dark head of hair resting on the bed, nodding ([nod] px up). */
    val headBox = doubleArrayOf(0.255 * w, 0.43 * h, 0.345 * w, 0.57 * h)

    fun frame(knee: Double, plates: Double, nod: Double? = null): ArrayGrey {
        for (y in 0 until h) {
            val v = when {
                y < 0.50 * h -> 125.0
                y < 0.70 * h -> 195.0
                y < 0.745 * h -> gap
                else -> 182.0
            }
            for (x in 0 until w) px[y * w + x] = v.toFloat()
        }
        // A picture on the wall and a pattern in the rug: something still to hold on to.
        for (y in (0.12 * h).toInt() until (0.34 * h).toInt()) for (x in (0.74 * w).toInt() until (0.98 * w).toInt()) {
            px[y * w + x] = (170 + 30 * cos(x / 7.0) * cos(y / 9.0)).toFloat()
        }
        for (y in (0.86 * h).toInt() until h) for (x in 0 until w) px[y * w + x] += (8 * cos(x / 11.0 + y / 5.0)).toFloat()
        rect(0.02 * w, 0.30 * h, 0.16 * w, 0.72 * h, 60.0)                       // a cupboard
        ellipse(0.64 * w, 0.14 * h, 0.035 * w, 0.06 * h, 70.0)                   // the head
        rect(0.56 * w, 0.20 * h, 0.72 * w, 0.46 * h, 72.0)                       // the shirt
        rect(0.50 * w, 0.46 * h, 0.76 * w, 0.52 * h - knee * 0.3, 132.0)         // the thighs
        rect(0.52 * w, 0.52 * h, 0.57 * w, 0.775 * h, 132.0)                     // the shins
        rect(0.70 * w, 0.58 * h, 0.75 * w, 0.775 * h, 132.0)
        rect(kneeBox[0], kneeBox[1] - knee, kneeBox[2], kneeBox[3] - knee, 88.0) // the knee in shadow
        rect(0.51 * w, 0.775 * h, 0.58 * w, 0.80 * h, 232.0)                     // the socks
        rect(0.69 * w, 0.775 * h, 0.76 * w, 0.80 * h, 232.0)
        rect(0.37 * w, 0.80 * h, 0.44 * w, 0.83 * h, 95.0)                       // clutter on the rug
        rect(0.82 * w, 0.795 * h, 0.87 * w, 0.82 * h, 105.0)
        if (nod != null) ellipse(0.5 * (headBox[0] + headBox[2]), 0.5 * (headBox[1] + headBox[3]) - nod, 0.5 * (headBox[2] - headBox[0]), 0.5 * (headBox[3] - headBox[1]), 45.0)
        val cx = 0.5 * (plateBox[0] + plateBox[2]); val cy = 0.5 * (plateBox[1] + plateBox[3]) - plates
        ellipse(cx, cy, 0.5 * plateW, 0.5 * (plateBox[3] - plateBox[1]), 40.0)   // the plates, flat on the rug
        val out = ByteArray(w * h)
        for (i in 0 until w * h) out[i] = (px[i] + 5 * grain()).coerceIn(0.0, 255.0).toInt().toByte()
        return ArrayGrey(w, h, out)
    }
}

/** A rise of [size] px from [from] s: [up] s up, [down] s down. */
private fun shift(t: Double, from: Double, size: Double, up: Double = 0.22, down: Double = 0.4): Double = when {
    t < from || t >= from + up + down -> 0.0
    t < from + up -> size * (0.5 - 0.5 * cos(PI * (t - from) / up))
    else -> size * (0.5 + 0.5 * cos(PI * (t - from - up) / down))
}

class PlateSecondSessionTests {
    private val block = 5

    private fun run(
        room: FarRoom, seconds: Double, begin: Double = 0.4, knee: (Double) -> Double, plates: (Double) -> Double,
        nod: ((Double) -> Double)? = null,
        /** The person taps this point (pixels) at this time. */
        tapAt: Double = -1.0, tap: DoubleArray? = null,
    ): Run {
        val tracker = PlateTracker()
        val counts = ArrayList<Double>()
        val views = ArrayList<Pair<Double, PlateView>>()
        var began = false
        var tapped = false
        for (i in 0 until (seconds * FPS).toInt()) {
            val t = i / FPS
            if (!began && t >= begin) { tracker.begin(); began = true }
            val g = room.frame(knee(t), plates(t), nod?.invoke(t))
            if (tap != null && !tapped && t >= tapAt) {
                tapped = true
                assertTrue("something to follow where tapped", tracker.pin(t, tap[0], tap[1], g, smallOf(g, block), g.width / block, g.height / block, block.toDouble()))
            }
            val v = tracker.push(t, g, smallOf(g, block), g.width / block, g.height / block, block.toDouble())
            repeat(v.reps.size) { counts += t }
            views += t to v
        }
        return Run(counts, views, tracker)
    }

    private fun on(box: DoubleArray?, target: DoubleArray): Boolean {
        box ?: return false
        val cx = 0.5 * (box[0] + box[2]); val cy = 0.5 * (box[1] + box[3])
        return cx in target[0]..target[2] && cy in target[1] - 12..target[3] + 12
    }

    /** The knee as in the session: up 3.4 px at 4.07 s, 4.4 px at 8.1 s, 2.3 px at 21.16 s (half the real 1280 × 960's). */
    private fun knee(t: Double) = shift(t, 4.07, 3.4) + shift(t, 8.1, 4.4, up = 0.33) + shift(t, 21.16, 2.3)

    private fun lifts(t: Double, n: Int, from: Double, every: Double, size: Double, up: Double = 0.3, down: Double = 0.25) =
        (0 until n).sumOf { k -> shift(t, from + every * k, size, up, down) }

    @Test
    fun thePlatesOnTheRugAreMarkedAndAKneeShiftingTwiceIsNotTheWeight() {
        val room = FarRoom()
        val r = run(room, 24.0, knee = ::knee, plates = { 0.0 })
        assertEquals("reps counted at ${r.counts}", 0, r.counts.size)
        // Marked from the first second to the last: no "can't see the weight" with the box on the plates.
        val later = r.views.filter { it.first >= 1.0 }
        assertTrue("seen in ${later.count { it.second.seen }} of ${later.size} frames", later.count { it.second.seen } >= 0.98 * later.size)
        assertTrue("the box is on the plates all along", later.all { on(it.second.box, room.plateBox) })
        // And the knee did what it did in the session: followed, and a shift of it looked like a lift.
        val kneeTrack = r.tracker.followed.firstOrNull { on(it.now(), room.kneeBox) }
        assertTrue("the knee was followed: ${r.tracker.followed.map { it.now().toList() }}", kneeTrack != null)
        assertTrue("a shift was a lift to its counter", kneeTrack!!.counter.reps.isNotEmpty())
    }

    @Test
    fun smallLiftsOffTheRugCountOnceThereIsARhythmOfThem() {
        // After the knee: 12 lifts of a tenth of the plates' width (the first real set's size), one every 0.55 s.
        val room = FarRoom()
        val r = run(room, 22.0, knee = ::knee, plates = { t -> lifts(t, 12, 11.0, 0.55, 0.105 * room.plateW) })
        assertEquals("reps counted at ${r.counts}", 12, r.counts.size)
        // None for the knee; the first three together when the third is down, then each at its own turn.
        assertTrue("first at ${r.counts.first()}", r.counts.first() > 11.0 + 2 * 0.55 + 0.3)
        assertEquals(r.counts[0], r.counts[2], 1e-9)
        for (k in 3 until 12) assertTrue("rep ${k + 1} at ${r.counts[k]}", r.counts[k] - (11.0 + 0.55 * k + 0.3) in 0.0..0.3)
        assertTrue(on(r.views.last().second.box, room.plateBox))
    }

    @Test
    fun bigLiftsCountFromTheFirst() {
        // A third of the plates' width each: every one is a lift by itself.
        val room = FarRoom()
        val r = run(room, 20.0, knee = ::knee, plates = { t -> lifts(t, 10, 11.0, 0.6, 0.33 * room.plateW, down = 0.3) })
        assertEquals("reps counted at ${r.counts}", 10, r.counts.size)
        for (k in 0 until 10) assertTrue("rep ${k + 1} at ${r.counts[k]}", r.counts[k] - (11.0 + 0.6 * k + 0.3) in 0.0..0.3)
    }

    @Test
    fun liftedInFrontOfTheBedsDarkGapThePlatesAreFoundAgainBelowIt() {
        // The gap as dark as the plates: at the top of each lift they cannot be told from it, and the piece of gap
        // between the shins looks as plate-like as they do (it may have the box first).
        val room = FarRoom(gap = 50.0)
        val r = run(room, 20.0, knee = ::knee, plates = { t -> lifts(t, 10, 11.0, 0.6, 0.33 * room.plateW, down = 0.3) })
        assertTrue("reps counted: ${r.counts.size} at ${r.counts}", r.counts.size in 9..10)
        // By the second lift at the latest the count is right, and from then on each one at its turn.
        assertTrue("the first counted at ${r.counts.first()}", r.counts.first() <= 11.0 + 0.6 + 0.3 + 0.3)
        for (k in 2 until 10) assertTrue("rep ${k + 1} at ${r.counts[r.counts.size - 10 + k]}", r.counts[r.counts.size - 10 + k] - (11.0 + 0.6 * k + 0.3) in 0.0..0.3)
        assertTrue("the box ends on the plates", on(r.views.last().second.box, room.plateBox))
    }

    @Test
    fun aKneeTakenForTheWeightGivesItBackWhenThePlatesLift() {
        // No plates in view at first (behind the feet, say): something else has the box. The knee's shifts are no
        // reps. Then the plates are put on the rug and lifted: they take over and their reps count.
        val room = FarRoom(gap = 50.0)
        val r = run(
            room, 26.0, knee = ::knee,
            plates = { t -> if (t < 10.0) -400.0 else lifts(t, 10, 13.0, 0.6, 0.3 * room.plateW, down = 0.3) },
        )
        assertTrue("nothing counted before the plates lift: ${r.counts}", r.counts.none { it < 13.0 })
        assertTrue("reps counted: ${r.counts.size} at ${r.counts}", r.counts.size in 9..10)
        assertTrue("the box ends on the plates", on(r.views.last().second.box, room.plateBox))
    }

    private fun centre(b: DoubleArray) = doubleArrayOf(0.5 * (b[0] + b[2]), 0.5 * (b[1] + b[3]))

    @Test
    fun whatThePersonTapsIsTheWeightWhateverElseNods() {
        // Second session, later: the person lay down and the app took a head of dark hair for the weight and counted
        // its nods. Here the plates are tapped at 2 s; then a head nods six times, a third of its width, every 0.6 s;
        // then the plates are lifted eight times, a tenth of their width each.
        val room = FarRoom(gap = 50.0)
        val head = room.headBox[2] - room.headBox[0]
        val r = run(
            room, 24.0, knee = ::knee,
            nod = { t -> lifts(t, 6, 5.0, 0.6, 0.33 * head, down = 0.3) },
            plates = { t -> lifts(t, 8, 13.0, 0.6, 0.105 * room.plateW) },
            tapAt = 2.0, tap = centre(room.plateBox),
        )
        assertTrue("nothing counted for the head: ${r.counts}", r.counts.none { it < 13.0 })
        assertEquals("reps counted at ${r.counts}", 8, r.counts.size)
        // Small as they are (a tenth of the plates' width, off the rug they lie on), the first three count together when
        // the third has come: one such rise of a locked weight lying at home is a shift on the rug, not a lift. From
        // then on each at its own turn.
        for (k in 0 until 8) assertTrue("rep ${k + 1} at ${r.counts[k]}", r.counts[k] - (13.0 + 0.6 * max(k, 2) + 0.3) in 0.0..0.3)
        val after = r.views.filter { it.first >= 2.5 }
        assertTrue("the box stays on the plates", after.all { on(it.second.box, room.plateBox) })
        assertTrue("and they are seen", after.count { it.second.seen } >= 0.97 * after.size)
    }

    @Test
    fun aNoddingHeadIsNotTheWeightWithoutATapEither() {
        // Taller than wide, as heads, knees and table legs are: it does not look enough like plates for its nodding to
        // make it the weight ([PlateTuning.TALL_SCORE]). The plates, flat on the rug, keep the box.
        val room = FarRoom()
        val head = room.headBox[2] - room.headBox[0]
        val r = run(room, 12.0, knee = { 0.0 }, plates = { 0.0 }, nod = { t -> lifts(t, 6, 5.0, 0.6, 0.33 * head, down = 0.3) })
        assertEquals("reps counted at ${r.counts}", 0, r.counts.size)
        assertTrue("the box stays on the plates", r.views.filter { it.first >= 1.0 }.all { on(it.second.box, room.plateBox) })
    }

    @Test
    fun aTappedWeightComesBackFromALookAlikeNextToIt() {
        // Tapped at 2 s; gone from the picture from 6 to 9 s (a foot in front, say); back, and lifted six times. The
        // piece of the bed's gap right above them looks much the same (to the patch, whatever its grey), and while
        // they are gone the box may sit there. Nothing is counted for it, and when the plates are back the box is on
        // them again, by itself.
        val room = FarRoom(gap = 50.0)
        val r = run(
            room, 20.0, knee = ::knee,
            plates = { t -> if (t in 6.0..9.0) -400.0 else lifts(t, 6, 12.0, 0.6, 0.3 * room.plateW, down = 0.3) },
            tapAt = 2.0, tap = centre(room.plateBox),
        )
        assertTrue("nothing counted before the lifts: ${r.counts}", r.counts.none { it < 12.0 })
        assertTrue("back on the plates within a second and a half", r.views.filter { it.first in 10.5..11.9 }.all { it.second.seen && on(it.second.box, room.plateBox) })
        assertEquals("reps counted at ${r.counts}", 6, r.counts.size)
    }

    @Test
    fun aTapOnSomethingTheFinderDidNotKeepStillFollowsIt() {
        // The sitting person's head is above the lower part of the picture: never a candidate. Tapped, it is followed.
        val room = FarRoom()
        val headUp = doubleArrayOf(0.64 * room.w, 0.14 * room.h)
        val r = run(room, 6.0, knee = { 0.0 }, plates = { 0.0 }, tapAt = 2.0, tap = headUp)
        val b = r.views.last().second.box!!
        assertTrue("the box is on what was tapped: ${b.toList()}", headUp[0] in b[0]..b[2] && headUp[1] in b[1] - 10..b[3] + 10)
        assertTrue(r.views.last().second.seen)
        // The camera moves: the tap is forgotten with everything else.
        assertTrue(r.tracker.pinning)
    }
}
