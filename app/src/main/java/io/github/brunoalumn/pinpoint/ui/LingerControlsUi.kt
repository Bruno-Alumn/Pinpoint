package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.BuildingLookupState
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.abs

private val LINGER_MODE_OPTIONS = listOf(
    LingerMode.BUILDING to LingerMode.BUILDING.label,
    LingerMode.AREA to LingerMode.AREA.label,
)

private val LINGER_MODE_ICONS = mapOf(
    LingerMode.BUILDING to Icons.Rounded.Apartment,
    LingerMode.AREA to Icons.Rounded.Radar,
)

private val LINGER_PACE_OPTIONS = listOf(
    LingerPace.CALM to LingerPace.CALM.label,
    LingerPace.NATURAL to LingerPace.NATURAL.label,
    LingerPace.ACTIVE to LingerPace.ACTIVE.label,
)

/** Accent tone applied to selected Linger radius preset chips so live controls stay visually unified. */
internal enum class RadiusChipTone { PRIMARY, SIMULATED, PAUSED }

/** Pure formatting & fallback helpers for Linger controls (kept pure for fast JVM unit tests). */
internal object LingerUiLogic {
    fun radiusChipTone(isLiveDock: Boolean, paused: Boolean): RadiusChipTone = when {
        !isLiveDock -> RadiusChipTone.PRIMARY
        paused -> RadiusChipTone.PAUSED
        else -> RadiusChipTone.SIMULATED
    }

    fun collapsedSummary(
        config: LingerConfig,
        buildingLookup: BuildingLookupState,
        hasBuilding: Boolean,
        previewRadiusM: Double?,
        units: Units,
    ): String = when {
        config.mode == LingerMode.AREA -> {
            "Stays within ${Format.radius(previewRadiusM ?: config.radiusM, units)}  ·  ${config.pace.label} pace"
        }
        buildingLookup == BuildingLookupState.SEARCHING ->
            "Looking for the building"
        hasBuilding ->
            "Stays inside  ·  ${config.pace.label} pace"
        buildingLookup == BuildingLookupState.OFFLINE ->
            "No connection  ·  Try an area"
        buildingLookup == BuildingLookupState.NOT_FOUND ->
            "No building here  ·  Try an area"
        else ->
            "Stays nearby  ·  Try an area"
    }

    /** Returns `(title, detail)` for an inline fallback banner when Building mode has no outline. */
    fun buildingFallbackBanner(
        config: LingerConfig,
        buildingLookup: BuildingLookupState,
        hasBuilding: Boolean,
    ): Pair<String, String>? {
        if (config.mode != LingerMode.BUILDING || hasBuilding) return null
        return when (buildingLookup) {
            BuildingLookupState.OFFLINE ->
                "Building outlines need a connection" to "An area works without one."
            BuildingLookupState.NOT_FOUND ->
                "No building here" to "Wandering nearby, or switch to an area."
            BuildingLookupState.IDLE, BuildingLookupState.SEARCHING, BuildingLookupState.FOUND -> null
        }
    }
}

/**
 * Collapsible live Linger controls shown in the map dock while lingering (or searching for a building).
 * Lets the user switch between Building and Custom Area, resize the wander ring smoothly, and tune pace live.
 */
