package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.roundToInt

private val STAYS = listOf(0, 1, 2, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 300, 360, 420, 480, 600, 720)

@Composable
fun RoutineScreen(vm: MainViewModel) {
    val routine = vm.routine ?: return
    val library by vm.store.library.collectAsStateWithLifecycle()
    var routesOpen by remember { mutableStateOf(false) }

    Column(Modifier.statusBarsPadding().imePadding()) {
        ScreenHeader(if (routine.id.isEmpty()) "New routine" else "Edit routine", vm::closeScreen) {
            AccentTextButton("Save", vm::saveRoutine, routine.steps.isNotEmpty())
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                routine.name, { vm.routine = routine.copy(name = it.take(80)) }, Modifier.fillMaxWidth(),
                label = { Text("Name") }, singleLine = true, shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            routine.steps.forEachIndexed { i, step ->
                val last = i == routine.steps.lastIndex
                StepCard(
                    vm, i, step, showStay = !last || routine.atEnd != AtEnd.STAY,
                    onUp = if (i == 0) null else ({ vm.routine = routine.copy(steps = routine.steps.toMutableList().apply { add(i - 1, removeAt(i)) }) }),
                    onRemove = { vm.routine = routine.copy(steps = routine.steps.filterIndexed { k, _ -> k != i }) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(
                    if (routine.steps.isEmpty()) "Choose where to start" else "Add a place",
                    { vm.pickStep(null) }, Modifier.weight(1f).height(50.dp), Icons.Rounded.Add,
                )
                if (library.routes.isNotEmpty()) Box {
                    QuietButton("Route", { routesOpen = true }, Modifier.height(50.dp), Icons.Rounded.Route)
                    DropdownMenu(routesOpen, { routesOpen = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        for (route in library.routes) MenuItem(route.name, Icons.Rounded.Route) {
                            routesOpen = false
                            vm.addStep(route)
                        }
                    }
                }
            }
            if (routine.steps.isNotEmpty()) {
                Card {
                    Text("At the end", style = MaterialTheme.typography.titleSmall)
                    Segmented(AtEnd.entries.map { it to it.label }, routine.atEnd, { vm.routine = routine.copy(atEnd = it) }, Modifier.fillMaxWidth().padding(top = 10.dp))
                }
                ScheduleCard(routine.schedule) { vm.routine = routine.copy(schedule = it) }
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) { Column(Modifier.fillMaxWidth().padding(14.dp)) { content() } }

@Composable
private fun StepCard(vm: MainViewModel, index: Int, step: Step, showStay: Boolean, onUp: (() -> Unit)?, onRemove: () -> Unit) = Card {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = MaterialTheme.typography.labelLarge.tabular, color = MaterialTheme.colorScheme.onPrimary)
        }
        Column(
            Modifier.weight(1f).padding(start = 8.dp).clip(MaterialTheme.shapes.extraSmall)
                .then(if (step.route == null) Modifier.clickable(onClickLabel = "Change place") { vm.pickStep(index) } else Modifier)
                .padding(4.dp),
        ) {
            Text(
                if (step.route != null) "Follow route" else if (index == 0) "Start at" else "Go to",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(step.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onUp != null) PlainIconButton(Icons.Rounded.ArrowUpward, "Move ${step.name} up", onUp)
        PlainIconButton(Icons.Rounded.Close, "Remove ${step.name}", onRemove)
    }
    if (index > 0 && step.route == null) Segmented(
        Travel.entries.map { it to it.label }, step.by, { by -> vm.changeStep(index) { it.copy(by = by) } },
        Modifier.fillMaxWidth().padding(top = 10.dp),
    )
    if (showStay) Stay(step) { change -> vm.changeStep(index, change) }
    SwitchLine("Linger", "Wander around the building there", step.linger) { on -> vm.changeStep(index) { it.copy(linger = on) } }
}

/** For how long, or until when. */
@Composable
private fun Stay(step: Step, onChange: ((Step) -> Step) -> Unit) {
    val until = step.until
    var picking by remember { mutableStateOf(false) }
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Segmented(
            listOf(false to "Stay for", true to "Stay until"), until != null,
            { fixed -> onChange { it.copy(until = if (fixed) it.until ?: (17 * 60) else null) } }, Modifier.weight(1f),
        )
        if (until != null) {
            QuietButton(Format.minuteOfDay(until), { picking = true }, Modifier.padding(start = 8.dp))
        } else {
            Text(
                Format.duration(step.minutes * 60.0), Modifier.padding(start = 12.dp, end = 4.dp),
                style = MaterialTheme.typography.titleSmall.tabular, textAlign = TextAlign.End,
            )
        }
    }
    if (until == null) {
        val at = STAYS.indices.minBy { abs(STAYS[it] - step.minutes) }
        ThinSlider(at.toFloat(), { v -> onChange { it.copy(minutes = STAYS[v.roundToInt()]) } }, "Length of stay", range = 0f..STAYS.lastIndex.toFloat())
    }
    if (picking) TimeDialog(until ?: 0, { picking = false }) { minute -> onChange { it.copy(until = minute) } }
}

@Composable
private fun ScheduleCard(schedule: Schedule?, onChange: (Schedule?) -> Unit) = Card {
    var picking by remember { mutableStateOf(false) }
    val on = schedule?.on == true
    SwitchLine(
        "Run on a schedule",
        if (schedule != null && on) "${if (schedule.days.isEmpty()) "Choose a day" else Format.days(schedule.days)} at ${Format.minuteOfDay(schedule.minute)}" else "Starts by itself at a set time",
        on,
    ) { onChange((schedule ?: Schedule()).copy(on = it)) }
    if (schedule != null && on) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Format.DAYS.forEachIndexed { i, day ->
                val picked = i + 1 in schedule.days
                Box(
                    Modifier.weight(1f).height(38.dp).clip(MaterialTheme.shapes.small)
                        .background(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .toggleable(picked, role = Role.Checkbox) { onChange(schedule.copy(days = if (it) schedule.days + (i + 1) else schedule.days - (i + 1))) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        day, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        color = if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        QuietButton("Start at ${Format.minuteOfDay(schedule.minute)}", { picking = true }, Modifier.fillMaxWidth().padding(top = 10.dp))
        if (picking) TimeDialog(schedule.minute, { picking = false }) { onChange(schedule.copy(minute = it)) }
    }
}

@Composable
private fun SwitchLine(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(top = 6.dp).clip(MaterialTheme.shapes.small).toggleable(on, role = Role.Switch, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null, Modifier.padding(vertical = 4.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(minute: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val state = rememberTimePickerState(minute / 60 % 24, minute % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { TimePicker(state) },
        confirmButton = {
            AccentTextButton("Set", {
                onPick(state.hour * 60 + state.minute)
                onDismiss()
            })
        },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}
