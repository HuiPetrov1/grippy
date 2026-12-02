// SPDX-License-Identifier: MPL-2.0
// Grippy: the workout cards' logic — what counts as forearm work, how an old plan carries over, arms,
// and what a card says about each arm. Not part of upstream.

package app.grippy.measure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkoutTests {
    @Test fun theSeededExercisesAndWristWorkAreForearmWork() {
        listOf(
            "Wrist extension (strap)", "Pronation", "Supination", "Rising (radial deviation)",
            "wrist curl", "Reverse wrist curl", "Ulnar deviation", "Forearm roller", "Finger curls", "pinch block",
        ).forEach { assertTrue(isForearm(it), it) }
    }

    @Test fun otherExercisesAreNot() {
        listOf("Lat Pull", "Pronated Front Raise", "supinated front raise", "belt hip pull", "Bench press", "Tricep extension")
            .forEach { assertFalse(isForearm(it), it) }
    }

    private val names = mapOf(
        1L to "Wrist extension (strap)", 2L to "Pronation", 3L to "Supination", 4L to "Rising (radial deviation)",
        5L to "Lat Pull", 6L to "Pronated Front Raise",
    )

    @Test fun anAllForearmPlanIsAdoptedAsItIs() {
        val plan = SessionPlan(7, "Forearm session", listOf(PlanItem(1, 6.5, Arms.RightThenLeft), PlanItem(2, 2.5), PlanItem(4, 3.0)))
        assertEquals(CarryOver.Adopt(7), carryOver(listOf(plan), names::get))
    }

    @Test fun aMixedPlanGivesOnlyItsForearmExercisesWithTheirWeightsAndArms() {
        val mixed = SessionPlan(2, "Monday", listOf(
            PlanItem(5, 40.0), PlanItem(1, 6.0, Arms.RightOnly), PlanItem(6, 4.0), PlanItem(3, 2.5),
        ))
        val c = carryOver(listOf(mixed), names::get)
        assertEquals(CarryOver.Copy(2, listOf(PlanItem(1, 6.0, Arms.RightOnly), PlanItem(3, 2.5))), c)
    }

    @Test fun thePlanWithTheMostForearmWorkWinsAndTheFirstOfEquals() {
        val upper = SessionPlan(1, "Upper", listOf(PlanItem(5, 40.0), PlanItem(2, 2.0)))
        val forearm = SessionPlan(2, "Forearm", listOf(PlanItem(1, 5.0), PlanItem(2, 2.0), PlanItem(3, 2.0)))
        val also = SessionPlan(3, "Forearm too", listOf(PlanItem(1, 5.0), PlanItem(2, 2.0), PlanItem(3, 2.0)))
        assertEquals(CarryOver.Adopt(2), carryOver(listOf(upper, forearm, also), names::get))
    }

    @Test fun noForearmExerciseAnywhereMeansStartFresh() {
        assertEquals(CarryOver.Seed, carryOver(emptyList(), names::get))
        assertEquals(CarryOver.Seed, carryOver(listOf(SessionPlan(1, "Back", listOf(PlanItem(5, 40.0)))), names::get))
        // An exercise deleted from Measure is not carried over.
        assertEquals(CarryOver.Seed, carryOver(listOf(SessionPlan(1, "Gone", listOf(PlanItem(99, 4.0)))), names::get))
    }

    @Test fun theArrowsSwitchTheStartingArmAndKeepOneArmOnly() {
        assertEquals(Arms.RightThenLeft, Arms.LeftThenRight.switched())
        assertEquals(Arms.LeftThenRight, Arms.RightThenLeft.switched())
        assertEquals(Arms.RightOnly, Arms.LeftOnly.switched())
        assertEquals(Hand.Right, Arms.RightThenLeft.first)
        assertEquals(Arms.RightOnly, Arms.RightThenLeft.oneArm(true))
        assertEquals(Arms.LeftThenRight, Arms.LeftOnly.oneArm(false))
    }

    private fun set(exercise: Long, hand: Hand, reps: Int, at: Long, kg: Double? = null) =
        MeasurementEntity.fromReps(exercise, "s$at", hand, 30, at, emptyList(), reps, emptyList(), null, kg)

    @Test fun aCardSaysTodaysSetsElseTheLastTime() {
        val now = startOfDay(System.currentTimeMillis()) + 15 * 3_600_000L
        val week = 7 * 86_400_000L
        val sets = listOf(
            set(1, Hand.Left, 12, now - week, 5.0), set(1, Hand.Left, 14, now - 3_600_000), set(1, Hand.Left, 11, now - 600_000),
            set(1, Hand.Right, 13, now - week, 5.5), set(2, Hand.Left, 20, now - 60_000),
        )
        val left = armRecord(sets, 1, Hand.Left, now)
        assertEquals(listOf(14, 11), left.today)
        assertEquals("Today 14 · 11 reps", left.line())
        val right = armRecord(sets, 1, Hand.Right, now)
        assertEquals(emptyList(), right.today)
        assertTrue(right.line()!!.startsWith("Last time 13 reps at 5.5 kg · "))
        assertNull(armRecord(sets, 3, Hand.Left, now).line())
        val records = mapOf(Hand.Left to left, Hand.Right to right)
        assertEquals("Left done", doneBadge(Arms.LeftThenRight, records))
        assertEquals("Done today", doneBadge(Arms.LeftOnly, records))
        assertNull(doneBadge(Arms.RightOnly, records))
    }

    @Test fun switchingTheNextSetsArmSwapsItWithItsPair() {
        val run = RepRun(listOf(
            RepSet(1, "Ext", 5.0, Hand.Left), RepSet(1, "Ext", 5.0, Hand.Right), RepSet(2, "Pro", 2.0, Hand.Left),
        ), 3)
        run.switchArm(0)
        assertEquals(listOf(Hand.Right, Hand.Left, Hand.Left), run.sets.map { it.hand })
        // The last of a pair, or a set on its own, just changes arm.
        run.switchArm(2)
        assertEquals(listOf(Hand.Right, Hand.Left, Hand.Right), run.sets.map { it.hand })
    }
}
