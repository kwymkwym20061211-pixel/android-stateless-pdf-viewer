package boem.dev.statelesspdfviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLinkTest {

    private fun page(text: String) = PageText(text.mapIndexed { i, c ->
        if (c == ' ') Glyph(" ", null)
        else Glyph(c.toString(), NormRect(i * 0.01f, 0.1f, (i + 1) * 0.01f, 0.12f))
    })

    private fun urls(text: String) = findTextLinks(page(text)).map { (it.target as LinkTarget.Url).url }

    @Test
    fun findsUrlsInText() {
        assertEquals(listOf("https://example.com/a?b=1#c"), urls("see https://example.com/a?b=1#c ok"))
        assertEquals(listOf("https://www.example.com"), urls("www.example.com"))
        assertEquals(listOf("http://a.jp", "HTTPS://b.jp"), urls("http://a.jp と HTTPS://b.jp"))
    }

    @Test
    fun excludesPunctuationAndSurroundingBrackets() {
        assertEquals(listOf("https://a.jp/x"), urls("(https://a.jp/x)."))
        assertEquals(listOf("https://a.jp/x_(y)"), urls("https://a.jp/x_(y)"))
        assertEquals(listOf("https://a.jp/"), urls("詳細はhttps://a.jp/。次の文"))
    }

    @Test
    fun ignoresBarePrefixes() {
        assertEquals(emptyList<String>(), urls("www. https:// awww.example"))
    }

    @Test
    fun hitsOnlyTheUrlPart() {
        val links = findTextLinks(page("go https://a.jp"))
        assertEquals(LinkTarget.Url("https://a.jp"), linkAt(links, 0.05f, 0.11f, 0.001f, 0.001f)?.target)
        assertNull(linkAt(links, 0.005f, 0.11f, 0.001f, 0.001f))
    }

    @Test
    fun prefersExactHitOverNearbyLink() {
        val upper = PageLink(LinkTarget.Page(0), listOf(NormRect(0f, 0.10f, 1f, 0.12f)))
        val lower = PageLink(LinkTarget.Page(1), listOf(NormRect(0f, 0.12f, 1f, 0.14f)))
        assertEquals(lower, linkAt(listOf(upper, lower), 0.5f, 0.125f, 0.01f, 0.01f))
    }

    @Test
    fun opensOnlyWebAndMail() {
        assertTrue(isOpenableUrl("HTTP://a.jp"))
        assertTrue(isOpenableUrl("mailto:a@example.com"))
        for (url in listOf("file:///sdcard/a", "javascript:alert(1)", "intent://x", "tel:0", "a.pdf")) {
            assertFalse(url, isOpenableUrl(url))
        }
    }
}
