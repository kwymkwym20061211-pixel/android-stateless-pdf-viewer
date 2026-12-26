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
    fun findsAllMatchesIgnoringCase() {
        assertEquals(listOf("ba", "ba"), page.matches("BA").map { page.textOf(it) })
        assertEquals(listOf("foo bar"), page.matches("foo bar").map { page.textOf(it) })
        assertEquals(emptyList<IntRange>(), page.matches("zzz"))
        assertEquals(emptyList<IntRange>(), page.matches(""))
        assertEquals("abc", verticalPage.textOf(verticalPage.matches("abc").single()))
    }

    @Test
    fun emptyPage() {
        assertNull(PageText(emptyList()).allRange())
    }

    /** 幅0.05、高さ0.02の文字を上から詰めて並べ、1文字ずつ改行で区切る（抽出結果と同じ形） */
    private fun column(text: String, left: Float) = text.flatMapIndexed { i, c ->
        val top = 0.1f + i * 0.019f
        listOf(Glyph(c.toString(), NormRect(left, top, left + 0.05f, top + 0.02f)), Glyph("\n", null))
    }

    private val verticalPage = PageText(joinVerticalRuns(column("abc", 0.7f) + column("def", 0.5f)))

    @Test
    fun joinsVerticalColumns() {
        val all = verticalPage.allRange()!!
        assertEquals("abc\ndef", verticalPage.textOf(all))
        assertEquals("abc", verticalPage.textOf(verticalPage.wordRange(1)))
        assertEquals(2, verticalPage.rectsOf(all).size)
    }

    @Test
    fun nearestPrefersSameColumn() {
        // 右の列の下の余白は、右の列の末尾を指す
        assertEquals("c", verticalPage.glyphs[verticalPage.nearest(0.72f, 0.5f)!!].text)
    }

    @Test
    fun keepsHorizontalLines() {
        // 行末の文字の真下に次の行頭が来ても、横書きはつながない
        val glyphs = line("ab", 0.1f) + Glyph("\n", null) +
                line("cd", 0.119f).map { g ->
                    g.copy(box = g.box!!.copy(left = g.box.left + 0.05f, right = g.box.right + 0.05f))
                }
        assertEquals(glyphs, joinVerticalRuns(glyphs))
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
