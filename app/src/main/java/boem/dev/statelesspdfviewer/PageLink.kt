package boem.dev.statelesspdfviewer

// ページ上のリンク。Android に依存しないので JVM の単体テストで検証する。

sealed interface LinkTarget {
    data class Url(val url: String) : LinkTarget

    /** 同じ PDF 内のページ（0始まり） */
    data class Page(val index: Int) : LinkTarget
}

data class PageLink(val target: LinkTarget, val rects: List<NormRect>)

/** 開いてよい URL か。PDF は任意の形式を指定できるので、Web とメールに限る。 */
fun isOpenableUrl(url: String): Boolean =
    listOf("http://", "https://", "mailto:").any { url.startsWith(it, ignoreCase = true) }

/** 本文に書かれた URL を探す。行をまたぐ URL は1行目までになる。 */
fun findTextLinks(page: PageText): List<PageLink> {
    val text = StringBuilder()
    // text の各文字が何番目の Glyph か
    val owners = mutableListOf<Int>()
    page.glyphs.forEachIndexed { i, glyph ->
        text.append(glyph.text)
        repeat(glyph.text.length) { owners.add(i) }
    }
    return URL_PATTERN.findAll(text).mapNotNull { match ->
        val found = trimUrl(match.value)
        // 「www.」や「https://」だけのものは除く
        if (found.substringAfter("://").removePrefix("www.").isEmpty()) return@mapNotNull null
        val range = owners[match.range.first]..owners[match.range.first + found.length - 1]
        val url = if (found.startsWith("www.", ignoreCase = true)) "https://$found" else found
        PageLink(LinkTarget.Url(url), page.rectsOf(range))
    }.toList()
}

/** 文の句読点や、URL を囲む括弧を末尾から外す */
private fun trimUrl(url: String): String {
    var end = url.length
    while (end > 0) {
        val body = url.substring(0, end)
        val drop = when (val last = body.last()) {
            '.', ',', ';', ':', '!', '?', '\'' -> true
            ')', ']' -> {
                val open = if (last == ')') '(' else '['
                body.count { it == last } > body.count { it == open }
            }
            else -> false
        }
        if (!drop) break
        end--
    }
    return url.substring(0, end)
}

/** (x, y) にあるリンク。重なる場合は先に並んでいるものを選ぶ。 */
fun linkAt(links: List<PageLink>, x: Float, y: Float, slopX: Float, slopY: Float): PageLink? {
    fun contains(r: NormRect, mx: Float, my: Float) =
        x >= r.left - mx && x <= r.right + mx && y >= r.top - my && y <= r.bottom + my
    // 行が詰まっていると許容量が隣の行に届くので、ぴったり当たるものを優先する
    return links.firstOrNull { link -> link.rects.any { contains(it, 0f, 0f) } }
        ?: links.firstOrNull { link -> link.rects.any { contains(it, slopX, slopY) } }
}

private val URL_PATTERN = Regex(
    """(?:https?://|\bwww\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""",
    RegexOption.IGNORE_CASE
)
