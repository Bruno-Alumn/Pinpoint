package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPreset
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPresets
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import java.util.UUID

/** Settings section for viewing, adding, editing, reordering, and resetting floating joystick speed presets. */
@Composable
fun JoystickPresetsContent(
    presets: List<JoystickSpeedPreset>,
    units: Units,
    onChange: (List<JoystickSpeedPreset>) -> Unit,
) {
    val clean = remember(presets) { JoystickSpeedPresets.sanitize(presets) }
    val customized = remember(clean) { !JoystickSpeedPresets.isDefault(clean) }
    /** Null while closed, blank for a new preset, or else the id of the one being edited. */
    var dialogTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = fontScale >= 1.35f || maxWidth < 300.dp
        if (stack) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            ) {
                Text("Speed presets", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${clean.size} of ${JoystickSpeedPresets.MAX_PRESETS} · Tap a preset to edit",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (customized) {
                        AccentTextButton("Reset", { onChange(JoystickSpeedPresets.DEFAULTS) })
                    }
                    RowAction(
                        "Add",
                        { dialogTarget = "" },
                        enabled = clean.size < JoystickSpeedPresets.MAX_PRESETS,
                    )
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 4.dp)) {
                    Text("Speed presets", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${clean.size} of ${JoystickSpeedPresets.MAX_PRESETS} · Tap a preset to edit",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (customized) {
                    AccentTextButton("Reset", { onChange(JoystickSpeedPresets.DEFAULTS) })
                }
                RowAction(
                    "Add",
                    { dialogTarget = "" },
                    enabled = clean.size < JoystickSpeedPresets.MAX_PRESETS,
                )
            }
        }
    }

    clean.forEachIndexed { index, preset ->
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        PresetSettingsRow(
            preset = preset,
            units = units,
            canMoveUp = index > 0,
            canMoveDown = index < clean.lastIndex,
            onEdit = { dialogTarget = preset.id },
            onMoveUp = { onChange(JoystickSpeedPresets.movePreset(clean, index, index - 1)) },
            onMoveDown = { onChange(JoystickSpeedPresets.movePreset(clean, index, index + 1)) },
        )
    }

    val target = dialogTarget
    val edited = clean.firstOrNull { it.id == target }
    when {
        target == "" -> JoystickPresetDialog(
            editing = null,
            existingPresets = clean,
            units = units,
            canDelete = false,
            onDismiss = { dialogTarget = null },
            onSave = { label, kmh ->
                val id = "preset_${UUID.randomUUID().toString().take(8)}"
                onChange(JoystickSpeedPresets.addPreset(clean, label, kmh, id))
                dialogTarget = null
            },
            onDelete = {},
        )
        edited != null -> JoystickPresetDialog(
            editing = edited,
            existingPresets = clean,
            units = units,
            canDelete = clean.size > JoystickSpeedPresets.MIN_PRESETS,
            onDismiss = { dialogTarget = null },
            onSave = { label, kmh ->
                onChange(JoystickSpeedPresets.updatePreset(clean, edited.id, label, kmh))
                dialogTarget = null
            },
            onDelete = {
                onChange(JoystickSpeedPresets.removePreset(clean, edited.id))
                dialogTarget = null
            },
        )
    }
}

@Composable
private fun PresetSettingsRow(
    preset: JoystickSpeedPreset,
    units: Units,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val speedLabel = Format.speedFine(preset.kmh, units)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = fontScale >= 1.35f || maxWidth < 300.dp
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = "Edit ${preset.label} preset", onClick = onEdit)
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (stack) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        preset.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        modifier = Modifier.widthIn(min = 72.dp).heightIn(min = 28.dp),
                        shape = MaterialTheme.shapes.small,
                        color = colors.surfaceContainerHigh,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Box(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
                            Text(
                                speedLabel,
                                style = MaterialTheme.typography.labelLarge.tabular,
                                color = colors.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.widthIn(min = 82.dp).heightIn(min = 32.dp),
                    shape = MaterialTheme.shapes.small,
                    color = colors.surfaceContainerHigh,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                        Text(
                            speedLabel,
                            style = MaterialTheme.typography.labelLarge.tabular,
                            color = colors.primary,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    preset.label,
                    Modifier.weight(1f).padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ReorderButton(
                icon = Icons.Rounded.KeyboardArrowUp,
                label = "Move ${preset.label} up",
                enabled = canMoveUp,
                onClick = onMoveUp,
            )
            ReorderButton(
                icon = Icons.Rounded.KeyboardArrowDown,
                label = "Move ${preset.label} down",
                enabled = canMoveDown,
                onClick = onMoveDown,
            )
        }
    }
}

