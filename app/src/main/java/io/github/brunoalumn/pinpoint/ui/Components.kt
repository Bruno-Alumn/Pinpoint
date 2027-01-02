package io.github.brunoalumn.pinpoint.ui

import android.os.Build
import android.text.format.DateFormat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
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
import io.github.brunoalumn.pinpoint.ui.theme.tabularLtr
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Hides an occluded subtree (e.g. map behind an overlay screen) from TalkBack and keyboard focus traversal. */
internal fun Modifier.occludedFromAccessibilityAndFocus(occluded: Boolean): Modifier =
    if (!occluded) this
    else this
        .clearAndSetSemantics { hideFromAccessibility() }
        .focusProperties {
            canFocus = false
            onEnter = { cancelFocusChange() }
        }

/** The map behind the floating controls, for them to refract. Null where a panel should stay matte-ceramic. */
val LocalGlass = compositionLocalOf<Glass?> { null }

/** The map as seen through glass. A [busy] one, such as imagery or a dark map in the light theme, needs denser glass to read on. */
@Immutable
data class Glass(val map: LayerBackdrop, val busy: Boolean)

/** Refined liquid glass over the map: deeper blur and calmer rim refraction so labels and controls stay crisp. */
@Composable
private fun GlassPanel(glass: Glass, modifier: Modifier, shape: Shape, content: @Composable () -> Unit) {
    val dark = MaterialTheme.extra.dark
    val colors = MaterialTheme.colorScheme
    val tint = colors.surfaceContainer.copy(
        alpha = if (glass.busy) {
            if (dark) 0.88f else 0.91f
        } else {
            if (dark) 0.72f else 0.78f
        },
    )
    val rim = colors.outlineVariant.copy(alpha = if (glass.busy) 0.92f else if (dark) 0.85f else 0.72f)
    Box(
        modifier
            .drawBackdrop(
                backdrop = glass.map,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur((if (glass.busy) 16.dp else 14.dp).toPx())
                    if (glass.busy) lens(8.dp.toPx(), 14.dp.toPx()) else lens(10.dp.toPx(), 18.dp.toPx())
                },
                highlight = { Highlight.Default.copy(alpha = if (dark) 0.32f else 0.52f) },
                shadow = { Shadow(radius = 14.dp, color = Color.Black.copy(alpha = if (dark) 0.38f else 0.14f)) },
                onDrawSurface = { drawRect(tint) },
            )
            .border(1.dp, rim, shape)
            // The map underneath must not feel touches that land on the glass.
            .pointerInput(Unit) {},
        propagateMinConstraints = true,
    ) {
        // Soften nested track fills so they breathe with the glass while keeping thumbs/labels high-contrast.
        MaterialTheme(
            colors.copy(
                surfaceContainer = colors.surfaceContainer.copy(alpha = if (dark) 0.92f else 0.95f),
                surfaceContainerHigh = colors.onSurface.copy(
                    alpha = if (glass.busy) {
                        if (dark) 0.13f else 0.09f
                    } else {
                        if (dark) 0.11f else 0.07f
                    },
                ),
                surfaceContainerHighest = colors.onSurface.copy(alpha = if (dark) 0.18f else 0.12f),
            ),
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
    }
}

/**
 * Floating chrome surface: refined liquid glass over the map on Android 12+ when [useGlass] is true,
 * and unified matte-ceramic elevated surface everywhere else (wide-screen left rail, sheets, API < 31).
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    useGlass: Boolean = true,
    /** Otherwise it lies flat and is part of the background. */
    floating: Boolean = true,
    content: @Composable () -> Unit,
) {
    val glass = LocalGlass.current
    if (floating && useGlass && glass != null && Build.VERSION.SDK_INT >= 31) return GlassPanel(glass, modifier, shape, content)
    val dark = MaterialTheme.extra.dark
    val shade = Color.Black.copy(alpha = if (dark) 0.45f else 0.14f)
    Surface(
        modifier = if (floating) modifier.shadow(if (dark) 8.dp else 10.dp, shape, clip = false, ambientColor = shade, spotColor = shade) else modifier,
        shape = shape,
        color = if (floating) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background,
        contentColor = if (floating) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onBackground,
        border = if (floating) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        content = content,
    )
}

/** Unified matte-ceramic card for grouped content in Settings, Routine timeline steps, and setup callouts. */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = MaterialTheme.extra.dark
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = if (dark) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(contentPadding), content = content)
    }
}

