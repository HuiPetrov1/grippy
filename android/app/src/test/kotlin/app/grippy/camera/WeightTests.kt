// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for counting reps from the weight going up and down. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A made-up camera picture at the weight counter's own size (64×48, the buffer of a phone standing upright,
 * so the picture's up-and-down runs along the buffer's x): a room that does not move, a dark plate on a strap
 * that does, and whatever else the test puts in.
 */
internal class Scene(seed: Int) {
    private val w = WeightTuning.FLOW_W
    private val h = WeightTuning.FLOW_H
    private val room = DoubleArray(w * h)
    private var noise = seed.toLong() * 6364136223846793005L + 1442695040888963407L

    init {
        // Soft blotches and a few edges: something for the eye, nothing that repeats.
        for (y in 0 until h) for (x in 0 until w) {
            room[y * w + x] = 120 + 35 * sin(x * 0.21 + seed) * cos(y * 0.17) + 25 * sin((x + 2 * y) * 0.09 + 1.3) +
                (if (x in 5..9) 30.0 else 0.0) + (if (y in 30..33) -25.0 else 0.0)
        }
    }

    private fun random(): Double {
        noise = noise * 6364136223846793005L + 1442695040888963407L
        return ((noise ushr 33).toInt() % 2001 - 1000) / 1000.0
    }

    /** How much of cell [lo, lo + 1) the span [a, b) covers. */
    private fun cover(lo: Int, a: Double, b: Double): Double = (minOf(b, lo + 1.0) - maxOf(a, lo.toDouble())).coerceIn(0.0, 1.0)

    /**
     * [up]: how far the weight is lifted, in cells. [swing]: how far it hangs to the side. [arm]: a bright bar
     * (an arm waved about) at this height, or null. [armSide]: where across the picture the arm is.
     */
    fun frame(up: Double, swing: Double = 0.0, arm: Double? = null, armSide: Double = 14.0, grain: Double = 0.6): ByteArray {
        val out = DoubleArray(w * h) { room[it] }
        // Upright "up" is the buffer's +x here; across the picture is the buffer's y.
        fun bar(x0: Double, x1: Double, y0: Double, y1: Double, value: Double) {
            for (y in 0 until h) for (x in 0 until w) {
                val c = cover(x, x0, x1) * cover(y, y0, y1)
                if (c > 0) out[y * w + x] = out[y * w + x] * (1 - c) + value * c
            }
        }
        bar(20.0 + up, 34.0 + up, 23.6 + swing, 24.4 + swing, 80.0)      // the strap
        bar(18.6 + up, 20.0 + up, 20.0 + swing, 28.0 + swing, 35.0)      // the plate, lying flat
        if (arm != null) bar(arm, arm + 14.0, armSide, armSide + 5.0, 190.0)
        return ByteArray(w * h) { (out[it] + grain * random()).coerceIn(0.0, 255.0).toInt().toByte() }
    }
}

internal const val FPS = 30.0

class WeightCounterTests {
    private fun run(seconds: Double, verticalIsX: Boolean = true, picture: (Double, Scene) -> ByteArray): RepCounter {
        val scene = Scene(3)
        val counter = RepCounter(0.75, verticalIsX)
        counter.begin()
        val still = ByteArray(RepTuning.GRID_DIM) { 100 }
        for (i in 0 until (seconds * FPS).toInt()) {
            val t = i / FPS
            counter.pushPicture(t, still)
            counter.pushFlow(t, picture(t, scene))
        }
        counter.end()
        return counter
    }

    /** [reps] reps of [size] cells, one every [period] seconds, starting after two seconds of stillness. */
    private fun lift(t: Double, reps: Int, size: Double, period: Double): Double {
        val u = (t - 2.0) / period
        if (u < 0 || u >= reps) return 0.0
        return size * (0.5 - 0.5 * cos(2 * PI * (u - u.toInt())))
    }

    @Test
    fun aSmallWeightGoingUpAndDownIsCountedRepByRep() {
        val counter = run(2.0 + 30 * 1.0 + 2.0) { t, scene -> scene.frame(lift(t, 30, 0.8, 1.0)) }
        assertEquals(30, counter.reps.size)
        // Each rep is reported as it comes back down: about three quarters of the way through it.
        val first = counter.reps.first().tMs / 1000.0
        assertTrue("first rep at $first", abs(first - 2.75) < 0.3)
    }

    @Test
    fun quickAndTinyRepsAreCounted() {
        val counter = run(2.0 + 40 * 0.5 + 2.0) { t, scene -> scene.frame(lift(t, 40, 0.4, 0.5)) }
        assertEquals(40, counter.reps.size)
    }

    @Test
    fun aWeightSwingingSidewaysIsNotAReason() {
        // The weight swings like a pendulum, more than it is lifted: still one count per lift, none without lifts.
        val lifted = run(2.0 + 25 * 1.0 + 2.0) { t, scene -> scene.frame(lift(t, 25, 0.9, 1.0), swing = 1.6 * sin(2 * PI * t / 1.3)) }
        assertEquals(25, lifted.reps.size)
        val swinging = run(20.0) { t, scene -> scene.frame(0.0, swing = 1.6 * sin(2 * PI * t / 1.3)) }
        assertEquals(0, swinging.reps.size)
    }

