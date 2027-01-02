package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.Automation
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.roundToInt

private val STAYS = listOf(0, 1, 2, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 300, 360, 420, 480, 600, 720)

private val Travel.icon: ImageVector
    get() = when (this) {
        Travel.TELEPORT -> Icons.Rounded.NearMe
        Travel.DRIVE -> Icons.Rounded.DirectionsCar
        Travel.TRANSIT -> Icons.Rounded.DirectionsBus
        Travel.WALK -> Icons.AutoMirrored.Rounded.DirectionsWalk
        Travel.CYCLE -> Icons.AutoMirrored.Rounded.DirectionsBike
    }

/** Which step to show opened after [steps] changed: one just added, else the next that still lacks a place, else [current]. */
internal fun expandedStep(steps: List<Step>, current: Int?, countBefore: Int, missingBefore: Int): Int? {
    val firstMissing = steps.indexOfFirst { !it.hasTarget }
    return when {
        steps.size > countBefore -> if (countBefore == 0 && steps.size > 1) firstMissing.coerceAtLeast(0) else steps.lastIndex
        steps.size == countBefore && firstMissing >= 0 && steps.count { !it.hasTarget } < missingBefore -> firstMissing
        current != null && current > steps.lastIndex -> steps.lastIndex.takeIf { it >= 0 }
        else -> current
    }
}

/** Where someone is in the routine editor: which step is open, and how far down. */
@Stable
class RoutineEditorState(open: Int?, private var countBefore: Int, private var missingBefore: Int, scroll: Int = 0) {
    var open by mutableStateOf(open)
    val scroll = ScrollState(scroll)

    /** Opens the step that was just added, or the next one to fill in. */
    fun onStepsChanged(steps: List<Step>) {
        open = expandedStep(steps, open, countBefore, missingBefore)
        countBefore = steps.size
        missingBefore = steps.count { !it.hasTarget }
    }

    companion object {
        fun of(routine: Routine?): RoutineEditorState {
            val steps = routine?.steps.orEmpty()
            val firstMissing = steps.indexOfFirst { !it.hasTarget }
            return RoutineEditorState(
                open = if (steps.isEmpty()) null else firstMissing.coerceAtLeast(0),
                countBefore = steps.size,
                missingBefore = steps.count { !it.hasTarget },
            )
        }

        val Saver = listSaver<RoutineEditorState, Int>(
            save = { listOf(it.open ?: -1, it.countBefore, it.missingBefore, it.scroll.value) },
            restore = { (open, count, missing, scroll) -> RoutineEditorState(open.takeIf { it >= 0 }, count, missing, scroll) },
        )
    }
}

