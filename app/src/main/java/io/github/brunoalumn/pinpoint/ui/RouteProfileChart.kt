package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.pinpoint.core.ProfileMetric
import io.github.brunoalumn.pinpoint.core.RouteProfile
import io.github.brunoalumn.pinpoint.core.RouteProfilePoint
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Collapsible elevation & speed profile section shared by Route Editor and Route Player.
 *
 * When [liveProgress] is non-null (Route Player), the chart highlights travelled progress and
 * dragging scrubs playback via [onScrub] / [onScrubEnd]. When null (Route Editor), dragging
 * inspects elevation, speed, and map position along the planned route.
 */
@Composable
fun RouteProfileSection(
    profile: RouteProfile,
    open: Boolean,
    onToggleOpen: () -> Unit,
    selectedMetric: ProfileMetric,
    onSelectMetric: (ProfileMetric) -> Unit,
    units: Units,
    accentColor: Color,
    loadingElevation: Boolean,
    elevationFailed: Boolean,
    onRetryElevation: () -> Unit,
    modifier: Modifier = Modifier,
    liveProgress: Float? = null,
    returning: Boolean = false,
    externalScrubFraction: Float? = null,
    onScrub: ((Float, RouteProfilePoint) -> Unit)? = null,
    onScrubEnd: ((Float) -> Unit)? = null,
    onScrubCancel: (() -> Unit)? = null,
) {
    val activeMetric = if (selectedMetric == ProfileMetric.ELEVATION && !profile.hasElevation && !loadingElevation && !elevationFailed) {
        ProfileMetric.SPEED
    } else {
        selectedMetric
    }
    val summaryMetric = profile.preferredMetric(selectedMetric)
    val summaryIcon = if (summaryMetric == ProfileMetric.ELEVATION) Icons.Rounded.Terrain else Icons.Rounded.Speed
    val summaryText = remember(profile, summaryMetric, units, loadingElevation) {
        profileSummaryText(profile, summaryMetric, units, loadingElevation)
    }

    // Heights that arrive late are still the same route.
    var localScrub by remember(profile.totalMeters) { mutableStateOf<Float?>(null) }
    val inspectFraction = localScrub ?: externalScrubFraction
    val inspectedPoint = remember(profile, inspectFraction) {
        inspectFraction?.let { profile.sampleAt(it) }
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button, onClickLabel = if (open) "Hide route profile" else "Show route profile", onClick = onToggleOpen)
                .heightIn(min = 48.dp)
                .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(summaryIcon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                summaryText,
                Modifier.weight(1f).padding(horizontal = 10.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (loadingElevation) {
                CircularProgressIndicator(
                    Modifier.padding(end = 6.dp).size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = accentColor,
                )
            }
            val turn by animateFloatAsState(if (open) 180f else 0f, label = "profileChevron")
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(22.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        AnimatedVisibility(open, enter = PinpointMotion.expandEnter, exit = PinpointMotion.expandExit) {
            Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp)) {
                if (inspectedPoint != null) {
                    InspectReadoutRow(
                        point = inspectedPoint,
                        metric = if (activeMetric == ProfileMetric.ELEVATION && profile.hasElevation) ProfileMetric.ELEVATION else ProfileMetric.SPEED,
                        units = units,
                        accentColor = accentColor,
                    )
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FlowRow(
                            Modifier.weight(1f, fill = false).selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MetricPill(
                                label = "Elevation",
                                icon = Icons.Rounded.Terrain,
                                selected = activeMetric == ProfileMetric.ELEVATION,
                                accentColor = accentColor,
                                onClick = { onSelectMetric(ProfileMetric.ELEVATION) },
                            )
                            MetricPill(
                                label = "Speed",
                                icon = Icons.Rounded.Speed,
                                selected = activeMetric == ProfileMetric.SPEED,
                                accentColor = accentColor,
                                onClick = { onSelectMetric(ProfileMetric.SPEED) },
                            )
                        }
                        if (LocalDensity.current.fontScale < 1.5f) {
                            Text(
                                if (liveProgress != null) "Drag to scrub" else "Drag to inspect",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                val showElevationUnavailable = activeMetric == ProfileMetric.ELEVATION && !profile.hasElevation
                if (showElevationUnavailable) {
                    ElevationStatusBox(
                        loading = loadingElevation,
                        failed = elevationFailed,
                        accentColor = accentColor,
                        onRetry = onRetryElevation,
                    )
                } else {
                    val plotMetric = if (activeMetric == ProfileMetric.ELEVATION && profile.hasElevation) {
                        ProfileMetric.ELEVATION
                    } else {
                        ProfileMetric.SPEED
                    }
                    InteractiveProfileCanvas(
                        profile = profile,
                        metric = plotMetric,
                        summary = summaryText,
                        units = units,
                        accentColor = accentColor,
                        progressFraction = liveProgress,
                        returning = returning,
                        inspectFraction = inspectFraction,
                        onTapFraction = { fraction ->
                            if (liveProgress != null) {
                                // In Player mode, tapping jumps immediately.
                                localScrub = null
                                profile.sampleAt(fraction)?.let { pt -> onScrub?.invoke(fraction, pt) }
                                onScrubEnd?.invoke(fraction)
                            } else {
                                // In Editor mode, tapping pins the inspection readout & map marker; tapping near it again clears.
                                val prev = localScrub
                                if (prev != null && kotlin.math.abs(prev - fraction) < 0.04f) {
                                    localScrub = null
                                    onScrubCancel?.invoke()
                                } else {
                                    localScrub = fraction
                                    profile.sampleAt(fraction)?.let { pt -> onScrub?.invoke(fraction, pt) }
                                }
                            }
                        },
                        onScrubChange = { fraction ->
                            localScrub = fraction
                            profile.sampleAt(fraction)?.let { pt -> onScrub?.invoke(fraction, pt) }
                        },
                        onScrubDone = { fraction ->
                            localScrub = null
                            onScrubEnd?.invoke(fraction)
                        },
                        onScrubAbort = {
                            localScrub = null
                            onScrubCancel?.invoke()
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))
                ProfileStatsFooter(
                    profile = profile,
                    metric = activeMetric,
                    units = units,
                    loadingElevation = loadingElevation,
                    elevationFailed = elevationFailed,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun MetricPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    val dark = MaterialTheme.extra.dark
    val fill = if (selected) accentColor.copy(alpha = if (dark) 0.24f else 0.14f) else Color.Transparent
    val ink = if (selected) MaterialTheme.extra.inkFor(accentColor, MaterialTheme.colorScheme) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(fill)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = ink)
        Text(label, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
    }
}

@Composable
private fun InspectReadoutRow(
    point: RouteProfilePoint,
    metric: ProfileMetric,
    units: Units,
    accentColor: Color,
) {
    val primary = when (metric) {
        ProfileMetric.ELEVATION -> point.elevationM?.let { Format.meters(it, units) } ?: Format.speed(point.speedKmh, units)
        ProfileMetric.SPEED -> Format.speed(point.speedKmh, units)
    }
    val secondary = when (metric) {
        ProfileMetric.ELEVATION -> Format.speed(point.speedKmh, units)
        ProfileMetric.SPEED -> point.elevationM?.let { Format.meters(it, units) }
    }
    val detailText = listOfNotNull(secondary, Format.distance(point.distanceMeters, units)).joinToString(" · ")
    val trailingText = point.activity ?: "${(point.fraction * 100f).roundToInt()}%"
    if (LocalDensity.current.fontScale >= 1.35f) {
        FlowRow(
            Modifier.fillMaxWidth().heightIn(min = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accentColor))
                Text(
                    primary,
                    style = MaterialTheme.typography.labelLarge.tabular,
                    color = MaterialTheme.extra.inkFor(accentColor, MaterialTheme.colorScheme),
                    maxLines = 1,
                )
            }
            Text(
                detailText,
                style = MaterialTheme.typography.labelMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                trailingText,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 30.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accentColor))
            Text(
                primary,
                style = MaterialTheme.typography.labelLarge.tabular,
                color = MaterialTheme.extra.inkFor(accentColor, MaterialTheme.colorScheme),
                maxLines = 1,
            )
            Text(
                detailText,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                trailingText,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ElevationStatusBox(
    loading: Boolean,
    failed: Boolean,
    accentColor: Color,
    onRetry: () -> Unit,
) {
    val stack = LocalDensity.current.fontScale >= 1.45f
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = accentColor)
                Text(
                    "Loading terrain elevation…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (stack) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (failed) "Couldn't load elevation" else "No elevation data yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                AccentTextButton("Retry", onRetry)
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (failed) "Couldn't load elevation" else "No elevation data yet",
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AccentTextButton("Retry", onRetry)
            }
        }
    }
}

@Composable
private fun InteractiveProfileCanvas(
    profile: RouteProfile,
    metric: ProfileMetric,
    summary: String,
    units: Units,
    accentColor: Color,
    progressFraction: Float?,
    returning: Boolean,
    inspectFraction: Float?,
    onTapFraction: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubDone: (Float) -> Unit,
    onScrubAbort: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val latestTap by rememberUpdatedState(onTapFraction)
    val latestChange by rememberUpdatedState(onScrubChange)
    val latestDone by rememberUpdatedState(onScrubDone)
    val latestAbort by rememberUpdatedState(onScrubAbort)

    val (minVal, maxVal) = remember(profile, metric) { valueBounds(profile, metric) }
    val topLabel = remember(maxVal, metric, units) { formatAxisValue(maxVal, metric, units) }
    val bottomLabel = remember(minVal, metric, units) { formatAxisValue(minVal, metric, units) }

    val localDensity = LocalDensity.current
    val density = localDensity.density
    val chartHeight = (104f + (localDensity.fontScale - 1f).coerceIn(0f, 1f) * 28f).dp
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val labelBackdrop = MaterialTheme.colorScheme.surfaceContainerLow
    val drawCache = remember(accentColor, density) { ProfileDrawCache(accentColor, density) }

    val chartLabel = if (metric == ProfileMetric.ELEVATION) "Elevation profile chart" else "Speed profile chart"
    Box(
        Modifier
            .fillMaxWidth()
            .height(chartHeight)
            .semantics {
                contentDescription = chartLabel
                stateDescription = summary
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val fraction = (offset.x / width).coerceIn(0f, 1f)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestTap(fraction)
                }
            }
            .pointerInput(Unit) {
                var lastFraction = 0f
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        lastFraction = (offset.x / width).coerceIn(0f, 1f)
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestChange(lastFraction)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        lastFraction = (change.position.x / width).coerceIn(0f, 1f)
                        latestChange(lastFraction)
                    },
                    onDragEnd = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestDone(lastFraction)
                    },
                    onDragCancel = { latestAbort() },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val padTop = 10.dp.toPx()
            val padBottom = 10.dp.toPx()
            val plotHeight = (size.height - padTop - padBottom).coerceAtLeast(1f)
            val width = size.width.coerceAtLeast(1f)
            val span = (maxVal - minVal).coerceAtLeast(1e-3)

            // Three calm horizontal reference gridlines (max, mid, min).
            val hairline = 1.dp.toPx()
            for (step in 0..2) {
                val y = padTop + plotHeight * (step / 2f)
                drawLine(gridColor, Offset(0f, y), Offset(width, y), strokeWidth = hairline)
            }

            val pts = profile.points
            if (pts.size < 2) return@Canvas

            fun xOf(fraction: Float): Float = (fraction.coerceIn(0f, 1f) * width)
            fun yOf(value: Double): Float {
                val norm = ((value - minVal) / span).toFloat().coerceIn(0f, 1f)
                return padTop + plotHeight * (1f - norm)
            }
            fun valueOf(pt: RouteProfilePoint): Double = when (metric) {
                ProfileMetric.ELEVATION -> pt.elevationM ?: minVal
                ProfileMetric.SPEED -> pt.speedKmh
            }

            val strokePath = drawCache.strokePath
            val fillPath = drawCache.fillPath
            strokePath.rewind()
            fillPath.rewind()
            val firstX = xOf(pts[0].fraction)
            val firstY = yOf(valueOf(pts[0]))
            strokePath.moveTo(firstX, firstY)
            fillPath.moveTo(firstX, padTop + plotHeight)
            fillPath.lineTo(firstX, firstY)
            for (i in 1 until pts.size) {
                val x = xOf(pts[i].fraction)
                val y = yOf(valueOf(pts[i]))
                strokePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            val lastX = xOf(pts.last().fraction)
            fillPath.lineTo(lastX, padTop + plotHeight)
            fillPath.close()

            drawCache.ensureGradients(padTop, padTop + plotHeight)
            val cursorFraction = inspectFraction ?: progressFraction
            if (cursorFraction != null) {
                val splitX = xOf(cursorFraction)
                // Travelled portion carries richer fill; remaining portion stays calm.
                // On a ping-pong return leg the dot moves right-to-left, so [splitX..width] is travelled.
                val leftBrush = if (returning) drawCache.remainingBrush else drawCache.travelledBrush
                val rightBrush = if (returning) drawCache.travelledBrush else drawCache.remainingBrush
                clipRect(left = 0f, top = 0f, right = splitX, bottom = size.height) {
                    drawPath(fillPath, leftBrush)
                }
                clipRect(left = splitX, top = 0f, right = width, bottom = size.height) {
                    drawPath(fillPath, rightBrush)
                }
            } else {
                drawPath(fillPath, drawCache.neutralBrush)
            }

            drawPath(
                strokePath,
                color = accentColor,
                style = drawCache.lineStroke,
            )

            // Subtle stop/halt dots on realistic speed profiles.
            if (metric == ProfileMetric.SPEED && profile.speed.realistic) {
                val r = 2.25.dp.toPx()
                val baseY = padTop + plotHeight
                for (pt in pts) {
                    if (pt.halted) {
                        drawCircle(accentColor.copy(alpha = 0.7f), r, Offset(xOf(pt.fraction), baseY))
                    }
                }
            }

            // Live playback or interactive scrub cursor.
            if (cursorFraction != null) {
                val sampled = profile.sampleAt(cursorFraction)
                if (sampled != null) {
                    val cx = xOf(sampled.fraction)
                    val cy = yOf(valueOf(sampled))
                    drawLine(
                        color = accentColor.copy(alpha = if (inspectFraction != null) 0.75f else 0.45f),
                        start = Offset(cx, padTop),
                        end = Offset(cx, padTop + plotHeight),
                        strokeWidth = 1.25.dp.toPx(),
                    )
                    drawCircle(accentColor.copy(alpha = 0.24f), 9.dp.toPx(), Offset(cx, cy))
                    drawCircle(Color.White, 5.dp.toPx(), Offset(cx, cy))
                    drawCircle(accentColor, 3.25.dp.toPx(), Offset(cx, cy))
                }
            }
        }

        // Crisp, unobtrusive Y-axis bounds tucked inside the physical left edge (matching the LTR canvas plot).
        AxisTag(topLabel, labelColor, labelBackdrop, Modifier.align(AbsoluteAlignment.TopLeft).absolutePadding(left = 6.dp, top = 4.dp))
        AxisTag(bottomLabel, labelColor, labelBackdrop, Modifier.align(AbsoluteAlignment.BottomLeft).absolutePadding(left = 6.dp, bottom = 4.dp))
    }
}

@Composable
private fun AxisTag(text: String, ink: Color, backdrop: Color, modifier: Modifier) {
    Text(
        text = text,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(backdrop)
            .padding(horizontal = 4.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall.tabular.copy(fontSize = 10.sp, lineHeight = 12.sp),
        color = ink,
        maxLines = 1,
    )
}

@Composable
private fun ProfileStatsFooter(
    profile: RouteProfile,
    metric: ProfileMetric,
    units: Units,
    loadingElevation: Boolean,
    elevationFailed: Boolean,
) {
    val left: String
    val right: String
    if (metric == ProfileMetric.ELEVATION) {
        val ele = profile.elevation
        if (ele != null) {
            left = "↑ ${Format.meters(ele.gainM, units)}  ·  ↓ ${Format.meters(ele.lossM, units)}"
            right = "${Format.meters(ele.minM, units)} – ${Format.meters(ele.maxM, units)}"
        } else {
            left = if (loadingElevation) "Fetching terrain height" else if (elevationFailed) "Unavailable" else "Elevation"
            right = Format.distance(profile.totalMeters, units)
        }
    } else {
        val spd = profile.speed
        left = "Avg ${Format.speed(spd.avgKmh, units)}  ·  Peak ${Format.speed(spd.maxKmh, units)}"
        right = when {
            spd.realistic && spd.halts > 0 -> "${spd.halts} ${if (spd.halts == 1) "stop" else "stops"}"
            spd.realistic -> "Realistic pace"
            else -> "Steady pace"
        }
    }
    if (LocalDensity.current.fontScale >= 1.35f) {
        Column(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                left,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                right,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                left,
                Modifier.weight(1f).padding(end = 8.dp),
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                right,
                style = MaterialTheme.typography.labelSmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Pre-allocated paths, stroke, and gradient shaders so scrubbing and playback allocate zero objects per frame. */
private class ProfileDrawCache(accentColor: Color, density: Float) {
    val strokePath = Path()
    val fillPath = Path()
    val lineStroke = Stroke(width = 2f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
    private val travelledColors = listOf(accentColor.copy(alpha = 0.32f), accentColor.copy(alpha = 0.04f))
    private val remainingColors = listOf(accentColor.copy(alpha = 0.13f), accentColor.copy(alpha = 0.01f))
    private val neutralColors = listOf(accentColor.copy(alpha = 0.24f), accentColor.copy(alpha = 0.02f))
    private var cachedStartY = Float.NaN
    private var cachedEndY = Float.NaN
    lateinit var travelledBrush: Brush
        private set
    lateinit var remainingBrush: Brush
        private set
    lateinit var neutralBrush: Brush
        private set

    fun ensureGradients(startY: Float, endY: Float) {
        if (startY == cachedStartY && endY == cachedEndY) return
        cachedStartY = startY
        cachedEndY = endY
        travelledBrush = Brush.verticalGradient(travelledColors, startY = startY, endY = endY)
        remainingBrush = Brush.verticalGradient(remainingColors, startY = startY, endY = endY)
        neutralBrush = Brush.verticalGradient(neutralColors, startY = startY, endY = endY)
    }
}

internal fun valueBounds(profile: RouteProfile, metric: ProfileMetric): Pair<Double, Double> = when (metric) {
    ProfileMetric.ELEVATION -> {
        val ele = profile.elevation ?: return 0.0 to 10.0
        val span = ele.maxM - ele.minM
        if (span < 10.0) {
            val mid = (ele.minM + ele.maxM) / 2.0
            (mid - 6.0) to (mid + 6.0)
        } else {
            (ele.minM - span * 0.08) to (ele.maxM + span * 0.12)
        }
    }
    ProfileMetric.SPEED -> {
        val ceiling = max(profile.speed.maxKmh * 1.15, 10.0)
        0.0 to ceiling
    }
}

private fun formatAxisValue(value: Double, metric: ProfileMetric, units: Units): String = when (metric) {
    ProfileMetric.ELEVATION -> Format.meters(value, units)
    ProfileMetric.SPEED -> Format.speed(value, units)
}

internal fun profileSummaryText(
    profile: RouteProfile,
    metric: ProfileMetric,
    units: Units,
    loadingElevation: Boolean,
): String {
    if (metric == ProfileMetric.ELEVATION) {
        val ele = profile.elevation
        if (ele != null) {
            return "Elevation  ·  ↑ ${Format.meters(ele.gainM, units)}  ·  ↓ ${Format.meters(ele.lossM, units)}"
        }
        if (loadingElevation) return "Elevation  ·  Loading…"
    }
    val spd = profile.speed
    return if (spd.realistic) {
        "Speed  ·  Avg ${Format.speed(spd.avgKmh, units)}  ·  Peak ${Format.speed(spd.maxKmh, units)}"
    } else {
        // The pace is set, and shown, right below.
        "Elevation and speed"
    }
}