@Composable
fun LingerControls(
    config: LingerConfig,
    open: Boolean,
    onToggleOpen: () -> Unit,
    buildingLookup: BuildingLookupState,
    hasBuilding: Boolean,
    paused: Boolean,
    units: Units,
    previewRadiusM: Double?,
    onPreviewRadius: (Double?) -> Unit,
    onChange: (LingerConfig, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        onDispose { onPreviewRadius(null) }
    }
    val accent = if (paused) MaterialTheme.extra.paused else MaterialTheme.extra.simulated
    val summary = LingerUiLogic.collapsedSummary(
        config = config,
        buildingLookup = buildingLookup,
        hasBuilding = hasBuilding,
        previewRadiusM = previewRadiusM,
        units = units,
    )
    val fallbackBanner = LingerUiLogic.buildingFallbackBanner(config, buildingLookup, hasBuilding)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "Hide linger options" else "Show linger options",
                    onClick = onToggleOpen,
                )
                .heightIn(min = 48.dp)
                .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (config.mode == LingerMode.AREA) Icons.Rounded.Radar else Icons.Rounded.Apartment,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.extra.inkFor(accent, MaterialTheme.colorScheme),
            )
            Text(
                text = summary,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val turn by animateFloatAsState(if (open) 180f else 0f, label = "lingerChevron")
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(22.dp).rotate(turn),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(open, enter = PinpointMotion.expandEnter, exit = PinpointMotion.expandExit) {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Segmented(
                    options = LINGER_MODE_OPTIONS,
                    selected = config.mode,
                    onSelect = { mode ->
                        if (mode != config.mode) {
                            onPreviewRadius(null)
                            onChange(config.copy(mode = mode), mode == LingerMode.AREA)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icons = LINGER_MODE_ICONS,
                )
                if (fallbackBanner != null) {
                    BuildingFallbackCard(
                        title = fallbackBanner.first,
                        detail = fallbackBanner.second,
                        offline = buildingLookup == BuildingLookupState.OFFLINE,
                        onSwitchToArea = {
                            onPreviewRadius(null)
                            onChange(config.copy(mode = LingerMode.AREA), true)
                        },
                    )
                }
                AnimatedVisibility(
                    visible = config.mode == LingerMode.AREA,
                    enter = PinpointMotion.expandEnter,
                    exit = PinpointMotion.expandExit,
                ) {
                    LingerRadiusPicker(
                        radiusM = config.radiusM,
                        units = units,
                        accentColor = accent,
                        chipAccent = when (LingerUiLogic.radiusChipTone(isLiveDock = true, paused = paused)) {
                            RadiusChipTone.SIMULATED -> MaterialTheme.extra.simulated
                            RadiusChipTone.PAUSED -> MaterialTheme.extra.paused
                            RadiusChipTone.PRIMARY -> null
                        },
                        onPreview = { r -> onPreviewRadius(r) },
                        onCommit = { r ->
                            onPreviewRadius(null)
                            onChange(config.copy(radiusM = r), true)
                        },
                    )
                }
                Segmented(
                    options = LINGER_PACE_OPTIONS,
                    selected = config.pace,
                    onSelect = { pace ->
                        if (pace != config.pace) onChange(config.copy(pace = pace), false)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun BuildingFallbackCard(
    title: String,
    detail: String,
    offline: Boolean,
    onSwitchToArea: () -> Unit,
) {
    val extra = MaterialTheme.extra
    val fontScale = LocalDensity.current.fontScale
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = extra.pausedContainer,
        contentColor = extra.onPausedContainer,
        border = BorderStroke(1.dp, extra.paused.copy(alpha = 0.35f)),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = fontScale >= 1.35f || maxWidth < 320.dp
            if (stack) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (offline) Icons.Rounded.CloudOff else Icons.Rounded.Radar,
                            contentDescription = null,
                            modifier = Modifier.padding(top = 2.dp).size(18.dp),
                            tint = extra.paused,
                        )
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelLarge,
                                color = extra.onPausedContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.onPausedContainer.copy(alpha = 0.85f),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    PinpointChip(
                        label = "Area",
                        selected = false,
                        onClick = onSwitchToArea,
                        modifier = Modifier.align(Alignment.End),
                        icon = Icons.Rounded.Radar,
                        accent = extra.simulated,
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (offline) Icons.Rounded.CloudOff else Icons.Rounded.Radar,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = extra.paused,
                    )
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                        Text(
                            title,
                            style = MaterialTheme.typography.labelLarge,
                            color = extra.onPausedContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = extra.onPausedContainer.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PinpointChip(
                        label = "Area",
                        selected = false,
                        onClick = onSwitchToArea,
                        icon = Icons.Rounded.Radar,
                        accent = extra.simulated,
                    )
                }
            }
        }
    }
}

@Composable
private fun LingerRadiusPicker(
    radiusM: Double,
    units: Units,
    accentColor: Color,
    chipAccent: Color?,
    onPreview: (Double) -> Unit,
    onCommit: (Double) -> Unit,
) {
    var slider by remember { mutableFloatStateOf(LingerConfig.radiusToSlider(radiusM)) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(radiusM, dragging) {
        if (!dragging) slider = LingerConfig.radiusToSlider(radiusM)
    }
    val shownMeters = LingerConfig.sliderToRadius(slider)
    val presetScroll = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fadeLeft = if (rtl) presetScroll.canScrollForward else presetScroll.canScrollBackward
    val fadeRight = if (rtl) presetScroll.canScrollBackward else presetScroll.canScrollForward
    val needsEdgeFade = fadeLeft || fadeRight
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Wander radius",
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                Format.radius(shownMeters, units),
                style = MaterialTheme.typography.titleSmall.tabular,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    compositingStrategy = if (needsEdgeFade) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .drawWithContent {
                    drawContent()
                    if (!needsEdgeFade) return@drawWithContent
                    val fadePx = 18.dp.toPx().coerceAtMost(size.width * 0.25f)
                    if (fadeLeft) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black,
                                startX = 0f,
                                endX = fadePx,
                            ),
                            topLeft = Offset.Zero,
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    if (fadeRight) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Black,
                                1f to Color.Transparent,
                                startX = size.width - fadePx,
                                endX = size.width,
                            ),
                            topLeft = Offset(size.width - fadePx, 0f),
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
                .horizontalScroll(presetScroll)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (preset in LingerConfig.RADIUS_PRESETS_M) {
                val active = abs(shownMeters - preset) < 1.0
                PinpointChip(
                    label = Format.radius(preset, units),
                    selected = active,
                    onClick = {
                        dragging = false
                        slider = LingerConfig.radiusToSlider(preset)
                        onCommit(preset)
                    },
                    modifier = Modifier.revealed(active),
                    accent = chipAccent,
                    role = Role.RadioButton,
                    horizontalPadding = 9.dp,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        ThinSlider(
            value = slider,
            onChange = { next ->
                dragging = true
                slider = next
                onPreview(LingerConfig.sliderToRadius(next))
            },
            label = "Wander radius",
            valueText = Format.radius(shownMeters, units),
            modifier = Modifier.fillMaxWidth(),
            onDone = {
                dragging = false
                onCommit(LingerConfig.sliderToRadius(slider))
            },
            accentColor = accentColor,
        )
    }
}

/** Settings section for configuring default Linger mode, area radius, and pace. */
@Composable
fun LingerSettingsContent(
    config: LingerConfig,
    units: Units,
    onChange: (LingerConfig) -> Unit,
) {
    Column {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
            Text("Wander zone", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (config.mode == LingerMode.BUILDING) {
                    "Stays inside the nearest building"
                } else {
                    "Stays within a circle you set, and works offline"
                },
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Segmented(
                options = LINGER_MODE_OPTIONS,
                selected = config.mode,
                onSelect = { mode -> onChange(config.copy(mode = mode)) },
                modifier = Modifier.fillMaxWidth(),
                icons = LINGER_MODE_ICONS,
            )
        }
        AnimatedVisibility(
            visible = config.mode == LingerMode.AREA,
            enter = PinpointMotion.expandEnter,
            exit = PinpointMotion.expandExit,
        ) {
            Column {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)) {
                    // Preview locally while dragging; persist to Settings only on release or preset tap.
                    LingerRadiusPicker(
                        radiusM = config.radiusM,
                        units = units,
                        accentColor = MaterialTheme.colorScheme.primary,
                        chipAccent = null,
                        onPreview = {},
                        onCommit = { r -> onChange(config.copy(radiusM = r)) },
                    )
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
            Text("Pace", style = MaterialTheme.typography.bodyLarge)
            Text(
                when (config.pace) {
                    LingerPace.CALM -> "Gentle stroll with longer rests"
                    LingerPace.NATURAL -> "Walks a little, rests a little"
                    LingerPace.ACTIVE -> "Brisk walking with brief stops"
                },
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Segmented(
                options = LINGER_PACE_OPTIONS,
                selected = config.pace,
                onSelect = { pace -> onChange(config.copy(pace = pace)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
