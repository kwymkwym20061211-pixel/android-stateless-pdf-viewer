package boem.dev.statelesspdfviewer

import java.text.BreakIterator

// Android に依存しない、ページ内テキストと選択の計算。JVM の単体テストで検証する。

/** ページの表示サイズを 1×1 とした矩形（左上原点） */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * box == null は区切り（単語間の空白・改行）で、画面上の位置を持たない。
 * vertical は縦書きの列に含まれる文字。
 */
data class Glyph(val text: String, val box: NormRect?, val vertical: Boolean = false)

/**
 * 縦書きの列をつなぐ。
 *
 * 抽出結果は縦に並ぶ文字を1文字ずつ別の行にするので、真下に詰めて続く文字との
 * 区切りを取り除き、両方に vertical を付ける。
 */
fun joinVerticalRuns(glyphs: List<Glyph>): List<Glyph> {
    val placed = glyphs.indices.filter { glyphs[it].box != null }
    fun box(k: Int) = glyphs[placed[k]].box!!

    // joined[k]: k 番目と k+1 番目の文字が縦に続いている
    val joined = BooleanArray(maxOf(placed.size - 1, 0)) { k ->
        stacked(box(k), box(k + 1)) &&
                // 横書きの行末と次の行頭がたまたま上下に並んだものは除く
                !(k > 0 && sideBySide(box(k - 1), box(k))) &&
                !(k + 2 < placed.size && sideBySide(box(k + 1), box(k + 2)))
    }

    val result = mutableListOf<Glyph>()
    var k = 0
    glyphs.forEach { glyph ->
        if (glyph.box == null) {
            // k は次に現れる文字の番号
            if (k == 0 || k > joined.size || !joined[k - 1]) result.add(glyph)
        } else {
            val vertical = (k > 0 && joined[k - 1]) || (k < joined.size && joined[k])
            result.add(glyph.copy(vertical = vertical))
            k++
        }
    }
    return result
}

/** below が above の真下に、行間を空けずに続くか（横書きの行送りは文字の高さより広い） */
private fun stacked(above: NormRect, below: NormRect): Boolean {
    val height = minOf(above.bottom - above.top, below.bottom - below.top)
    val width = maxOf(above.right - above.left, below.right - below.left)
    val shift = kotlin.math.abs((above.left + above.right) - (below.left + below.right)) / 2
    val gap = below.top - above.bottom
    return shift < width / 2 && below.top > above.top + height / 2 &&
            gap > -height / 2 && gap < height * 0.15f
}

private fun sideBySide(a: NormRect, b: NormRect): Boolean {
    val height = minOf(a.bottom - a.top, b.bottom - b.top)
    val overlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    val gap = maxOf(b.left - a.right, a.left - b.right)
    val width = minOf(a.right - a.left, b.right - b.left)
    val shift = kotlin.math.abs((a.left + a.right) - (b.left + b.right)) / 2
    return overlap > height / 2 && gap < height / 2 && shift > width / 2
}

class PageText(val glyphs: List<Glyph>) {

    val isEmpty: Boolean = glyphs.none { it.box != null }

    fun allRange(): IntRange? {
        val first = glyphs.indexOfFirst { it.box != null }
        if (first < 0) return null
        return first..glyphs.indexOfLast { it.box != null }
    }

    /** (x, y) に最も近い文字。行（縦書きなら列）からのずれを、行に沿ったずれより重く見る。 */
    fun nearest(x: Float, y: Float): Int? {
        var best: Int? = null
        var bestScore = Float.MAX_VALUE
        glyphs.forEachIndexed { i, g ->
            val box = g.box ?: return@forEachIndexed
            val dx = maxOf(box.left - x, 0f, x - box.right)
            val dy = maxOf(box.top - y, 0f, y - box.bottom)
            val score = if (g.vertical) dx * LINE_WEIGHT + dy else dx + dy * LINE_WEIGHT
            if (score < bestScore) {
                best = i
                bestScore = score
            }
        }
        return best
    }

    /** (x, y) の上（許容量 slop 以内）にある文字。無ければ null */
    fun glyphAt(x: Float, y: Float, slopX: Float, slopY: Float): Int? {
        val i = nearest(x, y) ?: return null
        val box = glyphs[i].box ?: return null
        val inside = x >= box.left - slopX && x <= box.right + slopX &&
                y >= box.top - slopY && y <= box.bottom + slopY
        return if (inside) i else null
    }

    /** index の文字を含む単語の範囲 */
    fun wordRange(index: Int): IntRange {
        val starts = IntArray(glyphs.size + 1)
        val full = StringBuilder()
        glyphs.forEachIndexed { i, g ->
            starts[i] = full.length
            full.append(g.text)
        }
        starts[glyphs.size] = full.length

        val breaker = BreakIterator.getWordInstance()
        breaker.setText(full.toString())
        var end = breaker.following(starts[index])
        if (end == BreakIterator.DONE) end = full.length
        var begin = breaker.previous()
        if (begin == BreakIterator.DONE) begin = 0

        var first = index
        while (first > 0 && starts[first - 1] >= begin && glyphs[first - 1].box != null) first--
        var last = index
        while (last < glyphs.lastIndex && starts[last + 1] < end && glyphs[last + 1].box != null) last++
        return first..last
    }

