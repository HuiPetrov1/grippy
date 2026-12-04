// SPDX-License-Identifier: MPL-2.0
// Grippy: the main phone's screens while the camera phone counts reps, and the result to save.
// Not part of upstream.

package app.grippy.measure

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import android.os.SystemClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grippy.camera.CamClient
import app.grippy.camera.CamCommand
import app.grippy.camera.CamEvent
import app.grippy.camera.WeightTuning
import androidx.compose.ui.graphics.asImageBitmap
import app.grippy.camera.CameraRole
import app.grippy.camera.HandOverlay
import app.grippy.camera.Tracking
import kotlinx.coroutines.launch
import run.nuri.getagrip.runner.KeepScreenOn
import run.nuri.getagrip.store.LocalSettingsStore
import java.util.Locale
import kotlin.math.ceil

private val RepGreen = Color(0xFF30D158)
private val RepAmber = Color(0xFFFFB340)

/** The name a set is shown under: its exercise's, once known. */
internal fun RepSet.title(data: MeasureSnapshot): String =
    exerciseId?.let { data.exercise(it)?.name } ?: exercise.ifBlank { "Reps" }

/** "Pronation · 2 kg" — what the camera phone shows. */
private fun RepSet.cameraTitle(data: MeasureSnapshot): String =
    listOfNotNull(title(data), weightKg?.let { kgText(it) }).joinToString(" · ")

/** What the session is called on screen: "Workout" for the workout's cards. */
private fun RepRun.screenTitle(): String = if (planId != null) "Workout" else planName ?: "Reps · camera"

@Composable
fun RepRunScreen(nav: MeasureNavigator, run: RepRun, route: MeasureRoute.Reps? = null) {
    val c = measureColors()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val client = remember { CamClient.get(context) }
    val store = rememberMeasureStore()
    val data = store.collect()
    val tones = remember { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 90) }.getOrNull() }
    var confirmQuit by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { client.connect() }

    KeepScreenOn(true)
    BackHandler { confirmQuit = true }
    val plans = remember { RepPlans.get(context) }
    fun changeWeight(i: Int, kg: Double) {
        val set = run.sets.getOrNull(i) ?: return
        val old = run.setWeight(i, kg) ?: return
        // Kept in the plan, so the next session starts with it.
        run.planId?.let { plans.changeWeight(it, set.exerciseId, old, kg) }
    }
    fun switchArm(i: Int) = run.switchArm(i)

    DisposableEffect(client, run) {
        client.onEvent = run::receive
        if (client.hasPermission) client.connect() else ask.launch(CamClient.REQUIRED)
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                client.onEvent = null
                // Leaving without a result: let the camera phone go back to sleep.
                if (run.stage != RepRun.Stage.Done) client.send(CamCommand.Sleep)
                client.disconnect()
            }
            tones?.release()
        }
    }
    LaunchedEffect(run) {
        if (run.stage == RepRun.Stage.Done) return@LaunchedEffect
        if (run.started) run.restart()
        run.started = true
        run.drive(
            client = client,
            frontCamera = CameraRole.frontCamera(context),
            title = { it.cameraTitle(data) },
            cue = { cue ->
                when (cue) {
                    RepRun.Cue.Tick -> tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                    RepRun.Cue.Go -> tones?.startTone(ToneGenerator.TONE_CDMA_HIGH_L, 350)
                    RepRun.Cue.Stop -> tones?.startTone(ToneGenerator.TONE_PROP_PROMPT, 400)
                }
            },
        )
    }
    LaunchedEffect(run.stage) {
        // Started from a card's Start: that tap was the Start of the first set.
        if (route != null && route.startAtOnce && !route.startedAtOnce && run.stage == RepRun.Stage.Ready &&
            run.results.isEmpty() && run.index == 0) {
            route.startedAtOnce = true
            run.start()
        }
        if (run.stage == RepRun.Stage.Done) {
            if (run.results.isEmpty()) nav.pop() else nav.replaceTop(MeasureRoute.RepsReview(run))
        }
    }

    Column(Modifier.fillMaxSize().background(c.bg)) {
        TopBar(title = run.screenTitle(), onBack = { confirmQuit = true })
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when (run.stage) {
                RepRun.Stage.Connecting -> Finding(client.link, run, data)
                RepRun.Stage.Waking -> WakingUp(run.wakingFor, run, data)
                RepRun.Stage.Ready -> ReadyBetweenSets(run, data, ::changeWeight, ::switchArm)
                RepRun.Stage.Countdown -> RepCountdown(run, data, ::changeWeight)
                RepRun.Stage.Counting -> CardStack(run, data, ::changeWeight)
                RepRun.Stage.Finishing -> {
                    Spacer(Modifier.height(98.dp))
                    CircularProgressIndicator(color = c.blue, strokeWidth = 4.dp, modifier = Modifier.size(46.dp))
                    Spacer(Modifier.height(23.dp))
                    Text("Getting the count from the camera…", style = textStyle(18.sp, FontWeight.SemiBold, c.text))
                }
                RepRun.Stage.Done -> Unit
            }
        }
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            when (run.stage) {
                RepRun.Stage.Ready -> {
                    if (run.allDone) PrimaryButton("Finish & review", onClick = { run.finishSession() })
                    else StartBar(run)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (!run.allDone) {
                            TextButton(onClick = { run.skip() }) { Text("Skip this set", style = textStyle(14.sp, FontWeight.Medium, c.text2)) }
                        } else Spacer(Modifier.width(1.dp))
                        if (!run.allDone && run.results.isNotEmpty()) {
                            TextButton(onClick = { run.finishSession() }) { Text("End session", style = textStyle(14.sp, FontWeight.Medium, c.text2)) }
                        }
                    }
                }
                RepRun.Stage.Counting, RepRun.Stage.Finishing, RepRun.Stage.Done -> Unit
                else -> SecondaryButton("Cancel", onClick = { nav.pop() })
            }
        }
    }

    if (confirmQuit) {
        AlertDialog(
            onDismissRequest = { confirmQuit = false },
            title = { Text("Stop the session?") },
            text = { Text(if (run.results.isEmpty()) "Nothing has been counted yet." else "The sets counted so far are not saved.") },
            confirmButton = { TextButton(onClick = { confirmQuit = false; nav.pop() }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { confirmQuit = false }) { Text("Keep going") } },
        )
    }
}

