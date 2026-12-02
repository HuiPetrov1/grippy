// SPDX-License-Identifier: MPL-2.0
// Grippy: a phone updated to the workout cards keeps its plans, and its plan becomes the workout by itself.
// Not part of upstream.

package app.grippy.measure

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class WorkoutCarryOverTests {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = MeasureStores.get(context)

    @After fun close() = store.close()

    /** Writes plans the way the previous version kept them. */
    private fun oldPlans(vararg plans: SessionPlan) {
        val array = JSONArray()
        for (p in plans) {
            val items = JSONArray()
            p.items.forEach { items.put(JSONObject().put("exercise", it.exerciseId).put("kg", it.weightKg).put("arms", it.arms.key)) }
            array.put(JSONObject().put("id", p.id).put("name", p.name).put("items", items))
        }
        context.getSharedPreferences("grippy-rep-plans", Context.MODE_PRIVATE).edit()
            .putString("plans", array.toString()).putBoolean("seeded", true).commit()
    }

    @Test fun theForearmPlanOnThePhoneBecomesTheWorkoutWithItsWeights() = runBlocking {
        val ext = store.addExercise("Wrist extension (strap)", null)
        val pro = store.addExercise("Pronation", null)
        store.addExercise("Lat Pull", null)
        val plan = SessionPlan(3, "Forearm session", listOf(PlanItem(ext, 6.5, Arms.RightThenLeft), PlanItem(pro, 2.5)))
        oldPlans(plan)
        val plans = RepPlans.get(context)
        assertEquals(plan, plans.ensureWorkout(store))
        assertEquals(3L, plans.workoutId.value)
        assertEquals(listOf(plan), plans.plans.value)
        // Asking again changes nothing.
        assertEquals(plan, plans.ensureWorkout(store))
        assertEquals(1, plans.plans.value.size)
    }

    @Test fun aMixedPlanIsKeptAndTheWorkoutGetsItsForearmExercises() = runBlocking {
        val lat = store.addExercise("Lat Pull", null)
        val sup = store.addExercise("Supination", null)
        val raise = store.addExercise("Pronated Front Raise", null)
        val mixed = SessionPlan(1, "Monday", listOf(PlanItem(lat, 40.0), PlanItem(sup, 3.0, Arms.LeftOnly), PlanItem(raise, 4.0)))
        oldPlans(mixed)
        val plans = RepPlans.get(context)
        val workout = plans.ensureWorkout(store)
        assertEquals(listOf(PlanItem(sup, 3.0, Arms.LeftOnly)), workout.items)
        assertEquals(listOf(mixed, workout), plans.plans.value)
        // No exercise made or lost.
        assertEquals(3, store.currentExercises().size)
    }

    @Test fun aNewPhoneGetsTheFourForearmExercises() = runBlocking {
        val plans = RepPlans.get(context)
        val workout = plans.ensureWorkout(store)
        val names = store.currentExercises().associate { it.id to it.name }
        assertEquals(
            listOf("Wrist extension (strap)", "Pronation", "Supination", "Rising (radial deviation)"),
            workout.items.map { names[it.exerciseId] },
        )
        assertEquals(listOf(5.0, 2.0, 2.0, 3.0), workout.items.map { it.weightKg })
    }
}
