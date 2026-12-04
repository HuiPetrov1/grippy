// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for finding the weight's plates, following them and counting their lifts (PlateTracker.kt). The
// made-up room is the first real set's (2 Dec 2026), the same as the bench's (.lab/plate/scene.py), drawn here in
// plain Kotlin. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The room of the first real set, upright, [w] × [h] pixels: a wall, a bed with a dark edge, a light floor; a person
 * sitting on the bed in black trousers and white socks; a block and a gripper on the floor; small black plates on
 * the floor between the feet, partly cut off by the picture's bottom edge, a strap from them to the hand. Whatever
 * the test says moves: the plates' lift ([Pose.up], pixels), the hand (far more), the body, the camera.
 */
internal class Room(val w: Int = 480, val h: Int = 640, seed: Int = 1, val plateW: Double = 0.19, val plateH: Double = 0.055, val cut: Double = 0.012) {
    class Pose(
        val up: Double = 0.0, val hand: Double = 0.0, val sway: Double = 0.0, val shakeX: Double = 0.0, val shakeY: Double = 0.0,
        val gain: Double = 1.0, val plate: Boolean = true, val swing: Double = 0.0, val others: Boolean = true,
        /** 0 lying flat … 1 tipped well up (a single plate on a strap through its hole tips as it is lifted). */
        val tip: Double = 0.0,
        /** The dark laptop on the bed (in the lower part of the picture, where plates may hang: a candidate). */
        val laptop: Boolean = true,
    )

    private var noise = seed.toLong() * 6364136223846793005L + 1442695040888963407L
    private val px = FloatArray(w * h)

    private fun random(): Double {
        noise = noise * 6364136223846793005L + 1442695040888963407L
        return ((noise ushr 11) and 0xFFFFF).toDouble() / 0xFFFFF.toDouble() * 2 - 1
    }

    private fun cover(lo: Int, a: Double, b: Double): Double = (min(b, lo + 1.0) - max(a, lo.toDouble())).coerceIn(0.0, 1.0)

