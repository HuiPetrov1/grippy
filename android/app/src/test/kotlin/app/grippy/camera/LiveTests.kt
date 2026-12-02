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

/** The made-up scene of [WeightCounterTests] (buffer of a phone standing upright: up is the buffer's +x). */
private val SCENE_UPRIGHT = Upright(270)

/** A made-up set through the counter and [LiveSet], the way [RepSession] does it. */
internal class Played(val outs: List<LiveOut>, val heights: List<Pair<Int, Double>>, val reps: Map<Int, LiveRep>, val tired: List<FatigueState>, val summary: LiveSummary, val set: LiveSet)

internal fun play(seconds: Double, up: Upright = SCENE_UPRIGHT, picture: (Double, Scene) -> ByteArray): Played {
    val scene = Scene(3)
    val counter = RepCounter(0.75, up.verticalIsX)
    counter.begin()
    val live = LiveSet(up, 0.75)
    val still = ByteArray(RepTuning.GRID_DIM) { 100 }
    val outs = ArrayList<LiveOut>()
    var seen = 0
    for (i in 0 until (seconds * FPS).toInt()) {
        val t = i / FPS
        counter.pushPicture(t, still)
        counter.pushFlow(t, picture(t, scene))
        outs += live.frame(t, counter.flowSpeeds, counter.weightTiles(), counter.weightLocked)
        while (seen < counter.weightReps.size) {
            val r = counter.weightReps[seen]
            seen++
            outs += live.counted(seen, r.t, r.active, (r.dur * 1000).toInt(), true)
        }
    }
    val (last, summary) = live.end(seconds)
    outs += last
    val heights = outs.filterIsInstance<LiveOut.Samples>().flatMap { s -> s.ms.indices.map { s.ms[it] to s.y[it] } }
    val reps = LinkedHashMap<Int, LiveRep>()
    for (o in outs) if (o is LiveOut.Rep) reps[o.rep.n] = o.rep
    return Played(outs, heights, reps, outs.filterIsInstance<LiveOut.Tired>().map { it.state }, summary, live)
}

/** [reps] lifts of [size] cells: [up] seconds up, [hold] at the top, [down] seconds down, [rest] at the bottom. */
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

class WeightHeightTests {
    @Test
    fun theWeightsHeightFollowsTheLiftsInPlaceAndSize() {
        // 12 lifts of 3 cells: 0.8 s up, 0.3 s at the top, 1 s down, 0.5 s at the bottom.
        val p = play(2.0 + 12 * 2.6 + 2.0) { t, s -> s.frame(lifts(t, 12, 3.0, 0.8, 1.0, 0.3, 0.5)) }
        assertEquals(12, p.reps.size)
        assertTrue("heights sent: ${p.heights.size}", p.heights.size > 600)
        // The plate starts at buffer x 18.6–20 of 64 and up is +x: its height is about 0.3 of the picture.
        val ys = p.heights.map { it.second }.sorted()
        val lo = ys[ys.size / 20]
        val hi = ys[ys.size * 19 / 20]
        assertTrue("bottom $lo", lo in 0.2..0.45)
        // 3 cells of 64 is 0.047 of the picture; tile flow under-reads a little, never wildly.
        assertTrue("range ${hi - lo}", hi - lo in 0.025..0.07)
        // Heights from before the counter was sure (the first 3 lifts) are there too, oldest first.
        assertTrue("first height at ${p.heights.first().first}", p.heights.first().first < 3_000)
        assertTrue(p.heights.zipWithNext().all { (a, b) -> b.first > a.first })
    }

    @Test
    fun theArmAboveTheWeightIsNotFollowed() {
        // Something bright (an arm) high above the plate moves with it: the box stays on the plate.
        val p = play(2.0 + 12 * 2.2 + 2.0) { t, s ->
            val lift = lifts(t, 12, 2.0, 0.7, 0.9, 0.2, 0.4)
            s.frame(lift, arm = 44.0 + lift, armSide = 21.0)
        }
        assertTrue("reps ${p.reps.size}", p.reps.size >= 10)
        val box = p.set.height.bufferBox()
        assertTrue("following", box != null)
        // The plate is at buffer x 18.6–20 (+ lift); the arm at 44–58.
        assertTrue("box x ${box!![0]}–${box[2]}", box[0] < 30)
    }

