// SPDX-License-Identifier: MPL-2.0
// Grippy: the Workout tab — the forearm workout as big exercise cards, each started from its card —
// and the exercise picker for adding one. Not part of upstream.

package app.grippy.measure

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import run.nuri.getagrip.ui.components.LocalFloatingTabBarInset

/** What a card asks of the workout. */
internal class WorkoutActions(
    val onStart: (index: Int) -> Unit,
    val onItems: (List<PlanItem>) -> Unit,
    val onAdd: () -> Unit,
    val onChangeExercise: (index: Int) -> Unit,
    val onRemove: (index: Int) -> Unit,
    val onHistory: (exerciseId: Long) -> Unit,
    val onRoutines: () -> Unit,
)

/** The Workout tab: the person's forearm workout, one big card per exercise. */
@Composable
fun WorkoutScreen(nav: MeasureNavigator, onRoutines: () -> Unit) {
    val context = LocalContext.current
    val plans = remember { RepPlans.get(context) }
    val store = rememberMeasureStore()
    val data = store.collect()
    val list by plans.plans.collectAsState()
    val workoutId by plans.workoutId.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { plans.ensureWorkout(store) }
    val plan = workoutId?.let { id -> list.firstOrNull { it.id == id } }
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf<Int?>(null) }

    WorkoutContent(
        plan = plan, data = data, now = System.currentTimeMillis(),
        actions = WorkoutActions(
            onStart = { i ->
                if (plan != null) {
                    // This card's sets first, then the cards below it; End session stops whenever.
                    val rest = plan.copy(items = plan.items.drop(i).filter { data.exercise(it.exerciseId) != null })
                    nav.beginPlan(plan, rest.sets { data.exercise(it)?.name }, startAtOnce = true)
                }
            },
            onItems = { items -> plan?.let { plans.save(it.copy(items = items)) } },
            onAdd = { adding = true },
            onChangeExercise = { picking = it },
            onRemove = { removing = it },
            onHistory = { nav.push(MeasureRoute.Exercise(it, 0)) },
            onRoutines = onRoutines,
        ),
    )

    if (plan != null && (adding || picking != null)) {
        fun place(exerciseId: Long, at: Int?) {
            val now = plans.plan(plan.id) ?: return
            plans.save(
                if (at == null) now.copy(items = now.items + PlanItem(exerciseId, now.items.lastOrNull()?.weightKg ?: 2.0))
                else now.copy(items = now.items.toMutableList().also { it[at] = it[at].copy(exerciseId = exerciseId) }),
            )
        }
        PlanExercisePicker(
            data = data,
            title = if (picking == null) "Add exercise" else "Change exercise",
            onPick = { id -> place(id, picking); adding = false; picking = null },
            onCreate = { name ->
                val at = picking
                adding = false; picking = null
                scope.launch { place(store.addExercise(name.trim(), null), at) }
            },
            onDismiss = { adding = false; picking = null },
        )
    }
    removing?.let { i ->
        val name = plan?.items?.getOrNull(i)?.let { data.exercise(it.exerciseId)?.name } ?: "this exercise"
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove $name?") },
            text = { Text("Only the card goes. Everything you did stays in Measure and History.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    plan?.let { p -> plans.save(p.copy(items = p.items.toMutableList().also { if (i in it.indices) it.removeAt(i) })) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } },
        )
    }
}

