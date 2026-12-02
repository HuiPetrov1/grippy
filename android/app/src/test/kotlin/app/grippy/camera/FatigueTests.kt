// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for how close to failure a set is (Fatigue.kt), on made-up sets. Not part of upstream.

package app.grippy.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FatigueModelTests {
    /** Feeds reps with these speeds and ranges (÷ the reference) and pauses; returns the state after each. */
    private fun run(speeds: List<Double>, roms: List<Double> = speeds.map { 1.0 }, pauses: List<Double> = speeds.map { 0.5 }): List<FatigueState> {
        val m = FatigueModel()
        m.reference(0.5)
        return speeds.indices.map { i -> m.rep(RepFacts(i + 1, (i + 1) * 2500, 700, speeds[i], roms[i], pauses[i])) }
    }

    /** A little scatter, the same every run. */
    private fun noise(i: Int, size: Double) = size * (((i * 7919 + 13) % 17) / 8.0 - 1.0)

    @Test
    fun aSteadySetStaysFreshAndGuessesNothing() {
        val states = run(List(15) { 1.0 + noise(it, 0.03) })
        for (s in states) {
            assertTrue("${s.zone} ${s.level}", s.zone == Zone.Fresh || s.zone == Zone.Steady)
            assertTrue(s.level < 0.2)
            assertNull("no slowing, no guess", s.repsLeft)
        }
        assertEquals("Holding pace", states.last().note)
    }

    @Test
    fun aGradualSlowdownWalksThroughTheZonesAndCountsDown() {
        // 5 % slower each rep: failure speed (0.5) is reached at about rep 11.
        val speeds = List(11) { 1.0 - 0.05 * it }
        val states = run(speeds)
        val zones = states.map { it.zone }
        // Never goes back to a calmer zone by more than one step, and ends grinding or failing.
        assertTrue("$zones", zones.last().ordinal >= Zone.Grinding.ordinal)
        assertTrue("$zones", zones.zipWithNext().all { (a, b) -> b.ordinal >= a.ordinal - 1 })
        // repsLeft appears once there is a line, and counts down.
        val lefts = states.mapNotNull { it.repsLeft }
        assertTrue("lefts $lefts", lefts.size >= 4)
        assertTrue("lefts $lefts", lefts.zipWithNext().all { (a, b) -> b <= a })
        // At rep 6 (speed 0.75) about 5 reps remain before speed 0.5.
        assertTrue("rep 6 left ${states[5].repsLeft}", states[5].repsLeft in 3..6)
        assertTrue("last left ${states.last().repsLeft}", states.last().repsLeft!! <= 1)
        assertEquals(0.5, states.last().slow, 0.05)
    }

    @Test
    fun aSuddenStallIsFailureAtOnce() {
        val m = FatigueModel()
        m.reference(0.5)
        for (i in 1..6) m.rep(RepFacts(i, i * 2500, 700, 1.0 - 0.01 * i, 1.0, 0.5))
        // Mid-rep: a normal pace first (no news), then the weight stands still part way up.
        assertNull(m.lift(16_000, 0.5, 0.7, 0.7, 0.0))
        val stall = m.lift(16_400, 0.9, 0.7, 0.7, 0.4)
        assertNotNull(stall)
        assertEquals(Zone.Failing, stall!!.zone)
        assertEquals(0, stall.repsLeft)
        // The same news is not repeated every frame.
        assertNull(m.lift(16_450, 0.95, 0.7, 0.7, 0.45))
        val missed = m.missed(18_000)
        assertEquals(1.0, missed.level, 1e-9)
        assertEquals("Taken to failure", m.verdict())
    }

    @Test
    fun aSlowGrindIsNewsBeforeTheRepEnds() {
        val m = FatigueModel()
        m.reference(0.5)
        for (i in 1..5) m.rep(RepFacts(i, i * 2500, 700, 0.95, 1.0, 0.5))
        assertNull(m.lift(14_000, 1.0, 0.7, 0.7, 0.0))
        val grind = m.lift(14_500, 1.4, 0.7, 0.7, 0.0)
        assertEquals(Zone.Grinding, grind!!.zone)
    }

    @Test
    fun aShrinkingRangeCountsEvenAtFullSpeed() {
        val roms = List(10) { 1.0 - 0.05 * it }
        val states = run(List(10) { 1.0 }, roms)
        val last = states.last()
        assertEquals(0.45, last.romLoss, 0.05)
        assertTrue("zone ${last.zone}", last.zone.ordinal >= Zone.Grinding.ordinal)
        assertTrue("note ${states[5].note}", states.any { it.note.startsWith("Range down") })
        assertNotNull("the range line gives a guess", last.repsLeft)
    }

    @Test
    fun growingPausesRaiseTheLevel() {
        val calm = run(List(8) { 1.0 }).last()
        val resting = run(List(8) { 1.0 }, pauses = List(8) { 0.5 + 0.6 * it }).last()
        assertTrue("${calm.level} vs ${resting.level}", resting.level > calm.level + 0.15)
    }

    @Test
    fun noisyRepsDoNotInventAGuess() {
        // ±15 % scatter, no trend.
        val states = run(List(14) { 1.0 + noise(it, 0.15) })
        assertTrue("guesses ${states.map { it.repsLeft }}", states.count { it.repsLeft != null } <= 2)
        assertTrue("levels ${states.map { it.level }}", states.all { it.level < 0.55 })
    }

    @Test
    fun theFirstRepsAreFreshAndHonest() {
        val m = FatigueModel()
        val first = m.rep(RepFacts(1, 2000, 700, null, null, 0.0))
        assertEquals(Zone.Fresh, first.zone)
        assertNull(first.repsLeft)
        assertEquals("Too few reps to judge", m.verdict())
    }
}