/**
 * Semantic status beacon used in LiveSessionBar, Route Player, and Library rows.
 * Its halo pulses a few times when broadcasting begins, and is gone while paused.
 */
@Composable
fun LiveBeaconDot(
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
    outerSize: Dp = 16.dp,
    innerSize: Dp = 8.dp,
    label: String? = null,
) {
    val boxMod = if (label != null) {
        modifier.size(outerSize).semantics { contentDescription = label }
    } else {
        modifier.size(outerSize)
    }
    Box(boxMod, contentAlignment = Alignment.Center) {
        if (active) {
            // A few beats to say it has begun. Going on for hours would keep the screen redrawing.
            val beat = remember { Animatable(0f) }
            LaunchedEffect(Unit) {
                repeat(BEACON_BEATS) {
                    beat.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing))
                    beat.animateTo(0f, tween(durationMillis = 900, easing = FastOutSlowInEasing))
                }
            }
            Box(
                Modifier
                    .size(outerSize)
                    .graphicsLayer {
                        val s = 1f + 0.18f * beat.value
                        scaleX = s
                        scaleY = s
                        alpha = 0.26f - 0.12f * beat.value
                    }
                    .clip(CircleShape)
                    .background(color),
            )
        }
        Box(Modifier.size(innerSize).clip(CircleShape).background(color))
    }
}

/** Whether the buttons of [LiveSessionBar] go below its text. The dock beside the map on a foldable still has room for one row. */
internal fun shouldStackSessionBar(availableWidthDp: Float, fontScale: Float): Boolean =
    fontScale >= 1.45f || availableWidthDp < 240f * fontScale.coerceAtLeast(1f)

/**
 * First-class active mock session bar: Signal Orange while broadcasting, Amber while paused.
 * Tap the status area to recenter on the mock position.
 */