    fun textOf(range: IntRange): String =
        range.joinToString("") { glyphs[it].text }.trim()

    /** query が現れる範囲（大文字・小文字は区別しない） */
    fun matches(query: String): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val text = StringBuilder()
        // text の各文字が何番目の Glyph か
        val owners = mutableListOf<Int>()
        glyphs.forEachIndexed { i, glyph ->
            text.append(glyph.text)
            repeat(glyph.text.length) { owners.add(i) }
        }
        val found = mutableListOf<IntRange>()
        var from = text.indexOf(query, 0, ignoreCase = true)
        while (from >= 0) {
            found.add(owners[from]..owners[from + query.length - 1])
            from = text.indexOf(query, from + query.length, ignoreCase = true)
        }
        return found
    }

    /** 選択ハイライト用。同じ行で隣り合う文字の矩形はまとめる。 */
    fun rectsOf(range: IntRange): List<NormRect> {
        val rects = mutableListOf<NormRect>()
        var line: NormRect? = null
        var previous: Glyph? = null
        for (i in range) {
            val glyph = glyphs[i]
            val box = glyph.box ?: continue
            val current = line
            val last = previous
            previous = glyph
            val continues = current != null && last != null && when {
                last.vertical && glyph.vertical -> stacked(last.box!!, box)
                last.vertical || glyph.vertical -> false
                else -> sameLine(current, box)
            }
            if (current != null && continues) {
                line = NormRect(
                    minOf(current.left, box.left), minOf(current.top, box.top),
                    maxOf(current.right, box.right), maxOf(current.bottom, box.bottom)
                )
            } else {
                current?.let { rects.add(it) }
                line = box
            }
        }
        line?.let { rects.add(it) }
        return rects
    }

    private fun sameLine(line: NormRect, box: NormRect): Boolean {
        val overlap = minOf(line.bottom, box.bottom) - maxOf(line.top, box.top)
        val height = minOf(line.bottom - line.top, box.bottom - box.top)
        // 段組みの隣の列を巻き込まないよう、横に大きく離れたものは別の矩形にする
        // （右から左へ進む文字もあるので、左右どちらの隙間も見る）
        val gap = maxOf(box.left - line.right, line.left - box.right)
        return overlap > height / 2 && gap < height * 3
    }

    private companion object {
        const val LINE_WEIGHT = 8f
    }
}

/**
 * 1文字分の矩形を、PDF のユーザー空間（左下原点・CropBox 基準・未回転）から
 * ページの表示座標（左上原点・回転適用後・0..1）へ変換する。
 *
 * @param originX ベースライン上の文字の始点
 * @param dirX 文字送り方向（長さは任意）
 * @param advance 文字送り幅
 * @param size 文字の大きさ
 * @param rotation ページの /Rotate（0, 90, 180, 270）
 */
fun glyphBox(
    originX: Float, originY: Float,
    dirX: Float, dirY: Float,
    advance: Float, size: Float,
    pageWidth: Float, pageHeight: Float,
    rotation: Int
): NormRect {
    val length = kotlin.math.hypot(dirX, dirY)
    val ux = if (length > 0f) dirX / length else 1f
    val uy = if (length > 0f) dirY / length else 0f
    // 上方向は送り方向を反時計回りに90度回したもの
    val vx = -uy
    val vy = ux

    val corners = mutableListOf<Pair<Float, Float>>()
    for (along in floatArrayOf(0f, advance)) {
        for (up in floatArrayOf(-size * DESCENT, size * ASCENT)) {
            corners.add(originX + ux * along + vx * up to originY + uy * along + vy * up)
        }
    }
    return displayRect(corners, pageWidth, pageHeight, rotation)
}

/**
 * 点の集まりを囲む矩形を、PDF のユーザー空間（左下原点・CropBox 基準・未回転）から
 * ページの表示座標（左上原点・回転適用後・0..1）へ変換する。
 */
fun displayRect(
    points: List<Pair<Float, Float>>,
    pageWidth: Float, pageHeight: Float,
    rotation: Int
): NormRect {
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for ((x, y) in points) {
        val (dx, dy) = when (rotation) {
            90 -> y to x
            180 -> pageWidth - x to y
            270 -> pageHeight - y to pageWidth - x
            else -> x to pageHeight - y
        }
        minX = minOf(minX, dx)
        minY = minOf(minY, dy)
        maxX = maxOf(maxX, dx)
        maxY = maxOf(maxY, dy)
    }
    val sideways = rotation == 90 || rotation == 270
    val width = if (sideways) pageHeight else pageWidth
    val height = if (sideways) pageWidth else pageHeight
    return NormRect(minX / width, minY / height, maxX / width, maxY / height)
}

// フォントごとの実測値ではなく固定比率（欧文・和文の双方がおおむね収まる値）
private const val ASCENT = 0.85f
private const val DESCENT = 0.2f
