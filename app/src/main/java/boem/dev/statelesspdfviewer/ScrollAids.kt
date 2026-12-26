package boem.dev.statelesspdfviewer

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

/** スクロール中のページ番号表示と、右端のつまみを一覧につなぐ */
class ScrollAids(
    private val recyclerView: ZoomRecyclerView,
    private val indicator: TextView,
    private val scrollBar: FastScrollBar
) {
    private val hideIndicator = Runnable { indicator.visibility = View.GONE }

    private val layoutManager: LinearLayoutManager?
        get() = recyclerView.layoutManager as? LinearLayoutManager

    private val pageCount: Int get() = recyclerView.adapter?.itemCount ?: 0

    init {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0) return
                showPageNumber()
                scrollBar.follow()
            }
        })
        recyclerView.onTapAt = { x, _ ->
            val band = BAND_DP * recyclerView.resources.displayMetrics.density
            if (pageCount > 1 && x >= recyclerView.width - band) scrollBar.reveal()
        }
        scrollBar.currentFraction = ::currentFraction
        scrollBar.onDragTo = ::scrollToFraction
    }

    private fun currentFraction(): Float {
        val manager = layoutManager ?: return 0f
        val page = manager.findFirstVisibleItemPosition()
        val view = manager.findViewByPosition(page) ?: return 0f
        val within = (-view.top.toFloat() / view.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        return fractionOfPage(page, within, pageCount)
    }

    private fun scrollToFraction(fraction: Float) {
        val manager = layoutManager ?: return
        val (page, within) = pageAtFraction(fraction, pageCount)
        // 移動先のページは未描画のことがあるので、高さは今見えているページで見積もる
        val height = recyclerView.getChildAt(0)?.height ?: 0
        manager.scrollToPositionWithOffset(page, -(within * height).roundToInt())
        show(page)
    }

    private fun showPageNumber() {
        val manager = layoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (first < 0) return
        val spans = (first..last).map { position ->
            val view = manager.findViewByPosition(position)
            (view?.top ?: 0) to (view?.bottom ?: 0)
        }
        mostVisible(spans, recyclerView.height)?.let { show(first + it) }
    }

    private fun show(page: Int) {
        indicator.text = indicator.context.getString(R.string.page_indicator, page + 1, pageCount)
        indicator.visibility = View.VISIBLE
        indicator.removeCallbacks(hideIndicator)
        indicator.postDelayed(hideIndicator, INDICATOR_MILLIS)
    }

    private companion object {
        const val BAND_DP = 32
        const val INDICATOR_MILLIS = 1200L
    }
}