@Composable
fun RoutineScreen(vm: MainViewModel, units: Units, editor: RoutineEditorState) {
    val routine = vm.routine ?: return
    val library by vm.store.library.collectAsStateWithLifecycle()
    var routesOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(editor, routine.steps.size, routine.missingStepCount) { editor.onStepsChanged(routine.steps) }

    val inRail = LocalInSideRail.current
    Column(Modifier.then(if (inRail) Modifier else Modifier.statusBarsPadding()).imePadding()) {
        val new = routine.id.isEmpty()
        ScreenHeader(if (new) "New routine" else "Edit routine", vm::closeScreen, shortTitle = if (new) "New" else "Edit") {
            if (routine.id.isNotEmpty()) {
                PlainIconButton(Icons.Rounded.ContentCopy, "Duplicate routine", vm::duplicateEditingRoutine)
            }
            AccentTextButton("Save", vm::saveRoutine, routine.isReady)
        }
        Column(
            Modifier
                .verticalScroll(editor.scroll)
                .padding(horizontal = 16.dp)
                .then(if (inRail) Modifier else Modifier.navigationBarsPadding())
                .padding(bottom = if (inRail) 16.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PinpointTextField(
                value = routine.name,
                onValueChange = { vm.routine = routine.copy(name = it.take(80)) },
                label = "Name",
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            if (routine.id.isEmpty() && routine.steps.isEmpty()) {
                Column(Modifier.bleed(16.dp)) { RoutineTemplateList(library.favorites, vm::applyRoutineTemplate) }
            }
            if (routine.steps.isNotEmpty()) {
                Column(Modifier.fillMaxWidth()) {
                    routine.steps.forEachIndexed { i, step ->
                        val last = i == routine.steps.lastIndex
                        val expanded = editor.open == i
                        TimelineStepRow(
                            vm = vm,
                            index = i,
                            last = last,
                            step = step,
                            expanded = expanded,
                            showStay = !last || routine.atEnd != AtEnd.STAY,
                            onToggleExpand = { editor.open = if (expanded) null else i },
                            onUp = if (i == 0) null else ({
                                vm.routine = routine.copy(steps = routine.steps.toMutableList().apply { add(i - 1, removeAt(i)) })
                                editor.open = when (editor.open) {
                                    i -> i - 1
                                    i - 1 -> i
                                    else -> editor.open
                                }
                            }),
                            onDown = if (last) null else ({
                                vm.routine = routine.copy(steps = routine.steps.toMutableList().apply { add(i + 1, removeAt(i)) })
                                editor.open = when (editor.open) {
                                    i -> i + 1
                                    i + 1 -> i
                                    else -> editor.open
                                }
                            }),
                            onRemove = {
                                val current = editor.open
                                val nextSize = routine.steps.size - 1
                                vm.routine = routine.copy(steps = routine.steps.filterIndexed { k, _ -> k != i })
                                editor.open = when {
                                    nextSize <= 0 -> null
                                    current == i -> i.coerceAtMost(nextSize - 1)
                                    current != null && current > i -> current - 1
                                    else -> current
                                }
                            },
                        )
                    }
                }
            }
            val missingCount = routine.missingStepCount
            if (missingCount > 0) {
                val firstMissing = routine.steps.indexOfFirst { !it.hasTarget }
                val fontScale = LocalDensity.current.fontScale
                SectionCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stack = fontScale >= 1.35f || maxWidth < 300.dp
                        val warningMessage = if (missingCount == 1) "Choose a place for 1 step to save"
                        else "Choose a place for $missingCount steps to save"
                        if (stack) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.extra.paused,
                                    )
                                    Text(
                                        warningMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (firstMissing >= 0) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        AccentTextButton("Pick next", {
                                            editor.open = firstMissing
                                            vm.pickStep(firstMissing)
                                        })
                                    }
                                }
                            }
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    Modifier.weight(1f).semantics(mergeDescendants = true) {},
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.extra.paused,
                                    )
                                    Text(
                                        warningMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (firstMissing >= 0) {
                                    AccentTextButton("Pick next", {
                                        editor.open = firstMissing
                                        vm.pickStep(firstMissing)
                                    })
                                }
                            }
                        }
                    }
                }
            }
            LeadRow(Modifier.fillMaxWidth()) {
                SecondaryButton(
                    if (routine.steps.isEmpty()) "Choose where to start" else "Add a place",
                    { vm.pickStep(null) },
                    icon = Icons.Rounded.Add,
                    maxLines = 2,
                )
                if (library.routes.isNotEmpty()) Box(propagateMinConstraints = true) {
                    SecondaryButton("Route", { routesOpen = true }, icon = Icons.Rounded.Route)
                    PinpointMenu(routesOpen, { routesOpen = false }) {
                        for (route in library.routes) MenuItem(route.name, Icons.Rounded.Route) {
                            routesOpen = false
                            vm.addStep(route)
                        }
                    }
                }
            }
            if (routine.steps.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Text("At the end", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        routine.atEnd.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Segmented(
                        AtEnd.entries.map { it to it.label },
                        routine.atEnd,
                        { vm.routine = routine.copy(atEnd = it) },
                        Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                }
                ScheduleCard(routine.schedule, Automation.clashing(routine, library.routines)?.name) { vm.routine = routine.copy(schedule = it) }
                RoutineDryRunCard(
                    routine = routine,
                    units = units,
                    onPickMissingStep = { idx ->
                        editor.open = idx
                        vm.pickStep(idx)
                    },
                )
            }
        }
    }
}

