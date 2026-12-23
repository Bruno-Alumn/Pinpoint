package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A raised surface with the hairline border every floating element shares. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    content: @Composable () -> Unit,
) = Surface(
    modifier = modifier,
    shape = shape,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    shadowElevation = 6.dp,
    content = content,
)

@Composable
fun MapButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(48.dp).semantics { if (on) stateDescription = "On" },
        shape = MaterialTheme.shapes.medium,
        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        border = if (on) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(22.dp)) }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = 50.dp),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    colors = ButtonDefaults.buttonColors(
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ),
) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
    Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = 44.dp),
    shape = MaterialTheme.shapes.medium,
    colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ),
) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp))
    Text(text, maxLines = 1)
}

/** A text button in the accent shade that stays readable on dark surfaces. */
@Composable
fun AccentTextButton(text: String, onClick: () -> Unit, enabled: Boolean = true) = TextButton(
    onClick, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
) { Text(text) }

@Composable
fun PlainIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) = IconButton(
    onClick, modifier.size(44.dp), enabled,
    colors = IconButtonDefaults.iconButtonColors(contentColor = tint, disabledContentColor = tint.copy(alpha = 0.35f)),
) { Icon(icon, label, Modifier.size(22.dp)) }

/** A compact single-choice row. */
@Composable
fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    icons: Map<T, ImageVector> = emptyMap(),
) {
    Row(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            val fill by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else Color.Transparent, label = "segment")
            val ink by animateColorAsState(
                if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, label = "ink",
            )
            Row(
                Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(fill)
                    .selectable(on, role = Role.RadioButton) { onSelect(value) }
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icons[value]?.let { Icon(it, null, Modifier.padding(end = 6.dp).size(17.dp), tint = ink) }
                Text(label, color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1)
            }
        }
    }
}

/** Slider position to speed. Squared, so walking paces get as much travel as motorway ones. */
object SpeedScale {
    const val MIN = 1.0
    const val MAX = 200.0
    fun toKmh(t: Float): Double = (MIN + (MAX - MIN) * t * t).let { if (it < 20) (it * 2).roundToInt() / 2.0 else it.roundToInt().toDouble() }
    fun toSlider(kmh: Double): Float = sqrt((kmh.coerceIn(MIN, MAX) - MIN) / (MAX - MIN)).toFloat()
}

@Composable
fun PaceControl(kmh: Double, onChange: (Double) -> Unit, units: Units, modifier: Modifier = Modifier) {
    Column(modifier) {
        Segmented(
            Pace.entries.map { it to it.label },
            Pace.nearest(kmh),
            { onChange(it.kmh) },
            Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            ThinSlider(SpeedScale.toSlider(kmh), { onChange(SpeedScale.toKmh(it)) }, "Speed", Modifier.weight(1f))
            Text(
                Format.speed(kmh, units),
                Modifier.padding(start = 12.dp).widthIn(min = 72.dp),
                style = MaterialTheme.typography.titleSmall.tabular,
                textAlign = TextAlign.End,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(
    value: Float,
    onChange: (Float) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onDone: (() -> Unit)? = null,
) = Slider(
    value = value,
    onValueChange = onChange,
    modifier = modifier.height(40.dp).semantics { contentDescription = label },
    valueRange = range,
    onValueChangeFinished = onDone,
    colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
    thumb = {
        Box(
            Modifier.size(20.dp).background(Color.White, CircleShape).padding(3.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
    },
    track = {
        SliderDefaults.Track(
            it,
            Modifier.height(5.dp),
            colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            thumbTrackGapSize = 0.dp,
            drawStopIndicator = null,
        )
    },
)

/** A list row with a leading icon, two lines of text and optional trailing actions. */
@Composable
fun ListRow(
    icon: ImageVector,
    title: String,
    detail: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    clickLabel: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(start = 16.dp, end = 8.dp)
            .heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(20.dp), tint = tint) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun EmptyState(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 56.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(title, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
    Text(
        detail,
        Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}
