package io.github.brunoalumn.pinpoint.ui

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.PreviewStep
import io.github.brunoalumn.pinpoint.auto.PreviewWarningKind
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutinePreview
import io.github.brunoalumn.pinpoint.auto.RoutineTemplate
import io.github.brunoalumn.pinpoint.auto.RoutineTemplates
import io.github.brunoalumn.pinpoint.auto.RoutineTimeline
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import java.time.ZoneId

private fun templateIcon(template: RoutineTemplate): ImageVector = when (template.id) {
    "workday" -> Icons.Rounded.WorkOutline
    "workday_gym" -> Icons.Rounded.FitnessCenter
    "weekend" -> Icons.Rounded.LocalCafe
    "city_loop" -> Icons.Rounded.Loop
    else -> Icons.Rounded.AutoAwesome
}

private fun travelIcon(travel: Travel): ImageVector = when (travel) {
    Travel.TELEPORT -> Icons.Rounded.NearMe
    Travel.DRIVE -> Icons.Rounded.DirectionsCar
    Travel.TRANSIT -> Icons.Rounded.DirectionsBus
    Travel.WALK -> Icons.AutoMirrored.Rounded.DirectionsWalk
    Travel.CYCLE -> Icons.AutoMirrored.Rounded.DirectionsBike
}