/** Wraps expanded step place chip above reorder/delete buttons at large fonts or compact widths. */
internal fun shouldWrapStepActions(availableWidthDp: Float, fontScale: Float): Boolean {
    val safeWidth = if (availableWidthDp.isFinite()) availableWidthDp else 320f
    val safeScale = if (fontScale.isFinite()) fontScale else 1f
    return safeScale >= 1.35f || safeWidth < 280f
}

@Composable
private fun TimelineStepRow(
    vm: MainViewModel,
    index: Int,
    last: Boolean,
    step: Step,
    expanded: Boolean,
    showStay: Boolean,
    onToggleExpand: () -> Unit,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val activeLineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val chevronAngle by animateFloatAsState(if (expanded) 180f else 0f, label = "stepChevron")
    val fontScale = LocalDensity.current.fontScale
    val nodeSize = (26f * fontScale.coerceIn(1f, 1.5f)).dp

    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val nodeRadius = nodeSize.toPx() / 2f
                val cx = if (layoutDirection == LayoutDirection.Rtl) size.width - nodeRadius else nodeRadius
                val nodeCenterY = 14.dp.toPx() + nodeRadius
                val stroke = 2.dp.toPx()
                if (index > 0) {
                    drawLine(
                        color = lineColor,
                        start = Offset(cx, 0f),
                        end = Offset(cx, (nodeCenterY - nodeRadius).coerceAtLeast(0f)),
                        strokeWidth = stroke,
                    )
                }
                if (!last) {
                    drawLine(
                        color = if (expanded) activeLineColor else lineColor,
                        start = Offset(cx, nodeCenterY + nodeRadius),
                        end = Offset(cx, size.height),
                        strokeWidth = stroke,
                    )
                }
            }
            .padding(bottom = if (last) 0.dp else 10.dp),
    ) {
        val missing = !step.hasTarget
        Box(
            Modifier
                .padding(top = 14.dp, end = 10.dp)
                .size(nodeSize)
                .clearAndSetSemantics {}
                .clip(CircleShape)
                .background(
                    when {
                        missing -> MaterialTheme.extra.pausedContainer
                        expanded -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.primaryContainer
                    },
                )
                .border(
                    1.dp,
                    when {
                        missing -> MaterialTheme.extra.paused
                        expanded -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${index + 1}",
                style = MaterialTheme.typography.labelMedium.tabular,
                maxLines = 1,
                softWrap = false,
                color = when {
                    missing -> MaterialTheme.extra.onPausedContainer
                    expanded -> MaterialTheme.colorScheme.onPrimary
                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                },
            )
        }
        SectionCard(Modifier.weight(1f)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics { stateDescription = "Step ${index + 1}, ${if (expanded) "Expanded" else "Collapsed"}" }
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse step" else "Expand step", onClick = onToggleExpand)
                    .heightIn(min = 54.dp)
                    .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        step.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (missing) MaterialTheme.extra.onPausedContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = if (fontScale >= 1.35f) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stepSummary(index, step, showStay, is24HourClock()),
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = if (missing) MaterialTheme.extra.onPausedContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp).rotate(chevronAngle),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(expanded, enter = PinpointMotion.expandEnter, exit = PinpointMotion.expandExit) {
                Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val fontScale = LocalDensity.current.fontScale
                    val stepLead: @Composable () -> Unit = {
                        if (step.route == null) {
                            PinpointChip(
                                label = if (missing) "Choose place" else "Change place",
                                selected = missing,
                                onClick = { vm.pickStep(index) },
                                icon = Icons.Rounded.Place,
                            )
                        } else {
                            Text(
                                "Follow route",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    val stepControls: @Composable () -> Unit = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlainIconButton(
                                Icons.Rounded.ArrowUpward,
                                "Move ${step.name} up",
                                { onUp?.invoke() },
                                enabled = onUp != null,
                            )
                            PlainIconButton(
                                Icons.Rounded.ArrowDownward,
                                "Move ${step.name} down",
                                { onDown?.invoke() },
                                enabled = onDown != null,
                            )
                            PlainIconButton(
                                Icons.Rounded.DeleteOutline,
                                "Remove ${step.name}",
                                onRemove,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        if (shouldWrapStepActions(maxWidth.value, fontScale)) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                stepLead()
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    stepControls()
                                }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                stepLead()
                                Spacer(Modifier.weight(1f))
                                stepControls()
                            }
                        }
                    }
                    if (index > 0 && step.route == null) {
                        Text(
                            "Travel",
                            Modifier.padding(top = 8.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Travel.entries.forEach { travel ->
                                PinpointChip(
                                    label = travel.label,
                                    selected = step.by == travel,
                                    onClick = { vm.changeStep(index) { it.copy(by = travel) } },
                                    icon = travel.icon,
                                    role = Role.RadioButton,
                                )
                            }
                        }
                    }
                    if (showStay) Stay(step) { change -> vm.changeStep(index, change) }
                    PinpointSwitchRow(
                        title = "Linger",
                        checked = step.linger,
                        onCheckedChange = { on -> vm.changeStep(index) { it.copy(linger = on) } },
                        modifier = Modifier.padding(top = 4.dp),
                        detail = "Moves around there instead of standing still",
                        horizontalPadding = 0.dp,
                    )
                }
            }
        }
    }
}

