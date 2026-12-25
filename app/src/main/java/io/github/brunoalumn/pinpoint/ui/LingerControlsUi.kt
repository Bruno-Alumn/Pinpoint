package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.data.Units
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

/**
 * Collapsible live Linger controls shown in the map dock while lingering (or searching for a building).
 * Lets the user switch between Building and Custom Area, resize the wander ring, and tune pace live.
 */
@Composable
fun LingerControls(
    config: LingerConfig,
    open: Boolean,
    onToggleOpen: () -> Unit,
    searchingBuilding: Boolean,
    hasBuilding: Boolean,
    paused: Boolean,
    units: Units,
    onChange: (LingerConfig, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = if (paused) MaterialTheme.extra.paused else MaterialTheme.extra.simulated
    val summary = when {
        config.mode == LingerMode.AREA ->
            "Area  ·  ${Format.radius(config.radiusM, units)}  ·  ${config.pace.label}"
        searchingBuilding ->
            "Building  ·  Finding outline…"
        hasBuilding ->
            "Building  ·  ${config.pace.label}"
        else ->
            "No building nearby  ·  Switch to Area"
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "Hide linger options" else "Show linger options",
                    onClick = onToggleOpen,
                )
                .padding(start = 14.dp, end = 10.dp)
                .height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (config.mode == LingerMode.AREA) Icons.Rounded.Radar else Icons.Rounded.Apartment,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = accent,
            )
            Text(
                text = summary,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                maxLines = 1,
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
                        if (mode != config.mode) onChange(config.copy(mode = mode), mode == LingerMode.AREA)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icons = LINGER_MODE_ICONS,
                )
                AnimatedVisibility(
                    visible = config.mode == LingerMode.AREA,
                    enter = PinpointMotion.expandEnter,
                    exit = PinpointMotion.expandExit,
                ) {
                    LingerRadiusPicker(
                        radiusM = config.radiusM,
                        units = units,
                        accentColor = accent,
                        onPreview = { r -> onChange(config.copy(radiusM = r), false) },
                        onCommit = { r -> onChange(config.copy(radiusM = r), true) },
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
private fun LingerRadiusPicker(
    radiusM: Double,
    units: Units,
    accentColor: Color,
    onPreview: (Double) -> Unit,
    onCommit: (Double) -> Unit,
) {
    var slider by remember { mutableFloatStateOf(LingerConfig.radiusToSlider(radiusM)) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(radiusM, dragging) {
        if (!dragging) slider = LingerConfig.radiusToSlider(radiusM)
    }
    val shownMeters = LingerConfig.sliderToRadius(slider)
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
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
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    role = Role.RadioButton,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        ThinSlider(
            value = slider,
            onChange = { next ->
                dragging = true
                slider = next
                val snapped = LingerConfig.sliderToRadius(next)
                if (abs(snapped - radiusM) >= 0.5) onPreview(snapped)
            },
            label = "Wander radius, ${Format.radius(shownMeters, units)}",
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
                    "Wanders inside the nearest OpenStreetMap building with indoor signal drift"
                } else {
                    "Wanders outdoors within a custom circular radius—works fully offline"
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
                    LingerRadiusPicker(
                        radiusM = config.radiusM,
                        units = units,
                        accentColor = MaterialTheme.colorScheme.primary,
                        onPreview = { r -> onChange(config.copy(radiusM = r)) },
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
                    LingerPace.NATURAL -> "Balanced walking and natural pauses"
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
