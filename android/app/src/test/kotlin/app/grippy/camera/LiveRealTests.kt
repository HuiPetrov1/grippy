// SPDX-License-Identifier: MPL-2.0
// Grippy: what the TV gets, checked against what went wrong in the first real session (2 Dec 2026): a reference
// taken from jiggles, the heights after the phone was moved, the cut running up to the head. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A rep of [size] px: 0.3 s up, 0.3 s down, then [rest] s still. */
private fun rep(s: Double, size: Double, rest: Double = 0.3): Double = when {
    s < 0 -> 0.0
    s < 0.3 -> size * (0.5 - 0.5 * cos(PI * s / 0.3))
    s < 0.6 -> size * (0.5 + 0.5 * cos(PI * (s - 0.3) / 0.3))
    else -> 0.0
}

/** Reps of the sizes given, one every 0.9 s from [from]. */
private fun series(t: Double, from: Double, sizes: List<Double>): Double {
    val k = ((t - from) / 0.9).toInt()
    if (t < from || k >= sizes.size) return 0.0
    return rep(t - from - k * 0.9, sizes[k])
}

class LiveReferenceTests {
    /** Heights (px of a 640-tall picture, up) through a counter and a [LiveSet]; [movedAt]: the camera moved then. */
    private fun run(seconds: Double, movedAt: Double = -1.0, up: (Double) -> Double): Pair<List<LiveOut>, LiveSummary> {
        val counter = PlateCounter(100.0)
        val live = LiveSet(0.75)
        val outs = ArrayList<LiveOut>()
        var n = 0
        var moved = false
        for (i in 0 until (seconds * FPS).toInt()) {
            val t = i / FPS
            if (!moved && movedAt >= 0 && t >= movedAt) { moved = true; outs += live.moved(); counter.rearm() }
            val y = up(t)
            outs += live.height(t, (100 + y) / 640)
            counter.push(t, y)?.let { r -> n++; outs += live.counted(n, r.t, r.start) }
        }
        val (last, summary) = live.end(seconds)
        outs += last
        return outs to summary
    }

    @Test
    fun aReferenceTakenFromSmallRepsIsTakenAgainFromTheRealOnes() {
        // The first real session's reference came from jiggles (0.7 % of the picture) and the real reps then had rom
        // 9–12. Here: 3 small reps first, then 9 of 45 px.
        val sizes = List(3) { 6.0 } + List(9) { 45.0 }
        val (outs, summary) = run(2.0 + sizes.size * 0.9 + 2.0) { t -> series(t, 2.0, sizes) }
        val refs = outs.filterIsInstance<LiveOut.Ref>().map { it.ref }
        assertEquals(2, refs.size)
        assertEquals(45.0 / 640, refs.last().hi - refs.last().lo, 0.15 * 45 / 640)
        // The real reps measured against it: rom about 1 (as sent last, and in the summary).
        val last = LinkedHashMap<Int, LiveRep>()
        for (o in outs) if (o is LiveOut.Rep) last[o.rep.n] = o.rep
        for (n in 6..12) assertEquals("rep $n", 1.0, last[n]!!.rom!!, 0.2)
        for (r in summary.reps.filter { it.n >= 6 }) assertEquals(1.0, r.rom!!, 0.2)
    }

    @Test
    fun afterTheCameraMovedTheReferenceComesFromTheNewPlace() {
        // 5 reps of 40 px; the phone is put down further away; 5 reps of 20 px (the same lifts, smaller in the picture).
        val sizes = List(5) { 40.0 }
        val after = List(5) { 20.0 }
        val (outs, summary) = run(18.0, movedAt = 7.5) { t -> if (t < 7.5) series(t, 2.0, sizes) else 30.0 + series(t, 10.0, after) }
        val refs = outs.filterIsInstance<LiveOut.Ref>().map { it.ref }
        assertEquals(2, refs.size)
        assertEquals(20.0 / 640, refs.last().hi - refs.last().lo, 0.2 * 20 / 640)
        assertEquals(10, summary.reps.size)
        // Each measured against its own place's reference.
        for (r in summary.reps) assertEquals("rep ${r.n}", 1.0, r.rom!!, 0.25)
    }
}

class LiveStreamTests {
    @Test
    fun theTvGetsOneSeriesOfHeightsOneAFrameInTimeOrder() {
        // The first real session's recording seemed to carry two interleaved series (0.034 and 0.100): those were two
        // sets (0188-1's first 50 s and the next set's), each one series, read together by their set clocks. Here: one
        // session, the hand model's answers in between, a camera turn half way: still one series.
        val room = Room()
        val session = RepSession(0.75f)
        var t = 0.0
        session.begin(0.0)
        val ms = ArrayList<Int>()
        var frames = 0
        while (t < 8.0) {
            val g = room.frame(Room.Pose(up = 10 * (1 - cos(2 * PI * t / 0.9)) / 2, hand = 20 * sin(t)))
            val out = session.picture(t, g, smallOf(g, 4), g.width / 4, g.height / 4, 4.0, 90)
            for (o in out.live) if (o is LiveOut.Samples) ms += o.ms.toList()
            if (frames % 10 == 0) for (o in session.hands(t, emptyList()).live) if (o is LiveOut.Samples) ms += o.ms.toList()
            frames++
            t += 1 / FPS
        }
        assertTrue(ms.size > 0.9 * frames)
        assertTrue("at most one a frame", ms.size <= frames)
        assertTrue("in time order", ms.zipWithNext().all { (a, b) -> b > a })
    }
}

