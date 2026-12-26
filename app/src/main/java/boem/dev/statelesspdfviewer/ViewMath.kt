package boem.dev.statelesspdfviewer

// ズーム・スクロール位置の計算。Android に依存しないので JVM の単体テストで検証する。

/** 拡大中の横位置（0 が左端）。ページの外が見えない範囲に収める。 */
fun clampPan(pan: Float, viewWidth: Int, zoom: Float): Float =
    pan.coerceIn(minOf(0f, viewWidth - viewWidth * zoom), 0f)

/** focus の位置にある点が動かないように拡大率を変えたあとの座標 */
fun scaledAround(focus: Float, position: Float, ratio: Float): Float =
    focus - (focus - position) * ratio

/** ページ上端の画面上の位置の組から、いちばん広く見えているものを選ぶ */
fun mostVisible(spans: List<Pair<Int, Int>>, viewHeight: Int): Int? =
    spans.indices.maxByOrNull { i ->
        val (top, bottom) = spans[i]
        minOf(bottom, viewHeight) - maxOf(top, 0)
    }

/** スクロールバーの位置（0..1）を、何ページ目のどこまで進んだかに変換する */
fun pageAtFraction(fraction: Float, pageCount: Int): Pair<Int, Float> {
    val position = fraction.coerceIn(0f, 1f) * (pageCount - 1).coerceAtLeast(0)
    val page = position.toInt()
    return page to position - page
}

/** pageAtFraction の逆変換 */
fun fractionOfPage(page: Int, within: Float, pageCount: Int): Float =
    if (pageCount <= 1) 0f else ((page + within) / (pageCount - 1)).coerceIn(0f, 1f)