/** Screenshots only: the session screen for [run] as it stands, without a camera phone. */
@Composable
internal fun RepSessionPreview(run: RepRun, data: MeasureSnapshot) {
    val c = measureColors()
    Column(Modifier.fillMaxSize().background(c.bg)) {
        TopBar(title = run.screenTitle(), onBack = {})
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when (run.stage) {
                RepRun.Stage.Counting -> CardStack(run, data) { _, _ -> }
                RepRun.Stage.Countdown -> RepCountdown(run, data) { _, _ -> }
                RepRun.Stage.Waking -> WakingUp(0, run, data)
                else -> ReadyBetweenSets(run, data, { i, kg -> run.setWeight(i, kg) }, { run.switchArm(it) })
            }
        }
        if (run.stage == RepRun.Stage.Ready) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (run.allDone) PrimaryButton("Finish & review", onClick = {}) else StartBar(run)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = {}) { Text("Skip this set", style = textStyle(14.sp, FontWeight.Medium, c.text2)) }
                    TextButton(onClick = {}) { Text("End session", style = textStyle(14.sp, FontWeight.Medium, c.text2)) }
                }
            }
        }
    }
}

/**
 * Between sets, the next set's arm can be switched: the set takes the other arm, and the same exercise's
 * set right after it (the other arm) takes this one, so the pair stays a pair.
 */
internal fun RepRun.switchArm(i: Int) {
    val set = sets.getOrNull(i) ?: return
    val other = if (set.hand == Hand.Left) Hand.Right else Hand.Left
    val pair = sets.getOrNull(i + 1)
    if (pair != null && pair.exerciseId == set.exerciseId && pair.exercise == set.exercise && pair.hand == other) {
        sets[i + 1] = pair.copy(hand = set.hand)
    }
    sets[i] = set.copy(hand = other)
}

/** The big Start between sets: says which set it starts. */
@Composable
private fun StartBar(run: RepRun) {
    val c = measureColors()
    val next = run.set ?: return
    Row(
        Modifier.fillMaxWidth().height(58.dp).clip(CircleShape).background(c.blue).clickable(onClickLabel = "Start the set") { run.start() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(6.dp))
        Text("Start · ${next.hand.label} arm", style = textStyle(17.sp, FontWeight.SemiBold, Color.White))
    }
}