    /** A filled rectangle, edges anti-aliased. */
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double, v: Double) {
        val xa = max(0, x0.toInt()); val xb = min(w - 1, x1.toInt()); val ya = max(0, y0.toInt()); val yb = min(h - 1, y1.toInt())
        for (y in ya..yb) {
            val cy = cover(y, y0, y1)
            if (cy <= 0) continue
            for (x in xa..xb) {
                val c = cover(x, x0, x1) * cy
                if (c > 0) { val i = y * w + x; px[i] = (px[i] * (1 - c) + v * c).toFloat() }
            }
        }
    }

    /** A filled ellipse, edges anti-aliased by 4 × 4 samples. */
    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double, v: Double) {
        val xa = max(0, (cx - rx).toInt() - 1); val xb = min(w - 1, (cx + rx).toInt() + 1)
        val ya = max(0, (cy - ry).toInt() - 1); val yb = min(h - 1, (cy + ry).toInt() + 1)
        for (y in ya..yb) for (x in xa..xb) {
            var inside = 0
            for (j in 0 until 4) for (i in 0 until 4) {
                val dx = (x + (i + 0.5) / 4 - cx) / rx; val dy = (y + (j + 0.5) / 4 - cy) / ry
                if (dx * dx + dy * dy <= 1) inside++
            }
            if (inside > 0) { val c = inside / 16.0; val k = y * w + x; px[k] = (px[k] * (1 - c) + v * c).toFloat() }
        }
    }

    /** One frame. */
    fun frame(p: Pose, grain: Double = 4.0): ArrayGrey {
        val sx = p.shakeX; val sy = p.shakeY
        fun X(f: Double) = f * w + sx
        fun Y(f: Double) = f * h + sy
        for (y in 0 until h) {
            val v = when {
                y < Y(0.62) -> 150.0
                y < Y(0.855) -> 200.0
                y < Y(0.865) -> 70.0
                y < Y(0.915) -> 172.0
                else -> 188.0
            }
            for (x in 0 until w) px[y * w + x] = v.toFloat()
        }
        // The painting: a texture that moves with the camera.
        for (y in max(0, Y(0.22).toInt()) until min(h, Y(0.40).toInt())) for (x in max(0, X(0.43).toInt()) until w) {
            px[y * w + x] = (175 + 25 * sin((x - sx) / (9.0 * w / 960)) * cos((y - sy) / (13.0 * h / 1280))).toFloat()
        }
        if (p.laptop) rect(X(0.1), Y(0.53), X(0.3), Y(0.66), 85.0)                   // a laptop
        // The person: shirt, head, trousers, socks.
        val bx = p.sway
        rect(X(0.56) + bx, Y(0.42) + 0.3 * bx, X(0.88) + bx, Y(0.63), 205.0)
        ellipse(X(0.72) + bx, Y(0.36) + 0.5 * bx, 0.07 * w, 0.06 * h, 60.0)
        for (lx in doubleArrayOf(0.6, 0.9)) {
            rect(X(lx - 0.05), Y(0.6), X(lx + 0.05), Y(0.86), 32.0)
            rect(X(lx - 0.045), Y(0.86), X(lx + 0.045), Y(0.985), 215.0)
            rect(X(lx - 0.045), Y(0.88), X(lx + 0.045), Y(0.89), 70.0)
        }
        // Things on the floor: a block, a handle, a gripper.
        if (p.others) {
            rect(X(0.36), Y(0.955), X(0.46), Y(1.0) + 2, 72.0)
            rect(X(0.33), Y(0.925), X(0.42), Y(0.945), 88.0)
            for (k in 0 until 2) rect(X(0.08 + 0.06 * k), Y(0.935), X(0.12 + 0.06 * k), Y(0.99), 55.0)
        }
        // The plates: a stack seen from a little above (a side band under a top face), a white label on top.
        val pw = plateW * w; val ph = plateH * h * (1 + 1.5 * p.tip); val side = 0.02 * h * (1 - 0.7 * p.tip)
        val pcx = X(0.66) + p.swing
        val top = (if (p.plate) Y(1 + cut) - (ph / 2 + side) else Y(1.3)) - p.up
        ellipse(pcx, top + side, pw / 2, ph / 2, 20.0)
        rect(pcx - pw / 2, top, pcx + pw / 2, top + side, 20.0)
        ellipse(pcx, top, pw / 2, ph / 2, 34.0)
        rect(pcx - 0.05 * pw, top - 0.05 * ph, pcx + 0.25 * pw, top + 0.25 * ph, 225.0)
        // The hand, far above, and the strap down to the plates.
        val hx = X(0.66) + 0.3 * bx; val hy = Y(0.66) - p.hand + 0.2 * bx
        rect(min(hx, pcx) - 0.004 * w, hy, max(hx, pcx) + 0.004 * w, top, 55.0)
        ellipse(hx, hy, 0.042 * w, 0.025 * h, 165.0)
        rect(hx, hy - 0.03 * h, X(0.82) + bx, hy + 0.02 * h, 160.0)
        val out = ByteArray(w * h)
        for (i in 0 until w * h) out[i] = (px[i] * p.gain + grain * random() * 1.7).coerceIn(0.0, 255.0).toInt().toByte()
        return ArrayGrey(w, h, out)
    }

    /** True upright y of the plates' top face at rest + lift, for checking heights. */
    fun plateTop(up: Double): Double = (1 + cut) * h - (plateH * h / 2 + 0.02 * h) - up
}

/** The small picture the activity makes for finding: block means of [block] × [block] pixels. */
internal fun smallOf(g: ArrayGrey, block: Int): FloatArray {
    val sw = g.width / block; val sh = g.height / block
    val out = FloatArray(sw * sh)
    for (y in 0 until sh * block) for (x in 0 until sw * block) out[(y / block) * sw + x / block] += g.at(x, y).toFloat()
    val n = (block * block).toFloat()
    for (i in out.indices) out[i] /= n
    return out
}

/** A set: [reps] lifts of [size] pixels (lift [up] s, [hold] at the top, [down] s down, [rest] s on the floor), from [from] s. */
internal class Lifts(val reps: Int, val size: Double, val up: Double = 0.45, val hold: Double = 0.1, val down: Double = 0.6, val rest: Double = 0.6, val from: Double = 3.0) {
    val period: Double get() = up + hold + down + rest
    val end: Double get() = from + reps * period
    /** When each lift is at its top (the middle of the hold). */
    val tops: List<Double> get() = (0 until reps).map { from + it * period + up + hold / 2 }

