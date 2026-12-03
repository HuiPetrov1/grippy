// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for what the TV is shown of a set: the weight's own height, each rep's numbers, the framing and
// the Bluetooth hand-over of the TV link. Not part of upstream.

package app.grippy.camera

import app.grippy.measure.Hand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A made-up set through the plates' counter and [LiveSet], the way [RepSession] does it: [up] is how far the plates
 * are lifted at a time (pixels of a 640-pixel-tall picture, the plate 100 pixels wide).
 */
internal class Played(val outs: List<LiveOut>, val heights: List<Pair<Int, Double>>, val reps: Map<Int, LiveRep>, val tired: List<FatigueState>, val summary: LiveSummary, val set: LiveSet, val counted: Int)

internal fun play(seconds: Double, up: (Double) -> Double): Played {
    val counter = PlateCounter(100.0)
    val live = LiveSet(0.75)
    val outs = ArrayList<LiveOut>()
    var n = 0
    var noise = 7L
    for (i in 0 until (seconds * FPS).toInt()) {
        val t = i / FPS
        noise = noise * 6364136223846793005L + 1442695040888963407L
        val y = up(t) + 0.15 * (((noise ushr 33) % 2001) - 1000) / 1000.0
        outs += live.height(t, (60 + y) / 640)
        counter.push(t, y)?.let { r -> n++; outs += live.counted(n, r.t, r.start) }
    }
    val (last, summary) = live.end(seconds)
    outs += last
    val heights = outs.filterIsInstance<LiveOut.Samples>().flatMap { s -> s.ms.indices.map { s.ms[it] to s.y[it] } }
    val reps = LinkedHashMap<Int, LiveRep>()
    for (o in outs) if (o is LiveOut.Rep) reps[o.rep.n] = o.rep
    return Played(outs, heights, reps, outs.filterIsInstance<LiveOut.Tired>().map { it.state }, summary, live, n)
}

/** [reps] lifts of [size] pixels: [up] seconds up, [hold] at the top, [down] seconds down, [rest] at the bottom. */
internal fun lifts(
    t: Double, reps: Int, size: Double, up: Double, down: Double, hold: Double = 0.0, rest: Double = 0.4, from: Double = 2.0,
    speed: (Int) -> Double = { 1.0 }, range: (Int) -> Double = { 1.0 }, stallAt: Int = -1,
): Double {
    var at = from
    for (k in 0 until reps) {
        val u = up / speed(k)
        val r = size * range(k)
        if (k == stallAt) {
            // Up to 45 % of the way, stuck there for 2 s, then back down without the top.
            val end = at + u * 0.5 + 2.0 + down + rest
            if (t < end) {
                val s = t - at
                return when {
                    s < 0 -> 0.0
                    s < u * 0.5 -> 0.45 * r * (0.5 - 0.5 * cos(PI * s / (u * 0.5)))
                    s < u * 0.5 + 2.0 -> 0.45 * r
                    s < u * 0.5 + 2.0 + down -> 0.45 * r * (0.5 + 0.5 * cos(PI * (s - u * 0.5 - 2.0) / down))
                    else -> 0.0
                }
            }
            at = end
            continue
        }
        val end = at + u + hold + down + rest
        if (t < end) {
            val s = t - at
            return when {
                s < 0 -> 0.0
                s < u -> r * (0.5 - 0.5 * cos(PI * s / u))
                s < u + hold -> r
                s < u + hold + down -> r * (0.5 + 0.5 * cos(PI * (s - u - hold) / down))
                else -> 0.0
            }
        }
        at = end
    }
    return 0.0
}

class UprightTests {
    @Test
    fun uprightByGravityMatchesTheCameraWhenTheScreenTurnsToo() {
        // Back camera, sensor at 90°: portrait (screen 0) → 90; the screen turned with the phone → the same answers.
        assertEquals(90, Upright.rotation(90, 0, false, 0f, 9.8f, 0f))
        assertEquals(0, Upright.rotation(0, 90, false, 9.8f, 0f, 0f))
        // The screen locked in portrait while the phone stands on its side: gravity decides.
        assertEquals(0, Upright.rotation(90, 0, false, 9.8f, 0f, 0f))
        assertEquals(180, Upright.rotation(90, 0, false, -9.8f, 0f, 0f))
        // Front camera, sensor at 270: portrait → 270; locked portrait, phone on its side → turns the other way.
        assertEquals(270, Upright.rotation(270, 0, true, 0f, 9.8f, 0f))
        assertEquals(0, Upright.rotation(270, 0, true, 9.8f, 0f, 0f))
        // Lying flat: the camera's own answer.
        assertEquals(90, Upright.rotation(90, 0, false, 0.5f, 0.3f, 9.8f))
        // Heights: rotation 90 has down along +x.
        assertEquals(1.0, Upright(90).height(0.0, 64), 1e-9)
        assertEquals(0.0, Upright(270).height(0.0, 64), 1e-9)
    }
}