/** Starter template picker shown when creating a new routine or when the Routines shelf is empty. */
@Composable
fun RoutineTemplatesCard(
    favorites: List<Place>,
    onPick: (RoutineTemplate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val templates = RoutineTemplates.all
    val matchesById = remember(favorites) {
        templates.associate { it.id to RoutineTemplates.matchedPlaces(it, favorites) }
    }
    SectionCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text("Start from a template", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                if (favorites.isEmpty()) "Ready-made schedules you can fill with your places"
                else "Auto-fills matching favorites and tags",
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        templates.forEachIndexed { index, template ->
            if (index > 0) HorizontalDivider(
                Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            val matched = matchesById[template.id].orEmpty()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClickLabel = "Use ${template.name} template") { onPick(template) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        templateIcon(template),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        template.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        template.summary,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (matched.isNotEmpty()) {
                        Text(
                            "Auto-fills ${matched.joinToString(", ")}",
                            Modifier.padding(top = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Directional range arrow matching reading order in LTR and RTL layouts. */
internal fun routineRangeArrow(rtl: Boolean): String = if (rtl) "←" else "→"

/** Expandable dry-run timeline preview card shown inside the Routine Editor. */
@Composable
fun RoutineDryRunCard(
    routine: Routine,
    units: Units,
    modifier: Modifier = Modifier,
    onPickMissingStep: ((Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val zone = remember { ZoneId.systemDefault() }
    val nowMs = rememberClockMillis()
    val hasActiveSchedule = routine.schedule?.on == true && routine.schedule.days.isNotEmpty()
    var useScheduled by rememberSaveable(routine.id, hasActiveSchedule) { mutableStateOf(hasActiveSchedule) }
    var expanded by rememberSaveable(routine.id) { mutableStateOf(true) }
    val chevronAngle by animateFloatAsState(if (expanded) 180f else 0f, label = "previewChevron")

    val timeline = remember(routine, nowMs, useScheduled, hasActiveSchedule, zone) {
        val (startMs, scheduled) = if (hasActiveSchedule && useScheduled) {
            RoutinePreview.defaultStart(routine, nowMs, zone)
        } else {
            RoutinePreview.roundDownToMinute(nowMs) to false
        }
        RoutinePreview.simulate(routine, startMs, zone, scheduled)
    }

    val startLabel = remember(timeline.startAtMs, is24Hour, zone) {
        Format.clockTime(timeline.startAtMs, timeline.startAtMs, is24Hour, zone)
    }
    val endLabel = remember(timeline.lastEventAtMs, timeline.startAtMs, is24Hour, zone) {
        Format.clockTime(timeline.lastEventAtMs, timeline.startAtMs, is24Hour, zone)
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val headerDetail = remember(timeline, startLabel, endLabel, units, rtl) {
        buildString {
            append("$startLabel ${routineRangeArrow(rtl)} $endLabel")
            if (timeline.totalTravelSeconds > 0.0) {
                append("  ·  ~${Format.duration(timeline.totalTravelSeconds)} travel")
            }
            if (timeline.totalTravelMeters >= 40.0) {
                append(" (${Format.distance(timeline.totalTravelMeters, units)})")
            }
        }
    }

    SectionCard(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse dry-run preview" else "Expand dry-run preview") {
                    expanded = !expanded
                }
                .heightIn(min = 56.dp)
                .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Schedule,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (timeline.hasWarnings) MaterialTheme.extra.paused else MaterialTheme.colorScheme.primary,
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Dry-run timeline", style = MaterialTheme.typography.titleSmall)
                    if (timeline.hasWarnings) {
                        PreviewBadge(
                            text = if (timeline.warnings.size == 1) "1 note" else "${timeline.warnings.size} notes",
                            container = MaterialTheme.extra.pausedContainer,
                            content = MaterialTheme.extra.onPausedContainer,
                        )
                    }
                }
                Text(
                    headerDetail,
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))
                RoutineTimelineBody(
                    timeline = timeline,
                    units = units,
                    is24Hour = is24Hour,
                    zone = zone,
                    hasActiveSchedule = hasActiveSchedule,
                    useScheduled = useScheduled,
                    onToggleStartMode = { useScheduled = it },
                    onPickMissingStep = onPickMissingStep,
                )
            }
        }
    }
}

/** Modal preview sheet opened from Library › Routines to inspect a saved routine before running it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutinePreviewSheet(
    routine: Routine,
    units: Units,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onRun: () -> Unit,
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val zone = remember { ZoneId.systemDefault() }
    val nowMs = rememberClockMillis()
    val hasActiveSchedule = routine.schedule?.on == true && routine.schedule.days.isNotEmpty()
    var useScheduled by rememberSaveable(routine.id, hasActiveSchedule) { mutableStateOf(hasActiveSchedule) }

    val timeline = remember(routine, nowMs, useScheduled, hasActiveSchedule, zone) {
        val (startMs, scheduled) = if (hasActiveSchedule && useScheduled) {
            RoutinePreview.defaultStart(routine, nowMs, zone)
        } else {
            RoutinePreview.roundDownToMinute(nowMs) to false
        }
        RoutinePreview.simulate(routine, startMs, zone, scheduled)
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 520.dp,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        ) {
            Text(
                routine.name.ifBlank { "Routine preview" },
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val scheduleSummary = routine.schedule?.takeIf { it.on }?.let {
                "${Format.days(it.days)} at ${Format.minuteOfDay(it.minute)}"
            } ?: "Runs manually"
            Text(
                "Dry-run timeline  ·  $scheduleSummary",
                Modifier.padding(top = 2.dp, bottom = 14.dp),
                style = MaterialTheme.typography.bodySmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RoutineTimelineBody(
                timeline = timeline,
                units = units,
                is24Hour = is24Hour,
                zone = zone,
                hasActiveSchedule = hasActiveSchedule,
                useScheduled = useScheduled,
                onToggleStartMode = { useScheduled = it },
                onPickMissingStep = null,
            )
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                if (shouldStackPinActions(maxWidth.value, fontScale)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton("Run now", Icons.Rounded.PlayArrow, onRun, Modifier.fillMaxWidth(), enabled = routine.isReady)
                        SecondaryButton("Edit", onEdit, Modifier.fillMaxWidth(), Icons.Rounded.Edit)
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryButton("Edit", onEdit, Modifier.weight(1f), Icons.Rounded.Edit)
                        PrimaryButton("Run now", Icons.Rounded.PlayArrow, onRun, Modifier.weight(1f), enabled = routine.isReady)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutineTimelineBody(
    timeline: RoutineTimeline,
    units: Units,
    is24Hour: Boolean,
    zone: ZoneId,
    hasActiveSchedule: Boolean,
    useScheduled: Boolean,
    onToggleStartMode: (Boolean) -> Unit,
    onPickMissingStep: ((Int) -> Unit)?,
) {
    if (hasActiveSchedule) {
        Segmented(
            options = listOf(true to "Scheduled", false to "From now"),
            selected = useScheduled,
            onSelect = onToggleStartMode,
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        )
    }

    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (timeline.totalDurationSeconds > 0.0) {
            PreviewBadge(
                text = if (timeline.atEnd == AtEnd.REPEAT) {
                    "~${Format.duration(timeline.totalDurationSeconds)} cycle"
                } else {
                    "~${Format.duration(timeline.totalDurationSeconds)} total"
                },
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        if (timeline.totalTravelMeters >= 40.0) {
            PreviewBadge(
                text = "${Format.distance(timeline.totalTravelMeters, units)} · ~${Format.duration(timeline.totalTravelSeconds)}",
                container = MaterialTheme.colorScheme.surfaceContainerHigh,
                content = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (timeline.totalStaySeconds > 0.0) {
            PreviewBadge(
                text = "Stay ${Format.duration(timeline.totalStaySeconds)}",
                container = MaterialTheme.colorScheme.surfaceContainerHigh,
                content = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val fontScale = LocalDensity.current.fontScale
    val timeColWidth = routineTimeColumnWidthDp(fontScale, is24Hour).dp
    val stackMeridiem = !is24Hour && fontScale >= STACK_MERIDIEM_FONT_SCALE

    Column(Modifier.fillMaxWidth()) {
        timeline.steps.forEachIndexed { idx, step ->
            if (idx > 0 || (idx == 0 && step.isRoute)) {
                TravelConnectorRow(
                    travel = step.travel,
                    isRoute = step.isRoute,
                    meters = step.travelMeters,
                    seconds = step.travelSeconds,
                    estimated = step.travelEstimated,
                    units = units,
                    timeColWidth = timeColWidth,
                )
            }
            PreviewStepRow(
                step = step,
                referenceMs = timeline.startAtMs,
                is24Hour = is24Hour,
                zone = zone,
                hasNext = idx < timeline.steps.lastIndex || timeline.atEnd != AtEnd.STAY,
                timeColWidth = timeColWidth,
                stackMeridiem = stackMeridiem,
                onPickMissingStep = onPickMissingStep,
            )
        }

        val returnLeg = timeline.returnLeg
        if (timeline.atEnd == AtEnd.REPEAT && returnLeg != null) {
            TravelConnectorRow(
                travel = returnLeg.travel,
                isRoute = false,
                meters = returnLeg.travelMeters,
                seconds = returnLeg.travelSeconds,
                estimated = returnLeg.travelMeters >= 40.0,
                units = units,
                timeColWidth = timeColWidth,
            )
            EndFooterRow(
                timeLabel = Format.clockTime(returnLeg.arriveAtMs, timeline.startAtMs, is24Hour, zone),
                icon = Icons.Rounded.Loop,
                tint = MaterialTheme.colorScheme.primary,
                title = "Repeats from ${returnLeg.toName}",
                detail = if (timeline.totalDurationSeconds > 0.0) {
                    "~${Format.duration(timeline.totalDurationSeconds)} per cycle"
                } else {
                    "Starts over immediately"
                },
                timeColWidth = timeColWidth,
                stackMeridiem = stackMeridiem,
            )
        } else if (timeline.atEnd == AtEnd.STOP) {
            EndFooterRow(
                timeLabel = Format.clockTime(timeline.lastEventAtMs, timeline.startAtMs, is24Hour, zone),
                icon = Icons.Rounded.MyLocation,
                tint = MaterialTheme.extra.real,
                title = "Returns to real location",
                detail = "Mock location stops automatically",
                timeColWidth = timeColWidth,
                stackMeridiem = stackMeridiem,
            )
        }

        timeline.warnings.firstOrNull { it.kind == PreviewWarningKind.REPEAT_ZERO_DURATION }?.let { warn ->
            WarningPill(warn.message, Modifier.padding(top = 8.dp))
        }
    }

    Text(
        "Travel times are offline estimates; live runs use street & transit directions.",
        Modifier.padding(top = 10.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TravelConnectorRow(
    travel: Travel,
    isRoute: Boolean,
    meters: Double,
    seconds: Double,
    estimated: Boolean,
    units: Units,
    timeColWidth: Dp,
) {
    val label = when {
        isRoute -> buildString {
            append("Route")
            if (seconds > 0.0) append(" · ${Format.duration(seconds)}")
            if (meters >= 40.0) append(" · ${Format.distance(meters, units)}")
        }
        travel == Travel.TELEPORT || seconds <= 0.0 -> "Jump"
        else -> buildString {
            append(travel.label)
            append(if (estimated) " · ~${Format.duration(seconds)}" else " · ${Format.duration(seconds)}")
            if (meters >= 40.0) append(" · ${Format.distance(meters, units)}")
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(timeColWidth))
        Box(Modifier.width(NODE_COL_DP.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .width(2.dp)
                    .height(22.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }
        Row(
            Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                if (isRoute) Icons.Rounded.Route else travelIcon(travel),
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PreviewStepRow(
    step: PreviewStep,
    referenceMs: Long,
    is24Hour: Boolean,
    zone: ZoneId,
    hasNext: Boolean,
    timeColWidth: Dp,
    stackMeridiem: Boolean,
    onPickMissingStep: ((Int) -> Unit)?,
) {
    val arriveLabel = Format.clockTime(step.arriveAtMs, referenceMs, is24Hour, zone)
    val leaveLabel = step.leaveAtMs?.let { Format.clockTime(it, referenceMs, is24Hour, zone) }
    val hasIssue = !step.hasTarget || step.lateForUntil
    val dotColor = if (hasIssue) MaterialTheme.extra.paused else MaterialTheme.colorScheme.primary
    val hasInteractiveChip = !step.hasTarget && onPickMissingStep != null

    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .then(if (!hasInteractiveChip) Modifier.semantics(mergeDescendants = true) {} else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        TimeColumnLabel(arriveLabel, timeColWidth, stackMeridiem, Modifier.padding(top = 2.dp))
        Box(
            Modifier.width(NODE_COL_DP.dp).padding(top = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                step.name,
                style = MaterialTheme.typography.titleSmall,
                color = if (step.hasTarget) MaterialTheme.colorScheme.onSurface else MaterialTheme.extra.paused,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val stayLine = when {
                !hasNext -> if (step.linger) "Stays here · Lingers" else "Stays here"
                step.lateForUntil -> null
                step.staySeconds <= 0.0 -> "No stay"
                step.stayUntilMinute != null && leaveLabel != null -> buildString {
                    append("Until $leaveLabel (${Format.duration(step.staySeconds)})")
                    if (step.linger) append(" · Linger")
                }
                else -> buildString {
                    append("Stay ${Format.duration(step.staySeconds)}")
                    if (step.linger) append(" · Linger")
                }
            }
            if (stayLine != null) {
                Row(
                    Modifier.padding(top = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (step.linger) {
                        Icon(
                            Icons.Rounded.Apartment,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        stayLine,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (step.lateForUntil && step.stayUntilMinute != null) {
                WarningPill(
                    text = "Arrives after ${Format.minuteOfDay(step.stayUntilMinute)} · stay skipped",
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (!step.hasTarget) {
                Row(
                    Modifier
                        .padding(top = 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.extra.pausedContainer)
                        .then(
                            if (onPickMissingStep != null) {
                                Modifier.clickable(role = Role.Button, onClickLabel = "Choose place for ${step.name}") {
                                    onPickMissingStep(step.index)
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        Icons.Rounded.Place,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.extra.onPausedContainer,
                    )
                    Text(
                        if (onPickMissingStep != null) "Choose place" else "Place not chosen",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.extra.onPausedContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun EndFooterRow(
    timeLabel: String,
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String,
    timeColWidth: Dp,
    stackMeridiem: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        TimeColumnLabel(timeLabel, timeColWidth, stackMeridiem, Modifier.padding(top = 2.dp))
        Box(
            Modifier.width(NODE_COL_DP.dp).padding(top = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp), tint = tint)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewBadge(text: String, container: Color, content: Color) {
    Text(
        text,
        Modifier
            .clip(CircleShape)
            .background(container)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall.tabular,
        color = content,
        maxLines = 1,
    )
}

@Composable
private fun WarningPill(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.extra.pausedContainer)
            .border(1.dp, MaterialTheme.extra.paused.copy(alpha = 0.35f), MaterialTheme.shapes.small)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            Icons.Rounded.WarningAmber,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.extra.onPausedContainer,
        )
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.extra.onPausedContainer,
        )
    }
}

@Composable
private fun TimeColumnLabel(
    formatted: String,
    width: Dp,
    stackMeridiem: Boolean,
    modifier: Modifier = Modifier,
) {
    val (primary, secondary) = splitClockLabel(formatted, stackMeridiem)
    Column(modifier.width(width)) {
        Text(
            primary,
            style = MaterialTheme.typography.labelMedium.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
        if (secondary != null) {
            Text(
                secondary,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = if (secondary.contains('+')) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Computes the timeline clock column width so 12h and 24h times never clip up to 2.0x font scale.
 * At >= 1.45x in 12h mode, meridiem stacks cleanly on line 2 so step titles keep generous room.
 */
internal fun routineTimeColumnWidthDp(fontScale: Float, is24Hour: Boolean): Float {
    val scale = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2f) else 1f
    return when {
        is24Hour -> (48f * scale).coerceIn(52f, 84f)
        scale >= STACK_MERIDIEM_FONT_SCALE -> (44f * scale).coerceIn(64f, 84f)
        else -> (64f * scale).coerceIn(64f, 92f)
    }
}

/** Splits a formatted clock string (e.g. `"8:00 AM +1d"`) into primary line and optional secondary badge line. */
internal fun splitClockLabel(formatted: String, stackMeridiem: Boolean): Pair<String, String?> {
    val trimmed = formatted.trim()
    val daySplit = trimmed.indexOf(" +")
    val clockPart = if (daySplit > 0) trimmed.substring(0, daySplit) else trimmed
    val dayOffset = if (daySplit > 0) trimmed.substring(daySplit + 1) else null
    if (!stackMeridiem) return clockPart to dayOffset
    val lastSpace = clockPart.indexOfLast { it.isWhitespace() }
    if (lastSpace <= 0) return clockPart to dayOffset
    val time = clockPart.substring(0, lastSpace).trim()
    val meridiem = clockPart.substring(lastSpace + 1).trim()
    if (time.isEmpty() || meridiem.isEmpty()) return clockPart to dayOffset
    val secondary = if (dayOffset != null) "$meridiem $dayOffset" else meridiem
    return time to secondary
}

private const val STACK_MERIDIEM_FONT_SCALE = 1.45f
private const val NODE_COL_DP = 24
