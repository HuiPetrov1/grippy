// SPDX-License-Identifier: MPL-2.0
// Grippy: one exercise as a big card — its drawing, the weight with − and + at the side, the arm
// with arrows, and Start. Used by the Workout tab and between sets. Not part of upstream.

package app.grippy.measure

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion
import java.util.Calendar

/** The ground the drawings are made on; the card's picture area always has it, in light and dark. */
internal val ArtGround = Color(0xFF1B1B20)

/** The blue the drawings mark the movement with. */
private val ArtBlue = Color(0xFF4DA3FF)

/** Weight steps on the card. */
internal const val CARD_KG_STEP = 0.5

/** The colour an arm is marked with everywhere: green left, red right. */
@Composable
internal fun armColor(hand: Hand): Color = if (hand == Hand.Left) measureColors().left else measureColors().right

/**
 * One exercise as a big card. [onStart] null: no Start button on the card (between sets the screen's own
 * Start does it). [header] sits above the name ("Up next · Set 2 of 8"); [note] below it (last time, today).
 */
@Composable
internal fun ExerciseCard(
    name: String,
    /** Null: no weight given (a count started without a plan); the drawing takes the whole width. */
    kg: Double?,
    arms: Arms,
    onWeight: (Double) -> Unit,
    onArms: (Arms) -> Unit,
    modifier: Modifier = Modifier,
    onStart: (() -> Unit)? = null,
    header: String? = null,
    note: String? = null,
    badge: String? = null,
    menu: (@Composable () -> Unit)? = null,
    highlighted: Boolean = false,
    heroHeight: Dp = 196.dp,
) {
    val c = measureColors()
    var editing by remember { mutableStateOf(false) }
    if (editing && kg != null) {
        WeightDialog(kg, onDone = { editing = false; onWeight(it) }, onDismiss = { editing = false })
    }
    OutlinedCard(modifier, radius = 28.dp, borderColor = if (highlighted) c.blue.copy(alpha = .6f) else null) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth().height(heroHeight)) {
                ExerciseHero(name, arms.first, Modifier.weight(1f).fillMaxHeight(), badge)
                if (kg != null) {
                    Spacer(Modifier.width(10.dp))
                    SideWeight(kg, onWeight, onEdit = { editing = true }, Modifier.width(86.dp).fillMaxHeight())
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    if (header != null) {
                        Text(header, style = textStyle(13.5.sp, FontWeight.SemiBold, c.link))
                        Spacer(Modifier.height(2.dp))
                    }
                    Text(name, style = textStyle(21.sp, FontWeight.Bold, c.text, (-0.3).sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (note != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(note, style = textStyle(14.sp, FontWeight.Normal, c.text2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                menu?.invoke()
            }
            Spacer(Modifier.height(12.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // A narrow phone keeps the arm readable: Start becomes a round button.
                val compact = maxWidth < 300.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ArmSwitch(arms, onArms, Modifier.weight(1f))
                    if (onStart != null) {
                        Spacer(Modifier.width(10.dp))
                        StartButton(onStart, compact, name)
                    }
                }
            }
        }
    }
}

/**
 * The exercise's drawing, large. It is drawn for the right arm and turns over for the left. An exercise
 * without a drawing gets the same dark tile with a dumbbell, so the card still looks finished.
 */
@Composable
internal fun ExerciseHero(name: String, hand: Hand?, modifier: Modifier = Modifier, badge: String? = null, radius: Dp = 20.dp) {
    val reduce = rememberReduceMotion()
    val turn by animateFloatAsState(
        targetValue = if (hand == Hand.Left) -1f else 1f,
        animationSpec = if (reduce) snap() else Motion.state(false),
        label = "arm",
    )
    val art = exerciseArt(name)
    BoxWithConstraints(modifier.clip(RoundedCornerShape(radius)).background(ArtGround), contentAlignment = Alignment.Center) {
        // The drawings are square on the tile's own colour: a wide box shows all of it rather than cut the hand off.
        val wide = maxWidth > maxHeight * 1.3f
        if (art != null && wide) {
            Box(Modifier.fillMaxHeight().aspectRatio(1f)) {
                Image(painterResource(art), contentDescription = name, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = turn })
                // The drawing's own edge is a shade off the tile: feather it in.
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0f to ArtGround, 0.1f to Color.Transparent, 0.9f to Color.Transparent, 1f to ArtGround,
                )))
            }
        } else if (art != null) {
            Image(
                painterResource(art), contentDescription = name, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = turn },
            )
        } else {
            Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(ArtBlue.copy(alpha = .16f), Color.Transparent))))
            Icon(Icons.Outlined.FitnessCenter, contentDescription = name, tint = ArtBlue, modifier = Modifier.size(56.dp))
        }
        if (badge != null) {
            Text(
                "✓ $badge", style = textStyle(12.5.sp, FontWeight.SemiBold, Color.White),
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clip(CircleShape)
                    .background(Color(0xCC0E3B1C)).padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

/** The weight at the side of the card: + on top, the kilos (tap for bigger steps), − below. */
@Composable
internal fun SideWeight(kg: Double, onChange: (Double) -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val c = measureColors()
    val reduce = rememberReduceMotion()
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(c.raised), horizontalAlignment = Alignment.CenterHorizontally) {
        StepBox(Icons.Filled.Add, "Heavier", enabled = true, Modifier.weight(1f)) { onChange(kg + CARD_KG_STEP) }
        Column(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Change the weight") { onEdit() }
                .semantics { contentDescription = "Weight ${kgText(kg)}" }.padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = kg,
                transitionSpec = {
                    if (reduce) fadeIn(Motion.state(true)) togetherWith fadeOut(Motion.state(true))
                    else {
                        val up = targetState > initialState
                        (slideInVertically(Motion.state(false)) { if (up) it / 2 else -it / 2 } + fadeIn(Motion.state(false))) togetherWith
                            (slideOutVertically(Motion.state(false)) { if (up) -it / 2 else it / 2 } + fadeOut(Motion.state(false)))
                    }
                },
                label = "kg",
            ) { value ->
                Text(kgText(value).removeSuffix(" kg"), style = textStyle(30.sp, FontWeight.Bold, c.text, (-0.8).sp), maxLines = 1)
            }
            Text("kg", style = textStyle(13.sp, FontWeight.SemiBold, c.text2))
        }
        StepBox(Icons.Filled.Remove, "Lighter", enabled = kg > 0, Modifier.weight(1f)) { onChange((kg - CARD_KG_STEP).coerceAtLeast(0.0)) }
    }
}