    fun at(t: Double, size: (Int) -> Double = { this.size }): Double {
        if (t < from || t >= end) return 0.0
        val k = ((t - from) / period).toInt()
        val s = t - from - k * period
        val a = size(k)
        return when {
            s < up -> a * (0.5 - 0.5 * cos(PI * s / up))
            s < up + hold -> a
            s < up + hold + down -> a * (0.5 + 0.5 * cos(PI * (s - up - hold) / down))
            else -> 0.0
        }
    }
}

internal class Run(val counts: List<Double>, val views: List<Pair<Double, PlateView>>, val tracker: PlateTracker, val msPerFrame: Double = 0.0, val samplesPerFrame: Long = 0)

internal fun runRoom(room: Room, seconds: Double, begin: Double = 2.0, block: Int = 4, pose: (Double) -> Room.Pose): Run {
    val tracker = PlateTracker()
    val counts = ArrayList<Double>()
    val views = ArrayList<Pair<Double, PlateView>>()
    var began = false
    var nanos = 0L
    var costs = 0L
    val n = (seconds * FPS).toInt()
    for (i in 0 until n) {
        val t = i / FPS
        if (!began && t >= begin) { tracker.begin(); began = true }
        val g = room.frame(pose(t))
        val small = smallOf(g, block)
        val start = System.nanoTime()
        val v = tracker.push(t, g, small, g.width / block, g.height / block, block.toDouble())
        nanos += System.nanoTime() - start
        costs += tracker.lastCost
        repeat(v.reps.size) { counts += t }
        views += t to v
    }
    return Run(counts, views, tracker, nanos / 1e6 / n, costs / n)
}

/** A shake like a phone standing on the floor: a slow wander of a pixel or two. */
internal fun shake(t: Double, size: Double): Pair<Double, Double> =
    size * (0.6 * sin(2 * PI * t / 1.3) + 0.4 * sin(2 * PI * t / 0.37 + 1)) to size * (0.6 * sin(2 * PI * t / 1.7 + 2) + 0.4 * sin(2 * PI * t / 0.43))

class PlateTrackerTests {
    /** The first real set: plates lifted 1.5 % of the picture, the hand three times that, the body swaying. */
    private fun realSet(lifts: Lifts, shakePx: Double = 0.8, room: Room = Room()) = runRoom(room, lifts.end + 2.0) { t ->
        val up = lifts.at(t)
        val (sx, sy) = shake(t, shakePx)
        Room.Pose(up = up, hand = 3 * up + 4 * sin(2 * PI * t / 0.9), sway = 12 * sin(2 * PI * t / 3.3), shakeX = sx, shakeY = sy,
            gain = 1 + 0.03 * sin(2 * PI * t / 2.7))
    }

    @Test
    fun thePlatesAreFoundBeforeAnythingMoves() {
        val room = Room()
        val run = runRoom(room, 1.5) { Room.Pose() }
        val v = run.views.last().second
        assertTrue("seen", v.seen)
        val b = v.box!!
        // On the plates (centre 0.66 of the width, at the bottom), not the block, the gripper or a trouser leg.
        assertEquals(0.66 * room.w, 0.5 * (b[0] + b[2]), 0.04 * room.w)
        assertTrue("bottom ${b.toList()}", b[3] > 0.93 * room.h)
        assertEquals(0, v.count)
    }

    @Test
    fun aSmallLiftIsCountedRepByRepAtTheTop() {
        // 640 px tall: 1.5 % is 9.6 px a rep.
        val lifts = Lifts(20, 0.015 * 640)
        val run = realSet(lifts)
        assertEquals(20, run.counts.size)
        // Lifts this small (a tenth of the plates' width) are reps once there is a rhythm of them: the first three
        // together soon after the third's top (second real session: a knee shifting as much, twice, was "two reps").
        // From then on each rep once, soon after its top: never before it, never a burst.
        for ((k, top) in lifts.tops.withIndex()) {
            val late = run.counts[k] - (if (k < 2) lifts.tops[2] else top)
            assertTrue("rep ${k + 1} counted ${"%.2f".format(late)} s after its top", late in 0.0..0.5)
        }
        assertTrue(run.counts.drop(2).zipWithNext().all { (a, b) -> b - a > 0.8 * lifts.period })
    }

