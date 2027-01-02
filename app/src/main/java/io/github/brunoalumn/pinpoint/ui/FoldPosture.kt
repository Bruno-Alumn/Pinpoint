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
    fun hasBookSplit(maxWidth: Dp, startInset: Dp = 0.dp, rtl: Boolean = false): Boolean {
        val startEdge = startHingeEdge(maxWidth, rtl) ?: return false
        val clearance = startPaneClearance(maxWidth, rtl) ?: return false
        return startEdge - startInset - 24.dp >= 280.dp && maxWidth - clearance >= 280.dp
    }

    /** True when a horizontal separating hinge splits the window top/bottom with enough room for map + dock. */
    fun hasTabletopSplit(maxWidth: Dp, maxHeight: Dp): Boolean {
        if (isWideLayout(maxWidth)) return false
        val top = horizontalTop ?: return false
        val bottom = horizontalBottom ?: top
        return top >= 220.dp && maxHeight - bottom >= 200.dp
    }

    /** Width of the start-side page up to the vertical hinge (respecting RTL layout direction), or null when flat. */
    fun startHingeEdge(maxWidth: Dp, rtl: Boolean = false): Dp? {
        if (!rtl) return verticalLeft
        val right = verticalRight ?: return null
        return (maxWidth - right).coerceAtLeast(0.dp)
    }

    /** Distance from the start edge of the window to the far side of the vertical hinge crease. */
    fun startPaneClearance(maxWidth: Dp, rtl: Boolean = false): Dp? {
        if (!rtl) return verticalRight ?: verticalLeft
        val left = verticalLeft ?: return null
        return (maxWidth - left).coerceAtLeast(0.dp)
    }

    companion object {
        val Flat = FoldPosture()
    }
}

/**
 * Start-side inset clearing the docked rail (and vertical hinge crease in book mode) so the
 * unobstructed map viewport and snackbars stay clear of panels in both LTR and RTL.
 */
internal fun rightPaneStart(
    maxWidth: Dp,
    startInset: Dp,
    fold: FoldPosture = FoldPosture.Flat,
    rtl: Boolean = false,
): Dp {
    if (fold.hasBookSplit(maxWidth, startInset, rtl)) {
        return fold.startPaneClearance(maxWidth, rtl)
            ?: (sidePaneWidth(maxWidth) + startInset + 24.dp)
    }
    return sidePaneWidth(maxWidth) + startInset + 24.dp
}

/** Width of the map search/dock card inside the start-side rail, respecting book-mode hinges and cutouts. */
internal fun sidePanelContentWidth(
    maxWidth: Dp,
    startInset: Dp,
    fold: FoldPosture = FoldPosture.Flat,
    rtl: Boolean = false,
): Dp = if (fold.hasBookSplit(maxWidth, startInset, rtl)) {
    ((fold.startHingeEdge(maxWidth, rtl) ?: sidePaneWidth(maxWidth)) - startInset - 24.dp).coerceAtLeast(280.dp)
} else {
    sidePaneWidth(maxWidth)
}

/** Outer width of a docked screen rail (`Search`/`Library`/`Routine`/`Settings`) matching the map's side rail. */
internal fun sideRailFrameWidth(
    maxWidth: Dp,
    startInset: Dp,
    fold: FoldPosture = FoldPosture.Flat,
    rtl: Boolean = false,
): Dp = sidePanelContentWidth(maxWidth, startInset, fold, rtl) + startInset + 24.dp

/** True when the vertical 3-button map capsule (`146 dp` + gap) would collide with the top bar on compact viewports. */
internal fun useHorizontalMapControls(
    maxWidth: Dp,
    maxHeight: Dp,
    topInset: Dp,
    headerHeight: Dp,
    controlsBottom: Dp,
): Boolean {
    val topClear = if (isWideLayout(maxWidth)) topInset else topInset + headerHeight
    return maxHeight - topClear - controlsBottom < 154.dp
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

/**
 * Bottom padding for the right-edge map controls capsule so it clears the bottom dock on flat
 * phones and stays inside the upper screen above the horizontal crease in tabletop posture.
 */
internal fun mapControlsBottomPadding(
    maxWidth: Dp,
    maxHeight: Dp,
    bottomInset: Dp,
    panelHeight: Dp,
    fold: FoldPosture = FoldPosture.Flat,
): Dp {
    if (isWideLayout(maxWidth)) return bottomInset + 16.dp
    return mapBottomInset(maxWidth, maxHeight, bottomInset, panelHeight, fold) + 8.dp
}

/**
 * Bottom padding for map attribution credits so they remain visible above the bottom dock on
 * flat phones and clear of the horizontal crease in tabletop posture.
 */
internal fun mapCreditsBottomPadding(
    maxWidth: Dp,
    maxHeight: Dp,
    bottomInset: Dp,
    panelHeight: Dp,
    fold: FoldPosture = FoldPosture.Flat,
): Dp {
    if (isWideLayout(maxWidth)) return bottomInset + 8.dp
    return mapBottomInset(maxWidth, maxHeight, bottomInset, panelHeight, fold) + 4.dp
}