@Composable
fun LiveSessionBar(
    title: String,
    detail: String,
    paused: Boolean,
    onRecenter: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    onSkip: (() -> Unit)? = null,
) {
    val extra = MaterialTheme.extra
    val accent by animateColorAsState(if (paused) extra.paused else extra.simulated, label = "liveAccent")
    val container by animateColorAsState(if (paused) extra.pausedContainer else extra.simulatedContainer, label = "liveContainer")
    val ink by animateColorAsState(if (paused) extra.onPausedContainer else extra.onSimulatedContainer, label = "liveInk")
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = ink,
    ) {
        val fontScale = LocalDensity.current.fontScale
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (shouldStackSessionBar(maxWidth.value, fontScale)) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .clickable(onClickLabel = "Show mock position on map", onClick = onRecenter)
                            .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveBeaconDot(color = accent, active = !paused)
                        Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.Center) {
                            Text(title, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = ink.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onSkip != null) {
                            PlainIconButton(Icons.Rounded.SkipNext, "Go to next step", onSkip, tint = ink)
                        }
                        PlainIconButton(
                            if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            if (paused) "Resume" else "Pause",
                            onTogglePause,
                            tint = ink,
                        )
                        PlainIconButton(Icons.Rounded.Stop, "Stop", onStop, tint = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveBeaconDot(color = accent, active = !paused)
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .padding(start = 10.dp, end = 4.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .clickable(onClickLabel = "Show mock position on map", onClick = onRecenter)
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(title, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = ink.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (onSkip != null) {
                        PlainIconButton(Icons.Rounded.SkipNext, "Go to next step", onSkip, tint = ink)
                    }
                    PlainIconButton(
                        if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        if (paused) "Resume" else "Pause",
                        onTogglePause,
                        tint = ink,
                    )
                    PlainIconButton(Icons.Rounded.Stop, "Stop", onStop, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Compact active-mock pill for browsing or Directions while a session is running. */
@Composable
fun LiveSessionPill(
    label: String,
    paused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onStop: (() -> Unit)? = null,
) {
    val extra = MaterialTheme.extra
    val accent by animateColorAsState(if (paused) extra.paused else extra.simulated, label = "pillAccent")
    val container by animateColorAsState(if (paused) extra.pausedContainer else extra.simulatedContainer, label = "pillContainer")
    val ink by animateColorAsState(if (paused) extra.onPausedContainer else extra.onSimulatedContainer, label = "pillInk")
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = ink,
        border = BorderStroke(1.dp, accent.copy(alpha = if (extra.dark) 0.4f else 0.28f)),
    ) {
        Row(
            Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick)
                .padding(start = 12.dp, end = if (onStop != null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveBeaconDot(color = accent, active = !paused, outerSize = 14.dp, innerSize = 7.dp)
            Text(
                label,
                Modifier.weight(1f, fill = false).padding(start = 6.dp, end = if (onStop != null) 2.dp else 0.dp),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onStop != null) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = "Stop mocking" }
                        .clickable(role = Role.Button, onClick = onStop),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Stop, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Scrolls the row around a chip along to it once it is [selected], as with large text not all of them fit. */
@Composable
fun Modifier.revealed(selected: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val margin = with(LocalDensity.current) { 16.dp.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(selected) {
        if (selected) {
            withFrameNanos { }
            requester.bringIntoView(Rect(-margin, 0f, size.width + margin, size.height.toFloat()))
        }
    }
    return bringIntoViewRequester(requester).onSizeChanged { size = it }
}

/** Equally wide children side by side, or below each other when one would be cut off, as with large text in a narrow pane. */
@Composable
fun EvenRow(modifier: Modifier = Modifier, spacing: Dp = 8.dp, content: @Composable () -> Unit) = Layout(content, modifier) { items, constraints ->
    val gap = spacing.roundToPx()
    val count = items.size.coerceAtLeast(1)
    val needs = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    // Without a limit, as in a row that scrolls, it is as wide as it needs to be.
    val total = if (constraints.hasBoundedWidth) constraints.maxWidth else (needs.maxOrNull() ?: 0) * count + gap * (count - 1)
    val each = evenWidth(total, gap, needs)
    val stacked = each == null
    val width = each ?: total
    val placed = items.map { it.measure(Constraints.fixedWidth(width)) }
    val height = if (stacked) placed.sumOf { it.height } + gap * (count - 1) else placed.maxOfOrNull { it.height } ?: 0
    layout(total, constraints.constrainHeight(height)) {
        var at = 0
        for (item in placed) {
            if (stacked) item.placeRelative(0, at) else item.placeRelative(at, 0)
            at += gap + if (stacked) item.height else width
        }
    }
}

/** How wide each of the children gets next to each other, or null if one of them [needs] more. */
internal fun evenWidth(available: Int, gap: Int, needs: List<Int>): Int? {
    val count = needs.size.coerceAtLeast(1)
    val each = (available - gap * (count - 1)) / count
    return each.takeIf { needs.all { it <= each } }
}

/** The first child takes the room the others leave it, or they all go below each other when it would be cut off. */
@Composable
fun LeadRow(modifier: Modifier = Modifier, spacing: Dp = 8.dp, content: @Composable () -> Unit) = Layout(content, modifier) { items, constraints ->
    val gap = spacing.roundToPx()
    val needs = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    val total = if (constraints.hasBoundedWidth) constraints.maxWidth else needs.sum() + gap * (needs.size - 1).coerceAtLeast(0)
    val lead = leadWidth(total, gap, needs)
    val placed = items.mapIndexed { i, item ->
        item.measure(Constraints.fixedWidth(if (lead == null) total else if (i == 0) lead else needs[i]))
    }
    val height = if (lead == null) placed.sumOf { it.height } + gap * (placed.size - 1) else placed.maxOfOrNull { it.height } ?: 0
    layout(total, constraints.constrainHeight(height)) {
        var at = 0
        for (item in placed) {
            if (lead == null) item.placeRelative(0, at) else item.placeRelative(at, 0)
            at += gap + if (lead == null) item.height else item.width
        }
    }
}

/** How wide the first child gets next to the others, or null if it [needs] more. On its own it takes everything. */
internal fun leadWidth(available: Int, gap: Int, needs: List<Int>): Int? {
    if (needs.size < 2) return available
    val left = available - needs.drop(1).sumOf { it + gap }
    return left.takeIf { it >= needs[0] }
}

/** The first of [texts], from long to short, that fits on one line. */
@Composable
fun FittingText(texts: List<String>, modifier: Modifier = Modifier, color: Color, style: TextStyle) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val fitting = texts.firstOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= constraints.maxWidth }
    Text(fitting ?: texts.last(), color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Pill toggle, filter, quick-pick, or tab chip shared across Library, Routine, Directions and Search. */
@Composable
fun PinpointChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accent: Color? = null,
    role: Role = Role.Button,
    horizontalPadding: Dp? = null,
) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        when {
            selected && accent != null -> accent.copy(alpha = if (MaterialTheme.extra.dark) 0.24f else 0.14f)
            selected -> colors.primaryContainer
            else -> colors.surfaceContainerHigh
        },
        label = "chipFill",
    )
    val ink by animateColorAsState(
        when {
            selected && accent != null -> MaterialTheme.extra.inkFor(accent, colors)
            selected -> colors.onPrimaryContainer
            else -> colors.onSurfaceVariant
        },
        label = "chipInk",
    )
    val stroke by animateColorAsState(
        when {
            selected && accent != null -> accent.copy(alpha = 0.45f)
            selected -> colors.primary.copy(alpha = 0.35f)
            else -> colors.outlineVariant
        },
        label = "chipBorder",
    )
    val interaction = when (role) {
        Role.Switch, Role.Checkbox -> Modifier.toggleable(value = selected, role = role, onValueChange = { onClick() })
        Role.Tab, Role.RadioButton -> Modifier.selectable(selected = selected, role = role, onClick = onClick)
        else -> Modifier
            .clickable(role = role, onClick = onClick)
            .semantics { if (selected) stateDescription = "Selected" }
    }
    Row(
        modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, stroke, CircleShape)
            .then(interaction)
            .padding(horizontal = horizontalPadding ?: if (icon != null) 12.dp else 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.padding(end = 6.dp).size(17.dp), tint = ink)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            color = ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Unified switch row replacing per-screen switch duplicates across Panels, Routine and Settings. */
@Composable
fun PinpointSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    horizontalPadding: Dp = 16.dp,
) = Row(
    modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.small)
        .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
        .heightIn(min = 56.dp)
        .padding(horizontal = horizontalPadding, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (!detail.isNullOrEmpty()) {
            Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Switch(checked, null)
}

/** Consistent surfaceContainer dropdown menu across map panels, Library and Routine screens. */
@Composable
fun PinpointMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismissRequest,
    modifier = modifier,
    shape = MaterialTheme.shapes.large,
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    content = content,
)

/** Unified rounded text field (14dp corners) for dialogs, Routine and Settings. */
@Composable
fun PinpointTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) = OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier,
    label = { Text(label) },
    singleLine = singleLine,
    isError = isError,
    supportingText = supportingText?.let { msg -> { Text(msg) } },
    textStyle = textStyle,
    shape = MaterialTheme.shapes.medium,
    colors = OutlinedTextFieldDefaults.colors(
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
    ),
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
)

/** TextFieldValue overload for selection-aware dialogs such as [NameDialog]. */
@Composable
fun PinpointTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) = OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier,
    label = { Text(label) },
    singleLine = singleLine,
    isError = isError,
    supportingText = supportingText?.let { msg -> { Text(msg) } },
    textStyle = textStyle,
    shape = MaterialTheme.shapes.medium,
    colors = OutlinedTextFieldDefaults.colors(
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
    ),
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
)

/** One of the buttons in the capsule at the edge of the map. */
@Composable
fun MapButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    on: Boolean = false,
    activeTint: Color = MaterialTheme.colorScheme.secondary,
) {
    val ink by animateColorAsState(if (on) activeTint else MaterialTheme.colorScheme.onSurface, label = "map button")
    Box(
        modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { if (on) stateDescription = "On" },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = ink) }
}