    @Test
    fun inTheNextSetSmallLiftsCountFromTheFirst() {
        // The same plates, not moved, a second set: they have lifted in a rhythm before, so each rep counts at its top.
        val room = Room()
        val first = Lifts(6, 0.015 * 640)
        val second = Lifts(6, 0.015 * 640, from = first.end + 8.0)
        val tracker = PlateTracker()
        val counts = ArrayList<Double>()
        for (i in 0 until ((second.end + 2.0) * FPS).toInt()) {
            val t = i / FPS
            if (i == (2.0 * FPS).toInt()) tracker.begin()
            if (i == ((first.end + 3.0) * FPS).toInt()) tracker.end()
            if (i == ((first.end + 6.0) * FPS).toInt()) { tracker.begin(); counts.clear() }
            val up = first.at(t) + second.at(t)
            val (sx, sy) = shake(t, 0.8)
            val g = room.frame(Room.Pose(up = up, hand = 3 * up, shakeX = sx, shakeY = sy))
            val v = tracker.push(t, g, smallOf(g, 4), g.width / 4, g.height / 4, 4.0)
            repeat(v.reps.size) { counts += t }
        }
        assertEquals(6, counts.size)
        for ((k, top) in second.tops.withIndex()) assertTrue("rep ${k + 1} at ${counts[k]}, top $top", counts[k] - top in 0.0..0.5)
    }

    @Test
    fun theHeightIsTheWeightsOwnSmoothAndWithoutDrift() {
        val room = Room()
        val lifts = Lifts(15, 0.02 * 640)
        val run = realSet(lifts, room = room)
        // Against the plates' real height (the camera's shake is not the weight's), after a constant offset.
        val diffs = ArrayList<Double>()
        for ((t, v) in run.views) {
            val hgt = v.height ?: continue
            if (t < 1.0) continue
            diffs += hgt * room.h - (room.h - room.plateTop(lifts.at(t)))
        }
        val mean = diffs.average()
        val rms = sqrt(diffs.sumOf { (it - mean) * (it - mean) } / diffs.size)
        assertTrue("rms ${"%.2f".format(rms)} px", rms < 1.2)
        // No drift: the start and the end agree.
        val early = diffs.take(60).average(); val late = diffs.takeLast(60).average()
        assertTrue("drift ${"%.2f".format(late - early)} px", abs(late - early) < 0.8)
    }

    @Test
    fun aWobblingHoldAtTheTopIsOneRep() {
        val lifts = Lifts(10, 12.0, hold = 0.8)
        val run = runRoom(Room(), lifts.end + 2.0) { t ->
            val k = ((t - lifts.from) / lifts.period).toInt()
            val s = t - lifts.from - k * lifts.period
            // At the top: a dip of a quarter of the rise and back up, twice.
            val wobble = if (t >= lifts.from && s in lifts.up..lifts.up + lifts.hold) -3.0 * abs(sin(2 * PI * (s - lifts.up) / 0.4)) else 0.0
            val up = lifts.at(t) + wobble
            Room.Pose(up = up, hand = 3 * up)
        }
        assertEquals(10, run.counts.size)
    }

    @Test
    fun aShakingPhoneMovesNothing() {
        // The plates stay on the floor; the camera wobbles by 3 pixels, the body and the hand move.
        val run = runRoom(Room(), 20.0) { t ->
            val (sx, sy) = shake(t, 3.0)
            Room.Pose(hand = 20 * sin(2 * PI * t / 1.5), sway = 25 * sin(2 * PI * t / 3.3), shakeX = sx, shakeY = sy)
        }
        assertEquals(0, run.counts.size)
        assertTrue(run.views.last().second.seen)
    }

    @Test
    fun withoutThePlatesInThePictureNothingIsCounted() {
        // The plates out of view; the arm goes up and down like reps all the same.
        val lifts = Lifts(15, 10.0)
        val run = runRoom(Room(), lifts.end + 2.0) { t -> Room.Pose(plate = false, hand = 3 * lifts.at(t), sway = 10 * sin(2 * PI * t / 3.3)) }
        assertEquals(0, run.counts.size)
        // Nothing else plate-like there either: nothing is taken for the weight. (A dark laptop on the bed would be: the
        // plates may hang anywhere in the lower part of the picture, so a dark block there is a candidate until something
        // lifts; it is never counted, as it never goes up and down.)
        val none = runRoom(Room(), 8.0) { t -> Room.Pose(plate = false, others = false, laptop = false, hand = 3 * lifts.at(t)) }
        assertEquals(0, none.counts.size)
        assertFalse(none.views.last().second.seen)
    }