    @Test
    fun nothingIsCountedAfterTheWeightIsPutDown() {
        // 20 reps, the weight goes down and stays, then an arm is waved up and down beside where it hung.
        val end = 2.0 + 20 * 1.0
        val counter = run(end + 10.0) { t, scene ->
            val down = if (t > end) -9.0 * minOf(1.0, t - end) else 0.0
            val arm = if (t > end + 2.0 && t < end + 8.0) 24.0 + 6.0 * sin(2 * PI * 0.9 * (t - end)) else null
            scene.frame(lift(t, 20, 0.9, 1.0) + down, arm = arm)
        }
        assertEquals(20, counter.reps.size)
        assertTrue(counter.reps.all { it.tMs / 1000.0 < end + 0.5 })
    }

    @Test
    fun aRestInTheMiddleOfTheSetLosesNothing() {
        val counter = run(2.0 + 24 * 1.0 + 8.0 + 2.0) { t, scene ->
            // 12 reps, 8 seconds of rest, 12 more.
            val u = t - 2.0
            val up = when {
                u < 12.0 -> lift(t, 12, 0.9, 1.0)
                u < 20.0 -> 0.0
                else -> lift(t - 20.0, 12, 0.9, 1.0)
            }
            scene.frame(up)
        }
        assertEquals(24, counter.reps.size)
    }

    @Test
    fun aStillPictureCountsNothing() {
        assertEquals(0, run(20.0) { _, scene -> scene.frame(0.0) }.reps.size)
    }

    @Test
    fun upAndDownIsMeasuredAlongThePhonesRealVertical() {
        // The same lifts, read as if the phone lay on its side: there the weight moves across, not up and down.
        val counter = run(2.0 + 20 * 1.0 + 2.0, verticalIsX = false) { t, scene -> scene.frame(lift(t, 20, 0.9, 1.0)) }
        assertEquals(0, counter.reps.size)
    }
}

/**
 * The port against the reference counter itself (tools/repcount/repcounter.py) on lab clips: real footage of
 * weights hanging from straps and made-up sets. The clips come from internet videos, so they are not kept in
 * this repository: set GRIPPY_WEIGHTLAB to the lab's fixtures folder to run it; without it this does nothing.
 */
class WeightReferenceTests {
    @Test
    fun thePortCountsExactlyLikeTheReference() {
        val dir = System.getenv("GRIPPY_WEIGHTLAB")?.let { java.io.File(it) }?.takeIf { it.isDirectory } ?: return
        val clips = dir.listFiles { f -> f.name.endsWith(".bin") }!!.sortedBy { it.name }
        assertTrue(clips.isNotEmpty())
        val problems = ArrayList<String>()
        var worstSignal = 0.0
        for (bin in clips) {
            val name = bin.name.removeSuffix(".bin")
            val lines = java.io.File(dir, "$name.txt").readLines()
            val count = lines[0].substringBefore(' ').toInt()
            val source = lines[0].substringAfter(' ')
            val reps = if (lines[1].isBlank()) emptyList() else lines[1].split(';').map { r -> r.split(',').map { it.toInt() } }
            val perSignal = lines[2].split(' ').map { it.toInt() }
            val signal = lines[3].split(' ').map { it.toDouble() }
            val input = java.io.DataInputStream(bin.inputStream().buffered(1 shl 16))
            val verticalIsX = input.readUnsignedByte() != 0
            val frames = input.readInt()
            val counter = RepCounter(0.75, verticalIsX)
            counter.begin()
            val flow = ByteArray(WeightTuning.FLOW_DIM)
            val grid = ByteArray(RepTuning.GRID_DIM)
            var off = 0
            for (i in 0 until frames) {
                val t = input.readDouble()
                input.readFully(flow); input.readFully(grid)
                counter.pushPicture(t, grid)
                val out = counter.pushFlow(t, flow.copyOf())
                val d = abs(out.signal - signal[i])
                worstSignal = maxOf(worstSignal, d)
                if (d > 1e-3) off++
            }
            input.close()
            val last = counter.end()
            val sourceName = when (last.source) {
                RepCounter.Source.Weight -> "weight"
                RepCounter.Source.Picture -> "picture"
                RepCounter.Source.PictureFast -> "picture fast"
                else -> last.source.name
            }
            if (off > 0) problems += "$name: signal differs on $off frames"
            if (last.count != count) problems += "$name: count ${last.count} vs $count"
            if (sourceName != source) problems += "$name: source $sourceName vs $source"
            if (counter.perSignal != perSignal) problems += "$name: per signal ${counter.perSignal} vs $perSignal"
            val got = counter.reps.map { listOf(it.tMs, it.durationMs, it.amplitude) }
            if (got != reps) problems += "$name: reps $got vs $reps"
        }
        println("Weight reference check: ${clips.size} clips, worst signal difference $worstSignal")
        assertTrue(problems.take(20).joinToString("\n"), problems.isEmpty())
    }
}