private fun stepSummary(index: Int, step: Step, showStay: Boolean, is24Hour: Boolean): String = listOfNotNull(
    if (!step.hasTarget) "Needs a place" else null,
    when {
        step.route != null -> "Follow route"
        index == 0 -> "Start"
        else -> step.by.label
    },
    if (showStay) {
        step.until?.let { "Until ${Format.minuteOfDay(it, is24Hour)}" }
            ?: if (step.minutes > 0) "Stay ${Format.duration(step.minutes * 60.0)}" else "No stay"
    } else null,
    if (step.linger) "Linger" else null,
).joinToString("  ·  ")

/** For how long, or until when. */
@Composable
private fun Stay(step: Step, onChange: ((Step) -> Step) -> Unit) {
    val until = step.until
    var picking by rememberSaveable { mutableStateOf(false) }
    Segmented(
        listOf(false to "Stay for", true to "Stay until"),
        until != null,
        { fixed -> onChange { it.copy(until = if (fixed) it.until ?: (17 * 60) else null) } },
        Modifier.fillMaxWidth().padding(top = 12.dp),
    )
    if (until != null) {
        SecondaryButton(
            "Stay until ${Format.minuteOfDay(until, is24HourClock())}",
            { picking = true },
            Modifier.fillMaxWidth().padding(top = 8.dp),
            maxLines = 2,
        )
    } else {
        val fontScale = LocalDensity.current.fontScale
        val durationText = Format.duration(step.minutes * 60.0)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            if (shouldStackSliderValue(maxWidth.value, fontScale)) {
                Column(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "Duration",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        durationText,
                        style = MaterialTheme.typography.titleSmall.tabular,
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Duration",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        durationText,
                        style = MaterialTheme.typography.titleSmall.tabular,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        val at = STAYS.indices.minBy { abs(STAYS[it] - step.minutes) }
        ThinSlider(at.toFloat(), { v -> onChange { it.copy(minutes = STAYS[v.roundToInt()]) } }, "Length of stay", durationText, range = 0f..STAYS.lastIndex.toFloat())
    }
    if (picking) TimeDialog("Stay until", until ?: (17 * 60), { picking = false }) { minute -> onChange { it.copy(until = minute) } }
}

@Composable
private fun ScheduleCard(
    schedule: Schedule?,
    /** Another routine that starts at the same time. */
    clash: String?,
    onChange: (Schedule?) -> Unit,
) = Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val on = schedule?.on == true
    val is24Hour = is24HourClock()
    val fontScale = LocalDensity.current.fontScale
    PinpointSwitchRow(
        title = "Run on a schedule",
        checked = on,
        onCheckedChange = { onChange((schedule ?: Schedule()).copy(on = it)) },
        detail = if (schedule != null && on) {
            if (schedule.days.isEmpty()) "Choose a day" else Format.schedule(schedule, is24Hour)
        } else {
            "Starts by itself at a set time"
        },
        horizontalPadding = 0.dp,
    )
    if (schedule != null && on) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            if (shouldWrapScheduleDays(maxWidth.value, fontScale)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Format.DAYS.forEachIndexed { i, day ->
                        val picked = i + 1 in schedule.days
                        ScheduleDayChip(
                            label = day,
                            fullDay = Format.FULL_DAYS[i],
                            picked = picked,
                            modifier = Modifier.widthIn(min = 52.dp).heightIn(min = 44.dp),
                            horizontalPadding = 10.dp,
                        ) { checked ->
                            onChange(schedule.copy(days = if (checked) schedule.days + (i + 1) else schedule.days - (i + 1)))
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Format.DAYS.forEachIndexed { i, day ->
                        val picked = i + 1 in schedule.days
                        ScheduleDayChip(
                            label = day,
                            fullDay = Format.FULL_DAYS[i],
                            picked = picked,
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            horizontalPadding = 2.dp,
                        ) { checked ->
                            onChange(schedule.copy(days = if (checked) schedule.days + (i + 1) else schedule.days - (i + 1)))
                        }
                    }
                }
            }
        }
        SecondaryButton("Start at ${Format.minuteOfDay(schedule.minute, is24Hour)}", { picking = true }, Modifier.fillMaxWidth().padding(top = 10.dp), maxLines = 2)
        if (clash != null) {
            Text(
                "$clash starts at the same time. Only one of the two will run.",
                Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (picking) TimeDialog("Start time", schedule.minute, { picking = false }) { onChange(schedule.copy(minute = it)) }
    }
}

@Composable
private fun ScheduleDayChip(
    label: String,
    fullDay: String,
    picked: Boolean,
    modifier: Modifier,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onToggle: (Boolean) -> Unit,
) {
    Box(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                MaterialTheme.shapes.small,
            )
            .semantics { contentDescription = fullDay }
            .toggleable(picked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
            color = if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Whether the 7 weekday chips should flow across lines so labels like "Wed" never clip on narrow panes. */
internal fun shouldWrapScheduleDays(availableWidthDp: Float, fontScale: Float): Boolean {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val safeWidth = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else 320f
    return safeScale >= 1.35f || (safeWidth - 24f) / 7f < 36f * safeScale + 4f
}

/** Whether the time dialog should use keyboard [TimeInput] instead of the radial dial on compact or large-text screens. */
internal fun shouldUseTimeInput(windowWidthDp: Float, windowHeightDp: Float, fontScale: Float): Boolean {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return windowHeightDp < 540f || windowWidthDp < 360f || safeScale >= 1.45f
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(title: String, minute: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val state = rememberTimePickerState(minute / 60 % 24, minute % 60, is24Hour = is24HourClock())
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    val useInput = shouldUseTimeInput(
        windowWidthDp = with(density) { windowSize.width.toDp().value },
        windowHeightDp = with(density) { windowSize.height.toDp().value },
        fontScale = density.fontScale,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Box(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                val colors = TimePickerDefaults.colors(
                    periodSelectorSelectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    periodSelectorSelectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Box(Modifier.horizontalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    if (useInput) TimeInput(state, colors = colors) else TimePicker(state, colors = colors)
                }
            }
        },
        confirmButton = {
            AccentTextButton("Set", {
                onPick(state.hour * 60 + state.minute)
                onDismiss()
            })
        },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}