class LiveRepTests {
    @Test
    fun eachRepsLiftAndLoweringAddUpToTheRep() {
        // 1 s up, 0.5 s at the top, 1.5 s down, 0.6 s at the bottom.
        val p = play(2.0 + 10 * 3.6 + 2.0) { t -> lifts(t, 10, 30.0, 1.0, 1.5, 0.5, 0.6) }
        assertEquals(10, p.reps.size)
        for (r in p.reps.values) {
            assertTrue("rep ${r.n} final", r.final)
            val up = r.up!!; val down = r.down!!
            // Lift: 15 % → 90 % of a 1 s cosine rise is 0.54 s; lowering: 90 % → 10 % of a 1.5 s cosine fall, 0.89 s.
            assertTrue("rep ${r.n} up $up", up in 400..800)
            assertTrue("rep ${r.n} down $down", down in 700..1150)
            assertTrue("rep ${r.n}: up $up + down $down ≤ dur ${r.dur}", up + down <= r.dur + 40)
            assertTrue("rep ${r.n} dur ${r.dur}", r.dur in 2000..3300)
            assertEquals("rep ${r.n} rom", 1.0, r.rom!!, 0.15)
            assertEquals("rep ${r.n} speed", 1.0, r.speed!!, 0.2)
        }
        assertEquals((1..10).toList(), p.reps.keys.toList())
        assertTrue(p.reps.values.zipWithNext().all { (a, b) -> b.ms > a.ms })
        val ref = p.set.reference!!
        assertTrue(ref.hi > ref.lo)
        assertNull("no hand seen: no centimetres", ref.cm)
        assertEquals(10, p.summary.reps.size)
    }

    @Test
    fun aSetThatSlowsDownShowsIt() {
        // 14 reps, each lift 6 % slower than the one before (the last ~1.8× as long as the first), the range the same.
        val p = play(2.0 + 14 * 4.5 + 2.0) { t -> lifts(t, 14, 30.0, 0.8, 1.0, 0.2, 0.6, speed = { k -> 1.0 / (1 + 0.06 * k) }) }
        assertTrue("reps ${p.reps.size}", p.reps.size >= 13)
        val speeds = p.reps.values.sortedBy { it.n }.map { it.speed!! }
        assertTrue("speeds $speeds", speeds.last() < 0.7 * speeds.take(3).average())
        val last = p.tired.last()
        assertTrue("slow ${last.slow}", last.slow > 0.3)
        assertTrue("zone ${last.zone}", last.zone.ordinal >= Zone.Slowing.ordinal)
        assertTrue("repsLeft ${last.repsLeft}", last.repsLeft != null && last.repsLeft!! <= 4)
    }

    @Test
    fun aLiftThatStallsIsNewsBeforeTheRepEnds() {
        // 8 good reps, then a lift that sticks part way up for 2 s and goes back down.
        val p = play(2.0 + 9 * 3.0 + 4.0) { t -> lifts(t, 9, 30.0, 0.8, 1.0, 0.2, 0.6, stallAt = 8) }
        assertTrue("reps ${p.reps.size}", p.reps.size >= 8)
        val goodEnd = p.reps.getValue(8).ms
        val stall = p.tired.firstOrNull { it.zone == Zone.Failing }
        assertTrue("states ${p.tired.map { it.ms to it.note }}", stall != null)
        // News while the weight is still stuck: after the 8th rep, within the 2 s it hangs there (lift ~0.4 s in).
        assertTrue("stall at ${stall!!.ms}, rep 8 done at $goodEnd", stall.ms > goodEnd && stall.ms < goodEnd + 600 + 400 + 2000)
        assertTrue("calm before it", p.tired.filter { it.ms <= goodEnd }.all { it.zone.ordinal <= Zone.Steady.ordinal })
        assertEquals("Taken to failure", p.summary.verdict)
    }

    @Test
    fun theHandsPalmIsARulerOnlyWhenSteady() {
        val steady = LiveSet(0.75)
        repeat(30) { steady.hands(listOf(SeenHand(hand(0.1)))) }
        val jumpy = LiveSet(0.75)
        repeat(30) { i -> jumpy.hands(listOf(SeenHand(hand(if (i % 2 == 0) 0.05 else 0.12)))) }
        // Without a reference neither has anything to send; with one, only the steady hand gives centimetres.
        assertEquals(0, steady.hands(emptyList()).size)
        assertEquals(10.0, steady.palmCm(0.1)!!, 1e-9)
        assertNull(jumpy.palmCm(0.1))
    }

    private fun hand(palm: Double): FloatArray = FloatArray(42) { i ->
        when (i) { 19 -> (0.5 - palm).toFloat(); else -> 0.5f }
    }
}