    @Test
    fun aPlateThatTipsAsItIsLiftedIsStillCountedAndComesBackToTheFloor() {
        val lifts = Lifts(12, 0.02 * 640)
        val run = runRoom(Room(), lifts.end + 2.0) { t ->
            val up = lifts.at(t)
            Room.Pose(up = up, hand = 3 * up, tip = (up / (0.5 * lifts.size)).coerceAtMost(1.0))
        }
        assertEquals(12, run.counts.size)
        // Back on the floor it is where it was: no drift from following its changed look.
        val rest = run.views.filter { (t, _) -> t in 1.0..2.5 }.mapNotNull { it.second.height }.average()
        val after = run.views.filter { (t, _) -> t > lifts.end + 0.8 }.mapNotNull { it.second.height }.average()
        assertEquals(rest * 640, after * 640, 0.5)
    }

    @Test
    fun fastSmallRepsAreAllCounted() {
        val lifts = Lifts(30, 0.012 * 640, up = 0.25, hold = 0.0, down = 0.3, rest = 0.1)
        val run = realSet(lifts)
        assertEquals(30, run.counts.size)
    }

    @Test
    fun theFullResolutionPictureToo() {
        // The camera's real 960 × 1280: a rep of 1.5 % is 19 px; a short set.
        val room = Room(960, 1280)
        val lifts = Lifts(6, 0.015 * 1280)
        val run = runRoom(room, lifts.end + 1.5, block = 8) { t ->
            val up = lifts.at(t)
            Room.Pose(up = up, hand = 3 * up, sway = 20 * sin(2 * PI * t / 3.3))
        }
        assertEquals(6, run.counts.size)
        val v = run.views.last().second
        assertTrue(v.seen)
        // What following costs (the small picture is made while the frame is read anyway, see CameraActivity.shrink).
        println(String.format(java.util.Locale.US, "960×1280: %.2f ms a frame on this JVM, %d patch samples compared a frame", run.msPerFrame, run.samplesPerFrame))
    }

    @Test
    fun aCounterCountsAtTheTurnOnceAndNeedsTheWayDown() {
        val c = PlateCounter(100.0)
        var t = 0.0
        val counted = ArrayList<Double>()
        fun go(y: Double) { c.push(t, y)?.let { counted += t }; t += 1 / 30.0 }
        repeat(30) { go(0.0) }
        // Up 10 px in 0.5 s, then a dip of 4 px and up again (not down far enough for a second rep), then down.
        for (i in 1..15) go(10.0 * i / 15)
        repeat(5) { go(10.0 - 4.0 * it / 4) }
        repeat(5) { go(6.0 + 4.0 * it / 4) }
        for (i in 1..15) go(10.0 - 10.0 * i / 15)
        repeat(30) { go(0.0) }
        assertEquals(1, counted.size)
        // Counted on the first way down by 30 % of the rise (3 px): the 4th frame down.
        assertTrue(counted[0] < 2.0)
        assertEquals(1, c.reps.size)
        assertNull(PlateCounter(100.0).reps.firstOrNull())
        assertFalse(c.reps[0].rise < 9.5)
    }
}

class RepSessionTests {
    private fun feed(session: RepSession, room: Room, t: Double, pose: Room.Pose): RepSession.Output {
        val g = room.frame(pose)
        return session.picture(t, g, smallOf(g, 4), g.width / 4, g.height / 4, 4.0, 90)
    }