/** The exercise's drawing on its dark tile (the art is drawn on that colour). */
@Composable
internal fun ExerciseArt(name: String, size: Dp, modifier: Modifier = Modifier) {
    val art = exerciseArt(name)
    Box(modifier.size(size).clip(RoundedCornerShape(size / 5)).background(ArtGround), contentAlignment = Alignment.Center) {
        if (art != null) {
            Image(painterResource(art), contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(name.take(1).uppercase(), style = textStyle((size.value * 0.4f).sp, FontWeight.Bold, Color(0xFF8E8E93)))
        }
    }
}

private fun armLabel(hand: Hand) = "${hand.label} arm"

/**
 * Between sets: what was just done (can be resumed), the rest so far, and the next set as the same big
 * card as on the Workout tab (weight and arm can change here). Nothing starts by itself.
 */
@Composable
private fun ReadyBetweenSets(run: RepRun, data: MeasureSnapshot, onWeight: (Int, Double) -> Unit, onArm: (Int) -> Unit) {
    val c = measureColors()
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val last = run.lastDone?.let { i -> run.results[i]?.let { i to it } }
    // With the camera's picture to lock the weight in, the rest timer is a line, not a hero: the picture comes first.
    val picturing = run.set != null && run.view != null
    // The picture gets what is left of the screen once what is above it, its words and its button have their room
    // (measured on the screenshots), so locking the weight needs no scrolling.
    val around = 4.dp + (if (last != null) 70.dp else 0.dp) + (if (run.restFrom == 0L) 88.dp else 58.dp) +
        (if (maxWidth < 360.dp) 170.dp else 152.dp) + 8.dp
    val picture = (maxHeight - around).coerceIn(120.dp, 440.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(4.dp))
        if (last != null) {
            val (i, result) = last
            OutlinedCard(radius = 22.dp) {
                Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(RepGreen), contentAlignment = Alignment.Center) {
                        Text("✓", style = textStyle(18.sp, FontWeight.Bold, Color.Black))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${result.reps} reps", style = textStyle(18.sp, FontWeight.Bold, c.text))
                        Text("${armLabel(result.set.hand)} · ${run.sets[i].title(data)}", style = textStyle(13.5.sp, FontWeight.Normal, c.text2),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { run.resume() }) {
                        Text("↺ Resume", style = textStyle(15.sp, FontWeight.SemiBold, c.link))
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(vertical = if (picturing && run.restFrom != 0L) 8.dp else 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (run.restFrom == 0L) {
                Text("Ready when you are", style = textStyle(24.sp, FontWeight.Bold, c.text, (-0.3).sp))
                Spacer(Modifier.height(3.dp))
                Text("Start when you're in position.", style = textStyle(15.sp, FontWeight.Normal, c.text2))
            } else {
                var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(run.restFrom) { while (true) { now = SystemClock.elapsedRealtime(); delay(250) } }
                val rest = ((now - run.restFrom) / 1000).coerceAtLeast(0)
                val clock = "${rest / 60}:${"%02d".format(rest % 60)}"
                val said = Modifier.semantics { contentDescription = "Resting ${rest / 60} minutes ${rest % 60} seconds" }
                if (picturing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CapsHeader("Rest")
                        Spacer(Modifier.width(10.dp))
                        Text(clock, style = textStyle(36.sp, FontWeight.Bold, c.blue, (-1).sp), modifier = said)
                    }
                } else {
                    CapsHeader("Rest")
                    Text(clock, style = textStyle(64.sp, FontWeight.Bold, c.blue, (-2).sp), modifier = said)
                }
            }
        }
        val next = run.set
        if (picturing) {
            WeightLock(run, picture)
            Spacer(Modifier.height(12.dp))
        }
        if (next == null) {
            OutlinedCard(radius = 28.dp) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text("All sets done", style = textStyle(24.sp, FontWeight.Bold, c.text))
                    Spacer(Modifier.height(4.dp))
                    val total = run.results.values.sumOf { it.reps }
                    Text("${run.results.size} sets · $total reps", style = textStyle(15.sp, FontWeight.Normal, c.text2))
                }
            }
        } else {
            val i = run.index
            val pair = run.sets.getOrNull(i + 1)?.takeIf { it.exerciseId == next.exerciseId && it.exercise == next.exercise }
            ExerciseCard(
                name = next.title(data),
                kg = next.weightKg,
                // Shown as the arm this set is for; the arrows swap it with the pair's other arm.
                arms = if (next.hand == Hand.Left) Arms.LeftThenRight else Arms.RightThenLeft,
                onWeight = { kg -> onWeight(i, kg) },
                onArms = { onArm(i) },
                header = "Up next · Set ${i + 1} of ${run.sets.size}",
                note = if (pair != null) "Then ${armLabel(pair.hand).lowercase()}" else null,
                highlighted = true,
                heroHeight = 168.dp,
            )
            val later = run.sets.drop(i + 1).take(3)
            if (later.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                CapsHeader("Then", Modifier.padding(start = 4.dp))
                later.forEach { s ->
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        ExerciseArt(s.title(data), 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(s.title(data), style = textStyle(14.5.sp, FontWeight.Medium, c.text), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        Dot(armColor(s.hand), 7.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(listOfNotNull(s.hand.label, s.weightKg?.let { kgText(it) }).joinToString(" · "),
                            style = textStyle(14.sp, FontWeight.Normal, c.text2), maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
    }
}

/** Counting down to the set: the drawing, which arm and weight, and the seconds. Tap anywhere to start now. */
@Composable
private fun RepCountdown(run: RepRun, data: MeasureSnapshot, onWeight: (Int, Double) -> Unit) {
    val c = measureColors()
    val set = run.sets.getOrNull(run.countingIndex) ?: return
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    // A short screen gives the drawing less room, never the number.
    val hero = (maxHeight * 0.32f).coerceIn(120.dp, 260.dp)
    val narrow = maxWidth < 360.dp
    Column(Modifier.fillMaxSize().clickable(onClickLabel = "Start now") { run.startNow() }, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(4.dp))
        ExerciseHero(set.title(data), set.hand, Modifier.fillMaxWidth().height(hero), radius = 28.dp)
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(set.title(data), style = textStyle(21.sp, FontWeight.Bold, c.text, (-0.3).sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                ArmChip(set.hand)
            }
            if (set.weightKg != null && !narrow) {
                Spacer(Modifier.width(8.dp))
                WeightStepper(set.weightKg) { kg -> onWeight(run.countingIndex, kg) }
            }
        }
        if (set.weightKg != null && narrow) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth()) { WeightStepper(set.weightKg) { kg -> onWeight(run.countingIndex, kg) } }
        }
        Spacer(Modifier.weight(1f))
        AnimatedContent(
            targetState = run.countdown,
            transitionSpec = { (scaleIn(spring(dampingRatio = 0.8f), initialScale = 0.85f) + fadeIn()) togetherWith fadeOut() },
            label = "countdown",
        ) { n ->
            Text(if (n > 0) "$n" else "Go", style = textStyle(if (narrow) 96.sp else 120.sp, FontWeight.Bold, c.text, (-4).sp))
        }
        Text("Tap to start now", style = textStyle(15.sp, FontWeight.Medium, c.text2))
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SeenCard(run, Modifier.size(width = 60.dp, height = 80.dp))
            Spacer(Modifier.width(12.dp))
            TrackingPill(run.tracking, counting = false)
        }
    }
    }
}

/** Counting: the set as a big card (tap it to finish the set), the next sets peeking out above it. */
@Composable
private fun CardStack(run: RepRun, data: MeasureSnapshot, onWeight: (Int, Double) -> Unit) {
    val c = measureColors()
    val position = run.countingIndex
    val counting = run.sets.getOrNull(position) ?: return
    val next = run.sets.drop(position + 1).take(2)
    Box(Modifier.fillMaxSize().padding(top = 4.dp, bottom = 8.dp)) {
        next.getOrNull(1)?.let { PeekCard(it, data, Modifier.padding(horizontal = 30.dp)) }
        next.getOrNull(0)?.let { PeekCard(it, data, Modifier.padding(horizontal = 15.dp, vertical = 0.dp).padding(top = 20.dp)) }
        val top = when (next.size) { 0 -> 0.dp; 1 -> 22.dp; else -> 42.dp }
        OutlinedCard(Modifier.padding(top = top).fillMaxSize(), onClick = { run.finishSet() }, radius = 26.dp, color = c.card) {
            CountingCard(run, counting, position, next.firstOrNull(), data, onWeight)
        }
    }
}

@Composable
private fun PeekCard(set: RepSet, data: MeasureSnapshot, modifier: Modifier) {
    val c = measureColors()
    Box(modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(c.raised)
        .border(BorderStroke(1.dp, c.border), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))) {
        Text(listOfNotNull(set.title(data), set.weightKg?.let { kgText(it) }, armLabel(set.hand)).joinToString(" · "),
            style = textStyle(13.sp, FontWeight.SemiBold, c.text2), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
}

@Composable
private fun CountingCard(run: RepRun, set: RepSet, position: Int, next: RepSet?, data: MeasureSnapshot, onWeight: (Int, Double) -> Unit) {
    val c = measureColors()
    val handColor = if (set.hand == Hand.Left) c.left else c.right
    var editWeight by remember { mutableStateOf(false) }
    if (editWeight && set.weightKg != null) {
        WeightDialog(set.weightKg, onDone = { kg -> editWeight = false; onWeight(position, kg) }, onDismiss = { editWeight = false },
            note = "Also for the next arm, and kept in the plan for next time.")
    }
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ExerciseHero(set.title(data), set.hand, Modifier.size(92.dp), radius = 18.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Set ${position + 1} of ${run.sets.size}", style = textStyle(13.5.sp, FontWeight.SemiBold, c.link))
                Text(set.title(data), style = textStyle(19.sp, FontWeight.Bold, c.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ArmChip(set.hand)
                    if (set.weightKg != null) {
                        Spacer(Modifier.width(8.dp))
                        WeightChip(set.weightKg) { editWeight = true }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        val shown = run.resumedFrom + run.count
        AnimatedContent(
            targetState = shown,
            transitionSpec = { (scaleIn(spring(dampingRatio = 0.55f), initialScale = 0.8f) + fadeIn()) togetherWith fadeOut() },
            label = "reps",
        ) { n ->
            Text("$n", style = textStyle(124.sp, FontWeight.Bold, c.blue, (-4).sp),
                modifier = Modifier.semantics { contentDescription = "$n reps" })
        }
        Text(if (run.resumedFrom > 0) "reps · ${run.resumedFrom} before the break" else "reps", style = textStyle(17.sp, FontWeight.SemiBold, c.text2))
        Spacer(Modifier.height(6.dp))
        Text(
            next?.let { "Next: " + if (it.exerciseId == set.exerciseId && it.weightKg == set.weightKg) armLabel(it.hand) else "${it.title(data)} · ${armLabel(it.hand)}" }
                ?: "Last set",
            style = textStyle(16.sp, FontWeight.Medium, c.text2),
        )
        Spacer(Modifier.weight(1f))
        val tempo = run.marks.filter { it.durationMs > 0 }.takeLast(5).map { it.durationMs }.average().takeIf { !it.isNaN() }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Text("${run.elapsed.toInt() / 60}:${"%02d".format(run.elapsed.toInt() % 60)}", style = textStyle(15.sp, FontWeight.SemiBold, c.text))
            Text(tempo?.let { "${"%.1f".format(Locale.US, it / 1000)} s/rep" } ?: "– s/rep", style = textStyle(15.sp, FontWeight.SemiBold, c.text))
            TrackingPill(run.tracking, counting = true)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SeenCard(run, Modifier.size(width = 66.dp, height = 88.dp))
            Spacer(Modifier.width(10.dp))
            // The last few seconds, so each rep stays readable however long the set runs.
            val from = (run.elapsed - LIVE_WINDOW_SEC).coerceAtLeast(0.0)
            val recent = run.signal.filter { it.t >= from }.map { ForcePoint(it.t - from, it.kg) }
            LiveCurve(recent, LIVE_WINDOW_SEC.toInt(), handColor, c.divider, Modifier.weight(1f).height(88.dp))
        }
        Spacer(Modifier.height(10.dp))
        val hint = if (run.count == 0) "Counting shows after your 3rd rep. Keep the weight in the camera's view." else null
        Text(listOfNotNull("Tap the card to finish this set", hint).joinToString("\n"),
            style = textStyle(13.5.sp, FontWeight.Medium, c.text3), textAlign = TextAlign.Center)
        if (run.cameraFps in 1 until SLOW_CAMERA_FPS) {
            Text("Camera at ${run.cameraFps} frames/s. More light lets it see quick reps.",
                style = textStyle(12.5.sp, FontWeight.Normal, RepAmber), textAlign = TextAlign.Center)
        }
    }
}

/** While the camera is being found or woken: what comes first, so the wait has something to look at. */
@Composable
private fun FirstUp(run: RepRun, data: MeasureSnapshot) {
    val c = measureColors()
    val set = run.set ?: run.sets.firstOrNull() ?: return
    Spacer(Modifier.height(4.dp))
    ExerciseHero(set.title(data), set.hand, Modifier.fillMaxWidth().height(180.dp), radius = 28.dp)
    Spacer(Modifier.height(12.dp))
    Text(set.title(data), style = textStyle(20.sp, FontWeight.Bold, c.text), textAlign = TextAlign.Center)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        ArmChip(set.hand)
        set.weightKg?.let {
            Spacer(Modifier.width(8.dp))
            Text(kgText(it), style = textStyle(14.sp, FontWeight.SemiBold, c.text),
                modifier = Modifier.clip(CircleShape).background(c.raised).padding(horizontal = 11.dp, vertical = 5.dp))
        }
    }
}

@Composable
private fun Finding(link: CamClient.Link, run: RepRun, data: MeasureSnapshot) {
    val c = measureColors()
    FirstUp(run, data)
    Spacer(Modifier.height(36.dp))
    CircularProgressIndicator(color = c.blue, strokeWidth = 4.dp, modifier = Modifier.size(40.dp))
    Spacer(Modifier.height(18.dp))
    Text(link.label, style = textStyle(18.sp, FontWeight.SemiBold, c.text), textAlign = TextAlign.Center)
    Spacer(Modifier.height(10.dp))
    Text(
        "On your second phone, open Grippy → Settings → Camera phone and turn on “Use this phone as the camera”. " +
            "After that it waits by itself, even locked.",
        style = textStyle(13.5.sp, FontWeight.Normal, c.text2), textAlign = TextAlign.Center,
    )
}

@Composable
private fun WakingUp(seconds: Int, run: RepRun, data: MeasureSnapshot) {
    val c = measureColors()
    FirstUp(run, data)
    Spacer(Modifier.height(36.dp))
    CircularProgressIndicator(color = c.blue, strokeWidth = 4.dp, modifier = Modifier.size(40.dp))
    Spacer(Modifier.height(18.dp))
    Text("Waking the camera…", style = textStyle(18.sp, FontWeight.SemiBold, c.text), textAlign = TextAlign.Center)
    if (seconds >= 8) {
        Spacer(Modifier.height(10.dp))
        Text(
            "It is taking a while. Wake the camera phone by hand once and open Grippy on it; " +
                "then check Settings → Camera phone there, which lists what still needs allowing.",
            style = textStyle(13.5.sp, FontWeight.Normal, c.text2), textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TrackingPill(tracking: Tracking, counting: Boolean) {
    val c = measureColors()
    val context = LocalContext.current
    val camera = remember { CamClient.get(context) }
    // The camera phone only offers an update when Grippy is opened on it like any app, which nobody does on a
    // phone that is woken as a camera: so this phone says it.
    val olderCamera = camera.status?.protocol?.let { it < app.grippy.camera.CamLink.PROTOCOL } == true
    val (text, color) = when {
        olderCamera -> "The camera phone has an older Grippy: open Grippy on it and accept the update" to RepAmber
        tracking == Tracking.Weight -> "Following the weight" to RepGreen
        tracking == Tracking.Hand -> "Hand found" to RepGreen
        tracking == Tracking.Motion && counting -> "No weight seen: following any movement" to RepAmber
        counting -> "Can't see the weight: move the camera so the plates are in the picture" to RepAmber
        else -> "Put the weight in the camera's view" to c.text3
    }
    Row(Modifier.clip(CircleShape).background(c.raised).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(color, 8.dp)
        Spacer(Modifier.width(7.dp))
        Text(text, style = textStyle(13.sp, FontWeight.SemiBold, c.text))
    }
}

/**
 * What the camera sees: a very small picture (enough to check the framing, with the camera phone's screen
 * facing away) with what it takes for the weight ringed, and whether it is locked. A tap opens it large, to lock
 * the weight by tapping it there ([WeightDialog]).
 */
@Composable
private fun SeenCard(run: RepRun, modifier: Modifier = Modifier) {
    var picking by remember { mutableStateOf(false) }
    val view = run.view
    val locked = run.weight?.locked == true
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF101114))
            .clickable(enabled = view != null, onClickLabel = "Open the camera's picture") { picking = true },
        contentAlignment = Alignment.Center,
    ) {
        if (view != null) {
            CameraThumb(view, Modifier.fillMaxSize())
            WeightRing(view, run.weight, Modifier.fillMaxSize())
        }
        if (run.seen == null) {
            if (view == null) Text("Camera view", style = textStyle(11.sp, FontWeight.Medium, Color(0x80FFFFFF)))
        } else {
            HandOverlay(run.seen, run.aspect, if (run.tracking == Tracking.Hand) RepGreen else RepAmber, Modifier.fillMaxSize().padding(if (view == null) 6.dp else 0.dp), strokeDp = 2f)
        }
        if (view != null) {
            // Along the top: the weight hangs low in the picture, and the label must not hide its ring.
            Text(
                if (locked) "Locked" else "Tap to lock", style = textStyle(9.sp, FontWeight.SemiBold, if (locked) Color.Black else Color.White), textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().background(if (locked) RepGreen else Color(0x99000000)).padding(vertical = 2.dp),
            )
        }
    }
    if (picking) WeightDialog(run) { picking = false }
}

/** How the camera's upright picture is shaped: cells across and down. */
private fun CamEvent.View.shape(): Pair<Int, Int> =
    if (quarters % 2 == 1) WeightTuning.FLOW_H to WeightTuning.FLOW_W else WeightTuning.FLOW_W to WeightTuning.FLOW_H

/**
 * Between sets: the camera's picture, large, with the ring on what it takes for the weight. Tapping the weight in the
 * picture locks it ([CamCommand.Pick]); locked, the camera follows and counts only that and takes nothing else in the
 * room for it, until the camera phone is moved. On 3 Dec 2026 the box jumped from the plates to a bag across the room
 * in the middle of a set, and the person asked for a lock; the next day they waited 19 minutes for the camera's own
 * guess to land on the weight, because nothing here said they could simply tap it. So the picture is big, comes first,
 * and the line under it says what to do.
 */
@Composable
private fun WeightLock(run: RepRun, maxPictureHeight: Dp) {
    val view = run.view ?: return
    val lock = rememberLock(run)
    OutlinedCard(radius = 22.dp) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            FittedPicture(run, view, lock, maxPictureHeight)
            Spacer(Modifier.height(10.dp))
            LockWords(run, lock)
        }
    }
}

/** The picture as wide as there is room for, in its own shape, and no taller than [maxHeight]. */
@Composable
private fun FittedPicture(run: RepRun, view: CamEvent.View, lock: LockState, maxHeight: Dp) {
    val (across, down) = view.shape()
    val ratio = across.toFloat() / down
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        WeightPicture(run, view, lock, Modifier.width(minOf(maxWidth, maxHeight * ratio)).aspectRatio(ratio))
    }
}

/** What the lock controls keep between taps: where the finger last landed, and whether that tap reached the camera phone. */
private class LockState(private val camera: CamClient) {
    var tapped by mutableStateOf<Offset?>(null)
    var failed by mutableStateOf(false)
    fun send(command: CamCommand) { failed = !camera.send(command) }
}

@Composable
private fun rememberLock(run: RepRun): LockState {
    val context = LocalContext.current
    val lock = remember { LockState(CamClient.get(context)) }
    // The camera phone has said something since: it is connected again.
    LaunchedEffect(run.weight) { lock.failed = false }
    // The finger's ring shows for a moment; then the camera's own ring says where the lock is.
    LaunchedEffect(lock.tapped) { if (lock.tapped != null) { delay(1200); lock.tapped = null } }
    return lock
}

/** The camera phone's app version (0: not known yet). Under 5 it cannot lock or say what it locked; under 4 it cannot take a tap. */
@Composable
private fun cameraProtocol(run: RepRun): Int {
    val context = LocalContext.current
    val camera = remember { CamClient.get(context) }
    return run.cameraProtocol.takeIf { it > 0 } ?: camera.status?.protocol ?: 0
}

/**
 * The camera's picture with its ring; a tap on it locks what is at that point ([CamCommand.Pick]) and shows a white
 * ring where the finger landed. [modifier] gives it the picture's own shape.
 */
@Composable
private fun WeightPicture(run: RepRun, view: CamEvent.View, lock: LockState, modifier: Modifier = Modifier) {
    val canTap = cameraProtocol(run) !in 1..3
    val (uw, uh) = view.shape()
    val mirror = view.mirror
    Box(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xFF101114))
            .semantics { contentDescription = "What the camera sees. Tap your weight to lock it." }
            .pointerInput(mirror, uw, uh, canTap) {
                if (!canTap) return@pointerInput
                detectTapGestures { at ->
                    // The picture is fitted into the box, centred (as CameraThumb draws it).
                    val k = minOf(size.width.toFloat() / uw, size.height.toFloat() / uh)
                    val u = ((at.x - (size.width - uw * k) / 2) / (uw * k)).coerceIn(0f, 1f)
                    val v = ((at.y - (size.height - uh * k) / 2) / (uh * k)).coerceIn(0f, 1f)
                    lock.tapped = at
                    // The camera's own picture is not mirrored; the one shown here is, for the front camera.
                    lock.send(CamCommand.Pick(if (mirror) 1 - u else u, v))
                }
            },
    ) {
        CameraThumb(view, Modifier.fillMaxSize())
        val tapped = lock.tapped
        if (tapped == null) {
            WeightRing(view, run.weight, Modifier.fillMaxSize())
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color(0xB3000000), 16.dp.toPx(), tapped, style = Stroke(width = 6.dp.toPx()))
                drawCircle(Color.White, 16.dp.toPx(), tapped, style = Stroke(width = 3.dp.toPx()))
            }
        }
    }
}