/** A square tonal button sized to sit seamlessly beside [PrimaryButton] and [SecondaryButton]. */
@Composable
fun TonalIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) = Surface(
    onClick = onClick,
    modifier = modifier.size(48.dp),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
) { Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(21.dp)) } }

@Composable
fun PrimaryButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    maxLines: Int = 1,
) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = 48.dp),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    colors = ButtonDefaults.buttonColors(
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ),
) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(19.dp))
    ButtonLabel(text, maxLines)
}

/** Standardized 48dp tonal secondary button. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    maxLines: Int = 1,
) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = 48.dp),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f),
        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ),
) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 7.dp).size(18.dp))
    ButtonLabel(text, maxLines)
}

/**
 * What a button does. Wrapped text takes all the width it is offered. Here it ends with its longest line, so that
 * the icon stays next to the words.
 */
@Composable
private fun ButtonLabel(text: String, maxLines: Int) {
    val style = MaterialTheme.typography.labelLarge
    if (maxLines <= 1) {
        Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    val measurer = rememberTextMeasurer()
    val mergedStyle = LocalTextStyle.current.merge(style).copy(textAlign = TextAlign.Center)
    Text(
        text,
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val shaped = if (constraints.hasBoundedWidth) {
                measurer.measure(
                    text = text,
                    style = mergedStyle,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = maxLines,
                    constraints = constraints,
                )
            } else {
                null
            }
            val placement = if (shaped != null && shaped.lineCount > 1 && shaped.size.width == placeable.width) {
                val minLeft = (0 until shaped.lineCount).minOf { shaped.getLineLeft(it) }
                val maxRight = (0 until shaped.lineCount).maxOf { shaped.getLineRight(it) }
                wrappedLabelPlacement(placeable.width, constraints.minWidth, minLeft, maxRight)
            } else {
                WrappedLabelPlacement(placeable.width, 0)
            }
            layout(placement.width, placeable.height) { placeable.place(placement.offsetX, 0) }
        },
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        style = style,
    )
}

