package boem.dev.statelesspdfviewer

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewMathTest {

    @Test
    fun panStaysWithinPage() {
        assertEquals(0f, clampPan(50f, 100, 2f), 0f)
        assertEquals(-100f, clampPan(-500f, 100, 2f), 0f)
        assertEquals(0f, clampPan(-30f, 100, 1f), 0f)
    }

    @Test
    fun zoomKeepsFocusPoint() {
        // 画面 x=40 にあるページ上の点（左端 -20 から 60）は、2倍にしても 40 に残る
        val left = scaledAround(40f, -20f, 2f)
        assertEquals(40f, left + 60f * 2, 1e-4f)
    }

    @Test
    fun picksMostVisiblePage() {
        assertEquals(1, mostVisible(listOf(-900 to 100, 110 to 1100), 1000))
        assertEquals(0, mostVisible(listOf(-100 to 900, 910 to 1900), 1000))
    }

    @Test
    fun scrollBarFractionRoundTrips() {
        assertEquals(0 to 0f, pageAtFraction(0f, 5))
        assertEquals(4 to 0f, pageAtFraction(1f, 5))
        assertEquals(2 to 0.5f, pageAtFraction(0.625f, 5))
        assertEquals(0.625f, fractionOfPage(2, 0.5f, 5), 1e-4f)
        assertEquals(1f, fractionOfPage(4, 0.9f, 5), 0f)
        assertEquals(0f, fractionOfPage(0, 0.9f, 1), 0f)
    }
}