/** Green and amber dark enough to read as text on a light card; the bright ones on a dark one. */
@Composable
private fun okInk() = if (measureColors().dark) RepGreen else Color(0xFF1A7F37)

@Composable
private fun warnInk() = if (measureColors().dark) RepAmber else Color(0xFFA35200)

/** What the lock is doing and what to do, in one headline and a line under it, and the one button that helps, if any. */
@Composable
private fun LockWords(run: RepRun, lock: LockState) {
    val c = measureColors()
    val protocol = cameraProtocol(run)
    val weight = run.weight
    val locked = weight?.locked == true
    val seen = weight?.seen == true
    val (title, color, body) = when {
        protocol in 1..3 -> Triple("Update Grippy on the camera phone", warnInk(),
            "Its Grippy is too old to lock your weight from here. Open Grippy on it and accept the update.")
        protocol == 4 -> Triple("Update Grippy on the camera phone", warnInk(),
            "Open Grippy on it and accept the update. Until then, tapping your weight still locks it, but this phone can't show the lock.")
        lock.failed -> Triple("Camera phone not connected", warnInk(),
            "Your tap didn't reach it. Wait a moment, then tap your weight again.")
        locked && seen -> Triple("Locked on your weight", okInk(),
            "Only that is counted, until the camera phone is moved. To lock something else, tap it.")
        locked -> Triple("Locked, but out of sight", warnInk(),
            "Put the weight back where it was, or tap it in the picture again.")
        seen -> Triple("Tap your weight in the picture", c.text,
            "The white ring is only the camera's guess.")
        else -> Triple("Tap your weight in the picture", c.text,
            "The camera then follows and counts only that.")
    }
    Text(title, style = textStyle(18.sp, FontWeight.Bold, color, (-0.2).sp))
    Spacer(Modifier.height(3.dp))
    Text(body, style = textStyle(14.sp, FontWeight.Normal, c.text2))
    if (protocol !in 1..4 && (locked || seen)) {
        Spacer(Modifier.height(10.dp))
        if (locked) LockChip("Unlock", c.raised, c.text) { lock.send(CamCommand.Lock(false)) }
        else LockChip("Lock what's ringed", RepGreen, Color.Black) { lock.send(CamCommand.Lock(true)) }
    }
}