class LiveCropTests {
    @Test
    fun theCutHoldsStillWhileTheWeightMovesInsideIt() {
        val crop = LiveCrop(0.75)
        val group = doubleArrayOf(0.4, 0.45, 0.6, 0.8)
        var t = 0.0
        repeat(150) { crop.update(t, group, doubleArrayOf(0.5, 0.7), counting = true); t += 1 / 30.0 }
        val held = crop.cut
        // The box to frame is steady by construction (the plates' lowest, the hand's highest over a few seconds:
        // RepSession.frameBox); the weight bobs inside it, and the box wobbles a little.
        repeat(300) { i ->
            val bob = 0.05 * sin(i / 10.0)
            val wobble = 0.005 * sin(i / 3.0)
            crop.update(t, doubleArrayOf(0.4 + wobble, 0.45 + wobble, 0.6, 0.8 + wobble), doubleArrayOf(0.5, 0.7 + bob), counting = true)
            t += 1 / 30.0
        }
        assertEquals(held, crop.cut)
        // Portrait 3:4 in picture pixels, inside the picture.
        assertEquals(0.75, crop.cut.w * 0.75 / crop.cut.h, 1e-9)
        assertTrue(crop.cut.u >= 0 && crop.cut.v >= 0 && crop.cut.u + crop.cut.w <= 1 + 1e-9 && crop.cut.v + crop.cut.h <= 1 + 1e-9)
    }

    @Test
    fun theCutGlidesItNeverJumps() {
        val crop = LiveCrop(0.75)
        var t = 0.0
        var before = crop.cut
        var biggest = 0.0
        repeat(150) {
            crop.update(t, doubleArrayOf(0.1, 0.1, 0.3, 0.4), null, counting = false)
            biggest = maxOf(biggest, abs(crop.cut.cu - before.cu), abs(crop.cut.cv - before.cv))
            before = crop.cut
            t += 1 / 30.0
        }
        assertTrue("step $biggest", biggest < 0.03)
        assertTrue("arrived: ${crop.cut}", crop.cut.h < 0.8)
    }

    @Test
    fun uprightAndBufferAreEachOthersInverse() {
        for (r in listOf(0, 90, 180, 270)) {
            val (x, y) = LiveCrop.toBuffer(r, 0.2, 0.7)
            val (u, v) = LiveCrop.toUpright(r, x, y)
            assertEquals(0.2, u, 1e-12); assertEquals(0.7, v, 1e-12)
        }
    }
}

class TvHandoverTests {
    @Test
    fun theTvLinkAndTheSetsInfoCrossWhole() {
        val tv = CamCommand.Tv("https://fitboard.example.workers.dev", "w_0123456789abcdef0123456789abcdef")
        assertEquals(tv, CamCodec.decodeCommand(CamCodec.encode(tv)))
        val info = CamCommand.Info("Pronation", 2.5, Hand.Right, 3, 8, 5_000)
        assertEquals(info, CamCodec.decodeCommand(CamCodec.encode(info)))
        val none = CamCommand.Info("", null, null, 0, 8)
        assertEquals(none, CamCodec.decodeCommand(CamCodec.encode(none)))
        val a = CamPackets.Assembler()
        var whole: ByteArray? = null
        for (part in CamPackets.split(CamCodec.encode(tv), 20)) whole = a.accept(part) ?: whole
        assertEquals(tv, CamCodec.decodeCommand(whole!!))
    }

    @Test
    fun theOldCommandsAreUnchanged() {
        assertEquals(listOf(0x03, Hand.Left.ordinal), CamCodec.encode(CamCommand.Begin(Hand.Left)).map { it.toInt() })
        assertEquals(listOf(0x04), CamCodec.encode(CamCommand.End).map { it.toInt() })
        assertEquals(CamCommand.Wake(false, "Curl"), CamCodec.decodeCommand(CamCodec.encode(CamCommand.Wake(false, "Curl"))))
        assertEquals(5, CamLink.PROTOCOL)   // 4: the main phone can point at the weight (Pick); 5: and lock it (Lock, Weight)
        assertEquals(CamCommand.Lock(true), CamCodec.decodeCommand(CamCodec.encode(CamCommand.Lock(true))))
        assertEquals(CamCommand.Lock(false), CamCodec.decodeCommand(CamCodec.encode(CamCommand.Lock(false))))
        val weight = CamCodec.decodeEvent(CamCodec.encode(CamEvent.Weight(seen = true, locked = true, box = floatArrayOf(0.25f, 0.5f, 0.75f, 1f)))) as CamEvent.Weight
        assertTrue(weight.seen && weight.locked)
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f), weight.box!!.map { Math.round(it * 100) / 100f })
        val unseen = CamCodec.decodeEvent(CamCodec.encode(CamEvent.Weight(seen = false, locked = true, box = null))) as CamEvent.Weight
        assertTrue(!unseen.seen && unseen.locked && unseen.box == null)
        val pick = CamCommand.Pick(0.25f, 0.8f)
        val back = CamCodec.decodeCommand(CamCodec.encode(pick)) as CamCommand.Pick
        assertEquals(0.25f, back.u, 1e-4f)
        assertEquals(0.8f, back.v, 1e-4f)
        assertEquals(1f, (CamCodec.decodeCommand(CamCodec.encode(CamCommand.Pick(7f, -3f))) as CamCommand.Pick).u, 0f)
    }
}