    @Test
    fun nothingIsFollowedOnceTheWeightIsPutDown() {
        val end = 2.0 + 20 * 1.0
        val p = play(end + 8.0) { t, s ->
            val down = if (t > end) -9.0 * minOf(1.0, t - end) else 0.0
            val lift = if (t in 2.0..end) 1.0 * (0.5 - 0.5 * cos(2 * PI * (t - 2.0))) else 0.0
            s.frame(lift + down)
        }
        assertTrue("reps ${p.reps.size}", p.reps.size >= 18)
        assertTrue("last height at ${p.heights.last().first}", p.heights.last().first < (end + 2.0) * 1000)
        assertTrue(!p.set.height.following)
    }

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
        val p = play(2.0 + 10 * 3.6 + 2.0) { t, s -> s.frame(lifts(t, 10, 3.0, 1.0, 1.5, 0.5, 0.6)) }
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
        val p = play(2.0 + 14 * 4.5 + 2.0) { t, s -> s.frame(lifts(t, 14, 3.0, 0.8, 1.0, 0.2, 0.6, speed = { k -> 1.0 / (1 + 0.06 * k) })) }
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
        val p = play(2.0 + 9 * 3.0 + 4.0) { t, s -> s.frame(lifts(t, 9, 3.0, 0.8, 1.0, 0.2, 0.6, stallAt = 8)) }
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
        val steady = LiveSet(Upright(90), 0.75)
        repeat(30) { steady.hands(listOf(SeenHand(hand(0.1)))) }
        val jumpy = LiveSet(Upright(90), 0.75)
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
        repeat(300) { i ->
            val bob = 0.05 * sin(i / 10.0)
            crop.update(t, doubleArrayOf(0.4 + bob / 5, 0.45 + bob, 0.6, 0.8 + bob), doubleArrayOf(0.5, 0.7 + bob), counting = true)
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
        assertEquals(2, CamLink.PROTOCOL)
    }
}

/**
 * The lab's clips (real footage of weights on straps, and made-up sets) through [RepSession]'s live measurements.
 * Set GRIPPY_WEIGHTLAB to the lab's fixtures folder to run it; without it this does nothing. GRIPPY_LIVE_OUT: a
 * folder to write each clip's heights, reps and fatigue to (for plotting against the lab's truth).
 */