internal data class WrappedLabelPlacement(val width: Int, val offsetX: Int)

internal fun wrappedLabelPlacement(
    measuredWidth: Int,
    minWidth: Int,
    minLeft: Float,
    maxRight: Float,
): WrappedLabelPlacement {
    if (!minLeft.isFinite() || !maxRight.isFinite() || maxRight <= minLeft) {
        return WrappedLabelPlacement(measuredWidth, 0)
    }
    val width = ceil(maxRight - minLeft).toInt().coerceIn(minWidth, measuredWidth)
    val offsetX = ((width - (minLeft + maxRight)) / 2f).roundToInt()
    return WrappedLabelPlacement(width, offsetX)
}

/** A text button in the accent shade that stays readable on both light and dark surfaces. */
@Composable
fun AccentTextButton(text: String, onClick: () -> Unit, enabled: Boolean = true) = TextButton(
    onClick, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
) { Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge) }

/** An [AccentTextButton] ending a row. Its text, not its invisible padding, lines up with the row's edge. */
@Composable
fun RowAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    description: String? = null,
) = TextButton(
    onClick,
    Modifier.offset(x = 12.dp).let { m -> if (description != null) m.semantics { contentDescription = description } else m },
    enabled,
    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
) {
    // As wide as the narrowest button, so that short words end at the edge too.
    Text(
        text,
        Modifier.widthIn(min = ButtonDefaults.MinWidth - 24.dp)
            .then(if (description != null) Modifier.clearAndSetSemantics {} else Modifier),
        textAlign = TextAlign.End,
        style = MaterialTheme.typography.labelLarge,
    )
}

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

/**
 * Whether a [Segmented] control should wrap from a single horizontal row into a multi-row grid
 * so labels never clip or ellipsize at large font scales or compact widths.
 */
internal fun shouldWrapSegmented(
    optionCount: Int,
    maxLabelChars: Int,
    hasIcons: Boolean,
    availableWidthDp: Float,
    fontScale: Float,
): Boolean {
    if (optionCount <= 1) return false
    if (!availableWidthDp.isFinite() || availableWidthDp <= 0f) return false
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val perItemDp = availableWidthDp / optionCount
    val chars = maxLabelChars.coerceAtLeast(1)
    // Match Segmented's compact (12 sp, tighter padding) vs standard (13 sp) slot metrics.
    val compact = (hasIcons && perItemDp < 88f) || perItemDp < 78f
    val charDp = if (compact) 7.0f else 8.0f
    val iconDp = if (!hasIcons) 0f else if (compact) 18f else 20f
    val padDp = if (compact) 6f else 12f
    val neededDp = chars * charDp * safeScale + iconDp + padDp
    return neededDp > perItemDp
}

/** Whether measured single-line [Segmented] items exceed a single row's per-item slot width. */
internal fun shouldWrapSegmentedMeasured(
    optionCount: Int,
    maxItemNeedPx: Int,
    availableWidthPx: Int,
): Boolean {
    if (optionCount <= 1 || availableWidthPx <= 0) return false
    return maxItemNeedPx > availableWidthPx / optionCount
}

