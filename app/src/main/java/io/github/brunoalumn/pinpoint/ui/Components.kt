package io.github.brunoalumn.pinpoint.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The map behind the floating controls, for them to refract. Null where a panel should be solid. */
val LocalGlass = compositionLocalOf<Glass?> { null }

/** The map as seen through glass. A [busy] one, such as imagery or a dark map in the light theme, needs denser glass to read on. */
data class Glass(val map: LayerBackdrop, val busy: Boolean)

/** Liquid glass over the map: blurred enough to read on, bent at the rim so it feels like a thing. */
@Composable
private fun GlassPanel(glass: Glass, modifier: Modifier, shape: Shape, content: @Composable () -> Unit) {
    val dark = MaterialTheme.extra.dark
    val colors = MaterialTheme.colorScheme
    val tint = colors.surfaceContainer.copy(alpha = if (glass.busy) 0.8f else if (dark) 0.46f else 0.52f)
    Box(
        modifier
            .drawBackdrop(
                backdrop = glass.map,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(6.dp.toPx())
                    lens(20.dp.toPx(), 44.dp.toPx())
                },
                highlight = { if (dark) Highlight.Default.copy(alpha = 0.8f) else Highlight.Default },
                shadow = { Shadow(radius = 20.dp, color = Color.Black.copy(alpha = if (dark) 0.35f else 0.16f)) },
                onDrawSurface = { drawRect(tint) },
            )
            // The map underneath must not feel touches that land on the glass.
            .pointerInput(Unit) {},
        propagateMinConstraints = true,
    ) {
        // Fills inside the glass let it through instead of sitting on it as grey boxes.
        MaterialTheme(colors.copy(surfaceContainerHigh = colors.onSurface.copy(alpha = if (dark) 0.1f else 0.07f))) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
    }
}

/** The surface every floating element shares: liquid glass over the map, and otherwise a soft shadow by day, a hairline edge at night. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    content: @Composable () -> Unit,
) {
    // Blurring needs Android 12. Before that, panels stay solid.
    val glass = LocalGlass.current
    if (glass != null && Build.VERSION.SDK_INT >= 31) return GlassPanel(glass, modifier, shape, content)
    val dark = MaterialTheme.extra.dark
    val shade = Color.Black.copy(alpha = if (dark) 0.6f else 0.28f)
    Surface(
        modifier = modifier.shadow(if (dark) 8.dp else 14.dp, shape, clip = false, ambientColor = shade, spotColor = shade),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (dark) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        content = content,
    )
}

/** One of the buttons in the capsule at the edge of the map. */
@Composable
fun MapButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false) {
    val ink by animateColorAsState(if (on) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface, label = "map button")
    Box(
        modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { if (on) stateDescription = "On" },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = ink) }
}

/** A square button for a second choice next to a [PrimaryButton]. */
@Composable
fun TonalIconButton(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) = Surface(
    onClick = onClick,
    modifier = Modifier.size(50.dp),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = MaterialTheme.colorScheme.onSurface,
) { Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(22.dp)) } }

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

/** A compact single-choice row. A raised thumb slides to the choice, which leaves the accent to the main action. */
@Composable
fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    icons: Map<T, ImageVector> = emptyMap(),
) {
    BoxWithConstraints(
        modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp),
    ) {
        val perItem = if (options.isNotEmpty()) maxWidth / options.size else maxWidth
        val compact = (icons.isNotEmpty() && perItem < 88.dp) || perItem < 78.dp
        val index = options.indexOfFirst { it.first == selected }
        if (index >= 0) {
            val x by animateDpAsState(perItem * index, spring(dampingRatio = 0.85f, stiffness = 500f), label = "thumb")
            val dark = MaterialTheme.extra.dark
            Box(
                Modifier.offset { IntOffset(x.roundToPx(), 0) }.width(perItem).height(36.dp)
                    .shadow(if (dark) 0.dp else 2.dp, RoundedCornerShape(13.dp))
                    .background(if (dark) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(13.dp)),
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEach { (value, label) ->
                val on = value == selected
                val ink by animateColorAsState(
                    if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, label = "ink",
                )
                Row(
                    Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .selectable(on, role = Role.RadioButton) { onSelect(value) }
                        .padding(horizontal = if (compact) 3.dp else 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    icons[value]?.let { Icon(it, null, Modifier.padding(end = if (compact) 3.dp else 6.dp).size(if (compact) 15.dp else 17.dp), tint = ink) }
                    Text(
                        label,
                        color = ink,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = if (compact) 12.sp else 13.sp),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
            Modifier.size(38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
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
