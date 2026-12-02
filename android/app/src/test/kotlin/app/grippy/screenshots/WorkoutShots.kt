// SPDX-License-Identifier: MPL-2.0
// Grippy: the Workout tab's cards and the session around them, rendered with demo data for design
// checks. Not part of upstream.

package app.grippy.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.grippy.camera.RepMark
import app.grippy.camera.Tracking
import app.grippy.measure.Arms
import app.grippy.measure.ExerciseCard
import app.grippy.measure.ExerciseEntity
import app.grippy.measure.ForcePoint
import app.grippy.measure.Hand
import app.grippy.measure.MeasureNavigator
import app.grippy.measure.MeasureSnapshot
import app.grippy.measure.MeasureStores
import app.grippy.measure.MeasurementEntity
import app.grippy.measure.PlanItem
import app.grippy.measure.RepReviewScreen
import app.grippy.measure.RepRun
import app.grippy.measure.RepSessionPreview
import app.grippy.measure.SessionPlan
import app.grippy.measure.WorkoutActions
import app.grippy.measure.WorkoutContent
import app.grippy.measure.measureColors
import app.grippy.measure.sets
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.store.LocalSettingsStore
import run.nuri.getagrip.store.SettingsStore
import run.nuri.getagrip.ui.theme.GetAGripTheme
import java.io.File

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkoutShots(private val theme: String) {
    @get:Rule val compose = createComposeRule()

    @After fun close() = MeasureStores.get(ApplicationProvider.getApplicationContext()).close()

    private val exercises = listOf(
        ExerciseEntity(1, "Wrist extension (strap)"), ExerciseEntity(2, "Pronation"),
        ExerciseEntity(3, "Supination"), ExerciseEntity(4, "Rising (radial deviation)"),
        ExerciseEntity(5, "Reverse wrist curl"),
    )
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L
    private fun set(exercise: Long, hand: Hand, reps: Int, at: Long, kg: Double) =
        MeasurementEntity.fromReps(exercise, "s$exercise-$at", hand, 30, at, emptyList(), reps, emptyList(), null, kg)
    private val measurements = listOf(
        set(1, Hand.Left, 14, now - 40 * 60_000L, 5.0), set(1, Hand.Right, 13, now - 36 * 60_000L, 5.0),
        set(2, Hand.Left, 18, now - 3 * day, 2.0), set(2, Hand.Right, 17, now - 3 * day, 2.0),
        set(3, Hand.Right, 16, now - 3 * day, 2.0), set(3, Hand.Left, 15, now - 25 * 60_000L, 2.0),
        set(4, Hand.Left, 12, now - 3 * day, 3.0),
    )
    private val data = MeasureSnapshot(emptyList(), exercises, measurements)
    private val plan = SessionPlan(1, "Forearm session", listOf(
        PlanItem(1, 5.0), PlanItem(2, 2.0), PlanItem(3, 2.0, Arms.RightThenLeft), PlanItem(4, 3.0), PlanItem(5, 4.5),
    ))
    private val none = WorkoutActions({}, {}, {}, {}, {}, {}, {})

    private fun shoot(name: String, size: String = "w393dp-h852dp", content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("$size-$theme-xhdpi")
        compose.setContent { GetAGripTheme { Box(Modifier.background(measureColors().bg)) { content() } } }
        compose.waitForIdle()
        val dir = File(System.getProperty("grippy.screenshots.dir") ?: "build/outputs/roborazzi")
        compose.onRoot().captureRoboImage(File(dir, "$name-${if (theme == "night") "dark" else "light"}.png"))
    }

    @Test fun cards() = shoot("20a-workout-cards") { WorkoutContent(plan, data, now, none) }

    @Test fun cardsAll() = shoot("20b-workout-cards-all", "w393dp-h2300dp") { WorkoutContent(plan, data, now, none) }

    @Test fun cardsSmallPhone() = shoot("20c-workout-small", "w320dp-h640dp") { WorkoutContent(plan, data, now, none) }

    @Test fun card() = shoot("20d-workout-card", "w393dp-h420dp") {
        Box(Modifier.padding(16.dp)) {
            ExerciseCard("Pronation", 2.5, Arms.LeftThenRight, {}, {}, onStart = {}, note = "Last time 18 reps at 2 kg · Nov 29", menu = {})
        }
    }

    private fun run(): RepRun {
        val sets = plan.sets { id -> exercises.firstOrNull { it.id == id }?.name }
        return RepRun(sets, 3, planName = plan.name, planId = plan.id)
    }

    private fun done(run: RepRun, i: Int, reps: Int) = RepRun.Result(
        run.sets[i], reps * 1.1, reps * 1.1 + 2, List(reps) { RepMark((it + 1) * 1100, 1100, 100) },
        List(60) { ForcePoint(it / 4.0, 50 + 45 * kotlin.math.sin(it / 4.0 * 2 * Math.PI / 1.1)) }, Tracking.Weight, now,
    )

    @Test fun waking() {
        val run = run()
        run.preview(RepRun.Stage.Waking, index = 0, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap())
        shoot("21a-session-waking") { RepSessionPreview(run, data) }
    }

    @Test fun countdown() {
        val run = run()
        run.preview(RepRun.Stage.Countdown, index = 0, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap())
        shoot("21b-session-countdown") { RepSessionPreview(run, data) }
    }

    @Test fun countdownSmallPhone() {
        val run = run()
        run.preview(RepRun.Stage.Countdown, index = 0, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap())
        shoot("21c-session-countdown-small", "w320dp-h640dp") { RepSessionPreview(run, data) }
    }

    @Test fun counting() {
        val run = run()
        run.preview(RepRun.Stage.Counting, index = 0, counting = 0, count = 12, elapsed = 34.0, restSecondsAgo = 0, done = emptyMap())
        shoot("21d-session-counting") { RepSessionPreview(run, data) }
    }

    @Test fun rest() {
        val run = run()
        run.preview(RepRun.Stage.Ready, index = 1, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 48, done = mapOf(0 to done(run, 0, 14)))
        shoot("21e-session-rest") { RepSessionPreview(run, data) }
    }

    @Test fun restSmallPhone() {
        val run = run()
        run.preview(RepRun.Stage.Ready, index = 1, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 48, done = mapOf(0 to done(run, 0, 14)))
        shoot("21f-session-rest-small", "w320dp-h640dp") { RepSessionPreview(run, data) }
    }

    @Test fun review() {
        val run = run()
        run.preview(RepRun.Stage.Ready, index = 3, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0,
            done = mapOf(0 to done(run, 0, 14), 1 to done(run, 1, 13), 2 to done(run, 2, 17)))
        shoot("21g-session-review") {
            CompositionLocalProvider(LocalSettingsStore provides SettingsStore(ApplicationProvider.getApplicationContext())) {
                RepReviewScreen(MeasureNavigator(), run)
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun themes() = listOf("notnight", "night")
    }
}