class LiveCropRealTests {
    @Test
    fun whileCountingTheCutHoldsOnlyTheHandAndTheWeightAndStaysStill() {
        // The plates hang 40 px above the floor and bob 5 % of the picture (below the black trousers' hem: see
        // PlateTrackerRealTests.hanging); the hand holds the strap above them
        // (Room: the hand at 0.66 h − hand, the head at 0.36 h). The cut must run from just under the plates to just
        // above the hand, not up to the head, and must not pump with each rep.
        val room = Room()
        val session = RepSession(0.75f)
        val crop = LiveCrop(0.75)
        var t = 0.0
        session.begin(0.0)
        val cuts = ArrayList<Pair<Double, Cut>>()
        var out: RepSession.Output? = null
        while (t < 14.0) {
            val k = ((t - 2.0) / 0.55).toInt()
            val s = t - 2.0 - k * 0.55
            val up = if (t < 2.0) 0.0 else 0.05 * 640 * (if (s < 0.3) 0.5 - 0.5 * cos(PI * s / 0.3) else 0.5 + 0.5 * cos(PI * (s - 0.3) / 0.25))
            val g = room.frame(Room.Pose(up = 40 + up, hand = 40 + up))
            out = session.picture(t, g, smallOf(g, 4), g.width / 4, g.height / 4, 4.0, 90)
            val frame = session.frameBox()
            val weight = session.weightBox()?.let {
                LiveCrop.toUpright(90, 0.5 * (it[0] + it[2]) / WeightTuning.FLOW_W, 0.5 * (it[1] + it[3]) / WeightTuning.FLOW_H)
            }?.let { doubleArrayOf(it.first, it.second) }
            cuts += t to crop.update(t, LiveCrop.group(frame, session.weightBox(), 90), weight, counting = true)
            t += 1 / FPS
        }
        assertTrue(out!!.count >= 18)
        val box = LiveCrop.group(session.frameBox(), session.weightBox(), 90)
        assertNotNull(box)
        box!!
        val plateBottom = (room.plateTop(40.0) + 0.055 * 640 / 2 + 0.02 * 640) / 640
        val handTop = (0.66 * 640 - 40 - 0.05 * 640 - 0.03 * 640) / 640
        assertTrue("bottom ${box[3]} vs plates' $plateBottom", box[3] in plateBottom..plateBottom + 0.08)
        assertTrue("top ${box[1]} vs hand's $handTop", box[1] in handTop - 0.08..handTop + 0.02)
        // Not up to the head (its chin at 0.42 h).
        val cut = cuts.last().second
        assertTrue("cut ${cut}", cut.v > 0.3 && cut.v + cut.h >= plateBottom)
        // Still for the last 5 s of reps.
        val late = cuts.filter { it.first > 9.0 }.map { it.second }.toSet()
        assertEquals(1, late.size)
    }

    @Test
    fun theHandIsFoundByWhatMovesWithThePlates() {
        // A small picture: still background with texture, a still body behind, the plates and a hand 12 cells above them
        // moving up and down together, the strap between them unchanged along its length.
        val sw = 60; val sh = 80
        val reach = HandReach()
        var top: Double? = null
        for (i in 0 until 150) {
            val t = i / FPS
            val up = (6 * (1 - cos(2 * PI * t / 0.55)) / 2).toInt()
            val small = FloatArray(sw * sh) { k -> (150 + 20 * sin(k * 0.7)).toFloat() }
            for (y in 20 until 70) for (x in 15 until 45) small[y * sw + x] = 90f                  // the body
            for (y in 0 until sh) for (x in 0 until sw) {
                val py = y + up
                if (py in 60..64 && x in 25..35) small[y * sw + x] = 25f                          // the plates
                if (py in 46..49 && x in 27..33) small[y * sw + x] = 200f                         // the hand
                if (py in 50..59 && x == 30) small[y * sw + x] = 40f                              // the strap
            }
            val found = doubleArrayOf(25.0 * 8, 60.0 * 8, 36.0 * 8, 65.0 * 8)
            val now = doubleArrayOf(found[0], found[1] - up * 8, found[2], found[3] - up * 8)
            top = reach.push(t, small, sw, sh, 8.0, found, now) ?: top
        }
        assertNotNull(top)
        // The hand reaches up to row 46 − 6 = 40 at the top of a rep.
        assertEquals(40.0 * 8, top!!, 2.5 * 8)
    }
}
