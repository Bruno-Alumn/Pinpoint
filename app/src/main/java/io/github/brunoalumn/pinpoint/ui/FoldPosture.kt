package io.github.brunoalumn.pinpoint.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Physical hinge bounds when a foldable is half-open in book mode (vertical separating hinge)
 * or tabletop/flex mode (horizontal separating hinge). Null fields mean the screen is flat along that axis.
 */
@Immutable
data class FoldPosture(
    val verticalLeft: Dp? = null,
    val verticalRight: Dp? = null,
    val horizontalTop: Dp? = null,
    val horizontalBottom: Dp? = null,
) {
    /** True when a vertical separating hinge splits the window left/right with enough space on both pages. */
    fun hasBookSplit(maxWidth: Dp): Boolean {
        val left = verticalLeft ?: return false
        val right = verticalRight ?: left
        return left - 24.dp >= 280.dp && maxWidth - right >= 280.dp
    }

    /** True when a horizontal separating hinge splits the window top/bottom with enough room for map + dock. */
    fun hasTabletopSplit(maxWidth: Dp, maxHeight: Dp): Boolean {
        if (isWideLayout(maxWidth)) return false
        val top = horizontalTop ?: return false
        val bottom = horizontalBottom ?: top
        return top >= 220.dp && maxHeight - bottom >= 200.dp
    }

    companion object {
        val Flat = FoldPosture()
    }
}

/**
 * Start X coordinate of the unobstructed right-hand map viewport on wide layouts.
 * In book mode, clears the entire hinge crease (using [FoldPosture.verticalRight]); on flat
 * unfolded foldables and tablets, clears the docked left rail and its outer margins.
 */
internal fun rightPaneStart(maxWidth: Dp, startInset: Dp, fold: FoldPosture = FoldPosture.Flat): Dp {
    if (fold.hasBookSplit(maxWidth)) {
        return fold.verticalRight ?: fold.verticalLeft ?: (sidePaneWidth(maxWidth) + startInset + 24.dp)
    }
    return sidePaneWidth(maxWidth, fold.verticalLeft) + startInset + 24.dp
}

/**
 * Maximum height for the bottom dock panel so it stays clear of top bars on phones,
 * fits cleanly in the left rail on wide displays, and stays below the crease in tabletop posture.
 */
internal fun dockMaxHeight(
    maxWidth: Dp,
    maxHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    headerHeight: Dp,
    fold: FoldPosture = FoldPosture.Flat,
): Dp {
    if (fold.hasTabletopSplit(maxWidth, maxHeight)) {
        val lowerStart = fold.horizontalBottom ?: fold.horizontalTop ?: 0.dp
        return (maxHeight - lowerStart - bottomInset - 20.dp).coerceAtLeast(140.dp)
    }
    val wide = isWideLayout(maxWidth)
    return (maxHeight - topInset - bottomInset - if (wide) headerHeight + 24.dp else headerHeight + 116.dp)
        .coerceAtLeast(140.dp)
}

/**
 * Bottom inset applied to the map camera so the crosshair and fitted routes center inside the
 * visible portion of the map—either above the bottom dock on flat phones, or inside the upper
 * angled screen above the hinge in tabletop posture.
 */
internal fun mapBottomInset(
    maxWidth: Dp,
    maxHeight: Dp,
    bottomInset: Dp,
    panelHeight: Dp,
    fold: FoldPosture = FoldPosture.Flat,
): Dp {
    if (isWideLayout(maxWidth)) return bottomInset
    if (fold.hasTabletopSplit(maxWidth, maxHeight)) {
        val upperBottom = fold.horizontalTop ?: return panelHeight + bottomInset + 12.dp
        return maxOf(maxHeight - upperBottom, panelHeight + bottomInset + 12.dp)
    }
    return panelHeight + bottomInset + 12.dp
}
