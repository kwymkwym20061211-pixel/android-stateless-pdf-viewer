package boem.dev.statelesspdfviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageTextTest {

    /** 1文字を幅0.05、高さ0.02で左から並べる */
    private fun line(text: String, top: Float) = text.mapIndexed { i, c ->
        if (c == ' ') Glyph(" ", null)
        else Glyph(c.toString(), NormRect(i * 0.05f, top, (i + 1) * 0.05f, top + 0.02f))
    }

    private val page = PageText(line("foo bar", 0.1f) + Glyph("\n", null) + line("baz", 0.2f))

    @Test
    fun selectsWordAroundTouchedGlyph() {
        val index = page.glyphAt(0.22f, 0.11f, 0.01f, 0.01f)!!
        assertEquals("bar", page.textOf(page.wordRange(index)))
        assertEquals("foo", page.textOf(page.wordRange(0)))
        assertEquals("baz", page.textOf(page.wordRange(page.glyphs.lastIndex)))
    }

    @Test
    fun ignoresTouchOnBlankArea() {
        assertNull(page.glyphAt(0.8f, 0.8f, 0.01f, 0.01f))
    }

    @Test
    fun nearestPrefersSameLine() {
        assertEquals("r", page.glyphs[page.nearest(0.9f, 0.11f)!!].text)
        assertEquals("z", page.glyphs[page.nearest(0.9f, 0.21f)!!].text)
    }

    @Test
    fun copiesAcrossLinesAndMergesRects() {
        val all = page.allRange()!!
        assertEquals("foo bar\nbaz", page.textOf(all))
        assertEquals(2, page.rectsOf(all).size)
    }

    @Test
    fun emptyPage() {
        assertNull(PageText(emptyList()).allRange())
    }

    private fun assertRect(expected: NormRect, actual: NormRect) {
        assertEquals(expected.left, actual.left, 1e-4f)
        assertEquals(expected.top, actual.top, 1e-4f)
        assertEquals(expected.right, actual.right, 1e-4f)
        assertEquals(expected.bottom, actual.bottom, 1e-4f)
    }

    // 100×200 のページ。左下付近 (10, 20) に大きさ10、幅5の横書き文字。
    private fun box(rotation: Int) =
        glyphBox(10f, 20f, 1f, 0f, 5f, 10f, 100f, 200f, rotation)

    @Test
    fun mapsGlyphToDisplayCoordinatesForEachRotation() {
        // ユーザー空間では x: 10..15, y: 18..28.5
        assertRect(NormRect(0.10f, 171.5f / 200, 0.15f, 182f / 200), box(0))
        assertRect(NormRect(18f / 200, 0.10f, 28.5f / 200, 0.15f), box(90))
        assertRect(NormRect(0.85f, 18f / 200, 0.90f, 28.5f / 200), box(180))
        assertRect(NormRect(171.5f / 200, 0.85f, 182f / 200, 0.90f), box(270))
    }
}
