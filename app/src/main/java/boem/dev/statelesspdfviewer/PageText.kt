package boem.dev.statelesspdfviewer

import java.text.BreakIterator

// Android に依存しない、ページ内テキストと選択の計算。JVM の単体テストで検証する。

/** ページの表示サイズを 1×1 とした矩形（左上原点） */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** box == null は区切り（単語間の空白・改行）で、画面上の位置を持たない */
data class Glyph(val text: String, val box: NormRect?)

class PageText(val glyphs: List<Glyph>) {

    val isEmpty: Boolean = glyphs.none { it.box != null }

    fun allRange(): IntRange? {
        val first = glyphs.indexOfFirst { it.box != null }
        if (first < 0) return null
        return first..glyphs.indexOfLast { it.box != null }
    }

    /** (x, y) に最も近い文字。行のずれを横のずれより重く見る。 */
    fun nearest(x: Float, y: Float): Int? {
        var best: Int? = null
        var bestScore = Float.MAX_VALUE
        glyphs.forEachIndexed { i, g ->
            val box = g.box ?: return@forEachIndexed
            val dx = maxOf(box.left - x, 0f, x - box.right)
            val dy = maxOf(box.top - y, 0f, y - box.bottom)
            val score = dx + dy * LINE_WEIGHT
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

    /** 選択ハイライト用。同じ行で隣り合う文字の矩形はまとめる。 */
    fun rectsOf(range: IntRange): List<NormRect> {
        val rects = mutableListOf<NormRect>()
        var line: NormRect? = null
        for (i in range) {
            val box = glyphs[i].box ?: continue
            val current = line
            if (current != null && sameLine(current, box)) {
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

    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for (along in floatArrayOf(0f, advance)) {
        for (up in floatArrayOf(-size * DESCENT, size * ASCENT)) {
            val x = originX + ux * along + vx * up
            val y = originY + uy * along + vy * up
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
    }
    val sideways = rotation == 90 || rotation == 270
    val width = if (sideways) pageHeight else pageWidth
    val height = if (sideways) pageWidth else pageHeight
    return NormRect(minX / width, minY / height, maxX / width, maxY / height)
}

// フォントごとの実測値ではなく固定比率（欧文・和文の双方がおおむね収まる値）
private const val ASCENT = 0.85f
private const val DESCENT = 0.2f