class LiveReferenceTests {
    @Test
    fun theLabClipsGiveSensibleNumbers() {
        val dir = System.getenv("GRIPPY_WEIGHTLAB")?.let { java.io.File(it) }?.takeIf { it.isDirectory } ?: return
        val outDir = System.getenv("GRIPPY_LIVE_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        val problems = ArrayList<String>()
        val table = StringBuilder()
        for (bin in dir.listFiles { f -> f.name.endsWith(".bin") }!!.sortedBy { it.name }) {
            val name = bin.name.removeSuffix(".bin")
            val input = java.io.DataInputStream(bin.inputStream().buffered(1 shl 16))
            val verticalIsX = input.readUnsignedByte() != 0
            val frames = input.readInt()
            // The lab's buffers: landscape clips are upright as they are, portrait ones turned like a back camera's at 90°.
            val session = RepSession(0.75f)
            val flow = ByteArray(WeightTuning.FLOW_DIM)
            val grid = ByteArray(RepTuning.GRID_DIM)
            val outs = ArrayList<LiveOut>()
            for (i in 0 until frames) {
                val t = input.readDouble()
                input.readFully(flow); input.readFully(grid)
                if (i == 0) session.begin(t, verticalIsX, if (verticalIsX) 90 else 0)
                outs += session.picture(t, grid.copyOf(), flow.copyOf()).live
            }
            input.close()
            val counted = session.end()
            val (lastOuts, live) = session.liveEnd!!
            outs += lastOuts
            val heights = outs.filterIsInstance<LiveOut.Samples>().flatMap { s -> s.ms.indices.map { s.ms[it] to s.y[it] } }
            val reps = live.reps
            if (heights.any { it.second.isNaN() || it.second < -0.2 || it.second > 1.2 }) problems += "$name: height out of the picture"
            if (heights.zipWithNext().any { (a, b) -> b.first <= a.first }) problems += "$name: heights out of order"
            for (r in reps) {
                val up = r.up ?: continue
                val down = r.down!!
                if (up <= 0 || down <= 0) problems += "$name rep ${r.n}: up $up down $down"
                if (up + down > r.dur + 40) problems += "$name rep ${r.n}: up $up + down $down > dur ${r.dur}"
                if (r.dur > 15_000) problems += "$name rep ${r.n}: dur ${r.dur}"
                val rom = r.rom
                if (rom != null && (rom <= 0 || rom > 4)) problems += "$name rep ${r.n}: rom $rom"
            }
            if (reps.size != counted.reps.size) problems += "$name: ${reps.size} measured reps vs ${counted.reps.size} counted"
            val speeds = reps.mapNotNull { it.speed }
            val roms = reps.mapNotNull { it.rom }
            table.append(String.format(java.util.Locale.US, "%-18s reps %2d  heights %5d (%3.0f%% of frames)  speed 1-3 %.2f last3 %.2f  rom last3 %.2f  %s · %s%n",
                name, reps.size, heights.size, 100.0 * heights.size / frames,
                if (speeds.isEmpty()) Double.NaN else speeds.take(3).average(), if (speeds.isEmpty()) Double.NaN else speeds.takeLast(3).average(),
                if (roms.isEmpty()) Double.NaN else roms.takeLast(3).average(),
                live.verdict, outs.filterIsInstance<LiveOut.Tired>().lastOrNull()?.state?.note ?: "-"))
            outDir?.let { d ->
                java.io.File(d, "$name.heights.csv").writeText(heights.joinToString("\n") { "${it.first},${it.second}" })
                java.io.File(d, "$name.reps.csv").writeText(reps.joinToString("\n") { "${it.n},${it.ms},${it.dur},${it.up},${it.down},${it.rom},${it.speed}" })
                java.io.File(d, "$name.fatigue.csv").writeText(outs.filterIsInstance<LiveOut.Tired>().joinToString("\n") {
                    "${it.state.ms},${it.state.level},${it.state.zone.key},${it.state.repsLeft},${it.state.slow},${it.state.romLoss},${it.state.note}"
                })
            }
        }
        println("Live measurements on the lab clips:\n$table")
        cost(dir)
        assertTrue(problems.take(30).joinToString("\n"), problems.isEmpty())
    }

    /** What the live measurements add to the counting thread: the clips replayed without and with them (this PC's JVM). */
    private fun cost(dir: java.io.File) {
        val clips = dir.listFiles { f -> f.name.endsWith(".bin") }!!.sortedBy { it.name }
        fun replay(live: Boolean): Pair<Long, Int> {
            var nanos = 0L; var frames = 0
            for (bin in clips) {
                val input = java.io.DataInputStream(bin.inputStream().buffered(1 shl 16))
                val vx = input.readUnsignedByte() != 0
                val n = input.readInt()
                val session = RepSession(0.75f)
                val flow = ByteArray(WeightTuning.FLOW_DIM); val grid = ByteArray(RepTuning.GRID_DIM)
                for (i in 0 until n) {
                    val t = input.readDouble(); input.readFully(flow); input.readFully(grid)
                    val g = grid.copyOf(); val f = flow.copyOf()
                    val start = System.nanoTime()
                    if (i == 0) session.begin(t, vx, if (live) (if (vx) 90 else 0) else null)
                    session.picture(t, g, f)
                    nanos += System.nanoTime() - start; frames++
                }
                input.close()
            }
            return nanos to frames
        }
        replay(true); replay(false)   // warm up
        val (off, frames) = replay(false)
        val (on, _) = replay(true)
        println(String.format(java.util.Locale.US, "Per frame on this JVM: counting %.3f ms, counting + live measurements %.3f ms (%d frames)",
            off / 1e6 / frames, on / 1e6 / frames, frames))
    }
}