    @Test
    fun theWeightIsFoundBeforeTheSetAndOneCountGoesEverywhere() {
        val room = Room()
        val session = RepSession(0.75f)
        val lifts = Lifts(12, 10.0, from = 4.0)
        var t = 0.0
        var before: RepSession.Output? = null
        var began = false
        val marks = ArrayList<RepMark>()
        val outs = ArrayList<LiveOut>()
        var counts = 0
        while (t < lifts.end + 2.0) {
            if (!began && t >= 2.0) { session.begin(t); began = true }
            val up = lifts.at(t)
            val out = feed(session, room, t, Room.Pose(up = up, hand = 3 * up, sway = 10 * sin(2 * PI * t / 3.3)))
            if (!began) before = out
            marks += out.newReps
            outs += out.live
            counts = out.count
            t += 1 / FPS
        }
        // Aiming: before the set the weight is found and marked, nothing to do.
        val aim = before!!
        assertTrue(aim.seen)
        // Seen, and nothing locked: the mark is a guess, and the screens say that one tap settles it.
        assertEquals(RepSession.GUESS_NOTE, aim.hint)
        assertEquals(Tracking.Weight, aim.tracking)
        assertTrue(aim.weight!![3] > 0.93)
        // One count: the main phone's reps, the count the TV shows and the reps measured are the same twelve.
        val summary = session.end()
        val (last, live) = session.liveEnd!!
        outs += last
        assertEquals(12, marks.size)
        assertEquals(12, counts)
        assertEquals(12, summary.reps.size)
        assertEquals((1..12).toList(), live.reps.map { it.n })
        val measured = outs.filterIsInstance<LiveOut.Rep>().map { it.rep }
        assertEquals((1..12).toSet(), measured.map { it.n }.toSet())
        assertTrue(live.reps.all { it.up != null && it.rom != null })
        assertEquals(Tracking.Weight, summary.tracking)
        // The heights the TV draws: the weight's own, one per frame while it is seen.
        val heights = outs.filterIsInstance<LiveOut.Samples>().sumOf { it.ms.size }
        assertTrue("heights $heights", heights > 0.95 * (lifts.end + 2.0 - 2.0) * FPS)
    }

    @Test
    fun withoutTheWeightNothingIsCountedAndThePersonIsTold() {
        val room = Room()
        val session = RepSession(0.75f)
        val lifts = Lifts(10, 10.0)
        var t = 0.0
        var out: RepSession.Output? = null
        session.begin(0.0)
        while (t < lifts.end + 1.0) {
            // Nothing else plate-like on the floor either (a dark block there would be marked as the weight until
            // something lifts: see the report; it is never counted, as it never goes up and down).
            out = feed(session, room, t, Room.Pose(plate = false, others = false, laptop = false, hand = 3 * lifts.at(t), sway = 15 * sin(2 * PI * t / 3.3)))
            t += 1 / FPS
        }
        assertEquals(0, out!!.count)
        assertFalse(out.seen)
        assertEquals(Tracking.None, out.tracking)
        assertEquals(RepSession.HINT, out.hint)
        assertEquals(0, session.end().reps.size)
    }

    @Test
    fun nothingIsCountedBeforeBegin() {
        val room = Room()
        val session = RepSession(0.75f)
        val lifts = Lifts(6, 10.0, from = 1.0)
        var t = 0.0
        var out: RepSession.Output? = null
        while (t < lifts.end) { val up = lifts.at(t); out = feed(session, room, t, Room.Pose(up = up, hand = 3 * up)); t += 1 / FPS }
        assertEquals(0, out!!.count)
        assertEquals(0, session.reps.size)
        assertTrue(out.seen)
    }
}

class BufferGreyTests {
    @Test
    fun theBufferReadsUprightForEveryTurn() {
        // A 4 × 3 RGBA buffer whose pixels are numbered; turned, each upright pixel is the right one.
        val bw = 4; val bh = 3
        val buf = java.nio.ByteBuffer.allocate(bw * bh * 4)
        for (i in 0 until bw * bh) { buf.put((i * 10).toByte()); buf.put((i * 10).toByte()); buf.put((i * 10).toByte()); buf.put(-1) }
        fun value(bx: Int, by: Int) = ((by * bw + bx) * 10 * 256) shr 8
        for (r in listOf(0, 90, 180, 270)) {
            val g = BufferGrey(buf, bw, bh, bw * 4, 4, r)
            for (y in 0 until g.height) for (x in 0 until g.width) {
                val (u, v) = (x + 0.5) / g.width to (y + 0.5) / g.height
                val (fx, fy) = LiveCrop.toBuffer(r, u, v)
                assertEquals("turn $r at $x,$y", value((fx * bw).toInt(), (fy * bh).toInt()), g.at(x, y))
            }
            val cells = FloatArray(bw * bh) { it.toFloat() }
            val up = BufferGrey.upright(cells, bw, bh, r)
            for (y in 0 until g.height) for (x in 0 until g.width) {
                assertEquals(g.at(x, y).toFloat(), up[y * g.width + x] * 10 * 256 / 256, 1e-3f)
            }
        }
    }
}