/** The tab's content for [plan] (null while it is being made). Screenshots draw this directly. */
@Composable
internal fun WorkoutContent(plan: SessionPlan?, data: MeasureSnapshot, now: Long, actions: WorkoutActions) {
    val c = measureColors()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Workout") {
            IconButton(onClick = actions.onAdd, enabled = plan != null) {
                Icon(Icons.Filled.Add, "Add exercise", tint = c.link, modifier = Modifier.size(27.dp))
            }
        }
        if (plan == null) return@Column
        val shown = plan.items.withIndex().filter { data.exercise(it.value.exerciseId) != null }
        val records = shown.associate { (i, item) ->
            i to Hand.entries.associateWith { armRecord(data.measurements, item.exerciseId, it, now) }
        }
        val setsToday = shown.sumOf { (i, item) -> item.arms.hands.count { records[i]?.get(it)?.today?.isNotEmpty() == true } }
        val setsAll = shown.sumOf { it.value.arms.hands.size }
        Text(
            when {
                shown.isEmpty() -> "Add an exercise to begin."
                setsToday == 0 -> "${shown.size} exercises · $setsAll sets"
                setsToday >= setsAll -> "All done today · $setsAll sets"
                else -> "$setsToday of $setsAll sets done today"
            },
            style = textStyle(15.sp, FontWeight.Medium, c.text2),
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(14.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            shown.forEachIndexed { position, (i, item) ->
                val name = data.exercise(item.exerciseId)?.name ?: "Exercise"
                val armRecords = records[i].orEmpty()
                fun update(changed: PlanItem) = actions.onItems(plan.items.toMutableList().also { it[i] = changed })
                ExerciseCard(
                    name = name, kg = item.weightKg, arms = item.arms,
                    onWeight = { update(item.copy(weightKg = it)) },
                    onArms = { update(item.copy(arms = it)) },
                    onStart = { actions.onStart(i) },
                    note = armRecords[item.arms.first]?.line() ?: "Not done yet",
                    badge = doneBadge(item.arms, armRecords),
                    menu = {
                        CardMenu(
                            name = name, item = item,
                            canMoveUp = position > 0, canMoveDown = position < shown.lastIndex,
                            onMove = { by ->
                                val target = shown[position + by].index
                                actions.onItems(plan.items.toMutableList().also { it[i] = plan.items[target]; it[target] = item })
                            },
                            onOneArm = { only -> update(item.copy(arms = item.arms.oneArm(only))) },
                            onHistory = { actions.onHistory(item.exerciseId) },
                            onChange = { actions.onChangeExercise(i) },
                            onRemove = { actions.onRemove(i) },
                        )
                    },
                )
            }
            AddCard(actions.onAdd)
            Spacer(Modifier.height(4.dp))
            OutlinedCard(onClick = actions.onRoutines, radius = 22.dp) {
                Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                    BoxedIcon(Icons.Outlined.Timer, c.link, c.raised, 43.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Scale routines", style = textStyle(15.5.sp, FontWeight.SemiBold, c.text))
                        Spacer(Modifier.height(3.dp))
                        Text("Timed pulls on the scale", style = textStyle(13.5.sp, FontWeight.Normal, c.text2))
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.text2)
                }
            }
            Spacer(Modifier.height(16.dp + LocalFloatingTabBarInset.current))
        }
    }
}

@Composable
private fun AddCard(onClick: () -> Unit) {
    val c = measureColors()
    Row(
        Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(22.dp)).background(c.raised).clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Add, null, tint = c.link, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text("Add exercise", style = textStyle(16.sp, FontWeight.SemiBold, c.link))
    }
}

/** The card's ⋮: what is used rarely stays out of the way. */
@Composable
private fun CardMenu(
    name: String, item: PlanItem, canMoveUp: Boolean, canMoveDown: Boolean,
    onMove: (Int) -> Unit, onOneArm: (Boolean) -> Unit, onHistory: () -> Unit, onChange: () -> Unit, onRemove: () -> Unit,
) {
    val c = measureColors()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More for $name", tint = c.text2) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("History") }, onClick = { open = false; onHistory() })
            if (canMoveUp) DropdownMenuItem(text = { Text("Move up") }, onClick = { open = false; onMove(-1) })
            if (canMoveDown) DropdownMenuItem(text = { Text("Move down") }, onClick = { open = false; onMove(1) })
            DropdownMenuItem(
                text = { Text(if (item.arms.isOneArm) "Both arms" else "${item.arms.first.label} arm only") },
                onClick = { open = false; onOneArm(!item.arms.isOneArm) },
            )
            DropdownMenuItem(text = { Text("Change exercise") }, onClick = { open = false; onChange() })
            DropdownMenuItem(text = { Text("Remove") }, onClick = { open = false; onRemove() })
        }
    }
}

/** Pick one of the Measure section's exercises (forearm work first), or name a new one. */
@Composable
internal fun PlanExercisePicker(data: MeasureSnapshot, title: String, onPick: (Long) -> Unit, onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    val c = measureColors()
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("New exercise") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                data.exercises
                    .filter { name.isBlank() || it.name.contains(name.trim(), ignoreCase = true) }
                    .sortedBy { if (isForearm(it.name)) 0 else 1 }
                    .forEach { e ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onPick(e.id) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            ExerciseArt(e.name, 40.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(e.name, style = textStyle(15.sp, FontWeight.Medium, c.text))
                        }
                    }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name) }, enabled = name.isNotBlank()) {
                Icon(Icons.Filled.Add, null)
                Text("Add “${name.trim()}”".takeIf { name.isNotBlank() } ?: "Add new")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