@Composable
private fun LockChip(text: String, fill: Color, ink: Color, onClick: () -> Unit) {
    Text(
        text, style = textStyle(15.sp, FontWeight.SemiBold, ink), maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(fill).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

/** While counting down or counting: the camera's picture large, with the same tap-to-lock and words as between sets. */
@Composable
private fun WeightDialog(run: RepRun, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        text = { WeightDialogContent(run) },
    )
}

/** The dialog's inside (also rendered on its own for screenshots). */
@Composable
internal fun WeightDialogContent(run: RepRun) {
    val c = measureColors()
    val lock = rememberLock(run)
    // A standing camera's picture would be taller than a short screen.
    val maxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.45f).dp
    Column {
        val view = run.view
        if (view == null) {
            Text("No picture from the camera phone yet.", style = textStyle(14.sp, FontWeight.Normal, c.text2))
        } else {
            FittedPicture(run, view, lock, maxHeight)
            Spacer(Modifier.height(12.dp))
            LockWords(run, lock)
        }
    }
}

/**
 * The ring on the weight, over a [CameraThumb] in the same box: white while it is the camera's own guess, green and
 * doubled once the person has locked it. A dark edge keeps it visible on a light wall and on the black plates.
 */
@Composable
private fun WeightRing(view: CamEvent.View, weight: CamEvent.Weight?, modifier: Modifier = Modifier) {
    val box = weight?.box?.takeIf { weight.seen && it.size >= 4 } ?: return
    val (uw, uh) = view.shape()
    Canvas(modifier) {
        // The picture is fitted into the box, centred.
        val k = minOf(size.width / uw, size.height / uh)
        val w = uw * k; val h = uh * k
        val left = if (view.mirror) 1 - box[2] else box[0]
        val right = if (view.mirror) 1 - box[0] else box[2]
        val centre = Offset((size.width - w) / 2 + (left + right) / 2 * w, (size.height - h) / 2 + (box[1] + box[3]) / 2 * h)
        val radius = (maxOf((right - left) * w, (box[3] - box[1]) * h) / 2 + 2.dp.toPx()).coerceAtLeast(6.dp.toPx())
        val line = (radius / 6).coerceIn(1.5.dp.toPx(), 3.dp.toPx())
        val color = if (weight.locked) RepGreen else Color.White
        val rings = if (weight.locked) listOf(radius, radius + line * 2.2f) else listOf(radius)
        rings.forEach { drawCircle(Color(0xB3000000), it, centre, style = Stroke(width = line * 2.2f)) }
        rings.forEach { drawCircle(color, it, centre, style = Stroke(width = line)) }
    }
}