@Composable
private fun StepBox(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = measureColors()
    Box(
        modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick, role = Role.Button).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(if (c.dark) c.raisedHigh else c.card), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (enabled) c.link else c.text3, modifier = Modifier.size(24.dp))
        }
    }
}

/** "‹ ● Left arm ›": either arrow (or the label) switches to the other arm. */
@Composable
internal fun ArmSwitch(arms: Arms, onArms: (Arms) -> Unit, modifier: Modifier = Modifier) {
    val c = measureColors()
    val reduce = rememberReduceMotion()
    Row(
        modifier.height(56.dp).clip(CircleShape).background(c.raised)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Arm"
                stateDescription = armText(arms)
            }
            .clickable(onClickLabel = "Switch arm") { onArms(arms.switched()) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArrowBox(Icons.AutoMirrored.Filled.KeyboardArrowLeft) { onArms(arms.switched()) }
        AnimatedContent(
            targetState = arms,
            transitionSpec = {
                if (reduce) fadeIn(Motion.state(true)) togetherWith fadeOut(Motion.state(true))
                else {
                    val toRight = targetState.first == Hand.Right
                    (slideInHorizontally(Motion.state(false)) { if (toRight) it / 3 else -it / 3 } + fadeIn(Motion.state(false))) togetherWith
                        (slideOutHorizontally(Motion.state(false)) { if (toRight) -it / 3 else it / 3 } + fadeOut(Motion.state(false)))
                }
            },
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
            label = "arm",
        ) { shown ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Dot(armColor(shown.first), 9.dp)
                Spacer(Modifier.width(8.dp))
                Text(armText(shown), style = textStyle(16.5.sp, FontWeight.SemiBold, c.text), maxLines = 1, softWrap = false)
            }
        }
        ArrowBox(Icons.AutoMirrored.Filled.KeyboardArrowRight) { onArms(arms.switched()) }
    }
}

private fun armText(arms: Arms): String = "${arms.first.label} arm" + if (arms.isOneArm) " only" else ""

@Composable
private fun ArrowBox(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val c = measureColors()
    Box(Modifier.size(52.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = c.text2, modifier = Modifier.size(28.dp))
    }
}

/** The blue Start: a pill with its word, or a round button on a narrow card. */
@Composable
internal fun StartButton(onClick: () -> Unit, compact: Boolean, name: String) {
    val c = measureColors()
    Row(
        Modifier.height(56.dp).then(if (compact) Modifier.width(56.dp) else Modifier).clip(CircleShape).background(c.blue)
            .clickable(onClickLabel = "Start $name", role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 0.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = if (compact) "Start" else null, tint = Color.White, modifier = Modifier.size(28.dp))
        if (!compact) {
            Spacer(Modifier.width(4.dp))
            Text("Start", style = textStyle(17.sp, FontWeight.SemiBold, Color.White))
        }
    }
}

/** "● Left arm" as a small pill. */
@Composable
internal fun ArmChip(hand: Hand, modifier: Modifier = Modifier) {
    val c = measureColors()
    Row(modifier.clip(CircleShape).background(c.raised).padding(horizontal = 11.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(armColor(hand), 8.dp)
        Spacer(Modifier.width(7.dp))
        Text("${hand.label} arm", style = textStyle(14.sp, FontWeight.SemiBold, c.text))
    }
}

/** What one arm did on one exercise: today's sets (reps, oldest first), else the last time. */
internal class ArmRecord(val today: List<Int>, val last: MeasurementEntity?)

/** Midnight today, local time. */
internal fun startOfDay(now: Long): Long = Calendar.getInstance().apply {
    timeInMillis = now
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

internal fun armRecord(measurements: List<MeasurementEntity>, exerciseId: Long, hand: Hand, now: Long): ArmRecord {
    val sets = measurements.filter { it.exerciseId == exerciseId && it.side == hand && it.measureType == MeasureType.Reps }
        .sortedBy { it.takenAt }
    val midnight = startOfDay(now)
    return ArmRecord(sets.filter { it.takenAt >= midnight }.map { it.reps }, sets.lastOrNull())
}

/** "Today 14 · 12 reps", "Last time 14 reps at 5 kg · Nov 28", or null before the first set. */
internal fun ArmRecord.line(): String? = when {
    today.isNotEmpty() -> "Today ${today.joinToString(" · ")} reps"
    last != null -> "Last time ${last.reps} reps" + (last.loadKg?.let { " at ${kgText(it)}" } ?: "") + " · ${shortDate(last.takenAt)}"
    else -> null
}

/** "Done today" when every arm of [arms] has a set today, "Left done" for one of two. */
internal fun doneBadge(arms: Arms, records: Map<Hand, ArmRecord>): String? {
    val done = arms.hands.filter { records[it]?.today?.isNotEmpty() == true }
    return when {
        done.isEmpty() -> null
        done.size == arms.hands.size -> "Done today"
        else -> "${done.single().label} done"
    }
}
