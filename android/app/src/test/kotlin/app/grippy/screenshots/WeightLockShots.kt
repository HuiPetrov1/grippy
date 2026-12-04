// SPDX-License-Identifier: MPL-2.0
// Grippy: locking the weight from the main phone (the camera's picture between sets, the thumbnail while counting
// and its large picture), in every state the camera can report, rendered for design checks. Not part of upstream.

package app.grippy.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.grippy.camera.CamEvent
import app.grippy.camera.RepMark
import app.grippy.camera.Tracking
import app.grippy.measure.Arms
import app.grippy.measure.ExerciseEntity
import app.grippy.measure.ForcePoint
import app.grippy.measure.MeasureSnapshot
import app.grippy.measure.MeasureStores
import app.grippy.measure.PlanItem
import app.grippy.measure.RepRun
import app.grippy.measure.RepSessionPreview
import app.grippy.measure.SessionPlan
import app.grippy.measure.WeightDialogContent
import app.grippy.measure.measureColors
import app.grippy.measure.sets
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.ui.theme.GetAGripTheme
import java.io.File

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeightLockShots(private val theme: String) {
    @get:Rule val compose = createComposeRule()

    @After fun close() = MeasureStores.get(ApplicationProvider.getApplicationContext()).close()

    private val exercises = listOf(
        ExerciseEntity(1, "Wrist extension (strap)"), ExerciseEntity(2, "Pronation"),
        ExerciseEntity(3, "Supination"), ExerciseEntity(4, "Rising (radial deviation)"),
    )
    private val data = MeasureSnapshot(emptyList(), exercises, emptyList())
    private val plan = SessionPlan(1, "Forearm session", listOf(
        PlanItem(1, 5.0), PlanItem(2, 2.0), PlanItem(3, 2.0, Arms.RightThenLeft), PlanItem(4, 3.0),
    ))
    private val dir = File(System.getProperty("grippy.screenshots.dir") ?: "build/outputs/roborazzi")
    private fun file(name: String) = File(dir, "$name-${if (theme == "night") "dark" else "light"}.png")

    private fun setUp(size: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("$size-$theme-xhdpi")
        compose.setContent { GetAGripTheme { Box(Modifier.background(measureColors().bg)) { content() } } }
        compose.waitForIdle()
    }

    private fun shoot(name: String, size: String = PHONE, content: @Composable () -> Unit) {
        setUp(size, content)
        compose.onRoot().captureRoboImage(file(name))
    }

    private fun run(): RepRun {
        val sets = plan.sets { id -> exercises.firstOrNull { it.id == id }?.name }
        return RepRun(sets, 3, planName = plan.name, planId = plan.id)
    }

    /** Between sets: the first set done 48 s ago, the second next. */
    private fun rest(weight: CamEvent.Weight?, landscape: Boolean = false, protocol: Int = 5): RepRun = run().also { run ->
        val done = RepRun.Result(run.sets[0], 15.4, 17.4, List(14) { RepMark((it + 1) * 1100, 1100, 100) },
            List(60) { ForcePoint(it / 4.0, 50 + 45 * kotlin.math.sin(it / 4.0 * 2 * Math.PI / 1.1)) }, Tracking.Weight, 0L)
        run.preview(RepRun.Stage.Ready, index = 1, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 48,
            done = mapOf(0 to done), landscape = landscape, weight = weight, cameraProtocol = protocol)
    }

    private fun none() = CamEvent.Weight(seen = false, locked = false, box = null)
    private fun guess(landscape: Boolean = false) = CamEvent.Weight(seen = true, locked = false, box = RepRun.previewPlate(landscape))
    private fun locked(landscape: Boolean = false) = CamEvent.Weight(seen = true, locked = true, box = RepRun.previewPlate(landscape))
    private fun outOfSight() = CamEvent.Weight(seen = false, locked = true, box = null)

    @Test fun lockNone() = rest(none()).let { shoot("22a-lock-none") { RepSessionPreview(it, data) } }
    @Test fun lockGuess() = rest(guess()).let { shoot("22b-lock-guess") { RepSessionPreview(it, data) } }
    @Test fun lockLocked() = rest(locked()).let { shoot("22c-lock-locked") { RepSessionPreview(it, data) } }
    @Test fun lockOutOfSight() = rest(outOfSight()).let { shoot("22d-lock-out-of-sight") { RepSessionPreview(it, data) } }
    @Test fun lockOlderCamera() = rest(null, protocol = 4).let { shoot("22e-lock-older-camera") { RepSessionPreview(it, data) } }

    @Test fun lockNoneSmall() = rest(none()).let { shoot("22f-lock-none-small", SMALL) { RepSessionPreview(it, data) } }
    @Test fun lockGuessSmall() = rest(guess()).let { shoot("22g-lock-guess-small", SMALL) { RepSessionPreview(it, data) } }
    @Test fun lockLockedSmall() = rest(locked()).let { shoot("22h-lock-locked-small", SMALL) { RepSessionPreview(it, data) } }

    @Test fun lockNoneLandscape() = rest(none(), landscape = true).let { shoot("22i-lock-none-landscape") { RepSessionPreview(it, data) } }
    @Test fun lockGuessLandscape() = rest(guess(true), landscape = true).let { shoot("22j-lock-guess-landscape") { RepSessionPreview(it, data) } }
    @Test fun lockLockedLandscape() = rest(locked(true), landscape = true).let { shoot("22k-lock-locked-landscape") { RepSessionPreview(it, data) } }
    @Test fun lockLockedLandscapeSmall() = rest(locked(true), landscape = true).let { shoot("22l-lock-locked-landscape-small", SMALL) { RepSessionPreview(it, data) } }

    /**
     * A tap on the picture, a tenth of a second later: the finger's white ring, and (no camera phone here, so the tap
     * cannot be sent) the words for a camera phone that is not connected.
     */
    @Test fun lockTapNotConnected() {
        val run = rest(guess())
        setUp(PHONE) { RepSessionPreview(run, data) }
        // The finger's ring lasts a moment: the clock is held so the picture catches it.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("What the camera sees. Tap your weight to lock it.")
            .performTouchInput { click(percentOffset(0.3f, 0.35f)) }
        // The clock held, the tap's state change reaches the screen only once the main thread has run and a frame passed.
        repeat(2) { compose.waitForIdle(); compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("Camera phone not connected").assertExists()
        compose.onRoot().captureRoboImage(file("22q-lock-tap-not-connected"))
    }

    /** Before the first set (no rest yet): where the person waited 19 minutes for the camera's guess on 4 Dec 2026. */
    @Test fun lockFirstSet() {
        val run = run()
        run.preview(RepRun.Stage.Ready, index = 0, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap(), weight = guess())
        shoot("22r-lock-first-set") { RepSessionPreview(run, data) }
    }

    @Test fun lockFirstSetSmall() {
        val run = run()
        run.preview(RepRun.Stage.Ready, index = 0, counting = 0, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap(), weight = locked())
        shoot("22s-lock-first-set-small", SMALL) { RepSessionPreview(run, data) }
    }

    @Test fun lockCountdown() {
        val run = run()
        run.preview(RepRun.Stage.Countdown, index = 1, counting = 1, count = 0, elapsed = 0.0, restSecondsAgo = 0, done = emptyMap(), weight = locked())
        shoot("22m-lock-countdown") { RepSessionPreview(run, data) }
    }

    @Test fun lockCounting() {
        val run = run()
        run.preview(RepRun.Stage.Counting, index = 1, counting = 1, count = 9, elapsed = 21.0, restSecondsAgo = 0, done = emptyMap(), weight = locked())
        shoot("22n-lock-counting") { RepSessionPreview(run, data) }
    }

    /** The large picture opened from the counting screen's thumbnail: the whole screen, dialog included. */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test fun lockDialog() {
        val run = run()
        run.preview(RepRun.Stage.Counting, index = 1, counting = 1, count = 9, elapsed = 21.0, restSecondsAgo = 0, done = emptyMap(), weight = guess())
        setUp(PHONE) { RepSessionPreview(run, data) }
        compose.onAllNodesWithContentDescription("What the camera sees")[0].performClick()
        compose.waitForIdle()
        captureScreenRoboImage(file("22o-lock-dialog"))
    }

    /** The large picture's inside on its own, in case the dialog's window is not captured. */
    @Test fun lockDialogContent() {
        val run = run()
        run.preview(RepRun.Stage.Counting, index = 1, counting = 1, count = 9, elapsed = 21.0, restSecondsAgo = 0, done = emptyMap(), weight = locked())
        shoot("22p-lock-dialog-content", "w320dp-h700dp") { Box(Modifier.padding(24.dp)) { WeightDialogContent(run) } }
    }

    companion object {
        private const val PHONE = "w393dp-h852dp"
        private const val SMALL = "w320dp-h640dp"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun themes() = listOf("notnight", "night")
    }
}