/** Whether a slider value readout should stack above the slider so the track keeps comfortable travel. */
internal fun shouldStackSliderValue(availableWidthDp: Float, fontScale: Float): Boolean {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val safeWidth = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else 320f
    return safeScale >= 1.35f || safeWidth < 280f
}

/** A compact single-choice row. A concentric sliding thumb highlights the active option without shouting. */
@Composable
fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    icons: Map<T, ImageVector> = emptyMap(),
) {
    val thumbShape = RoundedCornerShape(11.dp)
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val compactStyle = MaterialTheme.typography.labelMedium
    val standardStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp)
    BoxWithConstraints(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
    ) {
        val perItem = if (options.isNotEmpty()) maxWidth / options.size else maxWidth
        val compact = (icons.isNotEmpty() && perItem < 88.dp) || perItem < 78.dp
        val rowStyle = if (compact) compactStyle else standardStyle
        val iconAndPadPx = with(density) {
            val hPad = if (compact) 6.dp else 12.dp
            val iconExtra = if (icons.isEmpty()) 0.dp else if (compact) 18.dp else 23.dp
            (hPad + iconExtra).roundToPx()
        }
        val maxNeedPx = options.maxOfOrNull { (value, label) ->
            val hasIcon = value in icons
            val extra = if (hasIcon) iconAndPadPx else with(density) { (if (compact) 6.dp else 12.dp).roundToPx() }
            measurer.measure(label, style = rowStyle, softWrap = false, maxLines = 1).size.width + extra
        } ?: 0
        val wrap = shouldWrapSegmentedMeasured(options.size, maxNeedPx, constraints.maxWidth)
        val dark = MaterialTheme.extra.dark
        val thumbFill = if (dark) {
            // One step up from the track is hard to tell apart on a dark screen.
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f).compositeOver(MaterialTheme.colorScheme.surfaceContainerHighest)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
        val thumbBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.45f else 0.7f)

        if (wrap) {
            val cols = if (options.size == 2) 1 else 2
            Column(
                Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                options.chunked(cols).forEach { rowOptions ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        rowOptions.forEach { (value, label) ->
                            val on = value == selected
                            val ink by animateColorAsState(
                                if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                label = "ink",
                            )
                            val cellFill by animateColorAsState(
                                if (on) thumbFill else Color.Transparent,
                                label = "cellFill",
                            )
                            val cellBorder by animateColorAsState(
                                if (on) thumbBorder else Color.Transparent,
                                label = "cellBorder",
                            )
                            Row(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .shadow(if (on && !dark) 1.dp else 0.dp, thumbShape)
                                    .clip(thumbShape)
                                    .background(cellFill, thumbShape)
                                    .border(1.dp, cellBorder, thumbShape)
                                    .selectable(on, role = Role.RadioButton) {
                                        if (!on) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelect(value)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                icons[value]?.let {
                                    Icon(it, null, Modifier.padding(end = 5.dp).size(16.dp), tint = ink)
                                }
                                Text(
                                    label,
                                    color = ink,
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val index = options.indexOfFirst { it.first == selected }
            Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                if (index >= 0) {
                    val x by animateDpAsState(perItem * index, spring(dampingRatio = 0.85f, stiffness = 500f), label = "thumb")
                    Box(
                        Modifier
                            .offset { IntOffset(x.roundToPx(), 0) }
                            .width(perItem)
                            .fillMaxHeight()
                            .shadow(if (dark) 0.dp else 1.dp, thumbShape)
                            .background(thumbFill, thumbShape)
                            .border(1.dp, thumbBorder, thumbShape),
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
                                .heightIn(min = 44.dp)
                                .clip(thumbShape)
                                .selectable(on, role = Role.RadioButton) {
                                    if (!on) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(value)
                                }
                                .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            icons[value]?.let { Icon(it, null, Modifier.padding(end = if (compact) 3.dp else 6.dp).size(if (compact) 15.dp else 17.dp), tint = ink) }
                            Text(
                                label,
                                color = ink,
                                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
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
fun PaceControl(
    kmh: Double,
    onChange: (Double) -> Unit,
    units: Units,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val fontScale = LocalDensity.current.fontScale
    val speedText = Format.speed(kmh, units)
    Column(modifier) {
        Segmented(
            Pace.entries.map { it to it.label },
            Pace.nearest(kmh),
            { onChange(it.kmh) },
            Modifier.fillMaxWidth(),
        )
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            if (shouldStackSliderValue(maxWidth.value, fontScale)) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Speed",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            speedText,
                            style = MaterialTheme.typography.titleSmall.tabular,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    ThinSlider(SpeedScale.toSlider(kmh), { onChange(SpeedScale.toKmh(it)) }, "Speed", speedText, Modifier.fillMaxWidth(), accentColor = accentColor)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ThinSlider(SpeedScale.toSlider(kmh), { onChange(SpeedScale.toKmh(it)) }, "Speed", speedText, Modifier.weight(1f), accentColor = accentColor)
                    Text(
                        speedText,
                        Modifier.padding(start = 12.dp).widthIn(min = 72.dp),
                        style = MaterialTheme.typography.titleSmall.tabular,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(
    value: Float,
    onChange: (Float) -> Unit,
    label: String,
    /** The value in words. Without it, screen readers say how far along the slider is, in percent. */
    valueText: String,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onDone: (() -> Unit)? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
) = Slider(
    value = value,
    onValueChange = onChange,
    modifier = modifier.height(48.dp).semantics {
        contentDescription = label
        stateDescription = valueText
    },
    enabled = enabled,
    valueRange = range,
    onValueChangeFinished = onDone,
    colors = SliderDefaults.colors(
        activeTrackColor = accentColor,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    ),
    thumb = {
        val fill = if (enabled) accentColor else MaterialTheme.colorScheme.outline
        Box(
            Modifier
                .size(20.dp)
                .shadow(2.dp, CircleShape)
                .background(Color.White, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .padding(3.dp)
                .background(fill, CircleShape),
        )
    },
    track = {
        SliderDefaults.Track(
            it,
            Modifier.height(5.dp),
            enabled = enabled,
            colors = SliderDefaults.colors(
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            ),
            thumbTrackGapSize = 0.dp,
            drawStopIndicator = null,
        )
    },
)

/** A list row with a leading icon well, two lines of text, and optional trailing actions. */
@Composable
fun ListRow(
    icon: ImageVector,
    title: String,
    detail: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    clickLabel: String? = null,
    detailLines: Int = 1,
    titleLtr: Boolean = false,
    detailLtr: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(start = 16.dp, end = 8.dp)
            .heightIn(min = 62.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(20.dp), tint = tint) }
        val titleMaxLines = if (LocalDensity.current.fontScale >= 1.35f) 2 else 1
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                title,
                style = if (titleLtr) MaterialTheme.typography.bodyLarge.tabularLtr else MaterialTheme.typography.bodyLarge,
                maxLines = titleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (!detail.isNullOrEmpty()) {
                Text(
                    detail,
                    style = if (detailLtr) MaterialTheme.typography.bodySmall.tabularLtr else MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = detailLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/** The phone's own choice between 14:32 and 2:32 PM. */
@Composable
fun is24HourClock(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

/** Lets full-width rows reach through the [horizontal] padding of the column they are in. */
fun Modifier.bleed(horizontal: Dp) = layout { measurable, constraints ->
    val extra = horizontal.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = 2 * extra))
    layout(placeable.width - 2 * extra, placeable.height) { placeable.place(-extra, 0) }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) = Column(
    modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 44.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
        title,
        Modifier.padding(top = 12.dp),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
    )
    Text(
        detail,
        Modifier.padding(top = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    if (action != null) {
        Box(Modifier.padding(top = 18.dp)) { action() }
    }
}

/** Calm pulsing placeholder rows matching [ListRow] geometry while network results load. */
@Composable
fun LoadingRowsSkeleton(modifier: Modifier = Modifier, count: Int = 3) {
    val pulse = rememberInfiniteTransition(label = "skeleton")
    val alphaState = pulse.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.82f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val widths = listOf(0.56f to 0.72f, 0.44f to 0.62f, 0.64f to 0.50f)
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = alphaState.value }) {
        repeat(count) { i ->
            val (titleW, detailW) = widths[i % widths.size]
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 62.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(38.dp).clip(CircleShape).background(base))
                Column(
                    Modifier.weight(1f).padding(start = 14.dp, end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.fillMaxWidth(titleW).height(14.dp).clip(RoundedCornerShape(6.dp)).background(base))
                    Box(Modifier.fillMaxWidth(detailW).height(11.dp).clip(RoundedCornerShape(5.dp)).background(base))
                }
            }
        }
    }
}

private const val BEACON_BEATS = 3
