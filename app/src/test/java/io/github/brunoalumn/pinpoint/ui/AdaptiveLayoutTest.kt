package io.github.brunoalumn.pinpoint.ui

import org.junit.Assert.assertNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutTest {

    @Test
    fun wideBreakpointSeparatesPhonesFromFoldables() {
        // Cover screens (e.g. OPPO Find N5 cover ~351 dp) and slab phones stay single-pane.
        assertFalse(isWideLayout(351.dp))
        assertFalse(isWideLayout(412.dp))
        assertFalse(isWideLayout(599.dp))

        // Near-square unfolded foldables (e.g. OPPO Find N5 unfolded ~692-780 dp) and tablets use two panes.
        assertTrue(isWideLayout(600.dp))
        assertTrue(isWideLayout(692.dp))
        assertTrue(isWideLayout(780.dp))
        assertTrue(isWideLayout(1024.dp))
    }

    @Test
    fun sidePaneWidthScalesProportionalAndClamps() {
        // Minimum rail width keeps 4-segment rows comfortable without clipping.
        assertEquals(330.dp, sidePaneWidth(600.dp))
        assertEquals(330.dp, sidePaneWidth(692.dp))

        // Mid-sized unfolded foldable (~780 dp): 45% = 351 dp, leaving >50% for the live map.
        assertEquals(351f, sidePaneWidth(780.dp).value, 0.01f)

        // Large tablets cap at 400 dp so the map stays dominant.
        assertEquals(400.dp, sidePaneWidth(900.dp))
        assertEquals(400.dp, sidePaneWidth(1200.dp))
    }

    @Test
    fun sidePaneStopsAtAHalfOpenHinge() {
        assertEquals(312.dp, sidePaneWidth(673.dp, hinge = 336.dp))
        // A hinge that leaves too little on either side is ignored.
        assertEquals(sidePaneWidth(700.dp), sidePaneWidth(700.dp, hinge = 200.dp))
        assertEquals(sidePaneWidth(700.dp), sidePaneWidth(700.dp, hinge = 600.dp))
    }

    @Test
    fun bookModeClearsFullSeparatingHingeWidthForRightMapViewport() {
        val fold = FoldPosture(verticalLeft = 336.dp, verticalRight = 360.dp)
        assertTrue(fold.hasBookSplit(700.dp))
        assertEquals(360.dp, rightPaneStart(maxWidth = 700.dp, startInset = 12.dp, fold = fold))

        // Flat wide layout starts immediately after sidePaneWidth + startInset + 24.dp margins.
        assertEquals(330.dp + 12.dp + 24.dp, rightPaneStart(maxWidth = 692.dp, startInset = 12.dp, fold = FoldPosture.Flat))

        // Narrow right side ignores invalid book split.
        assertFalse(FoldPosture(verticalLeft = 450.dp, verticalRight = 480.dp).hasBookSplit(700.dp))
    }

    @Test
    fun tabletopPostureCentersMapInUpperHalfAndTucksDockBelowCrease() {
        val tabletop = FoldPosture(horizontalTop = 360.dp, horizontalBottom = 384.dp)
        assertTrue(tabletop.hasTabletopSplit(maxWidth = 412.dp, maxHeight = 760.dp))
        // Wide layouts stay two-pane rather than splitting vertically.
        assertFalse(tabletop.hasTabletopSplit(maxWidth = 700.dp, maxHeight = 760.dp))

        // Bottom dock caps to lower half below crease (760 - 384 - 24 - 20 = 332 dp).
        assertEquals(
            332.dp,
            dockMaxHeight(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                topInset = 32.dp,
                bottomInset = 24.dp,
                headerHeight = 64.dp,
                fold = tabletop,
            ),
        )

        // Map bottom inset rises to keep camera crosshair centered in the upper 360 dp screen.
        assertEquals(
            400.dp,
            mapBottomInset(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = tabletop,
            ),
        )

        // Flat phone uses panel + bottomInset + 12.dp; wide layout uses bottomInset only.
        assertEquals(
            256.dp,
            mapBottomInset(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )
        assertEquals(
            24.dp,
            mapBottomInset(
                maxWidth = 720.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )
    }

    @Test
    fun tabletopMapControlsAndCreditsClearHorizontalHinge() {
        val tabletop = FoldPosture(horizontalTop = 360.dp, horizontalBottom = 384.dp)

        // Tabletop posture raises both controls capsule and attribution credits above the horizontal crease
        // (maxHeight - horizontalTop = 400 dp) so neither straddles the hinge.
        assertEquals(
            408.dp,
            mapControlsBottomPadding(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = tabletop,
            ),
        )
        assertEquals(
            404.dp,
            mapCreditsBottomPadding(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = tabletop,
            ),
        )

        // Flat phone preserves standard clearances above the bottom dock (panel + bottom + 20 / 16 dp).
        assertEquals(
            264.dp,
            mapControlsBottomPadding(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )
        assertEquals(
            260.dp,
            mapCreditsBottomPadding(
                maxWidth = 412.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )

        // Wide layout keeps controls and credits anchored to bottomInset regardless of panel height.
        assertEquals(
            40.dp,
            mapControlsBottomPadding(
                maxWidth = 720.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )
        assertEquals(
            32.dp,
            mapCreditsBottomPadding(
                maxWidth = 720.dp,
                maxHeight = 760.dp,
                bottomInset = 24.dp,
                panelHeight = 220.dp,
                fold = FoldPosture.Flat,
            ),
        )
    }

    @Test
    fun buttonsStandSideBySideOnlyWhileEachOfThemFits() {
        assertEquals(96, evenWidth(available = 200, gap = 8, needs = listOf(90, 96)))
        assertNull("the wider one would be cut off", evenWidth(available = 200, gap = 8, needs = listOf(40, 97)))
        assertEquals(61, evenWidth(available = 200, gap = 8, needs = listOf(50, 61, 60)))
        assertNull(evenWidth(available = 200, gap = 8, needs = listOf(50, 62, 60)))
        assertNull(evenWidth(available = 4, gap = 8, needs = listOf(2, 2)))
        assertEquals(200, evenWidth(available = 200, gap = 8, needs = listOf(200)))
        assertEquals(200, evenWidth(available = 200, gap = 8, needs = emptyList()))
    }

    @Test
    fun theFirstButtonGoesAboveTheOthersBeforeItIsCutOff() {
        assertEquals(132, leadWidth(available = 200, gap = 8, needs = listOf(132, 60)))
        assertNull("it would be cut off", leadWidth(available = 200, gap = 8, needs = listOf(133, 60)))
        assertEquals(84, leadWidth(available = 200, gap = 8, needs = listOf(84, 44, 56)))
        assertNull(leadWidth(available = 200, gap = 8, needs = listOf(85, 44, 56)))
        assertEquals("on its own", 200, leadWidth(available = 200, gap = 8, needs = listOf(300)))
        assertEquals(200, leadWidth(available = 200, gap = 8, needs = emptyList()))
    }

    @Test
    fun wrappedButtonLabelTightensToInkBoundsAndCentersAsymmetricOrClampedLines() {
        // Symmetric centered 2-line wrap in a 200px container: ink [42.8, 157.0] -> width 115, offset -42.
        assertEquals(
            WrappedLabelPlacement(width = 115, offsetX = -42),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 0, minLeft = 42.8f, maxRight = 157.0f),
        )
        // Asymmetric ink (e.g. trailing space or BiDi run): ink [30, 160] -> width 130, offset -30 puts ink at [0, 130].
        assertEquals(
            WrappedLabelPlacement(width = 130, offsetX = -30),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 0, minLeft = 30f, maxRight = 160f),
        )
        // Clamped up to minWidth: ink [30, 160] centered inside width 150 -> offset -20 puts ink at [10, 140].
        assertEquals(
            WrappedLabelPlacement(width = 150, offsetX = -20),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 150, minLeft = 30f, maxRight = 160f),
        )
        // Float overshoot clamps to measuredWidth.
        assertEquals(
            WrappedLabelPlacement(width = 200, offsetX = 0),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 0, minLeft = 0f, maxRight = 200.2f),
        )
        // Non-finite or degenerate bounds fall back safely to measuredWidth.
        assertEquals(
            WrappedLabelPlacement(width = 200, offsetX = 0),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 0, minLeft = Float.NaN, maxRight = 100f),
        )
        assertEquals(
            WrappedLabelPlacement(width = 200, offsetX = 0),
            wrappedLabelPlacement(measuredWidth = 200, minWidth = 0, minLeft = 50f, maxRight = 50f),
        )
    }
}
