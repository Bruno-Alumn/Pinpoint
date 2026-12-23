package io.github.brunoalumn.pinpoint.ui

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
}