@Composable
private fun ReorderButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.28f)
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(20.dp), tint = tint)
    }
}

@Composable
private fun JoystickPresetDialog(
    editing: JoystickSpeedPreset?,
    existingPresets: List<JoystickSpeedPreset>,
    units: Units,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, Double) -> Unit,
    onDelete: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val unitSuffix = if (units == Units.METRIC) "km/h" else "mph"
    val initialKmh = editing?.kmh ?: 9.5
    var label by rememberSaveable(editing?.id) { mutableStateOf(editing?.label.orEmpty()) }
    var speedText by rememberSaveable(editing?.id, units) {
        mutableStateOf(formatInputSpeed(initialKmh, units))
    }
    val parsedKmh = JoystickSpeedPresets.parseDisplaySpeedToKmh(speedText, units)
    val sliderKmh = parsedKmh ?: initialKmh
    val suggestions = remember(editing, existingPresets) {
        if (editing == null) JoystickSpeedPresets.availableSuggestions(existingPresets) else emptyList()
    }
    val canSave = label.trim().isNotEmpty() && parsedKmh != null
    val commitSave = {
        val kmh = parsedKmh
        if (label.trim().isNotEmpty() && kmh != null) onSave(label, kmh)
    }
    val minLabel = formatPlainNumber(JoystickSpeedPresets.minDisplaySpeed(units))
    val maxLabel = formatPlainNumber(JoystickSpeedPresets.maxDisplaySpeed(units))

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(
                if (editing == null) "New speed preset" else "Edit preset",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (suggestions.isNotEmpty()) {
                    Text(
                        "Quick picks",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (s in suggestions) {
                            val selected = label.equals(s.label, ignoreCase = true) &&
                                parsedKmh != null &&
                                kotlin.math.abs(parsedKmh - s.kmh) <= 0.15
                            PinpointChip(
                                label = "${s.label} · ${Format.speedFine(s.kmh, units)}",
                                selected = selected,
                                onClick = {
                                    label = s.label
                                    speedText = formatInputSpeed(s.kmh, units)
                                },
                            )
                        }
                    }
                }
                PinpointTextField(
                    value = label,
                    onValueChange = { if (it.length <= JoystickSpeedPresets.MAX_LABEL_LENGTH) label = it },
                    label = "Name",
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                )
                PinpointTextField(
                    value = speedText,
                    onValueChange = { speedText = it },
                    label = "Speed ($unitSuffix)",
                    modifier = Modifier.fillMaxWidth(),
                    isError = parsedKmh == null,
                    supportingText = if (parsedKmh == null) "From $minLabel to $maxLabel $unitSuffix" else null,
                    textStyle = MaterialTheme.typography.bodyLarge.tabular,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions {
                        focus.clearFocus()
                        commitSave()
                    },
                )
                ThinSlider(
                    value = JoystickSpeedPresets.toSlider(sliderKmh),
                    onChange = { t ->
                        val nextKmh = JoystickSpeedPresets.fromSlider(t, units)
                        speedText = formatInputSpeed(nextKmh, units)
                    },
                    label = "Preset speed",
                    valueText = Format.speedFine(sliderKmh, units),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (canDelete) {
                    TextButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.padding(end = 6.dp).size(18.dp))
                        Text("Remove preset", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
        confirmButton = {
            AccentTextButton(
                "Save",
                onClick = commitSave,
                enabled = canSave,
            )
        },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}

private fun formatInputSpeed(kmh: Double, units: Units): String =
    formatPlainNumber(JoystickSpeedPresets.toDisplaySpeed(kmh, units))

private fun formatPlainNumber(value: Double): String {
    val tenths = kotlin.math.round(value * 10.0).toInt()
    return if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}