/** The camera's small picture, upright, fitted into the box, with the followed tiles tinted. */
@Composable
private fun CameraThumb(view: CamEvent.View, modifier: Modifier = Modifier) {
    val w = WeightTuning.FLOW_W
    val h = WeightTuning.FLOW_H
    if (view.luma.size < w * h) return
    val turned = view.quarters % 2 == 1
    val uw = if (turned) h else w
    val uh = if (turned) w else h
    // Where a buffer cell lands in the upright picture.
    fun place(bx: Int, by: Int): Pair<Int, Int> {
        val (x, y) = when (view.quarters) {
            1 -> (h - 1 - by) to bx
            2 -> (w - 1 - bx) to (h - 1 - by)
            3 -> by to (w - 1 - bx)
            else -> bx to by
        }
        return (if (view.mirror) uw - 1 - x else x) to y
    }
    val bitmap = remember(view) {
        val pixels = IntArray(uw * uh)
        for (by in 0 until h) for (bx in 0 until w) {
            val v = view.luma[by * w + bx].toInt() and 0xFF
            val (x, y) = place(bx, by)
            pixels[y * uw + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        if (view.tiles.size >= WeightTuning.TILES) {
            // Each cell takes the strongest tile over it; the followed movement shows green.
            for (by in 0 until h) for (bx in 0 until w) {
                var best = 0
                val r0 = maxOf(0, (by - WeightTuning.TILE) / WeightTuning.TILE_STEP + 1)
                val c0 = maxOf(0, (bx - WeightTuning.TILE) / WeightTuning.TILE_STEP + 1)
                for (r in r0..minOf(WeightTuning.TILES_Y - 1, by / WeightTuning.TILE_STEP))
                    for (c in c0..minOf(WeightTuning.TILES_X - 1, bx / WeightTuning.TILE_STEP))
                        best = maxOf(best, view.tiles[r * WeightTuning.TILES_X + c].toInt() and 0xFF)
                if (best < 90) continue
                val (x, y) = place(bx, by)
                val grey = pixels[y * uw + x] and 0xFF
                val k = (best - 90) / 165f * 0.6f
                val red = (grey * (1 - k) + 0x30 * k).toInt()
                val green = (grey * (1 - k) + 0xD1 * k).toInt()
                val blue = (grey * (1 - k) + 0x58 * k).toInt()
                pixels[y * uw + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        android.graphics.Bitmap.createBitmap(pixels, uw, uh, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    androidx.compose.foundation.Image(bitmap, contentDescription = "What the camera sees", modifier = modifier,
        contentScale = androidx.compose.ui.layout.ContentScale.Fit, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
}

/** Seconds of movement the live curve shows. */
private const val LIVE_WINDOW_SEC = 12.0

/** Below this the camera phone misses the turn of a rep that takes under a second. */
private const val SLOW_CAMERA_FPS = 20

/** After the session: every set's count (it can be corrected), and — when not known yet — the exercise. */
@Composable
fun RepReviewScreen(nav: MeasureNavigator, run: RepRun) {
    val c = measureColors()
    val store = rememberMeasureStore()
    val data = store.collect()
    val settings = LocalSettingsStore.current
    val scope = rememberCoroutineScope()
    val needsExercise = run.results.values.any { it.set.exerciseId == null }
    var picked by remember { mutableStateOf<Long?>(null) }
    var newName by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<RepRun.Result?>(null) }
    BackHandler { confirmDiscard = true }
    editing?.let { result ->
        WeightDialog(result.weightKg ?: 0.0, onDone = { kg -> result.weightKg = kg; editing = null }, onDismiss = { editing = null })
    }

    val done = run.results.keys.sorted().mapNotNull { i -> run.results[i] }
    val canSave = !saving && done.isNotEmpty() && (!needsExercise || picked != null || newName.isNotBlank())

    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        TopBar("Result", onBack = { confirmDiscard = true })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(if (run.planId != null) "Workout" else run.planName ?: "Reps", style = textStyle(26.sp, FontWeight.Bold, c.text, (-0.5).sp))
            Text("${longDate(run.startedAt)} · ${done.size} sets · ${done.sumOf { it.reps }} reps", style = textStyle(13.sp, FontWeight.Normal, c.text2))
            Spacer(Modifier.height(15.dp))
            done.forEach { result ->
                val set = result.set
                val color = if (set.hand == Hand.Left) c.left else c.right
                OutlinedCard(radius = 24.dp) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ExerciseHero(set.title(data), set.hand, Modifier.size(60.dp), radius = 14.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(set.title(data), style = textStyle(15.5.sp, FontWeight.SemiBold, c.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(5.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Dot(color, 8.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(set.hand.label, style = textStyle(13.5.sp, FontWeight.Medium, c.text2))
                                    result.weightKg?.let { kg ->
                                        Spacer(Modifier.width(8.dp))
                                        WeightChip(kg) { editing = result }
                                    }
                                }
                            }
                            Stepper("−", "One rep fewer", enabled = result.reps > 0) { result.reps-- }
                            Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) {
                                ValueWithUnit("${result.reps}", "reps", 26.sp, c.text, c.text2)
                            }
                            Stepper("+", "One rep more", enabled = true) { result.reps++ }
                        }
                        Spacer(Modifier.height(8.dp))
                        LiveCurve(result.signal, maxOf(1, ceil(result.signal.lastOrNull()?.t ?: 1.0).toInt()), color, c.divider,
                            Modifier.fillMaxWidth().height(44.dp))
                        Spacer(Modifier.height(6.dp))
                        val seconds = RepRun.secondsToSave(result)
                        val tempo = if (result.reps > 0) "${"%.1f".format(Locale.US, result.seconds / result.reps)} s/rep" else "–"
                        val camera = if (result.reps != result.marks.size) " · camera counted ${result.marks.size}" else ""
                        Text("$seconds s · $tempo · from ${when (result.tracking) { Tracking.Hand -> "your hand"; Tracking.Weight -> "the weight"; else -> "movement" }}$camera",
                            style = textStyle(12.5.sp, FontWeight.Normal, c.text3))
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Text("Wrong count? Fix it with − and + before saving.", style = textStyle(12.5.sp, FontWeight.Normal, c.text3))
            if (needsExercise) {
                Spacer(Modifier.height(18.dp))
                ExerciseChooser(data, null, picked, newName, onPick = { picked = it; newName = "" }, onName = { newName = it; if (it.isNotBlank()) picked = null })
            }
            Spacer(Modifier.height(20.dp))
        }
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            PrimaryButton(if (saving) "Saving…" else "Save", enabled = canSave, onClick = {
                saving = true
                scope.launch {
                    val chosen = if (needsExercise) picked ?: store.addExercise(newName, run.folderId) else null
                    // Both arms of one exercise share a session, as with the scale.
                    val sessions = HashMap<Long, String>()
                    val rows = done.map { r ->
                        val exerciseId = r.set.exerciseId ?: chosen!!
                        val session = sessions.getOrPut(exerciseId) { java.util.UUID.randomUUID().toString() }
                        MeasurementEntity.fromReps(exerciseId, session, r.set.hand, RepRun.secondsToSave(r), r.takenAt,
                            r.signal, r.reps, r.marks, settings.bodyWeightKg, r.weightKg)
                    }
                    store.save(rows)
                    val exercises = rows.map { it.exerciseId }.distinct()
                    // The workout goes back to its cards (they show today's sets); a lone count to its exercise.
                    if (run.planId == null && exercises.size == 1) nav.showExercise(exercises.single()) else nav.closeRun()
                }
            })
            TextButton(onClick = { confirmDiscard = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Discard", style = textStyle(14.sp, FontWeight.Medium, c.text2))
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard this session?") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; nav.pop() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun Stepper(sign: String, label: String, enabled: Boolean, size: Dp = 34.dp, onClick: () -> Unit) {
    val c = measureColors()
    Box(
        Modifier.size(size).clip(CircleShape).background(c.raised).clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(sign, style = textStyle(20.sp, FontWeight.SemiBold, if (enabled) c.text else c.text3))
    }
}

private const val KG_STEP = 0.5

/** "− 5 kg +": steps the weight by half a kilo. */
@Composable
internal fun WeightStepper(kg: Double, onChange: (Double) -> Unit) {
    val c = measureColors()
    Row(Modifier.clip(CircleShape).background(c.raised), verticalAlignment = Alignment.CenterVertically) {
        Stepper("−", "Lighter", enabled = kg > 0, size = 46.dp) { onChange((kg - KG_STEP).coerceAtLeast(0.0)) }
        Text(kgText(kg), style = textStyle(17.sp, FontWeight.Bold, c.text), textAlign = TextAlign.Center, modifier = Modifier.width(64.dp))
        Stepper("+", "Heavier", enabled = true, size = 46.dp) { onChange(kg + KG_STEP) }
    }
}

/** The weight as a chip that opens [WeightDialog]. */
@Composable
internal fun WeightChip(kg: Double, onClick: () -> Unit) {
    val c = measureColors()
    Text("${kgText(kg)} ✎", style = textStyle(14.sp, FontWeight.SemiBold, c.link),
        modifier = Modifier.clip(CircleShape).background(c.raised).clickable(onClick = onClick)
            .semantics { contentDescription = "Weight ${kgText(kg)}, tap to change" }
            .padding(horizontal = 11.dp, vertical = 5.dp))
}

@Composable
internal fun WeightDialog(kg: Double, onDone: (Double) -> Unit, onDismiss: () -> Unit, note: String? = null) {
    val c = measureColors()
    var value by remember { mutableStateOf(kg) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Weight") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(kgText(value), style = textStyle(44.sp, FontWeight.Bold, c.text))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(-2.5, -0.5, 0.5, 2.5).forEach { step ->
                        val label = (if (step > 0) "+" else "−") + kgText(kotlin.math.abs(step)).removeSuffix(" kg")
                        Box(Modifier.size(width = 58.dp, height = 44.dp).clip(RoundedCornerShape(12.dp)).background(c.raised)
                            .clickable { value = (value + step).coerceAtLeast(0.0) }, contentAlignment = Alignment.Center) {
                            Text(label, style = textStyle(16.sp, FontWeight.SemiBold, c.link))
                        }
                    }
                }
                if (note != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(note, style = textStyle(12.5.sp, FontWeight.Normal, c.text3), textAlign = TextAlign.Center)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(value) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
